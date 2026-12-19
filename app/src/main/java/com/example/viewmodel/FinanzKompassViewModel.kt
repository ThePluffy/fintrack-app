package com.example.viewmodel

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.UploadedContractAnalysis
import com.example.bank.BankInfo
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
import com.example.data.model.MonthSettingEntity
import com.example.data.model.MonthlySavingsEntity
import com.example.data.model.PlannerScenarioEntity
import com.example.data.model.SavingsGoalEntity
import com.example.data.model.TariffAlertEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.model.UserLifeProfileEntity
import com.example.data.prefs.UserSettings
import com.example.domain.AccountBalanceCalculations
import com.example.domain.AnnualPoolCalculations
import com.example.domain.BookingImpactCalculations
import com.example.domain.BudgetCalculations
import com.example.domain.CashDepositMatcher
import com.example.domain.ContractDeadlines
import com.example.domain.CsvDuplicateDetection
import com.example.domain.CsvLiveCaptureMatching
import com.example.domain.DateUtils
import com.example.domain.FixedItemCalculations
import com.example.domain.ImportPreviewItem
import com.example.domain.IndividualTariff
import com.example.domain.IouMatcher
import com.example.domain.MerchantNameRefiner
import com.example.domain.MonthlyTotalCalculations
import com.example.domain.OverviewCalculations
import com.example.domain.OwnTransferMatcher
import com.example.domain.PayPalTransferMatcher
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
import com.example.ui.sheets.IouShareInput
import com.example.ui.theme.ThemeMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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

/** Raise to run the merge of stored push + bank duplicates again (see mergeStoredLiveCaptureDuplicates). */
private const val LIVE_CAPTURE_REPAIR_VERSION = 1

/** Raise when [MerchantNameRefiner] improves, so stored bookings get the new names. */
private const val MERCHANT_NAMES_VERSION = 1

/**
 * The app's single ViewModel. This file holds the combined [uiState], the startup work, the month selection and the
 * public functions the UI calls. Each of them hands over in one line to a feature class of this package (one file per
 * feature); the feature classes share [ViewModelCore] and get the other features they need in their constructor:
 *
 * - `UiState.kt`: UI state and event data classes
 * - `ViewModelCore.kt`: shared state, IO launcher, undo engine, budget threshold notifications
 * - `BankStatus.kt`: bank connection state shown in the UI and the bank action lock
 * - `TransactionHelpers.kt`: sync helpers used when bookings change
 * - `TransferActions.kt`: transfers between own accounts, PayPal debits and releases
 * - `TransactionSaveActions.kt`: saving a booking (saveTransaction / saveTransactionNow)
 * - `TransactionActions.kt`: convert to refund, delete, hide / unhide, quick category
 * - `IouActions.kt`: verliehenes Geld (IOU shares)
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
) : AndroidViewModel(application) {

    private val core = ViewModelCore(application, dbOverride ?: AppDatabase.getInstance(application), viewModelScope)
    private val repository = core.repository

    /** `internal` so tests can reach the settings. */
    internal val preferences = core.preferences

    val errorLogs: StateFlow<List<ErrorLogEntry>> = AppErrorLogger.logs
    val aiState: StateFlow<AiAuxiliaryState> = core.aiState.asStateFlow()
    val snackbarEvents: SharedFlow<SnackbarEvent> = core.snackbarEvents.asSharedFlow()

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
        ) { goals, insurances, iouShares -> Triple(goals, insurances, iouShares) },
        repository.monthSettings
    ) { (transactions, rules, savings), (goals, insurances, iouShares), monthSettings ->
        SecondaryDataBundle(transactions, rules, savings, goals, insurances, iouShares, monthSettings)
    }

    // Core data flow group 3
    private val metaDataFlow = combine(
        repository.lifeProfile,
        repository.activeTariffAlerts,
        preferences.settingsFlow,
        combine(core.selectedYearMonth, core.todayDateKey) { ym, today -> ym to today },
        core.undoStack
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

        val availableMonths = BookingImpactCalculations.computeAvailableYearMonths(visibleTransactions, sec.iouShares)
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
        fun overviewOf(ym: String, carriedDeficitCents: Long = 0L) = OverviewCalculations.computeOverviewSummary(
            selectedYearMonth = ym,
            financialMonthStartDay = meta.settings.financialMonthStartDay,
            fixedItems = core.fixedItems,
            budgets = core.budgets,
            categories = core.categories,
            transactions = calcTransactions,
            allocations = core.allocations,
            todayDateKey = meta.todayDateKey,
            iouShares = sec.iouShares,
            carriedDeficitCents = carriedDeficitCents
        )
        // A minus of the month before is taken over unless the user switched it off for this month
        val carryOffMonths = sec.monthSettings.filter { !it.carryDeficit }.mapTo(HashSet()) { it.yearMonth }
        val carry = OverviewCalculations.computeCarry(
            selectedYearMonth = activeYm,
            currentYearMonth = currentYm,
            firstYearMonth = availableMonths.firstOrNull(),
            carryOffMonths = carryOffMonths
        ) { ym -> overviewOf(ym).availableCents }
        val overview = overviewOf(activeYm, carry.carriedCents)
        val plannedFreeMoney = OverviewCalculations.computePlannedFreeMoneySummary(
            selectedYearMonth = activeYm,
            fixedItems = core.fixedItems,
            overview = overview,
            budgets = core.budgets,
            allocations = core.allocations
        ).copy(
            previousMonthDeficitCents = carry.previousMonthDeficitCents,
            carryDeficitEnabled = activeYm !in carryOffMonths
        )

        // Auto-generated Fixposten placeholders that are already covered by a real booking (e.g. an annual
        // insurance spread over 12 months) are ignored in every calculation – so they must not show up as a
        // second booking for the same cost in the month list either.
        val coverageKeys = FixedItemCalculations.realFixedCoverageKeys(visibleTransactions)
        val refundShares = BookingImpactCalculations.buildRefundShares(visibleTransactions, sec.iouShares)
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
            annualExpenses = MonthlyTotalCalculations.annualExpenseCategories(
                activeYear, calcTransactions, core.categories, core.budgets, sec.iouShares
            ),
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

    // --- Feature classes (in dependency order) ---

    private val bankStatus = BankStatus(core)
    private val transactionHelpers = TransactionHelpers(core)
    private val transferActions = TransferActions(core)
    private val transactionActions = TransactionActions(core, transactionHelpers, transferActions)
    private val transactionSaveActions = TransactionSaveActions(core, transactionHelpers, transferActions, transactionActions)
    private val iouActions = IouActions(core)
    private val budgetActions = BudgetActions(core, uiState)
    private val fixedItemActions = FixedItemActions(core, transactionHelpers, uiState)
    private val categoryActions = CategoryActions(core)
    private val accountActions = AccountActions(core, bankStatus, uiState)
    private val merchantRuleActions = MerchantRuleActions(core, transactionHelpers)
    private val contractActions = ContractActions(core, transactionHelpers, fixedItemActions, uiState)
    private val aiAssistActions = AiAssistActions(core)
    private val csvImportActions = CsvImportActions(core, transferActions, aiAssistActions, bankStatus, uiState)
    private val bankConnectionActions = BankConnectionActions(core, transferActions, csvImportActions, bankStatus)
    private val balanceTakeoverActions = BalanceTakeoverActions(core, transferActions, bankStatus)
    private val plannerActions = PlannerActions(core, uiState)
    private val settingsActions = SettingsActions(core, bankStatus)
    private val dataMaintenanceActions = DataMaintenanceActions(
        core, transactionHelpers, csvImportActions, settingsActions, bankStatus,
        aiAssistActions, contractActions, balanceTakeoverActions, plannerActions
    )

    val bankState: StateFlow<BankUiState> = bankStatus.state.asStateFlow()
    val balanceTakeover: StateFlow<BalanceTakeoverState?> = balanceTakeoverActions.state
    val plannerItems: StateFlow<List<PlannerItem>> = plannerActions.plannerItems
    val plannerHorizonMonths: StateFlow<Int> = plannerActions.plannerHorizonMonths
    val plannerResult: StateFlow<PlannerResult> = plannerActions.plannerResult
    val plannerProjection: StateFlow<PlannerProjection> = plannerActions.plannerProjection
    val plannerScenarios: StateFlow<List<PlannerScenarioEntity>> = plannerActions.scenarios
    val plannerActiveScenarioId: StateFlow<Long?> = plannerActions.activeScenarioId
    val plannerCompareScenario: StateFlow<PlannerScenarioEntity?> = plannerActions.compareScenario

    /** For tests: the running CSV parse, see [CsvImportActions]. */
    internal val csvParseJob: Job? get() = csvImportActions.csvParseJob

    init {
        if (runStartupSync) {
            viewModelScope.launch(Dispatchers.IO) {
                // Each step on its own: one failing repair must not keep the others (or the bank sync) from running
                startupStep("Gemini-Key") { preferences.prepareGeminiApiKey() }
                startupStep("Grunddaten") { repository.initializeDefaults() }
                startupStep("Einrichtung") { settingsActions.markOnboardingDoneForExistingData() }
                startupStep("Fixposten") { repository.ensureAutoFixedTransactionsForMonth(DateUtils.currentYearMonth()) }
                startupStep("Händlernamen") { refreshStoredMerchantNames() }
                startupStep("Live-Duplikate") { mergeStoredLiveCaptureDuplicates() }
                startupStep("Umbuchungen") { transferActions.markCertainTransfers() }
                startupStep("PayPal") { core.applyPayPalPurposes() }
                startupStep("Erinnerungen") {
                    val settings = preferences.getSettingsOnce()
                    NotificationHelper.ensureChannels(getApplication())
                    TariffCheckJobService.scheduleMonthlyCheck(
                        getApplication(),
                        settings.tariffCheckEnabled || settings.contractDeadlineAlertsEnabled
                    )
                    BudgetAlerts.checkAndNotifyContractDeadlines(getApplication(), repository, preferences)
                }
                startupStep("Bankstatus") { bankStatus.refresh() }
                startupStep("Banksync") { bankConnectionActions.syncBanks(SyncTrigger.APP_OPENED) }
            }
            core.launchIo {
                uiState.collect { st ->
                    if (st.isInitialized) {
                        runCatching { FinanzKompassWidgetProvider.updateAllWidgets(getApplication()) }
                    }
                }
            }
        }
    }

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

    /** Applies an improved merchant recognition once to the imported bookings and learned rules (undoable). */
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
        core.selectedYearMonth.value = yearMonth
        core.launchIo {
            repository.ensureAutoFixedTransactionsForMonth(yearMonth)
        }
    }

    /** Refreshes the current day/month whenever the app returns to the foreground (e.g. after midnight or month rollover). */
    fun onAppForegrounded() {
        val prevToday = core.todayDateKey.value
        val nowToday = DateUtils.currentDateKey()
        if (nowToday != prevToday) {
            val prevYm = DateUtils.formatYearMonthKey(prevToday / 10000, (prevToday / 100) % 100)
            val nowYm = DateUtils.formatYearMonthKey(nowToday / 10000, (nowToday / 100) % 100)
            core.todayDateKey.value = nowToday
            if (nowYm != prevYm && core.selectedYearMonth.value == prevYm) {
                selectYearMonth(nowYm)
            }
        }
        core.launchIo {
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

    // --- Snackbar and undo ---

    fun emitMessage(message: String) = core.emitMessage(message)

    /** For tests and the startup repairs above. */
    internal fun pushUndo(label: String, revert: suspend () -> Unit) = core.pushUndo(label, revert)

    fun undoLastAction() = core.undoLastAction()

    suspend fun undoLastActionNow() = core.undoLastActionNow()

    // --- TransferActions ---
    fun resolveHiddenTransfers(pairs: List<OwnTransferMatcher.TransferPair>, asTransfer: Boolean) =
        transferActions.resolveHiddenTransfers(pairs, asTransfer)
    fun resolvePayPalDebits(debits: List<TransactionEntity>, asTransfer: Boolean) =
        transferActions.resolvePayPalDebits(debits, asTransfer)
    fun resolvePayPalReleases(releases: List<TransactionEntity>, isRealIncome: Boolean) =
        transferActions.resolvePayPalReleases(releases, isRealIncome)

    // --- TransactionSaveActions ---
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
        linkedCostExpenseIds: List<Long>? = null, // Costs of an income ("Versand"); null keeps the current ones
        repaidShareId: Long? = null // Lent money a refund pays back, null = none
    ) = transactionSaveActions.saveTransaction(
        TransactionSaveRequest(
            existing = existing,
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
            linkedCostExpenseIds = linkedCostExpenseIds,
            repaidShareId = repaidShareId
        )
    )
    suspend fun linkedBookingsHint(tx: TransactionEntity, all: List<TransactionEntity>): String? =
        transactionSaveActions.linkedBookingsHint(tx, all)
    suspend fun saveTransactionNow(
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
        linkedCostExpenseIds: List<Long>? = null, // Costs of an income ("Versand"); null keeps the current ones
        repaidShareId: Long? = null // Lent money a refund pays back, null = none
    ) = transactionSaveActions.saveTransactionNow(
        TransactionSaveRequest(
            existing = existing,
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
            linkedCostExpenseIds = linkedCostExpenseIds,
            repaidShareId = repaidShareId
        )
    )

    // --- TransactionActions ---
    fun quickConvertToRefund(
        tx: TransactionEntity,
        categoryId: Long?,
        linkedRefundTxId: Long?,
        refundTargetYearMonth: String?,
        repaidShareId: Long? = null
    ) = transactionActions.quickConvertToRefund(tx, categoryId, linkedRefundTxId, refundTargetYearMonth, repaidShareId)
    fun deleteTransactionWithSplitParts(tx: TransactionEntity) = transactionActions.deleteTransactionWithSplitParts(tx)
    fun deleteTransaction(tx: TransactionEntity) = transactionActions.deleteTransaction(tx)
    suspend fun deleteTransactionNow(tx: TransactionEntity) = transactionActions.deleteTransactionNow(tx)
    fun hideTransaction(tx: TransactionEntity) = transactionActions.hideTransaction(tx)
    fun unhideTransaction(tx: TransactionEntity) = transactionActions.unhideTransaction(tx)
    fun quickAssignTransactionCategory(tx: TransactionEntity, categoryId: Long, rememberRule: Boolean) =
        transactionActions.quickAssignTransactionCategory(tx, categoryId, rememberRule)

    // --- IouActions ---
    fun saveIouSharesForExpense(expenseTx: TransactionEntity, inputs: List<IouShareInput>) =
        iouActions.saveIouSharesForExpense(expenseTx, inputs)
    fun settleIouShareDirect(share: IouShareEntity, creditCashAccount: Boolean = false) =
        iouActions.settleIouShareDirect(share, creditCashAccount)
    fun settleIouShareWithTransaction(share: IouShareEntity, repaymentTx: TransactionEntity) =
        iouActions.settleIouShareWithTransaction(share, repaymentTx)

    // --- BudgetActions ---
    fun saveBudget(
        existing: BudgetEntity?,
        name: String,
        categoryId: Long?,
        limitCents: Long,
        period: String,
        iconKey: String,
        colorHex: String
    ) = budgetActions.saveBudget(existing, name, categoryId, limitCents, period, iconKey, colorHex)
    fun saveBudgetReallocation(
        reduceBudget: BudgetEntity,
        newReduceLimitCents: Long,
        increaseCategoryId: Long,
        newIncreaseLimitCents: Long,
        period: String
    ) =
        budgetActions.saveBudgetReallocation(
            reduceBudget, newReduceLimitCents, increaseCategoryId, newIncreaseLimitCents, period
        )
    fun deleteBudget(budget: BudgetEntity) = budgetActions.deleteBudget(budget)
    fun allocateFreeYearMoneyToBudget(budget: BudgetEntity, partAmountCents: Long, note: String = "") =
        budgetActions.allocateFreeYearMoneyToBudget(budget, partAmountCents, note)
    fun removeBudgetAllocation(allocation: BudgetAllocationEntity) = budgetActions.removeBudgetAllocation(allocation)
    fun setCarryDeficit(yearMonth: String, enabled: Boolean) = budgetActions.setCarryDeficit(yearMonth, enabled)
    fun saveMonthlySavingsDecision(yearMonth: String, savedCents: Long, targetGoalId: Long? = null) =
        budgetActions.saveMonthlySavingsDecision(yearMonth, savedCents, targetGoalId)
    fun saveSavingsGoal(
        existing: SavingsGoalEntity?,
        name: String,
        targetCents: Long,
        currentCents: Long,
        iconKey: String,
        colorHex: String
    ) =
        budgetActions.saveSavingsGoal(existing, name, targetCents, currentCents, iconKey, colorHex)
    fun deleteSavingsGoal(goal: SavingsGoalEntity) = budgetActions.deleteSavingsGoal(goal)
    fun loadBudgetSuggestions() = budgetActions.loadBudgetSuggestions()

    // --- FixedItemActions ---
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
        isBestTariff: Boolean = existing?.let { IndividualTariff.isConfirmedBest(it) } ?: false,
        contractExtract: String = existing?.contractExtract.orEmpty()
    ) =
        fixedItemActions.saveFixedItem(
            existing, title, type, amountCents, interval, dayOfMonth, categoryId, accountId, isContract,
            providerName, cancellationNoticeDays, cancellationNoticeMonths, contractEndDate, startYearMonthInput,
            tariffDetails, switchDisadvantages, isBestTariff, contractExtract
        )
    fun confirmBestTariff(fixedItemId: Long, reason: String) = fixedItemActions.confirmBestTariff(fixedItemId, reason)
    fun markContractCancelled(fixedItemId: Long) = fixedItemActions.markContractCancelled(fixedItemId)
    fun extendContractNextCycle(fixedItemId: Long) = fixedItemActions.extendContractNextCycle(fixedItemId)
    fun deleteFixedItem(item: FixedItemEntity) = fixedItemActions.deleteFixedItem(item)

    // --- CategoryActions ---
    fun saveCategory(
        existing: CategoryEntity?,
        name: String,
        iconKey: String,
        colorHex: String,
        isIncome: Boolean,
        budgetPeriod: String = existing?.budgetPeriod ?: BudgetPeriod.MONTHLY,
        onSaved: ((Long) -> Unit)? = null
    ) = categoryActions.saveCategory(existing, name, iconKey, colorHex, isIncome, budgetPeriod, onSaved)
    fun moveCategoryOrder(category: CategoryEntity, direction: Int) =
        categoryActions.moveCategoryOrder(category, direction)
    fun sortCategoriesByUsage() = categoryActions.sortCategoriesByUsage()
    fun deleteCategoryAndReassign(category: CategoryEntity, targetCategoryId: Long) =
        categoryActions.deleteCategoryAndReassign(category, targetCategoryId)

    // --- AccountActions ---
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
    ) =
        accountActions.saveAccount(
            existing, name, accountType, targetCurrentBalanceCents, iconKey, colorHex, anchorNewBalance
        )
    fun deleteAccount(account: AccountEntity, moveBookingsToAccountId: Long? = null) =
        accountActions.deleteAccount(account, moveBookingsToAccountId)

    // --- MerchantRuleActions ---
    fun saveMerchantRule(
        existing: MerchantRuleEntity?,
        pattern: String,
        displayNameOverride: String,
        categoryId: Long,
        applyToExisting: Boolean = false,
        linkedFixedItemId: Long? = existing?.linkedFixedItemId
    ) =
        merchantRuleActions.saveMerchantRule(
            existing, pattern, displayNameOverride, categoryId, applyToExisting, linkedFixedItemId
        )
    fun applyMerchantRuleToExistingTransactions(rule: MerchantRuleEntity) =
        merchantRuleActions.applyMerchantRuleToExistingTransactions(rule)
    fun applyAllMerchantRulesToExistingTransactions() =
        merchantRuleActions.applyAllMerchantRulesToExistingTransactions()
    fun deleteMerchantRule(rule: MerchantRuleEntity) = merchantRuleActions.deleteMerchantRule(rule)

    // --- ContractActions ---
    fun linkInsuranceToFixedItem(insurance: InsuranceCheckEntity, fixedItemId: Long) =
        contractActions.linkInsuranceToFixedItem(insurance, fixedItemId)
    fun adoptInsuranceAsFixedItem(
        insurance: InsuranceCheckEntity,
        amountCents: Long,
        interval: String,
        provider: String
    ) =
        contractActions.adoptInsuranceAsFixedItem(insurance, amountCents, interval, provider)
    fun updateInsuranceStatus(insurance: InsuranceCheckEntity, newStatus: String) =
        contractActions.updateInsuranceStatus(insurance, newStatus)
    fun saveLifeProfile(profile: UserLifeProfileEntity) = contractActions.saveLifeProfile(profile)
    fun dismissTariffAlert(alertId: Long) = contractActions.dismissTariffAlert(alertId)
    /** [targetFixedItemId]: the existing Fixposten the document belongs to, null for a new contract. */
    fun analyzeUploadedContract(
        fileBytes: ByteArray,
        mimeType: String,
        fileName: String,
        targetFixedItemId: Long? = null
    ) = contractActions.analyzeUploadedContract(fileBytes, mimeType, fileName, targetFixedItemId)
    fun clearUploadedContractAnalysis() = contractActions.clearUploadedContractAnalysis()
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
        isBestTariff: Boolean = false,
        contractExtract: String = analysis.contractExtract
    ) =
        contractActions.saveUploadedContractAsFixedItem(
            analysis, title, type, amountCents, interval, dayOfMonth, categoryId, accountId, isContract,
            providerName, cancellationNoticeDays, cancellationNoticeMonths, contractEndDate, startYearMonthInput,
            tariffDetails, switchDisadvantages, isBestTariff, contractExtract
        )
    fun cancelContractCheck() = contractActions.cancelContractCheck()
    fun runContractAndInsuranceCheck() = contractActions.runContractAndInsuranceCheck()
    fun submitLifeFollowUpAnswers(answers: Map<String, String>) = contractActions.submitLifeFollowUpAnswers(answers)

    // --- CsvImportActions ---
    fun parseCsvFromUri(uri: Uri, targetAccountId: Long?) = csvImportActions.parseCsvFromUri(uri, targetAccountId)
    fun parseCsvText(csvContent: String, targetAccount: AccountEntity) =
        csvImportActions.parseCsvText(csvContent, targetAccount)
    fun cancelCsvWebLookup() = csvImportActions.cancelCsvWebLookup()
    fun clearCsvPreview() = csvImportActions.clearCsvPreview()
    fun updateCsvPreviewItemCategory(itemId: String, categoryId: Long?) =
        csvImportActions.updateCsvPreviewItemCategory(itemId, categoryId)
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
    ) =
        csvImportActions.updateCsvPreviewItemDetails(
            itemId, newMerchantName, newType, newCategoryId, applyToSameGroup, linkedRefundTxId,
            linkedRefundPreviewItemId, refundTargetYearMonth, linkedFixedItemId, transferAccountId
        )
    fun setAllCsvPreviewItemsSelected(selected: Boolean) = csvImportActions.setAllCsvPreviewItemsSelected(selected)
    fun toggleCsvPreviewItemSelected(itemId: String) = csvImportActions.toggleCsvPreviewItemSelected(itemId)
    fun commitCsvImport(items: List<ImportPreviewItem>, rememberCategoriesAsRules: Boolean) =
        csvImportActions.commitCsvImport(items, rememberCategoriesAsRules)

    // --- AiAssistActions ---
    fun categorizeMerchantWithAi(merchantInput: String, rawPurpose: String) =
        aiAssistActions.categorizeMerchantWithAi(merchantInput, rawPurpose)
    fun clearMerchantAiSuggestion() = aiAssistActions.clearMerchantAiSuggestion()
    fun scanReceiptBitmap(bitmap: Bitmap) = aiAssistActions.scanReceiptBitmap(bitmap)
    fun clearScannedReceipt() = aiAssistActions.clearScannedReceipt()

    // --- BalanceTakeoverActions ---
    fun openBalanceTakeover() = balanceTakeoverActions.openBalanceTakeover()
    fun dismissBalanceTakeover() = balanceTakeoverActions.dismissBalanceTakeover()
    fun applyBalanceTakeover(fromSourceIds: Set<Long>, typedCents: Map<Long, Long>) =
        balanceTakeoverActions.applyBalanceTakeover(fromSourceIds, typedCents)

    // --- PlannerActions ---
    fun initializePlannerFromCurrentData() = plannerActions.initializePlannerFromCurrentData()
    fun setPlannerHorizonMonths(months: Int) = plannerActions.setPlannerHorizonMonths(months)
    fun addPlannerItem(title: String, amountCents: Long, divisor: Int, isIncome: Boolean, isBudget: Boolean) =
        plannerActions.addPlannerItem(title, amountCents, divisor, isIncome, isBudget)
    fun updatePlannerItem(updated: PlannerItem) = plannerActions.updatePlannerItem(updated)
    fun removePlannerItem(id: String) = plannerActions.removePlannerItem(id)
    fun savePlannerScenario(name: String) = plannerActions.saveScenario(name)
    fun saveActivePlannerScenario() = plannerActions.saveActiveScenario()
    fun loadPlannerScenario(id: Long) = plannerActions.loadScenario(id)
    fun renamePlannerScenario(id: Long, name: String) = plannerActions.renameScenario(id, name)
    fun deletePlannerScenario(id: Long) = plannerActions.deleteScenario(id)
    fun setPlannerCompareScenario(id: Long?) = plannerActions.setCompareScenario(id)

    // --- SettingsActions ---
    fun setThemeMode(mode: ThemeMode) = settingsActions.setThemeMode(mode)
    fun setTransactionSortMode(modeName: String) = settingsActions.setTransactionSortMode(modeName)
    fun setHideAnnualTransactions(hide: Boolean) = settingsActions.setHideAnnualTransactions(hide)
    fun setOnboardingDone(done: Boolean) = settingsActions.setOnboardingDone(done)
    fun setBudgetAlertsEnabled(enabled: Boolean) = settingsActions.setBudgetAlertsEnabled(enabled)
    fun setBudgetAlertThreshold(percent: Int) = settingsActions.setBudgetAlertThreshold(percent)
    fun setFinancialMonthStartDay(day: Int) = settingsActions.setFinancialMonthStartDay(day)
    fun setAppLockEnabled(enabled: Boolean) = settingsActions.setAppLockEnabled(enabled)
    fun setSavingsGoalsEnabled(enabled: Boolean) = settingsActions.setSavingsGoalsEnabled(enabled)
    fun setGeminiApiKey(apiKey: String) = settingsActions.setGeminiApiKey(apiKey)
    fun setAutoMerchantLookupEnabled(enabled: Boolean) = settingsActions.setAutoMerchantLookupEnabled(enabled)
    fun setAiFeaturesEnabled(enabled: Boolean) = settingsActions.setAiFeaturesEnabled(enabled)
    fun setAiWebSearchEnabled(enabled: Boolean) = settingsActions.setAiWebSearchEnabled(enabled)
    fun applyOnboardingAiChoices(
        aiEnabled: Boolean,
        webSearchEnabled: Boolean,
        tariffCheckEnabled: Boolean,
        apiKey: String
    ) =
        settingsActions.applyOnboardingAiChoices(aiEnabled, webSearchEnabled, tariffCheckEnabled, apiKey)
    fun setTariffCheckEnabled(enabled: Boolean) = settingsActions.setTariffCheckEnabled(enabled)
    fun setContractDeadlineAlertsEnabled(enabled: Boolean) = settingsActions.setContractDeadlineAlertsEnabled(enabled)
    fun setContractDeadlineLeadDays(days: Int) = settingsActions.setContractDeadlineLeadDays(days)
    fun setHideWidgetAmountsWhenLocked(hide: Boolean) = settingsActions.setHideWidgetAmountsWhenLocked(hide)
    fun setLiveCaptureEnabled(enabled: Boolean) = settingsActions.setLiveCaptureEnabled(enabled)
    fun setLiveCaptureBankAccount(bankId: String, accountId: Long?) =
        settingsActions.setLiveCaptureBankAccount(bankId, accountId)
    fun setTradeRepublicAccountId(accountId: Long?) = settingsActions.setTradeRepublicAccountId(accountId)
    fun setTradeRepublicReferenceAccountId(accountId: Long?) =
        settingsActions.setTradeRepublicReferenceAccountId(accountId)
    suspend fun buildCsvExportString(): String = settingsActions.buildCsvExportString()
    suspend fun buildFullJsonBackupString(): String = settingsActions.buildFullJsonBackupString()
    fun restoreFromJsonBackup(jsonText: String) = settingsActions.restoreFromJsonBackup(jsonText)
    suspend fun restoreFromJsonBackupNow(jsonText: String) = settingsActions.restoreFromJsonBackupNow(jsonText)

    // --- DataMaintenanceActions ---
    fun clearErrorLogs() = dataMaintenanceActions.clearErrorLogs()
    fun removeErrorLogEntry(id: String) = dataMaintenanceActions.removeErrorLogEntry(id)
    fun formatErrorLogsForClipboard(): String = dataMaintenanceActions.formatErrorLogsForClipboard()
    fun removeDuplicateTransactions() = dataMaintenanceActions.removeDuplicateTransactions()
    fun resolvePossibleDuplicates(duplicates: List<TransactionEntity>, remove: Boolean) =
        dataMaintenanceActions.resolvePossibleDuplicates(duplicates, remove)
    suspend fun resolvePossibleDuplicatesNow(duplicateIds: Set<Long>, remove: Boolean) =
        dataMaintenanceActions.resolvePossibleDuplicatesNow(duplicateIds, remove)
    fun deleteAllTransactionsOnly() = dataMaintenanceActions.deleteAllTransactionsOnly()
    suspend fun deleteAllTransactionsOnlyNow() = dataMaintenanceActions.deleteAllTransactionsOnlyNow()
    fun deleteEverythingAndReset() = dataMaintenanceActions.deleteEverythingAndReset()
    suspend fun deleteEverythingAndResetNow() = dataMaintenanceActions.deleteEverythingAndResetNow()
    fun resetAppCompletely() = dataMaintenanceActions.resetAppCompletely()
    suspend fun resetAppCompletelyNow() = dataMaintenanceActions.resetAppCompletelyNow()

    // --- BankConnectionActions ---
    fun configureBankAccess(applicationId: String, keyFile: Uri) =
        bankConnectionActions.configureBankAccess(applicationId, keyFile)
    fun loadBanks() = bankConnectionActions.loadBanks()
    fun startBankAuthorization(bank: BankInfo) = bankConnectionActions.startBankAuthorization(bank)
    fun onBankUrlOpened(opened: Boolean) = bankConnectionActions.onBankUrlOpened(opened)
    fun finishBankAuthorization(url: String) = bankConnectionActions.finishBankAuthorization(url)
    fun assignBankAccount(identificationHash: String, localAccountId: Long?) =
        bankConnectionActions.assignBankAccount(identificationHash, localAccountId)
    fun disconnectBank(sessionId: String) = bankConnectionActions.disconnectBank(sessionId)
    fun removeBankAccess() = bankConnectionActions.removeBankAccess()
    fun prepareFirstBankImport(identificationHash: String) =
        bankConnectionActions.prepareFirstBankImport(identificationHash)
    fun syncBanks(trigger: SyncTrigger = SyncTrigger.MANUAL) = bankConnectionActions.syncBanks(trigger)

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
        val iouShares: List<IouShareEntity>,
        val monthSettings: List<MonthSettingEntity>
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
