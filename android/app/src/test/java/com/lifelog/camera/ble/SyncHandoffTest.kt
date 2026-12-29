package com.lifelog.camera.ble

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class SyncHandoffTest {
    @Test fun zeroAndTruncatedMediaAreNotComplete() {
        val dir = Files.createTempDirectory("handoff-test").toFile()
        try {
            val h = SyncHandoff(dir)
            val zero = h.partialFile(101).apply { writeBytes(byteArrayOf()) }
            assertFalse(SyncHandoff.validMjpeg(zero, 0))
            assertFalse(h.prepare(SyncHandoff.Entry(101, 0, 10L, true, 5000), zero))
            zero.writeBytes(byteArrayOf(7,0,0,0,0xff.toByte(),0xd8.toByte()))
            assertFalse(SyncHandoff.validMjpeg(zero, zero.length()))
            assertTrue(h.pending().isEmpty())
        } finally { dir.deleteRecursively() }
    }
    @Test fun verifiedPayloadSurvivesRestartWithTimestampAndPendingRegistration() {
        val dir = Files.createTempDirectory("handoff-test").toFile()
        try {
            val h = SyncHandoff(dir)
            val data = byteArrayOf(5,0,0,0,0xff.toByte(),0xd8.toByte(),1,0xff.toByte(),0xd9.toByte())
            val partial = h.partialFile(102).apply { writeBytes(data) }
            val entry = SyncHandoff.Entry(102, data.size.toLong(), 1700000000000, true, 8000)
            assertTrue(h.prepare(entry, partial))
            assertFalse(partial.exists())
            val restarted = SyncHandoff(dir)
            assertEquals(listOf(entry), restarted.pending())
            assertArrayEquals(data, restarted.finalFile(102).readBytes())
            assertTrue(restarted.finalize(entry))
            restarted.completed(102)
            assertTrue(restarted.pending().isEmpty())
        } finally { dir.deleteRecursively() }
    }
    @Test fun acknowledgementNeverCrossesUncommittedEntry() {
        val ack = ContiguousAck(100)
        assertFalse(ack.commit(102))
        assertEquals(100L, ack.frontier)
        assertTrue(ack.commit(101))
        assertEquals(102L, ack.frontier)
        assertFalse(ack.commit(102))
    }
}
