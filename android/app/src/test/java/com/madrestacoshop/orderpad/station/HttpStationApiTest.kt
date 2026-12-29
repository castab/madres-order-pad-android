package com.madrestacoshop.orderpad.station

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

private val VIEW = """
    {"menu":{"proteins":[{"id":"a","category":"PROTEIN","name":"Asada"}],"sides":[]},"nextNumber":4,
     "lastTicket":null,"lastTicketAttempts":[],"latestAttempt":null,"today":{"tacos":0,"byProtein":[]},
     "printer":{"kind":"NETWORK","link":"READY","message":"Ready.","hardware":null,"device":"10.0.0.2:9100"},
     "printing":false}
""".trimIndent()

private val CLOCK = Clock(1_798_000_000_000, "America/Chicago", -21_600)

/** Stands in for Android's keystore. */
private object Reversed : Secrets {
    override fun seal(value: String) = value.reversed()

    override fun open(sealed: String) = sealed.reversed()
}

class HttpStationApiTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val certificate = HeldCertificate.Builder().commonName("orderpad station").ecdsa256().build()
    private val server = MockWebServer()
    private val pin = keyPin(certificate.certificate.publicKey.encoded)
    private val check by lazy { stationCheck(certificate.certificate.publicKey.encoded) }

    @Before
    fun start() {
        server.useHttps(HandshakeCertificates.Builder().heldCertificate(certificate).build().sslSocketFactory())
        server.start()
    }

    @After
    fun stop() = server.close()

    // By number, as the certificate names no address: the pinned key is the identity.
    private val address get() = "https://127.0.0.1:${server.port}"

    private fun api(pinned: String = pin) = HttpStationApi(stationUrl(address)!!, "secret-token", stationClient(pinned))

    private fun answer(body: String, code: Int = 200) =
        server.enqueue(MockResponse.Builder().code(code).body(body).build())

    private inline fun <reified T : StationError> failure(work: () -> Unit): T {
        try {
            work()
        } catch (e: StationError) {
            assertTrue("$e", e is T)
            return e as T
        }
        fail("no failure")
        error("unreachable")
    }

    @Test
    fun sendsTheTokenAndReadsTheAnswer(): Unit = runBlocking {
        answer(VIEW)

        val view = api().state(CLOCK)

        assertEquals(4L, view.nextNumber)
        assertEquals("Asada", view.menu.proteins.single().name)
        val request = server.takeRequest()
        assertEquals("Bearer secret-token", request.headers["Authorization"])
        assertEquals("America/Chicago", request.url.queryParameter("zone"))
    }

    private fun events(body: String) = MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body(body)

    private val open = """{"enabled":true,"open":[],"done":[]}"""

    private val ready = """{"kind":"NETWORK","link":"READY","message":"Ready.","hardware":null,"device":""}"""

    private val devices = """{"devices":[{"id":"d1","name":"Counter"}]}"""

    @Test
    fun theStationIsHeardUntilTheStationHangsUp(): Unit = runBlocking {
        server.enqueue(events("event: ping\ndata: {}\n\nevent: queue\ndata: $open\n\nevent: printer\ndata: $ready\n\nevent: devices\ndata: $devices\n\n").build())

        val heard = mutableListOf<Live>()
        failure<StationError.NoAnswer> { runBlocking { api().live(CLOCK).collect { heard += it } } }

        assertEquals(
            listOf(
                Queue(enabled = true),
                PrinterState(PrinterLink.READY, "Ready.", PrinterKind.NETWORK),
                SignedIn(listOf(SignedInDevice("d1", "Counter"))),
            ),
            heard,
        )
        val request = server.takeRequest()
        assertEquals("Bearer secret-token", request.headers["Authorization"])
        assertEquals("/v1/events", request.url.encodedPath)
        assertEquals("-21600", request.url.queryParameter("offset"))
    }

    @Test
    fun aQueueThatCantBeHadSaysWhy(): Unit = runBlocking {
        answer("404 page not found", 404)
        answer("""{"error":{"code":"unauthorized","message":"no"}}""", 401)
        answer("""{"error":{"code":"problem","message":"The station is stopping."}}""", 503)
        server.enqueue(events("event: queue\ndata: {oops\n\n").build())

        // An older station: no queue, and no error either.
        assertEquals(emptyList<Live>(), api().live(CLOCK).toList())
        failure<StationError.SignedOut> { runBlocking { api().live(CLOCK).toList() } }
        assertEquals(
            "The station is stopping.",
            failure<StationError.NoAnswer> { runBlocking { api().live(CLOCK).toList() } }.message,
        )
        assertTrue(
            failure<StationError.NoAnswer> { runBlocking { api().live(CLOCK).toList() } }.message!!.contains("couldn't be read"),
        )
    }

    @Test
    fun aDifferentKeyIsRefusedBeforeAnythingIsSent(): Unit = runBlocking {
        val other = keyPin(HeldCertificate.Builder().ecdsa256().build().certificate.publicKey.encoded)

        val error = failure<StationError.NoAnswer> { runBlocking { api(other).state(CLOCK) } }

        assertEquals(false, error.sent)
        assertTrue(error.message!!.contains("isn't the one"))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun errorsSayWhetherAnythingCouldHaveHappened(): Unit = runBlocking {
        answer("""{"error":{"code":"refused","message":"A print is still in progress."}}""", 409)
        answer("""{"error":{"code":"unauthorized","message":"no"}}""", 401)
        answer("""{"error":{"code":"problem","message":"The station couldn't save or read its records."}}""", 500)

        assertEquals(
            "A print is still in progress.",
            failure<StationError.Refused> { runBlocking { api().resetTally() } }.message,
        )
        failure<StationError.SignedOut> { runBlocking { api().resetTally() } }
        assertTrue(failure<StationError.NoAnswer> { runBlocking { api().resetTally() } }.sent)
    }

    @Test
    fun aConnectionDroppedAfterTheRequestCountsAsSent(): Unit = runBlocking {
        server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.ShutdownConnection).build())

        assertTrue(failure<StationError.NoAnswer> { runBlocking { api().resolve("attempt-1") } }.sent)
    }

    @Test
    fun aStationThatIsNotThereWasSentNothing(): Unit = runBlocking {
        val gone = api()
        server.close()

        assertEquals(false, failure<StationError.NoAnswer> { runBlocking { gone.resetTally() } }.sent)
    }

    @Test
    fun theWrongStationCheckStopsSignInBeforeTheCodeLeaves(): Unit = runBlocking {
        val pairing = StationPairing(folder.root, Reversed)

        val error = failure<StationError.Refused> {
            runBlocking { pairing.pair(address, "AAAA-AAAA", "ABCDE-FGHJK", "Tablet") }
        }

        assertTrue(error.message!!.contains("nothing was sent"))
        assertEquals(0, server.requestCount)
        assertNull(pairing.current())
    }

    @Test
    fun signingInKeepsTheTokenSealedAndThePinnedKey(): Unit = runBlocking {
        val pairing = StationPairing(folder.root, Reversed)
        answer("""{"deviceId":"d1","token":"the-token"}""")
        answer(VIEW)

        // Typed as on the slip: dashes, spaces and lower case.
        val typed = "${check.take(4)}-${check.drop(4)}".lowercase()
        val link = pairing.pair(address, typed, "abcde-fghjk", "Counter tablet")

        assertEquals(pin, link.station)
        val request = server.takeRequest()
        assertEquals("""{"code":"ABCDEFGHJK","name":"Counter tablet"}""", request.body!!.utf8())
        assertNull(request.headers["Authorization"])
        assertTrue("the-token" !in File(folder.root, "station-link.json").readText())

        val again = StationPairing(folder.root, Reversed).current()
        assertNotNull(again)
        again!!.api.state(CLOCK)
        assertEquals("Bearer the-token", server.takeRequest().headers["Authorization"])
    }

    private suspend fun signedIn(): StationPairing {
        val pairing = StationPairing(folder.root, Reversed)
        answer("""{"deviceId":"d1","token":"the-token"}""")
        pairing.pair(address, check, "ABCDEFGHJK", "Tablet")
        server.takeRequest()
        return pairing
    }

    @Test
    fun theSameStationIsFollowedToAHostname(): Unit = runBlocking {
        val pairing = signedIn()
        answer("""{"ok":true,"version":"x"}""")
        answer(VIEW)

        val link = pairing.move("localhost:${server.port}")

        assertEquals("localhost:${server.port}", link.address)
        assertEquals(pin, link.station)
        val asked = server.takeRequest()
        assertEquals("/v1/health", asked.url.encodedPath)
        assertNull(asked.headers["Authorization"])
        val again = StationPairing(folder.root, Reversed).current()!!
        assertEquals("localhost:${server.port}", again.address)
        again.api.state(CLOCK)
        assertEquals("Bearer the-token", server.takeRequest().headers["Authorization"])
    }

    @Test
    fun anAddressWithoutThisStationIsNotKept(): Unit = runBlocking {
        val pairing = signedIn()
        val asked = server.requestCount
        val other = HeldCertificate.Builder().ecdsa256().build()
        MockWebServer().use { stranger ->
            stranger.useHttps(HandshakeCertificates.Builder().heldCertificate(other).build().sslSocketFactory())
            stranger.start()
            val wrong = failure<StationError.NoAnswer> { runBlocking { pairing.move("127.0.0.1:${stranger.port}") } }
            assertTrue(wrong.message!!.contains("isn't the one"))
            assertEquals(0, stranger.requestCount)
            stranger.close()
            val gone = failure<StationError.NoAnswer> { runBlocking { pairing.move("127.0.0.1:${stranger.port}") } }
            assertEquals("Can't reach the station at that address.", gone.message)
        }
        assertTrue(failure<StationError.Refused> { runBlocking { pairing.move("no good") } }.message!!.contains("isn't valid"))

        assertEquals("127.0.0.1:${server.port}", pairing.current()!!.address)
        assertEquals(asked, server.requestCount)
    }

    /** A printer would put the start of the TLS connection on paper. */
    @Test
    fun aPrintersAddressIsNeverContacted(): Unit = runBlocking {
        val pairing = signedIn()

        for (typed in listOf("127.0.0.1:9100", "https://127.0.0.1:9100/")) {
            val joining = failure<StationError.Refused> {
                runBlocking { pairing.pair(typed, check, "ABCDEFGHJK", "Tablet") }
            }
            assertTrue(joining.message!!.contains("printer's address"))
            val moving = failure<StationError.Refused> { runBlocking { pairing.move(typed) } }
            assertTrue(moving.message!!.contains("printer's address"))
        }

        assertEquals("127.0.0.1:${server.port}", pairing.current()!!.address)
    }

    @Test
    fun signingOutForgetsTheTokenButNotTheAddress(): Unit = runBlocking {
        val pairing = signedIn()

        pairing.forget()

        assertNull(pairing.current())
        assertEquals("127.0.0.1:${server.port}", pairing.lastAddress())
        val kept = File(folder.root, "station-link.json").readText()
        assertTrue("the-token".reversed() !in kept && pin !in kept)
    }

    @Test
    fun aRefusedCodeSaysWhy(): Unit = runBlocking {
        answer("""{"error":{"code":"bad_code","message":"That code isn't valid or has expired."}}""", 403)

        val error = failure<StationError.Refused> {
            runBlocking { StationPairing(folder.root, Reversed).pair(address, check, "ABCDEFGHJK", "Tablet") }
        }

        assertEquals("That code isn't valid or has expired.", error.message)
    }
}
