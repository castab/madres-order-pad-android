package com.madrestacoshop.orderpad.station

import com.madrestacoshop.orderpad.domain.ChoiceCategory
import com.madrestacoshop.orderpad.domain.Menu
import com.madrestacoshop.orderpad.printing.PaperJob
import kotlinx.coroutines.flow.Flow
import java.io.File

/** Why a request to the station didn't succeed. The message is shown to staff. */
sealed class StationError(message: String) : Exception(message) {
    /** The station answered and changed nothing. */
    class Refused(message: String) : StationError(message)

    /** This tablet is no longer signed in. Nothing changed. */
    class SignedOut : StationError("This tablet isn't signed in to the station.")

    /**
     * No usable answer. When [sent] is true the station may have acted on the
     * request; when false it certainly never received it.
     */
    class NoAnswer(val sent: Boolean, message: String = UNREACHABLE) : StationError(message)

    companion object {
        const val UNREACHABLE = "Can't reach the station."
    }
}

/** A signed-in tablet's view of the station. Every call may throw [StationError]. */
interface StationApi {
    /** With [checkPrinter] the station asks the printer now, not only says what it last saw. */
    suspend fun state(clock: Clock, checkPrinter: Boolean = false): StationView

    suspend fun submit(request: SubmitRequest): Printed

    suspend fun resolve(attemptId: String): Resolved

    suspend fun reprint(ticketId: String, request: ReprintRequest): Printed

    /** This tablet's own latest orders, newest first. */
    suspend fun recent(): List<SavedOrder>

    /**
     * The queue and the printer's state now, and again each time one changes, until the connection is
     * lost. It ends without an error only when the station is too old for this.
     */
    fun live(clock: Clock): Flow<Live>

    suspend fun setQueueEnabled(enabled: Boolean)

    /** Takes orders off the queue, whichever tablet sent them. */
    suspend fun markDone(ticketIds: List<String>)

    /** Puts orders back where they were in the queue. */
    suspend fun reopen(ticketIds: List<String>)

    suspend fun paper(ticketId: String, reprint: Boolean, customerCopy: Boolean): PaperJob

    suspend fun preview(request: PreviewRequest): PaperJob

    suspend fun acknowledge(attemptId: String, checkedOutput: Boolean)

    suspend fun testPrint(clock: Clock): Outcome

    /** Prints new sign-in slips; the codes never come back to the tablet. */
    suspend fun printCodes(count: Int): Int

    suspend fun addChoice(category: ChoiceCategory, name: String): Menu

    suspend fun renameChoice(id: String, name: String): Menu

    suspend fun removeChoice(id: String): Menu

    suspend fun moveChoice(id: String, offset: Int): Menu

    suspend fun resetTally()

    suspend fun resetNumbers()

    suspend fun simulate(mode: SimulatedMode)

    /** Saves the station's app package to [into]. */
    suspend fun downloadApp(into: File)

    suspend fun unpair()
}
