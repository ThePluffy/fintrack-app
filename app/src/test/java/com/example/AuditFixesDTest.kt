package com.example

import com.example.data.model.AccountEntity
import com.example.data.model.BalanceAnchorSource
import com.example.data.model.BudgetAllocationEntity
import com.example.data.model.BudgetEntity
import com.example.data.model.BudgetPeriod
import com.example.data.model.CategoryEntity
import com.example.data.model.ExpenseAllocationMode
import com.example.data.model.FixedItemEntity
import com.example.data.model.FixedItemType
import com.example.data.model.IncomeAllocationScope
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.domain.AccountBalanceCalculations
import com.example.domain.AnnualPoolCalculations
import com.example.domain.BookingImpactCalculations
import com.example.domain.BudgetCalculations
import com.example.domain.DateUtils
import com.example.domain.IndividualTariff
import com.example.domain.OverviewCalculations
import com.example.domain.OwnTransferMatcher
import com.example.domain.TrendAndForecastCalculations
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar

/** Regression tests for the confirmed bugs of audit area D (finance engine, matchers, planning). Made-up data only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AuditFixesDTest {

    private fun tx(
        id: Long,
        accountId: Long,
        dateKey: Int,
        cents: Long,
        type: String = TransactionType.EXPENSE,
        createdAt: Long = 1_000L * id,
        transferAccountId: Long? = null,
        categoryId: Long? = null,
        merchant: String = "Max Beispiel",
        purpose: String = ""
    ) = TransactionEntity(
        id = id,
        merchantName = merchant,
        rawPurpose = purpose,
        amountCents = cents,
        type = type,
        yearMonth = DateUtils.formatYearMonthKey(dateKey / 10000, dateKey / 100 % 100),
        dayOfMonth = dateKey % 100,
        dateKey = dateKey,
        accountId = accountId,
        categoryId = categoryId,
        externalHash = "h$id",
        createdAt = createdAt,
        transferAccountId = transferAccountId
    )

    // --- H1: receiving side of a transfer is judged by its own booking on the receiving account ---

    private val savings = AccountEntity(id = 1, name = "Tagesgeld", initialBalanceCents = 500_00)

    @Test
    fun `target csv imported before source csv does not count the transfer twice`() {
        val giro = AccountEntity(
            id = 2, name = "Girokonto", balanceAnchorCents = 1_000_00, balanceAnchorDateKey = 20261205,
            balanceAnchorMillis = 100_000, balanceAnchorSource = BalanceAnchorSource.CSV
        )
        // Giro CSV imported first (its incoming row is part of the statement balance), savings CSV an hour later
        val incoming = tx(1, giro.id, 20261203, 100_00, TransactionType.TRANSFER, createdAt = 90_000)
        val outgoing = tx(2, savings.id, 20261203, 100_00, TransactionType.TRANSFER, createdAt = 110_000, transferAccountId = giro.id)
        val all = listOf(incoming, outgoing)

        val balances = AccountBalanceCalculations.computeAccountBalances(listOf(savings, giro), all, 20261210)
            .associate { it.account.id to it.balanceCents }
        assertEquals(1_000_00L, balances[giro.id])
        assertEquals(400_00L, balances[savings.id])

        val since = AccountBalanceCalculations.bookingsSinceAnchor(giro.id, 20261205, 100_000, BalanceAnchorSource.CSV, all, 20261210)
        assertEquals(0, since.count)
        assertEquals(0L, since.sumCents)
    }

    @Test
    fun `live payout stored before a manual balance counts once the bank credit arrives`() {
        val giro = AccountEntity(
            id = 2, name = "Girokonto", balanceAnchorCents = 1_000_00, balanceAnchorDateKey = 20261206,
            balanceAnchorMillis = 100_000, balanceAnchorSource = BalanceAnchorSource.MANUAL
        )
        val broker = AccountEntity(id = 3, name = "Trade Republic")
        // Push at 09:00, balance typed at 10:00, the bank credits the money a day later
        val payout = tx(1, broker.id, 20261206, 100_00, TransactionType.TRANSFER, createdAt = 90_000, transferAccountId = giro.id)
        val credit = tx(2, giro.id, 20261207, 100_00, TransactionType.TRANSFER, createdAt = 120_000)
        fun giroBalance(txs: List<TransactionEntity>) =
            AccountBalanceCalculations.computeAccountBalances(listOf(giro, broker), txs, 20261210).first { it.account.id == giro.id }.balanceCents

        assertEquals("credit not there yet: old rule", 1_000_00L, giroBalance(listOf(payout)))
        assertEquals(1_100_00L, giroBalance(listOf(payout, credit)))
        val since = AccountBalanceCalculations.bookingsSinceAnchor(giro.id, 20261206, 100_000, BalanceAnchorSource.MANUAL, listOf(payout, credit), 20261210)
        assertEquals(1, since.count)
        assertEquals(100_00L, since.sumCents)
    }

    @Test
    fun `two equal transfers use each receiving booking once`() {
        val giro = AccountEntity(
            id = 2, name = "Girokonto", balanceAnchorCents = 1_000_00, balanceAnchorDateKey = 20261205,
            balanceAnchorMillis = 100_000, balanceAnchorSource = BalanceAnchorSource.CSV
        )
        // First one already in the giro statement, the second one arrived after it
        val inOld = tx(1, giro.id, 20261203, 50_00, TransactionType.TRANSFER, createdAt = 90_000)
        val inNew = tx(2, giro.id, 20261206, 50_00, TransactionType.TRANSFER, createdAt = 130_000)
        val outOld = tx(3, savings.id, 20261203, 50_00, TransactionType.TRANSFER, createdAt = 110_000, transferAccountId = giro.id)
        val outNew = tx(4, savings.id, 20261206, 50_00, TransactionType.TRANSFER, createdAt = 120_000, transferAccountId = giro.id)
        val balance = AccountBalanceCalculations.computeAccountBalances(listOf(savings, giro), listOf(inOld, inNew, outOld, outNew), 20261210)
            .first { it.account.id == giro.id }.balanceCents
        assertEquals(1_050_00L, balance)
    }

    // --- M2: income assigned to the annual budget doesn't also relieve the monthly budget ---

    @Test
    fun `annual scoped income in a monthly budget category counts only in the annual pool`() {
        val electronics = CategoryEntity(id = 5, name = "Elektronik")
        val budget = BudgetEntity(id = 1, name = "Elektronik", categoryId = 5, limitCents = 200_00)
        val salary = FixedItemEntity(id = 1, title = "Gehalt", type = FixedItemType.INCOME, amountCents = 3_000_00)
        val bought = tx(1, 1, 20260310, 300_00, categoryId = 5)
        val sold = tx(2, 1, 20260312, 100_00, TransactionType.INCOME, categoryId = 5)
        fun check(scope: String, expectedNetSpent: Long, expectedPoolIncome: Long) {
            val txs = listOf(bought, sold.copy(incomeAllocationScope = scope))
            val progress = BudgetCalculations.computeBudgetProgressList(listOf(budget), listOf(electronics), txs, emptyList(), "2026-03").single()
            assertEquals(scope, expectedNetSpent, progress.netSpentCents)
            val pool = AnnualPoolCalculations.computeAnnualPoolBreakdown(
                2026, listOf(salary), txs, emptyList(), emptyList(), listOf(electronics), listOf(budget), "2026-03"
            )
            assertEquals(scope, expectedPoolIncome, pool.annualScopedIncomeCents)
        }
        check(IncomeAllocationScope.ANNUAL, 300_00, 100_00)
        check(IncomeAllocationScope.MONTHLY, 200_00, 0)
    }

    // --- N1: spread bookings add up to the amount ---

    @Test
    fun `spread bookings add up to exactly the amount`() {
        fun spread(cents: Long, mode: String, months: Int, start: String = "2026-01", type: String = TransactionType.EXPENSE) =
            tx(1, 1, DateUtils.makeDateKey(start, 15), cents, type).copy(
                allocationMode = mode, spreadMonthsCount = months, spreadStartYearMonth = start
            )
        val months = (0 until 24).map { DateUtils.addMonths("2026-01", it) }
        for ((cents, mode, count) in listOf(
            Triple(100_00L, ExpenseAllocationMode.CUSTOM_RANGE, 3),
            Triple(10_00L, ExpenseAllocationMode.CUSTOM_RANGE, 6),
            Triple(500_00L, ExpenseAllocationMode.ANNUAL_SPREAD, 12)
        )) {
            val expense = spread(cents, mode, count)
            assertEquals("$cents/$count", cents, months.sumOf { BookingImpactCalculations.expenseImpactForMonth(expense, it) })
            assertEquals("$cents/$count", BookingImpactCalculations.expenseImpactForYear(expense, 2026), months.sumOf { BookingImpactCalculations.expenseImpactForMonth(expense, it) })
        }
        // 33,34 + 33,33 + 33,33: never more than a cent apart
        val third = spread(100_00, ExpenseAllocationMode.CUSTOM_RANGE, 3)
        assertEquals(listOf(33_34L, 33_33L, 33_33L), months.take(3).map { BookingImpactCalculations.expenseImpactForMonth(third, it) })

        val acrossYears = spread(500_00, ExpenseAllocationMode.ANNUAL_SPREAD, 12, start = "2026-11")
        assertEquals(500_00L, BookingImpactCalculations.expenseImpactForYear(acrossYears, 2026) + BookingImpactCalculations.expenseImpactForYear(acrossYears, 2027))

        val backPay = spread(100_00, ExpenseAllocationMode.CUSTOM_RANGE, 3, type = TransactionType.INCOME)
        assertEquals(100_00L, months.sumOf { BookingImpactCalculations.incomeImpactForMonth(backPay, it) })

        val refund = tx(2, 1, 20260120, 10_00, TransactionType.REFUND)
        val share = BookingImpactCalculations.RefundShare(10_00, 0, spread(100_00, ExpenseAllocationMode.CUSTOM_RANGE, 6))
        assertEquals(10_00L, months.sumOf { BookingImpactCalculations.refundImpactForMonth(refund, it, share) })
    }

    // --- N2: daily amount of a future month ---

    @Test
    fun `daily amount of a future month divides by its days`() {
        val salary = FixedItemEntity(id = 1, title = "Gehalt", type = FixedItemType.INCOME, amountCents = 3_200_00)
        val january = OverviewCalculations.computeOverviewSummary(
            "2027-01", 1, listOf(salary), emptyList(), emptyList(), emptyList(), emptyList(), todayDateKey = 20261207
        )
        assertEquals(31, january.remainingDays)
        assertEquals(10_323L, january.dailyAvailableCents) // 3.200 € / 31
        // The current month still counts today
        val december = OverviewCalculations.computeOverviewSummary(
            "2026-12", 1, listOf(salary), emptyList(), emptyList(), emptyList(), emptyList(), todayDateKey = 20261207
        )
        assertEquals(24, december.remainingDays)
        assertEquals(12_800L, december.dailyAvailableCents) // 3.200 € / 25
    }

    // --- N3, Z1: individual tariff questions ---

    private val now = 1_795_000_000_000L
    private val car = FixedItemEntity(id = 11, title = "Kfz-Versicherung", amountCents = 6_000, isContract = true)
    private val health = FixedItemEntity(id = 12, title = "Krankenversicherung", amountCents = 40_000, isContract = true)

    @Test
    fun `question labels themselves are no benefit that ends with the contract`() {
        fun benefits(item: FixedItemEntity, details: String) = IndividualTariff.hasNonTransferableBenefits(item.copy(tariffDetails = details))
        assertFalse(benefits(car, "SF 4\nSondereinstufung oder Rabatt nur bei diesem Versicherer: weiß ich nicht"))
        assertFalse(benefits(car, "Sondereinstufung oder Rabatt nur bei diesem Versicherer: gar nichts"))
        assertFalse(benefits(health, "Was würdest du bei einem Wechsel verlieren: weiß nicht"))
        assertTrue(benefits(car, "Sondereinstufung oder Rabatt nur bei diesem Versicherer: Young-Driver"))
        assertTrue(benefits(health, "Was würdest du bei einem Wechsel verlieren: Altersrückstellungen"))
        assertTrue("free text stays whole", benefits(car, "Treue: ja"))

        val stored = IndividualTariff.withAnswer(car, "${car.title}: Sondereinstufung oder Rabatt nur bei diesem Versicherer", "weiß ich nicht")
        assertFalse(IndividualTariff.hasNonTransferableBenefits(stored))
    }

    @Test
    fun `answered question with a question mark is not asked again`() {
        var item = health
        val questions = IndividualTariff.openQuestions(health, now)
        assertTrue(questions.any { it.question.endsWith("?") })
        questions.forEach { item = IndividualTariff.withAnswer(item, it.question, "Antwort") }
        assertTrue(IndividualTariff.openQuestions(item, now).isEmpty())
    }

    // --- N4: bank recognition of own transfers ---

    @Test
    fun `bank names are matched as words and IBANs in blocks of four`() {
        fun certain(from: AccountEntity, to: AccountEntity, purpose: String): Int {
            val out = tx(1, from.id, 20261103, 250_00, purpose = purpose)
            val inc = tx(2, to.id, 20261103, 250_00, TransactionType.INCOME)
            return OwnTransferMatcher.analyze(listOf(from, to), listOf(out, inc)).certain.size
        }
        val sparkasse = AccountEntity(id = 1, name = "Sparkasse Giro")
        assertEquals("DKB Banking is DKB", 1, certain(sparkasse, AccountEntity(id = 2, name = "DKB Banking"), "Umbuchung BYLADEM1001"))
        assertEquals(1, certain(sparkasse, AccountEntity(id = 2, name = "ING Extra-Konto"), "Umbuchung DE12 5001 0517 0123 4567 89"))
        assertEquals("Spending is no ING", 0, certain(sparkasse, AccountEntity(id = 2, name = "Spending"), "Umbuchung INGDDEFF"))
    }

    // --- N9: reallocation without target month raises a monthly budget only once ---

    private fun millisOf(year: Int, month: Int, day: Int): Long =
        Calendar.getInstance(DateUtils.berlinTimeZone).apply { clear(); set(year, month - 1, day, 12, 0) }.timeInMillis

    @Test
    fun `reallocation without target month counts in one month only`() {
        val food = CategoryEntity(id = 5, name = "Lebensmittel")
        val budget = BudgetEntity(id = 1, name = "Lebensmittel", categoryId = 5, limitCents = 200_00)
        val alloc = BudgetAllocationEntity(id = 1, year = 2026, targetYearMonth = "", budgetId = 1, amountCents = 100_00, createdAt = millisOf(2026, 3, 15))
        fun limit(ym: String, a: BudgetAllocationEntity = alloc) =
            BudgetCalculations.computeBudgetProgressList(listOf(budget), listOf(food), emptyList(), listOf(a), ym).single().effectiveLimitCents

        assertEquals(300_00L, limit("2026-03"))
        assertEquals(200_00L, limit("2026-04"))
        assertEquals(200_00L, limit("2027-03"))
        val madeLastYear = alloc.copy(createdAt = millisOf(2025, 12, 20))
        assertEquals(300_00L, limit("2026-01", madeLastYear))
        assertEquals(200_00L, limit("2026-03", madeLastYear))
        // Explicit target month and annual budgets as before
        assertEquals(300_00L, limit("2026-06", alloc.copy(targetYearMonth = "2026-06")))
        assertTrue(BudgetCalculations.allocationAppliesTo(alloc, budget.copy(period = BudgetPeriod.ANNUAL), "2026-09"))

        val overview = OverviewCalculations.computeOverviewSummary("2026-04", 1, emptyList(), listOf(budget), listOf(food), emptyList(), listOf(alloc), 20260410)
        val planned = OverviewCalculations.computePlannedFreeMoneySummary("2026-04", emptyList(), overview, listOf(budget), listOf(alloc))
        assertEquals(0L, planned.extraAllocatedMonthlyCents)
        val march = TrendAndForecastCalculations.computeNextMonthForecast("2026-02", emptyList(), listOf(budget), allocations = listOf(alloc))
        val april = TrendAndForecastCalculations.computeNextMonthForecast("2026-03", emptyList(), listOf(budget), allocations = listOf(alloc))
        assertEquals(300_00L, march.expectedBudgetsCents)
        assertEquals(200_00L, april.expectedBudgetsCents)
    }
}
