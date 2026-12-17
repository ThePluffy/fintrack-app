import Foundation

struct UndoEntry: Identifiable {
    let id = UUID()
    let label: String
    let revert: @MainActor () -> Void
}

struct SnackbarEvent: Equatable {
    let id = UUID()
    var message: String
    var canUndo = false
}

/// A part split off a booking as a booking of its own.
struct TransactionSplitSpec: Equatable {
    var splitAmountCents: Int
    var splitType: String
    var splitMerchantName = ""
    var splitCategoryId: Int?
    var splitTransferTargetAccountId: Int?
}

/// Everything the screens show, computed from the stored data.
struct FinTrackUiState {
    var isInitialized = false
    var selectedYearMonth = DateUtils.currentYearMonth()
    var availableYearMonths = [DateUtils.currentYearMonth()]
    var accounts: [AccountBalanceSummary] = []
    var totalWealthCents = 0
    var categories: [CategoryEntity] = []
    var monthlyBudgets: [BudgetProgress] = []
    var annualBudgets: [BudgetProgress] = []
    var budgetAllocations: [BudgetAllocationEntity] = []
    var overdrawnTotalCents = 0
    var monthlyOverdrawnTotalCents = 0
    var annualOverdrawnTotalCents = 0
    var plannedFreeMoney = PlannedFreeMoneySummary()
    var annualPoolBreakdown = AnnualPoolBreakdown()
    var freeYearMoneyCents: Int { annualPoolBreakdown.freeYearMoneyCents }
    var totalSavedInYearCents = 0
    var currentMonthSavingsEntry: MonthlySavingsEntity?
    var fixedIncomeItems: [FixedItemEntity] = []
    var fixedExpenseItems: [FixedItemEntity] = []
    var fixedItems: [FixedItemEntity] { fixedIncomeItems + fixedExpenseItems }
    var transactionsForMonth: [TransactionEntity] = []
    var allTransactions: [TransactionEntity] = []
    var hiddenTransactions: [TransactionEntity] = []
    /// PayPal debits without a matching PayPal purchase: the user decides whether they are transfers.
    var payPalDebitsToReview: [TransactionEntity] = []
    /// Same account, day, amount and content stored in two runs: the user decides whether it is one booking twice.
    var possibleDuplicates: [CsvDuplicateDetection.DuplicatePair] = []
    var payPalReleasesToReview: [TransactionEntity] = []
    /// Transfers between own accounts the user hid: hidden bookings are missing in the balances.
    var hiddenTransfersToReview: [OwnTransferMatcher.TransferPair] = []
    var merchantRules: [MerchantRuleEntity] = []
    var savingsGoals: [SavingsGoalEntity] = []
    var insuranceChecks: [InsuranceCheckEntity] = []
    var iouShares: [IouShareEntity] = []
    var openIouItems: [OpenIouItem] = []
    var contractDeadlineWarnings: [ContractDeadlineWarning] = []
    var lifeProfile = UserLifeProfileEntity()
    var activeTariffAlerts: [TariffAlertEntity] = []
    var overview = OverviewSummary(
        selectedYearMonth: DateUtils.currentYearMonth(), remainingDays: DateUtils.remainingDaysInFinancialMonth(DateUtils.currentYearMonth()),
        totalMonthlyIncomeCents: 0, fixedExpensesCents: 0, budgetSpentCents: 0, unbudgetedVariableExpensesCents: 0, availableCents: 0, segments: [])
    var trends: [MonthlyTrendPoint] = []
    var nextMonthForecast = NextMonthForecast(
        nextYearMonth: DateUtils.addMonths(DateUtils.currentYearMonth(), 1), expectedIncomeCents: 0, expectedFixedExpensesCents: 0,
        expectedBudgetsCents: 0, expectedFreeCents: 0)
    var yearToDate = YearToDateSummary(
        year: DateUtils.currentYear(), fixedCostsCents: 0, fixedIncomeCents: 0, ongoingExpensesCents: 0, ongoingIncomeCents: 0)

    func category(_ id: Int?) -> CategoryEntity? { id.flatMap { i in categories.first { $0.id == i } } }
    func account(_ id: Int?) -> AccountEntity? { id.flatMap { i in accounts.first { $0.account.id == i }?.account } }
    func fixedItem(_ id: Int?) -> FixedItemEntity? { id.flatMap { i in fixedItems.first { $0.id == i } } }

    /// Pure and free of UI, so it can run off the main thread.
    static func compute(_ d: FinanceRepository.Data, _ settings: UserSettings, selectedYearMonth: String, todayDateKey: Int) -> FinTrackUiState {
        let visible = d.transactions.filter { !$0.isHidden }
        let months = BookingImpactCalculations.computeAvailableYearMonths(visible)
        let ym = months.contains(selectedYearMonth) ? selectedYearMonth : months.last ?? DateUtils.currentYearMonth()
        let year = DateUtils.yearOf(ym)
        let currentYm = DateUtils.formatYearMonthKey(todayDateKey / 10000, (todayDateKey / 100) % 100)
        let balances = AccountBalanceCalculations.computeAccountBalances(d.accounts, visible, todayKey: todayDateKey)

        // PayPal debits without a matching purchase are almost always transfers to PayPal: until the user decides, they
        // count neither as spending nor in budgets. The bank balance above still includes them.
        let debits = PayPalTransferMatcher.analyze(d.accounts, visible).uncertain
        let pending = Set(debits.map(\.id))
        let calcAll = pending.isEmpty ? d.transactions : d.transactions.map { t in pending.contains(t.id) ? t.copy { $0.isHidden = true } : t }
        let calcVisible = pending.isEmpty ? visible : calcAll.filter { !$0.isHidden }

        let progress = BudgetCalculations.computeBudgetProgressList(
            budgets: d.budgets, categories: d.categories, transactions: calcVisible, allocations: d.budgetAllocations, selectedYearMonth: ym,
            iouShares: d.iouShares)
        let monthly = progress.filter { $0.budget.period == BudgetPeriod.MONTHLY }, annual = progress.filter { $0.budget.period == BudgetPeriod.ANNUAL }

        var s = FinTrackUiState()
        s.isInitialized = true
        s.selectedYearMonth = ym
        s.availableYearMonths = months
        s.accounts = balances
        s.totalWealthCents = balances.sumOf { $0.balanceCents }
        s.categories = d.categories
        s.monthlyBudgets = monthly
        s.annualBudgets = annual
        s.budgetAllocations = d.budgetAllocations
        s.monthlyOverdrawnTotalCents = BudgetCalculations.computeOverdrawnTotalCents(monthly)
        s.annualOverdrawnTotalCents = BudgetCalculations.computeOverdrawnTotalCents(annual)
        s.overdrawnTotalCents = s.monthlyOverdrawnTotalCents + s.annualOverdrawnTotalCents
        s.annualPoolBreakdown = AnnualPoolCalculations.computeAnnualPoolBreakdown(
            year: year, fixedItems: d.fixedItems, transactions: calcAll, monthlySavings: d.monthlySavings, allocations: d.budgetAllocations,
            categories: d.categories, budgets: d.budgets, currentYearMonth: currentYm, iouShares: d.iouShares)
        s.totalSavedInYearCents = AnnualPoolCalculations.computeTotalSavedInYearCents(year: year, monthlySavings: d.monthlySavings, transactions: calcVisible)
        s.currentMonthSavingsEntry = d.monthlySavings.first { $0.yearMonth == ym }
        // Including hidden bookings (the calculator skips them): a removed auto-booking means "not due this month"
        s.overview = OverviewCalculations.computeOverviewSummary(
            selectedYearMonth: ym, financialMonthStartDay: settings.financialMonthStartDay, fixedItems: d.fixedItems, budgets: d.budgets,
            categories: d.categories, transactions: calcAll, allocations: d.budgetAllocations, todayDateKey: todayDateKey, iouShares: d.iouShares)
        s.plannedFreeMoney = OverviewCalculations.computePlannedFreeMoneySummary(
            selectedYearMonth: ym, fixedItems: d.fixedItems, overview: s.overview, budgets: d.budgets, allocations: d.budgetAllocations)
        s.fixedIncomeItems = d.fixedItems.filter { $0.type == FixedItemType.INCOME }
        s.fixedExpenseItems = d.fixedItems.filter { $0.type == FixedItemType.EXPENSE }

        // Auto-generated placeholders already covered by a real booking are ignored in every calculation, so they must
        // not show up as a second booking for the same cost in the month list either.
        let coverage = FixedItemCalculations.realFixedCoverageKeys(visible)
        let refundShares = BookingImpactCalculations.buildRefundShares(visible)
        s.transactionsForMonth = visible.filter { tx in
            if FixedItemCalculations.isSupersededAutoPlaceholder(tx, coverage) { return false }
            if tx.yearMonth == ym { return true }
            switch tx.type {
            case TransactionType.EXPENSE:
                return tx.allocationMode != ExpenseAllocationMode.SINGLE_MONTH && BookingImpactCalculations.expenseImpactForMonth(tx, ym) > 0
            case TransactionType.REFUND:
                return BookingImpactCalculations.refundEffectMonths(tx, BookingImpactCalculations.refundShareOf(tx, refundShares)).contains(ym)
            case TransactionType.INCOME: return BookingImpactCalculations.incomeImpactForMonth(tx, ym) > 0
            default: return false
            }
        }
        s.allTransactions = visible
        s.hiddenTransactions = d.transactions.filter(\.isHidden)
        s.payPalDebitsToReview = debits
        s.payPalReleasesToReview = PayPalTransferMatcher.findReleasedReservations(d.accounts, visible)
        s.hiddenTransfersToReview = OwnTransferMatcher.analyze(d.accounts, d.transactions).hidden
        s.possibleDuplicates = CsvDuplicateDetection.findDuplicates(visible, ignoredPairKeys: settings.keptDuplicatePairs).possible
        s.merchantRules = d.merchantRules
        s.savingsGoals = d.savingsGoals
        s.insuranceChecks = d.insuranceChecks
        s.iouShares = d.iouShares
        s.openIouItems = IouMatcher.buildOpenIouItems(d.iouShares, visible)
        s.contractDeadlineWarnings = settings.contractDeadlineAlertsEnabled
            ? ContractDeadlines.computeActiveWarnings(d.fixedItems, todayDateKey: todayDateKey, leadDays: settings.contractDeadlineLeadDays) : []
        s.lifeProfile = d.lifeProfiles.first ?? UserLifeProfileEntity()
        s.activeTariffAlerts = d.tariffAlerts.filter { !$0.isDismissed }
        s.trends = TrendAndForecastCalculations.computeTrends(
            selectedYearMonth: ym, fixedItems: d.fixedItems, transactions: calcAll, categories: d.categories, budgets: d.budgets, iouShares: d.iouShares)
        s.nextMonthForecast = TrendAndForecastCalculations.computeNextMonthForecast(
            selectedYearMonth: ym, fixedItems: d.fixedItems, budgets: d.budgets, transactions: calcAll, categories: d.categories,
            allocations: d.budgetAllocations, iouShares: d.iouShares)
        s.yearToDate = TrendAndForecastCalculations.computeYearToDateSummary(year: year, transactions: calcVisible, iouShares: d.iouShares)
        return s
    }
}
