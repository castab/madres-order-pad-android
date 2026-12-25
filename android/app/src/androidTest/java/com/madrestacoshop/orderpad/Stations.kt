package com.madrestacoshop.orderpad

import androidx.test.platform.app.InstrumentationRegistry
import com.madrestacoshop.orderpad.station.AppInstaller
import com.madrestacoshop.orderpad.station.DeviceFiles
import com.madrestacoshop.orderpad.station.FakePairing
import com.madrestacoshop.orderpad.station.FakeStation
import com.madrestacoshop.orderpad.station.Station
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File
import java.util.UUID

/** A tablet signed in to a station in memory, with its own empty files. */
fun stationOver(
    fake: FakeStation,
    pairing: FakePairing = FakePairing(fake),
    installer: AppInstaller? = null,
): Station {
    val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
    return Station(
        pairing = pairing,
        files = DeviceFiles(File(cache, "station-${UUID.randomUUID()}")),
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        installer = installer,
    )
}
