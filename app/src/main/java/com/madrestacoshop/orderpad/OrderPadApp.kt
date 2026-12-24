package com.madrestacoshop.orderpad

import android.app.Application
import com.madrestacoshop.orderpad.data.OrderDatabase
import com.madrestacoshop.orderpad.data.OrderStore
import com.madrestacoshop.orderpad.printing.PrinterFactory
import com.madrestacoshop.orderpad.station.Station
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class OrderPadApp : Application() {
    /** Outlives every screen, so a print is never cancelled or restarted by one. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val station: Station by lazy {
        Station(
            store = OrderStore(OrderDatabase.open(this)),
            printer = PrinterFactory.create(this, scope),
            scope = scope,
        ).also { it.start() }
    }
}
