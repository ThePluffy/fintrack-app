import XCTest
@testable import FinTrack

/// Ported 1:1 from app/src/test/java/com/example/BudgetAndDefaultsTest.kt - expected values are the Kotlin ones.
final class BudgetAndDefaultsTest: XCTestCase {

    lazy var ym = "2026-11"

    lazy var wohnen = CategoryEntity(id: 1, name: "Wohnen")

    lazy var income = FixedItemEntity(id: 1, title: "Gehalt", type: FixedItemType.INCOME, amountCents: 200_000)

    lazy var rent = FixedItemEntity(id: 2, title: "Miete", type: FixedItemType.EXPENSE, amountCents: 50_000, categoryId: 1)

    lazy var rentBooking = expense(id: 1, cents: 50_000, fixedItemId: 2)

    func expense(id: Int, cents: Int, fixedItemId: Int? = nil, type: String = TransactionType.EXPENSE) -> TransactionEntity {
        TransactionEntity(
            id: id, merchantName: "T\(id)", amountCents: cents, type: type, yearMonth: ym,
            dateKey: 20261101, accountId: 1, categoryId: 1, fixedItemId: fixedItemId
        )
    }

    func overview(limit: Int, transactions: [TransactionEntity]) -> OverviewSummary {
        OverviewCalculations.computeOverviewSummary(
            selectedYearMonth: ym,
            financialMonthStartDay: 1,
            fixedItems: [income, rent],
            budgets: [BudgetEntity(id: 1, name: "Wohnen", categoryId: 1, limitCents: limit, period: BudgetPeriod.MONTHLY)],
            categories: [wohnen],
            transactions: transactions,
            allocations: []
        )
    }

    func assertBarMatchesIncome(o: OverviewSummary) {
        XCTAssertEqual(o.totalMonthlyIncomeCents, o.segments.sumOf { it in it.amountCents })
    }

    func test_fixed_cost_in_a_budgeted_category_is_counted_once_booked_or_still_planned() throws {
        for transactions in [[rentBooking], []] {
            let o = overview(limit: 60_000, transactions: transactions)
            XCTAssertEqual(50_000, o.fixedExpensesCents)
            XCTAssertEqual(0, o.budgetSpentCents)
            XCTAssertEqual(150_000, o.availableCents)
            assertBarMatchesIncome(o: o)
        }
    }

    func test_variable_spending_in_the_same_category_is_still_deducted() throws {
        // 500 rent + 80 variable: only the 80 are gone, the rest of the budget is still free
        XCTAssertEqual(142_000, overview(limit: 60_000, transactions: [rentBooking, expense(id: 2, cents: 8_000)]).availableCents)
        // 500 rent + 250 variable exceeds the budget by 150
        let over = overview(limit: 60_000, transactions: [rentBooking, expense(id: 2, cents: 25_000)])
        XCTAssertEqual(125_000, over.availableCents)
        assertBarMatchesIncome(o: over)
        // Same while the rent is only planned
        XCTAssertEqual(125_000, overview(limit: 60_000, transactions: [expense(id: 2, cents: 25_000)]).availableCents)
    }

    func test_fixed_cost_above_the_budget_limit_deducts_nothing_on_top() throws {
        let o = overview(limit: 30_000, transactions: [rentBooking])
        XCTAssertEqual(0, o.budgetSpentCents)
        XCTAssertEqual(150_000, o.availableCents)
        assertBarMatchesIncome(o: o)
    }

    func test_unspent_budget_is_still_available() throws {
        let o = OverviewCalculations.computeOverviewSummary(
            selectedYearMonth: ym, financialMonthStartDay: 1, fixedItems: [income, rent.copy { c in c.categoryId = nil }],
            budgets: [BudgetEntity(id: 1, name: "Wohnen", categoryId: 1, limitCents: 60_000)],
            categories: [wohnen], transactions: [], allocations: []
        )
        XCTAssertEqual(0, o.budgetSpentCents)
        XCTAssertEqual(150_000, o.availableCents)
        XCTAssertTrue(o.segments.none { it in it.id.hasPrefix("budget") })
    }

    func test_segments_carry_the_categories_to_filter_bookings_by() throws {
        let o = overview(limit: 60_000, transactions: [expense(id: 2, cents: 8_000), expense(id: 3, cents: 700).copy { c in c.categoryId = nil }])
        XCTAssertEqual(Set<Int?>([1]), o.segments.kSingle { it in it.id == "budget_1" }.categoryIds)
        XCTAssertEqual(Set<Int?>([nil]), o.segments.kSingle { it in it.id == "other" }.categoryIds)
        assertBarMatchesIncome(o: o)
    }

    func test_limit_proximity_ranks_overspending_without_limit_first() throws {
        func progress(limit: Int, spent: Int) -> BudgetProgress { BudgetProgress(
            budget: BudgetEntity(id: 1, name: "B", categoryId: 1, limitCents: limit), category: nil, baseLimitCents: limit, extraAllocatedCents: 0, effectiveLimitCents: limit, spentCents: spent, refundedCents: 0
        )
    }
        let sorted = [progress(limit: 100, spent: 10), progress(limit: 0, spent: 5), progress(limit: 100, spent: 130), progress(limit: 0, spent: 0), progress(limit: 1_000, spent: 900)]
            .sortedByKeyDescending { it in it.limitProximity }
        XCTAssertEqual([5, 130, 900, 10, 0], sorted.map { it in it.spentCents })
    }

    func test_fixed_costs_including_yearly_costs_do_not_play_into_budgets_matching_the_overview() throws {
        let monthlyBudget = BudgetEntity(id: 1, name: "Wohnen", categoryId: 1, limitCents: 60_000, period: BudgetPeriod.MONTHLY)
        let annualBudget = BudgetEntity(id: 2, name: "Wohnen Jahr", categoryId: 1, limitCents: 100_000, period: BudgetPeriod.ANNUAL)
        let yearlyFixed = FixedItemEntity(
            id: 3, title: "Hausrat", amountCents: 24_000, interval: BillingInterval.ANNUAL, categoryId: 1
        )
        let yearlyPayment = expense(id: 10, cents: 24_000, fixedItemId: 3).copy { c in c.allocationMode = ExpenseAllocationMode.ANNUAL_SPREAD; c.spreadStartYearMonth = ym; c.spreadMonthsCount = 12 }
        let yearlyShare = expense(id: 11, cents: 2_000, fixedItemId: 3).copy { c in c.isAutoGeneratedFixed = true; c.rawPurpose = autoFixedPurpose(BillingInterval.ANNUAL) }
        let variable = expense(id: 12, cents: 8_000)
        let txs = [rentBooking, yearlyPayment, yearlyShare, variable]

        let progress = BudgetCalculations.computeBudgetProgressList(
            budgets: [monthlyBudget, annualBudget],
            categories: [wohnen],
            transactions: txs,
            allocations: [],
            selectedYearMonth: ym
        )
        let monthlyProgress = progress.kFirst { it in it.budget.id == 1 }
        let annualProgress = progress.kFirst { it in it.budget.id == 2 }
        let o = OverviewCalculations.computeOverviewSummary(
            selectedYearMonth: ym,
            financialMonthStartDay: 1,
            fixedItems: [income, rent, yearlyFixed],
            budgets: [monthlyBudget],
            categories: [wohnen],
            transactions: txs,
            allocations: []
        )

        // Monthly and annual budgets only count variable spending (80 EUR), matching Overview's budget segment
        XCTAssertEqual(8_000, monthlyProgress.netSpentCents)
        XCTAssertEqual(8_000, annualProgress.netSpentCents)
        XCTAssertEqual(o.budgetSpentCents, monthlyProgress.netSpentCents)
        XCTAssertEqual(52_000, o.fixedExpensesCents)
        XCTAssertEqual(0, BudgetCalculations.computeOverdrawnTotalCents(progress))
    }

    func test_next_month_forecast_reserves_fixed_costs_and_variable_budgets_separately() throws {
        let forecast = TrendAndForecastCalculations.computeNextMonthForecast(
            selectedYearMonth: ym, fixedItems: [income, rent], budgets: [BudgetEntity(id: 1, name: "Wohnen", categoryId: 1, limitCents: 60_000)]
        )
        XCTAssertEqual(50_000, forecast.expectedFixedExpensesCents)
        XCTAssertEqual(60_000, forecast.expectedBudgetsCents)
        XCTAssertEqual(90_000, forecast.expectedFreeCents)
    }

    func test_planned_free_money_summary_subtracts_budget_and_unbudgeted_spending_from_planned_margin() throws {
        let shopping = CategoryEntity(id: 2, name: "Shopping")
        let urlaub = CategoryEntity(id: 3, name: "Urlaub", budgetPeriod: BudgetPeriod.ANNUAL)
        let txs = [
            expense(id: 10, cents: 12_000), // budgeted in Wohnen (id = 1)
            expense(id: 11, cents: 4_500).copy { c in c.categoryId = 2 } // unbudgeted in Shopping
        ]
        let budgets = [
            BudgetEntity(id: 1, name: "Wohnen", categoryId: 1, limitCents: 30_000, period: BudgetPeriod.MONTHLY),
            BudgetEntity(id: 2, name: "Urlaub", categoryId: 3, limitCents: 120_000, period: BudgetPeriod.ANNUAL)
        ]
        let allocations = [
            BudgetAllocationEntity(
                id: 1,
                year: 2026,
                targetYearMonth: ym,
                budgetId: 1,
                amountCents: 5_000
            )
        ]
        let o = OverviewCalculations.computeOverviewSummary(
            selectedYearMonth: ym,
            financialMonthStartDay: 1,
            fixedItems: [income, rent],
            budgets: budgets,
            categories: [wohnen, shopping, urlaub],
            transactions: txs,
            allocations: allocations
        )
        let pfm = OverviewCalculations.computePlannedFreeMoneySummary(selectedYearMonth: ym, fixedItems: [income, rent], overview: o, budgets: budgets, allocations: allocations)
        // 2000 income - 500 rent = 1500 planned free; 1500 - 120 - 45 = 1335 remaining
        XCTAssertEqual(150_000, pfm.plannedFreeCents)
        XCTAssertEqual(16_500, pfm.netVariableSpentCents)
        XCTAssertEqual(133_500, pfm.remainingPlannedFreeCents)
        // Monthly budget base limit = 300 € (annual 1200 € & extra allocation +50 € do not count against monthly planned free)
        XCTAssertEqual(30_000, pfm.plannedMonthlyBudgetsCents)
        XCTAssertEqual(5_000, pfm.extraAllocatedMonthlyCents)
        XCTAssertEqual(-120_000, pfm.budgetsVsPlannedFreeDeltaCents)
        XCTAssertEqual(120_000, pfm.unplannedFreeCents)
        XCTAssertEqual(0, pfm.overPlannedBudgetsCents)

        // When monthly budgets exceed planned free money (1700 € > 1500 € -> +200 € drüber)
        let overPlannedBudgets = [
            BudgetEntity(id: 1, name: "Wohnen", categoryId: 1, limitCents: 90_000, period: BudgetPeriod.MONTHLY),
            BudgetEntity(id: 3, name: "Shopping", categoryId: 2, limitCents: 80_000, period: BudgetPeriod.MONTHLY)
        ]
        let overPfm = OverviewCalculations.computePlannedFreeMoneySummary(selectedYearMonth: ym, fixedItems: [income, rent], overview: o, budgets: overPlannedBudgets)
        XCTAssertEqual(170_000, overPfm.plannedMonthlyBudgetsCents)
        XCTAssertEqual(20_000, overPfm.budgetsVsPlannedFreeDeltaCents)
        XCTAssertEqual(0, overPfm.unplannedFreeCents)
        XCTAssertEqual(20_000, overPfm.overPlannedBudgetsCents)
    }

    func test_ai_budget_suggestions_never_enlarge_budgets_beyond_income_and_keep_existing_budget_names() throws {
        let foodCat = CategoryEntity(id: 10, name: "Lebensmittel")
        let funCat = CategoryEntity(id: 11, name: "Freizeit & Sport")
        let existing = [
            BudgetEntity(id: 1, name: "Mein Wocheneinkauf", categoryId: 10, limitCents: 30_000, period: BudgetPeriod.MONTHLY),
            BudgetEntity(id: 2, name: "Freizeit", categoryId: 11, limitCents: 20_000, period: BudgetPeriod.MONTHLY)
        ]
        // Income = 1.000 €, Fixed = 500 € -> available for budgets = 500 €; existing budgets already = 500 € (0 € headroom!)
        let rawSuggestions = [
            AiBudgetSuggestion(
                title: "Lebensmittel aufstocken!",
                categoryName: "Lebensmittel",
                suggestedLimitCents: 40_000, // Increase by +100 € -> MUST BE BLOCKED!
                period: BudgetPeriod.MONTHLY,
                reason: "Du hast mehr ausgegeben."
            ),
            AiBudgetSuggestion(
                title: "Lebensmittel-Ausgaben senken",
                categoryName: "Lebensmittel",
                suggestedLimitCents: 25_000, // Reduction to 250 € -> ALLOWED & preserves "Mein Wocheneinkauf"!
                period: BudgetPeriod.MONTHLY,
                reason: "Spart 50 € pro Monat."
            )
        ]

        let filtered = BudgetCalculations.filterValidBudgetSuggestions(
            suggestions: rawSuggestions,
            categories: [foodCat, funCat],
            existingBudgets: existing,
            monthlyIncomeCents: 100_000,
            monthlyFixedExpensesCents: 50_000,
            freeYearMoneyCents: 0
        )
        XCTAssertEqual(1, filtered.count)
        XCTAssertEqual("Mein Wocheneinkauf", filtered.kSingle().title)
        XCTAssertEqual(25_000, filtered.kSingle().suggestedLimitCents)
    }

    func test_ai_budget_reallocation_allows_lowering_one_budget_and_raising_another_simultaneously_within_income() throws {
        let foodCat = CategoryEntity(id: 10, name: "Lebensmittel")
        let shopCat = CategoryEntity(id: 11, name: "Shopping")
        let funCat = CategoryEntity(id: 12, name: "Freizeit & Sport")
        let existing = [
            BudgetEntity(id: 1, name: "Mein Wocheneinkauf", categoryId: 10, limitCents: 25_000, period: BudgetPeriod.MONTHLY),
            BudgetEntity(id: 2, name: "Kleidung & Deko", categoryId: 11, limitCents: 15_000, period: BudgetPeriod.MONTHLY),
            BudgetEntity(id: 3, name: "Freizeit", categoryId: 12, limitCents: 10_000, period: BudgetPeriod.MONTHLY)
        ]
        // Income = 1.000 €, Fixed = 500 € -> available = 500 €; existing budgets = 500 € (0 € headroom!)

        // 1) Explicit simultaneous reallocation (-50 € Shopping, +50 € Lebensmittel -> net 0 €): ACCEPTED & both names kept!
        let explicitShift = [
            AiBudgetSuggestion(
                title: "Lebensmittel erhöhen",
                categoryName: "Lebensmittel",
                suggestedLimitCents: 30_000,
                period: BudgetPeriod.MONTHLY,
                reason: "50 € aus Shopping in Lebensmittel umschichten.",
                reduceCategoryName: "Shopping",
                reduceToLimitCents: 10_000
            ),
            // Net +30 € increase (-20 € Freizeit, +50 € Shopping) exceeds 0 € headroom -> REJECTED!
            AiBudgetSuggestion(
                title: "Shopping erhöhen",
                categoryName: "Shopping",
                suggestedLimitCents: 20_000,
                period: BudgetPeriod.MONTHLY,
                reason: "Zu hoch.",
                reduceCategoryName: "Freizeit & Sport",
                reduceToLimitCents: 8_000
            )
        ]
        let resExplicit = BudgetCalculations.filterValidBudgetSuggestions(
            suggestions: explicitShift,
            categories: [foodCat, shopCat, funCat],
            existingBudgets: existing,
            monthlyIncomeCents: 100_000,
            monthlyFixedExpensesCents: 50_000
        )
        XCTAssertEqual(1, resExplicit.count)
        let shift = resExplicit.kSingle()
        XCTAssertTrue(shift.isReallocation)
        XCTAssertEqual("Mein Wocheneinkauf", shift.title)
        XCTAssertEqual("Kleidung & Deko", shift.reduceBudgetTitle)
        XCTAssertEqual(30_000, shift.suggestedLimitCents)
        XCTAssertEqual(10_000, shift.reduceToLimitCents)

        // 2) Separate AI array items in reverse order ([Increase +50 €, Reduce -50 €]) get paired into one reallocation!
        let separateItems = [
            AiBudgetSuggestion(
                title: "Lebensmittel",
                categoryName: "Lebensmittel",
                suggestedLimitCents: 30_000,
                period: BudgetPeriod.MONTHLY,
                reason: "Mehr Puffer für Einkäufe."
            ),
            AiBudgetSuggestion(
                title: "Shopping",
                categoryName: "Shopping",
                suggestedLimitCents: 10_000,
                period: BudgetPeriod.MONTHLY,
                reason: "Kaum genutzt."
            )
        ]
        let resPaired = BudgetCalculations.filterValidBudgetSuggestions(
            suggestions: separateItems,
            categories: [foodCat, shopCat, funCat],
            existingBudgets: existing,
            monthlyIncomeCents: 100_000,
            monthlyFixedExpensesCents: 50_000
        )
        XCTAssertEqual(1, resPaired.count)
        XCTAssertTrue(resPaired.kSingle().isReallocation)
        XCTAssertEqual("Mein Wocheneinkauf", resPaired.kSingle().title)
        XCTAssertEqual("Kleidung & Deko", resPaired.kSingle().reduceBudgetTitle)
    }

    func test_income_assigned_to_savings_goal_increases_balance_and_saved_total_without_inflating_free_money() throws {
        let acc = AccountEntity(id: 1, name: "Giro", initialBalanceCents: 100_000)
        let bonusCat = CategoryEntity(id: 5, name: "Nebeneinkommen", isIncome: true)
        let goalIncome = TransactionEntity(
            id: 50,
            merchantName: "Steuererstattung",
            amountCents: 40_000,
            type: TransactionType.INCOME,
            yearMonth: ym,
            dayOfMonth: 10,
            dateKey: 20261110,
            accountId: 1,
            categoryId: 5,
            incomeAllocationScope: IncomeAllocationScope.SAVINGS_GOAL,
            savingsGoalId: 7
        )
        let txs = [goalIncome]

        // Account balance increases by +400 EUR
        let balance = AccountBalanceCalculations.computeAccountBalances([acc], txs, todayKey: 20261130).kSingle().balanceCents
        XCTAssertEqual(140_000, balance)

        // Total saved in year includes monthly savings + goal-assigned incomes
        let savedTotal = AnnualPoolCalculations.computeTotalSavedInYearCents(
            year: 2026,
            monthlySavings: [MonthlySavingsEntity(yearMonth: ym, savedCents: 10_000)],
            transactions: txs
        )
        XCTAssertEqual(50_000, savedTotal)

        // Monthly available money and free year money do NOT include the earmarked 400 EUR
        let o = OverviewCalculations.computeOverviewSummary(
            selectedYearMonth: ym,
            financialMonthStartDay: 1,
            fixedItems: [income, rent],
            budgets: [],
            categories: [wohnen, bonusCat],
            transactions: txs,
            allocations: []
        )
        XCTAssertEqual(150_000, o.availableCents)

        let freeYear = AnnualPoolCalculations.computeFreeYearMoneyCents(
            year: 2026,
            fixedItems: [],
            transactions: txs,
            monthlySavings: [],
            allocations: [],
            categories: [bonusCat],
            budgets: [],
            currentYearMonth: ym
        )
        XCTAssertEqual(0, freeYear)
    }

    func test_year_to_date_summary_exposes_surplus_and_deficit_accurately() throws {
        let surplusYtd = TrendAndForecastCalculations.computeYearToDateSummary(
            year: 2026,
            transactions: [
                expense(id: 1, cents: 50_000, fixedItemId: 2),
                expense(id: 2, cents: 120_000, fixedItemId: 1, type: TransactionType.INCOME)
            ]
        )
        XCTAssertTrue(surplusYtd.isSurplus)
        XCTAssertEqual(70_000, surplusYtd.netBalanceCents)

        let deficitYtd = TrendAndForecastCalculations.computeYearToDateSummary(
            year: 2026,
            transactions: [
                expense(id: 1, cents: 90_000, fixedItemId: 2),
                expense(id: 2, cents: 40_000, fixedItemId: 1, type: TransactionType.INCOME)
            ]
        )
        XCTAssertFalse(deficitYtd.isSurplus)
        XCTAssertEqual(-50_000, deficitYtd.netBalanceCents)
    }

    func test_multi_month_planner_projection_tracks_cumulative_curve_baseline_diff_and_expiring_contracts() throws {
        let baseline = [
            PlannerItem(id: "inc", title: "Gehalt", amountCents: 200_000, isIncome: true),
            PlannerItem(id: "rent", title: "Miete", amountCents: 80_000),
            // Gym contract expires at 2026-12 (only active in Dec 2026 when starting from 2026-11)
            PlannerItem(id: "gym", title: "Fitness", amountCents: 5_000, endYearMonth: "2026-12")
        ]
        // Simulation splits rent by 2 (-400 € instead of -800 € -> +400 € more per month!)
        let simulated = [
            PlannerItem(id: "inc", title: "Gehalt", amountCents: 200_000, isIncome: true),
            PlannerItem(id: "rent", title: "Miete", amountCents: 80_000, divisor: 2),
            PlannerItem(id: "gym", title: "Fitness", amountCents: 5_000, endYearMonth: "2026-12")
        ]

        let proj = PlannerCalculations.computePlannerProjection(
            startYearMonth: "2026-11",
            startingWealthCents: 100_000,
            simulatedItems: simulated,
            baselineItems: baseline,
            horizonMonths: 3
        )
        XCTAssertEqual(4, proj.points.count) // Start + Dec + Jan + Feb
        XCTAssertTrue(proj.hasBaselineDifference)
        // Month 1 (2026-12): gym still active -> simNet = 2000 - 400 - 50 = +1550 €
        XCTAssertEqual(155_000, proj.points[1].simulatedNetCents)
        // Month 2 (2027-01): gym expired -> simNet = 2000 - 400 = +1600 €
        XCTAssertEqual(160_000, proj.points[2].simulatedNetCents)
        // After 3 months, simulated saved +400 €/month more than baseline = +1.200 € difference
        XCTAssertEqual(120_000, proj.differenceToBaselineCents)
    }
}
