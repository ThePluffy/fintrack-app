package com.example

import com.example.domain.OverviewCalculations
import com.example.domain.PlannedFreeMoneySummary
import org.junit.Assert.assertEquals
import org.junit.Test

/** A month that spent more than it had hands the minus on to the next month, unless that month switched it off. */
class CarryDeficitTest {

    private fun carry(
        selected: String,
        available: Map<String, Long>,
        off: Set<String> = emptySet(),
        current: String = "2026-12",
        first: String? = available.keys.minOrNull()
    ) = OverviewCalculations.computeCarry(selected, current, first, off) { available[it] ?: 0L }

    @Test
    fun `minus of the month before is taken over`() {
        val result = carry("2026-12", mapOf("2026-11" to -12_000L))
        assertEquals(12_000L, result.previousMonthDeficitCents)
        assertEquals(12_000L, result.carriedCents)
    }

    @Test
    fun `a plus month takes nothing over`() {
        assertEquals(0L, carry("2026-12", mapOf("2026-11" to 5_000L)).carriedCents)
    }

    @Test
    fun `minus runs on until a month makes up for it`() {
        val months = mapOf("2026-09" to -10_000L, "2026-10" to 4_000L, "2026-11" to 1_000L)
        // October: 4.000 - 10.000 = -6.000, November: 1.000 - 6.000 = -5.000
        assertEquals(5_000L, carry("2026-12", months).carriedCents)
        assertEquals(0L, carry("2026-12", months + ("2026-11" to 7_000L)).carriedCents)
    }

    @Test
    fun `switched off month takes nothing and hands on only its own minus`() {
        val months = mapOf("2026-10" to -10_000L, "2026-11" to -2_000L)
        val off = carry("2026-11", months, off = setOf("2026-11"))
        assertEquals(10_000L, off.previousMonthDeficitCents)
        assertEquals(0L, off.carriedCents)
        assertEquals(2_000L, carry("2026-12", months, off = setOf("2026-11")).carriedCents)
        assertEquals(12_000L, carry("2026-12", months).carriedCents)
    }

    @Test
    fun `only completed months hand a minus on and it crosses the year`() {
        assertEquals(0L, carry("2027-01", mapOf("2026-12" to -3_000L), current = "2026-12").carriedCents)
        assertEquals(3_000L, carry("2027-01", mapOf("2026-12" to -3_000L), current = "2027-01").carriedCents)
    }

    @Test
    fun `first month has nothing to take over`() {
        assertEquals(0L, carry("2026-11", mapOf("2026-11" to -3_000L)).carriedCents)
        assertEquals(0L, carry("2026-12", emptyMap(), first = null).carriedCents)
    }

    @Test
    fun `planned free money left counts the minus taken over`() {
        val pfm = PlannedFreeMoneySummary(plannedFixedIncomeCents = 200_000, plannedFixedExpensesCents = 120_000, carriedDeficitCents = 15_000)
        assertEquals(65_000L, pfm.remainingPlannedFreeCents)
    }
}
