package com.madrestacoshop.orderpad

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.madrestacoshop.orderpad.data.OrderDatabase
import com.madrestacoshop.orderpad.data.OrderStore
import com.madrestacoshop.orderpad.domain.OrderDraft
import com.madrestacoshop.orderpad.domain.addTaco
import com.madrestacoshop.orderpad.printing.HardwareStatus
import com.madrestacoshop.orderpad.printing.PaperJob
import com.madrestacoshop.orderpad.printing.PrinterKind
import com.madrestacoshop.orderpad.printing.PrinterLink
import com.madrestacoshop.orderpad.printing.PrinterState
import com.madrestacoshop.orderpad.printing.ReceiptPrinter
import com.madrestacoshop.orderpad.printing.SendResult
import com.madrestacoshop.orderpad.station.Station
import com.madrestacoshop.orderpad.station.StationState
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

val ACCEPTED = SendResult.Accepted("Accepted by the test printer.", confirmed = true, simulated = true)

/** Records every job; a test decides what each send reports. */
class FakePrinter : ReceiptPrinter {
    override val kind = PrinterKind.SIMULATED
    override val state = MutableStateFlow(ready())
    val jobs = mutableListOf<PaperJob>()
    var grantsAccess = true
    var accessRequests = 0
    var respond: suspend (PaperJob) -> SendResult = { ACCEPTED }

    override suspend fun check(): PrinterState = state.value

    override suspend fun requestAccess(): Boolean {
        accessRequests++
        if (grantsAccess) state.value = ready()
        return grantsAccess
    }

    override suspend fun send(job: PaperJob): SendResult {
        jobs.add(job)
        return respond(job)
    }

    fun needPermission() {
        state.value = PrinterState(PrinterLink.PERMISSION_NEEDED, "Allow USB access to the printer.")
    }

    fun runOutOfPaper() {
        state.value = ready().copy(
            hardware = HardwareStatus(online = true, coverOpen = false, paperOut = true, paperNearEnd = false, error = false),
        )
    }

    private fun ready() = PrinterState(PrinterLink.READY, "Ready.")
}

/** A station over real Room, with a controlled clock and printer. */
class Harness(
    databaseName: String? = null,
    val printer: FakePrinter = FakePrinter(),
    var now: Instant = Instant.parse("2026-12-19T01:00:00Z"),
    val zone: ZoneId = ZoneId.of("America/Chicago"),
    newId: () -> String = { UUID.randomUUID().toString() },
    storeFactory: (OrderDatabase, () -> String) -> OrderStore = ::OrderStore,
) {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    val db: OrderDatabase = if (databaseName == null) {
        Room.inMemoryDatabaseBuilder(context, OrderDatabase::class.java).build()
    } else {
        OrderDatabase.open(context, databaseName)
    }
    val store = storeFactory(db, newId)
    val station = Station(store, printer, CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate), { now }, { zone })
    val state: StationState get() = station.state.value

    suspend fun start(): Harness {
        station.start()
        await { !it.loading }
        return this
    }

    suspend fun await(predicate: (StationState) -> Boolean): StationState = station.state.first(predicate)

    suspend fun idle(): StationState = await { !it.busy }

    suspend fun settle() = station.settle()

    suspend fun tap(vararg proteins: String) {
        proteins.forEach { protein -> station.edit { it.addTaco(protein) } }
        settle()
    }

    fun edit(change: (OrderDraft) -> OrderDraft) = station.edit(change)

    suspend fun submit(): StationState {
        station.submit()
        return idle()
    }

    suspend fun reprint(checked: Boolean = false): StationState {
        station.reprint(checked)
        return idle()
    }

    suspend fun waitForSends(count: Int) {
        while (printer.jobs.size < count) delay(10)
    }
}

fun freshDatabase(name: String): String {
    InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(name)
    return name
}

/** Station calls belong on the main thread, as in the app. */
fun onMain(timeoutMs: Long = 30_000, block: suspend CoroutineScope.() -> Unit) {
    runBlocking(Dispatchers.Main) { withTimeout(timeoutMs) { block() } }
}
