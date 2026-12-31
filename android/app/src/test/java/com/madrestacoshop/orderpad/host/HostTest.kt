package com.madrestacoshop.orderpad.host

import com.madrestacoshop.orderpad.station.ChosenPairing
import com.madrestacoshop.orderpad.station.Secrets
import com.madrestacoshop.orderpad.station.StationError
import com.madrestacoshop.orderpad.station.StationPairing
import com.madrestacoshop.orderpad.station.keyPin
import com.madrestacoshop.orderpad.station.stationCheck
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

private object Plain : Secrets {
    override fun seal(value: String) = value
    override fun open(sealed: String) = sealed
}

private class FakeUsb : UsbPort {
    override val state = MutableStateFlow(UsbState())
    var asked = 0

    override fun requestAccess() {
        asked++
    }

    override fun open(): String? = null
    override fun device() = "USB"
    override fun isStar() = false
    override fun write(data: ByteArray, timeoutMs: Int) = data.size
    override fun read(timeoutMs: Int) = ByteArray(0)
    override fun close() = Unit
}

private class FakeServing : Serving {
    var on = false

    override fun start() {
        on = true
    }

    override fun stop() {
        on = false
    }

    override fun addresses() = listOf("192.0.2.7")
}

/** The host's own rules, over a station that only knows how to sign a tablet in. */
@OptIn(ExperimentalCoroutinesApi::class)
class HostTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val certificate = HeldCertificate.Builder().ecdsa256().build()
    private val server = MockWebServer()
    private val usb = FakeUsb()
    private val nearby = FakeNearby()
    private val serving = FakeServing()
    private val engines = mutableListOf<FakeEngine>()
    private var startProblem: String? = null
    private var portTaken = false

    /** Codes that a tablet signed in with, in order. */
    private val used = mutableListOf<String>()

    private inner class FakeEngine : HostEngine {
        override val address = "127.0.0.1:${server.port}"
        override val check = stationCheck(certificate.certificate.publicKey.encoded)
        var code: String? = null
        var codes = 0
        var shared = false
        var stopped = false
        var looks = 0
        var printer = PrinterChoice()
        var refusedPrinter: String? = null
        val all = mutableListOf(HostDevice("own", "This tablet"))

        override fun newCode(seconds: Int) = "CDEFGHJKM${++codes}".also { code = it }

        override fun codeUnused() = code != null

        override fun cancelCode() {
            code = null
        }

        override fun devices() = all.toList()

        override fun signOut(deviceId: String) {
            all.removeAll { it.id == deviceId }
        }

        override fun usePrinter(choice: PrinterChoice) {
            refusedPrinter?.let { throw StationError.Refused(it) }
            printer = choice
        }

        override fun printerChanged() {
            looks++
        }

        override fun share(port: Int) {
            if (portTaken) throw StationError.Refused("bind: address already in use")
            shared = true
        }

        override fun stopSharing() {
            shared = false
        }

        override fun stop() {
            stopped = true
        }

        fun joins(name: String) {
            code = null
            all += HostDevice("id-$name", name)
        }
    }

    @Before
    fun serve() {
        server.useHttps(HandshakeCertificates.Builder().heldCertificate(certificate).build().sslSocketFactory())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                used += request.body!!.utf8().substringAfter("code\":\"").substringBefore('"')
                return MockResponse.Builder().body("""{"deviceId":"own","token":"t"}""").build()
            }
        }
        server.start()
    }

    @After
    fun close() = server.close()

    private val engine get() = engines.last()

    private fun TestScope.host(): Host {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        return Host(
            directory = folder.root,
            pairing = StationPairing(folder.root, Plain, dispatcher, "own-link.json"),
            usb = usb,
            nearby = nearby,
            serving = serving,
            scope = CoroutineScope(SupervisorJob() + dispatcher),
            deviceName = "SM-P613",
            io = dispatcher,
            start = {
                startProblem?.let { problem -> throw StationError.Refused(problem) }
                FakeEngine().also(engines::add)
            },
        )
    }

    private fun TestScope.chosen(host: Host): ChosenPairing {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        return ChosenPairing(folder.root, StationPairing(folder.root, Plain, dispatcher), host, dispatcher)
    }

    private val pin = keyPin(certificate.certificate.publicKey.encoded)

    @Test
    fun aNewTabletIsItsOwnStation() = runTest {
        val host = host()

        val link = chosen(host).current()!!

        assertTrue(link.own)
        assertEquals(pin, link.station)
        val state = host.state.value
        assertEquals(PrinterChoice.Kind.NONE, state.printer.kind)
        assertEquals("SM-P613", state.name)
        assertFalse(state.sharing || engine.shared || serving.on)
        assertNull(nearby.advert)
        // It isn't one of the others.
        assertEquals(emptyList<HostDevice>(), state.devices)
    }

    @Test
    fun theOwnSignInIsKept() = runTest {
        host().link()
        host().link()
        assertEquals(1, used.size)
    }

    @Test
    fun aTabletWithAStationKeepsItAfterAnUpdate() = runTest {
        File(folder.root, "station-link.json").writeText("""{"address":"10.0.0.1:8443","pin":"$pin","token":"t"}""")

        val link = chosen(host()).current()!!

        assertFalse(link.own)
        assertEquals("10.0.0.1:8443", link.address)
        assertEquals(0, engines.size)
    }

    @Test
    fun aTabletSignedOutBeforeAnUpdateWaitsToBeTold() = runTest {
        File(folder.root, "station-link.json").writeText("""{"address":"10.0.0.1:8443"}""")
        assertNull(chosen(host()).current())
        assertEquals(0, engines.size)
    }

    @Test
    fun joiningEndsTheOwnStationUntilItIsAskedForAgain() = runTest {
        val host = host()
        val pairing = chosen(host)
        pairing.current()
        val before = engine

        pairing.pair("127.0.0.1:${server.port}", before.check, "ABCDEFGHJK", "Tablet")
        assertTrue(before.stopped)
        assertFalse(host.state.value.running)
        assertFalse(pairing.current()!!.own)

        pairing.forget()
        assertNull(pairing.current())
        assertEquals(1, engines.size)

        assertTrue(pairing.own().own)
        assertTrue(chosen(host()).current()!!.own)
    }

    @Test
    fun aJoinThatFailsLeavesTheOwnStationRunning() = runTest {
        val host = host()
        val pairing = chosen(host)
        pairing.current()
        val tried = used.size

        try {
            pairing.pair("127.0.0.1:${server.port}", "AAAABBBB", "ABCDEFGHJK", "Tablet")
            fail("joined")
        } catch (e: StationError.Refused) {
            assertTrue(e.message!!.contains("nothing was sent"))
        }

        // Whoever claims a familiar name learns no code.
        assertEquals(tried, used.size)
        assertFalse(engine.stopped)
        assertTrue(pairing.current()!!.own)
    }

    @Test
    fun aStationThatCantStartIsReported() = runTest {
        startProblem = "The records are damaged."
        val pairing = chosen(host())
        try {
            pairing.current()
            fail("started")
        } catch (e: StationError) {
            assertEquals("The records are damaged.", e.message)
        }
    }

    @Test
    fun aPrinterIsKeptOnlyWhenItWorksOut() = runTest {
        val host = host()
        host.link()
        host.usePrinter(PrinterChoice(PrinterChoice.Kind.NETWORK, "192.0.2.9"))
        assertEquals("192.0.2.9", engine.printer.address)

        engine.refusedPrinter = "That address isn't valid."
        host.usePrinter(PrinterChoice(PrinterChoice.Kind.NETWORK, "no good"))
        assertEquals("192.0.2.9", host.state.value.printer.address)
        assertEquals("That address isn't valid.", host.state.value.problem)

        host.stop()
        val again = host()
        again.link()
        assertEquals("192.0.2.9", engine.printer.address)
        assertEquals("192.0.2.9", again.state.value.printer.address)
    }

    @Test
    fun usbAsksForAccessAndFollowsTheCable() = runTest {
        val host = host()
        host.link()
        usb.state.value = UsbState("TM-T88V", allowed = false)
        assertEquals(0, usb.asked)

        host.usePrinter(PrinterChoice(PrinterChoice.Kind.USB))
        assertEquals(1, usb.asked)
        val looks = engine.looks
        usb.state.value = UsbState("TM-T88V", allowed = true)
        usb.state.value = UsbState()
        assertEquals(looks + 2, engine.looks)
    }

    @Test
    fun aTabletCanJoinForFiveMinutes() = runTest {
        val host = host()
        host.link()

        host.startJoining()
        val joining = host.state.value.joining!!
        val plain = joining.code.replace("-", "")
        assertEquals(engine.check + engine.code, plain)
        assertEquals("4-4-5-5", joining.code.split("-").joinToString("-") { "${it.length}" })
        assertEquals(FakeNearby.Advert("SM-P613", stationId(pin), SHARED_PORT, joinable = true), nearby.advert)
        assertTrue(engine.shared && serving.on)

        advanceTimeBy(299_000)
        assertNotNull(host.state.value.joining)
        advanceTimeBy(2_000)

        assertNull(host.state.value.joining)
        assertNull(engine.code)
        // Those that joined still find it.
        assertEquals(false, nearby.advert?.joinable)
        assertTrue(engine.shared && host.state.value.sharing)
    }

    @Test
    fun eachTabletGetsACodeOfItsOwn() = runTest {
        val host = host()
        host.link()
        host.startJoining()
        val first = host.state.value.joining!!.code

        engine.joins("Patio")
        advanceTimeBy(1_100)
        val joining = host.state.value.joining!!
        assertEquals("Patio", joining.joined)
        assertFalse(first == joining.code)
        assertEquals(listOf("Patio"), host.state.value.devices.map { it.name })

        host.stopJoining()
        assertNull(host.state.value.joining)
        assertNull(engine.code)

        host.signOut(host.state.value.devices.single())
        assertEquals(emptyList<HostDevice>(), host.state.value.devices)
        assertEquals(listOf("own"), engine.all.map { it.id })
    }

    @Test
    fun aTabletThatLeftByItselfIsNoLongerListed() = runTest {
        val host = host()
        host.link()
        engine.joins("Patio")
        backgroundScope.launch { host.watchTablets() }
        runCurrent()
        assertEquals(listOf("Patio"), host.state.value.devices.map { it.name })
        engine.signOut("id-Patio")
        advanceTimeBy(3_001)
        assertEquals(emptyList<HostDevice>(), host.state.value.devices)
    }

    @Test
    fun startingAgainRightAfterStoppingShowsAWorkingCode() = runTest {
        val host = host()
        host.link()
        host.startJoining()
        host.stopJoining()
        host.startJoining()
        assertEquals(engine.check + engine.code!!, host.state.value.joining!!.code.replace("-", ""))
    }

    @Test
    fun sharingComesBackWithTheAppAndEndsWhenSwitchedOff() = runTest {
        host().run {
            link()
            setSharing(true)
            stop()
        }
        assertNull(nearby.advert)
        assertFalse(serving.on)

        val host = host()
        host.link()
        assertTrue(engine.shared && serving.on)
        assertEquals(false, nearby.advert?.joinable)
        assertEquals(listOf("192.0.2.7"), host.state.value.addresses)

        host.startJoining()
        host.setSharing(false)
        assertFalse(engine.shared || serving.on)
        assertNull(nearby.advert)
        assertNull(host.state.value.joining)
        assertNull(engine.code)
    }

    @Test
    fun aTakenPortIsExplainedAndShowsNoCode() = runTest {
        portTaken = true
        val host = host()
        host.link()
        host.startJoining()
        assertNull(host.state.value.joining)
        assertFalse(host.state.value.sharing)
        assertTrue(host.state.value.problem!!.contains("another app is using port"))
        assertNull(engine.code)
    }

    @Test
    fun theNameIsWhatOthersSee() = runTest {
        val host = host()
        host.link()
        host.setSharing(true)
        host.rename("  Counter\n ")
        assertEquals("Counter", nearby.advert?.name)
        host.rename("   ")
        assertEquals("SM-P613", host.state.value.name)
    }
}
