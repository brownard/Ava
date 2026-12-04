package com.example.ava.esphome.voiceassistant

import com.example.ava.esphome.microphone.Microphone
import com.example.ava.esphome.wakeword.WakeWord
import com.example.ava.settings.SettingState
import com.example.ava.wakewords.models.WakeWordWithId
import com.google.protobuf.ByteString
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.isActive
import java.util.concurrent.atomic.AtomicBoolean

/** 1.5 s of 16 kHz 16-bit mono audio, the amount ESPHome and the Voice PE send before a wake word. */
const val WAKE_WORD_AUDIO_BYTES = 16000 * 2 * 3 / 2

sealed class AudioResult {
    data class Audio(val audio: ByteString) : AudioResult()
    /**
     * @param wakeWord The wake word phrase, e.g. "Hey Jarvis".
     * @param wakeWordId The id of the wake word model.
     * @param wakeWordAudio The last [WAKE_WORD_AUDIO_BYTES] of microphone audio up to and including
     * the detection, so Home Assistant can verify the wake word. Empty if none was buffered.
     */
    data class WakeDetected(
        val wakeWord: String,
        val wakeWordId: String = "",
        val wakeWordAudio: ByteString = ByteString.EMPTY
    ) : AudioResult()
    class StopDetected() : AudioResult()
}

interface VoiceInput {
    /**
     * The list of wake words available for selection.
     */
    suspend fun getAvailableWakeWords(): List<WakeWordWithId>

    /**
     * The list of stop words available for selection.
     */
    suspend fun getAvailableStopWords(): List<WakeWordWithId>

    /**
     * The list of currently active wake words.
     */
    val activeWakeWords: SettingState<List<String>>

    /**
     * The list of currently active stop words.
     */
    val activeStopWords: SettingState<List<String>>

    /**
     * Whether the microphone is muted.
     */
    val muted: SettingState<Boolean>

    /**
     * Whether the microphone is currently streaming audio.
     */
    var isStreaming: Boolean

    /**
     * Starts listening to audio from the microphone for wake word detection and streaming.
     * If an active wake word or stop word is detected, emits [AudioResult.WakeDetected] or
     * [AudioResult.StopDetected] respectively. If [isStreaming] is true, [AudioResult.Audio] is
     * also emitted with the raw audio data.
     */
    fun start(): Flow<AudioResult>
}

class VoiceInputImpl(
    private val microphone: Flow<Microphone>,
    private val wakeWord: WakeWord,
    private val availableWakeWords: suspend () -> List<WakeWordWithId>,
    private val availableStopWords: suspend () -> List<WakeWordWithId>,
    override val activeWakeWords: SettingState<List<String>>,
    override val activeStopWords: SettingState<List<String>>,
    override val muted: SettingState<Boolean>,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO
) : VoiceInput {
    private data class InputConfig(
        val microphone: Microphone,
        val activeWakeWords: Map<String, WakeWordWithId>,
        val activeStopWords: Map<String, WakeWordWithId>
    )

    private val _isStreaming = AtomicBoolean(false)
    override var isStreaming: Boolean
        get() = _isStreaming.get()
        set(value) = _isStreaming.set(value)

    override suspend fun getAvailableWakeWords() = availableWakeWords()
    override suspend fun getAvailableStopWords() = availableStopWords()

    private val currentInput = combine(
        microphone,
        activeWakeWords,
        activeStopWords
    ) { microphone, activeWakeWords, activeStopWords ->
        InputConfig(
            microphone = microphone,
            activeWakeWords = getAvailableWakeWords().filter { it.id in activeWakeWords }
                .associateBy { it.id },
            activeStopWords = getAvailableStopWords().filter { it.id in activeStopWords }
                .associateBy { it.id }
        )
    }

    override fun start() = muted.flatMapLatest { muted ->
        if (muted) emptyFlow()
        else currentInput.flatMapLatest { (microphone, wakeWords, stopWords) ->
            channelFlow {
                // Rolling buffer of the most recent microphone audio, kept while not streaming,
                // so the audio of the wake word itself can be sent to Home Assistant.
                val recentAudio = ArrayDeque<ByteString>()
                var recentAudioBytes = 0
                while (isActive) {
                    val audio = microphone.read()
                    val streaming = isStreaming
                    if (streaming) {
                        send(AudioResult.Audio(ByteString.copyFrom(audio)))
                        audio.rewind()
                        recentAudio.clear()
                        recentAudioBytes = 0
                    } else {
                        val chunk = ByteString.copyFrom(audio)
                        audio.rewind()
                        recentAudio.addLast(chunk)
                        recentAudioBytes += chunk.size()
                        // Drop old chunks while what is left still covers the full window
                        while (recentAudio.size > 1 && recentAudioBytes - recentAudio.first().size() >= WAKE_WORD_AUDIO_BYTES) {
                            recentAudioBytes -= recentAudio.removeFirst().size()
                        }
                    }
                    // Always run audio through the models, even if not currently streaming, to keep
                    // their internal state up to date
                    wakeWord.detect(audio).forEach {
                        wakeWords[it]?.let { detected ->
                            val wakeWordAudio = if (streaming) ByteString.EMPTY else {
                                val all = ByteString.copyFrom(recentAudio)
                                all.substring(maxOf(0, all.size() - WAKE_WORD_AUDIO_BYTES))
                            }
                            recentAudio.clear()
                            recentAudioBytes = 0
                            send(AudioResult.WakeDetected(detected.wakeWord.wake_word, detected.id, wakeWordAudio))
                        } ?: stopWords[it]?.let {
                            send(AudioResult.StopDetected())
                        }
                    }
                }
            }.onStart {
                microphone.start()
                wakeWord.setWakeWords(wakeWords.values.toList() + stopWords.values.toList())
            }.onCompletion {
                microphone.stop()
                wakeWord.clearWakeWords()
            }.flowOn(dispatcher)
        }
    }
}