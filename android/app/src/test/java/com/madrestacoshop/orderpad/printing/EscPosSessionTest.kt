package com.madrestacoshop.orderpad.printing

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A stand-in for the claimed USB interface, answering like a TM printer. */
private class FakeLink(override val canRead: Boolean = true) : BulkLink {
    var printer = 0x12
    var offline = 0x12
    var paper = 0x12
    var answersStatus = true

    /** Reply to GS r 1, or null to stay silent. */
    var confirmation: Int? = 0x00
    var maxPerWrite = Int.MAX_VALUE

    /** Payload bytes accepted before every further transfer fails. */
    var failAfter = Int.MAX_VALUE
    var clock = 0L
    val payload = ByteArrayOutputStream()
    var payloadWrites = 0
    var commands = 0
    private val replies = ArrayDeque<Int>()

    fun queueStale(vararg values: Int) = values.forEach { replies.add(it) }

    override fun write(data: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int {
        val chunk = data.copyOfRange(offset, offset + length)
        val status = (1..4).firstOrNull { chunk.contentEquals(EscPos.realtimeStatus(it)) }
        when {
            status != null -> {
                commands++
                if (answersStatus) replies.add(if (status == 1) printer else if (status == 2) offline else paper)
            }
            chunk.contentEquals(EscPos.TRANSMIT_PAPER_STATUS) -> confirmation?.let { replies.add(it) }
            // The standalone command sent before a status query.
            payload.size() == 0 && chunk.contentEquals(EscPos.DISABLE_AUTO_STATUS) -> commands++
            else -> {
                payloadWrites++
                val room = failAfter - payload.size()
                if (room <= 0) return -1
                val accepted = minOf(length, maxPerWrite, room)
                payload.write(data, offset, accepted)
                return accepted
            }
        }
        return length
    }

    override fun read(buffer: ByteArray, timeoutMs: Int): Int {
        val next = replies.removeFirstOrNull()
        if (next == null) {
            clock += timeoutMs
            return -1
        }
        buffer[0] = next.toByte()
        return 1
    }
}

private val job = PaperJob(
    listOf(PaperLine(listOf(Run("2 ASADA", bold = true))), PaperCut(compact = false)),
)
private val expected = EscPos.DISABLE_AUTO_STATUS + EscPos.encode(job)

private fun send(link: FakeLink, chunk: Int = 4096) =
    EscPosSession(link, SessionTiming(chunkBytes = chunk)) { link.clock }.send(job)

class EscPosSessionTest {
    @Test
    fun `a confirmed job is sent exactly once`() {
        val link = FakeLink()
        val result = send(link)
        assertEquals(true, (result as SendResult.Accepted).confirmed)
        assertArrayEquals(expected, link.payload.toByteArray())
    }

    @Test
    fun `repeated status checks send no print data`() {
        val link = FakeLink()
        val session = EscPosSession(link, SessionTiming()) { link.clock }
        repeat(20) { assertNotNull(session.status()) }
        assertEquals(0, link.payload.size())
        assertEquals(0, link.payloadWrites)
    }

    @Test
    fun `short writes continue from the bytes already written`() {
        val link = FakeLink().apply { maxPerWrite = 7 }
        assertTrue(send(link) is SendResult.Accepted)
        assertArrayEquals(expected, link.payload.toByteArray())
    }

    @Test
    fun `an open cover fails before any print data`() {
        val link = FakeLink().apply { offline = 0x16 }
        val result = send(link) as SendResult.Failed
        assertEquals(FailureCode.COVER_OPEN, result.code)
        assertEquals(0, link.payload.size())
    }

    @Test
    fun `paper out fails before any print data`() {
        val link = FakeLink().apply { paper = 0x72 }
        assertEquals(FailureCode.PAPER_OUT, (send(link) as SendResult.Failed).code)
        assertEquals(0, link.payload.size())
    }

    @Test
    fun `low paper does not block`() {
        val link = FakeLink().apply { paper = 0x1E }
        assertTrue(send(link) is SendResult.Accepted)
    }

    @Test
    fun `a failed transfer is unknown and never replayed`() {
        val link = FakeLink().apply { failAfter = 10 }
        val result = send(link, chunk = 8) as SendResult.Unknown
        assertEquals(FailureCode.TRANSPORT, result.code)
        assertEquals(10, link.payload.size())
        // Two good transfers, then the one that failed.
        assertEquals(3, link.payloadWrites)
        assertArrayEquals(expected.copyOf(10), link.payload.toByteArray())
    }

    @Test
    fun `a failure on the first transfer is still unknown`() {
        val link = FakeLink().apply { failAfter = 0 }
        assertTrue(send(link) is SendResult.Unknown)
        assertEquals(1, link.payloadWrites)
    }

    @Test
    fun `no confirmation is unknown`() {
        val link = FakeLink().apply { confirmation = null }
        assertEquals(FailureCode.TIMEOUT, (send(link) as SendResult.Unknown).code)
    }

    @Test
    fun `paper running out during the job is unknown`() {
        val link = FakeLink().apply { confirmation = 0x0C }
        assertEquals(FailureCode.PAPER_OUT, (send(link) as SendResult.Unknown).code)
    }

    @Test
    fun `a silent printer is accepted only as transferred`() {
        val link = FakeLink().apply { answersStatus = false }
        val result = send(link) as SendResult.Accepted
        assertEquals(false, result.confirmed)
        assertArrayEquals(expected, link.payload.toByteArray())
    }

    @Test
    fun `a write only interface asks nothing`() {
        val link = FakeLink(canRead = false)
        assertEquals(false, (send(link) as SendResult.Accepted).confirmed)
        assertEquals(0, link.commands)
        assertArrayEquals(expected, link.payload.toByteArray())
    }

    @Test
    fun `replies left over from earlier are drained before asking`() {
        val link = FakeLink().apply { queueStale(0x16, 0x16, 0x16) }
        assertTrue(send(link) is SendResult.Accepted)
    }

    @Test
    fun `status bytes are recognised`() {
        assertEquals(null, HardwareStatus.parse(0x00, 0x12, 0x12))
        assertEquals(false, HardwareStatus.parse(0x1A, 0x12, 0x12)!!.online)
        assertEquals("The printer is out of paper.", HardwareStatus.parse(0x12, 0x32, 0x12)!!.blocker)
        assertEquals(null, HardwareStatus.parse(0x12, 0x12, 0x1E)!!.blocker)
    }

    @Test
    fun `the job selects the code page and ends with a partial cut`() {
        val bytes = EscPos.encode(job).map { it.toInt() and 0xFF }
        assertEquals(listOf(0x1B, 0x40, 0x1B, 0x74, 0x10), bytes.take(5))
        val cut = listOf(0x0A, 0x1D, 0x56, 0x42, 0x10)
        assertTrue(bytes.windowed(cut.size).contains(cut))
    }
}
