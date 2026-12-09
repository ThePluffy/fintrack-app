package com.example.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope as androidxViewModelScope
import com.example.ai.FinanceAiService
import com.example.bank.BankStore
import com.example.bank.BankSyncManager
import com.example.bank.FirstImport
import com.example.bank.PsuHeaders
import com.example.bank.SyncTrigger
import com.example.data.db.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.BudgetAllocationEntity
import com.example.data.model.BudgetEntity
import com.example.data.model.BudgetPeriod
import com.example.data.model.CategoryEntity
import com.example.data.model.ExpenseAllocationMode
import com.example.data.model.FixedItemEntity
import com.example.data.model.FixedItemType
import com.example.data.model.InsuranceCheckEntity
import com.example.data.model.IouShareEntity
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.MonthlySavingsEntity
import com.example.data.model.SavingsGoalEntity
import com.example.data.model.TariffAlertEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.model.UserLifeProfileEntity
import com.example.data.prefs.UserPreferencesRepository
import com.example.data.prefs.UserSettings
import com.example.data.repository.FinanceRepository
import com.example.data.repository.ImportCommitter
import com.example.domain.AccountBalanceCalculations
import com.example.domain.AnnualPoolCalculations
import com.example.domain.BookingImpactCalculations
import com.example.domain.BudgetCalculations
import com.example.domain.ContractDeadlines
import com.example.domain.CsvDuplicateDetection
import com.example.domain.CsvLiveCaptureMatching
import com.example.domain.DateUtils
import com.example.domain.FixedItemCalculations
import com.example.domain.IouMatcher
import com.example.domain.MerchantNameRefiner
import com.example.domain.OverviewCalculations
import com.example.domain.OwnTransferMatcher
import com.example.domain.PayPalTransferMatcher
import com.example.domain.PlannerCalculations
import com.example.domain.PlannerItem
import com.example.domain.PlannerProjection
import com.example.domain.PlannerResult
import com.example.domain.TrendAndForecastCalculations
import com.example.system.AppErrorLogger
import com.example.system.BudgetAlerts
import com.example.system.ErrorLogEntry
import com.example.system.FinanzKompassWidgetProvider
import com.example.system.NotificationHelper
import com.example.system.TariffCheckJobService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.CoroutineScope

/** Raise to run the merge of stored push + bank duplicates again (see mergeStoredLiveCaptureDuplicates). */
private const val LIVE_CAPTURE_REPAIR_VERSION = 1

/** Raise when [MerchantNameRefiner] improves, so stored bookings get the new names. */
private const val MERCHANT_NAMES_VERSION = 1

/**
 * The app's single ViewModel. This file holds the state, the combined [uiState], the startup work and the month
 * selection. The user actions live in feature interfaces (mixins) in this package, one file per feature, so
 * callers keep using `viewModel.someAction()` unchanged; [ViewModelCore] declares the shared state they use:
 *
 * - `UiState.kt`: UI state and event data classes
 * - `ViewModelCore.kt`: shared state contract, IO launcher, undo engine, budget threshold notifications
 * - `TransactionHelpers.kt`: sync helpers used when bookings change
 * - `TransferActions.kt`: transfers between own accounts, PayPal debits and releases
 * - `TransactionSaveActions.kt`: saving a booking (saveTransaction / saveTransactionNow)
 * - `TransactionActions.kt`: convert to refund, delete, hide / unhide, quick category
 * - `IouActions.kt`: Auslagen-Tracker (IOU shares)
 * - `BudgetActions.kt`: budgets, allocations, monthly savings, savings goals, AI budget suggestions
 * - `FixedItemActions.kt`: Fixposten and contract decisions
 * - `CategoryActions.kt`, `AccountActions.kt`, `MerchantRuleActions.kt`: master data
 * - `ContractActions.kt`: insurance, life profile, tariff alerts, contract upload and check
 * - `CsvImportActions.kt`: CSV import preview and commit
 * - `AiAssistActions.kt`: AI merchant categorization and receipt scan
 * - `BalanceTakeoverActions.kt`: "Kontostände übernehmen"
 * - `PlannerActions.kt`: what-if planner
 * - `SettingsActions.kt`: settings toggles, backup and restore
 * - `DataMaintenanceActions.kt`: error log, duplicates, delete and reset
 * - `BankConnectionActions.kt`: bank connection (Enable Banking)
 */
class FinanzKompassViewModel @JvmOverloads constructor(
    application: Application,
    dbOverride: AppDatabase? = null,
    runStartupSync: Boolean = true
) : AndroidViewModel(application),
    ViewModelCore,
    TransactionHelpers,
    TransferActions,
    TransactionSaveActions,
    TransactionActions,
    IouActions,
    BudgetActions,
    FixedItemActions,
    CategoryActions,
    AccountActions,
    MerchantRuleActions,
    ContractActions,
    CsvImportActions,
    AiAssistActions,
    BalanceTakeoverActions,
    PlannerActions,
    SettingsActions,
    DataMaintenanceActions,
    BankConnectionActions {

    /** The lifecycle scope, under the name the feature interfaces use (see [ViewModelCore.viewModelScope]). */
    override val viewModelScope: CoroutineScope get() = androidxViewModelScope

    override val db = dbOverride ?: AppDatabase.getInstance(application)
    override val repository = FinanceRepository(db.dao(), db)
    override val importCommitter = ImportCommitter(repository)
    override val preferences = UserPreferencesRepository(application)
    override val aiService = FinanceAiService.fromPreferences(preferences)

    val errorLogs: StateFlow<List<ErrorLogEntry>> = AppErrorLogger.logs

    override val _selectedYearMonth = MutableStateFlow(DateUtils.currentYearMonth())
    override val _todayDateKey = MutableStateFlow(DateUtils.currentDateKey())
    override val _undoStack = MutableStateFlow<List<UndoEntry>>(emptyList())

    override val _aiState = MutableStateFlow(AiAuxiliaryState())
    val aiState: StateFlow<AiAuxiliaryState> = _aiState.asStateFlow()

    override val bankStore = BankStore(application)
    override val bankSync = BankSyncManager(
        repository = repository,
        committer = importCommitter,
        store = bankStore,
        psuHeaders = { PsuHeaders.build(application, it) }
    )
    override val _bankState = MutableStateFlow(BankUiState())
    val bankState: StateFlow<BankUiState> = _bankState.asStateFlow()
    override val bankActionLock = Mutex()

    override val _balanceTakeover = MutableStateFlow<BalanceTakeoverState?>(null)
    val balanceTakeover: StateFlow<BalanceTakeoverState?> = _balanceTakeover.asStateFlow()

    @Volatile
    override var pendingFirstImport: FirstImport? = null

    override var contractCheckJob: Job? = null
    override var csvWebLookupJob: Job? = null
    override val isCommittingCsvImport = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Reading and parsing of the chosen CSV file; cancelled when the preview closes or another import starts. */
    override var csvParseJob: Job? = null

    /** Merchant lookup started from the booking dialog; cancelled when the dialog closes or a new lookup starts. */
    override var merchantAiJob: Job? = null

    override val _plannerItems = MutableStateFlow<List<PlannerItem>>(emptyList())
    val plannerItems: StateFlow<List<PlannerItem>> = _plannerItems.asStateFlow()

    override val _baselinePlannerItems = MutableStateFlow<List<PlannerItem>>(emptyList())

    override val _plannerHorizonMonths = MutableStateFlow(12)
    val plannerHorizonMonths: StateFlow<Int> = _plannerHorizonMonths.asStateFlow()

    override val _plannerResult = MutableStateFlow(PlannerCalculations.computePlannerResult(emptyList()))
    val plannerResult: StateFlow<PlannerResult> = _plannerResult.asStateFlow()

    override val _plannerProjection = MutableStateFlow(
        PlannerCalculations.computePlannerProjection(DateUtils.currentYearMonth(), 0L, emptyList())
    )
    val plannerProjection: StateFlow<PlannerProjection> = _plannerProjection.asStateFlow()

    override val _snackbarEvents = MutableSharedFlow<SnackbarEvent>(extraBufferCapacity = 10)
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

    override val uiState: StateFlow<FinanzKompassUiState> = combine(
        coreDataFlow,
        secondaryDataFlow,
        metaDataFlow
    ) { core, sec, meta ->
        val visibleTransactions = sec.transactions.filter { !it.isHidden }
        val hiddenTransactions = sec.transactions.filter { it.isHidden }

        val availableMonths = BookingImpactCalculations.computeAvailableYearMonths(visibleTransactions)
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

        val accountBalances = AccountBalanceCalculations.computeAccountBalances(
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

        val allBudgetProgress = BudgetCalculations.computeBudgetProgressList(
            budgets = core.budgets,
            categories = core.categories,
            transactions = calcVisible,
            allocations = core.allocations,
            selectedYearMonth = activeYm,
            iouShares = sec.iouShares
        )
        val monthlyBudgets = allBudgetProgress.filter { it.budget.period == BudgetPeriod.MONTHLY }
        val annualBudgets = allBudgetProgress.filter { it.budget.period == BudgetPeriod.ANNUAL }
        val monthlyOverdrawn = BudgetCalculations.computeOverdrawnTotalCents(monthlyBudgets)
        val annualOverdrawn = BudgetCalculations.computeOverdrawnTotalCents(annualBudgets)
        val overdrawnTotal = monthlyOverdrawn + annualOverdrawn

        val annualPool = AnnualPoolCalculations.computeAnnualPoolBreakdown(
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
        val totalSavedYear = AnnualPoolCalculations.computeTotalSavedInYearCents(activeYear, sec.savings, calcVisible)
        val currentMonthSaving = sec.savings.firstOrNull { it.yearMonth == activeYm }

        // Including hidden bookings (the calculator skips them): a removed auto-booking means "not due this month"
        val overview = OverviewCalculations.computeOverviewSummary(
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
        val plannedFreeMoney = OverviewCalculations.computePlannedFreeMoneySummary(
            selectedYearMonth = activeYm,
            fixedItems = core.fixedItems,
            overview = overview,
            budgets = core.budgets,
            allocations = core.allocations
        )

        // Auto-generated Fixposten placeholders that are already covered by a real booking (e.g. an annual
        // insurance spread over 12 months) are ignored in every calculation – so they must not show up as a
        // second booking for the same cost in the month list either.
        val coverageKeys = FixedItemCalculations.realFixedCoverageKeys(visibleTransactions)
        val refundShares = BookingImpactCalculations.buildRefundShares(visibleTransactions)
        val txForMonth = visibleTransactions.filter { tx ->
            !FixedItemCalculations.isSupersededAutoPlaceholder(tx, coverageKeys) && (
            tx.yearMonth == activeYm ||
                (tx.type == TransactionType.EXPENSE &&
                    tx.allocationMode != ExpenseAllocationMode.SINGLE_MONTH &&
                    BookingImpactCalculations.expenseImpactForMonth(tx, activeYm) > 0L) ||
                (tx.type == TransactionType.REFUND &&
                    activeYm in BookingImpactCalculations.refundEffectMonths(tx, BookingImpactCalculations.refundShareOf(tx, refundShares))) ||
                (tx.type == TransactionType.INCOME && BookingImpactCalculations.incomeImpactForMonth(tx, activeYm) > 0L)
            )
        }

        val trends = TrendAndForecastCalculations.computeTrends(
            selectedYearMonth = activeYm,
            fixedItems = core.fixedItems,
            transactions = calcTransactions,
            categories = core.categories,
            budgets = core.budgets,
            iouShares = sec.iouShares
        )
        val nextForecast = TrendAndForecastCalculations.computeNextMonthForecast(
            activeYm, core.fixedItems, core.budgets, calcTransactions, core.categories, core.allocations, sec.iouShares
        )
        val ytd = TrendAndForecastCalculations.computeYearToDateSummary(activeYear, calcVisible, sec.iouShares)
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
            possibleDuplicates = CsvDuplicateDetection.findDuplicates(visibleTransactions, meta.settings.keptDuplicatePairs).possible,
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
        val merges = CsvLiveCaptureMatching.findStoredLiveCaptureDuplicates(transactions, referenced)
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

    private suspend fun startupStep(name: String, step: suspend () -> Unit) {
        try {
            step()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            AppErrorLogger.logError("App-Start", "Schritt \"$name\" fehlgeschlagen (${e.javaClass.simpleName})", e)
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
