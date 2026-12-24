package com.madrestacoshop.orderpad.printing

/** A blocking byte pipe to one claimed printer interface. */
interface BulkLink {
    val canRead: Boolean

    /** Bytes written, or zero or less on failure. */
    fun write(data: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int

    /** Bytes read into [buffer]; zero or less when nothing arrived in time. */
    fun read(buffer: ByteArray, timeoutMs: Int): Int
}

data class SessionTiming(
    val writeTimeoutMs: Int = 10_000,
    val statusTimeoutMs: Int = 800,
    /** Added to 10 ms for each millimetre of paper. */
    val confirmTimeoutMs: Int = 15_000,
    val sendDeadlineMs: Long = 90_000,
    /** Android limits one bulk transfer to 16 KB before API 28; stay well under. */
    val chunkBytes: Int = 4096,
)

/**
 * One job over a raw ESC/POS link.
 *
 * Evidence for "accepted": every byte was transferred, and, when the printer
 * answers status queries, it also answered `GS r 1` sent after the job, which it
 * only processes once everything before it has been processed. That is not
 * proof of what is on the paper.
 */
class EscPosSession(
    private val link: BulkLink,
    private val timing: SessionTiming = SessionTiming(),
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    /** The printer's status, or null when it doesn't answer. Prints nothing. */
    fun status(): HardwareStatus? {
        if (!link.canRead) return null
        drain()
        if (!writeCommand(EscPos.DISABLE_AUTO_STATUS)) return null
        val replies = intArrayOf(1, 2, 4).map { n ->
            if (!writeCommand(EscPos.realtimeStatus(n))) return null
            readByte(timing.statusTimeoutMs.toLong()) { true } ?: return null
        }
        return HardwareStatus.parse(replies[0], replies[1], replies[2])
    }

    fun send(job: PaperJob): SendResult {
        val status = status()
        status?.blocker?.let { reason ->
            val code = when {
                status.coverOpen -> FailureCode.COVER_OPEN
                status.paperOut -> FailureCode.PAPER_OUT
                else -> FailureCode.PRINTER_ERROR
            }
            return SendResult.Failed(code, "$reason Nothing was sent.")
        }

        val payload = EscPos.DISABLE_AUTO_STATUS + EscPos.encode(job)
        val deadline = nowMs() + timing.sendDeadlineMs
        var offset = 0
        while (offset < payload.size) {
            val length = minOf(timing.chunkBytes, payload.size - offset)
            val written = link.write(payload, offset, length, timing.writeTimeoutMs)
            // A failed or stalled transfer may have delivered bytes: never replay it.
            if (written <= 0 || written > length) {
                return SendResult.Unknown(
                    FailureCode.TRANSPORT,
                    "The connection failed while sending. The ticket may have printed, fully or partly.",
                )
            }
            offset += written
            if (offset < payload.size && nowMs() > deadline) {
                return SendResult.Unknown(FailureCode.TIMEOUT, "Sending took too long. Part of the ticket may have printed.")
            }
        }
        if (status == null) {
            return SendResult.Accepted(
                "All data reached the printer. It doesn't report status, so check the paper.",
                confirmed = false,
            )
        }
        return confirm(job)
    }

    private fun confirm(job: PaperJob): SendResult {
        val silent = SendResult.Unknown(
            FailureCode.TIMEOUT,
            "The printer did not confirm that it finished. The ticket may have printed, fully or partly.",
        )
        if (!writeCommand(EscPos.TRANSMIT_PAPER_STATUS)) return silent
        // GS r replies have bits 4 and 7 clear, unlike real-time status bytes.
        val reply = readByte(timing.confirmTimeoutMs + 10L * job.estimatedMm) { it and 0x90 == 0 } ?: return silent
        if (reply and 0x0C != 0) {
            return SendResult.Unknown(FailureCode.PAPER_OUT, "The printer ran out of paper. The ticket may be incomplete.")
        }
        return SendResult.Accepted("The printer processed the whole job.", confirmed = true)
    }

    private fun writeCommand(command: ByteArray): Boolean =
        link.write(command, 0, command.size, timing.writeTimeoutMs) == command.size

    private fun drain() {
        val buffer = ByteArray(64)
        repeat(32) { if (link.read(buffer, 10) <= 0) return }
    }

    private fun readByte(timeoutMs: Long, accept: (Int) -> Boolean): Int? {
        val buffer = ByteArray(64)
        val deadline = nowMs() + timeoutMs
        do {
            val count = link.read(buffer, minOf(timeoutMs, 250L).toInt())
            for (i in 0 until count) {
                val value = buffer[i].toInt() and 0xFF
                if (accept(value)) return value
            }
        } while (nowMs() < deadline)
        return null
    }
}
