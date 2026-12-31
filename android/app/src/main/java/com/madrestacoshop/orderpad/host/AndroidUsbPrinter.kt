package com.madrestacoshop.orderpad.host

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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val ACTION_USB_PERMISSION = "com.madrestacoshop.orderpad.USB_PERMISSION"

/** The receipt printer on this tablet's USB port, over Android's USB host API. */
class AndroidUsbPrinter(private val context: Context) : UsbPort {
    private val manager = context.getSystemService(Context.USB_SERVICE) as UsbManager

    private class Held(
        val connection: UsbDeviceConnection,
        val iface: UsbInterface,
        val out: UsbEndpoint,
        val input: UsbEndpoint?,
        val isStar: Boolean,
    )

    /** Set between [open] and [close], which the station calls in turn. */
    @Volatile private var held: Held? = null

    private val mutableState = MutableStateFlow(look())
    override val state = mutableState.asStateFlow()

    private val receiver = object : BroadcastReceiver() {
        // Attach, detach and permission only refresh the status; nothing is ever sent.
        override fun onReceive(context: Context, intent: Intent) {
            mutableState.value = look()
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

    private fun look(): UsbState {
        val target = (select() as? UsbSelection.Chosen)?.target ?: return UsbState()
        val device = devices()[target.device.key] ?: return UsbState()
        return UsbState(target.name, manager.hasPermission(device))
    }

    private val UsbPrinterTarget.name: String get() = device.productName?.trim()?.ifEmpty { null }
        ?: if (device.isStar) "Star printer" else "Epson printer"

    override fun requestAccess() {
        val target = (select() as? UsbSelection.Chosen)?.target ?: return
        val device = devices()[target.device.key] ?: return
        val intent = Intent(ACTION_USB_PERMISSION).setPackage(context.packageName)
        // The system fills in the result extras, so the intent must be mutable.
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        manager.requestPermission(device, PendingIntent.getBroadcast(context, 0, intent, flags))
    }

    override fun device(): String = mutableState.value.device ?: "USB"

    override fun open(): String? {
        val target = when (val selection = select()) {
            UsbSelection.NoPrinter -> return "No printer found. Check the USB cable and that the printer is on."
            UsbSelection.Unknown -> return "A printer is attached, but not one that this app works with."
            UsbSelection.Unsupported -> return "The attached printer has no interface this app can print through."
            is UsbSelection.Several -> return "${selection.count} printers are attached. Unplug all but the receipt printer."
            is UsbSelection.Chosen -> selection.target
        }
        val device = devices()[target.device.key] ?: return "The printer was unplugged."
        if (!manager.hasPermission(device)) return "USB access to the printer isn't allowed. Allow it in Order tools."
        // Every confirmation comes back this way.
        if (target.inAddress == null) return "This printer doesn't report its status, so it can't be used."
        held = hold(device, target)
            ?: return "The printer couldn't be opened. Close other printing apps, or replug the cable."
        return null
    }

    private fun hold(device: UsbDevice, target: UsbPrinterTarget): Held? {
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
        return Held(connection, iface, out, input, target.device.isStar)
    }

    override fun isStar(): Boolean = held?.isStar == true

    override fun write(data: ByteArray, timeoutMs: Int): Int =
        held?.run { connection.bulkTransfer(out, data, data.size, timeoutMs) } ?: -1

    override fun read(timeoutMs: Int): ByteArray {
        val from = held ?: return ByteArray(0)
        val buffer = ByteArray(from.input?.maxPacketSize ?: return ByteArray(0))
        val count = from.connection.bulkTransfer(from.input, buffer, buffer.size, timeoutMs)
        return buffer.copyOf(count.coerceAtLeast(0))
    }

    override fun close() {
        held?.run {
            connection.releaseInterface(iface)
            connection.close()
        }
        held = null
    }
}
