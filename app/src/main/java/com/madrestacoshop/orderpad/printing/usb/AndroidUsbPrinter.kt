package com.madrestacoshop.orderpad.printing.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.madrestacoshop.orderpad.printing.BulkLink
import com.madrestacoshop.orderpad.printing.EscPosSession
import com.madrestacoshop.orderpad.printing.FailureCode
import com.madrestacoshop.orderpad.printing.PaperJob
import com.madrestacoshop.orderpad.printing.PrinterKind
import com.madrestacoshop.orderpad.printing.PrinterLink
import com.madrestacoshop.orderpad.printing.PrinterState
import com.madrestacoshop.orderpad.printing.ReceiptPrinter
import com.madrestacoshop.orderpad.printing.SendResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val ACTION_USB_PERMISSION = "com.madrestacoshop.orderpad.USB_PERMISSION"

/** The production printer: ESC/POS over Android's USB host API. */
class AndroidUsbPrinter(
    private val context: Context,
    private val scope: CoroutineScope,
) : ReceiptPrinter {
    private val manager = context.getSystemService(Context.USB_SERVICE) as UsbManager

    /** One USB operation at a time, so status probes stay out of active jobs. */
    private val usb = Mutex()
    private var permission: CompletableDeferred<Boolean>? = null

    private val mutableState = MutableStateFlow(PrinterState.CHECKING)
    override val state = mutableState.asStateFlow()
    override val kind = PrinterKind.USB

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == ACTION_USB_PERMISSION) {
                permission?.complete(intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false))
            }
            // Attach, detach and permission only refresh the status; nothing is ever sent.
            scope.launch { check() }
        }
    }

    init {
        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(ACTION_USB_PERMISSION)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    private fun devices(): Map<String, UsbDevice> = manager.deviceList.orEmpty()

    private fun describe(device: UsbDevice) = UsbDeviceInfo(
        key = device.deviceName,
        vendorId = device.vendorId,
        productId = device.productId,
        productName = device.productName,
        interfaces = (0 until device.interfaceCount).map { index ->
            val iface = device.getInterface(index)
            UsbInterfaceInfo(
                index = index,
                interfaceClass = iface.interfaceClass,
                endpoints = (0 until iface.endpointCount).map { e ->
                    val endpoint = iface.getEndpoint(e)
                    UsbEndpointInfo(
                        address = endpoint.address,
                        isBulk = endpoint.type == UsbConstants.USB_ENDPOINT_XFER_BULK,
                        isIn = endpoint.direction == UsbConstants.USB_DIR_IN,
                    )
                },
            )
        },
    )

    private fun select(): UsbSelection = selectPrinter(devices().values.map(::describe))

    override suspend fun check(): PrinterState {
        if (!usb.tryLock()) return mutableState.value
        try {
            val next = withContext(Dispatchers.IO) { probe() }
            mutableState.value = next
            return next
        } finally {
            usb.unlock()
        }
    }

    private fun probe(): PrinterState = when (val selection = select()) {
        UsbSelection.NoPrinter -> PrinterState(
            PrinterLink.NOT_CONNECTED,
            "No printer found. Check the USB cable and that the printer is on.",
        )
        UsbSelection.NotEpson -> PrinterState(
            PrinterLink.UNSUPPORTED,
            "A printer is attached, but it isn't an Epson. Nothing will be sent to it.",
        )
        UsbSelection.Unsupported -> PrinterState(
            PrinterLink.UNSUPPORTED,
            "The Epson device has no interface this app can print through.",
        )
        is UsbSelection.Several -> PrinterState(
            PrinterLink.MULTIPLE,
            "${selection.count} Epson printers are attached. Unplug all but the receipt printer.",
        )
        is UsbSelection.Chosen -> probe(selection.target)
    }

    private fun probe(target: UsbPrinterTarget): PrinterState {
        val name = target.device.productName ?: "Epson printer"
        val device = devices()[target.device.key]
            ?: return PrinterState(PrinterLink.NOT_CONNECTED, "The printer was unplugged.")
        if (!manager.hasPermission(device)) {
            return PrinterState(PrinterLink.PERMISSION_NEEDED, "Allow USB access to the printer.", device = name)
        }
        val link = open(device, target)
            ?: return PrinterState(
                PrinterLink.UNAVAILABLE,
                "The printer couldn't be opened. Close other printing apps, or replug the cable.",
                device = name,
            )
        return link.use {
            val status = EscPosSession(it).status()
            val message = when {
                status == null -> "Connected. This printer doesn't report status."
                status.blocker != null -> status.blocker!!
                status.paperNearEnd -> "Ready. Paper is low."
                else -> "Ready."
            }
            PrinterState(PrinterLink.READY, message, status, name)
        }
    }

    override suspend fun requestAccess(): Boolean {
        val target = (withContext(Dispatchers.IO) { select() } as? UsbSelection.Chosen)?.target ?: return false
        val device = devices()[target.device.key] ?: return false
        if (manager.hasPermission(device)) return true

        val waiting = CompletableDeferred<Boolean>()
        permission = waiting
        val intent = Intent(ACTION_USB_PERMISSION).setPackage(context.packageName)
        // The system fills in the result extras, so the intent must be mutable.
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        manager.requestPermission(device, PendingIntent.getBroadcast(context, 0, intent, flags))
        val granted = withTimeoutOrNull(60_000) { waiting.await() } ?: false
        check()
        return granted && manager.hasPermission(device)
    }

    override suspend fun send(job: PaperJob): SendResult = usb.withLock {
        withContext(Dispatchers.IO) { transmit(job) }
    }.also { scope.launch { check() } }

    private fun transmit(job: PaperJob): SendResult {
        val target = (select() as? UsbSelection.Chosen)?.target
            ?: return SendResult.Failed(FailureCode.DISCONNECTED, "No receipt printer is connected. Nothing was sent.")
        val device = devices()[target.device.key]
            ?: return SendResult.Failed(FailureCode.DISCONNECTED, "The printer was unplugged. Nothing was sent.")
        if (!manager.hasPermission(device)) {
            return SendResult.Failed(FailureCode.PERMISSION_DENIED, "USB access isn't allowed. Nothing was sent.")
        }
        val link = open(device, target)
            ?: return SendResult.Failed(FailureCode.PRINTER_BUSY, "The printer couldn't be opened. Nothing was sent.")
        return link.use {
            try {
                EscPosSession(it).send(job)
            } catch (e: RuntimeException) {
                SendResult.Unknown(FailureCode.TRANSPORT, "The USB connection broke. The ticket may have printed.")
            }
        }
    }

    private fun open(device: UsbDevice, target: UsbPrinterTarget): AndroidBulkLink? {
        val iface = device.getInterface(target.interfaceIndex)
        val endpoints = (0 until iface.endpointCount).map(iface::getEndpoint)
        val out = endpoints.firstOrNull { it.address == target.outAddress } ?: return null
        val input = endpoints.firstOrNull { it.address == target.inAddress }
        val connection = try {
            manager.openDevice(device)
        } catch (e: SecurityException) {
            null
        } ?: return null
        if (!connection.claimInterface(iface, true)) {
            connection.close()
            return null
        }
        return AndroidBulkLink(connection, iface, out, input)
    }
}

private class AndroidBulkLink(
    private val connection: UsbDeviceConnection,
    private val iface: UsbInterface,
    private val out: UsbEndpoint,
    private val input: UsbEndpoint?,
) : BulkLink, AutoCloseable {
    override val canRead = input != null

    override fun write(data: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int =
        connection.bulkTransfer(out, data, offset, length, timeoutMs)

    override fun read(buffer: ByteArray, timeoutMs: Int): Int =
        input?.let { connection.bulkTransfer(it, buffer, buffer.size, timeoutMs) } ?: -1

    override fun close() {
        connection.releaseInterface(iface)
        connection.close()
    }
}
