package com.madrestacoshop.orderpad.host

import org.junit.Assert.assertEquals
import org.junit.Test

private val bulkOut = UsbEndpointInfo(address = 0x01, isBulk = true, isIn = false)
private val bulkIn = UsbEndpointInfo(address = 0x82, isBulk = true, isIn = true)

private fun device(
    key: String,
    vendor: Int = EPSON_VENDOR_ID,
    name: String? = "TM-T88V",
    interfaceClass: Int = CLASS_PRINTER,
    endpoints: List<UsbEndpointInfo> = listOf(bulkOut, bulkIn),
    product: Int = 0x0202,
) = UsbDeviceInfo(key, vendor, product, name, listOf(UsbInterfaceInfo(0, interfaceClass, endpoints)))

private fun star(key: String = "star", interfaceClass: Int = CLASS_PRINTER) =
    device(key, STAR_VENDOR_ID, "Star TSP143IIIU", interfaceClass, product = STAR_TSP100_PRODUCT_ID)

private fun chosen(selection: UsbSelection) = (selection as UsbSelection.Chosen).target

class PrinterSelectorTest {
    @Test
    fun `the printer class and Epson's vendor class are both accepted`() {
        listOf(CLASS_PRINTER, CLASS_VENDOR).forEach {
            val target = chosen(selectPrinter(listOf(device("a", interfaceClass = it))))
            assertEquals(0x01, target.outAddress)
            assertEquals(0x82, target.inAddress)
        }
    }

    @Test
    fun `an interface without a status endpoint can still print`() {
        val target = chosen(selectPrinter(listOf(device("a", endpoints = listOf(bulkOut)))))
        assertEquals(null, target.inAddress)
    }

    @Test
    fun `nothing, another maker and an unusable device are told apart`() {
        assertEquals(UsbSelection.NoPrinter, selectPrinter(emptyList()))
        assertEquals(UsbSelection.NoPrinter, selectPrinter(listOf(device("kb", vendor = 1, interfaceClass = 3))))
        assertEquals(UsbSelection.Unknown, selectPrinter(listOf(device("other", vendor = 0x0A5F))))
        // Another line of Star's, with other commands.
        assertEquals(UsbSelection.Unknown, selectPrinter(listOf(device("tsp650", vendor = STAR_VENDOR_ID))))
        assertEquals(UsbSelection.Unsupported, selectPrinter(listOf(device("a", endpoints = listOf(bulkIn)))))
        assertEquals(UsbSelection.Unsupported, selectPrinter(listOf(device("a", interfaceClass = 3))))
    }

    @Test
    fun `a Star is chosen and told from an Epson`() {
        listOf(CLASS_PRINTER, CLASS_VENDOR).forEach {
            assertEquals(true, chosen(selectPrinter(listOf(star(interfaceClass = it)))).device.isStar)
        }
        assertEquals(false, chosen(selectPrinter(listOf(device("a")))).device.isStar)
    }

    @Test
    fun `with a Star and an Epson receipt printer attached neither is guessed`() {
        assertEquals(UsbSelection.Several(2), selectPrinter(listOf(device("a"), star())))
        assertEquals("star", chosen(selectPrinter(listOf(device("office", name = "ET-8550"), star()))).device.key)
    }

    @Test
    fun `the TM printer wins over other Epson devices, but two receipt printers are refused`() {
        val scanner = device("scan", name = "ET-8550", interfaceClass = CLASS_VENDOR)
        assertEquals("a", chosen(selectPrinter(listOf(scanner, device("a")))).device.key)
        assertEquals(UsbSelection.Several(2), selectPrinter(listOf(device("a"), device("b"))))
    }
}
