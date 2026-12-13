package com.example.ava.esphome.voiceassistant

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer
import java.util.Date

class WakeCaptureTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val second = 32000

    private fun audio(size: Int, start: Int) =
        ByteBuffer.wrap(ByteArray(size) { ((start + it) % 251).toByte() })

    private fun saved() = folder.root.listFiles()!!.sortedBy { it.name }

    @Test
    fun keeps_the_newest_second_in_order_and_leaves_the_buffer_alone() {
        val capture = WakeCapture(folder.root, seconds = 1)
        var written = 0
        repeat(40) {
            val chunk = audio(1234, written)
            capture.add(chunk)
            assertEquals(0, chunk.position())
            written += 1234
        }
        capture.save(Date(0))
        val bytes = saved().single().readBytes()
        assertEquals(44 + second, bytes.size)
        assertArrayEquals(audio(second, written - second).array(), bytes.copyOfRange(44, bytes.size))
    }

    @Test
    fun saves_only_what_it_has_heard_since_clear() {
        val capture = WakeCapture(folder.root, seconds = 1)
        capture.add(audio(500, 0))
        capture.clear()
        capture.add(audio(100, 7))
        capture.save(Date(0))
        val bytes = saved().single().readBytes()
        assertArrayEquals(audio(100, 7).array(), bytes.copyOfRange(44, bytes.size))
    }

    @Test
    fun saves_repeated_detections_of_one_wake_word_once() {
        val capture = WakeCapture(folder.root, seconds = 1)
        capture.add(audio(100, 0))
        listOf(10_000L, 10_060L, 10_900L, 12_999L).forEach { capture.save(Date(it)) }
        assertEquals(1, saved().size)
        capture.save(Date(13_000L))
        assertEquals(2, saved().size)
    }

    @Test
    fun drops_the_oldest_files_beyond_the_limit() {
        val capture = WakeCapture(folder.root, seconds = 1, maxFiles = 2)
        capture.add(audio(100, 0))
        listOf(10_000L, 20_000L, 30_000L).forEach { capture.save(Date(it)) }
        assertEquals(2, saved().size)
    }
}
