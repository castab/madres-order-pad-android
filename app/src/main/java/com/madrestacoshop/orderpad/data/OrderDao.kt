package com.madrestacoshop.orderpad.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Upsert

@Dao
interface OrderDao {
    @Query("SELECT * FROM station WHERE id = 1")
    suspend fun station(): StationRow?

    @Upsert
    suspend fun saveStation(row: StationRow)

    @Query("SELECT * FROM draft WHERE id = 1")
    suspend fun draft(): DraftRow?

    @Upsert
    suspend fun saveDraft(row: DraftRow)

    /** A late write never touches a locked draft or a draft that replaced it. */
    @Query(
        "UPDATE draft SET json = :json, revision = :revision " +
            "WHERE id = 1 AND draftId = :draftId AND lockedTicketId IS NULL AND revision < :revision",
    )
    suspend fun updateDraft(draftId: String, revision: Long, json: String): Int

    @Query("UPDATE draft SET customerCopy = :value WHERE id = 1")
    suspend fun setCustomerCopy(value: Boolean)

    @Query("SELECT * FROM menu_choice ORDER BY category, position")
    suspend fun menu(): List<MenuChoiceRow>

    @Query("DELETE FROM menu_choice")
    suspend fun clearMenu()

    @Insert
    suspend fun insertMenu(rows: List<MenuChoiceRow>)

    @Insert
    suspend fun insertTicket(row: TicketRow)

    @Query("SELECT * FROM ticket WHERE id = :id")
    suspend fun ticket(id: String): TicketRow?

    @Query("SELECT * FROM ticket ORDER BY submissionSeq")
    suspend fun tickets(): List<TicketRow>

    @Query("SELECT * FROM ticket WHERE submissionSeq > :afterSeq AND createdAt >= :since ORDER BY submissionSeq")
    suspend fun ticketsSince(afterSeq: Long, since: Long): List<TicketRow>

    @Query("SELECT COALESCE(MAX(submissionSeq), 0) FROM ticket")
    suspend fun maxSubmissionSeq(): Long

    @Insert
    suspend fun insertAttempt(row: AttemptRow)

    @Query("SELECT * FROM print_attempt WHERE id = :id")
    suspend fun attempt(id: String): AttemptRow?

    @Query("SELECT * FROM print_attempt ORDER BY seq DESC LIMIT 1")
    suspend fun latestAttempt(): AttemptRow?

    @Query("SELECT * FROM print_attempt WHERE ticketId = :ticketId ORDER BY seq")
    suspend fun attemptsFor(ticketId: String): List<AttemptRow>

    @Query("SELECT * FROM print_attempt WHERE status IS NULL ORDER BY seq")
    suspend fun pendingAttempts(): List<AttemptRow>

    @Query("SELECT COALESCE(MAX(seq), 0) FROM print_attempt")
    suspend fun maxAttemptSeq(): Long

    @Query(
        "UPDATE print_attempt SET claimedAt = :at, claimToken = :token " +
            "WHERE id = :id AND claimedAt IS NULL AND status IS NULL",
    )
    suspend fun claim(id: String, token: String, at: Long): Int

    @Query(
        "UPDATE print_attempt SET status = :status, code = :code, message = :message, completedAt = :at " +
            "WHERE id = :id AND status IS NULL",
    )
    suspend fun finish(id: String, status: String, code: String?, message: String, at: Long): Int

    @Query(
        "UPDATE print_attempt SET acknowledgedAt = :at " +
            "WHERE id = :id AND status = 'unknown' AND acknowledgedAt IS NULL",
    )
    suspend fun acknowledge(id: String, at: Long): Int
}
