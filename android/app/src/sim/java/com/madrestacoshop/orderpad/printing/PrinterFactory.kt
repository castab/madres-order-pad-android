package com.madrestacoshop.orderpad.printing

import android.content.Context
import kotlinx.coroutines.CoroutineScope

/** The simulated build never touches a real printer, and says so on screen. */
object PrinterFactory {
    @Suppress("UNUSED_PARAMETER")
    fun create(context: Context, scope: CoroutineScope): ReceiptPrinter = SimulatedPrinter()
}
