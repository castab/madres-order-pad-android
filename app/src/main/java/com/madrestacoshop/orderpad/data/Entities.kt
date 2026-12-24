package com.madrestacoshop.orderpad.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** The one row of counters and reset markers. */
@Entity(tableName = "station")
data class StationRow(
    @PrimaryKey val id: Int = 1,
    val lastNumber: Long,
    /** Tickets submitted up to this sequence are outside the Today tally. */
    val tallyResetSeq: Long,
    val tallyResetAt: Long?,
    val lastTicketId: String?,
)

/** The one order being built. */
@Entity(tableName = "draft")
data class DraftRow(
    @PrimaryKey val id: Int = 1,
    val draftId: String,
    val revision: Long,
    val json: String,
    val customerCopy: Boolean,
    /** Set while this draft has a saved ticket that hasn't been released. */
    val lockedTicketId: String?,
)

@Entity(tableName = "menu_choice", indices = [Index(value = ["category", "nameKey"], unique = true)])
data class MenuChoiceRow(
    @PrimaryKey val id: String,
    val category: String,
    val name: String,
    val nameKey: String,
    val position: Int,
)

/** An immutable submitted order; [json] is the snapshot that prints. */
@Entity(
    tableName = "ticket",
    indices = [
        Index(value = ["submissionSeq"], unique = true),
        Index(value = ["sourceDraftId"], unique = true),
        Index(value = ["createdAt"]),
    ],
)
data class TicketRow(
    @PrimaryKey val id: String,
    val number: Long,
    val submissionSeq: Long,
    val sourceDraftId: String,
    val createdAt: Long,
    val zoneId: String,
    val utcOffsetSeconds: Int,
    val schema: Int,
    val tacoCount: Int,
    val json: String,
)

@Entity(
    tableName = "print_attempt",
    foreignKeys = [ForeignKey(entity = TicketRow::class, parentColumns = ["id"], childColumns = ["ticketId"])],
    indices = [Index(value = ["ticketId"]), Index(value = ["seq"], unique = true)],
)
data class AttemptRow(
    @PrimaryKey val id: String,
    val seq: Long,
    val ticketId: String,
    val createdAt: Long,
    val reprint: Boolean,
    val customerCopy: Boolean,
    val printerKind: String,
    /** Set once, immediately before the only send this attempt may ever make. */
    val claimedAt: Long?,
    val claimToken: String?,
    /** Null while pending, then exactly one of accepted, failed or unknown. */
    val status: String?,
    val code: String?,
    val message: String?,
    val completedAt: Long?,
    val acknowledgedAt: Long?,
)
