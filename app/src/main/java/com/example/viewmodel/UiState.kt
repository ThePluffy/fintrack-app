package com.example.viewmodel

import com.example.ai.AiBudgetSuggestion
import com.example.ai.AiCategorySuggestion
import com.example.ai.AiLifeQuestion
import com.example.ai.ScannedReceiptResult
import com.example.ai.UploadedContractAnalysis
import com.example.bank.BankConnection
import com.example.bank.BankInfo
import com.example.data.model.AccountEntity
import com.example.data.model.BalanceAnchorSource
import com.example.data.model.BudgetAllocationEntity
import com.example.data.model.CategoryEntity
import com.example.data.model.FixedItemEntity
import com.example.data.model.InsuranceCheckEntity
import com.example.data.model.IouShareEntity
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.MonthlySavingsEntity
import com.example.data.model.SavingsGoalEntity
import com.example.data.model.TariffAlertEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.UserLifeProfileEntity
import com.example.data.prefs.UserSettings
import com.example.domain.AccountBalanceSummary
import com.example.domain.AnnualExpenseCategory
import com.example.domain.AnnualPoolBreakdown
import com.example.domain.BudgetProgress
import com.example.domain.ContractDeadlineWarning
import com.example.domain.CsvDuplicateDetection
import com.example.domain.CsvParseResult
import com.example.domain.DateUtils
import com.example.domain.MonthlyTrendPoint
import com.example.domain.NextMonthForecast
import com.example.domain.OpenIouItem
import com.example.domain.OverviewSummary
import com.example.domain.OwnTransferMatcher
import com.example.domain.PlannedFreeMoneySummary
import com.example.domain.YearToDateSummary

// UI state and event types that FinanzKompassViewModel exposes to the screens.
// Plain data classes; the ViewModel and its feature files (`*Actions.kt`) produce them.

data class UndoEntry(
    val label: String,
    val revert: suspend () -> Unit
)

data class SnackbarEvent(
    val message: String,
    val canUndo: Boolean = false
)

data class TransactionSplitSpec(
    val splitAmountCents: Long,
    val splitType: String,
    val splitMerchantName: String = "",
    val splitCategoryId: Long? = null,
    val splitTransferTargetAccountId: Long? = null
)

data class FinanzKompassUiState(
    val isInitialized: Boolean = false,
    val selectedYearMonth: String = DateUtils.currentYearMonth(),
    val availableYearMonths: List<String> = listOf(DateUtils.currentYearMonth()),
    val settings: UserSettings = UserSettings(),
    val accounts: List<AccountBalanceSummary> = emptyList(),
    val totalWealthCents: Long = 0L,
    val categories: List<CategoryEntity> = emptyList(),
    val monthlyBudgets: List<BudgetProgress> = emptyList(),
    val annualBudgets: List<BudgetProgress> = emptyList(),
    val budgetAllocations: List<BudgetAllocationEntity> = emptyList(),
    val overdrawnTotalCents: Long = 0L,
    val monthlyOverdrawnTotalCents: Long = 0L,
    val annualOverdrawnTotalCents: Long = 0L,
    val plannedFreeMoney: PlannedFreeMoneySummary = PlannedFreeMoneySummary(),
    val freeYearMoneyCents: Long = 0L,
    val annualPoolBreakdown: AnnualPoolBreakdown = AnnualPoolBreakdown(),
    /** Bookings behind the yearly expenses of [annualPoolBreakdown]. */
    val annualExpenses: List<AnnualExpenseCategory> = emptyList(),
    val totalSavedInYearCents: Long = 0L,
    val currentMonthSavingsEntry: MonthlySavingsEntity? = null,
    val fixedIncomeItems: List<FixedItemEntity> = emptyList(),
    val fixedExpenseItems: List<FixedItemEntity> = emptyList(),
    val transactionsForMonth: List<TransactionEntity> = emptyList(),
    val allTransactions: List<TransactionEntity> = emptyList(),
    val hiddenTransactions: List<TransactionEntity> = emptyList(),
    /** PayPal debits without an exactly matching PayPal purchase – the user decides whether they are transfers. */
    val payPalDebitsToReview: List<TransactionEntity> = emptyList(),
    /** Same account, day, amount and content stored in two runs: the user decides whether it is one booking twice. */
    val possibleDuplicates: List<CsvDuplicateDetection.DuplicatePair> = emptyList(),
    val payPalReleasesToReview: List<TransactionEntity> = emptyList(),
    /** Transfers between own accounts the user hid – hidden bookings are missing in the balances. */
    val hiddenTransfersToReview: List<OwnTransferMatcher.TransferPair> = emptyList(),
    val merchantRules: List<MerchantRuleEntity> = emptyList(),
    val savingsGoals: List<SavingsGoalEntity> = emptyList(),
    val insuranceChecks: List<InsuranceCheckEntity> = emptyList(),
    val iouShares: List<IouShareEntity> = emptyList(),
    val openIouItems: List<OpenIouItem> = emptyList(),
    val contractDeadlineWarnings: List<ContractDeadlineWarning> = emptyList(),
    val lifeProfile: UserLifeProfileEntity = UserLifeProfileEntity(),
    val activeTariffAlerts: List<TariffAlertEntity> = emptyList(),
    val overview: OverviewSummary = OverviewSummary(
        selectedYearMonth = DateUtils.currentYearMonth(),
        remainingDays = DateUtils.remainingDaysInFinancialMonth(DateUtils.currentYearMonth()),
        totalMonthlyIncomeCents = 0L,
        fixedExpensesCents = 0L,
        budgetSpentCents = 0L,
        unbudgetedVariableExpensesCents = 0L,
        availableCents = 0L,
        segments = emptyList()
    ),
    val trends: List<MonthlyTrendPoint> = emptyList(),
    val nextMonthForecast: NextMonthForecast = NextMonthForecast(
        nextYearMonth = DateUtils.addMonths(DateUtils.currentYearMonth(), 1),
        expectedIncomeCents = 0L,
        expectedFixedExpensesCents = 0L,
        expectedBudgetsCents = 0L,
        expectedFreeCents = 0L
    ),
    val yearToDate: YearToDateSummary = YearToDateSummary(
        year = DateUtils.currentYear(),
        fixedCostsCents = 0L,
        fixedIncomeCents = 0L,
        ongoingExpensesCents = 0L,
        ongoingIncomeCents = 0L
    ),
    val canUndo: Boolean = false,
    val lastUndoLabel: String? = null
)

data class AiAuxiliaryState(
    /** The import preview shows bookings of a bank connection instead of a CSV file. */
    val isBankPreview: Boolean = false,
    val isScanningReceipt: Boolean = false,
    val receiptError: String? = null,
    val scannedReceipt: ScannedReceiptResult? = null,
    val isCategorizingMerchant: Boolean = false,
    val merchantAiSuggestion: AiCategorySuggestion? = null,
    val merchantAiError: String? = null,
    val isCheckingContracts: Boolean = false,
    val contractCheckSummary: String? = null,
    val contractCheckError: String? = null,
    val missingLifeQuestions: List<AiLifeQuestion> = emptyList(),
    val isLoadingBudgetSuggestions: Boolean = false,
    val budgetSuggestions: List<AiBudgetSuggestion> = emptyList(),
    val budgetSuggestionsError: String? = null,
    val isAnalyzingContract: Boolean = false,
    val uploadedContractAnalysis: UploadedContractAnalysis? = null,
    /** Existing Fixposten the document belongs to, null when it may become a new one. */
    val contractUploadTargetId: Long? = null,
    val contractUploadError: String? = null,
    val isParsingCsv: Boolean = false,
    val csvPreview: CsvParseResult? = null,
    val isLookingUpCsvMerchants: Boolean = false,
    val csvLookupCompleted: Int = 0,
    val csvLookupTotal: Int = 0,
    val csvLookupSkippedCount: Int = 0,
    val csvCategoryBulkFeedback: String? = null
)

/** One account in the "Kontostände übernehmen" dialog. */
data class BalanceTakeoverRow(
    val account: AccountEntity,
    val appBalanceCents: Long,
    /** [BalanceAnchorSource] of the real balance, blank if there is none and the user types it. */
    val source: String,
    val sourceCents: Long? = null,
    val sourceDateKey: Int = 0,
    val sourceMillis: Long = 0L,
    /** Bookings stored or dated after the source balance, they are added to it. */
    val newBookingsCount: Int = 0,
    val newBookingsSumCents: Long = 0L,
    /** The account's balance after taking over [sourceCents], null without a source. */
    val proposedCents: Long? = null,
    /** Linked PayPal account: what it then still has to collect from the bank account. */
    val openDebitCents: Long = 0L
)

data class BalanceTakeoverState(
    val isLoading: Boolean = true,
    val rows: List<BalanceTakeoverRow> = emptyList(),
    val notice: String = ""
)


/** What the UI may know about the bank connection – deliberately without the private key. */
data class BankUiState(
    val isConfigured: Boolean = false,
    val applicationId: String = "",
    val connections: List<BankConnection> = emptyList(),
    val banks: List<BankInfo> = emptyList(),
    val isBusy: Boolean = false,
    val isWaitingForReturn: Boolean = false,
    /** Page the user has to open in the browser, null once opened. */
    val openUrl: String? = null,
    val message: String = ""
)
