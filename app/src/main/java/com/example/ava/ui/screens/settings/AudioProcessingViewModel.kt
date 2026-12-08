package com.example.ava.ui.screens.settings

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaRecorder
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.ava.R
import com.example.ava.esphome.android.microphone.addressCompat
import com.example.ava.settings.AudioProcessingSettingsStore
import com.example.ava.settings.MicrophoneDevice
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

const val MAX_MICROPHONE_GAIN_DB = 30

/**
 * Input device types that never carry the user's voice.
 */
private val excludedInputTypes = setOf(
    AudioDeviceInfo.TYPE_TELEPHONY,
    AudioDeviceInfo.TYPE_REMOTE_SUBMIX,
    AudioDeviceInfo.TYPE_HDMI,
    AudioDeviceInfo.TYPE_HDMI_ARC,
    AudioDeviceInfo.TYPE_FM_TUNER,
    AudioDeviceInfo.TYPE_TV_TUNER,
)

data class SelectItem(
    val key: Int,
    val value: String,
    @StringRes val descriptionResource: Int? = null
)

val audioSources = listOf(
    SelectItem(
        key = MediaRecorder.AudioSource.VOICE_RECOGNITION,
        value = "Voice Recognition",
        descriptionResource = R.string.description_audio_source_voice_recognition
    ),
    SelectItem(
        key = MediaRecorder.AudioSource.VOICE_COMMUNICATION,
        value = "Voice Communication",
        descriptionResource = R.string.description_audio_source_voice_communication
    ),
    SelectItem(
        key = MediaRecorder.AudioSource.MIC,
        value = "Mic",
        descriptionResource = R.string.description_audio_source_microphone
    ),
    SelectItem(
        key = MediaRecorder.AudioSource.CAMCORDER,
        value = "Camcorder",
        descriptionResource = R.string.description_audio_source_camcorder
    ),
    SelectItem(
        key = MediaRecorder.AudioSource.DEFAULT,
        value = "Default",
        descriptionResource = R.string.description_audio_source_default
    ),
    SelectItem(
        key = MediaRecorder.AudioSource.UNPROCESSED,
        value = "Unprocessed",
        descriptionResource = R.string.description_audio_source_unprocessed
    ),
)

/**
 * A microphone that can be selected, null [device] meaning the one Android chooses.
 */
data class MicrophoneDeviceItem(
    val device: MicrophoneDevice?,
    val name: String,
    val description: String? = null
) {
    /**
     * A key that can be saved in a Bundle, unique within a list of items.
     */
    val key: String get() = device?.let { "${it.type}:${it.address}" } ?: ""
}

data class AudioProcessingState(
    val audioSource: SelectItem,
    val communicationMode: Boolean,
    val speakerphone: Boolean,
    val microphoneDevice: MicrophoneDeviceItem,
    val microphoneDevices: List<MicrophoneDeviceItem>,
    val microphoneGain: Int,
)

@HiltViewModel
class AudioProcessingViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val audioProcessingSettingsStore: AudioProcessingSettingsStore
) : ViewModel() {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    val audioProcessingState = audioProcessingSettingsStore.getFlow().map { settings ->
        val available = availableMicrophoneDevices()
        val selected = available.firstOrNull { it.device == settings.microphoneDevice }
            ?: unavailableMicrophoneDevice(settings.microphoneDevice)
        AudioProcessingState(
            audioSource = audioSources.firstOrNull { it.key == settings.audioSource }
                ?: audioSources.first { it.key == MediaRecorder.AudioSource.VOICE_RECOGNITION },
            communicationMode = settings.audioMode == AudioManager.MODE_IN_COMMUNICATION,
            speakerphone = settings.speakerphone,
            microphoneDevice = selected,
            microphoneDevices = if (selected in available) available else available + selected,
            microphoneGain = settings.microphoneGain,
        )
    }

    private fun availableMicrophoneDevices(): List<MicrophoneDeviceItem> {
        val defaultDevice = MicrophoneDeviceItem(
            device = null,
            name = context.getString(R.string.label_microphone_device_default),
            description = context.getString(R.string.description_microphone_device_default)
        )
        val inputDevices = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .filter { it.type !in excludedInputTypes }
            .map { info ->
                val device = MicrophoneDevice(info.type, info.addressCompat)
                MicrophoneDeviceItem(
                    device = device,
                    name = microphoneDeviceName(device),
                    description = info.productName?.toString()
                )
            }
            .distinctBy { it.device }
        return listOf(defaultDevice) + inputDevices
    }

    private fun unavailableMicrophoneDevice(device: MicrophoneDevice?) = MicrophoneDeviceItem(
        device = device,
        name = device?.let {
            context.getString(R.string.label_microphone_device_unavailable, microphoneDeviceName(it))
        } ?: context.getString(R.string.label_microphone_device_default)
    )

    private fun microphoneDeviceName(device: MicrophoneDevice): String {
        val typeName = when (device.type) {
            AudioDeviceInfo.TYPE_BUILTIN_MIC ->
                context.getString(R.string.label_microphone_device_type_builtin)

            AudioDeviceInfo.TYPE_WIRED_HEADSET ->
                context.getString(R.string.label_microphone_device_type_wired_headset)

            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_ACCESSORY,
            AudioDeviceInfo.TYPE_USB_HEADSET ->
                context.getString(R.string.label_microphone_device_type_usb)

            AudioDeviceInfo.TYPE_BLUETOOTH_SCO ->
                context.getString(R.string.label_microphone_device_type_bluetooth)

            else -> context.getString(R.string.label_microphone_device_type_other, device.type)
        }
        return if (device.address.isBlank()) typeName else "$typeName (${device.address})"
    }

    fun saveAudioSource(audioSource: SelectItem) = viewModelScope.launch {
        audioProcessingSettingsStore.audioSource.set(audioSource.key)
    }

    fun saveAudioMode(communicationMode: Boolean) = viewModelScope.launch {
        audioProcessingSettingsStore.audioMode.set(
            if (communicationMode) AudioManager.MODE_IN_COMMUNICATION else AudioManager.MODE_NORMAL
        )
    }

    fun saveSpeakerphone(speakerphone: Boolean) = viewModelScope.launch {
        audioProcessingSettingsStore.speakerphone.set(speakerphone)
    }

    fun saveMicrophoneDevice(microphoneDevice: MicrophoneDeviceItem) = viewModelScope.launch {
        audioProcessingSettingsStore.microphoneDevice.set(microphoneDevice.device)
    }

    fun validateMicrophoneGain(gain: Int?): String? =
        if (gain == null || gain < 0 || gain > MAX_MICROPHONE_GAIN_DB)
            context.getString(R.string.validation_microphone_gain_invalid, MAX_MICROPHONE_GAIN_DB)
        else null

    fun saveMicrophoneGain(gain: Int?) = viewModelScope.launch {
        if (validateMicrophoneGain(gain).isNullOrBlank()) {
            audioProcessingSettingsStore.microphoneGain.set(gain!!)
        } else {
            Timber.w("Cannot save invalid microphone gain: $gain")
        }
    }
}