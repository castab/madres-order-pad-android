package com.madrestacoshop.orderpad.printing.usb

/*
 * Chooses the receipt printer from the attached USB devices. A TM-T88V may
 * present the printer class (07) or Epson's vendor class (FF), depending on its
 * own settings, which the app never changes. Product IDs are not assumed.
 */

const val EPSON_VENDOR_ID = 0x04B8
const val CLASS_PRINTER = 0x07
const val CLASS_VENDOR = 0xFF

data class UsbEndpointInfo(val address: Int, val isBulk: Boolean, val isIn: Boolean)

data class UsbInterfaceInfo(val index: Int, val interfaceClass: Int, val endpoints: List<UsbEndpointInfo>)

data class UsbDeviceInfo(
    val key: String,
    val vendorId: Int,
    val productId: Int,
    val productName: String?,
    val interfaces: List<UsbInterfaceInfo>,
)

data class UsbPrinterTarget(
    val device: UsbDeviceInfo,
    val interfaceIndex: Int,
    val outAddress: Int,
    /** Null when the interface can't report status. */
    val inAddress: Int?,
)

sealed interface UsbSelection {
    data object NoPrinter : UsbSelection

    /** A printer-class device from another maker is attached. */
    data object NotEpson : UsbSelection

    /** An Epson device without a usable bulk interface. */
    data object Unsupported : UsbSelection

    data class Several(val count: Int) : UsbSelection

    data class Chosen(val target: UsbPrinterTarget) : UsbSelection
}

private fun target(device: UsbDeviceInfo): UsbPrinterTarget? {
    val options = device.interfaces.mapNotNull { iface ->
        if (iface.interfaceClass != CLASS_PRINTER && iface.interfaceClass != CLASS_VENDOR) return@mapNotNull null
        val out = iface.endpoints.firstOrNull { it.isBulk && !it.isIn } ?: return@mapNotNull null
        val input = iface.endpoints.firstOrNull { it.isBulk && it.isIn }
        iface to UsbPrinterTarget(device, iface.index, out.address, input?.address)
    }
    // Prefer an interface that can report status, then the standard class.
    return options.sortedWith(
        compareBy({ it.second.inAddress == null }, { it.first.interfaceClass != CLASS_PRINTER }),
    ).firstOrNull()?.second
}

fun selectPrinter(devices: List<UsbDeviceInfo>): UsbSelection {
    val epson = devices.filter { it.vendorId == EPSON_VENDOR_ID }
    var targets = epson.mapNotNull(::target)
    if (targets.isEmpty()) {
        return when {
            epson.isNotEmpty() -> UsbSelection.Unsupported
            devices.any { d -> d.interfaces.any { it.interfaceClass == CLASS_PRINTER } } -> UsbSelection.NotEpson
            else -> UsbSelection.NoPrinter
        }
    }
    if (targets.size > 1) {
        // Receipt printers are Epson's "TM" line.
        val receipt = targets.filter { it.device.productName?.startsWith("TM", ignoreCase = true) == true }
        if (receipt.size == 1) targets = receipt else return UsbSelection.Several(targets.size)
    }
    return UsbSelection.Chosen(targets.single())
}
