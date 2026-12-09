package com.example

import com.example.bank.BankNotificationParser
import com.example.data.model.ExpenseAllocationMode
import com.example.domain.BackupSerializer
import com.example.domain.CashDepositMatcher
import com.example.domain.CurrencyUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Regression tests for the bugs found while simplifying the logic (December 2026).
 * Each test failed before its fix.
 */
@RunWith(RobolectricTestRunner::class) // the backup parser needs the real org.json
@Config(sdk = [36])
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

    @Test
    fun `a euro amount in the title is compared with foreign amounts of the title only`() {
        val ts = 1_778_580_000_000L
        // Euro amount only in the title, a foreign amount at the start of the text: read in order, the euro amount
        // comes first. Before the fix the title position was compared with a position in the text.
        val booked = BankNotificationParser.parse(
            title = "Kartenzahlung über 12,50 €",
            text = "13,40 USD bei Shop bezahlt",
            postTimeMillis = ts
        )
        assertNotNull(booked)
        assertEquals(1_250L, booked!!.amountCents)
        // A foreign amount before the euro amount in the same title still books nothing (the euro amount is a fee)
        assertNull(
            BankNotificationParser.parse(
                title = "Kartenzahlung 50,00 USD · Gebühr 0,50 €",
                text = "bei Amazon bezahlt",
                postTimeMillis = ts
            )
        )
    }

    @Test
    fun `an unknown allocation mode from a backup becomes a single-month booking`() {
        fun parsedMode(mode: String) = BackupSerializer.parseFullJson(
            """{"version":1,"accounts":[{"id":1,"name":"A"}],""" +
                """"transactions":[{"id":50,"merchantName":"X","yearMonth":"2026-03","allocationMode":"$mode"}]}"""
        ).transactions.single().allocationMode

        // Some calculations treated every mode except SINGLE_MONTH as spread, others only the known spread modes
        assertEquals(ExpenseAllocationMode.SINGLE_MONTH, parsedMode("WEEKLY"))
        assertEquals(ExpenseAllocationMode.SINGLE_MONTH, parsedMode(""))
        assertEquals(ExpenseAllocationMode.ANNUAL_SPREAD, parsedMode(ExpenseAllocationMode.ANNUAL_SPREAD))
        assertEquals(ExpenseAllocationMode.CUSTOM_RANGE, parsedMode(ExpenseAllocationMode.CUSTOM_RANGE))
    }
}
