package com.example.viewmodel

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.AiBudgetSuggestion
import com.example.ai.AiCategorySuggestion
import com.example.ai.AiLifeQuestion
import com.example.ai.FinanceAiService
import com.example.ai.MERCHANT_LOOKUP_TIMEOUT_MS
import com.example.ai.ScannedReceiptResult
import com.example.ai.UploadedContractAnalysis
import com.example.BuildConfig
import com.example.bank.BankConnection
import com.example.bank.BankInfo
import com.example.bank.BankState
import com.example.bank.BankStore
import com.example.bank.BankSyncJobService
import com.example.bank.BankSyncManager
import com.example.bank.FirstImport
import com.example.bank.PsuHeaders
import com.example.bank.SyncTrigger
import com.example.data.db.AppDatabase
import com.example.data.model.AccountEntity
import com.example.domain.StatementBalance
import com.example.data.model.BalanceAnchorSource
import com.example.data.model.BillingInterval
import com.example.data.model.BudgetAllocationEntity
import com.example.data.model.BudgetEntity
import com.example.data.model.BudgetPeriod
import com.example.data.model.CategoryEntity
import com.example.data.model.ExpenseAllocationMode
import com.example.data.model.FixedItemEntity
import com.example.data.model.FixedItemType
import com.example.data.model.IncomeAllocationScope
import com.example.data.model.InsuranceCheckEntity
import com.example.data.model.InsuranceStatus
import com.example.data.model.IouShareEntity
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.MonthlySavingsEntity
import com.example.data.model.SavingsGoalEntity
import com.example.data.model.TariffAlertEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.model.UserLifeProfileEntity
import com.example.data.model.autoFixedPurpose
import com.example.data.model.isProratedFixedShare
import com.example.data.model.isTransferCounterpart
import com.example.data.prefs.UserPreferencesRepository
import com.example.data.prefs.UserSettings
import com.example.data.repository.FinanceRepository
import com.example.data.repository.syncSavingsGoalsForChanges
import com.example.data.repository.ImportCommitter
import com.example.domain.AccountBalanceSummary
import com.example.domain.AnnualPoolBreakdown
import com.example.domain.BackupSerializer
import com.example.domain.BankCsvFormat
import com.example.domain.BudgetProgress
import com.example.domain.CashDepositMatcher
import com.example.domain.ContractDeadlineWarning
import com.example.domain.ContractDeadlines
import com.example.domain.CsvBankImporter
import com.example.domain.CsvParseResult
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.domain.FinanceCalculator
import com.example.domain.FullBackupPayload
import com.example.domain.ImportPreviewItem
import com.example.domain.IndividualTariff
import com.example.domain.IouMatcher
import com.example.domain.MerchantNameExtractor
import com.example.domain.MerchantNameRefiner
import com.example.domain.MonthlyTrendPoint
import com.example.domain.NextMonthForecast
import com.example.domain.OpenIouItem
import com.example.domain.OverviewSummary
import com.example.domain.OwnTransferMatcher
import com.example.domain.PayPalTransferMatcher
import com.example.domain.PlannedFreeMoneySummary
import com.example.domain.PlannerItem
import com.example.domain.PlannerProjection
import com.example.domain.PlannerResult
import com.example.domain.YearToDateSummary
import com.example.system.AppErrorLogger
import com.example.system.BudgetAlerts
import com.example.system.ErrorLogEntry
import com.example.system.FinanzKompassWidgetProvider
import com.example.system.NotificationHelper
import com.example.system.TariffCheckJobService
import com.example.ui.sheets.IouShareInput
import com.example.ui.theme.ThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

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
    val possibleDuplicates: List<CsvBankImporter.DuplicatePair> = emptyList(),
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
    val newBookingsSumCents: Long = 0L
) {
    val proposedCents: Long? get() = sourceCents?.plus(newBookingsSumCents)
}

data class BalanceTakeoverState(
    val isLoading: Boolean = true,
    val rows: List<BalanceTakeoverRow> = emptyList(),
    val notice: String = ""
)

/** Raise to run the merge of stored push + bank duplicates again (see mergeStoredLiveCaptureDuplicates). */
private const val LIVE_CAPTURE_REPAIR_VERSION = 1

/** Raise when [MerchantNameRefiner] improves, so stored bookings get the new names. */
private const val MERCHANT_NAMES_VERSION = 1

private const val MAX_KEY_FILE_BYTES = 64 * 1024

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

class FinanzKompassViewModel @JvmOverloads constructor(
    application: Application,
    dbOverride: AppDatabase? = null,
    runStartupSync: Boolean = true
) : AndroidViewModel(application) {

    private val db = dbOverride ?: AppDatabase.getInstance(application)
    private val repository = FinanceRepository(db.dao(), db)
    private val importCommitter = ImportCommitter(repository)
    val preferences = UserPreferencesRepository(application)
    private val aiService = FinanceAiService.fromPreferences(preferences)

    val errorLogs: StateFlow<List<ErrorLogEntry>> = AppErrorLogger.logs

    private val _selectedYearMonth = MutableStateFlow(DateUtils.currentYearMonth())
    private val _todayDateKey = MutableStateFlow(DateUtils.currentDateKey())
    private val _undoStack = MutableStateFlow<List<UndoEntry>>(emptyList())

    private val _aiState = MutableStateFlow(AiAuxiliaryState())
    val aiState: StateFlow<AiAuxiliaryState> = _aiState.asStateFlow()

    private val bankStore = BankStore(application)
    private val bankSync = BankSyncManager(
        repository = repository,
        committer = importCommitter,
        store = bankStore,
        psuHeaders = { PsuHeaders.build(application, it) }
    )
    private val _bankState = MutableStateFlow(BankUiState())
    val bankState: StateFlow<BankUiState> = _bankState.asStateFlow()
    private val bankActionLock = Mutex()

    private val _balanceTakeover = MutableStateFlow<BalanceTakeoverState?>(null)
    val balanceTakeover: StateFlow<BalanceTakeoverState?> = _balanceTakeover.asStateFlow()

    @Volatile
    private var pendingFirstImport: FirstImport? = null

    private var contractCheckJob: Job? = null
    private var csvWebLookupJob: Job? = null
    private val isCommittingCsvImport = java.util.concurrent.atomic.AtomicBoolean(false)

    private val _plannerItems = MutableStateFlow<List<PlannerItem>>(emptyList())
    val plannerItems: StateFlow<List<PlannerItem>> = _plannerItems.asStateFlow()

    private val _baselinePlannerItems = MutableStateFlow<List<PlannerItem>>(emptyList())

    private val _plannerHorizonMonths = MutableStateFlow(12)
    val plannerHorizonMonths: StateFlow<Int> = _plannerHorizonMonths.asStateFlow()

    private val _plannerResult = MutableStateFlow(FinanceCalculator.computePlannerResult(emptyList()))
    val plannerResult: StateFlow<PlannerResult> = _plannerResult.asStateFlow()

    private val _plannerProjection = MutableStateFlow(
        FinanceCalculator.computePlannerProjection(DateUtils.currentYearMonth(), 0L, emptyList())
    )
    val plannerProjection: StateFlow<PlannerProjection> = _plannerProjection.asStateFlow()

    private val _snackbarEvents = MutableSharedFlow<SnackbarEvent>(extraBufferCapacity = 10)
    val snackbarEvents: SharedFlow<SnackbarEvent> = _snackbarEvents.asSharedFlow()

    private val _pendingQuickLaunchAction = MutableStateFlow<String?>(null)
    val pendingQuickLaunchAction: StateFlow<String?> = _pendingQuickLaunchAction.asStateFlow()

    fun requestQuickLaunchAction(action: String) {
        if (action.isNotBlank()) {
            _pendingQuickLaunchAction.value = action
        }
    }

    fun consumeQuickLaunchAction() {
        _pendingQuickLaunchAction.value = null
    }

    // Core data flow group 1
    private val coreDataFlow = combine(
        repository.accounts,
        repository.categories,
        repository.budgets,
        repository.budgetAllocations,
        repository.fixedItems
    ) { accounts, categories, budgets, allocations, fixedItems ->
        CoreDataBundle(accounts, categories, budgets, allocations, fixedItems)
    }

    // Core data flow group 2
    private val secondaryDataFlow = combine(
        combine(
            repository.transactions,
            repository.merchantRules,
            repository.monthlySavings
        ) { transactions, rules, savings -> Triple(transactions, rules, savings) },
        combine(
            repository.savingsGoals,
            repository.insuranceChecks,
            repository.iouShares
        ) { goals, insurances, iouShares -> Triple(goals, insurances, iouShares) }
    ) { (transactions, rules, savings), (goals, insurances, iouShares) ->
        SecondaryDataBundle(transactions, rules, savings, goals, insurances, iouShares)
    }

    // Core data flow group 3
    private val metaDataFlow = combine(
        repository.lifeProfile,
        repository.activeTariffAlerts,
        preferences.settingsFlow,
        combine(_selectedYearMonth, _todayDateKey) { ym, today -> ym to today },
        _undoStack
    ) { profile, alerts, settings, ymAndToday, undoStack ->
        MetaDataBundle(
            profile = profile ?: UserLifeProfileEntity(),
            alerts = alerts,
            settings = settings,
            selectedYearMonth = ymAndToday.first,
            todayDateKey = ymAndToday.second,
            undoStack = undoStack
        )
    }

    val uiState: StateFlow<FinanzKompassUiState> = combine(
        coreDataFlow,
        secondaryDataFlow,
        metaDataFlow
    ) { core, sec, meta ->
        val visibleTransactions = sec.transactions.filter { !it.isHidden }
        val hiddenTransactions = sec.transactions.filter { it.isHidden }

        val availableMonths = FinanceCalculator.computeAvailableYearMonths(visibleTransactions)
        val activeYm = if (meta.selectedYearMonth in availableMonths) {
            meta.selectedYearMonth
        } else {
            availableMonths.lastOrNull() ?: DateUtils.currentYearMonth()
        }
        val activeYear = DateUtils.yearOf(activeYm)
        val currentYm = DateUtils.formatYearMonthKey(
            meta.todayDateKey / 10000,
            (meta.todayDateKey / 100) % 100
        )

        val accountBalances = FinanceCalculator.computeAccountBalances(
            core.accounts,
            visibleTransactions,
            todayKey = meta.todayDateKey
        )
        val totalWealth = accountBalances.sumOf { it.balanceCents }

        // PayPal debits without a matching purchase are almost always transfers to PayPal: until the user decides,
        // they count neither as spending nor in budgets. The bank balance above still includes them.
        val payPalDebitsToReview = PayPalTransferMatcher.analyze(core.accounts, visibleTransactions).uncertain
        val pendingPayPalIds = payPalDebitsToReview.mapTo(HashSet()) { it.id }
        val calcTransactions = if (pendingPayPalIds.isEmpty()) sec.transactions
        else sec.transactions.map { if (it.id in pendingPayPalIds) it.copy(isHidden = true) else it }
        val calcVisible = if (pendingPayPalIds.isEmpty()) visibleTransactions else calcTransactions.filter { !it.isHidden }

        val allBudgetProgress = FinanceCalculator.computeBudgetProgressList(
            budgets = core.budgets,
            categories = core.categories,
            transactions = calcVisible,
            allocations = core.allocations,
            selectedYearMonth = activeYm,
            iouShares = sec.iouShares
        )
        val monthlyBudgets = allBudgetProgress.filter { it.budget.period == BudgetPeriod.MONTHLY }
        val annualBudgets = allBudgetProgress.filter { it.budget.period == BudgetPeriod.ANNUAL }
        val monthlyOverdrawn = FinanceCalculator.computeOverdrawnTotalCents(monthlyBudgets)
        val annualOverdrawn = FinanceCalculator.computeOverdrawnTotalCents(annualBudgets)
        val overdrawnTotal = monthlyOverdrawn + annualOverdrawn

        val annualPool = FinanceCalculator.computeAnnualPoolBreakdown(
            year = activeYear,
            fixedItems = core.fixedItems,
            transactions = calcTransactions,
            monthlySavings = sec.savings,
            allocations = core.allocations,
            categories = core.categories,
            budgets = core.budgets,
            currentYearMonth = currentYm,
            iouShares = sec.iouShares
        )
        val freeYearMoney = annualPool.freeYearMoneyCents
        val totalSavedYear = FinanceCalculator.computeTotalSavedInYearCents(activeYear, sec.savings, calcVisible)
        val currentMonthSaving = sec.savings.firstOrNull { it.yearMonth == activeYm }

        // Including hidden bookings (the calculator skips them): a removed auto-booking means "not due this month"
        val overview = FinanceCalculator.computeOverviewSummary(
            selectedYearMonth = activeYm,
            financialMonthStartDay = meta.settings.financialMonthStartDay,
            fixedItems = core.fixedItems,
            budgets = core.budgets,
            categories = core.categories,
            transactions = calcTransactions,
            allocations = core.allocations,
            todayDateKey = meta.todayDateKey,
            iouShares = sec.iouShares
        )
        val plannedFreeMoney = FinanceCalculator.computePlannedFreeMoneySummary(
            selectedYearMonth = activeYm,
            fixedItems = core.fixedItems,
            overview = overview,
            budgets = core.budgets,
            allocations = core.allocations
        )

        // Auto-generated Fixposten placeholders that are already covered by a real booking (e.g. an annual
        // insurance spread over 12 months) are ignored in every calculation – so they must not show up as a
        // second booking for the same cost in the month list either.
        val coverageKeys = FinanceCalculator.realFixedCoverageKeys(visibleTransactions)
        val refundShares = FinanceCalculator.buildRefundShares(visibleTransactions)
        val txForMonth = visibleTransactions.filter { tx ->
            !FinanceCalculator.isSupersededAutoPlaceholder(tx, coverageKeys) && (
            tx.yearMonth == activeYm ||
                (tx.type == TransactionType.EXPENSE &&
                    tx.allocationMode != ExpenseAllocationMode.SINGLE_MONTH &&
                    FinanceCalculator.expenseImpactForMonth(tx, activeYm) > 0L) ||
                (tx.type == TransactionType.REFUND &&
                    activeYm in FinanceCalculator.refundEffectMonths(tx, FinanceCalculator.refundShareOf(tx, refundShares))) ||
                (tx.type == TransactionType.INCOME && FinanceCalculator.incomeImpactForMonth(tx, activeYm) > 0L)
            )
        }

        val trends = FinanceCalculator.computeTrends(
            selectedYearMonth = activeYm,
            fixedItems = core.fixedItems,
            transactions = calcTransactions,
            categories = core.categories,
            budgets = core.budgets,
            iouShares = sec.iouShares
        )
        val nextForecast = FinanceCalculator.computeNextMonthForecast(
            activeYm, core.fixedItems, core.budgets, calcTransactions, core.categories, core.allocations, sec.iouShares
        )
        val ytd = FinanceCalculator.computeYearToDateSummary(activeYear, calcVisible, sec.iouShares)
        val openIouItems = IouMatcher.buildOpenIouItems(sec.iouShares, visibleTransactions)
        val deadlineWarnings = if (meta.settings.contractDeadlineAlertsEnabled) {
            ContractDeadlines.computeActiveWarnings(
                fixedItems = core.fixedItems,
                todayDateKey = meta.todayDateKey,
                leadDays = meta.settings.contractDeadlineLeadDays
            )
        } else {
            emptyList()
        }

        FinanzKompassUiState(
            isInitialized = true,
            selectedYearMonth = activeYm,
            availableYearMonths = availableMonths,
            settings = meta.settings,
            accounts = accountBalances,
            totalWealthCents = totalWealth,
            categories = core.categories,
            monthlyBudgets = monthlyBudgets,
            annualBudgets = annualBudgets,
            budgetAllocations = core.allocations,
            overdrawnTotalCents = overdrawnTotal,
            monthlyOverdrawnTotalCents = monthlyOverdrawn,
            annualOverdrawnTotalCents = annualOverdrawn,
            plannedFreeMoney = plannedFreeMoney,
            freeYearMoneyCents = freeYearMoney,
            annualPoolBreakdown = annualPool,
            totalSavedInYearCents = totalSavedYear,
            currentMonthSavingsEntry = currentMonthSaving,
            fixedIncomeItems = core.fixedItems.filter { it.type == FixedItemType.INCOME },
            fixedExpenseItems = core.fixedItems.filter { it.type == FixedItemType.EXPENSE },
            transactionsForMonth = txForMonth,
            allTransactions = visibleTransactions,
            hiddenTransactions = hiddenTransactions,
            payPalReleasesToReview = PayPalTransferMatcher.findReleasedReservations(core.accounts, visibleTransactions),
            hiddenTransfersToReview = OwnTransferMatcher.analyze(core.accounts, sec.transactions).hidden,
            payPalDebitsToReview = payPalDebitsToReview,
            possibleDuplicates = CsvBankImporter.findDuplicates(visibleTransactions, meta.settings.keptDuplicatePairs).possible,
            merchantRules = sec.rules,
            savingsGoals = sec.goals,
            insuranceChecks = sec.insurances,
            iouShares = sec.iouShares,
            openIouItems = openIouItems,
            contractDeadlineWarnings = deadlineWarnings,
            lifeProfile = meta.profile,
            activeTariffAlerts = meta.alerts,
            overview = overview,
            trends = trends,
            nextMonthForecast = nextForecast,
            yearToDate = ytd,
            canUndo = meta.undoStack.isNotEmpty(),
            lastUndoLabel = meta.undoStack.lastOrNull()?.label
        )
    }
        // Heavy aggregation over all transactions must not run on the main thread (UI jank with many bookings)
        .flowOn(Dispatchers.Default)
        .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = FinanzKompassUiState()
    )

    init {
        if (runStartupSync) {
            viewModelScope.launch(Dispatchers.IO) {
                // Each step on its own: one failing repair must not keep the others (or the bank sync) from running
                startupStep("Gemini-Key") { preferences.prepareGeminiApiKey() }
                startupStep("Grunddaten") { repository.initializeDefaults() }
                startupStep("Einrichtung") { markOnboardingDoneForExistingData() }
                startupStep("Fixposten") { repository.ensureAutoFixedTransactionsForMonth(DateUtils.currentYearMonth()) }
                startupStep("Händlernamen") { refreshStoredMerchantNames() }
                startupStep("Live-Duplikate") { mergeStoredLiveCaptureDuplicates() }
                startupStep("Umbuchungen") { markCertainTransfers() }
                startupStep("Erinnerungen") {
                    val settings = preferences.getSettingsOnce()
                    NotificationHelper.ensureChannels(getApplication())
                    TariffCheckJobService.scheduleMonthlyCheck(
                        getApplication(),
                        settings.tariffCheckEnabled || settings.contractDeadlineAlertsEnabled
                    )
                    BudgetAlerts.checkAndNotifyContractDeadlines(getApplication(), repository, preferences)
                }
                startupStep("Bankstatus") { refreshBankState() }
                startupStep("Banksync") { syncBanks(SyncTrigger.APP_OPENED) }
            }
            launchIo {
                uiState.collect { st ->
                    if (st.isInitialized) {
                        runCatching { FinanzKompassWidgetProvider.updateAllWidgets(getApplication()) }
                    }
                }
            }
        }
    }

    /** Applies an improved merchant recognition once to the imported bookings and learned rules (undoable). */
    /**
     * One-time repair: bank rows stored twice next to the push-notification booking they confirm (before the import
     * recognised them) are merged into one booking with the date of purchase.
     */
    private suspend fun mergeStoredLiveCaptureDuplicates() {
        if (preferences.getLiveCaptureRepairVersion() >= LIVE_CAPTURE_REPAIR_VERSION) return
        val transactions = repository.getAllTransactionsOnce()
        val shares = repository.getIouSharesOnce()
        val referenced = transactions.mapNotNull { it.linkedRefundTxId }.toSet() +
            transactions.mapNotNull { it.costOfIncomeTxId } +
            shares.map { it.expenseTransactionId } + shares.mapNotNull { it.settledByTransactionId }
        val merges = CsvBankImporter.findStoredLiveCaptureDuplicates(transactions, referenced)
        merges.forEach { merge ->
            repository.upsertTransaction(merge.merged)
            repository.deleteTransactionById(merge.bankRow.id)
        }
        preferences.setLiveCaptureRepairVersion(LIVE_CAPTURE_REPAIR_VERSION)
        if (merges.isEmpty()) return
        AppErrorLogger.logError(
            "Reparatur (Hinweis)",
            "${merges.size} doppelte Live-Buchung(en) zusammengeführt"
        )
        pushUndo("${merges.size} doppelte Buchung(en) zusammengeführt (Push + CSV)") {
            merges.forEach { merge ->
                repository.upsertTransaction(merge.live)
                repository.upsertTransaction(merge.bankRow)
            }
        }
    }

    private suspend fun refreshStoredMerchantNames() {
        if (preferences.getMerchantNamesVersion() >= MERCHANT_NAMES_VERSION) return
        val rules = repository.getMerchantRulesOnce()
        // A display name that differs from the pattern was chosen by the user
        val ownNames = rules.filter { it.displayNameOverride.isNotBlank() && it.displayNameOverride != it.pattern }
            .map { it.displayNameOverride.lowercase() }
            .toSet()
        val changedRules = rules.filter {
            it.displayNameOverride == it.pattern && MerchantNameRefiner.refine(it.displayNameOverride) != it.displayNameOverride
        }
        val changedTxs = repository.getAllTransactionsOnce().mapNotNull { tx ->
            if (tx.isAutoGeneratedFixed || tx.externalHash.isNullOrBlank() || tx.merchantName.lowercase() in ownNames) {
                return@mapNotNull null
            }
            val refined = MerchantNameRefiner.refine(tx.merchantName, tx.rawPurpose.substringBefore(" · "))
            if (refined == tx.merchantName) null else tx to tx.copy(merchantName = refined)
        }
        repository.insertTransactions(changedTxs.map { it.second })
        changedRules.forEach {
            repository.upsertMerchantRule(it.copy(displayNameOverride = MerchantNameRefiner.refine(it.displayNameOverride)))
        }
        preferences.setMerchantNamesVersion(MERCHANT_NAMES_VERSION)
        if (changedTxs.isEmpty()) return
        pushUndo("${changedTxs.size} Händlernamen verbessert") {
            repository.insertTransactions(changedTxs.map { it.first })
            changedRules.forEach { repository.upsertMerchantRule(it) }
        }
    }

    // --- Transfers between own accounts ---

    /** Turns recognised transfers between own accounts into transfers (each step undoable). */
    private suspend fun markCertainTransfers() {
        importCommitter.markCertainTransfers().forEach { pushUndo(it.label, it.revert) }
    }

    /** Stores the user's decision for hidden transfers between own accounts. */
    fun resolveHiddenTransfers(pairs: List<OwnTransferMatcher.TransferPair>, asTransfer: Boolean) {
        if (pairs.isEmpty()) return
        launchIo {
            val both = pairs.flatMap { listOf(it.outgoing, it.incoming) }
            repository.insertTransactions(
                (if (asTransfer) pairs.flatMap { OwnTransferMatcher.toTransfers(it) } else both).map { it.copy(isTransferReviewed = true) }
            )
            val count = if (pairs.size == 1) "Umbuchung" else "${pairs.size} Umbuchungen"
            pushUndo(if (asTransfer) "$count zwischen deinen Konten übernommen" else "$count versteckt gelassen") {
                repository.insertTransactions(both)
            }
        }
    }

    /** Turns the other side of [tx] back into a normal booking and returns its previous state for undo. */
    private suspend fun releaseTransferPartner(tx: TransactionEntity): TransactionEntity? {
        val transactions = repository.getAllTransactionsOnce()
        val released = OwnTransferMatcher.releasedPartner(tx, transactions) ?: return null
        repository.upsertTransaction(released)
        return transactions.firstOrNull { it.id == released.id }
    }

    /** Gives the other side of the transfer [tx] the new amount and returns its previous state for undo. */
    private suspend fun resizeTransferPartner(tx: TransactionEntity, newAmountCents: Long): TransactionEntity? {
        val partner = OwnTransferMatcher.partnerOf(tx, repository.getAllTransactionsOnce()) ?: return null
        repository.upsertTransaction(partner.copy(amountCents = newAmountCents))
        return partner
    }

    // --- PayPal debits (transfers to the PayPal account) ---

    /** Stores the user's decision for debits that could not be matched automatically. */
    fun resolvePayPalDebits(debits: List<TransactionEntity>, asTransfer: Boolean) {
        if (debits.isEmpty()) return
        launchIo {
            val paypal = PayPalTransferMatcher.findPayPalAccount(repository.getAccountsOnce()) ?: return@launchIo
            debits.forEach {
                repository.upsertTransaction(
                    if (asTransfer) {
                        it.copy(type = TransactionType.TRANSFER, transferAccountId = paypal.id, isTransferReviewed = true)
                    } else {
                        it.copy(isTransferReviewed = true)
                    }
                )
            }
            val what = if (asTransfer) "Umbuchung" else "Ausgabe"
            val count = if (debits.size == 1) "PayPal-Abbuchung" else "${debits.size} PayPal-Abbuchungen"
            pushUndo("$count als $what übernommen") {
                debits.forEach { repository.upsertTransaction(it) }
            }
        }
    }

    /** Released PayPal reservations are hidden (restorable), real incomes are just not asked about again. */
    fun resolvePayPalReleases(releases: List<TransactionEntity>, isRealIncome: Boolean) {
        if (releases.isEmpty()) return
        launchIo {
            releases.forEach { repository.upsertTransaction(it.copy(isHidden = !isRealIncome, isTransferReviewed = true)) }
            val count = if (releases.size == 1) "PayPal-Rückbuchung" else "${releases.size} PayPal-Rückbuchungen"
            pushUndo(if (isRealIncome) "$count als Einnahme behalten" else "$count versteckt") {
                releases.forEach { repository.upsertTransaction(it) }
            }
        }
    }

    /** Links bookings that were stored before the Fixposten existed. Returns the previous state for undo. */
    private suspend fun linkExistingBookings(fixed: FixedItemEntity): List<TransactionEntity> {
        val matches = CsvBankImporter.findBookingsForNewFixedItem(fixed, repository.getAllTransactionsOnce())
        matches.forEach { tx ->
            val (mode, count) = resolveAllocationForFixedItem(
                fixed, tx.allocationMode, tx.spreadMonthsCount
            )
            repository.upsertTransaction(
                tx.copy(
                    fixedItemId = fixed.id,
                    categoryId = tx.categoryId ?: fixed.categoryId,
                    allocationMode = if (tx.type == TransactionType.EXPENSE) mode else tx.allocationMode,
                    spreadMonthsCount = if (tx.type == TransactionType.EXPENSE) count else tx.spreadMonthsCount,
                    spreadStartYearMonth = tx.yearMonth,
                    incomeAllocationScope = IncomeAllocationScope.MONTHLY
                )
            )
        }
        return matches
    }

    private fun linkedSuffix(count: Int): String =
        if (count == 0) "" else " · $count vorhandene Buchung${if (count == 1) "" else "en"} verknüpft"

    // --- Month Selection (strictly data months) ---

    fun selectYearMonth(yearMonth: String) {
        _selectedYearMonth.value = yearMonth
        launchIo {
            repository.ensureAutoFixedTransactionsForMonth(yearMonth)
        }
    }

    /** Refreshes the current day/month whenever the app returns to the foreground (e.g. after midnight or month rollover). */
    fun onAppForegrounded() {
        val prevToday = _todayDateKey.value
        val nowToday = DateUtils.currentDateKey()
        if (nowToday != prevToday) {
            val prevYm = DateUtils.formatYearMonthKey(prevToday / 10000, (prevToday / 100) % 100)
            val nowYm = DateUtils.formatYearMonthKey(nowToday / 10000, (nowToday / 100) % 100)
            _todayDateKey.value = nowToday
            if (nowYm != prevYm && _selectedYearMonth.value == prevYm) {
                selectYearMonth(nowYm)
            }
        }
        launchIo {
            BudgetAlerts.checkAndNotifyContractDeadlines(getApplication(), repository, preferences)
            runCatching { FinanzKompassWidgetProvider.updateAllWidgets(getApplication()) }
        }
    }

    fun stepMonth(delta: Int) {
        val months = uiState.value.availableYearMonths
        val currentIdx = months.indexOf(uiState.value.selectedYearMonth)
        if (currentIdx < 0) return
        val nextIdx = (currentIdx + delta).coerceIn(0, months.lastIndex)
        if (nextIdx != currentIdx) {
            selectYearMonth(months[nextIdx])
        }
    }

    /**
     * Background work of a user action. An unexpected error is logged and reported in a snackbar instead of ending
     * the app (an uncaught exception in viewModelScope closes it).
     */
    private fun launchIo(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit): kotlinx.coroutines.Job =
        viewModelScope.launch(Dispatchers.IO) {
            try {
                block()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                AppErrorLogger.logError("Aktion", "Unerwarteter Fehler (${e.javaClass.simpleName})", e)
                emitMessage("Das hat nicht geklappt – Details stehen im Fehlerprotokoll.")
            }
        }

    private suspend fun startupStep(name: String, step: suspend () -> Unit) {
        try {
            step()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            AppErrorLogger.logError("App-Start", "Schritt \"$name\" fehlgeschlagen (${e.javaClass.simpleName})", e)
        }
    }

    // --- Undo Engine ---

    // Atomic updates: undo steps are pushed and taken from several IO coroutines at once (user actions, bank sync)
    internal fun pushUndo(label: String, revert: suspend () -> Unit) {
        _undoStack.update { (it + UndoEntry(label, revert)).takeLast(20) }
        _snackbarEvents.tryEmit(SnackbarEvent(label, canUndo = true))
    }

    fun emitMessage(message: String) {
        _snackbarEvents.tryEmit(SnackbarEvent(message, canUndo = false))
    }

    fun undoLastAction() {
        launchIo {
            undoLastActionNow()
        }
    }

    internal suspend fun undoLastActionNow() {
        var taken: UndoEntry? = null
        _undoStack.update { stack ->
            taken = stack.lastOrNull()
            stack.dropLast(1)
        }
        val last = taken ?: return
        val result = runCatching { last.revert() }
        result.exceptionOrNull()?.let { err ->
            AppErrorLogger.logError("Rückgängig", "Rückgängig fehlgeschlagen (${err.javaClass.simpleName})")
        }
        val msg = if (result.isSuccess) "Rückgängig gemacht: ${last.label}" else "Rückgängig fehlgeschlagen: ${last.label}"
        _snackbarEvents.tryEmit(SnackbarEvent(msg, canUndo = false))
    }

    // --- Transactions CRUD + Smart Refund / Rule / Fixed-Cost Handling ---

    private fun resolveAllocationForFixedItem(
        fixed: FixedItemEntity?,
        requestedMode: String,
        requestedSpreadCount: Int
    ): Pair<String, Int> = importCommitter.resolveAllocationForFixedItem(fixed, requestedMode, requestedSpreadCount)

    private suspend fun removeAutoPlaceholdersForFixed(
        fixedItemId: Long,
        yearMonth: String,
        txType: String,
        deletedAutoSnapshots: MutableList<TransactionEntity>
    ) = importCommitter.removeAutoPlaceholdersForFixed(fixedItemId, yearMonth, txType, deletedAutoSnapshots)

    /**
     * Keeps already generated auto-bookings of the current and future months in sync with an edited Fixposten
     * (amount, day, type, category, account) – past months stay untouched as history. Returns the previous state for undo.
     */
    private suspend fun syncAutoPlaceholders(fixed: FixedItemEntity, exceptTxId: Long? = null): List<TransactionEntity> {
        val currentYm = DateUtils.currentYearMonth()
        val defaultAccountId = repository.getAccountsOnce().firstOrNull()?.id
        val previous = mutableListOf<TransactionEntity>()
        repository.getAllTransactionsOnce()
            .filter {
                it.isAutoGeneratedFixed && it.fixedItemId == fixed.id && it.id != exceptTxId &&
                    it.yearMonth >= currentYm && FinanceCalculator.isFixedItemActiveInMonth(fixed, it.yearMonth)
            }
            .forEach { placeholder ->
                val safeDay = fixed.dayOfMonth.coerceIn(1, DateUtils.daysInMonth(placeholder.yearMonth))
                val updated = placeholder.copy(
                    merchantName = fixed.title,
                    rawPurpose = autoFixedPurpose(fixed.interval),
                    amountCents = fixed.monthlyEquivalentCents(),
                    type = if (fixed.type == FixedItemType.INCOME) TransactionType.INCOME else TransactionType.EXPENSE,
                    dayOfMonth = safeDay,
                    dateKey = DateUtils.makeDateKey(placeholder.yearMonth, safeDay),
                    accountId = fixed.accountId ?: defaultAccountId ?: placeholder.accountId,
                    categoryId = fixed.categoryId
                )
                if (updated != placeholder) {
                    previous.add(placeholder)
                    repository.upsertTransaction(updated)
                }
            }
        return previous
    }

    private suspend fun syncFixedItemDayOfMonth(
        fixedItemId: Long,
        previousFixedSnapshots: MutableMap<Long, FixedItemEntity>
    ): Int? = importCommitter.syncFixedItemDayOfMonth(fixedItemId, previousFixedSnapshots)

    /**
     * Credits/debits savings goals for the difference between [previous] and [updated] and returns the pre-change
     * goal snapshots so callers can revert them cleanly on Undo.
     */
    private suspend fun syncSavingsGoalForTransactionChange(
        previous: TransactionEntity?,
        updated: TransactionEntity?
    ): List<SavingsGoalEntity> = syncSavingsGoalsForChanges(listOf(previous to updated))

    /** Same for several bookings changed together, see [FinanceRepository.syncSavingsGoalsForChanges]. */
    private suspend fun syncSavingsGoalsForChanges(
        changes: List<Pair<TransactionEntity?, TransactionEntity?>>
    ): List<SavingsGoalEntity> = repository.syncSavingsGoalsForChanges(changes)

    /**
     * Writes the cost links of income [incomeId]: [wantedCostIds] become its costs, every other cost of it is released.
     * Returns the (previous, updated) pairs of the changed expenses.
     */
    private suspend fun relinkIncomeCosts(
        incomeId: Long,
        wantedCostIds: Set<Long>
    ): List<Pair<TransactionEntity, TransactionEntity>> {
        val all = repository.getAllTransactionsOnce()
        val changes = mutableListOf<Pair<TransactionEntity, TransactionEntity>>()
        all.filter { it.costOfIncomeTxId == incomeId && it.id !in wantedCostIds }
            .forEach { changes.add(it to it.copy(costOfIncomeTxId = null)) }
        all.filter {
            it.id in wantedCostIds && it.id != incomeId && it.costOfIncomeTxId != incomeId &&
                it.type == TransactionType.EXPENSE && it.fixedItemId == null
        }.forEach { changes.add(it to it.copy(costOfIncomeTxId = incomeId)) }
        changes.forEach { (_, updated) -> repository.upsertTransaction(updated) }
        return changes
    }

    private suspend fun ensureAccountId(
        requestedAccountId: Long,
        createdAccountsForUndo: MutableList<AccountEntity>
    ): Long {
        if (requestedAccountId != CashDepositMatcher.AUTO_CREATE_CASH_ACCOUNT_ID) return requestedAccountId
        val currentAccounts = repository.getAccountsOnce()
        CashDepositMatcher.findCashAccount(currentAccounts)?.let { return it.id }
        val nextOrder = (currentAccounts.maxOfOrNull { it.sortOrder } ?: -1) + 1
        val created = CashDepositMatcher.newDefaultCashAccount(nextOrder)
        val newId = repository.upsertAccount(created)
        createdAccountsForUndo.add(created.copy(id = newId))
        return newId
    }

    fun saveTransaction(
        existing: TransactionEntity?,
        merchantInput: String,
        rawPurpose: String,
        amountCents: Long,
        type: String,
        yearMonth: String,
        dayOfMonth: Int,
        accountId: Long,
        categoryId: Long?,
        allocationMode: String,
        spreadMonthsCount: Int,
        incomeAllocationScope: String,
        fixedItemId: Long?,
        rememberMerchantRule: Boolean,
        fixedItemAdjustmentCents: Long? = null, // If non-null, updates linked FixedItem amount
        createNewFixedItemTitle: String? = null, // If non-null, creates new annual Fixposten and links it
        linkedRefundTxId: Long? = existing?.linkedRefundTxId,
        refundTargetYearMonth: String? = existing?.refundTargetYearMonth,
        applyFixedRuleToAll: Boolean = false,
        spreadStartYearMonth: String? = null, // First month of a spread cost, null = month of the booking
        savingsGoalId: Long? = existing?.savingsGoalId,
        transferAccountId: Long? = existing?.transferAccountId,
        isManualCashDeposit: Boolean = existing?.let(CashDepositMatcher::hasManualCashDepositMarker) ?: false,
        splitSpec: TransactionSplitSpec? = null,
        linkedCostExpenseIds: List<Long>? = null // Costs of an income ("Versand"); null keeps the current ones
    ) {
        launchIo {
            // The form may be older than the booking (a sync or the duplicate check changed it meanwhile): the edits
            // are applied to its current state, and a booking deleted meanwhile is not brought back
            val all = repository.getAllTransactionsOnce()
            val fresh = existing?.let { old -> all.firstOrNull { it.id == old.id } }
            if (existing != null && fresh == null) {
                emitMessage("Die Buchung wurde inzwischen gelöscht – nichts gespeichert.")
                return@launchIo
            }
            val linkHint = fresh?.let { old ->
                val changed = old.amountCents != amountCents || old.type != type || old.yearMonth != yearMonth
                if (changed) linkedBookingsHint(old, all) else null
            }
            saveTransactionNow(
                existing = fresh,
                merchantInput = merchantInput,
                rawPurpose = rawPurpose,
                amountCents = amountCents,
                type = type,
                yearMonth = yearMonth,
                dayOfMonth = dayOfMonth,
                accountId = accountId,
                categoryId = categoryId,
                allocationMode = allocationMode,
                spreadMonthsCount = spreadMonthsCount,
                incomeAllocationScope = incomeAllocationScope,
                fixedItemId = fixedItemId,
                rememberMerchantRule = rememberMerchantRule,
                fixedItemAdjustmentCents = fixedItemAdjustmentCents,
                createNewFixedItemTitle = createNewFixedItemTitle,
                linkedRefundTxId = linkedRefundTxId,
                refundTargetYearMonth = refundTargetYearMonth,
                applyFixedRuleToAll = applyFixedRuleToAll,
                spreadStartYearMonth = spreadStartYearMonth,
                savingsGoalId = savingsGoalId,
                transferAccountId = transferAccountId,
                isManualCashDeposit = isManualCashDeposit,
                splitSpec = splitSpec,
                linkedCostExpenseIds = linkedCostExpenseIds
            )
            linkHint?.let { emitMessage(it) }
        }
    }

    /** "Hinweis: …" when refunds, split parts or IOU shares hang on [tx] and may no longer fit after a change. */
    internal suspend fun linkedBookingsHint(tx: TransactionEntity, all: List<TransactionEntity>): String? {
        val parts = buildList {
            all.count { it.linkedRefundTxId == tx.id && it.id != tx.id }.takeIf { it > 0 }?.let { add("$it Erstattung(en)") }
            all.count { it.splitParentTxId == tx.id }.takeIf { it > 0 }?.let { add("$it Teilbuchung(en)") }
            all.count { it.costOfIncomeTxId == tx.id }.takeIf { it > 0 }?.let { add("$it Kosten") }
            repository.getIouSharesForExpenseOnce(tx.id).size.takeIf { it > 0 }?.let { add("$it Auslage(n)") }
        }
        if (parts.isEmpty()) return null
        return "Hinweis: Mit dieser Buchung sind ${parts.joinToString(", ")} verknüpft – bitte prüfen, ob sie noch passen."
    }

    internal suspend fun saveTransactionNow(
        existing: TransactionEntity?,
        merchantInput: String,
        rawPurpose: String,
        amountCents: Long,
        type: String,
        yearMonth: String,
        dayOfMonth: Int,
        accountId: Long,
        categoryId: Long?,
        allocationMode: String,
        spreadMonthsCount: Int,
        incomeAllocationScope: String,
        fixedItemId: Long?,
        rememberMerchantRule: Boolean,
        fixedItemAdjustmentCents: Long? = null,
        createNewFixedItemTitle: String? = null,
        linkedRefundTxId: Long? = existing?.linkedRefundTxId,
        refundTargetYearMonth: String? = existing?.refundTargetYearMonth,
        applyFixedRuleToAll: Boolean = false,
        spreadStartYearMonth: String? = null,
        savingsGoalId: Long? = existing?.savingsGoalId,
        transferAccountId: Long? = existing?.transferAccountId,
        isManualCashDeposit: Boolean = existing?.let(CashDepositMatcher::hasManualCashDepositMarker) ?: false,
        splitSpec: TransactionSplitSpec? = null,
        linkedCostExpenseIds: List<Long>? = null // Costs of an income ("Versand"); null keeps the current ones
    ) {
        // All writes of one save (booking, split part, rule, fixed item, placeholders) land together or not at all
        repository.atomically {
            val createdAccountsForUndo = mutableListOf<AccountEntity>()
            val resolvedAccountId = ensureAccountId(accountId, createdAccountsForUndo)
            val trimmedMerchant = merchantInput.trim()
            val safeDay = dayOfMonth.coerceIn(1, DateUtils.daysInMonth(yearMonth))
            val dateKey = DateUtils.makeDateKey(yearMonth, safeDay)

            val validSplit = splitSpec?.takeIf { it.splitAmountCents in 1L until amountCents }
            val effectiveMainAmountCents = if (validSplit != null) {
                amountCents - validSplit.splitAmountCents
            } else {
                amountCents
            }

            var resolvedFixedId = fixedItemId
            var createdFixedForUndo: FixedItemEntity? = null
            var syncedPlaceholdersForUndo = emptyList<TransactionEntity>()
            val fixedSnapshotsForUndo = mutableMapOf<Long, FixedItemEntity>()

            if (!createNewFixedItemTitle.isNullOrBlank()) {
                val newFixed = FixedItemEntity(
                    title = createNewFixedItemTitle.trim(),
                    type = if (type == TransactionType.INCOME) FixedItemType.INCOME else FixedItemType.EXPENSE,
                    amountCents = effectiveMainAmountCents,
                    interval = BillingInterval.ANNUAL,
                    dayOfMonth = safeDay,
                    categoryId = categoryId,
                    accountId = resolvedAccountId,
                    isContract = false,
                    startYearMonth = minOf(yearMonth, DateUtils.currentYearMonth())
                )
                val id = repository.upsertFixedItem(newFixed)
                resolvedFixedId = id
                createdFixedForUndo = newFixed.copy(id = id)
            } else if (resolvedFixedId != null && fixedItemAdjustmentCents != null) {
                val targetFixed = repository.getFixedItemsOnce().firstOrNull { it.id == resolvedFixedId }
                if (targetFixed != null) {
                    fixedSnapshotsForUndo.putIfAbsent(targetFixed.id, targetFixed)
                    val adjustedFixed = targetFixed.copy(amountCents = fixedItemAdjustmentCents)
                    repository.upsertFixedItem(adjustedFixed)
                    // Otherwise e.g. the November auto-booking keeps the old amount after adjusting it via October
                    syncedPlaceholdersForUndo = syncAutoPlaceholders(adjustedFixed, exceptTxId = existing?.id)
                }
            }

            val preliminaryCleanName = if (trimmedMerchant.isNotBlank()) {
                trimmedMerchant
            } else {
                MerchantNameExtractor.extractCleanName(
                    rawText = rawPurpose,
                    fallbackMerchant = merchantInput
                )
            }

            // Auto-detect refund if user logged positive income matching recent expense or refund keyword
            var resolvedType = type
            var resolvedCategoryId = if (type == TransactionType.TRANSFER) null else categoryId
            var resolvedLinkedRefundTxId = linkedRefundTxId
            var retroactivelyUpdatedPayPal = emptyList<TransactionEntity>()
            if (existing == null && type == TransactionType.INCOME && !isManualCashDeposit) {
                val allTx = repository.getAllTransactionsOnce()
                val acc = repository.getAccountsOnce().firstOrNull { it.id == resolvedAccountId }
                val cats = repository.getCategoriesOnce()
                val isTrInterest = acc != null && MerchantNameExtractor.isTradeRepublicInterest(
                    sourceAccountName = acc.name,
                    merchantOrCounterparty = preliminaryCleanName,
                    rawPurpose = rawPurpose,
                    signedCents = effectiveMainAmountCents
                )
                if (isTrInterest) {
                    if (resolvedCategoryId == null) {
                        resolvedCategoryId = cats.firstOrNull { it.name.equals("Zinsen", ignoreCase = true) }?.id
                    }
                } else {
                    if (savingsGoalId == null && MerchantNameExtractor.isAutoRefundMerchant(preliminaryCleanName, "$merchantInput $rawPurpose")) {
                        val matchedExpense = allTx
                            .filter {
                                it.type == TransactionType.EXPENSE &&
                                    !it.isAutoGeneratedFixed &&
                                    it.merchantName.equals(preliminaryCleanName, ignoreCase = true) &&
                                    it.amountCents >= effectiveMainAmountCents
                            }
                            .maxByOrNull { it.dateKey }
                        resolvedType = TransactionType.REFUND
                        if (resolvedCategoryId == null) resolvedCategoryId = matchedExpense?.categoryId
                        if (resolvedLinkedRefundTxId == null) resolvedLinkedRefundTxId = matchedExpense?.id
                    } else if (acc != null && acc.name.contains("paypal", ignoreCase = true) && resolvedFixedId == null) {
                        // PayPal rule: >= 2x from the same person on PayPal -> Freizeit & Sport
                        val previousFromSameSender = allTx.filter {
                            it.accountId == resolvedAccountId &&
                                it.type == TransactionType.INCOME &&
                                it.merchantName.equals(preliminaryCleanName, ignoreCase = true)
                        }
                        if (previousFromSameSender.isNotEmpty()) {
                            val freizeitId = cats.firstOrNull { it.name.contains("freizeit", ignoreCase = true) }?.id
                            if (freizeitId != null) {
                                if (resolvedCategoryId == null) resolvedCategoryId = freizeitId
                                val uncategorizedEarlier = previousFromSameSender.filter { it.categoryId == null }
                                if (uncategorizedEarlier.isNotEmpty()) {
                                    retroactivelyUpdatedPayPal = uncategorizedEarlier
                                    uncategorizedEarlier.forEach { oldTx ->
                                        repository.upsertTransaction(oldTx.copy(categoryId = freizeitId))
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (resolvedType != TransactionType.EXPENSE && resolvedType != TransactionType.INCOME) {
                resolvedFixedId = null
            }

            var resolvedTransferAccountId: Long? = null
            val isUnchangedCounterpart = existing?.isTransferCounterpart == true &&
                existing.accountId == resolvedAccountId &&
                transferAccountId == null
            if (resolvedType == TransactionType.TRANSFER && !isUnchangedCounterpart) {
                val rawTargetId = transferAccountId
                    ?: existing?.transferAccountId
                    ?: PayPalTransferMatcher.findPayPalAccount(repository.getAccountsOnce())?.id
                val ensuredTargetId = rawTargetId?.let { ensureAccountId(it, createdAccountsForUndo) }
                resolvedTransferAccountId = ensuredTargetId?.takeIf { it != resolvedAccountId }
                if (resolvedTransferAccountId == null) resolvedType = TransactionType.EXPENSE
            }
            if (resolvedType == TransactionType.TRANSFER) {
                resolvedCategoryId = null
            }

            val accountsById = repository.getAccountsOnce().associateBy { it.id }
            val cleanName = when {
                trimmedMerchant.isNotBlank() -> trimmedMerchant
                resolvedType == TransactionType.TRANSFER -> {
                    val srcIsCash = accountsById[resolvedAccountId]?.let(CashDepositMatcher::isCashAccount) == true
                    val dstIsCash = resolvedTransferAccountId?.let { accountsById[it]?.let(CashDepositMatcher::isCashAccount) } == true
                    when {
                        dstIsCash && !srcIsCash -> "Geld abheben"
                        srcIsCash && !dstIsCash -> "Bareinzahlung"
                        else -> "Umbuchung"
                    }
                }
                else -> preliminaryCleanName
            }

            val linkedFixedEntity = resolvedFixedId?.let { fid ->
                repository.getFixedItemsOnce().firstOrNull { it.id == fid }
            }
            if (resolvedType != TransactionType.TRANSFER && resolvedCategoryId == null && linkedFixedEntity?.categoryId != null) {
                resolvedCategoryId = linkedFixedEntity.categoryId
            }

            // A monthly share stays a share when e.g. only its category changes; another amount is the real payment
            val isShare = existing != null && existing.isProratedFixedShare
            val keepsShare = isShare && effectiveMainAmountCents == existing.amountCents && resolvedFixedId == existing.fixedItemId
            val (finalAllocMode, finalSpreadCount) = resolveAllocationForFixedItem(
                fixed = linkedFixedEntity.takeIf { !keepsShare },
                requestedMode = allocationMode,
                requestedSpreadCount = spreadMonthsCount
            )
            val finalRefundTargetYm = if (
                resolvedType == TransactionType.REFUND &&
                !refundTargetYearMonth.isNullOrBlank() &&
                refundTargetYearMonth != yearMonth
            ) {
                refundTargetYearMonth
            } else null

            val isCategoryManualNow = when {
                resolvedCategoryId == null -> false
                rememberMerchantRule -> false
                existing == null -> true
                existing.categoryId != resolvedCategoryId -> true
                else -> existing.isCategoryManual
            }

            val resolvedSavingsGoalId = if (resolvedType == TransactionType.INCOME && resolvedFixedId == null) {
                savingsGoalId
            } else {
                null
            }
            val resolvedIncomeScope = when {
                resolvedFixedId != null -> IncomeAllocationScope.MONTHLY
                resolvedSavingsGoalId != null -> IncomeAllocationScope.SAVINGS_GOAL
                incomeAllocationScope == IncomeAllocationScope.SAVINGS_GOAL -> IncomeAllocationScope.MONTHLY
                else -> incomeAllocationScope
            }

            var resolvedRawPurpose = if (isShare && !keepsShare) "" else rawPurpose.ifBlank { existing?.rawPurpose.orEmpty() }
            val wasManualCashDepositBefore = existing?.let(CashDepositMatcher::hasManualCashDepositMarker) == true
            val applyCashDepositFlag = resolvedType == TransactionType.INCOME &&
                existing?.externalHash.isNullOrBlank() &&
                accountsById[resolvedAccountId]?.let(CashDepositMatcher::isCashAccount) != true
            if (applyCashDepositFlag) {
                resolvedRawPurpose = CashDepositMatcher.withManualCashDepositMarker(resolvedRawPurpose, isManualCashDeposit)
            } else if (wasManualCashDepositBefore) {
                resolvedRawPurpose = CashDepositMatcher.withManualCashDepositMarker(resolvedRawPurpose, false)
            }
            if (validSplit != null) {
                resolvedRawPurpose = CashDepositMatcher.appendSplitNote(
                    rawPurpose = resolvedRawPurpose,
                    currentBeforeSplitCents = amountCents,
                    newlySplitCents = validSplit.splitAmountCents
                )
            }

            val newlyMarkedManualCashDeposit = applyCashDepositFlag && isManualCashDeposit && !wasManualCashDepositBefore
            // Back payment of an income for several months (savings-goal incomes stay in their month)
            val isIncomeBackPay = resolvedType == TransactionType.INCOME &&
                allocationMode == ExpenseAllocationMode.CUSTOM_RANGE &&
                resolvedSavingsGoalId == null

            val txToSave = TransactionEntity(
                id = existing?.id ?: 0L,
                merchantName = cleanName,
                rawPurpose = resolvedRawPurpose,
                amountCents = effectiveMainAmountCents,
                type = resolvedType,
                yearMonth = yearMonth,
                dayOfMonth = safeDay,
                dateKey = dateKey,
                accountId = resolvedAccountId,
                categoryId = resolvedCategoryId,
                fixedItemId = resolvedFixedId,
                allocationMode = when {
                    resolvedType == TransactionType.EXPENSE -> finalAllocMode
                    isIncomeBackPay -> ExpenseAllocationMode.CUSTOM_RANGE
                    else -> ExpenseAllocationMode.SINGLE_MONTH
                },
                spreadStartYearMonth = spreadStartYearMonth
                    ?.takeIf {
                        (resolvedType == TransactionType.EXPENSE && finalAllocMode != ExpenseAllocationMode.SINGLE_MONTH) ||
                            isIncomeBackPay
                    }
                    ?: yearMonth,
                spreadMonthsCount = when {
                    resolvedType == TransactionType.EXPENSE -> finalSpreadCount
                    isIncomeBackPay -> spreadMonthsCount.coerceIn(1, 60)
                    else -> 1
                },
                incomeAllocationScope = resolvedIncomeScope,
                externalHash = existing?.externalHash?.takeUnless { isShare && !keepsShare && resolvedFixedId == existing.fixedItemId },
                linkedRefundTxId = if (resolvedType == TransactionType.REFUND) resolvedLinkedRefundTxId else null,
                refundTargetYearMonth = finalRefundTargetYm,
                isAutoGeneratedFixed = existing?.isAutoGeneratedFixed == true && (keepsShare || !isShare),
                isHidden = existing?.isHidden ?: false,
                isCategoryManual = isCategoryManualNow,
                transferAccountId = resolvedTransferAccountId,
                isTransferReviewed = if (newlyMarkedManualCashDeposit) {
                    false
                } else {
                    existing?.isTransferReviewed == true ||
                        existing?.type == TransactionType.TRANSFER ||
                        resolvedType == TransactionType.TRANSFER
                },
                savingsGoalId = resolvedSavingsGoalId,
                splitParentTxId = existing?.splitParentTxId,
                costOfIncomeTxId = existing?.costOfIncomeTxId
                    ?.takeIf { resolvedType == TransactionType.EXPENSE && resolvedFixedId == null },
                createdAt = existing?.createdAt ?: System.currentTimeMillis()
            )

            val savedId = repository.upsertTransaction(txToSave)
            var createdSplitTxId: Long? = null
            if (validSplit != null) {
                val refreshedAccountsById = repository.getAccountsOnce().associateBy { it.id }
                val allCategoriesById = repository.getCategoriesOnce().associateBy { it.id }
                val splitEntity = if (validSplit.splitType == TransactionType.TRANSFER) {
                    val otherAccId = validSplit.splitTransferTargetAccountId
                        ?.let { ensureAccountId(it, createdAccountsForUndo) }
                        ?.takeIf { it != resolvedAccountId }
                    val updatedAccs = repository.getAccountsOnce().associateBy { it.id }
                    val isIncomingMain = resolvedType == TransactionType.INCOME || resolvedType == TransactionType.REFUND
                    val splitSrcId = if (isIncomingMain && otherAccId != null) otherAccId else resolvedAccountId
                    val splitDstId = if (isIncomingMain && otherAccId != null) resolvedAccountId else otherAccId
                    val srcIsCash = updatedAccs[splitSrcId]?.let(CashDepositMatcher::isCashAccount) == true
                    val dstIsCash = splitDstId?.let { updatedAccs[it]?.let(CashDepositMatcher::isCashAccount) } == true
                    val defaultSplitTitle = when {
                        dstIsCash && !srcIsCash -> "Geld abheben"
                        srcIsCash && !dstIsCash -> "Bareinzahlung"
                        else -> "Umbuchung"
                    }
                    TransactionEntity(
                        merchantName = validSplit.splitMerchantName.trim().ifBlank { defaultSplitTitle },
                        rawPurpose = "Teilbetrag von $cleanName (${CurrencyUtils.formatEuro(amountCents)})",
                        amountCents = validSplit.splitAmountCents,
                        type = TransactionType.TRANSFER,
                        yearMonth = yearMonth,
                        dayOfMonth = safeDay,
                        dateKey = dateKey,
                        accountId = splitSrcId,
                        categoryId = null,
                        transferAccountId = splitDstId,
                        isTransferReviewed = true
                    )
                } else {
                    val splitCat = validSplit.splitCategoryId?.let { allCategoriesById[it] }
                    val splitIncomeScope = if (
                        validSplit.splitType == TransactionType.INCOME &&
                        splitCat?.isIncome == true &&
                        splitCat.budgetPeriod == BudgetPeriod.ANNUAL
                    ) {
                        IncomeAllocationScope.ANNUAL
                    } else {
                        IncomeAllocationScope.MONTHLY
                    }
                    TransactionEntity(
                        merchantName = validSplit.splitMerchantName.trim().ifBlank { cleanName },
                        rawPurpose = "Teilbetrag von $cleanName (${CurrencyUtils.formatEuro(amountCents)})",
                        amountCents = validSplit.splitAmountCents,
                        type = validSplit.splitType,
                        yearMonth = yearMonth,
                        dayOfMonth = safeDay,
                        dateKey = dateKey,
                        accountId = resolvedAccountId,
                        categoryId = validSplit.splitCategoryId,
                        incomeAllocationScope = splitIncomeScope,
                        isCategoryManual = validSplit.splitCategoryId != null
                    )
                }
                @Suppress("UNUSED_VARIABLE")
                val unusedRefreshed = refreshedAccountsById
                createdSplitTxId = repository.upsertTransaction(splitEntity.copy(splitParentTxId = savedId))
            }

            // Costs linked to the income (only a variable income keeps them)
            val costLinkChanges = when {
                resolvedType == TransactionType.INCOME && resolvedFixedId == null ->
                    linkedCostExpenseIds?.let { relinkIncomeCosts(savedId, it.toSet()) }.orEmpty()
                existing?.type == TransactionType.INCOME -> relinkIncomeCosts(savedId, emptySet())
                else -> emptyList()
            }
            val goalSnapshotsForUndo = syncSavingsGoalsForChanges(
                listOf(existing to txToSave.copy(id = savedId)) + costLinkChanges
            )
            // Still the same side of the same transfer (only amount, date or the paying account changed): the other side
            // keeps its role and follows the amount. Releasing it would create money on one account or lose it on the other.
            val keepsTransferRole = existing != null && existing.type == TransactionType.TRANSFER &&
                resolvedType == TransactionType.TRANSFER &&
                if (existing.isTransferCounterpart) {
                    existing.accountId == resolvedAccountId && resolvedTransferAccountId == null
                } else {
                    existing.transferAccountId == resolvedTransferAccountId
                }
            val releasedPartnerForUndo = if (keepsTransferRole) {
                existing?.takeIf { it.amountCents != effectiveMainAmountCents }
                    ?.let { resizeTransferPartner(it, effectiveMainAmountCents) }
            } else {
                existing
                    ?.takeIf {
                        it.type != resolvedType || it.transferAccountId != resolvedTransferAccountId ||
                            it.accountId != resolvedAccountId || it.amountCents != effectiveMainAmountCents
                    }
                    ?.let { releaseTransferPartner(it) }
            }

            val deletedAutoPlaceholders = mutableListOf<TransactionEntity>()
            val retroFixedUpdatedSnapshots = mutableListOf<TransactionEntity>()
            val retroCategoryUpdatedSnapshots = mutableListOf<TransactionEntity>()
            var prevRuleForUndo: MerchantRuleEntity? = null
            var createdRuleForUndo: MerchantRuleEntity? = null
            var updatedDayOfMonth: Int? = null
            val affectedBudgetMonths = mutableSetOf(yearMonth)
            if (finalRefundTargetYm != null) affectedBudgetMonths.add(finalRefundTargetYm)

            if (resolvedFixedId != null && !txToSave.isAutoGeneratedFixed) {
                // Remove duplicate auto-generated placeholder for this Fixposten in this month
                removeAutoPlaceholdersForFixed(
                    fixedItemId = resolvedFixedId,
                    yearMonth = yearMonth,
                    txType = resolvedType,
                    deletedAutoSnapshots = deletedAutoPlaceholders
                )

                // Permanently apply Fixposten link to all recurring bookings of this merchant if requested
                if (applyFixedRuleToAll && cleanName.isNotBlank()) {
                    val existingRules = repository.getMerchantRulesOnce()
                    val already = existingRules.firstOrNull { it.pattern.equals(cleanName, ignoreCase = true) }
                    prevRuleForUndo = already
                    val ruleCatId = resolvedCategoryId ?: linkedFixedEntity?.categoryId ?: already?.categoryId ?: 0L
                    val ruleEntity = MerchantRuleEntity(
                        id = already?.id ?: 0L,
                        pattern = already?.pattern ?: cleanName,
                        displayNameOverride = already?.displayNameOverride?.ifBlank { cleanName } ?: cleanName,
                        categoryId = ruleCatId,
                        linkedFixedItemId = resolvedFixedId
                    )
                    val savedRuleId = repository.upsertMerchantRule(ruleEntity)
                    if (already == null) createdRuleForUndo = ruleEntity.copy(id = savedRuleId)

                    val merchantKey = cleanName.trim().lowercase()
                    val matchingExisting = repository.getAllTransactionsOnce().filter { other ->
                        other.id != savedId &&
                            !other.isAutoGeneratedFixed &&
                            other.type == resolvedType &&
                            (linkedFixedEntity == null || other.fixedItemId == resolvedFixedId ||
                                CsvBankImporter.isPlausibleFixedAmount(linkedFixedEntity, other.amountCents)) &&
                            (
                                other.merchantName.trim().lowercase() == merchantKey ||
                                    CsvBankImporter.matchesMerchantRule(other.merchantName, other.rawPurpose, ruleEntity)
                                )
                    }
                    for (other in matchingExisting) {
                        val keepManualCat = other.isCategoryManual && other.categoryId != null
                        val nextCategoryId = if (keepManualCat) {
                            other.categoryId
                        } else {
                            resolvedCategoryId ?: other.categoryId ?: linkedFixedEntity?.categoryId
                        }
                        if (other.fixedItemId != resolvedFixedId || other.categoryId != nextCategoryId) {
                            retroFixedUpdatedSnapshots.add(other)
                            val (otherMode, otherCount) = resolveAllocationForFixedItem(
                                fixed = linkedFixedEntity,
                                requestedMode = other.allocationMode,
                                requestedSpreadCount = other.spreadMonthsCount
                            )
                            repository.upsertTransaction(
                                other.copy(
                                    fixedItemId = resolvedFixedId,
                                    categoryId = nextCategoryId,
                                    allocationMode = if (other.type == TransactionType.EXPENSE) otherMode else other.allocationMode,
                                    spreadMonthsCount = if (other.type == TransactionType.EXPENSE) otherCount else other.spreadMonthsCount,
                                    incomeAllocationScope = if (other.type == TransactionType.INCOME) IncomeAllocationScope.MONTHLY else other.incomeAllocationScope
                                )
                            )
                            affectedBudgetMonths.add(other.yearMonth)
                        }
                        removeAutoPlaceholdersForFixed(
                            fixedItemId = resolvedFixedId,
                            yearMonth = other.yearMonth,
                            txType = other.type,
                            deletedAutoSnapshots = deletedAutoPlaceholders
                        )
                    }
                }

                // Automatically update Fixposten's planned dayOfMonth from the chronologically latest real booking
                updatedDayOfMonth = syncFixedItemDayOfMonth(resolvedFixedId, fixedSnapshotsForUndo)
            }

            // Only update the merchant rule and retroactively sync other bookings when the user
            // explicitly opted into "Kategorie für diesen Anbieter merken" – single-booking manual
            // edits stay isolated and manually assigned bookings are never overwritten.
            val shouldUpdateMerchantRule = rememberMerchantRule &&
                resolvedCategoryId != null &&
                cleanName.isNotBlank() &&
                !MerchantNameExtractor.isGenericTechnicalLabel(cleanName)

            if (shouldUpdateMerchantRule) {
                val targetCatId = resolvedCategoryId
                val targetCat = repository.getCategoriesOnce().firstOrNull { it.id == targetCatId }
                val existingRules = repository.getMerchantRulesOnce()
                val alreadyRule = existingRules.firstOrNull { it.pattern.equals(cleanName, ignoreCase = true) }

                if (prevRuleForUndo == null && createdRuleForUndo == null) {
                    prevRuleForUndo = alreadyRule
                    val ruleEntity = MerchantRuleEntity(
                        id = alreadyRule?.id ?: 0L,
                        pattern = alreadyRule?.pattern ?: cleanName,
                        displayNameOverride = alreadyRule?.displayNameOverride?.ifBlank { cleanName } ?: cleanName,
                        categoryId = targetCatId,
                        linkedFixedItemId = alreadyRule?.linkedFixedItemId
                    )
                    val savedRuleId = repository.upsertMerchantRule(ruleEntity)
                    if (alreadyRule == null) createdRuleForUndo = ruleEntity.copy(id = savedRuleId)
                }

                val merchantKey = cleanName.trim().lowercase()
                val alreadyFixedIds = retroFixedUpdatedSnapshots.map { it.id }.toSet()
                val otherMerchantBookings = repository.getAllTransactionsOnce().filter { other ->
                    other.id != savedId &&
                        other.id !in alreadyFixedIds &&
                        !other.isAutoGeneratedFixed &&
                        !(other.isCategoryManual && other.categoryId != null) &&
                        isCompatibleTypeForCategorySync(resolvedType, other.type) &&
                        other.merchantName.trim().lowercase() == merchantKey &&
                        other.categoryId != targetCatId
                }
                for (other in otherMerchantBookings) {
                    val updatedScope = if (other.type == TransactionType.INCOME &&
                        other.fixedItemId == null &&
                        other.savingsGoalId == null &&
                        targetCat?.isIncome == true
                    ) {
                        if (targetCat.budgetPeriod == BudgetPeriod.ANNUAL) IncomeAllocationScope.ANNUAL else IncomeAllocationScope.MONTHLY
                    } else {
                        other.incomeAllocationScope
                    }
                    retroCategoryUpdatedSnapshots.add(other)
                    repository.upsertTransaction(
                        other.copy(
                            categoryId = targetCatId,
                            incomeAllocationScope = updatedScope
                        )
                    )
                    affectedBudgetMonths.add(other.yearMonth)
                }
            }

            // Refunds linked to an expense whose category changed move along with it
            val movedRefundSnapshots = mutableListOf<TransactionEntity>()
            if (existing != null && existing.type == TransactionType.EXPENSE && resolvedType == TransactionType.EXPENSE) {
                movedRefundSnapshots += moveLinkedRefundsWithExpense(existing, resolvedCategoryId)
            }
            val retroUpdated = retroFixedUpdatedSnapshots + retroCategoryUpdatedSnapshots
            if (retroUpdated.isNotEmpty()) {
                val currentById = repository.getAllTransactionsOnce().associateBy { it.id }
                retroUpdated.forEach { before ->
                    movedRefundSnapshots += moveLinkedRefundsWithExpense(before, currentById[before.id]?.categoryId)
                }
            }
            movedRefundSnapshots.forEach { affectedBudgetMonths.add(FinanceCalculator.effectiveRefundYearMonth(it)) }

            // A back payment linked to a Fixposten replaces the auto-bookings of every month it covers
            if (isIncomeBackPay && resolvedFixedId != null) {
                FinanceCalculator.incomeSpread(txToSave)?.let { spread ->
                    FinanceCalculator.spreadMonths(spread).forEach { ym ->
                        removeAutoPlaceholdersForFixed(
                            fixedItemId = resolvedFixedId,
                            yearMonth = ym,
                            txType = TransactionType.INCOME,
                            deletedAutoSnapshots = deletedAutoPlaceholders
                        )
                        affectedBudgetMonths.add(ym)
                    }
                }
            }

            // If an existing booking was unlinked from a previous Fixposten, re-sync that old Fixposten's day
            val previousFixedId = existing?.fixedItemId
            if (previousFixedId != null && previousFixedId != resolvedFixedId) {
                syncFixedItemDayOfMonth(previousFixedId, fixedSnapshotsForUndo)
            }

            val label = buildString {
                append(if (existing == null) "Buchung „$cleanName“ gespeichert" else "Buchung „$cleanName“ aktualisiert")
                if (validSplit != null) {
                    append(" · ${CurrencyUtils.formatEuro(validSplit.splitAmountCents)} abgetrennt")
                }
                if (retroCategoryUpdatedSnapshots.isNotEmpty()) {
                    append(" · ${retroCategoryUpdatedSnapshots.size} weitere Buchungen aktualisiert")
                }
                if (retroFixedUpdatedSnapshots.isNotEmpty()) {
                    append(" · ${retroFixedUpdatedSnapshots.size} weitere mit Fixposten verknüpft")
                }
                if (updatedDayOfMonth != null) {
                    append(" · Plantag auf $updatedDayOfMonth. aktualisiert")
                }
                if (movedRefundSnapshots.isNotEmpty()) {
                    append(" · Kategorie")
                    append(linkedRefundsSuffix(movedRefundSnapshots.size).replaceFirst(" und", ""))
                    append(" angepasst")
                }
            }
            pushUndo(label) {
                movedRefundSnapshots.forEach { repository.upsertTransaction(it) }
                costLinkChanges.forEach { (previous, _) -> repository.upsertTransaction(previous) }
                createdSplitTxId?.let { repository.deleteTransactionById(it) }
                if (existing == null) {
                    repository.deleteTransactionById(savedId)
                } else {
                    repository.upsertTransaction(existing)
                }
                releasedPartnerForUndo?.let { repository.upsertTransaction(it) }
                syncedPlaceholdersForUndo.forEach { repository.upsertTransaction(it) }
                retroactivelyUpdatedPayPal.forEach { repository.upsertTransaction(it) }
                retroFixedUpdatedSnapshots.forEach { repository.upsertTransaction(it) }
                retroCategoryUpdatedSnapshots.forEach { repository.upsertTransaction(it) }
                deletedAutoPlaceholders.forEach { repository.upsertTransaction(it) }
                if (prevRuleForUndo != null) {
                    repository.upsertMerchantRule(prevRuleForUndo)
                } else if (createdRuleForUndo != null) {
                    repository.deleteMerchantRule(createdRuleForUndo)
                }
                createdFixedForUndo?.let { repository.deleteFixedItem(it) }
                fixedSnapshotsForUndo.values.forEach { repository.upsertFixedItem(it) }
                goalSnapshotsForUndo.forEach { repository.upsertSavingsGoal(it) }
                createdAccountsForUndo.forEach { repository.deleteAccount(it) }
            }

            if ((resolvedType == TransactionType.INCOME && resolvedSavingsGoalId == null) ||
                validSplit?.splitType == TransactionType.INCOME
            ) {
                importCommitter.offsetCashDeposits()?.let { pushUndo(it.label, it.revert) }
            }

            affectedBudgetMonths.forEach { ym -> checkAndNotifyBudgets(ym) }
        }
    }

    private fun isCompatibleTypeForCategorySync(sourceType: String, otherType: String): Boolean =
        importCommitter.isCompatibleTypeForCategorySync(sourceType, otherType)

    fun quickConvertToRefund(
        tx: TransactionEntity,
        categoryId: Long?,
        linkedRefundTxId: Long?,
        refundTargetYearMonth: String?
    ) {
        // A refund counts as money in: an expense or transfer turned into one would flip its sign on the account
        if (tx.type != TransactionType.INCOME && tx.type != TransactionType.REFUND) {
            emitMessage("Nur Eingänge können als Rückzahlung markiert werden")
            return
        }
        launchIo {
            val normalizedTarget = refundTargetYearMonth?.takeIf { it.isNotBlank() && it != tx.yearMonth }
            val updated = tx.copy(
                type = TransactionType.REFUND,
                fixedItemId = null,
                categoryId = categoryId,
                linkedRefundTxId = linkedRefundTxId,
                refundTargetYearMonth = normalizedTarget,
                transferAccountId = null,
                savingsGoalId = null,
                incomeAllocationScope = IncomeAllocationScope.MONTHLY,
                isAutoGeneratedFixed = false
            )
            repository.upsertTransaction(updated)
            // A refund carries no costs: they count as own spending again
            val costLinkChanges = relinkIncomeCosts(tx.id, emptySet())
            val goalSnapshots = syncSavingsGoalsForChanges(listOf(tx to updated) + costLinkChanges)

            val fixedSnapshots = mutableMapOf<Long, FixedItemEntity>()
            tx.fixedItemId?.let { oldFixedId ->
                syncFixedItemDayOfMonth(oldFixedId, fixedSnapshots)
            }

            val monthSuffix = if (normalizedTarget != null) {
                " (angerechnet in ${DateUtils.formatMonthYearGerman(normalizedTarget)})"
            } else ""
            pushUndo("„${tx.merchantName}“ als Rückzahlung markiert$monthSuffix") {
                repository.upsertTransaction(tx)
                costLinkChanges.forEach { (previous, _) -> repository.upsertTransaction(previous) }
                fixedSnapshots.values.forEach { repository.upsertFixedItem(it) }
                goalSnapshots.forEach { repository.upsertSavingsGoal(it) }
            }
            checkAndNotifyBudgets(tx.yearMonth)
            if (normalizedTarget != null) {
                checkAndNotifyBudgets(normalizedTarget)
            }
        }
    }

    /** Deletes [tx] together with the parts once split off it ("Teil einer Buchung ändern / aufteilen"). */
    fun deleteTransactionWithSplitParts(tx: TransactionEntity) {
        launchIo {
            repository.getAllTransactionsOnce().filter { it.splitParentTxId == tx.id }.forEach { deleteTransactionNow(it) }
            deleteTransactionNow(tx)
        }
    }

    fun deleteTransaction(tx: TransactionEntity) {
        launchIo { deleteTransactionNow(tx) }
    }

    internal suspend fun deleteTransactionNow(tx: TransactionEntity) {
        run {
            val pointingRefunds = repository.getAllTransactionsOnce()
                .filter { it.linkedRefundTxId == tx.id }
            pointingRefunds.forEach { refund ->
                repository.upsertTransaction(refund.copy(linkedRefundTxId = null))
            }
            // Split parts stay as bookings of their own; their link would point into the void
            val splitParts = repository.getAllTransactionsOnce().filter { it.splitParentTxId == tx.id }
            splitParts.forEach { repository.upsertTransaction(it.copy(splitParentTxId = null)) }
            // Costs of a deleted income count as own spending again
            val costLinkChanges = relinkIncomeCosts(tx.id, emptySet())
            val expenseIouShares = repository.getIouSharesForExpenseOnce(tx.id)
            val settledPointingShares = repository.getIouSharesOnce()
                .filter { it.settledByTransactionId == tx.id }
            settledPointingShares.forEach { share ->
                repository.upsertIouShare(
                    share.copy(
                        isSettled = false,
                        settledByTransactionId = null,
                        settledAt = 0L
                    )
                )
            }

            val wasKeptHidden = repository.deleteTransactionByUser(tx)
            if (!wasKeptHidden && expenseIouShares.isNotEmpty()) {
                repository.deleteIouSharesForExpense(tx.id)
            }
            val goalSnapshots = syncSavingsGoalsForChanges(listOf(tx to null) + costLinkChanges)
            val releasedPartner = releaseTransferPartner(tx)

            val fixedSnapshots = mutableMapOf<Long, FixedItemEntity>()
            if (tx.fixedItemId != null && !tx.isAutoGeneratedFixed) {
                syncFixedItemDayOfMonth(tx.fixedItemId, fixedSnapshots)
            }

            val label = if (wasKeptHidden) {
                "Automatische Buchung „${tx.merchantName}“ entfernt (unter „Versteckte Buchungen“ wiederherstellbar)"
            } else {
                "Buchung „${tx.merchantName}“ gelöscht"
            }
            pushUndo(label) {
                repository.upsertTransaction(tx)
                if (!wasKeptHidden && expenseIouShares.isNotEmpty()) {
                    repository.upsertIouShares(expenseIouShares)
                }
                settledPointingShares.forEach { repository.upsertIouShare(it) }
                releasedPartner?.let { repository.upsertTransaction(it) }
                pointingRefunds.forEach { repository.upsertTransaction(it) }
                splitParts.forEach { repository.upsertTransaction(it) }
                costLinkChanges.forEach { (previous, _) -> repository.upsertTransaction(previous) }
                fixedSnapshots.values.forEach { repository.upsertFixedItem(it) }
                goalSnapshots.forEach { repository.upsertSavingsGoal(it) }
            }
        }
    }

    // --- Auslagen-Tracker (IOU Shares) ---

    fun saveIouSharesForExpense(expenseTx: TransactionEntity, inputs: List<IouShareInput>) {
        launchIo {
            val previousShares = repository.getIouSharesForExpenseOnce(expenseTx.id)
            val validInputs = inputs
                .filter { it.personName.trim().isNotBlank() && it.amountCents > 0L }
            val totalFronted = validInputs.sumOf { it.amountCents }
            if (totalFronted > expenseTx.amountCents) {
                emitMessage("Auslage übersteigt die Gesamtausgabe.")
                return@launchIo
            }
            repository.deleteIouSharesForExpense(expenseTx.id)
            val now = System.currentTimeMillis()
            val savedEntities = if (validInputs.isEmpty()) {
                emptyList()
            } else {
                val toInsert = validInputs.map { inp ->
                    IouShareEntity(
                        id = 0L,
                        expenseTransactionId = expenseTx.id,
                        personName = inp.personName.trim(),
                        amountCents = inp.amountCents,
                        isSettled = inp.isSettled,
                        settledByTransactionId = inp.settledByTransactionId,
                        settledAt = inp.settledAt,
                        createdAt = now
                    )
                }
                repository.upsertIouShares(toInsert)
                repository.getIouSharesForExpenseOnce(expenseTx.id)
            }

            val label = if (savedEntities.isEmpty()) {
                "Auslage für „${expenseTx.merchantName}“ entfernt"
            } else {
                "Auslage (${CurrencyUtils.formatEuro(totalFronted)}) für „${expenseTx.merchantName}“ gespeichert"
            }
            pushUndo(label) {
                repository.deleteIouSharesForExpense(expenseTx.id)
                if (previousShares.isNotEmpty()) {
                    repository.upsertIouShares(previousShares)
                }
            }
            checkAndNotifyBudgets(expenseTx.yearMonth)
        }
    }

    fun settleIouShareDirect(share: IouShareEntity, creditCashAccount: Boolean = false) {
        launchIo {
            val current = repository.getIouSharesOnce().firstOrNull { it.id == share.id } ?: return@launchIo
            if (current.isSettled) return@launchIo
            var previousCashAccount: AccountEntity? = null
            if (creditCashAccount) {
                val cashAcc = CashDepositMatcher.findCashAccount(repository.getAccountsOnce())
                if (cashAcc != null) {
                    previousCashAccount = cashAcc
                    repository.upsertAccount(
                        cashAcc.copy(
                            initialBalanceCents = cashAcc.initialBalanceCents + current.amountCents,
                            balanceAnchorCents = cashAcc.balanceAnchorCents?.plus(current.amountCents)
                        )
                    )
                }
            }
            val updated = current.copy(
                isSettled = true,
                settledByTransactionId = null,
                settledAt = System.currentTimeMillis()
            )
            repository.upsertIouShare(updated)
            pushUndo("Auslage von ${current.personName} (${CurrencyUtils.formatEuro(current.amountCents)}) erledigt") {
                repository.upsertIouShare(current)
                previousCashAccount?.let { repository.upsertAccount(it) }
            }
        }
    }

    fun settleIouShareWithTransaction(share: IouShareEntity, repaymentTx: TransactionEntity) {
        launchIo {
            val current = repository.getIouSharesOnce().firstOrNull { it.id == share.id } ?: return@launchIo
            if (current.isSettled) return@launchIo
            val updated = current.copy(
                isSettled = true,
                settledByTransactionId = repaymentTx.id,
                settledAt = System.currentTimeMillis()
            )
            repository.upsertIouShare(updated)
            pushUndo("Auslage von ${current.personName} mit Eingang verknüpft") {
                repository.upsertIouShare(current)
            }
        }
    }

    fun hideTransaction(tx: TransactionEntity) {
        if (tx.isHidden) return
        launchIo {
            val hiddenTx = tx.copy(isHidden = true)
            repository.upsertTransaction(hiddenTx)
            val goalSnapshots = syncSavingsGoalForTransactionChange(tx, hiddenTx)
            val releasedPartner = releaseTransferPartner(tx)

            val fixedSnapshots = mutableMapOf<Long, FixedItemEntity>()
            if (tx.fixedItemId != null && !tx.isAutoGeneratedFixed) {
                syncFixedItemDayOfMonth(tx.fixedItemId, fixedSnapshots)
            }

            pushUndo("Buchung „${tx.merchantName}“ versteckt") {
                repository.upsertTransaction(tx)
                releasedPartner?.let { repository.upsertTransaction(it) }
                fixedSnapshots.values.forEach { repository.upsertFixedItem(it) }
                goalSnapshots.forEach { repository.upsertSavingsGoal(it) }
            }
            checkAndNotifyBudgets(tx.yearMonth)
            tx.refundTargetYearMonth?.takeIf { it.isNotBlank() && it != tx.yearMonth }?.let {
                checkAndNotifyBudgets(it)
            }
        }
    }

    fun unhideTransaction(tx: TransactionEntity) {
        if (!tx.isHidden) return
        launchIo {
            val visibleTx = tx.copy(isHidden = false)
            repository.upsertTransaction(visibleTx)
            val goalSnapshots = syncSavingsGoalForTransactionChange(tx, visibleTx)

            val fixedSnapshots = mutableMapOf<Long, FixedItemEntity>()
            if (tx.fixedItemId != null && !tx.isAutoGeneratedFixed) {
                syncFixedItemDayOfMonth(tx.fixedItemId, fixedSnapshots)
            }

            pushUndo("Buchung „${tx.merchantName}“ zurückgeholt") {
                repository.upsertTransaction(tx)
                fixedSnapshots.values.forEach { repository.upsertFixedItem(it) }
                goalSnapshots.forEach { repository.upsertSavingsGoal(it) }
            }
            checkAndNotifyBudgets(tx.yearMonth)
            tx.refundTargetYearMonth?.takeIf { it.isNotBlank() && it != tx.yearMonth }?.let {
                checkAndNotifyBudgets(it)
            }
        }
    }

    /**
     * When an expense changes its category, the refunds linked to it move along – but only those that were still
     * in the expense's old category (a refund the user deliberately put elsewhere stays). Returns their old state.
     */
    internal suspend fun moveLinkedRefundsWithExpense(expenseBefore: TransactionEntity, newCategoryId: Long?): List<TransactionEntity> {
        if (expenseBefore.type != TransactionType.EXPENSE || expenseBefore.id == 0L) return emptyList()
        if (expenseBefore.categoryId == newCategoryId || newCategoryId == null) return emptyList()
        val refunds = repository.getAllTransactionsOnce().filter {
            it.type == TransactionType.REFUND &&
                it.linkedRefundTxId == expenseBefore.id &&
                it.categoryId == expenseBefore.categoryId
        }
        refunds.forEach { repository.upsertTransaction(it.copy(categoryId = newCategoryId)) }
        return refunds
    }

    private fun linkedRefundsSuffix(count: Int): String = when (count) {
        0 -> ""
        1 -> " und 1 verknüpfte Rückzahlung"
        else -> " und $count verknüpfte Rückzahlungen"
    }

    fun quickAssignTransactionCategory(tx: TransactionEntity, categoryId: Long, rememberRule: Boolean) {
        launchIo {
            val targetCat = repository.getCategoriesOnce().firstOrNull { it.id == categoryId }
            val resolvedScopeFor = { booking: TransactionEntity ->
                if (booking.type == TransactionType.INCOME &&
                    booking.fixedItemId == null &&
                    booking.savingsGoalId == null &&
                    targetCat?.isIncome == true
                ) {
                    if (targetCat.budgetPeriod == BudgetPeriod.ANNUAL) IncomeAllocationScope.ANNUAL else IncomeAllocationScope.MONTHLY
                } else {
                    booking.incomeAllocationScope
                }
            }

            val modifiedSnapshots = mutableListOf(tx)
            val affectedMonths = mutableSetOf(tx.yearMonth)
            repository.upsertTransaction(
                tx.copy(
                    categoryId = categoryId,
                    incomeAllocationScope = resolvedScopeFor(tx),
                    isCategoryManual = !rememberRule
                )
            )
            val movedRefundSnapshots = moveLinkedRefundsWithExpense(tx, categoryId).toMutableList()

            var prevRule: MerchantRuleEntity? = null
            var createdRuleId: Long? = null
            val hasRealMerchant = tx.merchantName.isNotBlank() &&
                !MerchantNameExtractor.isGenericTechnicalLabel(tx.merchantName)

            if (rememberRule && hasRealMerchant) {
                val existingRules = repository.getMerchantRulesOnce()
                val already = existingRules.firstOrNull { it.pattern.equals(tx.merchantName, ignoreCase = true) }
                prevRule = already
                val savedRuleId = repository.upsertMerchantRule(
                    MerchantRuleEntity(
                        id = already?.id ?: 0L,
                        pattern = already?.pattern ?: tx.merchantName,
                        displayNameOverride = already?.displayNameOverride?.ifBlank { tx.merchantName } ?: tx.merchantName,
                        categoryId = categoryId,
                        linkedFixedItemId = already?.linkedFixedItemId
                    )
                )
                if (already == null) createdRuleId = savedRuleId

                // Retroactively update other bookings of the same merchant, EXCEPT bookings
                // whose category was manually assigned individually by the user.
                val merchantKey = tx.merchantName.trim().lowercase()
                val otherMerchantBookings = repository.getAllTransactionsOnce().filter { other ->
                    other.id != tx.id &&
                        !other.isAutoGeneratedFixed &&
                        !(other.isCategoryManual && other.categoryId != null) &&
                        isCompatibleTypeForCategorySync(tx.type, other.type) &&
                        other.merchantName.trim().lowercase() == merchantKey &&
                        other.categoryId != categoryId
                }
                for (other in otherMerchantBookings) {
                    modifiedSnapshots.add(other)
                    affectedMonths.add(other.yearMonth)
                    repository.upsertTransaction(
                        other.copy(
                            categoryId = categoryId,
                            incomeAllocationScope = resolvedScopeFor(other)
                        )
                    )
                    movedRefundSnapshots += moveLinkedRefundsWithExpense(other, categoryId)
                }
            }
            movedRefundSnapshots.forEach { affectedMonths.add(FinanceCalculator.effectiveRefundYearMonth(it)) }

            val catName = targetCat?.name ?: "Kategorie"
            val label = if (modifiedSnapshots.size > 1) {
                "${modifiedSnapshots.size} Buchungen von „${tx.merchantName}“ → $catName"
            } else {
                "„${tx.merchantName}“ → $catName"
            } + linkedRefundsSuffix(movedRefundSnapshots.size)
            pushUndo(label) {
                modifiedSnapshots.forEach { repository.upsertTransaction(it) }
                movedRefundSnapshots.forEach { repository.upsertTransaction(it) }
                if (prevRule != null) {
                    repository.upsertMerchantRule(prevRule)
                } else if (createdRuleId != null) {
                    repository.deleteMerchantRule(
                        MerchantRuleEntity(
                            id = createdRuleId,
                            pattern = tx.merchantName,
                            displayNameOverride = tx.merchantName,
                            categoryId = categoryId
                        )
                    )
                }
            }
            affectedMonths.forEach { ym -> checkAndNotifyBudgets(ym) }
        }
    }

    // --- Budgets, Partial Free-Year-Money Allocation, Monthly Savings, Savings Goals ---

    fun saveBudget(
        existing: BudgetEntity?,
        name: String,
        categoryId: Long?,
        limitCents: Long,
        period: String,
        iconKey: String,
        colorHex: String
    ) {
        launchIo {
            val trimmedName = name.trim()
            if (trimmedName.isBlank()) return@launchIo
            val normalizedPeriod = if (period == BudgetPeriod.ANNUAL) BudgetPeriod.ANNUAL else BudgetPeriod.MONTHLY
            val allCategories = repository.getCategoriesOnce()

            var createdCategory: CategoryEntity? = null
            val resolvedCategoryId: Long = if (categoryId != null) {
                categoryId
            } else {
                val existingByName = allCategories.firstOrNull {
                    !it.isIncome && it.name.trim().equals(trimmedName, ignoreCase = true)
                }
                if (existingByName != null) {
                    existingByName.id
                } else {
                    val nextOrder = allCategories
                        .filter { !it.isIncome }
                        .maxOfOrNull { it.sortOrder }
                        ?.plus(1) ?: 0
                    val newCat = CategoryEntity(
                        id = 0L,
                        name = trimmedName,
                        iconKey = iconKey,
                        colorHex = colorHex,
                        isIncome = false,
                        budgetPeriod = normalizedPeriod,
                        sortOrder = nextOrder
                    )
                    val newCatId = repository.upsertCategory(newCat)
                    createdCategory = newCat.copy(id = newCatId)
                    newCatId
                }
            }

            // Two budgets of the same period on the same category would count every booking twice
            // (Overview "Budgets" segment, overdrawn total). A new one therefore updates the existing budget.
            val allBudgets = repository.getBudgetsOnce()
            val conflicting = allBudgets.firstOrNull {
                it.id != existing?.id && it.categoryId == resolvedCategoryId && it.period == normalizedPeriod
            }
            if (existing != null && conflicting != null) {
                emitMessage("Für diese Kategorie gibt es bereits das Budget „${conflicting.name}“ – bitte dort anpassen.")
                return@launchIo
            }
            val baseBudget = existing ?: conflicting
            val entity = BudgetEntity(
                id = baseBudget?.id ?: 0L,
                name = trimmedName,
                categoryId = resolvedCategoryId,
                limitCents = limitCents.coerceAtLeast(100L),
                period = normalizedPeriod,
                iconKey = iconKey,
                colorHex = colorHex
            )
            val savedId = repository.upsertBudget(entity)

            // Keep linked category's budgetPeriod consistent with the budget period
            val linkedCat = if (createdCategory != null) {
                createdCategory
            } else {
                repository.getCategoriesOnce().firstOrNull { it.id == resolvedCategoryId }
            }
            var previousCategorySnapshot: CategoryEntity? = null
            if (createdCategory == null && linkedCat != null && linkedCat.budgetPeriod != normalizedPeriod) {
                previousCategorySnapshot = linkedCat
                repository.upsertCategory(linkedCat.copy(budgetPeriod = normalizedPeriod))
            }

            val periodLabel = if (normalizedPeriod == BudgetPeriod.ANNUAL) "Jahresbudget" else "Monatsbudget"
            val label = buildString {
                append(
                    when {
                        existing != null -> "Budget „${entity.name}“ geändert"
                        baseBudget != null -> "Bestehendes Budget „${baseBudget.name}“ aktualisiert"
                        createdCategory != null -> "Budget & Kategorie „${entity.name}“ erstellt"
                        else -> "Budget „${entity.name}“ erstellt"
                    }
                )
                if (previousCategorySnapshot != null) {
                    append(" · Kategorie auf $periodLabel umgestellt")
                }
            }
            pushUndo(label) {
                if (baseBudget == null) repository.deleteBudget(entity.copy(id = savedId))
                else repository.upsertBudget(baseBudget)
                previousCategorySnapshot?.let { repository.upsertCategory(it) }
                createdCategory?.let { repository.deleteCategory(it) }
            }
        }
    }

    /**
     * Atomically lowers [reduceBudget] to [newReduceLimitCents] and raises/creates the target budget at
     * [newIncreaseLimitCents] while strictly preserving existing budget names, icons, and colors.
     */
    fun saveBudgetReallocation(
        reduceBudget: BudgetEntity,
        newReduceLimitCents: Long,
        increaseCategoryId: Long,
        newIncreaseLimitCents: Long,
        period: String
    ) {
        launchIo {
            val allBudgets = repository.getBudgetsOnce()
            val currentReduce = allBudgets.firstOrNull { it.id == reduceBudget.id } ?: return@launchIo
            if (currentReduce.categoryId == increaseCategoryId && currentReduce.period == period) return@launchIo

            val existingTarget = allBudgets.firstOrNull {
                it.categoryId == increaseCategoryId && it.period == period
            }
            val categories = repository.getCategoriesOnce()
            val targetCat = categories.firstOrNull { it.id == increaseCategoryId }

            val updatedReduce = currentReduce.copy(limitCents = newReduceLimitCents.coerceAtLeast(100L))
            val targetEntity = BudgetEntity(
                id = existingTarget?.id ?: 0L,
                name = existingTarget?.name ?: targetCat?.name ?: "Budget",
                categoryId = increaseCategoryId,
                limitCents = newIncreaseLimitCents.coerceAtLeast(100L),
                period = period,
                iconKey = existingTarget?.iconKey ?: targetCat?.iconKey ?: "pie_chart",
                colorHex = existingTarget?.colorHex ?: targetCat?.colorHex ?: "#857AF5"
            )

            repository.upsertBudget(updatedReduce)
            val savedTargetId = repository.upsertBudget(targetEntity)

            var previousCatSnapshot: CategoryEntity? = null
            if (targetCat != null && targetCat.budgetPeriod != period) {
                previousCatSnapshot = targetCat
                repository.upsertCategory(targetCat.copy(budgetPeriod = period))
            }

            pushUndo("Umschichtung: „${updatedReduce.name}“ gesenkt & „${targetEntity.name}“ erhöht") {
                repository.upsertBudget(currentReduce)
                if (existingTarget == null) {
                    repository.deleteBudget(targetEntity.copy(id = savedTargetId))
                } else {
                    repository.upsertBudget(existingTarget)
                }
                previousCatSnapshot?.let { repository.upsertCategory(it) }
            }
        }
    }

    fun deleteBudget(budget: BudgetEntity) {
        launchIo {
            // Allocations of a deleted budget would otherwise keep reducing "Freies Geld dieses Jahr" invisibly
            val linkedAllocations = repository.getBudgetAllocationsOnce().filter { it.budgetId == budget.id }
            linkedAllocations.forEach { repository.deleteBudgetAllocation(it) }
            repository.deleteBudget(budget)
            pushUndo("Budget „${budget.name}“ gelöscht") {
                repository.upsertBudget(budget)
                linkedAllocations.forEach { repository.upsertBudgetAllocation(it) }
            }
        }
    }

    fun allocateFreeYearMoneyToBudget(budget: BudgetEntity, partAmountCents: Long, note: String = "") {
        if (partAmountCents <= 0L) return
        launchIo {
            val ym = uiState.value.selectedYearMonth
            val year = DateUtils.yearOf(ym)
            val allocation = BudgetAllocationEntity(
                year = year,
                targetYearMonth = if (budget.period == BudgetPeriod.MONTHLY) ym else "",
                budgetId = budget.id,
                amountCents = partAmountCents,
                note = note.trim()
            )
            val id = repository.upsertBudgetAllocation(allocation)
            pushUndo("${CurrencyUtils.formatEuro(partAmountCents)} auf „${budget.name}“ umgelegt") {
                repository.deleteBudgetAllocation(allocation.copy(id = id))
            }
        }
    }

    fun removeBudgetAllocation(allocation: BudgetAllocationEntity) {
        launchIo {
            val budgetName = repository.getBudgetsOnce().firstOrNull { it.id == allocation.budgetId }?.name ?: "Budget"
            repository.deleteBudgetAllocation(allocation)
            pushUndo("Umlage (${CurrencyUtils.formatEuro(allocation.amountCents)}) von „$budgetName“ entfernt") {
                repository.upsertBudgetAllocation(allocation)
            }
        }
    }

    fun saveMonthlySavingsDecision(yearMonth: String, savedCents: Long, targetGoalId: Long? = null) {
        launchIo {
            val prev = repository.getMonthlySavingsOnce().firstOrNull { it.yearMonth == yearMonth }
            val safeCents = savedCents.coerceAtLeast(0L)
            if (safeCents == 0L) {
                repository.deleteMonthlySavings(yearMonth)
            } else {
                val newEntry = MonthlySavingsEntity(
                    yearMonth = yearMonth,
                    savedCents = safeCents,
                    targetGoalId = targetGoalId
                )
                repository.upsertMonthlySavings(newEntry)
            }

            // Book the change onto the savings goal(s). If the target goal changed, the previously credited
            // amount is removed from the old goal and the full new amount is credited to the new goal.
            val prevGoalId = prev?.targetGoalId
            val prevSaved = prev?.savedCents ?: 0L
            val goalDeltas = mutableMapOf<Long, Long>()
            if (prevGoalId != null) goalDeltas[prevGoalId] = (goalDeltas[prevGoalId] ?: 0L) - prevSaved
            if (targetGoalId != null && safeCents > 0L) {
                goalDeltas[targetGoalId] = (goalDeltas[targetGoalId] ?: 0L) + safeCents
            }
            val goalSnapshots = mutableListOf<SavingsGoalEntity>()
            val allGoals = repository.getSavingsGoalsOnce()
            for ((goalId, delta) in goalDeltas) {
                if (delta == 0L) continue
                val goal = allGoals.firstOrNull { it.id == goalId } ?: continue
                goalSnapshots.add(goal)
                repository.upsertSavingsGoal(
                    goal.copy(currentCents = (goal.currentCents + delta).coerceAtLeast(0L))
                )
            }

            val undoLabel = if (safeCents == 0L) {
                "Ersparnis für ${DateUtils.formatMonthYearGerman(yearMonth)} zurückgesetzt"
            } else {
                "Ersparnis (${CurrencyUtils.formatEuro(safeCents)}) für ${DateUtils.formatMonthYearGerman(yearMonth)} gespeichert"
            }
            pushUndo(undoLabel) {
                if (prev == null) repository.deleteMonthlySavings(yearMonth)
                else repository.upsertMonthlySavings(prev)
                goalSnapshots.forEach { repository.upsertSavingsGoal(it) }
            }
        }
    }

    fun saveSavingsGoal(existing: SavingsGoalEntity?, name: String, targetCents: Long, currentCents: Long, iconKey: String, colorHex: String) {
        launchIo {
            val entity = SavingsGoalEntity(
                id = existing?.id ?: 0L,
                name = name.trim(),
                targetCents = targetCents.coerceAtLeast(100L),
                currentCents = currentCents.coerceAtLeast(0L),
                iconKey = iconKey,
                colorHex = colorHex
            )
            val id = repository.upsertSavingsGoal(entity)
            pushUndo(if (existing == null) "Sparziel „${entity.name}“ angelegt" else "Sparziel aktualisiert") {
                if (existing == null) repository.deleteSavingsGoal(entity.copy(id = id))
                else repository.upsertSavingsGoal(existing)
            }
        }
    }

    fun deleteSavingsGoal(goal: SavingsGoalEntity) {
        launchIo {
            val linkedTxs = repository.getAllTransactionsOnce().filter { it.savingsGoalId == goal.id }
            val linkedMonthlySavings = repository.getMonthlySavingsOnce().filter { it.targetGoalId == goal.id }
            val catMap = repository.getCategoriesOnce().associateBy { it.id }
            linkedTxs.forEach { tx ->
                val fallbackScope = if (catMap[tx.categoryId]?.budgetPeriod == BudgetPeriod.ANNUAL) {
                    IncomeAllocationScope.ANNUAL
                } else {
                    IncomeAllocationScope.MONTHLY
                }
                repository.upsertTransaction(
                    tx.copy(
                        savingsGoalId = null,
                        incomeAllocationScope = if (tx.incomeAllocationScope == IncomeAllocationScope.SAVINGS_GOAL) {
                            fallbackScope
                        } else {
                            tx.incomeAllocationScope
                        }
                    )
                )
            }
            linkedMonthlySavings.forEach { ms ->
                repository.upsertMonthlySavings(ms.copy(targetGoalId = null))
            }
            repository.deleteSavingsGoal(goal)
            pushUndo("Sparziel „${goal.name}“ gelöscht") {
                repository.upsertSavingsGoal(goal)
                linkedTxs.forEach { repository.upsertTransaction(it) }
                linkedMonthlySavings.forEach { repository.upsertMonthlySavings(it) }
            }
        }
    }

    // --- Fixed Items (Income & Expense / Contracts) ---

    fun saveFixedItem(
        existing: FixedItemEntity?,
        title: String,
        type: String,
        amountCents: Long,
        interval: String,
        dayOfMonth: Int,
        categoryId: Long?,
        accountId: Long?,
        isContract: Boolean,
        providerName: String,
        cancellationNoticeDays: Int,
        cancellationNoticeMonths: Int = 0,
        contractEndDate: String,
        startYearMonthInput: String = "",
        tariffDetails: String = existing?.tariffDetails.orEmpty(),
        switchDisadvantages: String = existing?.switchDisadvantages.orEmpty(),
        isBestTariff: Boolean = existing?.let { IndividualTariff.isConfirmedBest(it) } ?: false
    ) {
        launchIo {
            // "Gültig ab": blank = no restriction (the dialog pre-fills new items with the current month)
            val resolvedStartYm = when {
                startYearMonthInput.isBlank() -> ""
                else -> DateUtils.parseFlexibleYearMonth(startYearMonthInput)
                    ?: existing?.startYearMonth
                    ?: DateUtils.currentYearMonth()
            }
            val entity = FixedItemEntity(
                startYearMonth = resolvedStartYm,
                id = existing?.id ?: 0L,
                title = title.trim(),
                type = type,
                amountCents = amountCents.coerceAtLeast(1L),
                interval = interval,
                dayOfMonth = dayOfMonth.coerceIn(1, 31),
                categoryId = categoryId,
                accountId = accountId,
                isContract = isContract,
                providerName = providerName.trim(),
                cancellationNoticeDays = cancellationNoticeDays.coerceAtLeast(0),
                cancellationNoticeMonths = cancellationNoticeMonths.coerceIn(0, 36),
                contractEndDate = contractEndDate.trim(),
                isCancelled = if (existing != null && isContract && existing.contractEndDate.trim() == contractEndDate.trim()) {
                    existing.isCancelled
                } else {
                    false
                },
                isActive = true,
                tariffDetails = tariffDetails.trim(),
                switchDisadvantages = switchDisadvantages.trim(),
                bestTariffConfirmedAt = when {
                    !isBestTariff -> 0L
                    existing != null && IndividualTariff.isConfirmedBest(existing) -> existing.bestTariffConfirmedAt
                    else -> System.currentTimeMillis()
                }
            )
            val savedId = repository.upsertFixedItem(entity)
            if (isBestTariff) clearTariffHints(entity.copy(id = savedId))

            val updatedPlaceholderSnapshots = mutableListOf<TransactionEntity>()
            val deletedPlaceholderSnapshots = mutableListOf<TransactionEntity>()
            if (existing != null) {
                // Auto-bookings outside the (new) validity window – before "Gültig ab" or after "Laufzeit bis" – are removed
                repository.getAllTransactionsOnce()
                    .filter {
                        it.isAutoGeneratedFixed && it.fixedItemId == existing.id &&
                            !FinanceCalculator.isFixedItemActiveInMonth(entity, it.yearMonth)
                    }
                    .forEach { placeholder ->
                        deletedPlaceholderSnapshots.add(placeholder)
                        repository.deleteTransaction(placeholder)
                    }
                updatedPlaceholderSnapshots.addAll(syncAutoPlaceholders(entity))
            }

            val newlyLinked = if (existing == null) linkExistingBookings(entity.copy(id = savedId)) else emptyList()
            repository.ensureAutoFixedTransactionsForMonth(uiState.value.selectedYearMonth)
            pushUndo(if (existing == null) "Fixposten „${entity.title}“ erstellt${linkedSuffix(newlyLinked.size)}" else "Fixposten „${entity.title}“ geändert") {
                if (existing == null) {
                    newlyLinked.forEach { repository.upsertTransaction(it) }
                    repository.deleteFixedItemWithAutoPlaceholders(entity.copy(id = savedId))
                } else {
                    repository.upsertFixedItem(existing)
                    updatedPlaceholderSnapshots.forEach { repository.upsertTransaction(it) }
                    deletedPlaceholderSnapshots.forEach { repository.upsertTransaction(it) }
                }
            }
        }
    }

    /** "Mein Tarif ist besser": keeps the contract out of the tariff check for a year and remembers why. */
    fun confirmBestTariff(fixedItemId: Long, reason: String) {
        launchIo {
            val item = repository.getFixedItemsOnce().firstOrNull { it.id == fixedItemId } ?: return@launchIo
            val reasonText = reason.trim()
            val updated = item.copy(
                switchDisadvantages = listOf(item.switchDisadvantages.trim(), reasonText)
                    .filter { it.isNotBlank() }
                    .distinct()
                    .joinToString("\n"),
                bestTariffConfirmedAt = System.currentTimeMillis()
            )
            repository.upsertFixedItem(updated)
            clearTariffHints(updated)
            pushUndo("„${item.title}“ als günstigster Tarif gemerkt") { repository.upsertFixedItem(item) }
        }
    }

    /** Marks a contract as already cancelled so Kündigungswecker stops warning for this term. */
    fun markContractCancelled(fixedItemId: Long) {
        launchIo {
            val item = repository.getFixedItemsOnce().firstOrNull { it.id == fixedItemId } ?: return@launchIo
            if (item.isCancelled) return@launchIo
            val updated = item.copy(isCancelled = true)
            repository.upsertFixedItem(updated)
            preferences.clearContractDeadlineKeysFor(fixedItemId)
            pushUndo("„${item.title}“ als gekündigt markiert") {
                repository.upsertFixedItem(item)
            }
        }
    }

    /** Advances a contract's end date to the next cycle when the user decides to keep/renew it. */
    fun extendContractNextCycle(fixedItemId: Long) {
        launchIo {
            val item = repository.getFixedItemsOnce().firstOrNull { it.id == fixedItemId } ?: return@launchIo
            val nextEndDate = ContractDeadlines.advanceContractEndDate(item, _todayDateKey.value)
            val updated = item.copy(contractEndDate = nextEndDate, isCancelled = false)
            repository.upsertFixedItem(updated)
            preferences.clearContractDeadlineKeysFor(fixedItemId)
            repository.ensureAutoFixedTransactionsForMonth(uiState.value.selectedYearMonth)
            pushUndo("„${item.title}“ behalten · Laufzeit bis $nextEndDate") {
                repository.upsertFixedItem(item)
            }
        }
    }

    /** Removes saving hints that don't apply to the individual tariff of [item]. */
    private suspend fun clearTariffHints(item: FixedItemEntity) {
        repository.dismissTariffAlertsOf(item.id)
        repository.getInsuranceChecksOnce()
            .filter { it.linkedFixedItemId == item.id }
            .forEach {
                repository.upsertInsuranceCheck(it.copy(aiSavingsHintCents = 0L, aiAssessment = "", status = InsuranceStatus.COVERED))
            }
    }

    private fun keepAssessment(item: FixedItemEntity): String =
        "Behalten: Dein individueller Tarif ist günstiger als ein Wechsel." +
            (if (item.switchDisadvantages.isBlank()) "" else " ${item.switchDisadvantages.trim().replace("\n", " ")}")

    fun deleteFixedItem(item: FixedItemEntity) {
        launchIo {
            val allTx = repository.getAllTransactionsOnce()
            val autoPlaceholders = allTx.filter { it.isAutoGeneratedFixed && it.fixedItemId == item.id }
            val realLinkedTxs = allTx.filter { !it.isAutoGeneratedFixed && it.fixedItemId == item.id }
            val linkedRules = repository.getMerchantRulesOnce().filter { it.linkedFixedItemId == item.id }

            autoPlaceholders.forEach { repository.deleteTransaction(it) }
            realLinkedTxs.forEach { repository.upsertTransaction(it.copy(fixedItemId = null)) }
            linkedRules.forEach { repository.upsertMerchantRule(it.copy(linkedFixedItemId = null)) }
            repository.deleteFixedItem(item)

            pushUndo("Fixposten „${item.title}“ gelöscht") {
                repository.upsertFixedItem(item)
                autoPlaceholders.forEach { repository.upsertTransaction(it) }
                realLinkedTxs.forEach { repository.upsertTransaction(it) }
                linkedRules.forEach { repository.upsertMerchantRule(it) }
            }
        }
    }

    // --- Categories, Accounts, Merchant Rules, Insurance & Life Profile ---

    fun saveCategory(
        existing: CategoryEntity?,
        name: String,
        iconKey: String,
        colorHex: String,
        isIncome: Boolean,
        budgetPeriod: String = existing?.budgetPeriod ?: BudgetPeriod.MONTHLY,
        onSaved: ((Long) -> Unit)? = null
    ) {
        launchIo {
            val normalizedPeriod = if (budgetPeriod == BudgetPeriod.ANNUAL) BudgetPeriod.ANNUAL else BudgetPeriod.MONTHLY
            val allExisting = repository.getCategoriesOnce()
            val resolvedSortOrder = if (existing != null && existing.isIncome == isIncome) {
                existing.sortOrder
            } else {
                allExisting.filter { it.isIncome == isIncome }.maxOfOrNull { it.sortOrder }?.plus(1) ?: 0
            }
            val entity = CategoryEntity(
                id = existing?.id ?: 0L,
                name = name.trim(),
                iconKey = iconKey,
                colorHex = colorHex,
                isIncome = isIncome,
                isDefault = existing?.isDefault ?: false,
                budgetPeriod = normalizedPeriod,
                sortOrder = resolvedSortOrder
            )
            val id = repository.upsertCategory(entity)

            val previousBudgets = mutableListOf<BudgetEntity>()
            val previousAllocations = mutableListOf<BudgetAllocationEntity>()
            val previousIncomeTxs = mutableListOf<TransactionEntity>()

            if (existing != null) {
                val linkedBudgets = repository.getBudgetsOnce().filter { it.categoryId == existing.id }
                if (existing.budgetPeriod != normalizedPeriod) {
                    // 1. Automatically switch existing budgets of this category to the new period (merging safely if >1 existed)
                    if (linkedBudgets.isNotEmpty()) {
                        previousBudgets.addAll(linkedBudgets)
                        val primary = linkedBudgets.first()
                        val extras = linkedBudgets.drop(1)
                        val mergedLimit = linkedBudgets.sumOf { it.limitCents }
                        val updatedName = if (primary.name.equals(existing.name, ignoreCase = true)) entity.name else primary.name
                        repository.upsertBudget(
                            primary.copy(
                                name = updatedName,
                                iconKey = entity.iconKey,
                                colorHex = entity.colorHex,
                                period = normalizedPeriod,
                                limitCents = mergedLimit
                            )
                        )
                        if (extras.isNotEmpty()) {
                            val extraIds = extras.map { it.id }.toSet()
                            val affectedAllocs = repository.getBudgetAllocationsOnce().filter { it.budgetId in extraIds }
                            previousAllocations.addAll(affectedAllocs)
                            affectedAllocs.forEach { alloc ->
                                repository.upsertBudgetAllocation(alloc.copy(budgetId = primary.id))
                            }
                            extras.forEach { repository.deleteBudget(it) }
                        }
                    }
                } else if (linkedBudgets.isNotEmpty() &&
                    (existing.name != entity.name || existing.iconKey != entity.iconKey || existing.colorHex != entity.colorHex)
                ) {
                    // Keep linked budget visual metadata and matching names in sync with the edited category
                    for (b in linkedBudgets) {
                        val updatedName = if (b.name.equals(existing.name, ignoreCase = true)) entity.name else b.name
                        if (b.name != updatedName || b.iconKey != entity.iconKey || b.colorHex != entity.colorHex) {
                            previousBudgets.add(b)
                            repository.upsertBudget(
                                b.copy(
                                    name = updatedName,
                                    iconKey = entity.iconKey,
                                    colorHex = entity.colorHex
                                )
                            )
                        }
                    }
                }

                // 2. Sync existing variable income transactions in this category whenever period or income flag changes
                if ((existing.budgetPeriod != normalizedPeriod || existing.isIncome != isIncome) && (isIncome || existing.isIncome)) {
                    val targetScope = if (isIncome && normalizedPeriod == BudgetPeriod.ANNUAL) {
                        IncomeAllocationScope.ANNUAL
                    } else {
                        IncomeAllocationScope.MONTHLY
                    }
                    val matchingIncomeTxs = repository.getAllTransactionsOnce().filter { tx ->
                        tx.categoryId == existing.id &&
                            tx.type == TransactionType.INCOME &&
                            tx.fixedItemId == null &&
                            tx.savingsGoalId == null &&
                            tx.incomeAllocationScope != targetScope
                    }
                    matchingIncomeTxs.forEach { tx ->
                        previousIncomeTxs.add(tx)
                        repository.upsertTransaction(tx.copy(incomeAllocationScope = targetScope))
                    }
                }
            }

            if (onSaved != null) {
                withContext(Dispatchers.Main) {
                    onSaved(id)
                }
            }

            val periodLabel = if (normalizedPeriod == BudgetPeriod.ANNUAL) "Jahresbudget" else "Monatsbudget"
            val label = buildString {
                if (existing == null) {
                    append("Kategorie „${entity.name}“ ($periodLabel) erstellt")
                } else if (existing.budgetPeriod != normalizedPeriod) {
                    append("„${entity.name}“ auf $periodLabel umgestellt")
                    if (previousBudgets.isNotEmpty()) {
                        append(" · ${previousBudgets.size} Budget${if (previousBudgets.size == 1) "" else "s"} angepasst")
                    }
                    if (previousIncomeTxs.isNotEmpty()) {
                        append(" · ${previousIncomeTxs.size} Einnahme${if (previousIncomeTxs.size == 1) "" else "n"} angepasst")
                    }
                } else {
                    append("Kategorie „${entity.name}“ aktualisiert")
                    if (previousBudgets.isNotEmpty()) {
                        append(" · ${previousBudgets.size} Budget${if (previousBudgets.size == 1) "" else "s"} synchronisiert")
                    }
                    if (previousIncomeTxs.isNotEmpty()) {
                        append(" · ${previousIncomeTxs.size} Buchung${if (previousIncomeTxs.size == 1) "" else "en"} angepasst")
                    }
                }
            }

            pushUndo(label) {
                if (existing == null) {
                    repository.deleteCategory(entity.copy(id = id))
                } else {
                    repository.upsertCategory(existing)
                    previousBudgets.forEach { repository.upsertBudget(it) }
                    previousAllocations.forEach { repository.upsertBudgetAllocation(it) }
                    previousIncomeTxs.forEach { repository.upsertTransaction(it) }
                }
            }
        }
    }

    fun moveCategoryOrder(category: CategoryEntity, direction: Int) {
        if (direction == 0) return
        launchIo {
            val sameGroup = repository.getCategoriesOnce()
                .filter { it.isIncome == category.isIncome }
                .sortedWith(compareBy<CategoryEntity> { it.sortOrder }.thenBy { it.name.lowercase() })
            val currentIdx = sameGroup.indexOfFirst { it.id == category.id }
            if (currentIdx == -1) return@launchIo
            val targetIdx = (currentIdx + direction).coerceIn(0, sameGroup.lastIndex)
            if (targetIdx == currentIdx) return@launchIo

            val snapshot = sameGroup
            val reordered = sameGroup.toMutableList()
            val moved = reordered.removeAt(currentIdx)
            reordered.add(targetIdx, moved)
            val normalized = reordered.mapIndexed { idx, cat -> cat.copy(sortOrder = idx) }
            repository.upsertCategories(normalized)

            pushUndo("Reihenfolge von „${category.name}“ geändert") {
                repository.upsertCategories(snapshot)
            }
        }
    }

    fun sortCategoriesByUsage() {
        launchIo {
            val currentCategories = repository.getCategoriesOnce()
            if (currentCategories.size <= 1) return@launchIo
            val transactions = repository.getAllTransactionsOnce()
            val sorted = FinanceCalculator.sortCategoriesByUsage(currentCategories, transactions)
            if (sorted == currentCategories) {
                emitMessage("Kategorien sind bereits nach Häufigkeit sortiert.")
                return@launchIo
            }
            repository.upsertCategories(sorted)
            pushUndo("Kategorien nach Häufigkeit sortiert") {
                repository.upsertCategories(currentCategories)
            }
        }
    }

    fun deleteCategoryAndReassign(category: CategoryEntity, targetCategoryId: Long) {
        launchIo {
            val allCategories = repository.getCategoriesOnce()
            if (allCategories.size <= 1) {
                emitMessage("Die letzte Kategorie kann nicht gelöscht werden.")
                return@launchIo
            }
            val targetCategory = allCategories.firstOrNull { it.id == targetCategoryId && it.id != category.id }
            if (targetCategory == null) {
                emitMessage("Bitte wähle eine gültige Ziel-Kategorie aus.")
                return@launchIo
            }

            // Capture complete Undo snapshot before atomic migration!
            val affectedTxs = repository.getAllTransactionsOnce().filter { it.categoryId == category.id }
            val affectedFixed = repository.getFixedItemsOnce().filter { it.categoryId == category.id }
            val affectedRules = repository.getMerchantRulesOnce().filter { it.categoryId == category.id }
            val allBudgetsBefore = repository.getBudgetsOnce()
            val affectedBudgets = allBudgetsBefore.filter { it.categoryId == category.id || it.categoryId == targetCategoryId }
            val affectedBudgetIds = affectedBudgets.map { it.id }.toSet()
            val affectedAllocations = repository.getBudgetAllocationsOnce().filter { it.budgetId in affectedBudgetIds }

            repository.deleteCategoryAndReassign(category, targetCategoryId)

            val label = buildString {
                append("„${category.name}“ gelöscht")
                if (affectedTxs.isNotEmpty()) {
                    append(" · ${affectedTxs.size} Buchungen → „${targetCategory.name}“")
                } else {
                    append(" → „${targetCategory.name}“")
                }
            }
            pushUndo(label) {
                repository.upsertCategory(category)
                affectedTxs.forEach { repository.upsertTransaction(it) }
                affectedFixed.forEach { repository.upsertFixedItem(it) }
                affectedRules.forEach { repository.upsertMerchantRule(it) }
                affectedBudgets.forEach { repository.upsertBudget(it) }
                affectedAllocations.forEach { repository.upsertBudgetAllocation(it) }
            }
        }
    }

    fun saveAccount(
        existing: AccountEntity?,
        name: String,
        accountType: String,
        targetCurrentBalanceCents: Long?,
        iconKey: String,
        colorHex: String,
        /**
         * The typed balance of a new account is its real balance of today (setup wizard): Fixposten placeholders due
         * up to today, e.g. salary and rent on the 1st, are already part of it and don't shift it again.
         */
        anchorNewBalance: Boolean = false
    ) {
        launchIo {
            val base = existing ?: AccountEntity(
                name = name.trim(),
                initialBalanceCents = targetCurrentBalanceCents ?: 0L,
                sortOrder = uiState.value.accounts.size
            )
            // A typed balance of an existing account becomes its real balance from now on: later bookings are added
            // to it, older ones imported afterwards no longer shift it.
            val anchored = if (targetCurrentBalanceCents != null && (existing != null || anchorNewBalance)) {
                base.copy(
                    balanceAnchorCents = targetCurrentBalanceCents,
                    balanceAnchorDateKey = _todayDateKey.value,
                    balanceAnchorMillis = System.currentTimeMillis(),
                    balanceAnchorSource = BalanceAnchorSource.MANUAL
                )
            } else {
                base
            }
            val entity = anchored.copy(
                name = name.trim(),
                accountType = accountType,
                iconKey = iconKey,
                colorHex = colorHex
            )
            val id = repository.upsertAccount(entity)
            pushUndo(if (existing == null) "Konto „${entity.name}“ erstellt" else "Konto „${entity.name}“ geändert") {
                if (existing == null) repository.deleteAccount(entity.copy(id = id))
                else repository.upsertAccount(existing)
            }
        }
    }

    /**
     * Deletes an account. If it still has bookings, they must be moved to [moveBookingsToAccountId]
     * (incl. its starting balance, so the total wealth stays the same) – otherwise deletion is refused,
     * because orphaned bookings would vanish from balances but still count in budgets.
     */
    fun deleteAccount(account: AccountEntity, moveBookingsToAccountId: Long? = null) {
        launchIo {
            val allAccounts = repository.getAccountsOnce()
            if (allAccounts.size <= 1) {
                emitMessage("Das letzte Konto kann nicht gelöscht werden.")
                return@launchIo
            }
            val targetAccount = moveBookingsToAccountId
                ?.takeIf { it != account.id }
                ?.let { id -> allAccounts.firstOrNull { it.id == id } }
            val linkedTxs = repository.getAllTransactionsOnce().filter {
                it.accountId == account.id || it.transferAccountId == account.id
            }
            if (linkedTxs.isNotEmpty() && targetAccount == null) {
                emitMessage("„${account.name}“ hat noch ${linkedTxs.size} Buchung${if (linkedTxs.size == 1) "" else "en"} – bitte ein Zielkonto zum Umbuchen wählen.")
                return@launchIo
            }

            // With a real balance on either account, the merged account keeps the sum of both current balances
            val mergedBalanceAnchor = if (targetAccount != null &&
                (account.balanceAnchorCents != null || targetAccount.balanceAnchorCents != null)
            ) {
                FinanceCalculator.computeAccountBalances(
                    listOf(account, targetAccount),
                    repository.getAllTransactionsOnce(),
                    _todayDateKey.value
                ).sumOf { it.balanceCents }
            } else {
                null
            }

            // 1. Move bookings to target account (collapsing internal transfers between the merged accounts cleanly)
            if (targetAccount != null) {
                linkedTxs.forEach { tx ->
                    val newAccountId = if (tx.accountId == account.id) targetAccount.id else tx.accountId
                    val newTransferAccountId = if (tx.transferAccountId == account.id) targetAccount.id else tx.transferAccountId
                    val becameSelfTransfer = tx.type == TransactionType.TRANSFER &&
                        newTransferAccountId != null &&
                        newAccountId == newTransferAccountId
                    if (becameSelfTransfer) {
                        if (tx.externalHash.isNullOrBlank()) {
                            repository.deleteTransaction(tx)
                        } else {
                            // Keep externalHash hidden so future CSV/PSD2 imports don't re-import the old transfer leg
                            repository.upsertTransaction(
                                tx.copy(
                                    accountId = newAccountId,
                                    transferAccountId = null,
                                    isHidden = true,
                                    isTransferReviewed = true
                                )
                            )
                        }
                    } else {
                        repository.upsertTransaction(
                            tx.copy(
                                accountId = newAccountId,
                                transferAccountId = newTransferAccountId
                            )
                        )
                    }
                }
            }
            // 2. Move the starting balance so the total wealth doesn't change
            val targetSnapshot = targetAccount
            if (targetAccount != null && mergedBalanceAnchor != null) {
                repository.upsertAccount(
                    targetAccount.copy(
                        balanceAnchorCents = mergedBalanceAnchor,
                        balanceAnchorDateKey = _todayDateKey.value,
                        balanceAnchorMillis = System.currentTimeMillis(),
                        balanceAnchorSource = BalanceAnchorSource.MANUAL
                    )
                )
            } else if (targetAccount != null && account.initialBalanceCents != 0L) {
                repository.upsertAccount(
                    targetAccount.copy(initialBalanceCents = targetAccount.initialBalanceCents + account.initialBalanceCents)
                )
            }
            // 3. Fixposten: re-point to the target account (or fall back to the default account)
            val linkedFixed = repository.getFixedItemsOnce().filter { it.accountId == account.id }
            linkedFixed.forEach { repository.upsertFixedItem(it.copy(accountId = targetAccount?.id)) }
            // 4. Update PSD2 bank connection mapping & Trade Republic account mapping if linked to this local account
            val bankSnapshot = bankSync.onLocalAccountDeleted(account.id, targetAccount?.id)
            if (bankSnapshot != null) refreshBankState()
            val currentSettings = preferences.getSettingsOnce()
            val prevTrAccId = currentSettings.tradeRepublicAccountId
            val prevTrRefId = currentSettings.tradeRepublicReferenceAccountId
            val prevLiveBankAccounts = currentSettings.liveCaptureBankAccounts
            if (prevTrAccId == account.id) {
                preferences.setTradeRepublicAccountId(targetAccount?.id)
            }
            if (prevTrRefId == account.id) {
                preferences.setTradeRepublicReferenceAccountId(
                    targetAccount?.id?.takeIf { it != (if (prevTrAccId == account.id) targetAccount.id else prevTrAccId) }
                )
            }
            if (prevLiveBankAccounts.containsValue(account.id)) {
                // Banks that booked onto the deleted account follow its bookings to the target account (or stop)
                preferences.setLiveCaptureBankAccounts(
                    prevLiveBankAccounts.mapNotNull { (bankId, accId) ->
                        if (accId != account.id) bankId to accId else targetAccount?.id?.let { bankId to it }
                    }.toMap()
                )
            }
            repository.deleteAccount(account)

            val label = if (targetAccount != null && linkedTxs.isNotEmpty()) {
                "Konto „${account.name}“ gelöscht · ${linkedTxs.size} Buchungen → „${targetAccount.name}“"
            } else {
                "Konto „${account.name}“ gelöscht"
            }
            pushUndo(label) {
                repository.upsertAccount(account)
                targetSnapshot?.let { repository.upsertAccount(it) }
                linkedTxs.forEach { repository.upsertTransaction(it) }
                linkedFixed.forEach { repository.upsertFixedItem(it) }
                if (prevTrAccId == account.id) preferences.setTradeRepublicAccountId(prevTrAccId)
                if (prevTrRefId == account.id) preferences.setTradeRepublicReferenceAccountId(prevTrRefId)
                if (prevLiveBankAccounts.containsValue(account.id)) preferences.setLiveCaptureBankAccounts(prevLiveBankAccounts)
                if (bankSnapshot != null) {
                    bankSync.restoreStateSnapshot(bankSnapshot)
                    refreshBankState()
                }
            }
        }
    }

    private data class RuleApplicationResult(
        val updatedTxSnapshots: List<TransactionEntity>,
        val deletedAutoPlaceholders: List<TransactionEntity>,
        val fixedDaySnapshots: Map<Long, FixedItemEntity>
    )

    fun saveMerchantRule(
        existing: MerchantRuleEntity?,
        pattern: String,
        displayNameOverride: String,
        categoryId: Long,
        applyToExisting: Boolean = false,
        linkedFixedItemId: Long? = existing?.linkedFixedItemId
    ) {
        launchIo {
            val entity = MerchantRuleEntity(
                id = existing?.id ?: 0L,
                pattern = pattern.trim(),
                displayNameOverride = displayNameOverride.trim(),
                categoryId = categoryId,
                linkedFixedItemId = linkedFixedItemId
            )
            val id = repository.upsertMerchantRule(entity)
            val savedRule = entity.copy(id = id)

            val applied = if (applyToExisting) {
                applyRulesInternal(listOf(savedRule))
            } else {
                RuleApplicationResult(emptyList(), emptyList(), emptyMap())
            }

            val msg = buildString {
                append(if (existing == null) "Regel „${entity.pattern}“ gespeichert" else "Regel „${entity.pattern}“ aktualisiert")
                if (applied.updatedTxSnapshots.isNotEmpty()) {
                    append(" · ${applied.updatedTxSnapshots.size} Buchungen angepasst")
                }
            }
            pushUndo(msg) {
                if (existing == null) repository.deleteMerchantRule(savedRule)
                else repository.upsertMerchantRule(existing)
                applied.updatedTxSnapshots.forEach { repository.upsertTransaction(it) }
                applied.deletedAutoPlaceholders.forEach { repository.upsertTransaction(it) }
                applied.fixedDaySnapshots.values.forEach { repository.upsertFixedItem(it) }
            }
        }
    }

    fun applyMerchantRuleToExistingTransactions(rule: MerchantRuleEntity) {
        launchIo {
            val applied = applyRulesInternal(listOf(rule))
            if (applied.updatedTxSnapshots.isEmpty() && applied.deletedAutoPlaceholders.isEmpty()) {
                emitMessage("Keine passenden Buchungen für „${rule.pattern}“ gefunden.")
            } else {
                pushUndo("${applied.updatedTxSnapshots.size} Buchungen nach Regel „${rule.pattern}“ aktualisiert") {
                    applied.updatedTxSnapshots.forEach { repository.upsertTransaction(it) }
                    applied.deletedAutoPlaceholders.forEach { repository.upsertTransaction(it) }
                    applied.fixedDaySnapshots.values.forEach { repository.upsertFixedItem(it) }
                }
            }
        }
    }

    fun applyAllMerchantRulesToExistingTransactions() {
        launchIo {
            val rules = repository.getMerchantRulesOnce()
            if (rules.isEmpty()) {
                emitMessage("Keine Händler-Regeln vorhanden.")
                return@launchIo
            }
            val applied = applyRulesInternal(rules)
            if (applied.updatedTxSnapshots.isEmpty() && applied.deletedAutoPlaceholders.isEmpty()) {
                emitMessage("Alle bestehenden Buchungen entsprechen bereits deinen Regeln.")
            } else {
                pushUndo("${applied.updatedTxSnapshots.size} Buchungen nach deinen Regeln aktualisiert") {
                    applied.updatedTxSnapshots.forEach { repository.upsertTransaction(it) }
                    applied.deletedAutoPlaceholders.forEach { repository.upsertTransaction(it) }
                    applied.fixedDaySnapshots.values.forEach { repository.upsertFixedItem(it) }
                }
            }
        }
    }

    private suspend fun applyRulesInternal(rules: List<MerchantRuleEntity>): RuleApplicationResult {
        val allTx = repository.getAllTransactionsOnce()
        val catMap = repository.getCategoriesOnce().associateBy { it.id }
        val fixedMap = repository.getFixedItemsOnce().associateBy { it.id }
        val snapshots = mutableListOf<TransactionEntity>()
        val deletedAuto = mutableListOf<TransactionEntity>()
        val touchedFixedIds = mutableSetOf<Long>()
        val fixedDaySnapshots = mutableMapOf<Long, FixedItemEntity>()
        // All rules compete, so applying "Amazon" alone leaves the bookings of a more specific "Amazon Prime" rule alone
        val ruleIds = rules.map { it.id }.toSet()
        val compiledRules = CsvBankImporter.compileMerchantRules(repository.getMerchantRulesOnce())

        for (tx in allTx) {
            if (tx.isAutoGeneratedFixed) continue
            val matchingRule = CsvBankImporter.findMerchantRule(tx.merchantName, tx.rawPurpose, compiledRules)
                ?.takeIf { it.id in ruleIds }
                ?: continue

            val updatedTx = CsvBankImporter.applyMerchantRuleToTransaction(
                tx = tx,
                rule = matchingRule,
                catMap = catMap,
                fixedMap = fixedMap
            )

            if (updatedTx != tx) {
                snapshots.add(tx)
                repository.upsertTransaction(updatedTx)
            }

            if (updatedTx.fixedItemId != null) {
                touchedFixedIds.add(updatedTx.fixedItemId)
                removeAutoPlaceholdersForFixed(updatedTx.fixedItemId, tx.yearMonth, updatedTx.type, deletedAuto)
            }
        }

        for (fixedId in touchedFixedIds) {
            syncFixedItemDayOfMonth(fixedId, fixedDaySnapshots)
        }
        return RuleApplicationResult(snapshots, deletedAuto, fixedDaySnapshots)
    }

    fun deleteMerchantRule(rule: MerchantRuleEntity) {
        launchIo {
            repository.deleteMerchantRule(rule)
            pushUndo("Regel „${rule.pattern}“ gelöscht") {
                repository.upsertMerchantRule(rule)
            }
        }
    }

    fun linkInsuranceToFixedItem(insurance: InsuranceCheckEntity, fixedItemId: Long) {
        launchIo {
            val prev = insurance
            repository.upsertInsuranceCheck(
                insurance.copy(
                    linkedFixedItemId = fixedItemId,
                    status = InsuranceStatus.COVERED
                )
            )
            pushUndo("„${insurance.insuranceType}“ mit Fixposten gekoppelt") {
                repository.upsertInsuranceCheck(prev)
            }
        }
    }

    fun adoptInsuranceAsFixedItem(insurance: InsuranceCheckEntity, amountCents: Long, interval: String, provider: String) {
        launchIo {
            val insCategory = repository.getCategoriesOnce().firstOrNull { it.name.contains("Versicherung", true) }
            val defaultAcc = repository.getAccountsOnce().firstOrNull()
            val fixed = FixedItemEntity(
                title = insurance.insuranceType,
                type = FixedItemType.EXPENSE,
                amountCents = amountCents.coerceAtLeast(100L),
                interval = interval,
                dayOfMonth = 1,
                categoryId = insCategory?.id,
                accountId = defaultAcc?.id,
                isContract = true,
                providerName = provider.trim(),
                startYearMonth = DateUtils.currentYearMonth()
            )
            val fixedId = repository.upsertFixedItem(fixed)
            val prev = insurance
            repository.upsertInsuranceCheck(
                insurance.copy(
                    linkedFixedItemId = fixedId,
                    status = InsuranceStatus.COVERED
                )
            )
            val newlyLinked = linkExistingBookings(fixed.copy(id = fixedId))
            repository.ensureAutoFixedTransactionsForMonth(uiState.value.selectedYearMonth)
            pushUndo("„${insurance.insuranceType}“ als Fixposten übernommen${linkedSuffix(newlyLinked.size)}") {
                repository.upsertInsuranceCheck(prev)
                newlyLinked.forEach { repository.upsertTransaction(it) }
                repository.deleteFixedItemWithAutoPlaceholders(fixed.copy(id = fixedId))
            }
        }
    }

    fun updateInsuranceStatus(insurance: InsuranceCheckEntity, newStatus: String) {
        launchIo {
            val prev = insurance
            repository.upsertInsuranceCheck(insurance.copy(status = newStatus))
            pushUndo("Status für „${insurance.insuranceType}“ geändert") {
                repository.upsertInsuranceCheck(prev)
            }
        }
    }

    fun saveLifeProfile(profile: UserLifeProfileEntity) {
        launchIo {
            repository.upsertLifeProfile(profile.copy(id = 1))
            emitMessage("Lebenssituations-Profil gespeichert")
        }
    }

    fun dismissTariffAlert(alertId: Long) {
        launchIo {
            repository.dismissTariffAlert(alertId)
        }
    }

    // --- CSV Import & AI Receipt Scan & AI Categorization ---

    /**
     * Reads the picked document URI and parses it directly inside [viewModelScope] so Activity
     * recreation or Compose scope cancellation after returning from the system file picker can never
     * silently drop the CSV import.
     */
    fun parseCsvFromUri(uri: Uri, targetAccountId: Long?) {
        csvWebLookupJob?.cancel()
        pendingFirstImport = null
        _aiState.update {
            it.copy(
                isParsingCsv = true,
                csvPreview = null,
                isBankPreview = false,
                isLookingUpCsvMerchants = false,
                csvLookupCompleted = 0,
                csvLookupTotal = 0,
                csvLookupSkippedCount = 0,
                csvCategoryBulkFeedback = null
            )
        }
        csvParseJob?.cancel()
        csvParseJob = launchIo {
            try {
                var unreadableReason: String? = null
                val csvContent = try {
                    readCsvUriText(uri)
                } catch (e: CsvTooLargeException) {
                    unreadableReason = e.message
                    null
                }
                if (csvContent == null) {
                    val msg = unreadableReason
                        ?: "Die ausgewählte CSV-Datei konnte nicht gelesen werden. Bitte wähle die Datei erneut aus."
                    AppErrorLogger.logError("CSV-Import", msg)
                    _aiState.update {
                        it.copy(
                            isParsingCsv = false,
                            csvPreview = CsvParseResult(
                                detectedFormat = BankCsvFormat.GENERIC,
                                items = emptyList(),
                                skippedDuplicatesCount = 0,
                                refundsCount = 0,
                                errorMessage = msg
                            )
                        )
                    }
                    return@launchIo
                }

                var accounts = repository.getAccountsOnce()
                if (accounts.isEmpty()) {
                    repository.initializeDefaults()
                    accounts = repository.getAccountsOnce()
                }
                val targetAccount = accounts.firstOrNull { it.id == targetAccountId } ?: accounts.firstOrNull()
                if (targetAccount == null) {
                    val msg = "Kein Zielkonto vorhanden. Bitte lege zuerst ein Konto an."
                    AppErrorLogger.logError("CSV-Import", msg)
                    _aiState.update {
                        it.copy(
                            isParsingCsv = false,
                            csvPreview = CsvParseResult(
                                detectedFormat = BankCsvFormat.GENERIC,
                                items = emptyList(),
                                skippedDuplicatesCount = 0,
                                refundsCount = 0,
                                errorMessage = msg
                            )
                        )
                    }
                    return@launchIo
                }

                parseCsvContentInternal(csvContent, targetAccount, accounts)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = "CSV-Import fehlgeschlagen: ${e.localizedMessage ?: "Unbekannter Fehler"}"
                AppErrorLogger.logError("CSV-Import", "Unerwarteter Fehler beim CSV-Import (${e.javaClass.simpleName})")
                _aiState.update {
                    it.copy(
                        isParsingCsv = false,
                        csvPreview = CsvParseResult(
                            detectedFormat = BankCsvFormat.GENERIC,
                            items = emptyList(),
                            skippedDuplicatesCount = 0,
                            refundsCount = 0,
                            errorMessage = msg
                        )
                    )
                }
            }
        }
    }

    fun parseCsvText(csvContent: String, targetAccount: AccountEntity) {
        csvWebLookupJob?.cancel()
        pendingFirstImport = null
        _aiState.update {
            it.copy(
                isParsingCsv = true,
                csvPreview = null,
                isBankPreview = false,
                isLookingUpCsvMerchants = false,
                csvLookupCompleted = 0,
                csvLookupTotal = 0,
                csvLookupSkippedCount = 0,
                csvCategoryBulkFeedback = null
            )
        }
        csvParseJob?.cancel()
        csvParseJob = launchIo {
            try {
                val accounts = repository.getAccountsOnce()
                parseCsvContentInternal(csvContent, targetAccount, accounts)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = "CSV-Import fehlgeschlagen: ${e.localizedMessage ?: "Unbekannter Fehler"}"
                AppErrorLogger.logError("CSV-Import", "Unerwarteter Fehler beim CSV-Parsing (${e.javaClass.simpleName})")
                _aiState.update {
                    it.copy(
                        isParsingCsv = false,
                        csvPreview = CsvParseResult(
                            detectedFormat = BankCsvFormat.GENERIC,
                            items = emptyList(),
                            skippedDuplicatesCount = 0,
                            refundsCount = 0,
                            errorMessage = msg
                        )
                    )
                }
            }
        }
    }

    /** Reading and parsing of the chosen CSV file; cancelled when the preview closes or another import starts. */
    internal var csvParseJob: Job? = null
        private set

    private suspend fun parseCsvContentInternal(
        csvContent: String,
        targetAccount: AccountEntity,
        accounts: List<AccountEntity>
    ) {
        val categories = repository.getCategoriesOnce()
        val rules = repository.getMerchantRulesOnce()
        // Include hidden transactions & hashes so previously hidden bookings are NOT re-imported as duplicates.
        val txs = repository.getAllTransactionsOnce()
        val hashes = repository.getAllExternalHashes()
        val fixedItems = repository.getFixedItemsOnce()

        val parsed = CsvBankImporter.parseCsv(
            csvContent = csvContent,
            targetAccount = targetAccount,
            allAccounts = accounts,
            categories = categories,
            rules = rules,
            existingTransactions = txs,
            existingHashes = hashes,
            fixedItems = fixedItems
        )
        if (parsed.errorMessage != null) {
            AppErrorLogger.logError(
                source = "CSV-Import",
                message = parsed.errorMessage,
                details = "Dateilänge: ${csvContent.length} Zeichen"
            )
        }
        // Closed or replaced meanwhile (another file, bank preview): this result must not come back
        currentCoroutineContext().ensureActive()
        _aiState.update {
            it.copy(
                isParsingCsv = false,
                csvPreview = parsed,
                isBankPreview = false,
                isLookingUpCsvMerchants = false,
                csvLookupCompleted = 0,
                csvLookupTotal = 0,
                csvLookupSkippedCount = 0,
                csvCategoryBulkFeedback = null
            )
        }

        // Automatically look up unknown merchants in the background with a strict time limit per merchant!
        if (parsed.errorMessage == null) {
            startCsvUnknownMerchantWebLookup(parsed, categories)
        }
    }

    private fun readCsvUriText(uri: Uri): String? {
        return runCatching {
            val bytes = getApplication<Application>().contentResolver
                .openInputStream(uri)?.use { input ->
                    // A bank statement is a few hundred KB; anything far larger is not one and would exhaust memory
                    val limited = input.readNBytesCompat(MAX_CSV_BYTES + 1)
                    if (limited.size > MAX_CSV_BYTES) throw CsvTooLargeException()
                    limited
                } ?: return null
            if (bytes.size >= 2) {
                val b0 = bytes[0].toInt() and 0xFF
                val b1 = bytes[1].toInt() and 0xFF
                if (b0 == 0xFF && b1 == 0xFE) {
                    return@runCatching String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
                }
                if (b0 == 0xFE && b1 == 0xFF) {
                    return@runCatching String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
                }
            }
            if (bytes.size >= 3) {
                val b0 = bytes[0].toInt() and 0xFF
                val b1 = bytes[1].toInt() and 0xFF
                val b2 = bytes[2].toInt() and 0xFF
                if (b0 == 0xEF && b1 == 0xBB && b2 == 0xBF) {
                    return@runCatching String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
                }
            }
            val utf8 = String(bytes, Charsets.UTF_8)
            // German Commerzbank exports often use Windows-1252 / ISO-8859-1 (umlauts & €)
            if (utf8.contains("\uFFFD")) {
                val cp1252 = runCatching { java.nio.charset.Charset.forName("windows-1252") }
                    .getOrDefault(Charsets.ISO_8859_1)
                String(bytes, cp1252)
            } else {
                utf8
            }
        }.getOrElse { if (it is CsvTooLargeException) throw it else null }
    }

    private fun startCsvUnknownMerchantWebLookup(
        parsed: CsvParseResult,
        categories: List<CategoryEntity>
    ) {
        val unknownByKey = parsed.items
            .filter {
                !it.isDuplicate &&
                    !it.hasGenericMerchantName &&
                    it.categoryId == null &&
                    it.merchantName.isNotBlank() &&
                    !MerchantNameExtractor.isGenericTechnicalLabel(it.merchantName)
            }
            .groupBy { it.merchantName.trim().lowercase() }
            .entries
            .take(15) // Cap batch to keep imports snappy

        if (unknownByKey.isEmpty()) return

        csvWebLookupJob?.cancel()
        csvWebLookupJob = launchIo {
            // Switched off in the settings: unknown merchants stay open for the user, nothing is sent to Google
            if (!preferences.getSettingsOnce().autoMerchantLookupEnabled) return@launchIo
            if (!aiService.isAiConfigured() || !aiService.isWebSearchAllowed()) return@launchIo
            val catNames = categories.map { it.name }
            var completed = 0
            var skipped = 0
            // All preview mutations go through _aiState.update (atomic): this job runs on an IO thread while the
            // user edits categories on the main thread – a plain read-modify-write could drop the user's choice.
            _aiState.update {
                it.copy(
                    isLookingUpCsvMerchants = true,
                    csvLookupCompleted = 0,
                    csvLookupTotal = unknownByKey.size,
                    csvLookupSkippedCount = 0
                )
            }

            for ((merchantKey, groupItems) in unknownByKey) {
                // Skip lookup immediately if the user already manually assigned this merchant!
                val stillNeedsLookup = _aiState.value.csvPreview?.items?.any {
                    it.merchantName.trim().lowercase() == merchantKey &&
                        !it.isDuplicate &&
                        it.categoryId == null
                } ?: false
                if (!stillNeedsLookup) {
                    completed++
                    val completedSoFar = completed
                    _aiState.update { it.copy(csvLookupCompleted = completedSoFar) }
                    continue
                }

                val sample = groupItems.first()
                // Strict per-merchant time limit: if the lookup takes too long, skip this merchant!
                val res = aiService.categorizeMerchant(
                    merchantName = sample.merchantName,
                    rawPurpose = sample.rawPurpose,
                    availableCategories = catNames,
                    allowGoogleSearch = true,
                    timeoutMs = MERCHANT_LOOKUP_TIMEOUT_MS
                )
                completed++

                val matchedCat = res.getOrNull()?.let { sug ->
                    if (!sug.needsManualInput || sug.suggestedCategoryName.isNotBlank()) {
                        resolveCategoryMatch(sug.suggestedCategoryName, categories)
                    } else null
                }
                val hint = res.getOrNull()?.reason.orEmpty()

                if (matchedCat == null) {
                    skipped++
                }

                val completedSoFar = completed
                val skippedSoFar = skipped
                _aiState.update { st ->
                    val currentPreview = st.csvPreview ?: return@update st
                    val updatedItems = currentPreview.items.map { item ->
                        if (item.merchantName.trim().lowercase() == merchantKey && item.categoryId == null) {
                            if (matchedCat != null) {
                                item.copy(
                                    categoryId = matchedCat.id,
                                    needsCategoryReview = false,
                                    webLookupStatus = "FOUND",
                                    webLookupHint = hint
                                )
                            } else {
                                item.copy(
                                    webLookupStatus = "SKIPPED",
                                    webLookupHint = if (res.exceptionOrNull() is TimeoutCancellationException) {
                                        "Zeitlimit überschritten – übersprungen"
                                    } else {
                                        ""
                                    }
                                )
                            }
                        } else {
                            item
                        }
                    }
                    st.copy(
                        csvPreview = currentPreview.copy(items = updatedItems),
                        csvLookupCompleted = completedSoFar,
                        csvLookupSkippedCount = skippedSoFar
                    )
                }
            }

            _aiState.update { it.copy(isLookingUpCsvMerchants = false) }
        }
    }

    fun cancelCsvWebLookup() {
        csvWebLookupJob?.cancel()
        csvWebLookupJob = null
        _aiState.update { it.copy(isLookingUpCsvMerchants = false) }
    }

    fun clearCsvPreview() {
        cancelCsvWebLookup()
        csvParseJob?.cancel()
        pendingFirstImport = null
        _aiState.update {
            it.copy(
                isParsingCsv = false,
                csvPreview = null,
                isBankPreview = false,
                csvLookupCompleted = 0,
                csvLookupTotal = 0,
                csvLookupSkippedCount = 0,
                csvCategoryBulkFeedback = null
            )
        }
    }

    fun updateCsvPreviewItemCategory(itemId: String, categoryId: Long?) {
        val catName = uiState.value.categories.firstOrNull { it.id == categoryId }?.name
        _aiState.update { st ->
            val current = st.csvPreview ?: return@update st
            val clickedItem = current.items.firstOrNull { it.id == itemId } ?: return@update st
            val (updated, affectedCount) = CsvBankImporter.applyCategoryToMerchant(
                items = current.items,
                clickedItemId = itemId,
                categoryId = categoryId
            )
            val feedback = if (affectedCount > 1 && catName != null) {
                "Kategorie „$catName“ für alle $affectedCount Buchungen von „${clickedItem.merchantName}“ übernommen"
            } else {
                null
            }
            st.copy(
                csvPreview = current.copy(items = updated),
                csvCategoryBulkFeedback = feedback
            )
        }
    }

    fun updateCsvPreviewItemDetails(
        itemId: String,
        newMerchantName: String,
        newType: String,
        newCategoryId: Long?,
        applyToSameGroup: Boolean,
        linkedRefundTxId: Long? = null,
        linkedRefundPreviewItemId: String? = null,
        refundTargetYearMonth: String? = null,
        linkedFixedItemId: Long? = null,
        transferAccountId: Long? = null
    ) {
        val state = uiState.value
        val allFixedItems = state.fixedIncomeItems + state.fixedExpenseItems
        _aiState.update { st ->
            val current = st.csvPreview ?: return@update st
            val (updated, affectedCount) = CsvBankImporter.updatePreviewItemDetails(
                items = current.items,
                itemId = itemId,
                newMerchantName = newMerchantName,
                newType = newType,
                newCategoryId = newCategoryId,
                applyToSameGroup = applyToSameGroup,
                linkedRefundTxId = linkedRefundTxId,
                linkedRefundPreviewItemId = linkedRefundPreviewItemId,
                refundTargetYearMonth = refundTargetYearMonth,
                linkedFixedItemId = linkedFixedItemId,
                fixedItems = allFixedItems,
                existingTransactions = state.allTransactions,
                transferAccountId = transferAccountId
            )
            val newRefundCount = updated.count { !it.isDuplicate && it.type == TransactionType.REFUND }
            val feedback = if (affectedCount > 1) {
                "$affectedCount Buchungen in der Vorschau angepasst"
            } else {
                null
            }
            st.copy(
                csvPreview = current.copy(
                    items = updated,
                    refundsCount = newRefundCount
                ),
                csvCategoryBulkFeedback = feedback
            )
        }
    }

    fun setAllCsvPreviewItemsSelected(selected: Boolean) {
        _aiState.update { st ->
            val current = st.csvPreview ?: return@update st
            val updated = current.items.map { item ->
                if (item.isDuplicate) item else item.copy(isSelectedForImport = selected)
            }
            st.copy(csvPreview = current.copy(items = updated))
        }
    }

    fun toggleCsvPreviewItemSelected(itemId: String) {
        _aiState.update { st ->
            val current = st.csvPreview ?: return@update st
            val updated = current.items.map { item ->
                if (item.id == itemId) item.copy(isSelectedForImport = !item.isSelectedForImport) else item
            }
            st.copy(csvPreview = current.copy(items = updated))
        }
    }

    fun commitCsvImport(items: List<ImportPreviewItem>, rememberCategoriesAsRules: Boolean) {
        if (!isCommittingCsvImport.compareAndSet(false, true)) return
        cancelCsvWebLookup()
        launchIo {
            try {
                val firstImport = pendingFirstImport
                val statement = _aiState.value.csvPreview?.statementBalance?.takeIf { !_aiState.value.isBankPreview }
                val result = importCommitter.commit(items, rememberCategoriesAsRules)
                // For the undo: before the first bank import the bank state (otherwise the removed bookings count as
                // "seen" and never come back), before taking over a statement balance the account's anchor
                val bankSnapshot = if (firstImport != null) bankStore.load() else null
                if (firstImport != null) confirmFirstBankImport(firstImport)
                val statementAccountId = items.firstOrNull()?.accountId
                val accountBeforeStatement = if (statement != null && statementAccountId != null) {
                    repository.getAccountsOnce().firstOrNull { it.id == statementAccountId }
                } else {
                    null
                }
                if (statement != null && statementAccountId != null) adoptStatementBalance(statementAccountId, statement)
                clearCsvPreview()
                if (result.importedCount == 0) {
                    emitMessage(result.label)
                    return@launchIo
                }
                pushUndo(result.label) {
                    result.revert()
                    bankSnapshot?.let { restoreBankState(it) }
                    accountBeforeStatement?.let { before ->
                        repository.getAccountsOnce().firstOrNull { it.id == before.id }?.let { now ->
                            repository.upsertAccount(
                                now.copy(
                                    balanceAnchorCents = before.balanceAnchorCents,
                                    balanceAnchorDateKey = before.balanceAnchorDateKey,
                                    balanceAnchorMillis = before.balanceAnchorMillis,
                                    balanceAnchorSource = before.balanceAnchorSource
                                )
                            )
                        }
                    }
                }
                markCertainTransfers()
                result.latestYearMonth?.let { latestYm ->
                    // Never silently pull the user back into a finished past month when importing older history.
                    if (latestYm >= _selectedYearMonth.value) {
                        _selectedYearMonth.value = latestYm
                    }
                    checkAndNotifyBudgets(latestYm)
                }
            } finally {
                isCommittingCsvImport.set(false)
            }
        }
    }

    /**
     * The balance printed in an imported statement becomes the account's real balance, unless the account already
     * has a newer one (bank connection or typed by hand).
     */
    private suspend fun adoptStatementBalance(accountId: Long, statement: StatementBalance) {
        val account = repository.getAccountsOnce().firstOrNull { it.id == accountId } ?: return
        if (account.balanceAnchorCents != null && account.balanceAnchorDateKey > statement.dateKey) return
        BankSyncManager.adoptBalance(
            repository, accountId, statement.cents, statement.dateKey, System.currentTimeMillis(), BalanceAnchorSource.CSV
        )
        val balance = FinanceCalculator.computeAccountBalances(
            repository.getAccountsOnce().filter { it.id == accountId },
            repository.getAllTransactionsOnce(),
            _todayDateKey.value
        ).firstOrNull()?.balanceCents ?: return
        emitMessage("Kontostand ${account.name} aus der CSV übernommen: ${CurrencyUtils.formatEuro(balance)}")
    }

    // --- Kontostände übernehmen ---

    /** Opens the dialog: fetches fresh bank balances first, then shows what would be taken over per account. */
    fun openBalanceTakeover() {
        _balanceTakeover.value = BalanceTakeoverState(isLoading = true)
        launchIo {
            var notice = ""
            val hasBank = bankStore.load().connections.any { c -> c.accounts.any { it.firstImportDone && it.localAccountId != null } }
            if (hasBank && _aiState.value.csvPreview == null) {
                try {
                    val summary = bankSync.sync(SyncTrigger.MANUAL)
                    summary.undoSteps.forEach { pushUndo(it.label, it.revert) }
                    if (summary.importedCount > 0) markCertainTransfers()
                    notice = summary.errors.distinct().joinToString("\n")
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    notice = BankSyncManager.germanMessage(e)
                }
                runCatching { refreshBankState() }
            }
            _balanceTakeover.value = BalanceTakeoverState(isLoading = false, rows = buildBalanceTakeoverRows(), notice = notice)
        }
    }

    fun dismissBalanceTakeover() {
        _balanceTakeover.value = null
    }

    private suspend fun buildBalanceTakeoverRows(): List<BalanceTakeoverRow> {
        val accounts = repository.getAccountsOnce().sortedBy { it.sortOrder }
        val transactions = repository.getAllTransactionsOnce()
        val today = _todayDateKey.value
        val balances = FinanceCalculator.computeAccountBalances(accounts, transactions, today).associateBy { it.account.id }
        val linked = bankStore.load().connections.flatMap { it.accounts }
        return accounts.map { acc ->
            val bank = linked.firstOrNull { it.localAccountId == acc.id && it.balanceCents != null }
            val appBalance = balances[acc.id]?.balanceCents ?: acc.initialBalanceCents
            val (source, cents, dateKey, millis) = when {
                bank != null -> SourceBalance(BalanceAnchorSource.BANK_SYNC, bank.balanceCents, bank.balanceDateKey, bank.balanceFetchedMillis)
                acc.balanceAnchorSource == BalanceAnchorSource.CSV && acc.balanceAnchorCents != null ->
                    SourceBalance(BalanceAnchorSource.CSV, acc.balanceAnchorCents, acc.balanceAnchorDateKey, acc.balanceAnchorMillis)
                else -> SourceBalance("", null, 0, 0L)
            }
            if (cents == null) {
                BalanceTakeoverRow(account = acc, appBalanceCents = appBalance, source = "")
            } else {
                val since = FinanceCalculator.bookingsSinceAnchor(acc.id, dateKey, millis, source, transactions, today)
                BalanceTakeoverRow(
                    account = acc,
                    appBalanceCents = appBalance,
                    source = source,
                    sourceCents = cents,
                    sourceDateKey = dateKey,
                    sourceMillis = millis,
                    newBookingsCount = since.count,
                    newBookingsSumCents = since.sumCents
                )
            }
        }
    }

    private data class SourceBalance(val source: String, val cents: Long?, val dateKey: Int, val millis: Long)

    /**
     * Takes over the real balances: from the bank or the statement for [fromSourceIds], typed by the user in
     * [typedCents] (account id → balance now). Bookings after the source balance are added automatically.
     */
    fun applyBalanceTakeover(fromSourceIds: Set<Long>, typedCents: Map<Long, Long>) {
        val rows = _balanceTakeover.value?.rows.orEmpty()
        _balanceTakeover.value = null
        launchIo {
            val before = repository.getAccountsOnce()
            var changed = 0
            for (row in rows) {
                val typed = typedCents[row.account.id]
                when {
                    typed != null -> {
                        BankSyncManager.adoptBalance(
                            repository, row.account.id, typed, _todayDateKey.value, System.currentTimeMillis(), BalanceAnchorSource.MANUAL
                        )
                        changed++
                    }
                    row.account.id in fromSourceIds && row.sourceCents != null -> {
                        BankSyncManager.adoptBalance(
                            repository, row.account.id, row.sourceCents, row.sourceDateKey, row.sourceMillis, row.source
                        )
                        changed++
                    }
                }
            }
            if (changed == 0) return@launchIo
            pushUndo(if (changed == 1) "1 Kontostand übernommen" else "$changed Kontostände übernommen") {
                before.forEach { repository.upsertAccount(it) }
            }
        }
    }

    private fun resolveCategoryMatch(suggestedName: String, categories: List<CategoryEntity>): CategoryEntity? {
        val needle = suggestedName.trim().lowercase()
        if (needle.isEmpty()) return null
        // 1. Exact match
        categories.firstOrNull { it.name.trim().lowercase() == needle }?.let { return it }
        // 2. Contains either way
        categories.firstOrNull {
            val c = it.name.lowercase()
            c.contains(needle) || needle.contains(c)
        }?.let { return it }
        // 3. Word-token overlap (e.g. "Freizeit" -> "Freizeit & Sport", "Essen" -> "Essen & Trinken")
        val needleTokens = needle.split(Regex("[^a-zäöüß0-9]+")).filter { it.length >= 3 }
        if (needleTokens.isNotEmpty()) {
            categories.firstOrNull { cat ->
                val catLower = cat.name.lowercase()
                needleTokens.any { token -> catLower.contains(token) }
            }?.let { return it }
        }
        return null
    }

    fun categorizeMerchantWithAi(merchantInput: String, rawPurpose: String) {
        if (merchantInput.isBlank() && rawPurpose.isBlank()) return
        // Only one lookup at a time: a late answer for an earlier booking must not land in the dialog of the next one
        merchantAiJob?.cancel()
        merchantAiJob = viewModelScope.launch {
            _aiState.value = _aiState.value.copy(
                isCategorizingMerchant = true,
                merchantAiError = null,
                merchantAiSuggestion = null
            )
            val categories = withContext(Dispatchers.IO) { repository.getCategoriesOnce() }
            val rules = withContext(Dispatchers.IO) { repository.getMerchantRulesOnce() }

            // 1. Check learned merchant rules first
            // Same matching as CSV import / rule application (ignores blank or 1-char patterns that would match everything)
            val matchedRule = CsvBankImporter.findMerchantRule(
                merchantInput, rawPurpose, CsvBankImporter.compileMerchantRules(rules)
            )
            if (matchedRule != null) {
                val cat = categories.firstOrNull { it.id == matchedRule.categoryId }
                _aiState.value = _aiState.value.copy(
                    isCategorizingMerchant = false,
                    merchantAiSuggestion = AiCategorySuggestion(
                        cleanMerchantName = matchedRule.displayNameOverride.ifBlank { merchantInput },
                        suggestedCategoryName = cat?.name.orEmpty(),
                        confidence = 1.0,
                        needsManualInput = cat == null,
                        reason = "Aus deiner gespeicherten Händler-Regel erkannt.",
                        matchedCategoryId = cat?.id,
                        requestId = System.currentTimeMillis()
                    )
                )
                return@launch
            }

            // 2. Call Gemini 3.8 Flash with Google Search grounding via Firebase AI Logic
            val result = withContext(Dispatchers.IO) {
                aiService.categorizeMerchant(
                    merchantName = merchantInput,
                    rawPurpose = rawPurpose,
                    availableCategories = categories.map { it.name },
                    allowGoogleSearch = true,
                    timeoutMs = MERCHANT_LOOKUP_TIMEOUT_MS
                )
            }
            result.onSuccess { suggestion ->
                val matchedCat = resolveCategoryMatch(suggestion.suggestedCategoryName, categories)
                    ?: MerchantNameExtractor.guessCategoryName(merchantInput, rawPurpose)?.let { resolveCategoryMatch(it, categories) }
                _aiState.value = _aiState.value.copy(
                    isCategorizingMerchant = false,
                    merchantAiSuggestion = suggestion.copy(
                        suggestedCategoryName = matchedCat?.name ?: suggestion.suggestedCategoryName,
                        matchedCategoryId = matchedCat?.id,
                        needsManualInput = matchedCat == null && suggestion.needsManualInput,
                        requestId = System.currentTimeMillis()
                    )
                )
            }.onFailure { err ->
                // Local heuristic fallback while surfacing timeout/error transparently
                val localGuess = MerchantNameExtractor.guessCategoryName(merchantInput, rawPurpose)
                val matchedCat = localGuess?.let { resolveCategoryMatch(it, categories) }
                val friendlyErr = if (err is TimeoutCancellationException) {
                    "Web-Suche hat zu lange gedauert – übersprungen. Bitte Kategorie manuell wählen."
                } else {
                    err.localizedMessage ?: "KI-Erkennung fehlgeschlagen."
                }
                _aiState.value = _aiState.value.copy(
                    isCategorizingMerchant = false,
                    merchantAiError = friendlyErr,
                    merchantAiSuggestion = matchedCat?.let { cat ->
                        AiCategorySuggestion(
                            cleanMerchantName = MerchantNameExtractor.extractCleanName(rawPurpose, merchantInput),
                            suggestedCategoryName = cat.name,
                            confidence = 0.7,
                            needsManualInput = false,
                            reason = "Lokal erkannt.",
                            matchedCategoryId = cat.id,
                            requestId = System.currentTimeMillis()
                        )
                    }
                )
            }
        }
    }

    /** Merchant lookup started from the booking dialog; cancelled when the dialog closes or a new lookup starts. */
    internal var merchantAiJob: Job? = null
        private set

    fun clearMerchantAiSuggestion() {
        merchantAiJob?.cancel()
        merchantAiJob = null
        _aiState.value = _aiState.value.copy(
            merchantAiSuggestion = null, merchantAiError = null, isCategorizingMerchant = false
        )
    }

    fun scanReceiptBitmap(bitmap: Bitmap) {
        viewModelScope.launch {
            _aiState.value = _aiState.value.copy(
                isScanningReceipt = true,
                receiptError = null,
                scannedReceipt = null
            )
            val categories = withContext(Dispatchers.IO) { repository.getCategoriesOnce() }
            val result = withContext(Dispatchers.IO) {
                aiService.scanReceipt(bitmap, categories.map { it.name })
            }
            result.onSuccess { scanned ->
                _aiState.value = _aiState.value.copy(
                    isScanningReceipt = false,
                    scannedReceipt = scanned
                )
            }.onFailure { err ->
                _aiState.value = _aiState.value.copy(
                    isScanningReceipt = false,
                    receiptError = err.localizedMessage ?: "Beleg konnte nicht analysiert werden."
                )
            }
        }
    }

    fun clearScannedReceipt() {
        _aiState.value = _aiState.value.copy(scannedReceipt = null, receiptError = null)
    }

    // --- Contract Upload & Tariff / Life-Situation Insurance Check ---

    fun analyzeUploadedContract(fileBytes: ByteArray, mimeType: String, fileName: String) {
        viewModelScope.launch {
            _aiState.value = _aiState.value.copy(
                isAnalyzingContract = true,
                contractUploadError = null,
                uploadedContractAnalysis = null
            )
            val categories = withContext(Dispatchers.IO) { repository.getCategoriesOnce() }
            val profile = withContext(Dispatchers.IO) { repository.getLifeProfileOnce() }
            val result = withContext(Dispatchers.IO) {
                aiService.analyzeUploadedContract(
                    fileBytes = fileBytes,
                    mimeType = mimeType,
                    fileName = fileName,
                    availableCategories = categories.filter { !it.isIncome }.map { it.name },
                    lifeProfile = profile
                )
            }
            result.onSuccess { analysis ->
                _aiState.value = _aiState.value.copy(
                    isAnalyzingContract = false,
                    uploadedContractAnalysis = analysis
                )
            }.onFailure { err ->
                _aiState.value = _aiState.value.copy(
                    isAnalyzingContract = false,
                    contractUploadError = err.localizedMessage ?: "Vertrag konnte nicht ausgewertet werden."
                )
                emitMessage(err.localizedMessage ?: "Vertrag konnte nicht ausgewertet werden.")
            }
        }
    }

    fun clearUploadedContractAnalysis() {
        _aiState.value = _aiState.value.copy(
            uploadedContractAnalysis = null,
            contractUploadError = null
        )
    }

    fun saveUploadedContractAsFixedItem(
        analysis: UploadedContractAnalysis,
        title: String,
        type: String,
        amountCents: Long,
        interval: String,
        dayOfMonth: Int,
        categoryId: Long?,
        accountId: Long?,
        isContract: Boolean,
        providerName: String,
        cancellationNoticeDays: Int,
        cancellationNoticeMonths: Int = 0,
        contractEndDate: String,
        startYearMonthInput: String = "",
        tariffDetails: String = analysis.individualDetails,
        switchDisadvantages: String = analysis.switchDisadvantages,
        isBestTariff: Boolean = false
    ) {
        launchIo {
            val entity = FixedItemEntity(
                startYearMonth = if (startYearMonthInput.isBlank()) "" else {
                    DateUtils.parseFlexibleYearMonth(startYearMonthInput) ?: DateUtils.currentYearMonth()
                },
                title = title.trim(),
                type = type,
                amountCents = amountCents.coerceAtLeast(1L),
                interval = interval,
                dayOfMonth = dayOfMonth.coerceIn(1, 31),
                categoryId = categoryId,
                accountId = accountId,
                isContract = isContract,
                providerName = providerName.trim(),
                cancellationNoticeDays = cancellationNoticeDays.coerceAtLeast(0),
                cancellationNoticeMonths = cancellationNoticeMonths.coerceIn(0, 36),
                contractEndDate = contractEndDate.trim(),
                isCancelled = false,
                isActive = true,
                tariffDetails = tariffDetails.trim(),
                switchDisadvantages = switchDisadvantages.trim(),
                bestTariffConfirmedAt = if (isBestTariff) System.currentTimeMillis() else 0L
            )
            // The same contract again (e.g. to add its individual data) must not become a second Fixposten
            val sameContract = repository.getFixedItemsOnce().firstOrNull {
                it.isActive && it.isContract && it.type == entity.type && entity.providerName.isNotBlank() &&
                    it.providerName.equals(entity.providerName, ignoreCase = true) &&
                    IndividualTariff.kindOf(it) == IndividualTariff.kindOf(entity) &&
                    it.interval == entity.interval && CsvBankImporter.isPlausibleFixedAmount(it, entity.amountCents)
            }
            if (sameContract != null) {
                updateContractFromUpload(sameContract, entity)
                return@launchIo
            }
            val savedId = repository.upsertFixedItem(entity)
            val newlyLinked = linkExistingBookings(entity.copy(id = savedId))
            repository.ensureAutoFixedTransactionsForMonth(uiState.value.selectedYearMonth)

            val now = System.currentTimeMillis()
            // The document itself is no comparison with other individual offers: only simple tariffs get a hint
            val mayHintCheaper = analysis.hasCheaperOption && analysis.estimatedMonthlySavingsCents > 0L && !isBestTariff &&
                !IndividualTariff.kindOf(entity).needsDetails && !IndividualTariff.hasNonTransferableBenefits(entity)
            var insuranceSnapshotForUndo: InsuranceCheckEntity? = null
            var createdAlertIdForUndo: Long? = null
            // If uploaded document was an insurance contract, automatically link & update InsuranceCheck!
            if (analysis.isInsurance) {
                val insList = repository.getInsuranceChecksOnce()
                val matchedIns = insList.firstOrNull { ins ->
                    (analysis.insuranceType.isNotBlank() &&
                        (ins.insuranceType.contains(analysis.insuranceType, ignoreCase = true) ||
                            analysis.insuranceType.contains(ins.insuranceType, ignoreCase = true))) ||
                        title.contains(ins.insuranceType, ignoreCase = true)
                }
                if (matchedIns != null) {
                    insuranceSnapshotForUndo = matchedIns
                    repository.upsertInsuranceCheck(
                        matchedIns.copy(
                            linkedFixedItemId = savedId,
                            status = InsuranceStatus.COVERED,
                            aiAssessment = if (mayHintCheaper) analysis.assessmentSummary else "",
                            aiSavingsHintCents = if (mayHintCheaper) analysis.estimatedMonthlySavingsCents else 0L,
                            lastCheckedAt = now
                        )
                    )
                }
            }

            if (mayHintCheaper) {
                createdAlertIdForUndo = repository.upsertTariffAlert(
                    TariffAlertEntity(
                        fixedItemId = savedId,
                        title = "Günstigerer Tarif: ${entity.title}",
                        summary = analysis.assessmentSummary,
                        estimatedMonthlySavingsCents = analysis.estimatedMonthlySavingsCents,
                        createdAt = now
                    )
                )
            }

            preferences.setLastInsuranceCheckMillis(now)
            clearUploadedContractAnalysis()
            pushUndo("Vertrag „${entity.title}“ aus Dokument übernommen${linkedSuffix(newlyLinked.size)}") {
                newlyLinked.forEach { repository.upsertTransaction(it) }
                repository.deleteFixedItemWithAutoPlaceholders(entity.copy(id = savedId))
                insuranceSnapshotForUndo?.let { repository.upsertInsuranceCheck(it) }
                createdAlertIdForUndo?.let { repository.dismissTariffAlert(it) }
            }
        }
    }

    private suspend fun updateContractFromUpload(existing: FixedItemEntity, uploaded: FixedItemEntity) {
        val updated = uploaded.copy(
            id = existing.id,
            title = existing.title,
            dayOfMonth = existing.dayOfMonth,
            categoryId = existing.categoryId ?: uploaded.categoryId,
            accountId = existing.accountId ?: uploaded.accountId,
            startYearMonth = existing.startYearMonth,
            tariffDetails = uploaded.tariffDetails.ifBlank { existing.tariffDetails },
            switchDisadvantages = uploaded.switchDisadvantages.ifBlank { existing.switchDisadvantages },
            bestTariffConfirmedAt = maxOf(existing.bestTariffConfirmedAt, uploaded.bestTariffConfirmedAt)
        )
        repository.upsertFixedItem(updated)
        val placeholders = syncAutoPlaceholders(updated)
        if (IndividualTariff.isConfirmedBest(updated)) clearTariffHints(updated)
        clearUploadedContractAnalysis()
        pushUndo("Vertrag „${existing.title}“ mit den Daten aus dem Dokument aktualisiert") {
            repository.upsertFixedItem(existing)
            placeholders.forEach { repository.upsertTransaction(it) }
        }
    }

    fun cancelContractCheck() {
        contractCheckJob?.cancel()
        contractCheckJob = null
        _aiState.value = _aiState.value.copy(
            isCheckingContracts = false,
            contractCheckSummary = "Prüfung abgebrochen."
        )
    }

    fun runContractAndInsuranceCheck() {
        contractCheckJob?.cancel()
        contractCheckJob = viewModelScope.launch {
            _aiState.value = _aiState.value.copy(
                isCheckingContracts = true,
                contractCheckError = null,
                contractCheckSummary = null
            )
            val fixed = withContext(Dispatchers.IO) { repository.getFixedItemsOnce() }
            val currentYm = DateUtils.currentYearMonth()
            val activeContracts = fixed.filter { IndividualTariff.isCheckable(it, currentYm) }
            val contractQuestions = activeContracts.flatMap { IndividualTariff.openQuestions(it) }
                .map { AiLifeQuestion(it.key, it.question, it.placeholder) }

            // Abort immediately if there are no contracts / fixed expenses to check!
            if (activeContracts.isEmpty()) {
                _aiState.value = _aiState.value.copy(
                    isCheckingContracts = false,
                    contractCheckSummary = null
                )
                emitMessage("Keine Verträge oder Fixkosten zum Prüfen vorhanden.")
                return@launch
            }

            val insurances = withContext(Dispatchers.IO) { repository.getInsuranceChecksOnce() }
            val profile = withContext(Dispatchers.IO) { repository.getLifeProfileOnce() }

            val result = withContext(Dispatchers.IO) {
                aiService.checkContractsAndInsurances(fixed, insurances, profile)
            }

            result.onSuccess { check ->
                val cheaper = IndividualTariff.acceptedFindings(check.tariffFindings, fixed)
                val aiQuestions = check.missingQuestions.filter { q -> IndividualTariff.contractIdOf(q.key).let { id -> id == null || contractQuestions.none { IndividualTariff.contractIdOf(it.key) == id } } }
                val questions = contractQuestions + aiQuestions
                // Hints of earlier checks that don't hold for the individual tariff
                withContext(Dispatchers.IO) {
                    val acceptedIds = cheaper.map { it.item.id }.toSet()
                    activeContracts.filter { it.id !in acceptedIds }.forEach { repository.dismissTariffAlertsOf(it.id) }
                }
                val actionableInsurance = check.insuranceAssessments.filter {
                    !it.fitsLifeSituation || it.estimatedMonthlySavingsCents > 0L || it.status == InsuranceStatus.REVIEW_NEEDED
                }
                val now = System.currentTimeMillis()
                withContext(Dispatchers.IO) {
                    preferences.setLastInsuranceCheckMillis(now)
                }

                // Abort cleanly without leaving any AI hint box when nothing actionable was found!
                if (cheaper.isEmpty() && actionableInsurance.isEmpty() && questions.isEmpty()) {
                    withContext(Dispatchers.IO) {
                        insurances.filter { it.aiAssessment.isNotBlank() && it.status == InsuranceStatus.COVERED && it.aiSavingsHintCents <= 0L }
                            .forEach { repository.upsertInsuranceCheck(it.copy(aiAssessment = "")) }
                    }
                    _aiState.value = _aiState.value.copy(
                        isCheckingContracts = false,
                        contractCheckSummary = null,
                        missingLifeQuestions = emptyList()
                    )
                    emitMessage("Prüfung beendet: Alles optimal, kein Handlungsbedarf.")
                    return@launch
                }

                withContext(Dispatchers.IO) {
                    check.insuranceAssessments.forEach { assess ->
                        val matched = insurances.firstOrNull {
                            it.insuranceType.equals(assess.insuranceType, ignoreCase = true) ||
                                it.insuranceType.contains(assess.insuranceType, ignoreCase = true)
                        }
                        if (matched != null) {
                            val linked = fixed.firstOrNull { it.id == matched.linkedFixedItemId }
                            val isKept = linked != null && IndividualTariff.isConfirmedBest(linked)
                            val accepted = cheaper.firstOrNull { it.item.id == linked?.id }
                            val effectiveStatus = if (isKept) InsuranceStatus.COVERED else assess.status
                            val effectiveSavings = if (linked == null) assess.estimatedMonthlySavingsCents else accepted?.monthlySavingsCents ?: 0L
                            val hasActionableNote = !isKept && (
                                effectiveStatus == InsuranceStatus.REVIEW_NEEDED ||
                                    !assess.fitsLifeSituation ||
                                    effectiveSavings > 0L
                                )
                            repository.upsertInsuranceCheck(
                                matched.copy(
                                    status = effectiveStatus,
                                    aiAssessment = if (hasActionableNote) assess.assessment else "",
                                    aiSavingsHintCents = effectiveSavings,
                                    lastCheckedAt = now
                                )
                            )
                        }
                    }

                    cheaper.forEach { finding ->
                        repository.upsertActiveTariffAlert(
                            TariffAlertEntity(
                                fixedItemId = finding.item.id,
                                title = "Günstigerer Tarif: ${finding.item.title}",
                                summary = finding.summary,
                                estimatedMonthlySavingsCents = finding.monthlySavingsCents,
                                createdAt = now
                            )
                        )
                    }
                    val notifySettings = preferences.getSettingsOnce()
                    if (cheaper.isNotEmpty() && notifySettings.tariffCheckEnabled) {
                        val totalSave = cheaper.sumOf { it.monthlySavingsCents }
                        NotificationHelper.showTariffSavingsNotification(
                            context = getApplication(),
                            title = "Günstigere Vertragstarife gefunden",
                            message = if (notifySettings.appLockEnabled) "Details siehst du in FinTrack."
                            else "Geschätztes Sparpotenzial: ca. ${CurrencyUtils.formatEuro(totalSave)}/Monat."
                        )
                    }
                }
                val actionableSummary = if (cheaper.isNotEmpty() || actionableInsurance.isNotEmpty()) {
                    check.overallSummary.trim().takeIf { it.isNotBlank() }
                } else {
                    null
                }
                _aiState.value = _aiState.value.copy(
                    isCheckingContracts = false,
                    contractCheckSummary = actionableSummary,
                    missingLifeQuestions = questions
                )
            }.onFailure { err ->
                _aiState.value = _aiState.value.copy(
                    isCheckingContracts = false,
                    contractCheckError = err.localizedMessage ?: "Tarif- & Versicherungscheck fehlgeschlagen."
                )
            }
        }
    }

    fun submitLifeFollowUpAnswers(answers: Map<String, String>) {
        launchIo {
            val current = repository.getLifeProfileOnce()
            val merged = runCatching { JSONObject(current.extraAnswersJson) }.getOrDefault(JSONObject())
            val questionByKey = _aiState.value.missingLifeQuestions.associateBy { it.key }
            val contracts = repository.getFixedItemsOnce().associateBy { it.id }.toMutableMap()
            answers.filterValues { it.isNotBlank() }.forEach { (k, v) ->
                val contract = IndividualTariff.contractIdOf(k)?.let { contracts[it] }
                if (contract != null) {
                    val updated = IndividualTariff.withAnswer(contract, questionByKey[k]?.question ?: k, v)
                    contracts[contract.id] = updated
                    repository.upsertFixedItem(updated)
                } else {
                    merged.put(k, v.trim())
                }
            }
            repository.upsertLifeProfile(current.copy(extraAnswersJson = merged.toString()))
            _aiState.value = _aiState.value.copy(missingLifeQuestions = emptyList())
            runContractAndInsuranceCheck()
        }
    }

    // --- Budget Suggestions (in Settings, editable before saving) ---

    fun loadBudgetSuggestions() {
        viewModelScope.launch {
            _aiState.value = _aiState.value.copy(
                isLoadingBudgetSuggestions = true,
                budgetSuggestionsError = null
            )
            val state = uiState.value
            val existingMonthlySum = state.monthlyBudgets.sumOf { it.budget.limitCents }
            val unallocatedMonthlyIncome = state.overview.totalMonthlyIncomeCents -
                state.overview.fixedExpensesCents -
                existingMonthlySum
            val summary = buildString {
                appendLine("Monatseinkommen: ${CurrencyUtils.formatEuro(state.overview.totalMonthlyIncomeCents)}")
                appendLine("Fixkosten/Monat: ${CurrencyUtils.formatEuro(state.overview.fixedExpensesCents)}")
                appendLine("Summe bestehender Monatsbudgets: ${CurrencyUtils.formatEuro(existingMonthlySum)}")
                appendLine("Verbleibender unbudgetierter Einkommens-Spielraum im Monat: ${CurrencyUtils.formatEuro(unallocatedMonthlyIncome)}")
                appendLine("Freies Jahresgeld: ${CurrencyUtils.formatEuro(state.freeYearMoneyCents)}")
                appendLine("Bestehende Monatsbudgets: ${state.monthlyBudgets.joinToString { "${it.budget.name} (Kategorie: ${it.category?.name ?: it.budget.name}, Limit: ${CurrencyUtils.formatEuro(it.effectiveLimitCents)}, verbraucht ${it.percentInt}%)" }.ifBlank { "keine" }}")
                appendLine("Bestehende Jahresbudgets: ${state.annualBudgets.joinToString { "${it.budget.name} (Kategorie: ${it.category?.name ?: it.budget.name}, Limit: ${CurrencyUtils.formatEuro(it.effectiveLimitCents)})" }.ifBlank { "keine" }}")
                val refundShares = FinanceCalculator.buildRefundShares(state.allTransactions)
                val topSpending = state.transactionsForMonth
                    .filter { it.fixedItemId == null }
                    .groupBy { tx -> state.categories.firstOrNull { it.id == tx.categoryId }?.name ?: "Sonstiges" }
                    .mapValues { (_, list) ->
                        // Only this month's share of spread costs, minus refunds that belong to this month
                        list.sumOf { FinanceCalculator.expenseImpactForMonth(it, state.selectedYearMonth) } -
                            list.sumOf {
                                FinanceCalculator.refundImpactForMonth(
                                    it,
                                    state.selectedYearMonth,
                                    FinanceCalculator.refundShareOf(it, refundShares)
                                )
                            }
                    }
                    .filterValues { it > 0L }
                if (topSpending.isNotEmpty()) {
                    appendLine("Variable Ausgaben diesen Monat: ${topSpending.entries.joinToString { "${it.key}: ${CurrencyUtils.formatEuro(it.value)}" }}")
                }
                val monthlyCats = state.categories.filter { !it.isIncome && it.budgetPeriod != BudgetPeriod.ANNUAL }.map { it.name }
                val annualCats = state.categories.filter { !it.isIncome && it.budgetPeriod == BudgetPeriod.ANNUAL }.map { it.name }
                if (monthlyCats.isNotEmpty()) {
                    appendLine("Monatsbudget-Kategorien: ${monthlyCats.joinToString()}")
                }
                if (annualCats.isNotEmpty()) {
                    appendLine("Jahresbudget-Kategorien: ${annualCats.joinToString()}")
                }
            }
            val expenseCats = state.categories.filter { !it.isIncome }.map { it.name }
            val result = withContext(Dispatchers.IO) {
                aiService.generateBudgetSuggestions(summary, expenseCats)
            }
            result.onSuccess { list ->
                val allExistingBudgets = (state.monthlyBudgets + state.annualBudgets).map { it.budget }
                val validList = FinanceCalculator.filterValidBudgetSuggestions(
                    suggestions = list,
                    categories = state.categories,
                    existingBudgets = allExistingBudgets,
                    monthlyIncomeCents = state.overview.totalMonthlyIncomeCents,
                    monthlyFixedExpensesCents = state.overview.fixedExpensesCents,
                    freeYearMoneyCents = state.freeYearMoneyCents
                )
                _aiState.value = _aiState.value.copy(
                    isLoadingBudgetSuggestions = false,
                    budgetSuggestions = validList
                )
                if (validList.isEmpty()) {
                    emitMessage("Aktuell sind keine Budget-Anpassungen erforderlich.")
                }
            }.onFailure { err ->
                _aiState.value = _aiState.value.copy(
                    isLoadingBudgetSuggestions = false,
                    budgetSuggestionsError = err.localizedMessage ?: "Vorschläge konnten nicht geladen werden."
                )
            }
        }
    }

    // --- Budget Threshold Notifications ---

    private suspend fun checkAndNotifyBudgets(yearMonth: String) =
        BudgetAlerts.checkAndNotify(getApplication(), repository, preferences, yearMonth)

    // --- What-If Planner Sandbox ---

    fun initializePlannerFromCurrentData() {
        val state = uiState.value
        val items = mutableListOf<PlannerItem>()
        // The plan starts today: Fixposten active now or starting later (they count from their start month on);
        // ended ones are left out
        val activeYm = DateUtils.currentYearMonth()
        fun relevant(f: FixedItemEntity): Boolean =
            FinanceCalculator.isFixedItemActiveInMonth(f, activeYm) ||
                (f.isActive && f.startYearMonth.isNotBlank() && f.startYearMonth > activeYm)
        state.fixedIncomeItems.filter { relevant(it) }.forEach { f ->
            items.add(
                PlannerItem(
                    id = "inc_${f.id}",
                    title = f.title,
                    amountCents = f.monthlyEquivalentCents(),
                    divisor = 1,
                    isIncome = true,
                    startYearMonth = f.startYearMonth,
                    endYearMonth = FinanceCalculator.effectiveEndYearMonth(f).orEmpty()
                )
            )
        }
        state.fixedExpenseItems.filter { relevant(it) }.forEach { f ->
            items.add(
                PlannerItem(
                    id = "fix_${f.id}",
                    title = f.title,
                    amountCents = f.monthlyEquivalentCents(),
                    divisor = 1,
                    isIncome = false,
                    startYearMonth = f.startYearMonth,
                    endYearMonth = FinanceCalculator.effectiveEndYearMonth(f).orEmpty()
                )
            )
        }
        // Budgets cover recurring monthly variable spending only (use baseLimitCents so one-off allocations don't skew permanent simulation)
        state.monthlyBudgets.forEach { bp ->
            if (bp.baseLimitCents > 0L) {
                items.add(PlannerItem(id = "bud_${bp.budget.id}", title = bp.budget.name, amountCents = bp.baseLimitCents, divisor = 1, isBudget = true))
            }
        }
        _baselinePlannerItems.value = items
        updatePlannerItems(items)
    }

    fun setPlannerHorizonMonths(months: Int) {
        val safe = months.coerceIn(1, 60)
        _plannerHorizonMonths.value = safe
        recomputePlannerOutputs(_plannerItems.value, _baselinePlannerItems.value, safe)
    }

    fun addPlannerItem(title: String, amountCents: Long, divisor: Int, isIncome: Boolean, isBudget: Boolean) {
        val newItem = PlannerItem(
            id = "custom_${System.currentTimeMillis()}",
            title = title.trim(),
            amountCents = amountCents.coerceAtLeast(100L),
            divisor = divisor.coerceIn(1, 12),
            isIncome = isIncome,
            isBudget = isBudget,
            isEnabled = true
        )
        updatePlannerItems(_plannerItems.value + newItem)
    }

    fun updatePlannerItem(updated: PlannerItem) {
        updatePlannerItems(_plannerItems.value.map { if (it.id == updated.id) updated else it })
    }

    fun removePlannerItem(id: String) {
        updatePlannerItems(_plannerItems.value.filterNot { it.id == id })
    }

    private fun updatePlannerItems(list: List<PlannerItem>) {
        _plannerItems.value = list
        recomputePlannerOutputs(list, _baselinePlannerItems.value, _plannerHorizonMonths.value)
    }

    private fun recomputePlannerOutputs(
        simulated: List<PlannerItem>,
        baseline: List<PlannerItem>,
        horizonMonths: Int
    ) {
        _plannerResult.value = FinanceCalculator.computePlannerResult(simulated, DateUtils.currentYearMonth())
        val currentState = uiState.value
        // Today's wealth is the start: the projection begins in the current month, not in the month shown
        _plannerProjection.value = FinanceCalculator.computePlannerProjection(
            startYearMonth = DateUtils.currentYearMonth(),
            startingWealthCents = currentState.totalWealthCents,
            simulatedItems = simulated,
            baselineItems = baseline,
            horizonMonths = horizonMonths
        )
    }

    // --- Settings Toggles, Backup & Delete ---

    fun setThemeMode(mode: ThemeMode) = viewModelScope.launch { preferences.setThemeMode(mode) }
    fun setTransactionSortMode(modeName: String) = viewModelScope.launch { preferences.setTransactionSortMode(modeName) }
    fun setHideAnnualTransactions(hide: Boolean) = viewModelScope.launch { preferences.setHideAnnualTransactions(hide) }
    fun setOnboardingDone(done: Boolean) = viewModelScope.launch { preferences.setOnboardingDone(done) }

    /** Installs that already hold accounts or bookings never see the setup wizard. */
    private suspend fun markOnboardingDoneForExistingData() {
        if (preferences.getSettingsOnce().onboardingDone) return
        if (repository.getAccountsOnce().isNotEmpty() || repository.getAllTransactionsOnce().isNotEmpty()) {
            preferences.setOnboardingDone(true)
        }
    }
    fun setBudgetAlertsEnabled(enabled: Boolean) = viewModelScope.launch { preferences.setBudgetAlertsEnabled(enabled) }
    fun setBudgetAlertThreshold(percent: Int) = viewModelScope.launch { preferences.setBudgetAlertThreshold(percent) }
    fun setFinancialMonthStartDay(day: Int) = viewModelScope.launch { preferences.setFinancialMonthStartDay(day) }
    fun setAppLockEnabled(enabled: Boolean) = viewModelScope.launch { preferences.setAppLockEnabled(enabled) }
    fun setSavingsGoalsEnabled(enabled: Boolean) = viewModelScope.launch { preferences.setSavingsGoalsEnabled(enabled) }

    fun setGeminiApiKey(apiKey: String) {
        viewModelScope.launch {
            val cleaned = apiKey.trim()
            try {
                preferences.setGeminiApiKey(cleaned)
                emitMessage(
                    if (cleaned.isEmpty()) "Gemini API Key entfernt"
                    else "Gemini API Key verschlüsselt gespeichert"
                )
            } catch (e: Exception) {
                AppErrorLogger.logError("Einstellungen", "Gemini API Key konnte nicht verschlüsselt werden.", e)
                emitMessage("Gemini API Key konnte nicht sicher gespeichert werden (Android Keystore).")
            }
        }
    }

    fun setAutoMerchantLookupEnabled(enabled: Boolean) =
        viewModelScope.launch { preferences.setAutoMerchantLookupEnabled(enabled) }

    fun setAiFeaturesEnabled(enabled: Boolean) = viewModelScope.launch {
        preferences.setAiFeaturesEnabled(enabled)
        emitMessage(if (enabled) "KI-Funktionen eingeschaltet" else "KI-Funktionen ausgeschaltet – es wird nichts mehr an Google gesendet")
    }

    fun setAiWebSearchEnabled(enabled: Boolean) = viewModelScope.launch {
        preferences.setAiWebSearchEnabled(enabled)
        if (!enabled) preferences.setAutoMerchantLookupEnabled(false)
    }

    /** Answers of the setup wizard's AI step; an entered key is stored encrypted like in the settings. */
    fun applyOnboardingAiChoices(aiEnabled: Boolean, webSearchEnabled: Boolean, tariffCheckEnabled: Boolean, apiKey: String) {
        viewModelScope.launch {
            preferences.setAiChoices(aiEnabled, webSearchEnabled, tariffCheckEnabled)
            val s = preferences.getSettingsOnce()
            TariffCheckJobService.scheduleMonthlyCheck(getApplication(), s.tariffCheckEnabled || s.contractDeadlineAlertsEnabled)
            if (aiEnabled && apiKey.isNotBlank()) {
                try {
                    preferences.setGeminiApiKey(apiKey.trim())
                } catch (e: Exception) {
                    AppErrorLogger.logError("Einrichtung", "Gemini API Key konnte nicht verschlüsselt werden.", e)
                    emitMessage("Gemini API Key konnte nicht sicher gespeichert werden (Android Keystore).")
                }
            }
        }
    }

    fun setTariffCheckEnabled(enabled: Boolean) {
        viewModelScope.launch {
            preferences.setTariffCheckEnabled(enabled)
            val s = preferences.getSettingsOnce()
            TariffCheckJobService.scheduleMonthlyCheck(getApplication(), enabled || s.contractDeadlineAlertsEnabled)
        }
    }

    fun setContractDeadlineAlertsEnabled(enabled: Boolean) {
        launchIo {
            preferences.setContractDeadlineAlertsEnabled(enabled)
            val s = preferences.getSettingsOnce()
            TariffCheckJobService.scheduleMonthlyCheck(getApplication(), s.tariffCheckEnabled || enabled)
            if (enabled) {
                BudgetAlerts.checkAndNotifyContractDeadlines(getApplication(), repository, preferences)
            }
        }
    }

    fun setContractDeadlineLeadDays(days: Int) {
        launchIo {
            preferences.setContractDeadlineLeadDays(days)
            BudgetAlerts.checkAndNotifyContractDeadlines(getApplication(), repository, preferences)
        }
    }

    fun setHideWidgetAmountsWhenLocked(hide: Boolean) {
        launchIo {
            preferences.setHideWidgetAmountsWhenLocked(hide)
            runCatching { FinanzKompassWidgetProvider.updateAllWidgets(getApplication()) }
        }
    }

    fun setLiveCaptureEnabled(enabled: Boolean) {
        viewModelScope.launch {
            preferences.setLiveCaptureEnabled(enabled)
        }
    }

    fun setLiveCaptureBankAccount(bankId: String, accountId: Long?) {
        viewModelScope.launch {
            preferences.setLiveCaptureBankAccount(bankId, accountId)
        }
    }

    fun setTradeRepublicAccountId(accountId: Long?) {
        viewModelScope.launch {
            preferences.setTradeRepublicAccountId(accountId)
            val currentRef = preferences.getSettingsOnce().tradeRepublicReferenceAccountId
            if (accountId != null && currentRef == accountId) {
                preferences.setTradeRepublicReferenceAccountId(null)
            }
        }
    }

    fun setTradeRepublicReferenceAccountId(accountId: Long?) {
        viewModelScope.launch {
            preferences.setTradeRepublicReferenceAccountId(accountId)
        }
    }

    suspend fun buildCsvExportString(): String = withContext(Dispatchers.IO) {
        BackupSerializer.exportTransactionsCsv(
            transactions = repository.getAllTransactionsOnce(),
            accounts = repository.getAccountsOnce(),
            categories = repository.getCategoriesOnce()
        )
    }

    suspend fun buildFullJsonBackupString(): String = withContext(Dispatchers.IO) {
        BackupSerializer.exportFullJson(captureFullSnapshot())
    }

    private suspend fun captureFullSnapshot(): FullBackupPayload {
        return FullBackupPayload(
            accounts = repository.getAccountsOnce(),
            categories = repository.getCategoriesOnce(),
            budgets = repository.getBudgetsOnce(),
            allocations = repository.getBudgetAllocationsOnce(),
            fixedItems = repository.getFixedItemsOnce(),
            transactions = repository.getAllTransactionsOnce(),
            rules = repository.getMerchantRulesOnce(),
            monthlySavings = repository.getMonthlySavingsOnce(),
            savingsGoals = repository.getSavingsGoalsOnce(),
            insuranceChecks = repository.getInsuranceChecksOnce(),
            lifeProfile = repository.getLifeProfileOnce(),
            tariffAlerts = repository.getAllTariffAlertsOnce(),
            iouShares = repository.getIouSharesOnce()
        )
    }

    private suspend fun restoreFullSnapshot(payload: FullBackupPayload) {
        repository.restoreFullSnapshot(
            accounts = payload.accounts,
            categories = payload.categories,
            budgets = payload.budgets,
            allocations = payload.allocations,
            fixedItems = payload.fixedItems,
            transactions = payload.transactions,
            rules = payload.rules,
            monthlySavings = payload.monthlySavings,
            savingsGoals = payload.savingsGoals,
            insuranceChecks = payload.insuranceChecks,
            lifeProfile = payload.lifeProfile,
            tariffAlerts = payload.tariffAlerts,
            iouShares = payload.iouShares
        )
    }

    fun restoreFromJsonBackup(jsonText: String) {
        launchIo { restoreFromJsonBackupNow(jsonText) }
    }

    internal suspend fun restoreFromJsonBackupNow(jsonText: String) {
        val payload = try {
            BackupSerializer.parseFullJson(jsonText)
        } catch (e: com.example.domain.BackupFormatException) {
            // Own texts without file content
            AppErrorLogger.logError("Backup-Wiederherstellung", e.message.orEmpty())
            emitMessage("Backup-Import fehlgeschlagen: ${e.message}")
            return
        } catch (e: Exception) {
            // org.json puts the input into its messages ("… at character N of <whole file>"), i.e. every booking of
            // the backup: only the exception class may go into the log, the snackbar and the stack trace.
            AppErrorLogger.logError(
                "Backup-Wiederherstellung",
                "Datei ist kein gültiges FinTrack-Backup (${e.javaClass.simpleName})"
            )
            emitMessage("Backup-Import fehlgeschlagen: Die Datei ist kein gültiges FinTrack-Backup.")
            return
        }
        try {
            // Any foreign/empty JSON file would otherwise wipe all data and leave only the defaults
            if (payload.accounts.isEmpty() && payload.categories.isEmpty() && payload.transactions.isEmpty()) {
                emitMessage("Backup-Import abgebrochen: Die Datei enthält keine FinTrack-Daten.")
                return
            }
            // Restoring replaces ALL current data – keep a snapshot so the user can undo a wrong file pick
            val previousData = captureFullSnapshot()
            val bankSnapshot = bankStore.load()
            val previousBudgetKeys = preferences.getNotifiedBudgetKeys()
            restoreFullSnapshot(payload)
            resetBankImports(keepAssignments = true)
            preferences.clearNotifiedBudgetKeys()
            pushUndo("Backup wiederhergestellt (${payload.transactions.size} Buchungen)") {
                restoreFullSnapshot(previousData)
                restoreBankState(bankSnapshot)
                // The old data is back, so are its warnings already sent – otherwise they would all come again
                preferences.restoreNotifiedBudgetKeys(previousBudgetKeys)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppErrorLogger.logError("Backup-Wiederherstellung", "Wiederherstellung fehlgeschlagen (${e.javaClass.simpleName})")
            emitMessage("Backup-Import fehlgeschlagen: ${e.localizedMessage ?: "Ungültiges Format"}")
        }
    }

    // --- Error Log Management ---

    fun clearErrorLogs() {
        AppErrorLogger.clearAll()
        emitMessage("Fehler-Protokoll bereinigt")
    }

    fun removeErrorLogEntry(id: String) {
        AppErrorLogger.removeEntry(id)
    }

    fun formatErrorLogsForClipboard(): String = AppErrorLogger.formatAllForClipboard()

    /** Removes the bookings that are certainly stored twice (same bank booking); possible ones need the user. */
    fun removeDuplicateTransactions() {
        launchIo {
            val pairs = CsvBankImporter.findDuplicates(repository.getAllTransactionsOnce()).certain
            if (pairs.isEmpty()) {
                emitMessage("Keine doppelten Buchungen gefunden.")
                return@launchIo
            }
            deleteDuplicatePairsNow(pairs, "${pairs.size} doppelte Buchung(en) entfernt")
        }
    }

    /**
     * Answer to "Mögliche doppelte Buchungen": [remove] deletes the repeated booking of each pair, otherwise both
     * are kept and the pair is not offered again.
     */
    fun resolvePossibleDuplicates(duplicates: List<TransactionEntity>, remove: Boolean) {
        if (duplicates.isEmpty()) return
        launchIo { resolvePossibleDuplicatesNow(duplicates.map { it.id }.toSet(), remove) }
    }

    internal suspend fun resolvePossibleDuplicatesNow(duplicateIds: Set<Long>, remove: Boolean) {
        val settings = preferences.getSettingsOnce()
        val pairs = CsvBankImporter.findDuplicates(
            repository.getAllTransactionsOnce().filter { !it.isHidden },
            settings.keptDuplicatePairs
        ).possible.filter { it.duplicate.id in duplicateIds }
        if (pairs.isEmpty()) return
        if (remove) {
            deleteDuplicatePairsNow(pairs, "${pairs.size} doppelte Buchung(en) entfernt")
        } else {
            val keys = pairs.map { it.key }
            preferences.addKeptDuplicatePairs(keys)
            pushUndo("${pairs.size} Buchung(en) als echt behalten") { preferences.removeKeptDuplicatePairs(keys) }
        }
    }

    /**
     * Deletes the repeated booking of each pair. Refunds, split bookings and IOU shares that pointed to it are moved
     * to the kept twin first, so no link points into the void; undo restores all of it.
     */
    private suspend fun deleteDuplicatePairsNow(pairs: List<CsvBankImporter.DuplicatePair>, label: String) {
        val removedToKeeper = pairs.associate { it.duplicate.id to it.keeper.id }
        fun moved(id: Long?): Long? = id?.let { removedToKeeper[it] ?: it }
        val allBefore = repository.getAllTransactionsOnce()
        val currentById = allBefore.associateBy { it.id }
        // The kept twin takes over what the user set on the removed one: its cost link ("Versand für Verkauf") and
        // its savings goal, so neither the income's net amount nor the goal's progress gets lost
        val inheritedCostLink = mutableMapOf<Long, Long>()
        val inheritedGoal = mutableMapOf<Long, Long>()
        for (pair in pairs) {
            val dup = currentById[pair.duplicate.id] ?: pair.duplicate
            val keeper = currentById[pair.keeper.id] ?: continue
            dup.costOfIncomeTxId?.takeIf {
                keeper.costOfIncomeTxId == null && keeper.type == TransactionType.EXPENSE && keeper.fixedItemId == null
            }?.let { inheritedCostLink[keeper.id] = it }
            dup.savingsGoalId?.takeIf {
                keeper.savingsGoalId == null && keeper.type == TransactionType.INCOME && keeper.fixedItemId == null
            }?.let { inheritedGoal[keeper.id] = it }
        }
        val linkedBefore = allBefore.filter {
            it.id !in removedToKeeper && (
                it.linkedRefundTxId in removedToKeeper || it.splitParentTxId in removedToKeeper ||
                    it.costOfIncomeTxId in removedToKeeper || it.id in inheritedCostLink || it.id in inheritedGoal
                )
        }
        val sharesBefore = repository.getIouSharesOnce().filter {
            it.expenseTransactionId in removedToKeeper || it.settledByTransactionId in removedToKeeper
        }
        val linkedAfter = linkedBefore.map {
            val goalId = it.savingsGoalId ?: inheritedGoal[it.id]
            it.copy(
                linkedRefundTxId = moved(it.linkedRefundTxId),
                splitParentTxId = moved(it.splitParentTxId),
                costOfIncomeTxId = moved(it.costOfIncomeTxId ?: inheritedCostLink[it.id]),
                savingsGoalId = goalId,
                incomeAllocationScope = if (goalId != null) IncomeAllocationScope.SAVINGS_GOAL else it.incomeAllocationScope
            )
        }
        linkedAfter.forEach { repository.upsertTransaction(it) }
        if (sharesBefore.isNotEmpty()) {
            repository.upsertIouShares(sharesBefore.map {
                it.copy(expenseTransactionId = moved(it.expenseTransactionId)!!, settledByTransactionId = moved(it.settledByTransactionId))
            })
        }
        val removed = pairs.map { it.duplicate }
        removed.forEach { repository.deleteTransactionById(it.id) }
        val goalSnapshots = syncSavingsGoalsForChanges(
            linkedBefore.zip(linkedAfter) + removed.map { (currentById[it.id] ?: it) to null }
        )
        pushUndo(label) {
            repository.insertTransactions(removed)
            linkedBefore.forEach { repository.upsertTransaction(it) }
            if (sharesBefore.isNotEmpty()) repository.upsertIouShares(sharesBefore)
            goalSnapshots.forEach { repository.upsertSavingsGoal(it) }
        }
    }

    fun deleteAllTransactionsOnly() {
        launchIo { deleteAllTransactionsOnlyNow() }
    }

    internal suspend fun deleteAllTransactionsOnlyNow() {
        val backup = repository.getAllTransactionsOnce()
        val iouBackup = repository.getIouSharesOnce()
        val bankSnapshot = bankStore.load()
        val previousBudgetKeys = preferences.getNotifiedBudgetKeys()
        repository.clearTransactionsOnly()
        resetBankImports(keepAssignments = true)
        preferences.clearNotifiedBudgetKeys()
        pushUndo("Alle Buchungen (${backup.size}) gelöscht") {
            if (backup.isNotEmpty()) repository.insertTransactions(backup)
            if (iouBackup.isNotEmpty()) repository.upsertIouShares(iouBackup)
            restoreBankState(bankSnapshot)
            preferences.restoreNotifiedBudgetKeys(previousBudgetKeys)
        }
    }

    fun deleteEverythingAndReset() {
        launchIo { deleteEverythingAndResetNow() }
    }

    internal suspend fun deleteEverythingAndResetNow() {
        val snapshot = captureFullSnapshot()
        val bankSnapshot = bankStore.load()
        val previousBudgetKeys = preferences.getNotifiedBudgetKeys()
        val previousSettings = preferences.getSettingsOnce()
        repository.clearAllAndReseed()
        resetBankImports(keepAssignments = false)
        preferences.clearNotifiedBudgetKeys()
        // The accounts are gone and new ones get new ids: live capture would book nowhere and the settings would
        // still show the banks as "Live". Like the Enable Banking assignments, they have to be chosen again.
        preferences.setTradeRepublicAccountId(null)
        preferences.setTradeRepublicReferenceAccountId(null)
        preferences.setLiveCaptureBankAccounts(emptyMap())
        _selectedYearMonth.value = DateUtils.currentYearMonth()
        pushUndo("Alle Daten zurückgesetzt") {
            restoreFullSnapshot(snapshot)
            restoreBankState(bankSnapshot)
            preferences.restoreNotifiedBudgetKeys(previousBudgetKeys)
            // The accounts are back with their old ids, so the old assignments fit again
            preferences.setTradeRepublicAccountId(previousSettings.tradeRepublicAccountId)
            preferences.setTradeRepublicReferenceAccountId(previousSettings.tradeRepublicReferenceAccountId)
            preferences.setLiveCaptureBankAccounts(previousSettings.liveCaptureBankAccounts)
        }
    }

    /**
     * Like a fresh install: besides all data also settings, Gemini API Key, Enable Banking access and error log.
     * There is no undo – the access data can't be kept around for it.
     */
    fun resetAppCompletely() {
        launchIo { resetAppCompletelyNow() }
    }

    internal suspend fun resetAppCompletelyNow() {
        if (isCommittingCsvImport.get()) {
            emitMessage("Ein Import läuft noch. Bitte danach erneut zurücksetzen.")
            return
        }
        try {
            // No bank action or sync (also the background job) may write old bookings back in between
            bankActionLock.withLock {
                bankSync.exclusive {
                    csvWebLookupJob?.cancel()
                    merchantAiJob?.cancel()
                    contractCheckJob?.cancel()
                    clearCsvPreview()
                    // End the bank sessions where possible; offline the access data is deleted anyway
                    runCatching { bankStore.load().connections.forEach { bankSync.disconnect(it.sessionId) } }
                    // Data first, access data last: an abort never leaves bank access without the app's data reset
                    repository.clearAllAndReseed()
                    preferences.clearAll()
                    bankStore.clear()
                    resetBankImports(keepAssignments = false)
                    AppErrorLogger.clearAll()
                    getApplication<Application>().cacheDir.listFiles()?.forEach { it.deleteRecursively() }
                    // "Wie neu installiert": no Keystore keys, no App Check debug settings, no deleted rows left
                    // in free database pages or the write-ahead log
                    com.example.bank.AndroidKeystoreBox.deleteAppKeys()
                    deleteFirebaseLocalSettings(getApplication())
                    runCatching {
                        val sqlDb = db.openHelper.writableDatabase
                        sqlDb.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
                        sqlDb.execSQL("VACUUM")
                        sqlDb.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
                    }.onFailure { AppErrorLogger.logError("Zurücksetzen", "Datenbank konnte nicht verdichtet werden (${it.javaClass.simpleName})") }
                    TariffCheckJobService.scheduleMonthlyCheck(getApplication(), UserSettings().let {
                        it.tariffCheckEnabled || it.contractDeadlineAlertsEnabled
                    })
                    // Nothing of the old data may stay visible in memory (planner, AI results, bank dialogs)
                    _aiState.value = AiAuxiliaryState()
                    _bankState.value = BankUiState()
                    refreshBankState()
                    _balanceTakeover.value = null
                    _plannerItems.value = emptyList()
                    _baselinePlannerItems.value = emptyList()
                    _plannerResult.value = FinanceCalculator.computePlannerResult(emptyList())
                    _plannerProjection.value =
                        FinanceCalculator.computePlannerProjection(DateUtils.currentYearMonth(), 0L, emptyList())
                    _selectedYearMonth.value = DateUtils.currentYearMonth()
                    // Last, so that no undo step pushed meanwhile could write old data back
                    _undoStack.value = emptyList()
                }
            }
            NotificationManagerCompat.from(getApplication()).cancelAll()
            emitMessage("FinTrack wurde vollständig zurückgesetzt")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppErrorLogger.logError("Zurücksetzen", "App konnte nicht vollständig zurückgesetzt werden", e)
            emitMessage("Zurücksetzen fehlgeschlagen. Bitte erneut versuchen.")
        }
    }

    /** Puts the Enable Banking state (first import done, seen bookings, account assignment) back for an undo. */
    private fun restoreBankState(snapshot: BankState) {
        runCatching {
            val current = bankStore.load()
            // Only the import state of the same connections; access data changed meanwhile stays as it is
            if (current.connections.map { it.sessionId }.toSet() == snapshot.connections.map { it.sessionId }.toSet()) {
                bankSync.restoreStateSnapshot(current.copy(connections = snapshot.connections))
            }
        }.onFailure { AppErrorLogger.logError("Bankverbindung", "Wiederherstellen fehlgeschlagen", it) }
        refreshBankState()
    }

    // --- Bank connection (Enable Banking) ---

    private fun refreshBankState() {
        val stored: BankState = bankStore.load()
        _bankState.update {
            it.copy(
                isConfigured = stored.isConfigured,
                applicationId = stored.applicationId,
                connections = stored.connections,
                isWaitingForReturn = stored.pending != null
            )
        }
        BankSyncJobService.schedule(
            getApplication(),
            stored.connections.any { c -> c.accounts.any { it.firstImportDone && it.localAccountId != null } }
        )
    }

    private fun resetBankImports(keepAssignments: Boolean) {
        runCatching { bankSync.onAllDataReplaced(keepAssignments) }
            .onFailure { AppErrorLogger.logError("Bankverbindung", "Zurücksetzen fehlgeschlagen", it) }
        refreshBankState()
    }

    /**
     * Runs one bank action after the other and shows its result in the bank screen. Nothing is dropped: coming back from
     * the bank also starts the automatic sync, and the one-time code must not get lost because of it.
     */
    private fun bankAction(block: suspend () -> String) {
        launchIo {
            bankActionLock.withLock {
                _bankState.update { it.copy(isBusy = true, message = "") }
                val message = try {
                    block()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    BankSyncManager.germanMessage(e)
                }
                runCatching { refreshBankState() }
                _bankState.update { it.copy(isBusy = false, message = message) }
            }
        }
    }

    fun configureBankAccess(applicationId: String, keyFile: Uri) = bankAction {
        val pem = getApplication<Application>().contentResolver.openInputStream(keyFile)?.use { input ->
            val bytes = ByteArray(MAX_KEY_FILE_BYTES)
            var size = 0
            while (size < bytes.size) {
                val read = input.read(bytes, size, bytes.size - size)
                if (read < 0) break
                size += read
            }
            String(bytes, 0, size, Charsets.UTF_8)
        } ?: throw IllegalStateException("Die Schlüsseldatei konnte nicht gelesen werden.")
        bankSync.configure(applicationId, pem, BuildConfig.BANK_REDIRECT_URL)
            ?: "Zugang geprüft und verschlüsselt gespeichert. Lösche die .pem-Datei jetzt aus den Downloads."
    }

    fun loadBanks() = bankAction {
        val banks = bankSync.availableBanks()
        _bankState.update { it.copy(banks = banks) }
        ""
    }

    fun startBankAuthorization(bank: BankInfo) = bankAction {
        val url = bankSync.startAuthorization(bank, BuildConfig.BANK_REDIRECT_URL)
        _bankState.update { it.copy(openUrl = url) }
        ""
    }

    fun onBankUrlOpened(opened: Boolean) {
        _bankState.update {
            it.copy(openUrl = null, message = if (opened) it.message else "Auf diesem Handy wurde kein Browser gefunden.")
        }
    }

    fun finishBankAuthorization(url: String) = bankAction {
        val connection = bankSync.finishAuthorization(url, BuildConfig.BANK_REDIRECT_URL)
        if (connection == null) {
            "Diese Adresse gehört zu keiner offenen Anmeldung. Starte die Verbindung bitte neu."
        } else {
            emitMessage("${connection.bankName} verbunden")
            "${connection.bankName} verbunden. Ordne jetzt die Konten zu."
        }
    }

    fun assignBankAccount(identificationHash: String, localAccountId: Long?) = bankAction {
        bankSync.assignAccount(identificationHash, localAccountId)
        ""
    }

    fun disconnectBank(sessionId: String) = bankAction {
        bankSync.disconnect(sessionId)
        "Verbindung getrennt. Deine Buchungen bleiben erhalten."
    }

    fun removeBankAccess() = bankAction {
        bankStore.load().connections.forEach { bankSync.disconnect(it.sessionId) }
        bankStore.clear()
        "Zugang gelöscht. Deine Buchungen bleiben erhalten."
    }

    /** Shows the first bookings in the import preview. Nothing is stored before the user confirms. */
    fun prepareFirstBankImport(identificationHash: String) = bankAction {
        val first = bankSync.prepareFirstImport(identificationHash)
        if (first.result.items.none { !it.isDuplicate }) {
            bankSync.confirmFirstImport(first)
            "Alles schon vorhanden. Neue Buchungen kommen ab jetzt automatisch. ${first.notice}".trim()
        } else {
            clearCsvPreview()
            pendingFirstImport = first
            _aiState.update { it.copy(csvPreview = first.result, isBankPreview = true) }
            startCsvUnknownMerchantWebLookup(first.result, repository.getCategoriesOnce())
            first.notice
        }
    }

    private fun confirmFirstBankImport(first: FirstImport) {
        pendingFirstImport = null
        bankSync.confirmFirstImport(first)
        refreshBankState()
    }

    fun syncBanks(trigger: SyncTrigger = SyncTrigger.MANUAL) {
        // Nothing to do without an automatically synced account; don't disturb an open import preview either
        if (_aiState.value.csvPreview != null) return
        if (trigger == SyncTrigger.APP_OPENED && _bankState.value.connections.none { c -> c.accounts.any { it.firstImportDone } }) return
        bankAction {
            val summary = bankSync.sync(trigger)
            summary.undoSteps.forEach { pushUndo(it.label, it.revert) }
            if (summary.importedCount > 0) {
                markCertainTransfers()
                summary.months.sorted().forEach { checkAndNotifyBudgets(it) }
            }
            when {
                summary.errors.isNotEmpty() -> {
                    if (trigger == SyncTrigger.APP_OPENED) emitMessage(summary.errors.first())
                    summary.errors.distinct().joinToString("\n")
                }
                trigger != SyncTrigger.MANUAL -> ""
                summary.importedCount > 0 -> "${summary.importedCount} neue Buchung(en) übernommen."
                summary.attemptedAccounts == 0 -> "Gerade ist kein Abruf möglich (Tageslimit der Bank oder noch kein Konto eingerichtet)."
                else -> "Keine neuen Buchungen."
            }
        }
    }

    private data class CoreDataBundle(
        val accounts: List<AccountEntity>,
        val categories: List<CategoryEntity>,
        val budgets: List<BudgetEntity>,
        val allocations: List<BudgetAllocationEntity>,
        val fixedItems: List<FixedItemEntity>
    )

    private data class SecondaryDataBundle(
        val transactions: List<TransactionEntity>,
        val rules: List<MerchantRuleEntity>,
        val savings: List<MonthlySavingsEntity>,
        val goals: List<SavingsGoalEntity>,
        val insurances: List<InsuranceCheckEntity>,
        val iouShares: List<IouShareEntity>
    )

    private data class MetaDataBundle(
        val profile: UserLifeProfileEntity,
        val alerts: List<TariffAlertEntity>,
        val settings: UserSettings,
        val selectedYearMonth: String,
        val todayDateKey: Int,
        val undoStack: List<UndoEntry>
    )
}

/** Removes the SharedPreferences Firebase keeps for App Check (debug token) and its own state. */
internal fun deleteFirebaseLocalSettings(context: android.content.Context) {
    val dir = java.io.File(context.applicationInfo.dataDir, "shared_prefs")
    dir.listFiles()
        ?.filter { it.name.startsWith("com.google.firebase") && it.name.endsWith(".xml") }
        ?.forEach { file -> runCatching { context.deleteSharedPreferences(file.name.removeSuffix(".xml")) } }
}

/** Largest CSV file read for an import (20 MB). */
internal const val MAX_CSV_BYTES = 20 * 1024 * 1024

internal class CsvTooLargeException : Exception("Die Datei ist größer als 20 MB – das ist keine Kontoauszugs-CSV.")

/** Reads at most [limit] bytes (InputStream.readNBytes needs API 33). */
internal fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    var total = 0
    while (total < limit) {
        val read = read(buffer, 0, minOf(buffer.size, limit - total))
        if (read < 0) break
        out.write(buffer, 0, read)
        total += read
    }
    return out.toByteArray()
}
