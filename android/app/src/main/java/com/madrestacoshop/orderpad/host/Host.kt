package com.madrestacoshop.orderpad.host

import com.madrestacoshop.orderpad.station.JsonFile
import com.madrestacoshop.orderpad.station.Link
import com.madrestacoshop.orderpad.station.StationError
import com.madrestacoshop.orderpad.station.StationPairing
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException

/** Where other tablets reach this one. */
const val SHARED_PORT = 8443

/** How long this tablet can be found and joined, once asked to. */
const val JOINABLE_SECONDS = 300
private const val OWN_CODE_SECONDS = 60
private const val TICK_MS = 1_000L
private const val LOOK_MS = 3_000L

/** Kept from one start to the next. */
@Serializable
private data class HostSettings(
    val name: String = "",
    val sharing: Boolean = false,
    val printer: PrinterChoice = PrinterChoice(),
)

/** A printer on the USB cable, whether or not it is the one in use. */
data class UsbState(
    /** Null when there is none that fits. */
    val device: String? = null,
    val allowed: Boolean = false,
)

interface UsbPort : UsbLink {
    val state: StateFlow<UsbState>

    /** Shows the system's question, unless access was given already. */
    fun requestAccess()
}

/** Being found by, and open to, other tablets. */
data class Joining(
    /** What the other tablet asks for: the station check and the sign-in code in one. */
    val code: String,
    val secondsLeft: Int,
    /** Who joined last, meanwhile. */
    val joined: String? = null,
)

data class HostState(
    /** This tablet is its own station now. */
    val running: Boolean = false,
    val name: String = "",
    val printer: PrinterChoice = PrinterChoice(),
    val sharing: Boolean = false,
    /** Set while other tablets can join. */
    val joining: Joining? = null,
    /** The other tablets signed in to this one. */
    val devices: List<HostDevice> = emptyList(),
    /** Where others reach this tablet, should they have to type it. */
    val addresses: List<String> = emptyList(),
    val usb: UsbState = UsbState(),
    /** A change to the printer or to sharing is in progress. */
    val busy: Boolean = false,
    val problem: String? = null,
) {
    /** It can't print until someone says what on. */
    val choosePrinter: Boolean get() = running && printer.kind == PrinterChoice.Kind.NONE

    /** Android is still to be asked for the printer on the cable. */
    val allowPrinter: Boolean
        get() = printer.kind == PrinterChoice.Kind.USB && usb.device != null && !usb.allowed
}

/** What this app needs of Android to go on serving while it isn't on screen. */
interface Serving {
    fun start()

    fun stop()

    fun addresses(): List<String>
}

/**
 * This tablet as its own station, and as one for others. It runs the station inside the app and
 * keeps the settings that elsewhere belong to whoever runs the station.
 *
 * Call it from the main thread.
 */
class Host(
    directory: File,
    private val pairing: StationPairing,
    private val usb: UsbPort,
    private val nearby: Nearby,
    private val serving: Serving,
    private val scope: CoroutineScope,
    private val deviceName: String,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val start: (File) -> HostEngine = { GoEngine(it, usb) },
) {
    private val records = File(directory, "station")
    private val file = JsonFile(File(directory, "host.json"), HostSettings.serializer())
    private val mutableState = MutableStateFlow(HostState())
    val state: StateFlow<HostState> = mutableState.asStateFlow()

    /** One change to the station at a time. */
    private val changes = Mutex()
    private var engine: HostEngine? = null
    private var ownLink: Link? = null
    private var joining: Job? = null

    init {
        scope.launch {
            usb.state.collect { now -> mutableState.update { it.copy(usb = now) } }
        }
        scope.launch {
            usb.state.drop(1).collect {
                val running = engine ?: return@collect
                if (state.value.printer.kind == PrinterChoice.Kind.USB) withContext(io) { running.printerChanged() }
            }
        }
    }

    /** This tablet's sign-in to its own station, which is started if need be. Throws [StationError]. */
    suspend fun link(): Link = changes.withLock {
        ownLink?.let { return it }
        val saved = withContext(io) {
            try {
                file.read()
            } catch (e: IOException) {
                file.setAside()
                null
            }
        } ?: HostSettings()
        val running = withContext(io) { start(records) }
        try {
            val link = signIn(running)
            engine = running
            ownLink = link
            mutableState.update {
                it.copy(running = true, name = saved.name.ifEmpty { cleanHostName(deviceName) }, printer = PrinterChoice(), problem = null)
            }
            // Whatever is wrong with these, orders can be built, and the problem shows with the setting.
            attempt { applyPrinter(running, saved.printer) }
            if (saved.sharing) attempt { applySharing(running, true) }
            refreshDevices(running)
            link
        } catch (e: Exception) {
            engine = null
            ownLink = null
            withContext(io) { running.stop() }
            throw e
        }
    }

    /** As any tablet signs in, except that the code never shows. */
    private suspend fun signIn(running: HostEngine): Link {
        val link = pairing.current(running.address)
            ?: pairing.pair(running.address, running.check, withContext(io) { running.newCode(OWN_CODE_SECONDS) }, deviceName)
        return Link(link.address, link.station, link.api, own = true)
    }

    /** The sign-in no longer works, so the next [link] makes a new one. */
    suspend fun forget() {
        stop()
        pairing.forget()
    }

    /** Ends the station, once a print in progress is done. Its orders are kept for next time. */
    suspend fun stop() {
        stopJoining()
        changes.withLock {
            val running = engine ?: return
            engine = null
            ownLink = null
            nearby.stopAdvertising()
            serving.stop()
            withContext(io) { running.stop() }
            mutableState.update { HostState(usb = it.usb) }
        }
    }

    // --- The printer ---

    /** Tries the choice and keeps it. What was there before stays if it can't be used. */
    fun usePrinter(choice: PrinterChoice) = change { running ->
        applyPrinter(running, choice)
        save()
        if (choice.kind == PrinterChoice.Kind.USB) allowUsb()
    }

    fun allowUsb() {
        if (state.value.usb.let { it.device != null && !it.allowed }) usb.requestAccess()
    }

    private suspend fun applyPrinter(running: HostEngine, choice: PrinterChoice) {
        withContext(io) { running.usePrinter(choice) }
        mutableState.update { it.copy(printer = choice) }
        // Shows what the new one says, without waiting for the next look.
        withContext(io) { running.printerChanged() }
    }

    // --- Other tablets ---

    fun rename(name: String) = change {
        mutableState.update { it.copy(name = cleanHostName(name).ifEmpty { cleanHostName(deviceName) }) }
        save()
        advertise()
    }

    /** Lets tablets that joined use this one, or stops that. They stay signed in either way. */
    fun setSharing(on: Boolean) {
        if (!on) stopJoining()
        change { running ->
            applySharing(running, on)
            save()
        }
    }

    private suspend fun applySharing(running: HostEngine, on: Boolean) {
        if (on) {
            try {
                withContext(io) { running.share(SHARED_PORT) }
            } catch (e: StationError) {
                throw StationError.Refused("Other devices can't reach this one: another app is using port $SHARED_PORT.")
            }
            serving.start()
        } else {
            nearby.stopAdvertising()
            withContext(io) { running.stopSharing() }
            serving.stop()
        }
        mutableState.update { it.copy(sharing = on, addresses = if (on) serving.addresses() else emptyList()) }
        if (on) advertise()
    }

    /** Android ends the service with the app, so it is asked for again when the app is back on screen. */
    fun onScreen() {
        if (!state.value.sharing) return
        serving.start()
        mutableState.update { it.copy(addresses = serving.addresses()) }
    }

    /**
     * Lets other tablets find this one for a few minutes, and join it with the code on its screen.
     * Each code works once; the next one shows as soon as it is used.
     */
    fun startJoining() {
        if (joining?.isActive == true) return
        val before = joining
        joining = scope.launch {
            // Its code must be gone before there is another.
            before?.join()
            val running = engine ?: return@launch
            try {
                if (!state.value.sharing) {
                    changes.withLock {
                        applySharing(running, true)
                        save()
                    }
                }
                var known = withContext(io) { running.devices() }.map { it.id }.toSet()
                var code = newCode(running, JOINABLE_SECONDS)
                var joined: String? = null
                for (left in JOINABLE_SECONDS downTo 1) {
                    mutableState.update { it.copy(joining = Joining(code, left, joined)) }
                    advertise()
                    delay(TICK_MS)
                    if (withContext(io) { running.codeUnused() } || left == 1) continue
                    refreshDevices(running)
                    joined = state.value.devices.lastOrNull { it.id !in known }?.name ?: joined
                    known = known + state.value.devices.map { it.id }
                    code = newCode(running, left - 1)
                }
            } catch (e: StationError) {
                mutableState.update { it.copy(problem = e.message) }
            } finally {
                withContext(NonCancellable) { endJoining(running) }
            }
        }
    }

    /** Both are read from the screen as one: which station it is, and that its owner agreed. */
    private suspend fun newCode(running: HostEngine, seconds: Int): String {
        val code = withContext(io) { running.newCode(seconds) }
        return groupedCode(running.check + code)
    }

    fun stopJoining() {
        joining?.cancel()
        joining = null
    }

    private suspend fun endJoining(running: HostEngine) {
        mutableState.update { it.copy(joining = null) }
        if (engine === running) advertise()
        withContext(io) { running.cancelCode() }
        if (engine === running) refreshDevices(running)
    }

    /** For as long as it runs, keeps up with tablets that sign out by themselves, and with the network. */
    suspend fun watchTablets() {
        while (true) {
            engine?.let { refreshDevices(it) }
            if (state.value.sharing) mutableState.update { it.copy(addresses = serving.addresses()) }
            delay(LOOK_MS)
        }
    }

    fun signOut(device: HostDevice) = change { running ->
        withContext(io) { running.signOut(device.id) }
        refreshDevices(running)
    }

    private suspend fun refreshDevices(running: HostEngine) {
        val own = pairing.deviceId()
        val all = attempt { withContext(io) { running.devices() } } ?: return
        mutableState.update { it.copy(devices = all.filter { device -> device.id != own }) }
    }

    private fun advertise() {
        val now = state.value
        val pin = ownLink?.station ?: return
        if (now.sharing) nearby.advertise(now.name, stationId(pin), SHARED_PORT, joinable = now.joining != null)
    }

    // --- Plumbing ---

    fun dismissProblem() = mutableState.update { it.copy(problem = null) }

    private suspend fun save() {
        val now = state.value
        withContext(io) {
            try {
                file.write(HostSettings(now.name, now.sharing, now.printer))
            } catch (e: IOException) {
                throw StationError.Refused("The setting works now, but this device couldn't save it.")
            }
        }
    }

    private suspend fun <T> attempt(work: suspend () -> T): T? = try {
        work()
    } catch (e: StationError) {
        mutableState.update { it.copy(problem = e.message) }
        null
    }

    private fun change(work: suspend (HostEngine) -> Unit) {
        scope.launch {
            changes.withLock {
                val running = engine ?: return@launch
                mutableState.update { it.copy(busy = true, problem = null) }
                attempt { work(running) }
                mutableState.update { it.copy(busy = false) }
            }
        }
    }
}

/** ABCD-EFGH-JKMNP-QRSTU: the station check, then the sign-in code, as each is printed on a slip. */
internal fun groupedCode(all: String): String =
    listOf(all.substring(0, 4), all.substring(4, 8), all.substring(8, 13), all.substring(13)).joinToString("-")
