package com.madrestacoshop.orderpad.station

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PinningTest {
    /** The station announces the same ID: see auth_test.go. */
    @Test
    fun aStationIsLookedUpByTheStartOfItsKey() =
        assertEquals("69d2g1Qg6/+b/+6F", com.madrestacoshop.orderpad.host.stationId(keyPin("orderpad test key".toByteArray())))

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

    @Test
    fun anAddressIsAnIpAddressOrAHostname() {
        fun kept(typed: String) = stationUrl(typed)?.asAddress()

        assertEquals("192.168.1.20:8443", kept("192.168.1.20"))
        assertEquals("station.example.com:8443", kept("Station.Example.com"))
        assertEquals("[fd00::1]:9443", kept("[fd00::1]:9443"))
        // The port browsers leave out is kept, so it isn't mistaken for the usual one later.
        assertEquals("station.example.com:443", kept("https://station.example.com:443/"))
        assertEquals("station.example.com:443", kept(kept("station.example.com:443")!!))
    }
}
