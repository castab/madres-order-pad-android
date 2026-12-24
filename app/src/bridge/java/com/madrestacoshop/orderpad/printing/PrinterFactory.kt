package com.madrestacoshop.orderpad.printing

import android.content.Context
import kotlinx.coroutines.CoroutineScope

/** The emulator build prints through a small relay on the development computer. */
object PrinterFactory {
    @Suppress("UNUSED_PARAMETER")
    fun create(context: Context, scope: CoroutineScope): ReceiptPrinter = BridgePrinter()
}
