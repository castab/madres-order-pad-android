package com.madrestacoshop.orderpad.host

import kotlinx.coroutines.flow.MutableStateFlow

/** The network around a tablet, as a test says it is. */
class FakeNearby : Nearby {
    val joinable = MutableStateFlow(emptyList<NearbyStation>())
    val sharing = MutableStateFlow(emptyList<NearbyStation>())

    /** What this tablet says of itself; null for nothing. */
    var advert: Advert? = null

    data class Advert(val name: String, val id: String, val port: Int, val joinable: Boolean)

    override fun joinable() = joinable

    override fun sharing() = sharing

    override fun advertise(name: String, id: String, port: Int, joinable: Boolean) {
        advert = Advert(name, id, port, joinable)
    }

    override fun stopAdvertising() {
        advert = null
    }
}
