package com.madrestacoshop.orderpad.host

import android.annotation.SuppressLint
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.Executor

/**
 * A station that was heard of on the network. Anyone can claim a name or an [id], so it is only a
 * hint of where to look: the station's key decides.
 */
data class NearbyStation(val name: String, val address: String, val id: String)

/** Finds stations on the same network, and lets this tablet be found. */
interface Nearby {
    /** Hosts letting tablets join right now: all of them, each time that changes. */
    fun joinable(): Flow<List<NearbyStation>>

    /** Every host that shares, so that a tablet that joined can follow one to a new address. */
    fun sharing(): Flow<List<NearbyStation>>

    /** Says where this station is. With [joinable] it also shows in the lists of tablets looking for one. */
    fun advertise(name: String, id: String, port: Int, joinable: Boolean)

    fun stopAdvertising()

    /** Finds nothing. */
    object None : Nearby {
        override fun joinable(): Flow<List<NearbyStation>> = emptyFlow()
        override fun sharing(): Flow<List<NearbyStation>> = emptyFlow()
        override fun advertise(name: String, id: String, port: Int, joinable: Boolean) = Unit
        override fun stopAdvertising() = Unit
    }
}

/** The part of a station's pinned key that it is looked up by. */
fun stationId(pin: String): String = pin.take(16)

/** While sharing, for tablets that already joined. */
private const val SHARING = "_orderpad._tcp"

/** Besides that, only while a tablet can join. A second kind, as changes to the first arrive late or not at all. */
private const val JOINABLE = "_orderpad-join._tcp"
private const val ID = "id"
private const val NAME = "name"

/** The longest name that DNS allows a service. */
private const val NAME_BYTES = 63

/** [Nearby] over the network's own discovery (mDNS), built into Android. */
class NsdNearby(context: Context, private val main: Executor) : Nearby {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val advertised = mutableMapOf<String, NsdManager.RegistrationListener>()
    private var shown: List<Any>? = null

    override fun advertise(name: String, id: String, port: Int, joinable: Boolean) {
        val wanted = listOf(name, id, port)
        if (shown != wanted) stopAdvertising()
        shown = wanted
        register(SHARING, name, id, port)
        if (joinable) register(JOINABLE, name, id, port) else unregister(JOINABLE)
    }

    override fun stopAdvertising() {
        shown = null
        advertised.keys.toList().forEach(::unregister)
    }

    private fun register(type: String, name: String, id: String, port: Int) {
        if (type in advertised) return
        val info = NsdServiceInfo().apply {
            serviceType = type
            // A clash gets a number added, so the name as it was meant travels beside it.
            serviceName = name.shortened()
            this.port = port
            setAttribute(ID, id)
            setAttribute(NAME, name)
        }
        val listener = Registration()
        advertised[type] = listener
        nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
    }

    private fun unregister(type: String) {
        val listener = advertised.remove(type) ?: return
        // It throws if the registration had failed.
        runCatching { nsd.unregisterService(listener) }
    }

    private class Registration : NsdManager.RegistrationListener {
        override fun onServiceRegistered(info: NsdServiceInfo) = Unit
        override fun onRegistrationFailed(info: NsdServiceInfo, error: Int) = Unit
        override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
        override fun onUnregistrationFailed(info: NsdServiceInfo, error: Int) = Unit
    }

    override fun joinable() = discover(JOINABLE)

    override fun sharing() = discover(SHARING)

    private fun discover(type: String): Flow<List<NearbyStation>> = callbackFlow {
        val found = sortedMapOf<String, NearbyStation>()
        val names = mutableSetOf<String>()

        fun show(service: String, info: NsdServiceInfo?) {
            val station = info?.let(::station)
            if (station == null) found.remove(service) else if (service in names) found[service] = station
            trySend(found.values.toList())
        }

        val resolver = if (Build.VERSION.SDK_INT >= 34) Watching(::show) else OneByOne(this, ::show)
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) = main.execute {
                if (names.add(info.serviceName)) resolver.add(info)
            }

            override fun onServiceLost(info: NsdServiceInfo) = main.execute {
                names.remove(info.serviceName)
                resolver.remove(info.serviceName)
                show(info.serviceName, null)
            }

            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStopDiscoveryFailed(type: String, error: Int) = Unit
            override fun onStartDiscoveryFailed(type: String, error: Int) {
                // An address can still be typed.
                close()
            }
        }
        trySend(emptyList())
        nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
        awaitClose {
            runCatching { nsd.stopServiceDiscovery(listener) }
            names.toList().forEach(resolver::remove)
            names.clear()
        }
    }

    private interface Resolver {
        fun add(info: NsdServiceInfo)

        fun remove(name: String)
    }

    /** Hears of a service's address, and of each new one. */
    @RequiresApi(34)
    private inner class Watching(private val show: (String, NsdServiceInfo?) -> Unit) : Resolver {
        private val callbacks = mutableMapOf<String, NsdManager.ServiceInfoCallback>()

        override fun add(info: NsdServiceInfo) {
            val name = info.serviceName
            val callback = object : NsdManager.ServiceInfoCallback {
                override fun onServiceUpdated(updated: NsdServiceInfo) = show(name, updated)
                override fun onServiceLost() = show(name, null)
                override fun onServiceInfoCallbackRegistrationFailed(error: Int) = Unit
                override fun onServiceInfoCallbackUnregistered() = Unit
            }
            callbacks[name] = callback
            nsd.registerServiceInfoCallback(info, main, callback)
        }

        override fun remove(name: String) {
            callbacks.remove(name)?.let { runCatching { nsd.unregisterServiceInfoCallback(it) } }
        }
    }

    /** Older Android looks up one service at a time, and fails when asked for two. */
    @Suppress("DEPRECATION")
    private inner class OneByOne(
        private val scope: CoroutineScope,
        private val show: (String, NsdServiceInfo?) -> Unit,
    ) : Resolver {
        private val turn = Mutex()

        override fun add(info: NsdServiceInfo) {
            scope.launch {
                turn.withLock {
                    val answer = CompletableDeferred<NsdServiceInfo?>()
                    nsd.resolveService(info, object : NsdManager.ResolveListener {
                        override fun onServiceResolved(resolved: NsdServiceInfo) {
                            answer.complete(resolved)
                        }

                        override fun onResolveFailed(info: NsdServiceInfo, error: Int) {
                            answer.complete(null)
                        }
                    })
                    val resolved = answer.await()
                    main.execute { show(info.serviceName, resolved) }
                }
            }
        }

        override fun remove(name: String) = Unit
    }

    private fun station(info: NsdServiceInfo): NearbyStation? {
        val host = addresses(info).let { all -> all.firstOrNull { it is Inet4Address } ?: all.firstOrNull() }
        val text = host?.hostAddress ?: return null
        val id = info.attributes[ID]?.decodeToString() ?: return null
        val name = info.attributes[NAME]?.decodeToString() ?: info.serviceName
        return NearbyStation(cleanHostName(name), "${if (':' in text) "[$text]" else text}:${info.port}", id)
    }

    @SuppressLint("NewApi")
    @Suppress("DEPRECATION")
    private fun addresses(info: NsdServiceInfo): List<InetAddress> =
        if (Build.VERSION.SDK_INT >= 34) info.hostAddresses else listOfNotNull(info.host)
}

private fun String.shortened(): String {
    var text = this
    while (text.toByteArray().size > NAME_BYTES) text = text.dropLast(if (text.last().isLowSurrogate()) 2 else 1)
    return text
}

/** A name fit to show and to advertise, whoever chose it. */
fun cleanHostName(name: String): String =
    name.filterNot { it.isISOControl() || it.category == CharCategory.FORMAT }.trim().take(30).trim()
