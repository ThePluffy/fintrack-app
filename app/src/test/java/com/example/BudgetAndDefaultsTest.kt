package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.ai.AiBudgetSuggestion
import com.example.data.db.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.AccountType
import com.example.data.model.BillingInterval
import com.example.data.model.BudgetEntity
import com.example.data.model.BudgetPeriod
import com.example.data.model.CategoryEntity
import com.example.data.model.ExpenseAllocationMode
import com.example.data.model.FixedItemEntity
import com.example.data.model.FixedItemType
import com.example.data.model.IncomeAllocationScope
import com.example.data.model.MonthlySavingsEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.model.autoFixedPurpose
import com.example.data.repository.FinanceRepository
import com.example.domain.AccountBalanceCalculations
import com.example.domain.AnnualPoolCalculations
import com.example.domain.BudgetCalculations
import com.example.domain.DateUtils
import com.example.domain.OverviewCalculations
import com.example.domain.OverviewSummary
import com.example.domain.PlannerCalculations
import com.example.domain.PlannerItem
import com.example.domain.TrendAndForecastCalculations
import com.example.ui.screens.shouldStartOnboarding
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BudgetAndDefaultsTest {

    private val ym = "2026-11"
    private val wohnen = CategoryEntity(id = 1, name = "Wohnen")
    private val income = FixedItemEntity(id = 1, title = "Gehalt", type = FixedItemType.INCOME, amountCents = 200_000)
    private val rent = FixedItemEntity(id = 2, title = "Miete", type = FixedItemType.EXPENSE, amountCents = 50_000, categoryId = 1)
    private val rentBooking = expense(1, 50_000, fixedItemId = 2)

    private fun expense(id: Long, cents: Long, fixedItemId: Long? = null, type: String = TransactionType.EXPENSE) =
        TransactionEntity(
            id = id, merchantName = "T$id", amountCents = cents, type = type, yearMonth = ym,
            dateKey = 20261101, accountId = 1, categoryId = 1, fixedItemId = fixedItemId
        )

    private fun overview(limit: Long, transactions: List<TransactionEntity>): OverviewSummary =
        OverviewCalculations.computeOverviewSummary(
            selectedYearMonth = ym,
            financialMonthStartDay = 1,
            fixedItems = listOf(income, rent),
            budgets = listOf(BudgetEntity(id = 1, name = "Wohnen", categoryId = 1, limitCents = limit, period = BudgetPeriod.MONTHLY)),
            categories = listOf(wohnen),
            transactions = transactions,
            allocations = emptyList()
        )

    private fun assertBarMatchesIncome(o: OverviewSummary) =
        assertEquals(o.totalMonthlyIncomeCents, o.segments.sumOf { it.amountCents })

    @Test
    fun `fixed cost in a budgeted category is counted once - booked or still planned`() {
        for (transactions in listOf(listOf(rentBooking), emptyList())) {
            val o = overview(60_000, transactions)
            assertEquals(50_000L, o.fixedExpensesCents)
            assertEquals(0L, o.budgetSpentCents)
            assertEquals(150_000L, o.availableCents)
            assertBarMatchesIncome(o)
        }
    }

    @Test
    fun `variable spending in the same category is still deducted`() {
        // 500 rent + 80 variable: only the 80 are gone, the rest of the budget is still free
        assertEquals(142_000L, overview(60_000, listOf(rentBooking, expense(2, 8_000))).availableCents)
        // 500 rent + 250 variable exceeds the budget by 150
        val over = overview(60_000, listOf(rentBooking, expense(2, 25_000)))
        assertEquals(125_000L, over.availableCents)
        assertBarMatchesIncome(over)
        // Same while the rent is only planned
        assertEquals(125_000L, overview(60_000, listOf(expense(2, 25_000))).availableCents)
    }

    @Test
    fun `fixed cost above the budget limit deducts nothing on top`() {
        val o = overview(30_000, listOf(rentBooking))
        assertEquals(0L, o.budgetSpentCents)
        assertEquals(150_000L, o.availableCents)
        assertBarMatchesIncome(o)
    }

    @Test
    fun `unspent budget is still available`() {
        val o = OverviewCalculations.computeOverviewSummary(
            ym, 1, listOf(income, rent.copy(categoryId = null)),
            listOf(BudgetEntity(id = 1, name = "Wohnen", categoryId = 1, limitCents = 60_000)),
            listOf(wohnen), emptyList(), emptyList()
        )
        assertEquals(0L, o.budgetSpentCents)
        assertEquals(150_000L, o.availableCents)
        assertTrue(o.segments.none { it.id.startsWith("budget") })
    }

    @Test
    fun `segments carry the categories to filter bookings by`() {
        val o = overview(60_000, listOf(expense(2, 8_000), expense(3, 700).copy(categoryId = null)))
        assertEquals(setOf<Long?>(1L), o.segments.single { it.id == "budget_1" }.categoryIds)
        assertEquals(setOf<Long?>(null), o.segments.single { it.id == "other" }.categoryIds)
        assertBarMatchesIncome(o)
    }

    @Test
    fun `limit proximity ranks overspending without limit first`() {
        fun progress(limit: Long, spent: Long) = com.example.domain.BudgetProgress(
            BudgetEntity(id = 1, name = "B", categoryId = 1, limitCents = limit), null, limit, 0L, limit, spent, 0L
        )
        val sorted = listOf(progress(100, 10), progress(0, 5), progress(100, 130), progress(0, 0), progress(1_000, 900))
            .sortedByDescending { it.limitProximity }
        assertEquals(listOf(5L, 130L, 900L, 10L, 0L), sorted.map { it.spentCents })
    }

    @Test
    fun `fixed costs including yearly costs do not play into budgets, matching the overview`() {
        val monthlyBudget = BudgetEntity(id = 1, name = "Wohnen", categoryId = 1, limitCents = 60_000, period = BudgetPeriod.MONTHLY)
        val annualBudget = BudgetEntity(id = 2, name = "Wohnen Jahr", categoryId = 1, limitCents = 100_000, period = BudgetPeriod.ANNUAL)
        val yearlyFixed = FixedItemEntity(
            id = 3, title = "Hausrat", amountCents = 24_000, interval = BillingInterval.ANNUAL, categoryId = 1
        )
        val yearlyPayment = expense(10, 24_000, fixedItemId = 3).copy(
            allocationMode = ExpenseAllocationMode.ANNUAL_SPREAD,
            spreadStartYearMonth = ym,
            spreadMonthsCount = 12
        )
        val yearlyShare = expense(11, 2_000, fixedItemId = 3).copy(
            isAutoGeneratedFixed = true,
            rawPurpose = autoFixedPurpose(BillingInterval.ANNUAL)
        )
        val variable = expense(12, 8_000)
        val txs = listOf(rentBooking, yearlyPayment, yearlyShare, variable)

        val progress = BudgetCalculations.computeBudgetProgressList(
            budgets = listOf(monthlyBudget, annualBudget),
            categories = listOf(wohnen),
            transactions = txs,
            allocations = emptyList(),
            selectedYearMonth = ym
        )
        val monthlyProgress = progress.first { it.budget.id == 1L }
        val annualProgress = progress.first { it.budget.id == 2L }
        val o = OverviewCalculations.computeOverviewSummary(
            selectedYearMonth = ym,
            financialMonthStartDay = 1,
            fixedItems = listOf(income, rent, yearlyFixed),
            budgets = listOf(monthlyBudget),
            categories = listOf(wohnen),
            transactions = txs,
            allocations = emptyList()
        )

        // Monthly and annual budgets only count variable spending (80 EUR), matching Overview's budget segment
        assertEquals(8_000L, monthlyProgress.netSpentCents)
        assertEquals(8_000L, annualProgress.netSpentCents)
        assertEquals(o.budgetSpentCents, monthlyProgress.netSpentCents)
        assertEquals(52_000L, o.fixedExpensesCents)
        assertEquals(0L, BudgetCalculations.computeOverdrawnTotalCents(progress))
    }

    @Test
    fun `next month forecast reserves fixed costs and variable budgets separately`() {
        val forecast = TrendAndForecastCalculations.computeNextMonthForecast(
            ym, listOf(income, rent), listOf(BudgetEntity(id = 1, name = "Wohnen", categoryId = 1, limitCents = 60_000))
        )
        assertEquals(50_000L, forecast.expectedFixedExpensesCents)
        assertEquals(60_000L, forecast.expectedBudgetsCents)
        assertEquals(90_000L, forecast.expectedFreeCents)
    }

    private fun withRepository(block: suspend (FinanceRepository) -> Unit) = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            block(FinanceRepository(db.dao()))
        } finally {
            db.close()
        }
    }

    @Test
    fun `deleted auto booking does not come back and can be restored`() = withRepository { repo ->
        repo.initializeDefaults()
        repo.upsertAccount(AccountEntity(name = "Girokonto"))
        val month = DateUtils.currentYearMonth()
        repo.upsertFixedItem(rent.copy(id = 0, categoryId = null))
        repo.ensureAutoFixedTransactionsForMonth(month)
        val auto = repo.getAllTransactionsOnce().single()

        assertTrue(repo.deleteTransactionByUser(auto))
        assertEquals(0, repo.ensureAutoFixedTransactionsForMonth(month))
        val stored = repo.getAllTransactionsOnce().single()
        assertTrue(stored.isHidden)
        assertEquals(0L, AccountBalanceCalculations.computeAccountBalances(repo.getAccountsOnce(), listOf(stored)).sumOf { it.balanceCents })

        // Other months are unaffected
        assertEquals(1, repo.ensureAutoFixedTransactionsForMonth(DateUtils.addMonths(month, 1)))

        // Regular bookings are still really deleted
        val regularId = repo.upsertTransaction(expense(0, 1_000))
        assertFalse(repo.deleteTransactionByUser(repo.getAllTransactionsOnce().first { it.id == regularId }))
        assertTrue(repo.getAllTransactionsOnce().none { it.id == regularId })
    }

    @Test
    fun `deleted defaults stay deleted on restart but a fresh or reset database is seeded`() = withRepository { repo ->
        repo.initializeDefaults()
        assertTrue(repo.getCategoriesOnce().any { it.name == "Zinsen" })

        repo.deleteCategory(repo.getCategoriesOnce().first { it.name == "Zinsen" })
        repo.initializeDefaults()
        assertTrue(repo.getCategoriesOnce().none { it.name == "Zinsen" })

        repo.clearAllAndReseed()
        assertTrue(repo.getCategoriesOnce().any { it.name == "Zinsen" })
    }

    @Test
    fun `a new user starts with an empty cash account but without goals or bookings`() = withRepository { repo ->
        repo.initializeDefaults()
        repo.initializeDefaults()
        val cash = repo.getAccountsOnce().single()
        assertEquals("Bargeld", cash.name)
        assertEquals(AccountType.CASH, cash.accountType)
        assertEquals(0L, AccountBalanceCalculations.computeAccountBalances(listOf(cash), emptyList()).single().balanceCents)
        assertTrue(repo.getSavingsGoalsOnce().isEmpty())
        assertTrue(repo.getAllTransactionsOnce().isEmpty())
        assertTrue(repo.getCategoriesOnce().isNotEmpty())
        // Fixposten without an account are not booked automatically, neither without a bank account nor on cash
        repo.upsertFixedItem(rent.copy(id = 0, categoryId = null))
        assertEquals(0, repo.ensureAutoFixedTransactionsForMonth(DateUtils.currentYearMonth()))
        assertTrue(repo.getAllTransactionsOnce().isEmpty())
    }

    @Test
    fun `setup wizard only starts for an empty install that has not finished it`() {
        val accounts = listOf(AccountEntity(id = 1, name = "Giro"), AccountEntity(id = 2, name = "Depot"))
        assertTrue(shouldStartOnboarding(onboardingDone = false, accounts = emptyList(), transactions = emptyList()))
        assertFalse(shouldStartOnboarding(onboardingDone = true, accounts = emptyList(), transactions = emptyList()))
        assertFalse(shouldStartOnboarding(onboardingDone = false, accounts = accounts, transactions = emptyList()))
        assertFalse(shouldStartOnboarding(onboardingDone = false, accounts = emptyList(), transactions = listOf(rentBooking)))
    }

    @Test
    fun `planned free money summary subtracts budget and unbudgeted spending from planned margin`() {
        val shopping = CategoryEntity(id = 2, name = "Shopping")
        val urlaub = CategoryEntity(id = 3, name = "Urlaub", budgetPeriod = BudgetPeriod.ANNUAL)
        val txs = listOf(
            expense(10, 12_000), // budgeted in Wohnen (id = 1)
            expense(11, 4_500).copy(categoryId = 2) // unbudgeted in Shopping
        )
        val budgets = listOf(
            BudgetEntity(id = 1, name = "Wohnen", categoryId = 1, limitCents = 30_000, period = BudgetPeriod.MONTHLY),
            BudgetEntity(id = 2, name = "Urlaub", categoryId = 3, limitCents = 120_000, period = BudgetPeriod.ANNUAL)
        )
        val allocations = listOf(
            com.example.data.model.BudgetAllocationEntity(
                id = 1,
                budgetId = 1,
                year = 2026,
                targetYearMonth = ym,
                amountCents = 5_000
            )
        )
        val o = OverviewCalculations.computeOverviewSummary(
            selectedYearMonth = ym,
            financialMonthStartDay = 1,
            fixedItems = listOf(income, rent),
            budgets = budgets,
            categories = listOf(wohnen, shopping, urlaub),
            transactions = txs,
            allocations = allocations
        )
        val pfm = OverviewCalculations.computePlannedFreeMoneySummary(ym, listOf(income, rent), o, budgets, allocations)
        // 2000 income - 500 rent = 1500 planned free; 1500 - 120 - 45 = 1335 remaining
        assertEquals(150_000L, pfm.plannedFreeCents)
        assertEquals(16_500L, pfm.netVariableSpentCents)
        assertEquals(133_500L, pfm.remainingPlannedFreeCents)
        // Monthly budget base limit = 300 € (annual 1200 € & extra allocation +50 € do not count against monthly planned free)
        assertEquals(30_000L, pfm.plannedMonthlyBudgetsCents)
        assertEquals(5_000L, pfm.extraAllocatedMonthlyCents)
        assertEquals(-120_000L, pfm.budgetsVsPlannedFreeDeltaCents)
        assertEquals(120_000L, pfm.unplannedFreeCents)
        assertEquals(0L, pfm.overPlannedBudgetsCents)

        // When monthly budgets exceed planned free money (1700 € > 1500 € -> +200 € drüber)
        val overPlannedBudgets = listOf(
            BudgetEntity(id = 1, name = "Wohnen", categoryId = 1, limitCents = 90_000, period = BudgetPeriod.MONTHLY),
            BudgetEntity(id = 3, name = "Shopping", categoryId = 2, limitCents = 80_000, period = BudgetPeriod.MONTHLY)
        )
        val overPfm = OverviewCalculations.computePlannedFreeMoneySummary(ym, listOf(income, rent), o, overPlannedBudgets)
        assertEquals(170_000L, overPfm.plannedMonthlyBudgetsCents)
        assertEquals(20_000L, overPfm.budgetsVsPlannedFreeDeltaCents)
        assertEquals(0L, overPfm.unplannedFreeCents)
        assertEquals(20_000L, overPfm.overPlannedBudgetsCents)
    }

    @Test
    fun `ai budget suggestions never enlarge budgets beyond income and keep existing budget names`() {
        val foodCat = CategoryEntity(id = 10, name = "Lebensmittel")
        val funCat = CategoryEntity(id = 11, name = "Freizeit & Sport")
        val existing = listOf(
            BudgetEntity(id = 1, name = "Mein Wocheneinkauf", categoryId = 10, limitCents = 30_000, period = BudgetPeriod.MONTHLY),
            BudgetEntity(id = 2, name = "Freizeit", categoryId = 11, limitCents = 20_000, period = BudgetPeriod.MONTHLY)
        )
        // Income = 1.000 €, Fixed = 500 € -> available for budgets = 500 €; existing budgets already = 500 € (0 € headroom!)
        val rawSuggestions = listOf(
            AiBudgetSuggestion(
                title = "Lebensmittel aufstocken!",
                categoryName = "Lebensmittel",
                suggestedLimitCents = 40_000, // Increase by +100 € -> MUST BE BLOCKED!
                period = BudgetPeriod.MONTHLY,
                reason = "Du hast mehr ausgegeben."
            ),
            AiBudgetSuggestion(
                title = "Lebensmittel-Ausgaben senken",
                categoryName = "Lebensmittel",
                suggestedLimitCents = 25_000, // Reduction to 250 € -> ALLOWED & preserves "Mein Wocheneinkauf"!
                period = BudgetPeriod.MONTHLY,
                reason = "Spart 50 € pro Monat."
            )
        )

        val filtered = BudgetCalculations.filterValidBudgetSuggestions(
            suggestions = rawSuggestions,
            categories = listOf(foodCat, funCat),
            existingBudgets = existing,
            monthlyIncomeCents = 100_000L,
            monthlyFixedExpensesCents = 50_000L,
            freeYearMoneyCents = 0L
        )
        assertEquals(1, filtered.size)
        assertEquals("Mein Wocheneinkauf", filtered.single().title)
        assertEquals(25_000L, filtered.single().suggestedLimitCents)
    }

    @Test
    fun `ai budget reallocation allows lowering one budget and raising another simultaneously within income`() {
        val foodCat = CategoryEntity(id = 10, name = "Lebensmittel")
        val shopCat = CategoryEntity(id = 11, name = "Shopping")
        val funCat = CategoryEntity(id = 12, name = "Freizeit & Sport")
        val existing = listOf(
            BudgetEntity(id = 1, name = "Mein Wocheneinkauf", categoryId = 10, limitCents = 25_000, period = BudgetPeriod.MONTHLY),
            BudgetEntity(id = 2, name = "Kleidung & Deko", categoryId = 11, limitCents = 15_000, period = BudgetPeriod.MONTHLY),
            BudgetEntity(id = 3, name = "Freizeit", categoryId = 12, limitCents = 10_000, period = BudgetPeriod.MONTHLY)
        )
        // Income = 1.000 €, Fixed = 500 € -> available = 500 €; existing budgets = 500 € (0 € headroom!)

        // 1) Explicit simultaneous reallocation (-50 € Shopping, +50 € Lebensmittel -> net 0 €): ACCEPTED & both names kept!
        val explicitShift = listOf(
            AiBudgetSuggestion(
                title = "Lebensmittel erhöhen",
                categoryName = "Lebensmittel",
                suggestedLimitCents = 30_000,
                period = BudgetPeriod.MONTHLY,
                reason = "50 € aus Shopping in Lebensmittel umschichten.",
                reduceCategoryName = "Shopping",
                reduceToLimitCents = 10_000
            ),
            // Net +30 € increase (-20 € Freizeit, +50 € Shopping) exceeds 0 € headroom -> REJECTED!
            AiBudgetSuggestion(
                title = "Shopping erhöhen",
                categoryName = "Shopping",
                suggestedLimitCents = 20_000,
                period = BudgetPeriod.MONTHLY,
                reason = "Zu hoch.",
                reduceCategoryName = "Freizeit & Sport",
                reduceToLimitCents = 8_000
            )
        )
        val resExplicit = BudgetCalculations.filterValidBudgetSuggestions(
            suggestions = explicitShift,
            categories = listOf(foodCat, shopCat, funCat),
            existingBudgets = existing,
            monthlyIncomeCents = 100_000L,
            monthlyFixedExpensesCents = 50_000L
        )
        assertEquals(1, resExplicit.size)
        val shift = resExplicit.single()
        assertTrue(shift.isReallocation)
        assertEquals("Mein Wocheneinkauf", shift.title)
        assertEquals("Kleidung & Deko", shift.reduceBudgetTitle)
        assertEquals(30_000L, shift.suggestedLimitCents)
        assertEquals(10_000L, shift.reduceToLimitCents)

        // 2) Separate AI array items in reverse order ([Increase +50 €, Reduce -50 €]) get paired into one reallocation!
        val separateItems = listOf(
            AiBudgetSuggestion(
                title = "Lebensmittel",
                categoryName = "Lebensmittel",
                suggestedLimitCents = 30_000,
                period = BudgetPeriod.MONTHLY,
                reason = "Mehr Puffer für Einkäufe."
            ),
            AiBudgetSuggestion(
                title = "Shopping",
                categoryName = "Shopping",
                suggestedLimitCents = 10_000,
                period = BudgetPeriod.MONTHLY,
                reason = "Kaum genutzt."
            )
        )
        val resPaired = BudgetCalculations.filterValidBudgetSuggestions(
            suggestions = separateItems,
            categories = listOf(foodCat, shopCat, funCat),
            existingBudgets = existing,
            monthlyIncomeCents = 100_000L,
            monthlyFixedExpensesCents = 50_000L
        )
        assertEquals(1, resPaired.size)
        assertTrue(resPaired.single().isReallocation)
        assertEquals("Mein Wocheneinkauf", resPaired.single().title)
        assertEquals("Kleidung & Deko", resPaired.single().reduceBudgetTitle)
    }

    @Test
    fun `income assigned to savings goal increases balance and saved total without inflating free money`() {
        val acc = AccountEntity(id = 1, name = "Giro", initialBalanceCents = 100_000L)
        val bonusCat = CategoryEntity(id = 5, name = "Nebeneinkommen", isIncome = true)
        val goalIncome = TransactionEntity(
            id = 50,
            merchantName = "Steuererstattung",
            amountCents = 40_000L,
            type = TransactionType.INCOME,
            yearMonth = ym,
            dayOfMonth = 10,
            dateKey = 20261110,
            accountId = 1,
            categoryId = 5,
            incomeAllocationScope = IncomeAllocationScope.SAVINGS_GOAL,
            savingsGoalId = 7L
        )
        val txs = listOf(goalIncome)

        // Account balance increases by +400 EUR
        val balance = AccountBalanceCalculations.computeAccountBalances(listOf(acc), txs, todayKey = 20261130).single().balanceCents
        assertEquals(140_000L, balance)

        // Total saved in year includes monthly savings + goal-assigned incomes
        val savedTotal = AnnualPoolCalculations.computeTotalSavedInYearCents(
            2026,
            listOf(MonthlySavingsEntity(ym, savedCents = 10_000L)),
            txs
        )
        assertEquals(50_000L, savedTotal)

        // Monthly available money and free year money do NOT include the earmarked 400 EUR
        val o = OverviewCalculations.computeOverviewSummary(
            selectedYearMonth = ym,
            financialMonthStartDay = 1,
            fixedItems = listOf(income, rent),
            budgets = emptyList(),
            categories = listOf(wohnen, bonusCat),
            transactions = txs,
            allocations = emptyList()
        )
        assertEquals(150_000L, o.availableCents)

        val freeYear = AnnualPoolCalculations.computeFreeYearMoneyCents(
            year = 2026,
            fixedItems = emptyList(),
            transactions = txs,
            monthlySavings = emptyList(),
            allocations = emptyList(),
            categories = listOf(bonusCat),
            budgets = emptyList(),
            currentYearMonth = ym
        )
        assertEquals(0L, freeYear)
    }

    @Test
    fun `year to date summary exposes surplus and deficit accurately`() {
        val surplusYtd = TrendAndForecastCalculations.computeYearToDateSummary(
            2026,
            listOf(
                expense(1, 50_000, fixedItemId = 2),
                expense(2, 120_000, fixedItemId = 1, type = TransactionType.INCOME)
            )
        )
        assertTrue(surplusYtd.isSurplus)
        assertEquals(70_000L, surplusYtd.netBalanceCents)

        val deficitYtd = TrendAndForecastCalculations.computeYearToDateSummary(
            2026,
            listOf(
                expense(1, 90_000, fixedItemId = 2),
                expense(2, 40_000, fixedItemId = 1, type = TransactionType.INCOME)
            )
        )
        assertFalse(deficitYtd.isSurplus)
        assertEquals(-50_000L, deficitYtd.netBalanceCents)
    }

    @Test
    fun `multi-month planner projection tracks cumulative curve, baseline diff and expiring contracts`() {
        val baseline = listOf(
            PlannerItem(id = "inc", title = "Gehalt", amountCents = 200_000L, isIncome = true),
            PlannerItem(id = "rent", title = "Miete", amountCents = 80_000L),
            // Gym contract expires at 2026-12 (only active in Dec 2026 when starting from 2026-11)
            PlannerItem(id = "gym", title = "Fitness", amountCents = 5_000L, endYearMonth = "2026-12")
        )
        // Simulation splits rent by 2 (-400 € instead of -800 € -> +400 € more per month!)
        val simulated = listOf(
            PlannerItem(id = "inc", title = "Gehalt", amountCents = 200_000L, isIncome = true),
            PlannerItem(id = "rent", title = "Miete", amountCents = 80_000L, divisor = 2),
            PlannerItem(id = "gym", title = "Fitness", amountCents = 5_000L, endYearMonth = "2026-12")
        )

        val proj = PlannerCalculations.computePlannerProjection(
            startYearMonth = "2026-11",
            startingWealthCents = 100_000L,
            simulatedItems = simulated,
            baselineItems = baseline,
            horizonMonths = 3
        )
        assertEquals(4, proj.points.size) // Start + Dec + Jan + Feb
        assertTrue(proj.hasBaselineDifference)
        // Month 1 (2026-12): gym still active -> simNet = 2000 - 400 - 50 = +1550 €
        assertEquals(155_000L, proj.points[1].simulatedNetCents)
        // Month 2 (2027-01): gym expired -> simNet = 2000 - 400 = +1600 €
        assertEquals(160_000L, proj.points[2].simulatedNetCents)
        // After 3 months, simulated saved +400 €/month more than baseline = +1.200 € difference
        assertEquals(120_000L, proj.differenceToBaselineCents)
    }
}
