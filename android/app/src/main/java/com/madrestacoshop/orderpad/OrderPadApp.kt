package com.madrestacoshop.orderpad

import android.app.Application
import android.os.Build
import androidx.annotation.VisibleForTesting
import com.madrestacoshop.orderpad.host.AndroidServing
import com.madrestacoshop.orderpad.host.AndroidUsbPrinter
import com.madrestacoshop.orderpad.host.Host
import com.madrestacoshop.orderpad.host.NsdNearby
import com.madrestacoshop.orderpad.station.ChosenPairing
import com.madrestacoshop.orderpad.station.DeviceFiles
import com.madrestacoshop.orderpad.station.KeystoreSecrets
import com.madrestacoshop.orderpad.station.Station
import com.madrestacoshop.orderpad.station.StationPairing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class OrderPadApp : Application() {
    /** Outlives every screen, so a print is never cancelled or restarted by one. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var created: Station? = null

    var station: Station
        get() = created ?: open().also {
            created = it
            it.start()
        }
        @VisibleForTesting set(value) {
            created = value
        }

    private fun open(): Station {
        val secrets = KeystoreSecrets()
        val nearby = NsdNearby(this, mainExecutor)
        val host = Host(
            directory = filesDir,
            pairing = StationPairing(filesDir, secrets, name = "own-link.json"),
            usb = AndroidUsbPrinter(this),
            nearby = nearby,
            serving = AndroidServing(this),
            scope = scope,
            deviceName = Build.MODEL,
        )
        return Station(
            pairing = ChosenPairing(filesDir, StationPairing(filesDir, secrets), host),
            files = DeviceFiles(filesDir),
            scope = scope,
            host = host,
            nearby = nearby,
        )
    }
}
