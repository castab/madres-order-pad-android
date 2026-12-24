package com.madrestacoshop.orderpad.printing

import java.io.ByteArrayOutputStream

/** ESC/POS encoding for the Epson TM-T88V. */
object EscPos {
    private const val ESC = 0x1B
    private const val GS = 0x1D
    private const val DLE = 0x10
    private const val EOT = 0x04
    private const val LF = 0x0A

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    /** ESC @, then WPC1252 (table 16) for English and Spanish accents. */
    val INITIALIZE: ByteArray get() = bytes(ESC, 0x40, ESC, 0x74, 0x10)

    /** GS a 0: no unsolicited status, so replies always answer our own question. */
    val DISABLE_AUTO_STATUS: ByteArray get() = bytes(GS, 0x61, 0x00)

    val PARTIAL_CUT: ByteArray get() = bytes(LF, GS, 0x56, 0x42, 0x10)
    val COMPACT_CUT: ByteArray get() = bytes(GS, 0x56, 0x42, 0x10)

    /** DLE EOT n: real-time status 1 (printer), 2 (offline cause) or 4 (paper). */
    fun realtimeStatus(n: Int): ByteArray = bytes(DLE, EOT, n)

    /** GS r 1: answered only after everything sent before it has been processed. */
    val TRANSMIT_PAPER_STATUS: ByteArray get() = bytes(GS, 0x72, 0x01)

    fun encode(job: PaperJob): ByteArray {
        val out = ByteArrayOutputStream()
        fun write(vararg values: Int) = out.write(bytes(*values))
        out.write(INITIALIZE)
        for (element in job.elements) {
            when (element) {
                is PaperCut -> {
                    out.write(if (element.compact) COMPACT_CUT else PARTIAL_CUT)
                    out.write(INITIALIZE)
                }
                is PaperLine -> {
                    write(ESC, 0x61, if (element.align == PaperAlign.CENTER) 1 else 0)
                    write(ESC, 0x4D, if (element.font == PaperFont.B) 1 else 0)
                    write(GS, 0x21, ((element.widthScale - 1) shl 4) or (element.heightScale - 1))
                    for (run in element.runs) {
                        write(ESC, 0x45, if (run.bold) 1 else 0)
                        if (run.inverse) write(GS, 0x42, 1)
                        out.write(PrinterText.encode(run.text))
                        if (run.inverse) write(GS, 0x42, 0)
                    }
                    write(LF)
                }
            }
        }
        return out.toByteArray()
    }
}

/** What the printer says about itself; absent entirely when it can't be asked. */
data class HardwareStatus(
    val online: Boolean,
    val coverOpen: Boolean,
    val paperOut: Boolean,
    val paperNearEnd: Boolean,
    val error: Boolean,
) {
    /** The first thing stopping a print, or null. Low paper never blocks. */
    val blocker: String?
        get() = when {
            coverOpen -> "The printer cover is open."
            paperOut -> "The printer is out of paper."
            error -> "The printer reports an error. Turn it off and on, then check it."
            !online -> "The printer is offline."
            else -> null
        }

    companion object {
        /** Parses the replies to DLE EOT 1, 2 and 4; null when they aren't status bytes. */
        fun parse(printer: Int, offline: Int, paper: Int): HardwareStatus? {
            // Every status byte has bit 1 and bit 4 set, bits 0 and 7 clear.
            if (listOf(printer, offline, paper).any { it and 0x93 != 0x12 }) return null
            return HardwareStatus(
                online = printer and 0x08 == 0,
                coverOpen = offline and 0x04 != 0,
                paperOut = paper and 0x60 == 0x60 || offline and 0x20 != 0,
                paperNearEnd = paper and 0x0C == 0x0C,
                error = offline and 0x40 != 0,
            )
        }
    }
}
