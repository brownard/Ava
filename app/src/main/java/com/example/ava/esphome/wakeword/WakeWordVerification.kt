package com.example.ava.esphome.wakeword

/**
 * Whether Home Assistant currently verifies wake words on the server ("Next-generation voice",
 * HA 2026.12). While it does, the on-device wake word models can be much less strict, because
 * Home Assistant rejects false detections. This mirrors the Voice PE firmware
 * (esphome/home-assistant-voice-pe#653), which drops its cutoffs to 0.5/0.4/0.3 in this mode.
 */
object WakeWordVerification {
    /** Set when Home Assistant subscribes with the wake word audio flag. */
    @Volatile
    var active = false

    /** The wake words the Voice Support app can verify. Stop words keep their normal cutoff. */
    val verifiableIds = setOf("okay_nabu", "hey_jarvis", "hey_mycroft")

    /** Cutoff used while verification is active: the Voice PE's least sensitive setting. */
    const val RELAXED_CUTOFF = 0.5f

    /** The cutoff to use for a wake word right now. */
    fun cutoffFor(id: String, normalCutoff: Float) =
        if (active && id in verifiableIds) minOf(normalCutoff, RELAXED_CUTOFF) else normalCutoff
}
