package com.madrestacoshop.orderpad.station

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException

/** A tablet's sign-in to one station. */
class Link(
    val address: String,
    /** Identifies the station by its key, whatever address it is at. */
    val station: String,
    val api: StationApi,
)

interface Pairing {
    /** The sign-in this tablet holds, or null. */
    suspend fun current(): Link?

    /** Spends a sign-in code. Throws [StationError] when it doesn't work out. */
    suspend fun pair(address: String, check: String, code: String, deviceName: String): Link

    suspend fun forget()
}

/** Encrypts the token at rest. */
interface Secrets {
    fun seal(value: String): String

    /** Null when it can no longer be read. */
    fun open(sealed: String): String?
}

@Serializable
data class StoredLink(val address: String, val pin: String, val token: String)

@Serializable
private data class PairRequest(val code: String, val name: String)

@Serializable
private data class PairAnswer(val deviceId: String, val token: String)

private const val BAD_ADDRESS = "That station address isn't valid. It looks like 192.168.8.1:8443."
private const val WRONG_CHECK =
    "The station check doesn't match, so nothing was sent. Compare it with the slip and check the address."
private const val CODE_LOST = "The station didn't answer. The code may be used up: print a new one and try again."

class StationPairing(
    directory: File,
    private val secrets: Secrets,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : Pairing {
    private val file = JsonFile(File(directory, "station-link.json"), StoredLink.serializer())

    override suspend fun current(): Link? = withContext(io) {
        val stored = try {
            file.read()
        } catch (e: IOException) {
            null
        } ?: return@withContext null
        val url = stationUrl(stored.address) ?: return@withContext null
        val token = secrets.open(stored.token) ?: return@withContext null
        Link(stored.address, stored.pin, HttpStationApi(url, token, stationClient(stored.pin)))
    }

    override suspend fun pair(address: String, check: String, code: String, deviceName: String): Link =
        withContext(io) {
            val url = stationUrl(address) ?: throw StationError.Refused(BAD_ADDRESS)
            // Nothing is sent until the key that answers matches the check on the slip.
            val key = try {
                readServerKey(url.host, url.port)
            } catch (e: IOException) {
                throw StationError.NoAnswer(false, "Can't reach the station at that address.")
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
            val shown = url.toString().trimEnd('/')
            try {
                file.write(StoredLink(shown, pin, secrets.seal(answer.token)))
            } catch (e: IOException) {
                throw StationError.Refused("This tablet couldn't save the sign-in. Print a new code and try again.")
            }
            Link(shown, pin, HttpStationApi(url, answer.token, client))
        }

    override suspend fun forget() = withContext(io) { file.delete() }
}
