package com.madrestacoshop.orderpad.printing

import android.content.Context
import com.madrestacoshop.orderpad.printing.usb.AndroidUsbPrinter
import kotlinx.coroutines.CoroutineScope

/** The production build prints over USB only. */
object PrinterFactory {
    fun create(context: Context, scope: CoroutineScope): ReceiptPrinter = AndroidUsbPrinter(context, scope)
}
