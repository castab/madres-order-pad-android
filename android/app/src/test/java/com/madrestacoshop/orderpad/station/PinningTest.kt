package com.madrestacoshop.orderpad.station

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PinningTest {
    /** The same vector server/internal/auth computes: the two must agree. */
    @Test
    fun theStationCheckMatchesTheStations() {
        assertEquals("A59UGYZA", stationCheck("orderpad test public key".toByteArray()))
    }

    @Test
    fun addressesAreHttpsWithTheStationsPortByDefault() {
        assertEquals("https://192.168.8.1:8443/", stationUrl(" 192.168.8.1 ").toString())
        assertEquals("https://10.0.2.2:18443/", stationUrl("https://10.0.2.2:18443/").toString())
        assertNull(stationUrl("http://192.168.8.1"))
        assertNull(stationUrl("192.168.8.1/admin"))
        assertNull(stationUrl("user@192.168.8.1"))
        assertNull(stationUrl("not an address"))
    }
}
