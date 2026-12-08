package com.example.ava

import com.example.ava.esphome.microphone.applyGain
import com.example.ava.esphome.microphone.gainToMultiplier
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.assertEquals

class AudioGainTest {
    // Little-endian PCM in a buffer left in the default (big-endian) byte order,
    // like the buffer the microphone reads into.
    private fun pcm(vararg samples: Short): ByteBuffer =
        ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            samples.forEach { putShort(it) }
            flip()
            order(ByteOrder.BIG_ENDIAN)
        }

    private fun ByteBuffer.samples(): List<Short> {
        val shorts = duplicate().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return List(shorts.limit()) { shorts[it] }
    }

    @Test
    fun should_convert_decibels_to_multiplier() {
        assertEquals(1f, gainToMultiplier(0))
        assertEquals(2f, gainToMultiplier(6), 0.01f)
        assertEquals(10f, gainToMultiplier(20), 0.001f)
    }

    @Test
    fun should_multiply_samples() {
        val buffer = pcm(100, -100, 0, 1000)

        buffer.applyGain(4f)

        assertEquals(listOf<Short>(400, -400, 0, 4000), buffer.samples())
    }

    @Test
    fun should_clip_samples_to_16_bit_range() {
        val buffer = pcm(20000, -20000, Short.MAX_VALUE, Short.MIN_VALUE)

        buffer.applyGain(2f)

        assertEquals(
            listOf(Short.MAX_VALUE, Short.MIN_VALUE, Short.MAX_VALUE, Short.MIN_VALUE),
            buffer.samples()
        )
    }

    @Test
    fun should_only_change_samples_between_position_and_limit() {
        val buffer = pcm(100, 100, 100, 100)
        buffer.position(2)
        buffer.limit(6)

        buffer.applyGain(2f)

        assertEquals(2, buffer.position())
        assertEquals(6, buffer.limit())
        assertEquals(ByteOrder.BIG_ENDIAN, buffer.order())
        buffer.clear()
        assertEquals(listOf<Short>(100, 200, 200, 100), buffer.samples())
    }

    @Test
    fun should_not_change_samples_with_unity_gain() {
        val buffer = pcm(123, -456)

        buffer.applyGain(1f)

        assertEquals(listOf<Short>(123, -456), buffer.samples())
    }
}
