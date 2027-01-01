package com.madrestacoshop.orderpad.host

import com.madrestacoshop.orderpad.go.mobile.Mobile
import com.madrestacoshop.orderpad.go.mobile.USBPrinter
import com.madrestacoshop.orderpad.station.StationError
import com.madrestacoshop.orderpad.station.wireJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import com.madrestacoshop.orderpad.go.mobile.Host as GoHost

/** What this tablet prints on while it is its own station. */
@Serializable
data class PrinterChoice(val kind: Kind = Kind.NONE, val address: String = "") {
    @Serializable
    enum class Kind { NONE, USB, NETWORK, SIMULATED }
}

/** A tablet signed in to this one. */
@Serializable
data class HostDevice(val id: String, val name: String, val createdAt: Long = 0)

/**
 * The station running inside this app: the same program that otherwise runs on another
 * computer. Every call may block for a while, and may throw [StationError].
 */
interface HostEngine {
    /** Where this tablet reaches it. No other device can. */
    val address: String

    /** The station check. */
    val check: String

    /** Makes the one code that is shown, in place of the one before. */
    fun newCode(seconds: Int): String

    fun codeUnused(): Boolean

    fun cancelCode()

    fun devices(): List<HostDevice>

    fun signOut(deviceId: String)

    /** Waits for a print in progress. */
    fun usePrinter(choice: PrinterChoice)

    /** Looks at the printer now. Never prints. */
    fun printerChanged()

    fun share(port: Int)

    fun stopSharing()

    /** Waits for a print in progress. */
    fun stop()
}

/** Bytes to and from a USB printer. The station does the talking. */
interface UsbLink {
    /** Takes hold of the printer. Returns why it can't, in words for staff, or null. */
    fun open(): String?

    fun device(): String

    /** Whether the open printer is a Star, which has its own language, and not an Epson. */
    fun isStar(): Boolean

    /** Bytes transferred; zero or less when it failed. */
    fun write(data: ByteArray, timeoutMs: Int): Int

    fun read(timeoutMs: Int): ByteArray

    fun close()
}

/** Starts the station whose records are in [directory]. */
class GoEngine(directory: File, private val usb: UsbLink) : HostEngine {
    private val host: GoHost = refusing { Mobile.start(directory.path) }

    override val address: String = host.address()
    override val check: String = host.check()

    override fun newCode(seconds: Int): String = refusing { host.newCode(seconds.toLong()) }

    override fun codeUnused(): Boolean = host.codeUnused()

    override fun cancelCode() = host.cancelCode()

    override fun devices(): List<HostDevice> =
        refusing { wireJson.decodeFromString(ListSerializer(HostDevice.serializer()), host.devices()) }

    override fun signOut(deviceId: String) = refusing { host.signOut(deviceId) }

    override fun usePrinter(choice: PrinterChoice) = refusing {
        when (choice.kind) {
            PrinterChoice.Kind.NONE -> host.useNoPrinter()
            PrinterChoice.Kind.USB -> host.useUSBPrinter(Cable(usb))
            PrinterChoice.Kind.NETWORK -> host.useNetworkPrinter(choice.address)
            PrinterChoice.Kind.SIMULATED -> host.useSimulatedPrinter()
        }
    }

    override fun printerChanged() = host.printerChanged()

    override fun share(port: Int) = refusing { host.share(port.toLong()) }

    override fun stopSharing() = host.stopSharing()

    override fun stop() = host.stop()

    private class Cable(private val link: UsbLink) : USBPrinter {
        override fun open(): String = link.open().orEmpty()

        override fun device(): String = link.device()

        override fun star(): Boolean = link.isStar()

        override fun write(data: ByteArray, timeoutMs: Long): Long = link.write(data, timeoutMs.toInt()).toLong()

        override fun read(timeoutMs: Long): ByteArray = link.read(timeoutMs.toInt())

        override fun close() = link.close()
    }
}

/** The library throws plain exceptions, with a message. */
private fun <T> refusing(work: () -> T): T = try {
    work()
} catch (e: Exception) {
    throw StationError.Refused(e.message ?: "This device's own station had a problem.")
}
