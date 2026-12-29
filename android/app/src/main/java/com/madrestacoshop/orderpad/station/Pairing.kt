package com.madrestacoshop.orderpad.station

import com.madrestacoshop.orderpad.host.Host
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl
import java.io.File
import java.io.IOException

/** A tablet's sign-in to one station. */
class Link(
    val address: String,
    /** Identifies the station by its key, whatever address it is at. */
    val station: String,
    val api: StationApi,
    /** The station is this tablet itself. */
    val own: Boolean = false,
)

interface Pairing {
    /** The sign-in this tablet holds, or null. Throws [StationError] when its own station can't start. */
    suspend fun current(): Link?

    /** Makes this tablet its own station. Throws [StationError] when that can't start. */
    suspend fun own(): Link

    /** Spends a sign-in code. Throws [StationError] when it doesn't work out. */
    suspend fun pair(address: String, check: String, code: String, deviceName: String): Link

    /** Finds the station this tablet is signed in to at another address. Throws [StationError] if it isn't there. */
    suspend fun move(address: String): Link

    /** Drops the sign-in, but not where the station was. */
    suspend fun forget()

    /** Where the station was when this tablet last knew, to sign in there again. */
    suspend fun lastAddress(): String?
}

/** Encrypts the token at rest. */
interface Secrets {
    fun seal(value: String): String

    /** Null when it can no longer be read. */
    fun open(sealed: String): String?
}

/** Without a token, only the address is still of use. */
@Serializable
data class StoredLink(
    val address: String,
    val pin: String = "",
    val token: String = "",
    /** What the station calls this tablet. Empty for sign-ins from before it was kept. */
    val deviceId: String = "",
)

@Serializable
private data class PairRequest(val code: String, val name: String)

@Serializable
private data class Health(val ok: Boolean = false)

@Serializable
private data class PairAnswer(val deviceId: String, val token: String)

private const val BAD_ADDRESS = "That address isn't valid. Use an IP address or a hostname, such as 192.168.1.20 or station.example.com."
private const val PRINTER_ADDRESS =
    "That is a receipt printer's address: port 9100 is for printing. Use the station's address."
private const val WRONG_CHECK =
    "The station check doesn't match, so nothing was sent. Compare it with the slip and check the address."
private const val NOT_THERE = "Can't reach the station at that address."
private const val CODE_LOST = "The station didn't answer. The code may be used up: print a new one and try again."

/** Raw printing. A printer puts whatever it is sent on paper, also the start of a TLS connection. */
private const val PRINTER_PORT = 9100

/** Where to look for a station. Throws [StationError] for an address that isn't to be contacted. */
private fun newAddress(input: String): HttpUrl {
    val url = stationUrl(input) ?: throw StationError.Refused(BAD_ADDRESS)
    if (url.port == PRINTER_PORT) throw StationError.Refused(PRINTER_ADDRESS)
    return url
}

/** The sign-in to one station, kept in the file [name]. */
class StationPairing(
    directory: File,
    private val secrets: Secrets,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    name: String = "station-link.json",
) {
    private val file = JsonFile(File(directory, name), StoredLink.serializer())

    private fun stored(): StoredLink? = try {
        file.read()
    } catch (e: IOException) {
        null
    }

    /** The sign-in held, or null. With [at], the station is at that address now. */
    suspend fun current(at: String? = null): Link? = withContext(io) {
        val stored = stored()?.takeIf { it.token.isNotEmpty() } ?: return@withContext null
        val url = stationUrl(at ?: stored.address) ?: return@withContext null
        val token = secrets.open(stored.token) ?: return@withContext null
        Link(url.asAddress(), stored.pin, HttpStationApi(url, token, stationClient(stored.pin)))
    }

    /** Whether this tablet was ever signed in here. */
    suspend fun used(): Boolean = withContext(io) { file.exists() }

    suspend fun deviceId(): String = withContext(io) { stored()?.deviceId.orEmpty() }

    suspend fun lastAddress(): String? =
        withContext(io) { stored()?.let { stationUrl(it.address) }?.asAddress() }

    suspend fun move(address: String): Link = withContext(io) {
        val url = newAddress(address)
        val stored = stored() ?: throw StationError.SignedOut()
        val token = secrets.open(stored.token) ?: throw StationError.SignedOut()
        // Only the station holding the pinned key can answer, and the token isn't sent to find out.
        val client = stationClient(stored.pin)
        try {
            Transport(client, url, token = null)
                .call("GET", url.newBuilder().addPathSegments("v1/health").build(), Health.serializer())
        } catch (e: StationError.NoAnswer) {
            throw if (e.message == StationError.UNREACHABLE) StationError.NoAnswer(e.sent, NOT_THERE) else e
        }
        try {
            file.write(stored.copy(address = url.asAddress()))
        } catch (e: IOException) {
            throw StationError.Refused("This tablet couldn't save the address.")
        }
        Link(url.asAddress(), stored.pin, HttpStationApi(url, token, client))
    }

    suspend fun pair(address: String, check: String, code: String, deviceName: String): Link =
        withContext(io) {
            val url = newAddress(address)
            // Nothing is sent until the key that answers matches the check on the slip.
            val key = try {
                readServerKey(url.host, url.port)
            } catch (e: IOException) {
                throw StationError.NoAnswer(false, NOT_THERE)
            }
            if (stationCheck(key) != normalizeCode(check)) throw StationError.Refused(WRONG_CHECK)

            val pin = keyPin(key)
            val client = stationClient(pin)
            val body = wireJson.encodeToString(PairRequest.serializer(), PairRequest(normalizeCode(code), deviceName))
            val answer = try {
                Transport(client, url, token = null)
                    .call("POST", url.newBuilder().addPathSegments("v1/pair").build(), PairAnswer.serializer(), body)
            } catch (e: StationError.NoAnswer) {
                throw if (e.sent) StationError.NoAnswer(true, CODE_LOST) else e
            }
            val shown = url.asAddress()
            try {
                file.write(StoredLink(shown, pin, secrets.seal(answer.token), answer.deviceId))
            } catch (e: IOException) {
                throw StationError.Refused("This tablet couldn't save the sign-in. Print a new code and try again.")
            }
            Link(shown, pin, HttpStationApi(url, answer.token, client))
        }

    suspend fun forget() = withContext(io) {
        val address = stored()?.address
        try {
            if (address == null) file.delete() else file.write(StoredLink(address))
        } catch (e: IOException) {
            file.delete()
        }
    }
}

/** Which station this tablet uses: its own, or one it joined. */
@Serializable
private data class StoredMode(val own: Boolean)

/**
 * Holds on to that choice. It never changes by itself: a tablet that a station signed out waits to
 * be told what to do, as its orders would otherwise end up in two places.
 */
class ChosenPairing(
    directory: File,
    private val joined: StationPairing,
    private val host: Host,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : Pairing {
    private val file = JsonFile(File(directory, "mode.json"), StoredMode.serializer())

    private suspend fun isOwn(): Boolean {
        val stored = withContext(io) {
            try {
                file.read()
            } catch (e: IOException) {
                null
            }
        }
        // From before there was a choice: a tablet that has a station keeps it.
        return stored?.own ?: !joined.used()
    }

    private suspend fun choose(own: Boolean) = withContext(io) {
        try {
            file.write(StoredMode(own))
        } catch (e: IOException) {
            throw StationError.Refused("This tablet couldn't save which station it uses.")
        }
    }

    override suspend fun current(): Link? = if (isOwn()) host.link() else joined.current()

    override suspend fun own(): Link {
        val link = host.link()
        try {
            choose(own = true)
        } catch (e: StationError) {
            host.stop()
            throw e
        }
        return link
    }

    override suspend fun pair(address: String, check: String, code: String, deviceName: String): Link {
        val link = joined.pair(address, check, code, deviceName)
        choose(own = false)
        host.stop()
        return link
    }

    override suspend fun move(address: String): Link = joined.move(address)

    override suspend fun forget() = if (isOwn()) host.forget() else joined.forget()

    override suspend fun lastAddress(): String? = joined.lastAddress()
}
