package com.example.ava

import com.example.ava.esphome.wakeword.WakeWordVerification
import org.junit.After
import org.junit.Test
import kotlin.test.assertEquals

class WakeWordVerificationTest {
    @After
    fun reset() {
        WakeWordVerification.active = false
    }

    @Test
    fun should_keep_normal_cutoff_when_not_verifying() {
        WakeWordVerification.active = false
        assertEquals(0.97f, WakeWordVerification.cutoffFor("hey_jarvis", 0.97f))
    }

    @Test
    fun should_relax_cutoff_of_verifiable_wake_words_when_verifying() {
        WakeWordVerification.active = true
        assertEquals(WakeWordVerification.RELAXED_CUTOFF, WakeWordVerification.cutoffFor("hey_jarvis", 0.97f))
    }

    @Test
    fun should_keep_cutoff_of_other_models_when_verifying() {
        WakeWordVerification.active = true
        // The stop word and wake words Home Assistant cannot verify keep their own cutoff
        assertEquals(0.97f, WakeWordVerification.cutoffFor("alexa", 0.97f))
        assertEquals(0.9f, WakeWordVerification.cutoffFor("stop", 0.9f))
    }
}
