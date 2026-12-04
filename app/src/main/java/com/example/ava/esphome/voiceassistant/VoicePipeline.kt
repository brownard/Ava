package com.example.ava.esphome.voiceassistant

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.example.ava.esphome.Connected
import com.example.ava.esphome.EspHomeState
import com.example.esphomeproto.api.VoiceAssistantEvent
import com.example.esphomeproto.api.VoiceAssistantEventResponse
import com.example.esphomeproto.api.voiceAssistantAnnounceFinished
import com.example.esphomeproto.api.voiceAssistantAudio
import com.example.esphomeproto.api.voiceAssistantAudioSettings
import com.example.esphomeproto.api.voiceAssistantRequest
import com.google.protobuf.ByteString
import com.google.protobuf.MessageLite
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * The microphone audio up to and including a wake word detection, sent so Home Assistant can verify it.
 */
class WakeWordAudio(val wakeWordId: String, val audio: ByteString)

/** Size of the audio messages the wake word audio is split into. */
private const val WAKE_WORD_AUDIO_CHUNK_BYTES = 2048

/**
 * Tracks the state of a voice pipeline run.
 */
@OptIn(UnstableApi::class)
class VoicePipeline(
    private val scope: CoroutineScope,
    private val voiceOutput: VoiceOutput,
    private val sendMessage: suspend (MessageLite) -> Unit,
    private val listeningChanged: (listening: Boolean) -> Unit,
    private val stateChanged: (state: EspHomeState) -> Unit,
    private val ended: suspend (continueConversation: Boolean) -> Unit
) {
    private var continueConversation = false
    private val micAudioBuffer = ArrayDeque<ByteString>()
    private var isRunning = false
    private var ttsStreamUrl: String? = null
    private var ttsPlayed = false

    private var _state: EspHomeState = Listening
    val state get() = _state

    /**
     * Requests that a new pipeline run be started.
     * Calls the stateChanged and listeningChanged callbacks with the initial state.
     */
    suspend fun start(wakeWordPhrase: String = "", wakeWordAudio: WakeWordAudio? = null) {
        if (wakeWordAudio != null) {
            // The wake word audio goes first in the stream, ahead of the live audio, and is sent
            // with it once Home Assistant reports that the run has started
            val audio = wakeWordAudio.audio
            for (offset in 0 until audio.size() step WAKE_WORD_AUDIO_CHUNK_BYTES) {
                micAudioBuffer.add(audio.substring(offset, minOf(offset + WAKE_WORD_AUDIO_CHUNK_BYTES, audio.size())))
            }
        }
        stateChanged(state)
        listeningChanged(state == Listening)
        sendMessage(voiceAssistantRequest {
            start = true
            this.wakeWordPhrase = wakeWordPhrase
            // Without explicit settings protobuf sends a volume multiplier of 0.0, which newer
            // Home Assistant versions apply to the microphone audio and so mute it.
            // Ask for no processing: unchanged volume, no noise suppression, no auto gain.
            audioSettings = voiceAssistantAudioSettings {
                noiseSuppressionLevel = 0
                autoGain = 0
                volumeMultiplier = 1.0f
            }
            if (wakeWordAudio != null) {
                // Home Assistant forwards the audio fields only if the wake word id is set
                wakeWordId = wakeWordAudio.wakeWordId
                wakeWordAudioBytes = wakeWordAudio.audio.size()
            }
        })
    }

    suspend fun stop() {
        val state = _state
        if (state is Responding) {
            voiceOutput.stopTTS()
            sendMessage(voiceAssistantAnnounceFinished { })
        } else if (isRunning) {
            sendMessage(voiceAssistantRequest { start = false })
        }
        isRunning = false
        ttsPlayed = false
        continueConversation = false
        micAudioBuffer.clear()
        updateState(Connected)
    }

    /**
     * Handles a new voice assistant event, updating state and TTS playback as required..
     */
    suspend fun handleEvent(voiceEvent: VoiceAssistantEventResponse) {
        when (voiceEvent.eventType) {
            VoiceAssistantEvent.VOICE_ASSISTANT_RUN_START -> {
                // From this point microphone audio can be sent
                isRunning = true
                continueConversation = false
                ttsPlayed = false
                // Prepare TTS playback
                ttsStreamUrl = voiceEvent.dataList.firstOrNull { data -> data.name == "url" }?.value
                // Init the player early so it gains system audio focus, this ducks any
                // background audio whilst the microphone is capturing voice
                voiceOutput.duck()
                updateState(Listening)
            }

            VoiceAssistantEvent.VOICE_ASSISTANT_WAKE_WORD_REJECTED -> {
                // Home Assistant decided the wake word was a false detection: end quietly
                Timber.d("Wake word rejected by Home Assistant")
                fireEnded()
            }

            VoiceAssistantEvent.VOICE_ASSISTANT_STT_VAD_END, VoiceAssistantEvent.VOICE_ASSISTANT_STT_END -> {
                // Received after the user has finished speaking
                updateState(Processing)
            }

            VoiceAssistantEvent.VOICE_ASSISTANT_INTENT_PROGRESS -> {
                // If the pipeline supports TTS streaming it is started here
                if (voiceEvent.dataList.firstOrNull { data -> data.name == "tts_start_streaming" }?.value == "1") {
                    ttsStreamUrl?.let {
                        ttsPlayed = true
                        voiceOutput.playTTS(it) { scope.launch { fireEnded() } }
                    }
                }
            }

            VoiceAssistantEvent.VOICE_ASSISTANT_INTENT_END -> {
                // Get whether a further response is required from the user and
                // therefore a new pipeline should be started when this one ends
                if (voiceEvent.dataList.firstOrNull { data -> data.name == "continue_conversation" }?.value == "1") {
                    continueConversation = true
                }
            }

            VoiceAssistantEvent.VOICE_ASSISTANT_TTS_START -> {
                // TTS response is being generated
                updateState(Responding)
            }

            VoiceAssistantEvent.VOICE_ASSISTANT_TTS_END -> {
                // If the pipeline doesn't support TTS streaming, play the complete TTS response now
                if (!ttsPlayed) {
                    voiceEvent.dataList.firstOrNull { data -> data.name == "url" }?.value?.let {
                        ttsPlayed = true
                        voiceOutput.playTTS(it) { scope.launch { fireEnded() } }
                    }
                }
            }

            VoiceAssistantEvent.VOICE_ASSISTANT_RUN_END -> {
                // If playback was never started, fire the ended callback,
                // otherwise it will/was fired when playback finished
                if (!ttsPlayed)
                    fireEnded()
            }

            VoiceAssistantEvent.VOICE_ASSISTANT_ERROR -> {
                val code = voiceEvent.dataList.firstOrNull { it.name == "code" }?.value ?: "unknown"
                val message = voiceEvent.dataList.firstOrNull { it.name == "message" }?.value
                    ?: "Unknown error"
                Timber.w("Voice assistant error ($code): $message")
                updateState(VoiceError(message))
                voiceOutput.playErrorSound {
                    scope.launch { fireEnded() }
                }
            }

            else -> {
                Timber.d("Unhandled voice assistant event: ${voiceEvent.eventType}")
            }
        }
    }

    private suspend fun fireEnded() {
        // Stash the value here as it will be reset by the call to stop()
        val continueConversation = this.continueConversation
        stop()
        ended(continueConversation)
    }

    /**
     * Updates the state of the pipeline and calls the listeningChanged callback
     * if the state has changed from or to Listening.
     */
    private fun updateState(state: EspHomeState) {
        if (state != _state) {
            val oldState = _state
            _state = state
            stateChanged(state)
            // Started listening
            if (state == Listening)
                listeningChanged(true)
            // Stopped listening
            else if (oldState == Listening)
                listeningChanged(false)
        }
    }

    /**
     * If the pipeline is not in the Listening state, drops the microphone audio.
     * Else either buffers the audio internally if the pipeline is not yet ready,
     * or sends any buffered audio and the new audio.
     */
    suspend fun processMicAudio(audio: ByteString) {
        if (_state != Listening)
            return
        if (!isRunning) {
            micAudioBuffer.add(audio)
            Timber.d("Buffering mic audio, current size: ${micAudioBuffer.size}")
        } else {
            while (micAudioBuffer.isNotEmpty()) {
                sendMessage(voiceAssistantAudio { data = micAudioBuffer.removeFirst() })
            }
            sendMessage(voiceAssistantAudio { data = audio })
        }
    }
}