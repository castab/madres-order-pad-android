package com.madrestacoshop.orderpad.domain

import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/** Hour of the device-local day when "Today" starts over. */
val BUSINESS_DAY_START: LocalTime = LocalTime.of(4, 0)

/**
 * The most recent 04:00 in [zone], so an event that runs past midnight keeps one
 * tally. java.time resolves daylight-saving gaps and overlaps.
 */
fun businessDayStart(now: Instant, zone: ZoneId): Instant {
    val today = now.atZone(zone).toLocalDate()
    val start = today.atTime(BUSINESS_DAY_START).atZone(zone).toInstant()
    return if (start.isAfter(now)) today.minusDays(1).atTime(BUSINESS_DAY_START).atZone(zone).toInstant() else start
}

@Serializable
data class Tally(val tacos: Int = 0, val byProtein: List<ProteinCount> = emptyList())

/** Largest count first, then by name. */
fun sortedByCount(counts: List<ProteinCount>): List<ProteinCount> =
    counts.sortedWith(compareByDescending<ProteinCount> { it.count }.thenBy { it.protein })

fun tallyOf(tickets: List<OrderTicket>): Tally {
    val counts = sortedByCount(tacosByProtein(tickets.flatMap { it.plates }))
    return Tally(counts.sumOf { it.count }, counts)
}
