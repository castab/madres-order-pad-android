package com.madrestacoshop.orderpad

import android.app.Application
import androidx.annotation.VisibleForTesting
import com.madrestacoshop.orderpad.station.AndroidInstaller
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
        get() = created ?: Station(
            pairing = StationPairing(filesDir, KeystoreSecrets()),
            files = DeviceFiles(filesDir),
            scope = scope,
            installer = AndroidInstaller(this),
        ).also {
            created = it
            it.start()
        }
        @VisibleForTesting set(value) {
            created = value
        }
}
