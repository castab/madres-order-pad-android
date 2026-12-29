package com.madrestacoshop.orderpad.station

import com.madrestacoshop.orderpad.domain.Menu
import com.madrestacoshop.orderpad.domain.OrderDraft
import com.madrestacoshop.orderpad.domain.OrderTicket
import com.madrestacoshop.orderpad.domain.Tally
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** A print request that was sent, or was about to be, and hasn't been answered. */
@Serializable
data class PendingPrint(
    val attemptId: String,
    val reprint: Boolean,
    /** The saved ticket being reprinted; null for a new order. */
    val ticket: OrderTicket? = null,
    /** Which station it went to: only that one can say what became of it. */
    val station: String,
)

/** An order under its own ID, so it is still the same order when it comes back to the screen. */
@Serializable
data class HeldOrder(val draftId: String, val draft: OrderDraft)

/** The order being built. It lives only on this tablet. */
@Serializable
data class DeviceDraft(
    val draftId: String,
    val draft: OrderDraft = OrderDraft(),
    val customerCopy: Boolean = false,
    /** The saved ticket this draft was submitted as and hasn't been released from. */
    val locked: OrderTicket? = null,
    val pending: PendingPrint? = null,
    /** The order started while this one was being sent; it follows once this one is done with. */
    val next: HeldOrder? = null,
    /** The station [locked] is saved on, by its key. Empty in files from before there was a choice. */
    val station: String = "",
)

/** What the station said last, so the screen is usable while it can't be reached. */
@Serializable
data class StationCache(
    val menu: Menu,
    val nextNumber: Long,
    val lastTicket: OrderTicket? = null,
    val lastTicketAttempts: List<Attempt> = emptyList(),
    val latestAttempt: Attempt? = null,
    val latestTicket: OrderTicket? = null,
    val today: Tally = Tally(),
    /** The start of the business day [today] was counted for. */
    val todaySince: Long = 0,
)

/** A small JSON file replaced as a whole: written beside, synced, then renamed. */
class JsonFile<T>(private val file: File, private val serializer: KSerializer<T>) {
    /** Null when there is none. Throws when it can't be read. */
    fun read(): T? {
        if (!file.exists()) return null
        return try {
            wireJson.decodeFromString(serializer, file.readText())
        } catch (e: IllegalArgumentException) {
            throw IOException("${file.name} is damaged", e)
        }
    }

    fun exists(): Boolean = file.exists()

    fun write(value: T) {
        file.parentFile?.mkdirs()
        val next = File(file.path + ".tmp")
        FileOutputStream(next).use {
            it.write(wireJson.encodeToString(serializer, value).toByteArray())
            it.fd.sync()
        }
        Files.move(next.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    fun delete() {
        file.delete()
    }

    /** Keeps an unreadable file for inspection and makes room for a new one. */
    fun setAside() {
        val kept = File(file.path + ".bad")
        kept.delete()
        file.renameTo(kept)
    }
}

/** Order records and customer names; the app is excluded from every backup. */
open class DeviceFiles(directory: File) {
    private val draft = JsonFile(File(directory, "draft.json"), DeviceDraft.serializer())
    private val cache = JsonFile(File(directory, "station-cache.json"), StationCache.serializer())

    open fun readDraft(): DeviceDraft? = draft.read()

    open fun writeDraft(value: DeviceDraft) = draft.write(value)

    fun setDraftAside() = draft.setAside()

    fun readCache(): StationCache? = cache.read()

    open fun writeCache(value: StationCache) = cache.write(value)

    fun clearCache() = cache.delete()
}
