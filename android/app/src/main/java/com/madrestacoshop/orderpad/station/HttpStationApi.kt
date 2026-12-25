package com.madrestacoshop.orderpad.station

import com.madrestacoshop.orderpad.domain.ChoiceCategory
import com.madrestacoshop.orderpad.domain.Menu
import com.madrestacoshop.orderpad.printing.PaperJob
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.serializer
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.EventListener
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

private const val DEFAULT_PORT = 8443
private val JSON = "application/json; charset=utf-8".toMediaType()

/** Calls that wait on the printer get longer than those that only read records. */
private const val PRINT_SECONDS = 60L
private const val QUICK_SECONDS = 10L

/** The app package is large. The station gives up on sending it after as long. */
private const val DOWNLOAD_SECONDS = 180L

/** The station says something at least every 15 seconds, so by then the connection is dead. */
private const val SILENCE_SECONDS = 45L

private const val UNREADABLE = "The station's answer couldn't be read."
private const val WRONG_STATION = "The station at this address isn't the one this tablet signed in to."

/** The address as typed: "192.168.8.1", with or without https:// and a port. */
fun stationUrl(input: String): HttpUrl? {
    var text = input.trim().trimEnd('/')
    if ("://" !in text) text = "https://$text"
    val url = text.toHttpUrlOrNull() ?: return null
    if (!url.isHttps || url.encodedPath != "/" || url.query != null || url.fragment != null) return null
    if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
    val typedPort = Regex(":\\d+$").containsMatchIn(text.substringAfter("://"))
    return if (typedPort) url else url.newBuilder().port(DEFAULT_PORT).build()
}

/** A client that talks only to the station holding the pinned key. */
fun stationClient(pin: String): OkHttpClient {
    val tls = pinnedTls(pin)
    return OkHttpClient.Builder()
        .sslSocketFactory(tls.socketFactory, tls.trustManager)
        .hostnameVerifier(tls.hostnames)
        .connectTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .readTimeout(PRINT_SECONDS, TimeUnit.SECONDS)
        // Shorter than the station's own idle timeout, so dead connections aren't reused.
        .connectionPool(ConnectionPool(2, 30, TimeUnit.SECONDS))
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
}

@Serializable
private data class ErrorBody(val error: Detail) {
    @Serializable
    data class Detail(val code: String = "", val message: String = "")
}

/** Sends one request and turns every way it can fail into a [StationError]. */
internal class Transport(
    private val client: OkHttpClient,
    private val base: HttpUrl,
    private val token: String?,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    fun url(vararg segments: String): HttpUrl.Builder =
        base.newBuilder().apply { segments.forEach { addPathSegment(it) } }

    suspend fun <T> call(
        method: String,
        url: HttpUrl,
        answer: KSerializer<T>,
        body: String? = null,
        seconds: Long = QUICK_SECONDS,
    ): T = withContext(io) {
        // Set once any of the request has left, after which the station may have acted.
        var sent = false
        val quick = client.newBuilder()
            .callTimeout(seconds, TimeUnit.SECONDS)
            .eventListener(object : EventListener() {
                override fun requestHeadersStart(call: Call) {
                    sent = true
                }
            })
            .build()
        val request = Request.Builder().url(url).apply {
            if (token != null) header("Authorization", "Bearer $token")
            val content = body ?: if (method == "POST") "{}" else null
            method(method, content?.toRequestBody(JSON))
        }.build()
        try {
            quick.newCall(request).execute().use { response ->
                val text = response.body.string()
                if (response.isSuccessful) return@use wireJson.decodeFromString(answer, text)
                throw failure(response.code, text)
            }
        } catch (e: SSLException) {
            throw StationError.NoAnswer(sent, if (sent) StationError.UNREACHABLE else WRONG_STATION)
        } catch (e: IOException) {
            throw StationError.NoAnswer(sent)
        } catch (e: SerializationException) {
            throw StationError.NoAnswer(true, UNREADABLE)
        } catch (e: IllegalArgumentException) {
            throw StationError.NoAnswer(true, UNREADABLE)
        }
    }

    /** Saves a large answer to [into] as it arrives, rather than holding it in memory. */
    suspend fun download(url: HttpUrl, into: File): Unit = withContext(io) {
        val patient = client.newBuilder().callTimeout(DOWNLOAD_SECONDS, TimeUnit.SECONDS).build()
        val request = Request.Builder().url(url).header("Authorization", "Bearer $token").build()
        try {
            patient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw failure(response.code, response.body.string())
                into.outputStream().use { response.body.byteStream().copyTo(it) }
            }
        } catch (e: IOException) {
            throw StationError.NoAnswer(true)
        }
    }

    private fun failure(code: Int, body: String): StationError {
        val message = runCatching { wireJson.decodeFromString(ErrorBody.serializer(), body).error.message }
            .getOrNull().orEmpty()
        return when (code) {
            401 -> StationError.SignedOut()
            in 400..499 -> StationError.Refused(message.ifEmpty { "The station refused that request." })
            else -> StationError.NoAnswer(true, message.ifEmpty { "The station had a problem." })
        }
    }

    /**
     * Listens to server-sent events named [event] until the connection is lost, which is an error.
     * Ends quietly when the station doesn't know the address.
     */
    fun <T> events(url: HttpUrl, contents: Map<String, KSerializer<out T>>): Flow<T> = callbackFlow {
        val listening = client.newBuilder().readTimeout(SILENCE_SECONDS, TimeUnit.SECONDS).build()
        val request = Request.Builder().url(url).header("Authorization", "Bearer $token").build()
        val source = EventSources.createFactory(listening).newEventSource(
            request,
            object : EventSourceListener() {
                override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                    val content = contents[type] ?: return
                    val value = try {
                        wireJson.decodeFromString(content, data)
                    } catch (e: IllegalArgumentException) {
                        close(StationError.NoAnswer(true, UNREADABLE))
                        return
                    }
                    trySend(value)
                }

                override fun onClosed(eventSource: EventSource) {
                    close(StationError.NoAnswer(true))
                }

                override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                    val refused = response?.takeUnless { it.isSuccessful }
                    when {
                        refused?.code == 404 -> close()
                        refused != null ->
                            close(failure(refused.code, runCatching { refused.body.string() }.getOrDefault("")))
                        else -> close(StationError.NoAnswer(true))
                    }
                }
            },
        )
        awaitClose { source.cancel() }
        // None may be dropped: a later event can be about something else.
    }.buffer(Channel.UNLIMITED).flowOn(io)
}

@Serializable
private data class Empty(val ok: Boolean = true)

@Serializable
private data class Printing(val printed: Int = 0)

@Serializable
private data class Choice(val category: ChoiceCategory? = null, val name: String)

@Serializable
private data class Move(val offset: Int)

@Serializable
private data class Count(val count: Int)

@Serializable
private data class Enabled(val enabled: Boolean)

@Serializable
private data class Tickets(val ticketIds: List<String>)

@Serializable
private data class Checked(val checkedOutput: Boolean)

@Serializable
private data class Attempted(val attemptId: String)

@Serializable
private data class Simulation(val mode: SimulatedMode)

class HttpStationApi(address: HttpUrl, token: String, client: OkHttpClient) : StationApi {
    private val http = Transport(client, address, token)

    private fun <T> encode(serializer: KSerializer<T>, value: T): String = wireJson.encodeToString(serializer, value)

    private fun path(vararg segments: String) = http.url("v1", *segments).build()

    private suspend fun post(vararg segments: String, body: String? = null) {
        http.call("POST", path(*segments), Empty.serializer(), body)
    }

    private fun HttpUrl.Builder.at(clock: Clock): HttpUrl = this
        .addQueryParameter("at", clock.at.toString())
        .addQueryParameter("zone", clock.zone)
        .addQueryParameter("offset", clock.utcOffsetSeconds.toString())
        .build()

    override suspend fun state(clock: Clock, checkPrinter: Boolean): StationView = http.call(
        "GET",
        http.url("v1", "state").apply { if (checkPrinter) addQueryParameter("check", "true") }.at(clock),
        StationView.serializer(),
    )

    override suspend fun submit(request: SubmitRequest): Printed = http.call(
        "POST", path("orders"), Printed.serializer(), encode(SubmitRequest.serializer(), request), PRINT_SECONDS,
    )

    override suspend fun resolve(attemptId: String): Resolved = http.call(
        "POST", path("orders", "resolve"), Resolved.serializer(), encode(Attempted.serializer(), Attempted(attemptId)),
    )

    override suspend fun reprint(ticketId: String, request: ReprintRequest): Printed = http.call(
        "POST", path("orders", ticketId, "reprint"), Printed.serializer(),
        encode(ReprintRequest.serializer(), request), PRINT_SECONDS,
    )

    override suspend fun recent(): List<SavedOrder> =
        http.call("GET", path("orders"), RecentOrders.serializer()).orders

    override fun live(clock: Clock): Flow<Live> = http.events(
        http.url("v1", "events").at(clock),
        mapOf("queue" to Queue.serializer(), "printer" to PrinterState.serializer()),
    )

    override suspend fun setQueueEnabled(enabled: Boolean) {
        http.call("PUT", path("queue"), Empty.serializer(), encode(Enabled.serializer(), Enabled(enabled)))
    }

    override suspend fun markDone(ticketIds: List<String>) =
        post("queue", "done", body = encode(Tickets.serializer(), Tickets(ticketIds)))

    override suspend fun reopen(ticketIds: List<String>) =
        post("queue", "reopen", body = encode(Tickets.serializer(), Tickets(ticketIds)))

    override suspend fun paper(ticketId: String, reprint: Boolean, customerCopy: Boolean): PaperJob = http.call(
        "GET",
        http.url("v1", "orders", ticketId, "paper")
            .addQueryParameter("reprint", reprint.toString())
            .addQueryParameter("customerCopy", customerCopy.toString())
            .build(),
        PaperJob.serializer(),
    )

    override suspend fun preview(request: PreviewRequest): PaperJob =
        http.call("POST", path("preview"), PaperJob.serializer(), encode(PreviewRequest.serializer(), request))

    override suspend fun acknowledge(attemptId: String, checkedOutput: Boolean) = post(
        "attempts", attemptId, "acknowledge", body = encode(Checked.serializer(), Checked(checkedOutput)),
    )

    override suspend fun testPrint(clock: Clock): Outcome = http.call(
        "POST", path("printer", "test"), Outcome.serializer(), encode(Clock.serializer(), clock), PRINT_SECONDS,
    )

    override suspend fun printCodes(count: Int): Int = http.call(
        "POST", path("codes"), Printing.serializer(), encode(Count.serializer(), Count(count)), PRINT_SECONDS,
    ).printed

    override suspend fun addChoice(category: ChoiceCategory, name: String): Menu = http.call(
        "POST", path("menu", "choices"), Menu.serializer(), encode(Choice.serializer(), Choice(category, name)),
    )

    override suspend fun renameChoice(id: String, name: String): Menu = http.call(
        "PATCH", path("menu", "choices", id), Menu.serializer(), encode(Choice.serializer(), Choice(name = name)),
    )

    override suspend fun removeChoice(id: String): Menu =
        http.call("DELETE", path("menu", "choices", id), Menu.serializer())

    override suspend fun moveChoice(id: String, offset: Int): Menu = http.call(
        "POST", path("menu", "choices", id, "move"), Menu.serializer(), encode(Move.serializer(), Move(offset)),
    )

    override suspend fun resetTally() = post("tally", "reset")

    override suspend fun resetNumbers() = post("numbers", "reset")

    override suspend fun simulate(mode: SimulatedMode) =
        post("sim", body = encode(Simulation.serializer(), Simulation(mode)))

    override suspend fun downloadApp(into: File) = http.download(path("app", "apk"), into)

    override suspend fun unpair() = post("unpair")
}
