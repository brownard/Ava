package com.example.ava.esphome.voiceassistant

import timber.log.Timber
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Keeps the last few seconds of microphone audio in memory and writes them to a WAV file when a
 * wake word fires, so that what set it off can be used to retrain the wake word model. Nothing is
 * written otherwise. Audio is 16 kHz mono 16 bit. Not thread safe.
 */
class WakeCapture(
    private val directory: File,
    seconds: Int = 3,
    private val maxFiles: Int = 200,
    private val quietMillis: Long = 3000
) {
    private val ring = ByteArray(SAMPLE_RATE * BYTES_PER_SAMPLE * seconds)
    private var next = 0
    private var filled = 0
    private var lastSaved: Long? = null

    fun clear() {
        next = 0
        filled = 0
    }

    /** Adds the audio between the buffer's position and limit, leaving the buffer as it was. */
    fun add(audio: ByteBuffer) {
        val data = audio.duplicate()
        if (data.remaining() > ring.size) data.position(data.limit() - ring.size)
        while (data.hasRemaining()) {
            val count = minOf(data.remaining(), ring.size - next)
            data.get(ring, next, count)
            next = (next + count) % ring.size
            filled = minOf(filled + count, ring.size)
        }
    }

    /**
     * Writes what is held, oldest first. A failure is logged, never thrown. One spoken wake word is
     * detected several times in a row, so calls soon after a save are ignored.
     */
    fun save(now: Date = Date()) {
        if (lastSaved?.let { now.time - it in 0 until quietMillis } == true) return
        lastSaved = now.time
        runCatching {
            directory.mkdirs()
            val name = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(now)
            val part = File(directory, "$name.part")
            part.outputStream().use { out ->
                out.write(header(filled))
                if (filled < ring.size) {
                    out.write(ring, 0, filled)
                } else {
                    out.write(ring, next, ring.size - next)
                    out.write(ring, 0, next)
                }
            }
            check(part.renameTo(File(directory, "$name.wav"))) { "could not rename $part" }
            // If nothing collects them, keep only the newest
            directory.listFiles { file -> file.name.endsWith(".wav") }
                ?.sortedBy { it.name }
                ?.dropLast(maxFiles)
                ?.forEach { it.delete() }
        }.onFailure { Timber.w(it, "Could not save the wake audio") }
    }

    private fun header(length: Int): ByteArray =
        ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36 + length)
            put("WAVEfmt ".toByteArray())
            putInt(16)
            putShort(1) // PCM
            putShort(1) // mono
            putInt(SAMPLE_RATE)
            putInt(SAMPLE_RATE * BYTES_PER_SAMPLE)
            putShort(BYTES_PER_SAMPLE.toShort())
            putShort(16)
            put("data".toByteArray())
            putInt(length)
        }.array()

    private companion object {
        const val SAMPLE_RATE = 16000
        const val BYTES_PER_SAMPLE = 2
    }
}
