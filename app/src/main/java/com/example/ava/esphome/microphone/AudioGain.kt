package com.example.ava.esphome.microphone

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Converts a gain in decibels to the multiplier to apply to audio samples.
 */
fun gainToMultiplier(gainDb: Int): Float = 10f.pow(gainDb / 20f)

/**
 * Multiplies, in place, the 16-bit little-endian PCM samples between the
 * buffer's position and limit by [multiplier], clipping them to the 16-bit range.
 * The buffer's position, limit and byte order are left unchanged.
 */
fun ByteBuffer.applyGain(multiplier: Float) {
    if (multiplier == 1f) return
    val samples = duplicate().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    for (i in 0 until samples.limit()) {
        val sample = (samples[i] * multiplier).roundToInt()
            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        samples.put(i, sample.toShort())
    }
}
