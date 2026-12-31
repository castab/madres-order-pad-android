package com.madrestacoshop.orderpad.host

/*
 * Chooses the receipt printer from the attached USB devices. A TM-T88V, like a
 * Star, may present the printer class (07) or its maker's own class (FF), depending
 * on its settings, which the app never changes. Epson's product IDs are not assumed.
 */

const val EPSON_VENDOR_ID = 0x04B8
const val STAR_VENDOR_ID = 0x0519

/** The TSP143IIIU, and some others of the TSP100 family that take the same commands. */
const val STAR_TSP100_PRODUCT_ID = 0x0003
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
) {
    val isEpson: Boolean get() = vendorId == EPSON_VENDOR_ID
    val isStar: Boolean get() = vendorId == STAR_VENDOR_ID && productId == STAR_TSP100_PRODUCT_ID
}

data class UsbPrinterTarget(
    val device: UsbDeviceInfo,
    val interfaceIndex: Int,
    val outAddress: Int,
    /** Null when the interface can't report status. */
    val inAddress: Int?,
)

sealed interface UsbSelection {
    data object NoPrinter : UsbSelection

    /** A printer-class device that this app can't talk to is attached. */
    data object Unknown : UsbSelection

    /** An Epson or Star device without a usable bulk interface. */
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
    val known = devices.filter { it.isEpson || it.isStar }
    var targets = known.mapNotNull(::target)
    if (targets.isEmpty()) {
        return when {
            known.isNotEmpty() -> UsbSelection.Unsupported
            devices.any { d -> d.interfaces.any { it.interfaceClass == CLASS_PRINTER } } -> UsbSelection.Unknown
            else -> UsbSelection.NoPrinter
        }
    }
    if (targets.size > 1) {
        // Epson's receipt printers are its "TM" line.
        val receipt = targets.filter {
            it.device.isStar || it.device.productName?.startsWith("TM", ignoreCase = true) == true
        }
        if (receipt.size == 1) targets = receipt else return UsbSelection.Several(targets.size)
    }
    return UsbSelection.Chosen(targets.single())
}
