import Foundation
// Result types returned by the *Calculations objects: account balances, budget progress, overview and annual pool,
// trends, forecasts and the what-if planner. Plain data classes.

struct AccountBalanceSummary: Equatable, Copyable2 {
    var account: AccountEntity
    var balanceCents: Int
}

struct BudgetProgress: Equatable, Copyable2 {
    var budget: BudgetEntity
    var category: CategoryEntity?
    var baseLimitCents: Int
    var extraAllocatedCents: Int
    var effectiveLimitCents: Int
    var spentCents: Int
    var refundedCents: Int

    /** How close the budget is to its limit; spending without any limit counts as furthest beyond it. */
    var limitProximity: Float { effectiveLimitCents <= 0 && netSpentCents > 0 ? .greatestFiniteMagnitude : progressRatio }
    var signedNetSpentCents: Int { spentCents - refundedCents }
    var netSpentCents: Int { signedNetSpentCents.atLeast(0) }
    /** Positive credit when refunds/offsets exceed expenses in this budget (negative budget balance). */
    var excessCreditCents: Int { (refundedCents - spentCents).atLeast(0) }
    var remainingCents: Int { effectiveLimitCents - netSpentCents }
    var overdrawnCents: Int { (netSpentCents - effectiveLimitCents).atLeast(0) }
    var progressRatio: Float { effectiveLimitCents <= 0 ? 0 : Float(netSpentCents) / Float(effectiveLimitCents) }
    var percentInt: Int { kRound(progressRatio * 100) }
}

struct BarSegment: Equatable, Copyable2 {
    var id: String
    var label: String
    var amountCents: Int
    var colorHex: String
    var targetTab: Int
    var targetBudgetId: Int? = nil
    /** Categories whose bookings make up this segment (null = without category); empty = no category filter */
    var categoryIds: Set<Int?> = []
}

struct OverviewSummary: Equatable, Copyable2 {
    var selectedYearMonth: String
    var remainingDays: Int
    var totalMonthlyIncomeCents: Int
    var fixedExpensesCents: Int
    var budgetSpentCents: Int
    var unbudgetedVariableExpensesCents: Int
    var availableCents: Int
    var segments: [BarSegment]
    var annualCategoryExpensesInMonthCents: Int = 0
    var annualCategoryIdsInMonth: Set<Int?> = []
    /** Categories of all bookings behind [variableExpensesCents] */
    var variableCategoryIds: Set<Int?> = []
    /** Variable expenses only (all spent monthly budgets + unbudgeted), excluding fixed costs & free money */
    var variableExpenseSegments: [BarSegment] = []
    /** Net excess refunds beyond expenses in unbudgeted/budgeted monthly categories that increase [availableCents]. */
    var unbudgetedExcessRefundCents: Int = 0
    /** Safe-to-spend amount per remaining day (including today) for the active/future month (>= 0). */
    var dailyAvailableCents: Int = 0

    /** Everything spent this month beyond the fixed costs: inside and outside of budgets */
    var variableExpensesCents: Int { budgetSpentCents + unbudgetedVariableExpensesCents }
}

struct AnnualPoolBreakdown: Equatable, Copyable2 {
    var freeYearMoneyCents: Int = 0
    var annualScopedIncomeCents: Int = 0
    var annualCategoryExpensesCents: Int = 0
    var unbudgetedAnnualExpensesCents: Int = 0
    /** Credit rolled over from monthly budgets that ended negative (e.g. refunds exceeding expenses). */
    var negativeBudgetCreditsCents: Int = 0
}

struct MonthlyTrendPoint: Equatable, Copyable2 {
    var yearMonth: String
    var label: String
    var incomeCents: Int
    var expenseCents: Int
}

struct PlannedFreeMoneySummary: Equatable, Copyable2 {
    var plannedFixedIncomeCents: Int = 0
    var plannedFixedExpensesCents: Int = 0
    var plannedMonthlyBudgetsCents: Int = 0
    var extraAllocatedMonthlyCents: Int = 0
    var budgetSpentCents: Int = 0
    var unbudgetedSpentCents: Int = 0
    var excessRefundCents: Int = 0

    var plannedFreeCents: Int { plannedFixedIncomeCents - plannedFixedExpensesCents }
    /** Positive when monthly budget limits exceed [plannedFreeCents] ("drüber"), negative when below ("drunter"). */
    var budgetsVsPlannedFreeDeltaCents: Int { plannedMonthlyBudgetsCents - plannedFreeCents }
    /** Unplanned buffer remaining from [plannedFreeCents] after subtracting monthly budget limits (>= 0). */
    var unplannedFreeCents: Int { (plannedFreeCents - plannedMonthlyBudgetsCents).atLeast(0) }
    /** Amount by which monthly budget limits exceed [plannedFreeCents] (>= 0). */
    var overPlannedBudgetsCents: Int { (plannedMonthlyBudgetsCents - plannedFreeCents).atLeast(0) }
    var netVariableSpentCents: Int { (budgetSpentCents + unbudgetedSpentCents - excessRefundCents).atLeast(0) }
    var remainingPlannedFreeCents: Int { plannedFreeCents - budgetSpentCents - unbudgetedSpentCents + excessRefundCents }
}

struct YearToDateSummary: Equatable, Copyable2 {
    var year: Int
    var fixedCostsCents: Int
    var fixedIncomeCents: Int
    var ongoingExpensesCents: Int
    var ongoingIncomeCents: Int

    var totalIncomeCents: Int { fixedIncomeCents + ongoingIncomeCents }
    var totalExpensesCents: Int { fixedCostsCents + ongoingExpensesCents }
    var netBalanceCents: Int { totalIncomeCents - totalExpensesCents }
    var isSurplus: Bool { netBalanceCents >= 0 }
}

struct NextMonthForecast: Equatable, Copyable2 {
    var nextYearMonth: String
    var expectedIncomeCents: Int
    var expectedFixedExpensesCents: Int
    var expectedBudgetsCents: Int
    var expectedFreeCents: Int
    /** Known share of costs that were spread over several months without a Fixposten. */
    var expectedSpreadCents: Int = 0
}

struct PlannerItem: Equatable, Copyable2 {
    var id: String
    var title: String
    var amountCents: Int
    var divisor: Int = 1
    var isIncome: Bool = false
    var isBudget: Bool = false
    var isEnabled: Bool = true
    var startYearMonth: String = ""
    var endYearMonth: String = ""

    var effectiveCents: Int { isEnabled ? kRound(Double(amountCents) / Double(divisor.atLeast(1))) : 0 }

    func isActiveInMonth(_ yearMonth: String) -> Bool {
        if !isEnabled { return false }
        if startYearMonth.isNotBlank && yearMonth < startYearMonth { return false }
        if endYearMonth.isNotBlank && yearMonth > endYearMonth { return false }
        return true
    }
}

struct PlannerMonthPoint: Equatable, Copyable2 {
    var monthOffset: Int
    var yearMonth: String
    var shortLabel: String
    var simulatedIncomeCents: Int
    var simulatedExpensesCents: Int
    var simulatedNetCents: Int
    var simulatedCumulativeCents: Int
    var baselineNetCents: Int
    var baselineCumulativeCents: Int
}

struct PlannerProjection: Equatable, Copyable2 {
    var startYearMonth: String = DateUtils.currentYearMonth()
    var startingWealthCents: Int = 0
    var horizonMonths: Int = 12
    var points: [PlannerMonthPoint] = []
    var hasBaselineDifference: Bool = false

    var endSimulatedWealthCents: Int { points.last?.simulatedCumulativeCents ?? startingWealthCents }
    var endBaselineWealthCents: Int { points.last?.baselineCumulativeCents ?? startingWealthCents }
    var cumulativeSimulatedDeltaCents: Int { endSimulatedWealthCents - startingWealthCents }
    var differenceToBaselineCents: Int { endSimulatedWealthCents - endBaselineWealthCents }
}

struct PlannerResult: Equatable, Copyable2 {
    var totalIncomeCents: Int
    var totalFixedExpensesCents: Int
    var totalBudgetsCents: Int
    var netBalanceCents: Int
    var isInDeficit: Bool
    var recommendations: [String]
}
