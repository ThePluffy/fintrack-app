package com.example

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.BillingInterval
import com.example.data.model.BudgetEntity
import com.example.data.model.BudgetPeriod
import com.example.data.model.CategoryEntity
import com.example.data.model.ExpenseAllocationMode
import com.example.data.model.FixedItemEntity
import com.example.data.model.FixedItemType
import com.example.data.model.IncomeAllocationScope
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.repository.FinanceRepository
import com.example.domain.BookingImpactCalculations
import com.example.domain.BudgetCalculations
import com.example.domain.MonthlyTotalCalculations
import com.example.domain.TrendAndForecastCalculations
import com.example.ui.sheets.buildExpenseLinkCandidates
import com.example.viewmodel.FinanzKompassViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Linking refunds to expenses, refunds beyond the expense, spread refunds and income back payments. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RefundLinkingTest {

    private fun tx(
        id: Long,
        dateKey: Int,
        cents: Long,
        type: String = TransactionType.EXPENSE,
        name: String = "Händler",
        categoryId: Long? = 1,
        linkedRefundTxId: Long? = null,
        refundTargetYearMonth: String? = null,
        allocationMode: String = ExpenseAllocationMode.SINGLE_MONTH,
        spreadStart: String = "",
        spreadCount: Int = 1,
        fixedItemId: Long? = null
    ): TransactionEntity {
        val ym = "%04d-%02d".format(dateKey / 10_000, dateKey / 100 % 100)
        return TransactionEntity(
            id = id, merchantName = name, amountCents = cents, type = type, yearMonth = ym,
            dayOfMonth = dateKey % 100, dateKey = dateKey, accountId = 1, categoryId = categoryId,
            linkedRefundTxId = linkedRefundTxId, refundTargetYearMonth = refundTargetYearMonth,
            allocationMode = allocationMode, spreadStartYearMonth = spreadStart.ifBlank { ym },
            spreadMonthsCount = spreadCount, fixedItemId = fixedItemId
        )
    }

    // --- Picker ranking -------------------------------------------------------------------------------------

    @Test
    fun `same-month expense is suggested although hundreds of older bookings match merchant or amount`() {
        // Real-data situation: cash refund "Bäcker" 4,30 EUR on 04.12. – the purchase of that day was invisible
        val decoys = (1L..400L).map { i ->
            val month = (i % 11 + 1).toInt()
            val day = (i % 27 + 1).toInt()
            tx(
                id = i,
                dateKey = 2026_00_00 + month * 100 + day,
                cents = 430L + (i % 400),
                name = if (i % 7 == 0L) "Bäckerei Sonnenschein" else "Laden $i"
            )
        }
        val sameDay = tx(id = 1000, dateKey = 20261204, cents = 1_450, name = "Sonnenbäck Die Backmanufaktur")
        val refund = tx(id = 2000, dateKey = 20261204, cents = 430, type = TransactionType.REFUND, name = "Bäcker")

        val candidates = buildExpenseLinkCandidates(
            existingTransactions = decoys + sameDay + refund,
            excludeTxId = refund.id,
            hintMerchant = "Bäcker",
            hintAmountCents = 430,
            referenceDateKey = refund.dateKey
        )

        assertEquals(401, candidates.size)
        val rank = candidates.indexOfFirst { it.txId == sameDay.id }
        assertTrue("same-day purchase must be among the top 5, was $rank", rank in 0 until 5)
    }

    @Test
    fun `expense of the refund month beats older merchant match and fully refunded expenses sink`() {
        val oldBakery = tx(id = 1, dateKey = 20261030, cents = 634, name = "Bäckerei Sonnenschein")
        val decemberShop = tx(id = 2, dateKey = 20261203, cents = 345, name = "BackWerk")
        val refunded = tx(id = 3, dateKey = 20261202, cents = 500, name = "Gelato")
        val earlierRefund = tx(id = 4, dateKey = 20261203, cents = 500, type = TransactionType.REFUND, linkedRefundTxId = 3)
        val current = tx(id = 5, dateKey = 20261204, cents = 300, type = TransactionType.REFUND, linkedRefundTxId = 3)

        val candidates = buildExpenseLinkCandidates(
            existingTransactions = listOf(oldBakery, decemberShop, refunded, earlierRefund, current),
            excludeTxId = current.id,
            hintMerchant = "Bäcker",
            hintAmountCents = 300,
            referenceDateKey = current.dateKey
        )

        assertEquals(2L, candidates.first().txId)
        val gelato = candidates.single { it.txId == 3L }
        // Only the OTHER refund counts as already refunded, not the one being edited
        assertEquals(500L, gelato.alreadyRefundedCents)
        assertTrue(gelato.isFullyRefunded)
        // Fully refunded: below the open purchase of the same month
        assertTrue(candidates.indexOfFirst { it.txId == 3L } > candidates.indexOfFirst { it.txId == 2L })
    }

    // --- Refund beyond the expense -> income ----------------------------------------------------------------

    @Test
    fun `refund beyond the linked expense counts as variable income of the month`() {
        val shopping = CategoryEntity(id = 3, name = "Shopping")
        val amazon = tx(id = 1646, dateKey = 20261103, cents = 599, name = "Amazon", categoryId = 3)
        val opi = tx(id = 1923, dateKey = 20261124, cents = 600, type = TransactionType.REFUND, name = "Opi", categoryId = 3, linkedRefundTxId = 1646)
        val all = listOf(amazon, opi)

        val share = BookingImpactCalculations.buildRefundShares(all, emptyList()).getValue(opi.id)
        assertEquals(599L, share.refundPartCents)
        assertEquals(1L, share.excessCents)

        val income = MonthlyTotalCalculations.computeMonthlyIncomeCents("2026-11", emptyList(), all, listOf(shopping))
        assertEquals(1L, income)

        val budget = BudgetEntity(id = 1, name = "Shopping", categoryId = 3, limitCents = 10_000, period = BudgetPeriod.MONTHLY)
        val progress = BudgetCalculations.computeBudgetProgressList(listOf(budget), listOf(shopping), all, emptyList(), "2026-11").single()
        assertEquals(599L, progress.spentCents)
        assertEquals(599L, progress.refundedCents)
    }

    @Test
    fun `several refunds fill the expense in chronological order`() {
        val expense = tx(id = 1, dateKey = 20261101, cents = 1_000)
        val first = tx(id = 2, dateKey = 20261105, cents = 600, type = TransactionType.REFUND, linkedRefundTxId = 1)
        val second = tx(id = 3, dateKey = 20261110, cents = 600, type = TransactionType.REFUND, linkedRefundTxId = 1)

        val shares = BookingImpactCalculations.buildRefundShares(listOf(expense, second, first), emptyList())
        assertEquals(600L, shares.getValue(2).refundPartCents)
        assertEquals(0L, shares.getValue(2).excessCents)
        assertEquals(400L, shares.getValue(3).refundPartCents)
        assertEquals(200L, shares.getValue(3).excessCents)
    }

    // --- Refund of a spread expense ---------------------------------------------------------------------------

    @Test
    fun `refund of an expense spread over the year is spread the same way`() {
        val mobility = CategoryEntity(id = 5, name = "Mobilität")
        val repair = tx(
            id = 1, dateKey = 20260925, cents = 12_000, categoryId = 5,
            allocationMode = ExpenseAllocationMode.ANNUAL_SPREAD, spreadStart = "2026-09", spreadCount = 12
        )
        // The picker used to set the purchase month as target – it must not pull the whole refund into September
        val refund = tx(
            id = 2, dateKey = 20261113, cents = 6_000, type = TransactionType.REFUND, categoryId = 5,
            linkedRefundTxId = 1, refundTargetYearMonth = "2026-09"
        )
        val all = listOf(repair, refund)
        val budget = BudgetEntity(id = 1, name = "Mobilität", categoryId = 5, limitCents = 5_000, period = BudgetPeriod.MONTHLY)

        fun refundedIn(ym: String) =
            BudgetCalculations.computeBudgetProgressList(listOf(budget), listOf(mobility), all, emptyList(), ym).single().refundedCents

        assertEquals(500L, refundedIn("2026-09"))
        assertEquals(500L, refundedIn("2026-11"))
        assertEquals(500L, refundedIn("2027-08"))
        assertEquals(0L, refundedIn("2027-09"))

        val share = BookingImpactCalculations.buildRefundShares(all, emptyList()).getValue(2)
        assertEquals(2_000L, BookingImpactCalculations.refundImpactForYear(refund, 2026, share))
        assertEquals(4_000L, BookingImpactCalculations.refundImpactForYear(refund, 2027, share))
    }

    @Test
    fun `refund of a single-month expense keeps its chosen month`() {
        val expense = tx(id = 1, dateKey = 20261020, cents = 5_000)
        val refund = tx(id = 2, dateKey = 20261105, cents = 2_000, type = TransactionType.REFUND, linkedRefundTxId = 1, refundTargetYearMonth = "2026-10")
        val share = BookingImpactCalculations.buildRefundShares(listOf(expense, refund), emptyList()).getValue(2)

        assertEquals(2_000L, BookingImpactCalculations.refundImpactForMonth(refund, "2026-10", share))
        assertEquals(0L, BookingImpactCalculations.refundImpactForMonth(refund, "2026-11", share))
    }

    // --- Income back payment ------------------------------------------------------------------------------------

    private val bafoegFixed = FixedItemEntity(
        id = 10, title = "Bafög", type = FixedItemType.INCOME, amountCents = 12_600,
        interval = BillingInterval.MONTHLY, categoryId = 17, startYearMonth = "2026-09"
    )

    @Test
    fun `back payment linked to the Fixposten replaces its planned value in the covered months`() {
        val backPay = tx(
            id = 1653, dateKey = 20261113, cents = 37_800, type = TransactionType.INCOME, name = "Landeskasse Musterland",
            categoryId = 17, fixedItemId = 10,
            allocationMode = ExpenseAllocationMode.CUSTOM_RANGE, spreadStart = "2026-09", spreadCount = 2
        )
        val all = listOf(backPay)
        val fixed = listOf(bafoegFixed)

        assertEquals(18_900L, MonthlyTotalCalculations.computeMonthlyFixedIncomeCents("2026-09", fixed, all))
        assertEquals(18_900L, MonthlyTotalCalculations.computeMonthlyFixedIncomeCents("2026-10", fixed, all))
        // Booking month outside the range: the planned value stays
        assertEquals(12_600L, MonthlyTotalCalculations.computeMonthlyFixedIncomeCents("2026-11", fixed, all))
        assertTrue("2026-09" in BookingImpactCalculations.computeAvailableYearMonths(all, emptyList()))
    }

    @Test
    fun `back payment without Fixposten is variable income spread over its months`() {
        val bafoegCat = CategoryEntity(id = 17, name = "BAföG / Förderung", isIncome = true)
        val backPay = tx(
            id = 1, dateKey = 20261113, cents = 37_800, type = TransactionType.INCOME, categoryId = 17,
            allocationMode = ExpenseAllocationMode.CUSTOM_RANGE, spreadStart = "2026-09", spreadCount = 2
        )
        val all = listOf(backPay)

        assertEquals(18_900L, MonthlyTotalCalculations.computeMonthlyIncomeCents("2026-09", emptyList(), all, listOf(bafoegCat)))
        assertEquals(18_900L, MonthlyTotalCalculations.computeMonthlyIncomeCents("2026-10", emptyList(), all, listOf(bafoegCat)))
        assertEquals(0L, MonthlyTotalCalculations.computeMonthlyIncomeCents("2026-11", emptyList(), all, listOf(bafoegCat)))
        assertEquals(37_800L, TrendAndForecastCalculations.computeYearToDateSummary(2026, all).ongoingIncomeCents)
    }

    // --- ViewModel ----------------------------------------------------------------------------------------------

    @Test
    fun `changing the expense category moves linked refunds that were still in the old category`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val repo = FinanceRepository(db.dao())
            val vm = FinanzKompassViewModel(app, dbOverride = db, runStartupSync = false)
            val accId = repo.upsertAccount(AccountEntity(name = "Girokonto"))
            val freizeit = repo.upsertCategory(CategoryEntity(name = "Freizeit"))
            val shopping = repo.upsertCategory(CategoryEntity(name = "Shopping"))
            val other = repo.upsertCategory(CategoryEntity(name = "Sonstiges"))
            val expenseId = repo.upsertTransaction(tx(id = 0, dateKey = 20261201, cents = 7_550, categoryId = freizeit).copy(accountId = accId))
            val followingId = repo.upsertTransaction(
                tx(id = 0, dateKey = 20261203, cents = 2_000, type = TransactionType.REFUND, categoryId = freizeit, linkedRefundTxId = expenseId).copy(accountId = accId)
            )
            val deliberateId = repo.upsertTransaction(
                tx(id = 0, dateKey = 20261204, cents = 1_000, type = TransactionType.REFUND, categoryId = other, linkedRefundTxId = expenseId).copy(accountId = accId)
            )
            val expense = repo.getAllTransactionsOnce().single { it.id == expenseId }

            vm.saveTransactionNow(
                existing = expense,
                merchantInput = expense.merchantName,
                rawPurpose = "",
                amountCents = expense.amountCents,
                type = TransactionType.EXPENSE,
                yearMonth = expense.yearMonth,
                dayOfMonth = expense.dayOfMonth,
                accountId = accId,
                categoryId = shopping,
                allocationMode = ExpenseAllocationMode.SINGLE_MONTH,
                spreadMonthsCount = 1,
                incomeAllocationScope = IncomeAllocationScope.MONTHLY,
                fixedItemId = null,
                rememberMerchantRule = false
            )

            val byId = repo.getAllTransactionsOnce().associateBy { it.id }
            assertEquals(shopping, byId.getValue(followingId).categoryId)
            assertEquals(other, byId.getValue(deliberateId).categoryId)
        } finally {
            db.close()
        }
    }

    @Test
    fun `income saved as back payment keeps its spread`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val repo = FinanceRepository(db.dao())
            val vm = FinanzKompassViewModel(app, dbOverride = db, runStartupSync = false)
            val accId = repo.upsertAccount(AccountEntity(name = "Girokonto"))
            val bafoegCat = repo.upsertCategory(CategoryEntity(name = "BAföG", isIncome = true))

            vm.saveTransactionNow(
                existing = null,
                merchantInput = "Landeskasse Musterland",
                rawPurpose = "BAfoeG Nachz.",
                amountCents = 37_800,
                type = TransactionType.INCOME,
                yearMonth = "2026-11",
                dayOfMonth = 13,
                accountId = accId,
                categoryId = bafoegCat,
                allocationMode = ExpenseAllocationMode.CUSTOM_RANGE,
                spreadMonthsCount = 2,
                incomeAllocationScope = IncomeAllocationScope.MONTHLY,
                fixedItemId = null,
                rememberMerchantRule = false,
                spreadStartYearMonth = "2026-09"
            )

            val saved = repo.getAllTransactionsOnce().single()
            assertEquals(ExpenseAllocationMode.CUSTOM_RANGE, saved.allocationMode)
            assertEquals("2026-09", saved.spreadStartYearMonth)
            assertEquals(2, saved.spreadMonthsCount)
            assertNull(saved.linkedRefundTxId)
            assertEquals(18_900L, BookingImpactCalculations.incomeImpactForMonth(saved, "2026-10"))
        } finally {
            db.close()
        }
    }
}
