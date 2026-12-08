package com.example.ava.esphome.android.microphone

import android.Manifest
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import androidx.annotation.RequiresPermission
import com.example.ava.esphome.microphone.Microphone
import com.example.ava.esphome.microphone.applyGain
import com.example.ava.esphome.microphone.gainToMultiplier
import com.example.ava.settings.MicrophoneDevice
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import timber.log.Timber
import java.nio.ByteBuffer

const val DEFAULT_AUDIO_SOURCE = MediaRecorder.AudioSource.VOICE_RECOGNITION
const val DEFAULT_AUDIO_MODE = AudioManager.MODE_NORMAL
const val DEFAULT_SAMPLE_RATE_IN_HZ = 16000
const val DEFAULT_CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
const val DEFAULT_AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT

fun audioRecordMicrophoneFlow(
    audioManager: AudioManager,
    audioSource: Flow<Int> = flowOf(DEFAULT_AUDIO_SOURCE),
    audioMode: Flow<Int> = flowOf(DEFAULT_AUDIO_MODE),
    useSpeakerphone: Flow<Boolean> = flowOf(false),
    microphoneDevice: Flow<MicrophoneDevice?> = flowOf(null),
    gainDb: Flow<Int> = flowOf(0)
): Flow<Microphone> = combine(
    audioSource,
    audioMode,
    useSpeakerphone,
    microphoneDevice,
    gainDb
) { audioSource, audioMode, useSpeakerPhone, microphoneDevice, gainDb ->
    AudioRecordMicrophone(
        audioManager = audioManager,
        audioSource = audioSource,
        audioMode = audioMode,
        useSpeakerphone = useSpeakerPhone,
        microphoneDevice = microphoneDevice,
        gainDb = gainDb
    )
}

/**
 * The address of the device, or an empty string where Android does not report it.
 */
val AudioDeviceInfo.addressCompat: String
    get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) address else ""

/**
 * Finds the input device with the type and address of [device], falling back to
 * the first input device of the same type.
 */
fun AudioManager.findInputDevice(device: MicrophoneDevice): AudioDeviceInfo? {
    val inputs = getDevices(AudioManager.GET_DEVICES_INPUTS)
    return inputs.firstOrNull { it.type == device.type && it.addressCompat == device.address }
        ?: inputs.firstOrNull { it.type == device.type }
}

class AudioRecordMicrophone(
    val audioManager: AudioManager? = null,
    val audioSource: Int = DEFAULT_AUDIO_SOURCE,
    val audioMode: Int = DEFAULT_AUDIO_MODE,
    val useSpeakerphone: Boolean = false,
    val microphoneDevice: MicrophoneDevice? = null,
    val gainDb: Int = 0,
    val sampleRateInHz: Int = DEFAULT_SAMPLE_RATE_IN_HZ,
    val channelConfig: Int = DEFAULT_CHANNEL_CONFIG,
    val audioFormat: Int = DEFAULT_AUDIO_FORMAT
) : Microphone {
    private val bufferSize =
        AudioRecord.getMinBufferSize(sampleRateInHz, channelConfig, audioFormat)
    private val buffer = ByteBuffer.allocateDirect(bufferSize)
    private val gainMultiplier = gainToMultiplier(gainDb)
    private var audioRecord: AudioRecord? = null

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    override fun start() {
        audioManager?.apply {
            mode = audioMode
            setSpeakerphoneCompat(useSpeakerphone)
        }
        audioRecord = AudioRecord(
            audioSource,
            sampleRateInHz,
            channelConfig,
            audioFormat,
            bufferSize * 2
        ).apply {
            check(state == AudioRecord.STATE_INITIALIZED) { "Failed to initialize AudioRecord" }
            microphoneDevice?.let { selectMicrophoneDevice(it) }
            Timber.d("Starting microphone")
            startRecording()
        }
    }

    override fun read(): ByteBuffer {
        audioRecord?.let {
            val read = it.read(buffer, bufferSize)
            check(read >= 0) { "error reading audio, read: $read" }
            // AudioRecord.read ignores the position and limit
            // of the buffer so manually update them.
            buffer.position(0)
            buffer.limit(read)
            buffer.applyGain(gainMultiplier)
        } ?: error("Microphone not started")
        return buffer
    }

    private fun AudioRecord.selectMicrophoneDevice(device: MicrophoneDevice) {
        val deviceInfo = audioManager?.findInputDevice(device)
        if (deviceInfo == null) {
            Timber.w("Microphone $device not found, using the default microphone")
        } else if (!setPreferredDevice(deviceInfo)) {
            Timber.w("Failed to select microphone $device, using the default microphone")
        } else {
            Timber.d("Selected microphone $device")
        }
    }

    override fun stop() {
        audioRecord?.let {
            it.release()
            audioRecord = null
            Timber.d("Microphone stopped")
        }
        audioManager?.apply {
            mode = AudioManager.MODE_NORMAL
            setSpeakerphoneCompat(false)
        }
    }

    override fun close() {
        stop()
    }

    @Suppress("DEPRECATION")
    private fun AudioManager.setSpeakerphoneCompat(enable: Boolean) {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S) {
            isSpeakerphoneOn = enable
        } else if (enable) {
            availableCommunicationDevices.find { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                ?.let { setCommunicationDevice(it) }
        } else {
            clearCommunicationDevice()
        }
    }
}