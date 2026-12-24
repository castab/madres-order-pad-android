package com.madrestacoshop.orderpad.printing

import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The emulator's name for the computer that runs it. */
private const val HOST = "10.0.2.2"
private const val PORT = 9100

/**
 * Emulator testing only. The computer's `tools/print-bridge.ps1` relays raw
 * bytes between this app and the USB printer, so the emulator runs the same
 * [EscPosSession] that the tablet runs over its own USB port.
 */
class BridgePrinter(private val host: String = HOST, private val port: Int = PORT) : ReceiptPrinter {
    override val kind = PrinterKind.BRIDGE
    private val busy = Mutex()
    private val mutableState = MutableStateFlow(PrinterState.CHECKING)
    override val state = mutableState.asStateFlow()

    override suspend fun check(): PrinterState {
        if (!busy.tryLock()) return mutableState.value
        try {
            val next = withContext(Dispatchers.IO) { probe() }
            mutableState.value = next
            return next
        } finally {
            busy.unlock()
        }
    }

    override suspend fun requestAccess(): Boolean = check().link == PrinterLink.READY

    override suspend fun send(job: PaperJob): SendResult = busy.withLock {
        withContext(Dispatchers.IO) { transmit(job) }
    }

    private fun probe(): PrinterState = try {
        TcpBulkLink.open(host, port).use { link ->
            val status = EscPosSession(link).status()
            val message = when {
                link.dryRun -> "Bridge dry run: jobs are saved on the computer, not printed."
                status == null -> "Connected through the computer. No status reply."
                status.blocker != null -> status.blocker!!
                status.paperNearEnd -> "Ready. Paper is low."
                else -> "Ready."
            }
            PrinterState(PrinterLink.READY, message, status, "Printer via computer")
        }
    } catch (e: BridgeRefused) {
        PrinterState(PrinterLink.UNAVAILABLE, e.message.orEmpty())
    } catch (e: IOException) {
        PrinterState(PrinterLink.NOT_CONNECTED, "The print bridge isn't running. Start tools/print-bridge.ps1 on the computer.")
    }

    private fun transmit(job: PaperJob): SendResult {
        val link = try {
            TcpBulkLink.open(host, port)
        } catch (e: BridgeRefused) {
            return SendResult.Failed(FailureCode.PRINTER_BUSY, "${e.message} Nothing was sent.")
        } catch (e: IOException) {
            return SendResult.Failed(FailureCode.DISCONNECTED, "The print bridge isn't running. Nothing was sent.")
        }
        val result = link.use { EscPosSession(it).send(job) }
        return if (link.dryRun && result is SendResult.Accepted) {
            SendResult.Accepted("Bridge dry run: saved on the computer. Nothing is on paper.", confirmed = false, simulated = true)
        } else {
            result
        }
    }
}

private class BridgeRefused(message: String) : IOException(message)

/**
 * The bridge's line protocol, one connection per printer operation:
 * `W <length> <timeoutMs>` + bytes is answered with the count written, and
 * `R <max> <timeoutMs>` with the count read followed by those bytes.
 */
private class TcpBulkLink(
    private val socket: Socket,
    private val input: InputStream,
    private val output: OutputStream,
    override val canRead: Boolean,
    val dryRun: Boolean,
) : BulkLink, AutoCloseable {

    override fun write(data: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int = try {
        socket.soTimeout = timeoutMs + REPLY_GRACE_MS
        output.write("W $length $timeoutMs\n".toByteArray(Charsets.US_ASCII))
        output.write(data, offset, length)
        output.flush()
        readLine(input).toInt()
    } catch (e: IOException) {
        -1
    } catch (e: NumberFormatException) {
        -1
    }

    override fun read(buffer: ByteArray, timeoutMs: Int): Int = try {
        socket.soTimeout = timeoutMs + REPLY_GRACE_MS
        output.write("R ${buffer.size} $timeoutMs\n".toByteArray(Charsets.US_ASCII))
        output.flush()
        val count = readLine(input).toInt()
        var done = 0
        while (done < count) {
            val step = input.read(buffer, done, count - done)
            if (step < 0) throw IOException("closed")
            done += step
        }
        count
    } catch (e: IOException) {
        -1
    } catch (e: RuntimeException) {
        -1
    }

    override fun close() = socket.close()

    companion object {
        private const val CONNECT_TIMEOUT_MS = 2_000
        private const val REPLY_GRACE_MS = 5_000

        fun open(host: String, port: Int): TcpBulkLink {
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
                socket.tcpNoDelay = true
                socket.soTimeout = REPLY_GRACE_MS
                val input = BufferedInputStream(socket.getInputStream())
                val output = socket.getOutputStream()
                output.write("MOPB/1 OPEN\n".toByteArray(Charsets.US_ASCII))
                output.flush()
                val reply = readLine(input).split(' ', limit = 3)
                if (reply.size != 3 || reply[0] != "OK") {
                    throw BridgeRefused(reply.drop(1).joinToString(" ").ifBlank { "The bridge refused the connection." })
                }
                return TcpBulkLink(socket, input, output, canRead = reply[2] == "duplex", dryRun = reply[1] == "dryrun")
            } catch (e: IOException) {
                socket.close()
                throw e
            }
        }

        private fun readLine(input: InputStream): String {
            val line = StringBuilder()
            while (true) {
                val next = input.read()
                if (next < 0) throw IOException("closed")
                if (next == '\n'.code) return line.toString().trimEnd('\r')
                if (line.length > 500) throw IOException("oversized reply")
                line.append(next.toChar())
            }
        }
    }
}
