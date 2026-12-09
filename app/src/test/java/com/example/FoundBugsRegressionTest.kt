package com.example

import com.example.domain.CashDepositMatcher
import com.example.domain.CurrencyUtils
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Regression tests for the bugs found while simplifying the logic (December 2026).
 * Each test failed before its fix.
 */
class FoundBugsRegressionTest {

    @Test
    fun `cash offset note is replaced, not repeated`() {
        val note = CashDepositMatcher.appendCashOffsetNote("", 10000, 10000, fullOffset = true)
        val partial = CashDepositMatcher.appendCashOffsetNote("Miete", 10000, 4000, fullOffset = false)

        assertEquals("", CashDepositMatcher.withoutCashOffsetNote(note))
        assertEquals("Miete", CashDepositMatcher.withoutCashOffsetNote(partial))
        assertEquals("Miete · Rest", CashDepositMatcher.withoutCashOffsetNote("Miete · $note · Rest"))
        assertEquals(
            "${CurrencyUtils.formatEuro(10000)} ${CashDepositMatcher.CASH_OFFSET_MARKER}",
            CashDepositMatcher.appendCashOffsetNote(CashDepositMatcher.withoutCashOffsetNote(note), 10000, 10000, true)
        )
    }
}
