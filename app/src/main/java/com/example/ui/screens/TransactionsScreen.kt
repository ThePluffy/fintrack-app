package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.EventRepeat
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.model.BillingInterval
import com.example.data.model.BudgetPeriod
import com.example.data.model.CategoryEntity
import com.example.data.model.ExpenseAllocationMode
import com.example.data.model.FixedItemEntity
import com.example.data.model.IncomeAllocationScope
import com.example.data.model.IouShareEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.model.isProratedFixedShare
import com.example.data.model.isTransferCounterpart
import com.example.domain.AccountBalanceSummary
import com.example.domain.CashDepositMatcher
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.domain.FinanceCalculator
import com.example.ui.components.CategoryIconBadge
import com.example.ui.components.FinanceCard
import com.example.ui.components.MonthSelectorBar
import com.example.ui.components.SafeAppDialog
import com.example.ui.sheets.CategoryPickerDialog
import com.example.ui.sheets.MarkAsRefundDialog
import com.example.ui.theme.LocalFinanceColors
import com.example.ui.theme.MoneyAmountStyle
import com.example.viewmodel.FinanzKompassUiState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Filter/search shortcuts the Buchungen tab hands to the app's TopAppBar while
 * its own header button row is scrolled out of view (null = hide them).
 */
data class TxTopBarActions(
    val activeFilterCount: Int,
    val isSearchOpen: Boolean,
    val onFilter: () -> Unit,
    val onSearch: () -> Unit
)

enum class TxFilter(val label: String) {
    ALL("Alle"),
    UNREVIEWED("Ungeprüft"),
    EXPENSES("Ausgaben"),
    INCOME("Einnahmen"),
    REFUNDS("Rückzahlungen"),
    TRANSFERS("Umbuchungen"),
    FIXED("Fixposten")
}

enum class TxSortMode(val label: String, val shortLabel: String) {
    DATE_DESC("Datum (neueste)", "Datum"),
    AMOUNT_DESC("Betrag (höchster zuerst)", "Betrag ↓"),
    AMOUNT_ASC("Betrag (niedrigster zuerst)", "Betrag ↑"),
    CATEGORY("Nach Kategorie", "Kategorie")
}

private const val TX_LIST_HEADER_KEY = "tx_list_header"
private const val TX_GROUP_PENDING_KEY = "tx_group_pending"
private const val GROUP_ANIMATION_MS = 280

internal fun displayedMonthlyAmountCents(
    tx: TransactionEntity,
    targetYearMonth: String,
    fixedById: Map<Long, FixedItemEntity>,
    refundShares: Map<Long, FinanceCalculator.RefundShare> = emptyMap()
): Long {
    if (tx.isAutoGeneratedFixed) return tx.amountCents
    // Back payments spread over several months show this month's share
    FinanceCalculator.incomeSpread(tx)?.let { spread ->
        val ym = targetYearMonth.takeIf { it.isNotBlank() && it in FinanceCalculator.spreadMonths(spread) } ?: spread.first
        return FinanceCalculator.incomeImpactForMonth(tx, ym)
    }
    // Refunds of a spread purchase are spread the same way
    if (tx.type == TransactionType.REFUND) {
        val share = FinanceCalculator.refundShareOf(tx, refundShares)
        val spread = share.spreadExpense?.let(FinanceCalculator::allocationSpread)
        if (spread != null) {
            val ym = targetYearMonth.takeIf { it.isNotBlank() && it in FinanceCalculator.spreadMonths(spread) } ?: spread.first
            val slice = FinanceCalculator.refundImpactForMonth(tx, ym, share)
            if (slice > 0L) return slice
        }
    }
    if (tx.type == TransactionType.EXPENSE && tx.allocationMode != ExpenseAllocationMode.SINGLE_MONTH) {
        val impact = if (targetYearMonth.isNotBlank()) {
            FinanceCalculator.expenseImpactForMonth(tx, targetYearMonth)
        } else 0L
        if (impact > 0L) return impact
        val fallbackImpact = FinanceCalculator.expenseImpactForMonth(tx, tx.spreadStartYearMonth.ifBlank { tx.yearMonth })
        if (fallbackImpact > 0L) return fallbackImpact
    }
    val fixed = tx.fixedItemId?.let { fixedById[it] }
    if (fixed != null && fixed.interval != BillingInterval.MONTHLY) {
        return BillingInterval.monthlyEquivalent(tx.amountCents, fixed.interval)
    }
    return tx.amountCents
}

internal fun sortTransactions(
    transactions: List<TransactionEntity>,
    sortMode: TxSortMode,
    targetYearMonth: String = "",
    fixedById: Map<Long, FixedItemEntity> = emptyMap(),
    refundShares: Map<Long, FinanceCalculator.RefundShare> = emptyMap()
): List<TransactionEntity> = when (sortMode) {
    TxSortMode.DATE_DESC -> transactions
    TxSortMode.AMOUNT_DESC -> transactions.sortedWith(
        compareByDescending<TransactionEntity> { displayedMonthlyAmountCents(it, targetYearMonth, fixedById, refundShares) }
            .thenByDescending { it.dateKey }
            .thenByDescending { it.id }
    )
    TxSortMode.AMOUNT_ASC -> transactions.sortedWith(
        compareBy<TransactionEntity> { displayedMonthlyAmountCents(it, targetYearMonth, fixedById, refundShares) }
            .thenByDescending { it.dateKey }
            .thenByDescending { it.id }
    )
    TxSortMode.CATEGORY -> transactions
}

/** Bookings of the Buchungen list split into its two sections, in list order. */
internal data class TxListSections(
    /** Auto-generated Fixposten bookings still waiting for the real bank booking. */
    val pending: List<TransactionEntity>,
    val regular: List<TransactionEntity>
) {
    val size: Int get() = pending.size + regular.size
}

/**
 * The monthly share of a non-monthly Fixposten only exists for the monthly calculation – the bank never books it,
 * so the Buchungen list doesn't show it.
 */
internal fun isShownInTransactionList(tx: TransactionEntity): Boolean = !tx.isProratedFixedShare

/**
 * Real Fixposten booking of another month whose cost is spread into [selectedYearMonth] (e.g. the annual car insurance).
 * It still counts in the monthly calculation, but the month's list only shows bookings of that month.
 */
internal fun isCarriedOverFixedBooking(tx: TransactionEntity, selectedYearMonth: String): Boolean =
    tx.fixedItemId != null && !tx.isAutoGeneratedFixed && tx.yearMonth != selectedYearMonth

/**
 * Booking marked "Jahr" in the list: its category has an annual budget, or it is annual income without Fixposten.
 * Bookings credited to a savings goal are never annual.
 */
internal fun isAnnualBooking(tx: TransactionEntity, category: CategoryEntity?): Boolean =
    tx.savingsGoalId == null && (
        category?.budgetPeriod == BudgetPeriod.ANNUAL ||
            (tx.type == TransactionType.INCOME &&
                tx.fixedItemId == null &&
                tx.incomeAllocationScope == IncomeAllocationScope.ANNUAL)
        )

/**
 * Booking a tap on a Fixposten jumps to: its most recent real booking, otherwise its newest pending placeholder up to
 * [currentYearMonth] (or the next upcoming one). Null if the Fixposten has no booking in the list yet.
 */
internal fun latestBookingOfFixedItem(
    fixedItemId: Long,
    transactions: List<TransactionEntity>,
    currentYearMonth: String = DateUtils.currentYearMonth()
): TransactionEntity? {
    val linked = transactions.filter { it.fixedItemId == fixedItemId && !it.isHidden && isShownInTransactionList(it) }
    val newestFirst = compareByDescending<TransactionEntity> { it.dateKey }.thenByDescending { it.id }
    linked.filter { !it.isAutoGeneratedFixed }.minWithOrNull(newestFirst)?.let { return it }
    val placeholders = linked.filter { it.isAutoGeneratedFixed }
    return placeholders.filter { it.yearMonth <= currentYearMonth }.minWithOrNull(newestFirst)
        ?: placeholders.minWithOrNull(compareBy<TransactionEntity> { it.dateKey }.thenBy { it.id })
}

/**
 * Transfers between own accounts are only listed with the Umbuchungen filter or while searching
 * ([showTransfers]); otherwise they are left out of the list.
 */
internal fun partitionTransactionSections(
    transactions: List<TransactionEntity>,
    showTransfers: Boolean = false
): TxListSections {
    val pending = mutableListOf<TransactionEntity>()
    val regular = mutableListOf<TransactionEntity>()
    for (tx in transactions) {
        when {
            tx.type == TransactionType.TRANSFER && !showTransfers -> Unit
            tx.isAutoGeneratedFixed && tx.type != TransactionType.TRANSFER -> pending.add(tx)
            else -> regular.add(tx)
        }
    }
    return TxListSections(pending = pending, regular = regular)
}

@Composable
fun TransactionsScreen(
    state: FinanzKompassUiState,
    iouShares: List<IouShareEntity> = emptyList(),
    requestedCategoryIds: Set<Long?>? = null,
    requestedVariableOnly: Boolean = false,
    onConsumeRequestedCategories: () -> Unit = {},
    requestedHighlightTxId: Long? = null,
    onConsumeRequestedHighlight: () -> Unit = {},
    sortMode: TxSortMode = TxSortMode.DATE_DESC,
    onSortModeChange: (TxSortMode) -> Unit = {},
    hideAnnual: Boolean = false,
    onHideAnnualChange: (Boolean) -> Unit = {},
    onStepMonth: (Int) -> Unit = {},
    onSelectMonth: (String) -> Unit = {},
    onAddManualTransaction: () -> Unit,
    onOpenCsvImport: () -> Unit,
    onOpenReceiptScan: () -> Unit,
    onEditTransaction: (TransactionEntity) -> Unit,
    onQuickAssignCategory: (TransactionEntity, Long, Boolean) -> Unit,
    onQuickConvertToRefund: (TransactionEntity, Long?, Long?, String?) -> Unit = { _, _, _, _ -> },
    onOpenIouSplit: (TransactionEntity) -> Unit = {},
    onHideTransaction: (TransactionEntity) -> Unit = {},
    onDeleteTransaction: (TransactionEntity) -> Unit = {},
    onTopBarActionsChange: (TxTopBarActions?) -> Unit = {}
) {
    val ext = LocalFinanceColors.current
    var selectedFilter by remember { mutableStateOf(TxFilter.ALL) }
    // Empty = all categories, null inside the set = bookings without category
    var selectedCategoryIds by remember { mutableStateOf(requestedCategoryIds.orEmpty()) }
    var variableOnlyFilter by remember { mutableStateOf(requestedVariableOnly) }
    var showSortMenu by remember { mutableStateOf(false) }
    var showFilterDialog by remember { mutableStateOf(false) }
    LaunchedEffect(requestedCategoryIds, requestedVariableOnly) {
        if (requestedCategoryIds != null) {
            selectedFilter = TxFilter.ALL
            selectedCategoryIds = requestedCategoryIds
            variableOnlyFilter = requestedVariableOnly
            onConsumeRequestedCategories()
        }
    }
    var selectedAccountFilterId by remember { mutableStateOf<Long?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    var searchAllMonths by remember { mutableStateOf(true) }
    var showSearchField by remember { mutableStateOf(false) }
    var showFabMenu by remember { mutableStateOf(false) }
    var categoryPickerTx by remember { mutableStateOf<TransactionEntity?>(null) }
    var refundDialogTx by remember { mutableStateOf<TransactionEntity?>(null) }

    val catMap = remember(state.categories) { state.categories.associateBy { it.id } }
    val accMap = remember(state.accounts) { state.accounts.associateBy { it.account.id } }
    val txById = remember(state.allTransactions) { state.allTransactions.associateBy { it.id } }
    val fixedById = remember(state.fixedIncomeItems, state.fixedExpenseItems) {
        (state.fixedIncomeItems + state.fixedExpenseItems).associateBy { it.id }
    }
    val savingsGoalById = remember(state.savingsGoals) {
        state.savingsGoals.associateBy { it.id }
    }
    val refundShares = remember(state.allTransactions) {
        FinanceCalculator.buildRefundShares(state.allTransactions)
    }
    val refundsByExpenseId = remember(state.allTransactions) {
        state.allTransactions
            .filter { it.type == TransactionType.REFUND && it.linkedRefundTxId != null }
            .groupBy { it.linkedRefundTxId!! }
    }
    val iouSharesByExpenseId = remember(iouShares) {
        iouShares.groupBy { it.expenseTransactionId }
    }
    val iouShareMaps = remember(iouShares) {
        FinanceCalculator.buildIouShareMaps(iouShares)
    }
    val settledSharesByIncomeId = remember(iouShares) {
        iouShares
            .filter { it.isSettled && it.settledByTransactionId != null }
            .groupBy { it.settledByTransactionId!! }
    }
    val activeAccountFilterId = selectedAccountFilterId?.takeIf { accMap.containsKey(it) }
    val activeFilterCount = (if (activeAccountFilterId != null) 1 else 0) +
        (if (selectedCategoryIds.isNotEmpty()) 1 else 0) +
        (if (variableOnlyFilter) 1 else 0) +
        (if (hideAnnual) 1 else 0)

    // Once the header's sort/filter/search row has scrolled away, filter and search
    // are mirrored into the app's TopAppBar until the row is visible again.
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    val searchFocusRequester = remember { FocusRequester() }
    var searchFocusRequest by remember { mutableIntStateOf(0) }
    var buttonRowBottomPx by remember { mutableIntStateOf(0) }
    val showActionsInTopBar by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 ||
                (buttonRowBottomPx > 0 && listState.firstVisibleItemScrollOffset > buttonRowBottomPx)
        }
    }
    val currentOnTopBarActionsChange by rememberUpdatedState(onTopBarActionsChange)
    val topBarOnFilter: () -> Unit = remember { { showFilterDialog = true } }
    val topBarOnSearch: () -> Unit = remember(listState, coroutineScope) {
        {
            coroutineScope.launch {
                listState.animateScrollToItem(0)
                showSearchField = true
                searchFocusRequest++
            }
            Unit
        }
    }
    LaunchedEffect(showActionsInTopBar, activeFilterCount, showSearchField) {
        currentOnTopBarActionsChange(
            if (showActionsInTopBar) {
                TxTopBarActions(
                    activeFilterCount = activeFilterCount,
                    isSearchOpen = showSearchField,
                    onFilter = topBarOnFilter,
                    onSearch = topBarOnSearch
                )
            } else {
                null
            }
        )
    }
    DisposableEffect(Unit) {
        onDispose { currentOnTopBarActionsChange(null) }
    }
    LaunchedEffect(searchFocusRequest) {
        if (searchFocusRequest > 0 && showSearchField) {
            runCatching { searchFocusRequester.requestFocus() }
        }
    }

    val unreviewedCount = remember(state.transactionsForMonth, state.selectedYearMonth) {
        state.transactionsForMonth.count {
            isShownInTransactionList(it) && !isCarriedOverFixedBooking(it, state.selectedYearMonth) &&
                it.categoryId == null && it.type != TransactionType.TRANSFER
        }
    }

    val isSearching = searchQuery.trim().isNotEmpty()
    val coverageKeys = remember(state.allTransactions) {
        FinanceCalculator.realFixedCoverageKeys(state.allTransactions)
    }
    val sourceTransactions = remember(isSearching, searchAllMonths, state.allTransactions, state.transactionsForMonth, state.selectedYearMonth, coverageKeys) {
        if (isSearching && searchAllMonths) {
            state.allTransactions.filter {
                isShownInTransactionList(it) && !FinanceCalculator.isSupersededAutoPlaceholder(it, coverageKeys)
            }
        } else {
            state.transactionsForMonth.filter {
                isShownInTransactionList(it) && !isCarriedOverFixedBooking(it, state.selectedYearMonth)
            }
        }
    }

    val filtered = remember(sourceTransactions, selectedFilter, selectedCategoryIds, variableOnlyFilter, hideAnnual, activeAccountFilterId, searchQuery, catMap, fixedById, state.selectedYearMonth) {
        val q = searchQuery.trim().lowercase()
        // "12,50" / "12.50" / "12" also find bookings by amount
        val queryCents = if (q.isEmpty()) null else CurrencyUtils.parseEuroInputToCents(q)?.takeIf { it > 0L }
        sourceTransactions.filter { tx ->
            val shownAmt = displayedMonthlyAmountCents(tx, state.selectedYearMonth, fixedById, refundShares)
            val matchesFilter = when (selectedFilter) {
                TxFilter.ALL -> true
                TxFilter.UNREVIEWED -> tx.categoryId == null && tx.type != TransactionType.TRANSFER
                TxFilter.EXPENSES -> tx.type == TransactionType.EXPENSE || tx.type == TransactionType.REFUND
                TxFilter.INCOME -> tx.type == TransactionType.INCOME
                TxFilter.REFUNDS -> tx.type == TransactionType.REFUND
                TxFilter.TRANSFERS -> tx.type == TransactionType.TRANSFER
                TxFilter.FIXED -> tx.fixedItemId != null
            }
            val matchesVariableOnly = !variableOnlyFilter || tx.fixedItemId == null
            // Hidden annual bookings are still found by the search
            val matchesAnnual = !hideAnnual || q.isNotEmpty() || !isAnnualBooking(tx, catMap[tx.categoryId])
            val matchesAccount = activeAccountFilterId == null ||
                tx.accountId == activeAccountFilterId || (
                    tx.type == TransactionType.TRANSFER &&
                        tx.transferAccountId == activeAccountFilterId &&
                        sourceTransactions.none { other ->
                            other.isTransferCounterpart &&
                                other.accountId == activeAccountFilterId &&
                                other.amountCents == tx.amountCents &&
                                kotlin.math.abs(DateUtils.daysBetweenDateKeys(other.dateKey, tx.dateKey)) <= 4
                        }
                    )
            val matchesQuery = q.isEmpty() ||
                tx.merchantName.lowercase().contains(q) ||
                tx.rawPurpose.lowercase().contains(q) ||
                (catMap[tx.categoryId]?.name?.lowercase()?.contains(q) == true) ||
                (queryCents != null && (tx.amountCents == queryCents || shownAmt == queryCents)) ||
                CurrencyUtils.centsToEditText(shownAmt).startsWith(q) ||
                CurrencyUtils.centsToEditText(tx.amountCents).startsWith(q)
            val matchesCategory = selectedCategoryIds.isEmpty() ||
                (tx.categoryId in selectedCategoryIds && tx.type != TransactionType.TRANSFER)
            matchesFilter && matchesVariableOnly && matchesAnnual && matchesCategory && matchesAccount && matchesQuery
        }
    }

    val searchNetCents = remember(filtered, isSearching, searchAllMonths, fixedById, state.selectedYearMonth) {
        if (!isSearching) 0L else {
            filtered.sumOf { tx ->
                // Over all months the real payments count (an annual 600 € payment is 600 €, not its monthly share)
                val amt = if (searchAllMonths) tx.amountCents
                else displayedMonthlyAmountCents(tx, state.selectedYearMonth, fixedById, refundShares)
                when (tx.type) {
                    TransactionType.INCOME, TransactionType.REFUND -> amt
                    TransactionType.EXPENSE -> -amt
                    else -> 0L
                }
            }
        }
    }

    fun categoryLabel(id: Long?): String = catMap[id]?.name ?: "Ohne Kategorie"
    val monthCategoryIds = remember(sourceTransactions, catMap) {
        sourceTransactions
            .filter { it.type != TransactionType.TRANSFER }
            .map { it.categoryId }
            .distinct()
            .sortedWith(compareBy<Long?> { it == null }.thenBy { categoryLabel(it).lowercase() })
    }
    // Pending Fixposten bookings on top (collapsible); transfers only with their filter or while searching
    val sections = remember(filtered, selectedFilter, isSearching, sortMode, state.selectedYearMonth, fixedById) {
        val raw = partitionTransactionSections(
            filtered,
            showTransfers = selectedFilter == TxFilter.TRANSFERS || isSearching
        )
        raw.copy(pending = sortTransactions(raw.pending, sortMode, state.selectedYearMonth, fixedById, refundShares))
    }
    val groups: List<Pair<Long?, List<TransactionEntity>>> = remember(sections, sortMode, catMap, state.selectedYearMonth, fixedById) {
        if (sortMode != TxSortMode.CATEGORY) {
            listOf(null to sortTransactions(sections.regular, sortMode, state.selectedYearMonth, fixedById, refundShares))
        } else {
            // Stable grouping: inside a category the bookings keep their date order
            sections.regular.groupBy { it.categoryId }.toList()
                .sortedWith(compareBy<Pair<Long?, List<TransactionEntity>>> { it.first == null }
                    .thenBy { categoryLabel(it.first).lowercase() })
        }
    }

    var pendingExpanded by rememberSaveable { mutableStateOf(false) }
    // Booking that was jumped to (e.g. from the Fixkosten tab), briefly outlined
    var highlightedTxId by remember { mutableStateOf<Long?>(null) }
    var pendingHighlightRequest by remember { mutableStateOf<Long?>(null) }
    val showPendingRows = pendingExpanded || isSearching || sections.pending.any { it.id == highlightedTxId }

    // LazyColumn keys in render order, used to find the index of a booking to scroll to.
    // The pending bookings live inside the single group item, so they map to its key.
    val renderedKeys: List<Any> = buildList {
        add(TX_LIST_HEADER_KEY)
        if (sections.size == 0) return@buildList
        if (sections.pending.isNotEmpty()) add(TX_GROUP_PENDING_KEY)
        groups.forEach { (categoryId, groupTxs) ->
            if (sortMode == TxSortMode.CATEGORY) add("cat_header_$categoryId")
            groupTxs.forEach { add(it.id) }
        }
    }
    val currentRenderedKeys by rememberUpdatedState(renderedKeys)
    val currentPendingIds by rememberUpdatedState(sections.pending.mapTo(HashSet()) { it.id })

    LaunchedEffect(requestedHighlightTxId) {
        val targetId = requestedHighlightTxId ?: return@LaunchedEffect
        // Make sure no filter hides the booking (transfers are only listed with their own filter)
        val target = txById[targetId]
        val targetIsTransfer = target?.type == TransactionType.TRANSFER
        selectedFilter = if (targetIsTransfer) TxFilter.TRANSFERS else TxFilter.ALL
        if (hideAnnual && target != null && isAnnualBooking(target, catMap[target.categoryId])) onHideAnnualChange(false)
        selectedCategoryIds = emptySet()
        variableOnlyFilter = false
        selectedAccountFilterId = null
        searchQuery = ""
        showSearchField = false
        highlightedTxId = targetId
        pendingHighlightRequest = targetId
        onConsumeRequestedHighlight()
    }
    LaunchedEffect(pendingHighlightRequest) {
        val targetId = pendingHighlightRequest ?: return@LaunchedEffect
        // The month switch arrives asynchronously from the ViewModel – wait until the booking is in the list
        val index = withTimeoutOrNull(3_000L) {
            snapshotFlow {
                val key: Any = if (targetId in currentPendingIds) TX_GROUP_PENDING_KEY else targetId
                currentRenderedKeys.indexOf(key)
            }.first { it >= 0 }
        }
        if (index != null) listState.animateScrollToItem(index)
        delay(2_500L)
        if (highlightedTxId == targetId) highlightedTxId = null
        pendingHighlightRequest = null
    }

    // One booking row – shared by the pending, regular and transfer sections
    val txRow: @Composable (TransactionEntity) -> Unit = { tx ->
        val cat = catMap[tx.categoryId]
        val accName = accMap[tx.accountId]?.account?.name ?: "Konto"
        val shownMonthlyAmountCents = displayedMonthlyAmountCents(tx, state.selectedYearMonth, fixedById, refundShares)

        val isAnnualBudget = isAnnualBooking(tx, cat)
        val savingsGoalName = tx.savingsGoalId?.let { savingsGoalById[it]?.name }

        val linkedExpense = tx.linkedRefundTxId?.let { txById[it] }
        // Anything refunded beyond the purchase counts as income, not as refund of this expense
        val refundedTotalCents = if (tx.type == TransactionType.EXPENSE) {
            (refundsByExpenseId[tx.id]?.sumOf { it.amountCents } ?: 0L).coerceAtMost(tx.amountCents)
        } else 0L
        val txIouShares = iouSharesByExpenseId[tx.id].orEmpty()
        val openIouCents = txIouShares.filter { !it.isSettled }.sumOf { it.amountCents }
        val totalIouCents = txIouShares.sumOf { it.amountCents }
        val settledIouNames = settledSharesByIncomeId[tx.id]
            ?.map { it.personName }
            ?.distinct()
            ?.takeIf { it.isNotEmpty() }
            ?.joinToString(", ")
        val linkedFixedTitle = tx.fixedItemId?.let { fixedById[it]?.title }

        val involvesCashTransfer = tx.type == TransactionType.TRANSFER && (
            accMap[tx.accountId]?.account?.let(CashDepositMatcher::isCashAccount) == true ||
                tx.transferAccountId?.let { accMap[it]?.account?.let(CashDepositMatcher::isCashAccount) } == true
            )
        val viewedFromReceivingAccount = activeAccountFilterId != null &&
            tx.type == TransactionType.TRANSFER &&
            tx.transferAccountId == activeAccountFilterId &&
            tx.accountId != activeAccountFilterId

        TransactionRowCard(
            tx = tx,
            selectedYearMonth = state.selectedYearMonth,
            displayAmountCents = shownMonthlyAmountCents,
            categoryName = cat?.name,
            isAnnualBudget = isAnnualBudget,
            savingsGoalName = savingsGoalName,
            iconKey = cat?.iconKey ?: when {
                tx.type == TransactionType.INCOME -> "payments"
                involvesCashTransfer -> "payments"
                tx.type == TransactionType.TRANSFER -> "account_balance"
                else -> "category"
            },
            colorHex = cat?.colorHex ?: when {
                tx.type == TransactionType.INCOME -> "#34D399"
                involvesCashTransfer -> "#10B981"
                tx.type == TransactionType.TRANSFER -> "#0EA5E9"
                else -> "#857AF5"
            },
            accountName = accName,
            transferAccountName = tx.transferAccountId?.let { accMap[it]?.account?.name },
            viewedFromReceivingAccount = viewedFromReceivingAccount,
            linkedFixedTitle = linkedFixedTitle,
            linkedExpense = linkedExpense,
            refundedTotalCents = refundedTotalCents,
            refundShare = refundShares[tx.id],
            openIouCents = openIouCents,
            totalIouCents = totalIouCents,
            settledIouNames = settledIouNames,
            onEdit = { onEditTransaction(tx) },
            onOpenCategoryPicker = { categoryPickerTx = tx },
            onMarkAsRefund = { refundDialogTx = tx },
            onOpenIouSplit = { onOpenIouSplit(tx) },
            onHide = { onHideTransaction(tx) },
            onDelete = { onDeleteTransaction(tx) },
            highlighted = tx.id == highlightedTxId
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .testTag("transactions_screen")
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 88.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Month switcher, filter chips, account filter & collapsible search toggle
            item(key = TX_LIST_HEADER_KEY) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    MonthSelectorBar(
                        selectedYearMonth = state.selectedYearMonth,
                        availableYearMonths = state.availableYearMonths,
                        onStepMonth = onStepMonth,
                        onSelectMonth = onSelectMonth
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .onGloballyPositioned { coords ->
                                // Bottom of the button row within the header item (px)
                                buttonRowBottomPx = coords.boundsInParent().bottom.toInt()
                            },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "${DateUtils.formatMonthYearGerman(state.selectedYearMonth)} · ${sections.size} Buchungen",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box {
                                IconButton(
                                    onClick = { showSortMenu = true },
                                    modifier = Modifier.testTag("tx_sort_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.SwapVert,
                                        contentDescription = "Sortieren",
                                        tint = if (sortMode != TxSortMode.DATE_DESC) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        }
                                    )
                                }
                                DropdownMenu(
                                    expanded = showSortMenu,
                                    onDismissRequest = { showSortMenu = false }
                                ) {
                                    TxSortMode.entries.forEach { mode ->
                                        DropdownMenuItem(
                                            text = { Text(mode.label) },
                                            trailingIcon = if (sortMode == mode) {
                                                {
                                                    Icon(
                                                        imageVector = Icons.Rounded.Check,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                }
                                            } else null,
                                            onClick = {
                                                onSortModeChange(mode)
                                                showSortMenu = false
                                            },
                                            modifier = Modifier.testTag("tx_sort_${mode.name.lowercase()}")
                                        )
                                    }
                                }
                            }
                            IconButton(
                                onClick = { showFilterDialog = true },
                                modifier = Modifier.testTag("tx_filter_button")
                            ) {
                                BadgedBox(
                                    badge = {
                                        if (activeFilterCount > 0) {
                                            Badge { Text(activeFilterCount.toString()) }
                                        }
                                    }
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.FilterList,
                                        contentDescription = "Nach Konto und Kategorie filtern",
                                        tint = if (activeFilterCount > 0) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        }
                                    )
                                }
                            }
                            IconButton(
                                onClick = {
                                    showSearchField = !showSearchField
                                    if (!showSearchField) searchQuery = ""
                                },
                                modifier = Modifier.testTag("tx_search_toggle")
                            ) {
                                Icon(
                                    imageVector = if (showSearchField) Icons.Rounded.Close else Icons.Rounded.Search,
                                    contentDescription = "Suchen",
                                    tint = if (showSearchField) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            }
                        }
                    }

                    if (showSearchField) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = { Text("Händler, Verwendungszweck, Kategorie oder Betrag…") },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(searchFocusRequester)
                                .testTag("tx_search_input")
                        )
                        if (isSearching) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FilterChip(
                                    selected = searchAllMonths,
                                    onClick = { searchAllMonths = true },
                                    label = { Text("Alle Monate") },
                                    modifier = Modifier.testTag("tx_search_scope_all")
                                )
                                FilterChip(
                                    selected = !searchAllMonths,
                                    onClick = { searchAllMonths = false },
                                    label = { Text("Nur ${DateUtils.formatMonthYearGerman(state.selectedYearMonth)}") },
                                    modifier = Modifier.testTag("tx_search_scope_month")
                                )
                                Spacer(Modifier.weight(1f))
                                Text(
                                    text = "${filtered.size} Treffer · ${CurrencyUtils.formatEuro(searchNetCents, showPlus = searchNetCents > 0L)}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = ext.accentText,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.testTag("tx_search_summary")
                                )
                            }
                        }
                    }

                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(TxFilter.entries) { filter ->
                            val chipLabel = if (filter == TxFilter.UNREVIEWED && unreviewedCount > 0) {
                                "${filter.label} ($unreviewedCount)"
                            } else {
                                filter.label
                            }
                            FilterChip(
                                selected = selectedFilter == filter,
                                onClick = {
                                    selectedFilter = filter
                                    if (filter == TxFilter.FIXED) variableOnlyFilter = false
                                },
                                label = { Text(chipLabel) },
                                modifier = Modifier.testTag("tx_filter_${filter.name.lowercase()}")
                            )
                        }
                    }

                    // Show compact removable chips ONLY when account/category/variable filters or a custom sort are active
                    if (activeAccountFilterId != null || selectedCategoryIds.isNotEmpty() || variableOnlyFilter || hideAnnual || sortMode != TxSortMode.DATE_DESC) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (hideAnnual) {
                                item {
                                    FilterChip(
                                        selected = true,
                                        onClick = { onHideAnnualChange(false) },
                                        label = { Text("Ohne Jahresbuchungen") },
                                        trailingIcon = {
                                            Icon(
                                                imageVector = Icons.Rounded.Close,
                                                contentDescription = "Jahresbuchungen wieder einblenden",
                                                modifier = Modifier.size(16.dp)
                                            )
                                        },
                                        modifier = Modifier.testTag("tx_active_hide_annual_chip")
                                    )
                                }
                            }
                            if (variableOnlyFilter) {
                                item {
                                    FilterChip(
                                        selected = true,
                                        onClick = { variableOnlyFilter = false },
                                        label = { Text("Ohne Fixposten") },
                                        trailingIcon = {
                                            Icon(
                                                imageVector = Icons.Rounded.Close,
                                                contentDescription = "Fixposten wieder einblenden",
                                                modifier = Modifier.size(16.dp)
                                            )
                                        },
                                        modifier = Modifier.testTag("tx_active_variable_only_chip")
                                    )
                                }
                            }
                            if (activeAccountFilterId != null) {
                                item {
                                    val accName = accMap[activeAccountFilterId]?.account?.name ?: "Konto"
                                    FilterChip(
                                        selected = true,
                                        onClick = { selectedAccountFilterId = null },
                                        label = { Text("Konto: $accName") },
                                        trailingIcon = {
                                            Icon(
                                                imageVector = Icons.Rounded.Close,
                                                contentDescription = "Kontofilter entfernen",
                                                modifier = Modifier.size(16.dp)
                                            )
                                        },
                                        modifier = Modifier.testTag("tx_active_account_chip")
                                    )
                                }
                            }
                            if (selectedCategoryIds.isNotEmpty()) {
                                item {
                                    val catChipLabel = if (selectedCategoryIds.size == 1) {
                                        categoryLabel(selectedCategoryIds.first())
                                    } else {
                                        "${selectedCategoryIds.size} Kategorien"
                                    }
                                    FilterChip(
                                        selected = true,
                                        onClick = { selectedCategoryIds = emptySet() },
                                        label = { Text(catChipLabel) },
                                        trailingIcon = {
                                            Icon(
                                                imageVector = Icons.Rounded.Close,
                                                contentDescription = "Kategoriefilter entfernen",
                                                modifier = Modifier.size(16.dp)
                                            )
                                        },
                                        modifier = Modifier.testTag("tx_active_category_chip")
                                    )
                                }
                            }
                            if (sortMode != TxSortMode.DATE_DESC) {
                                item {
                                    FilterChip(
                                        selected = true,
                                        onClick = { onSortModeChange(TxSortMode.DATE_DESC) },
                                        label = { Text("Sortierung: ${sortMode.shortLabel}") },
                                        trailingIcon = {
                                            Icon(
                                                imageVector = Icons.Rounded.Close,
                                                contentDescription = "Sortierung zurücksetzen",
                                                modifier = Modifier.size(16.dp)
                                            )
                                        },
                                        modifier = Modifier.testTag("tx_active_sort_chip")
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (sections.size == 0) {
                item {
                    FinanceCard {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                tint = ext.accentText,
                                modifier = Modifier.size(32.dp)
                            )
                            Text("Keine Buchungen in dieser Ansicht", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Tippe unten rechts auf +, um eine Buchung anzulegen, einen Beleg zu scannen oder eine CSV-Datei zu importieren.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                if (sections.pending.isNotEmpty()) {
                    // Header and pending bookings form one item, so an outlined box can enclose the whole group
                    item(key = TX_GROUP_PENDING_KEY) {
                        val pendingNetCents = sections.pending.sumOf { tx ->
                            val amt = displayedMonthlyAmountCents(tx, state.selectedYearMonth, fixedById, refundShares)
                            if (tx.type == TransactionType.INCOME) amt else -amt
                        }
                        // The box is always there and only fades in, so the header stays in place; the rows
                        // expand downwards and push the bookings below along instead of jumping
                        val boxBorder by animateColorAsState(
                            targetValue = if (showPendingRows) MaterialTheme.colorScheme.outlineVariant else Color.Transparent,
                            animationSpec = tween(GROUP_ANIMATION_MS),
                            label = "pendingBoxBorder"
                        )
                        val boxColor by animateColorAsState(
                            targetValue = if (showPendingRows) {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.22f)
                            } else {
                                Color.Transparent
                            },
                            animationSpec = tween(GROUP_ANIMATION_MS),
                            label = "pendingBoxColor"
                        )
                        val boxPadding by animateDpAsState(
                            targetValue = if (showPendingRows) 6.dp else 0.dp,
                            animationSpec = tween(GROUP_ANIMATION_MS),
                            label = "pendingBoxPadding"
                        )
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = boxColor,
                            border = BorderStroke(1.dp, boxBorder),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("tx_group_pending_box")
                        ) {
                            Column(modifier = Modifier.padding(boxPadding)) {
                                CollapsibleGroupHeader(
                                    title = "Ausstehende Buchungen",
                                    count = sections.pending.size,
                                    amountText = CurrencyUtils.formatEuro(pendingNetCents, showPlus = pendingNetCents > 0L),
                                    expanded = showPendingRows,
                                    onToggle = { pendingExpanded = !showPendingRows },
                                    modifier = Modifier.testTag("tx_group_pending")
                                )
                                AnimatedVisibility(
                                    visible = showPendingRows,
                                    enter = expandVertically(tween(GROUP_ANIMATION_MS), expandFrom = Alignment.Top) +
                                        fadeIn(tween(GROUP_ANIMATION_MS)),
                                    exit = shrinkVertically(tween(GROUP_ANIMATION_MS), shrinkTowards = Alignment.Top) +
                                        fadeOut(tween(GROUP_ANIMATION_MS))
                                ) {
                                    Column(
                                        modifier = Modifier.padding(top = 8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        sections.pending.forEach { tx ->
                                            key(tx.id) {
                                                val bringIntoView = remember { BringIntoViewRequester() }
                                                val isTarget = tx.id == highlightedTxId
                                                // A jump to a pending booking scrolls the list to the group; this
                                                // brings the row itself on screen when the group is long
                                                LaunchedEffect(isTarget) {
                                                    if (isTarget) {
                                                        delay(GROUP_ANIMATION_MS + 120L)
                                                        bringIntoView.bringIntoView()
                                                    }
                                                }
                                                Box(Modifier.bringIntoViewRequester(bringIntoView)) { txRow(tx) }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                groups.forEach { (categoryId, groupTxs) ->
                    if (sortMode == TxSortMode.CATEGORY) {
                        item(key = "cat_header_$categoryId") {
                            CategoryGroupHeader(
                                name = categoryLabel(categoryId),
                                count = groupTxs.size,
                                totalCents = groupTxs.sumOf {
                                    FinanceCalculator.signedImpactForMonth(
                                        tx = it,
                                        yearMonth = state.selectedYearMonth,
                                        frontedCents = iouShareMaps.first[it.id] ?: 0L,
                                        repaidCents = iouShareMaps.second[it.id] ?: 0L,
                                        refundShare = refundShares[it.id]
                                    )
                                }
                            )
                        }
                    }
                    items(groupTxs, key = { it.id }) { tx -> txRow(tx) }
                }
            }
        }

        // Bottom-right + FAB with clean action menu (Manual / Receipt Scan / CSV Import)
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp)
        ) {
            FloatingActionButton(
                onClick = { showFabMenu = true },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.testTag("tx_add_fab")
            ) {
                Icon(Icons.Rounded.Add, contentDescription = "Buchung hinzufügen oder importieren")
            }

            DropdownMenu(
                expanded = showFabMenu,
                onDismissRequest = { showFabMenu = false }
            ) {
                DropdownMenuItem(
                    text = { Text("Neue Buchung") },
                    leadingIcon = { Icon(Icons.Rounded.Add, contentDescription = null) },
                    onClick = {
                        showFabMenu = false
                        onAddManualTransaction()
                    }
                )
                if (state.settings.aiFeaturesEnabled) {
                    DropdownMenuItem(
                        text = { Text("Beleg scannen (KI)") },
                        leadingIcon = { Icon(Icons.Rounded.DocumentScanner, contentDescription = null) },
                        onClick = {
                            showFabMenu = false
                            onOpenReceiptScan()
                        }
                    )
                }
                DropdownMenuItem(
                    text = { Text("CSV importieren") },
                    leadingIcon = { Icon(Icons.Rounded.UploadFile, contentDescription = null) },
                    onClick = {
                        showFabMenu = false
                        onOpenCsvImport()
                    }
                )
            }
        }
    }

    if (showFilterDialog) {
        TransactionFilterDialog(
            accounts = state.accounts,
            activeAccountFilterId = activeAccountFilterId,
            monthCategoryIds = monthCategoryIds,
            selectedCategoryIds = selectedCategoryIds,
            categoryLabel = ::categoryLabel,
            onSelectAccount = { selectedAccountFilterId = it },
            onToggleCategory = { id ->
                selectedCategoryIds = if (id in selectedCategoryIds) {
                    selectedCategoryIds - id
                } else {
                    selectedCategoryIds + id
                }
            },
            onClearCategories = { selectedCategoryIds = emptySet() },
            hideAnnual = hideAnnual,
            onHideAnnualChange = onHideAnnualChange,
            onResetAll = {
                selectedAccountFilterId = null
                selectedCategoryIds = emptySet()
                onHideAnnualChange(false)
            },
            onDismiss = { showFilterDialog = false }
        )
    }

    categoryPickerTx?.let { targetTx ->
        CategoryPickerDialog(
            title = "Kategorie wählen",
            subtitle = "${targetTx.merchantName} · Ohne Haken bleibt diese Kategorie nur für diese Buchung geschützt gespeichert",
            categories = state.categories,
            selectedCategoryId = targetTx.categoryId,
            showRememberToggle = true,
            initialRemember = targetTx.categoryId == null,
            onSelect = { catId, rememberRule ->
                onQuickAssignCategory(targetTx, catId, rememberRule)
                categoryPickerTx = null
            },
            onDismiss = { categoryPickerTx = null }
        )
    }
    refundDialogTx?.let { targetTx ->
        MarkAsRefundDialog(
            transaction = targetTx,
            allTransactions = state.allTransactions,
            categories = state.categories,
            onConfirm = { catId, linkedExpenseId, targetYm ->
                onQuickConvertToRefund(targetTx, catId, linkedExpenseId, targetYm)
                refundDialogTx = null
            },
            onDismiss = { refundDialogTx = null }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TransactionFilterDialog(
    accounts: List<AccountBalanceSummary>,
    activeAccountFilterId: Long?,
    monthCategoryIds: List<Long?>,
    selectedCategoryIds: Set<Long?>,
    categoryLabel: (Long?) -> String,
    onSelectAccount: (Long?) -> Unit,
    onToggleCategory: (Long?) -> Unit,
    onClearCategories: () -> Unit,
    hideAnnual: Boolean,
    onHideAnnualChange: (Boolean) -> Unit,
    onResetAll: () -> Unit,
    onDismiss: () -> Unit
) {
    val hasAnyFilter = activeAccountFilterId != null || selectedCategoryIds.isNotEmpty() || hideAnnual
    SafeAppDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("tx_filter_dialog")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Buchungen filtern",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )

                if (accounts.size > 1) {
                    Text("Konto", style = MaterialTheme.typography.labelLarge)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        FilterChip(
                            selected = activeAccountFilterId == null,
                            onClick = { onSelectAccount(null) },
                            label = { Text("Alle Konten") },
                            modifier = Modifier.testTag("tx_account_filter_all")
                        )
                        accounts.forEach { accSummary ->
                            FilterChip(
                                selected = activeAccountFilterId == accSummary.account.id,
                                onClick = {
                                    onSelectAccount(
                                        if (activeAccountFilterId == accSummary.account.id) null else accSummary.account.id
                                    )
                                },
                                label = { Text(accSummary.account.name) },
                                modifier = Modifier.testTag("tx_account_filter_${accSummary.account.id}")
                            )
                        }
                    }
                }

                Text("Kategorie", style = MaterialTheme.typography.labelLarge)
                if (monthCategoryIds.isEmpty()) {
                    Text(
                        text = "Keine Kategorien in diesem Monat vorhanden.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        FilterChip(
                            selected = selectedCategoryIds.isEmpty(),
                            onClick = onClearCategories,
                            label = { Text("Alle Kategorien") },
                            modifier = Modifier.testTag("tx_category_filter_all")
                        )
                        monthCategoryIds.forEach { id ->
                            FilterChip(
                                selected = id in selectedCategoryIds,
                                onClick = { onToggleCategory(id) },
                                label = { Text(categoryLabel(id)) },
                                modifier = Modifier.testTag("tx_category_filter_${id ?: "none"}")
                            )
                        }
                    }
                }

                Text("Anzeige", style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(
                            value = hideAnnual,
                            role = Role.Switch,
                            onValueChange = onHideAnnualChange
                        )
                        .testTag("tx_filter_hide_annual"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Jahresbuchungen ausblenden", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = "Buchungen mit „Jahr“-Markierung. Bleibt gespeichert, die Suche findet sie weiterhin.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(checked = hideAnnual, onCheckedChange = null)
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = onResetAll,
                    enabled = hasAnyFilter,
                    modifier = Modifier.testTag("tx_filter_reset")
                ) {
                    Text("Zurücksetzen")
                }
                Button(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("tx_filter_done")
                ) {
                    Text("Fertig")
                }
            }
        }
    }
}

@Composable
private fun CollapsibleGroupHeader(
    title: String,
    count: Int,
    amountText: String?,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onToggle,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "$title ($count)",
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (amountText != null) {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = amountText,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.width(4.dp))
            val arrowRotation by animateFloatAsState(
                targetValue = if (expanded) 180f else 0f,
                animationSpec = tween(GROUP_ANIMATION_MS),
                label = "groupArrow"
            )
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = if (expanded) "$title einklappen" else "$title ausklappen",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .size(22.dp)
                    .rotate(arrowRotation)
            )
        }
    }
}

@Composable
private fun CategoryGroupHeader(name: String, count: Int, totalCents: Long) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "$name ($count)",
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = CurrencyUtils.formatEuro(totalCents),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun TransactionRowCard(
    tx: TransactionEntity,
    selectedYearMonth: String,
    displayAmountCents: Long,
    categoryName: String?,
    isAnnualBudget: Boolean,
    savingsGoalName: String? = null,
    iconKey: String,
    colorHex: String,
    accountName: String,
    transferAccountName: String?,
    viewedFromReceivingAccount: Boolean = false,
    linkedFixedTitle: String?,
    linkedExpense: TransactionEntity?,
    refundedTotalCents: Long,
    refundShare: FinanceCalculator.RefundShare? = null,
    openIouCents: Long = 0L,
    totalIouCents: Long = 0L,
    settledIouNames: String? = null,
    onEdit: () -> Unit,
    onOpenCategoryPicker: () -> Unit,
    onMarkAsRefund: () -> Unit,
    onOpenIouSplit: () -> Unit = {},
    onHide: () -> Unit = {},
    onDelete: () -> Unit = {},
    highlighted: Boolean = false
) {
    val ext = LocalFinanceColors.current
    var showOverflowMenu by remember { mutableStateOf(false) }
    val isRefund = tx.type == TransactionType.REFUND
    val isIncome = tx.type == TransactionType.INCOME
    val isTransfer = tx.type == TransactionType.TRANSFER

    FinanceCard(
        onClick = onEdit,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        highlighted = highlighted,
        modifier = Modifier.testTag("tx_row_${tx.id}")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box {
                CategoryIconBadge(iconKey = iconKey, colorHex = colorHex, size = 40.dp, iconSize = 20.dp)
                // Fixposten indicator badge!
                if (tx.fixedItemId != null) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .size(16.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Rounded.EventRepeat,
                                contentDescription = "Fixposten",
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(11.dp)
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                // ONLY clean merchant name shown in list (full transfer purpose expandable inside Edit/Detail!)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = tx.merchantName,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (!savingsGoalName.isNullOrBlank()) {
                        Spacer(Modifier.width(6.dp))
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = ext.freeMoney.copy(alpha = 0.16f)
                        ) {
                            Text(
                                text = "Sparziel: $savingsGoalName",
                                style = MaterialTheme.typography.labelSmall,
                                color = ext.freeMoney,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                            )
                        }
                    } else if (isAnnualBudget) {
                        Spacer(Modifier.width(6.dp))
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.tertiaryContainer
                        ) {
                            Text(
                                text = "Jahr",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                            )
                        }
                    }
                    if (isRefund) {
                        Spacer(Modifier.width(6.dp))
                        Icon(
                            Icons.Rounded.Replay,
                            contentDescription = "Rückzahlung",
                            tint = ext.positive,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }

                val metaText = buildString {
                    append(DateUtils.formatDateGerman(tx.dateKey))
                    append(" · ")
                    when {
                        tx.isTransferCounterpart -> append("Umbuchung · Eingang auf $accountName")
                        isTransfer -> append("Umbuchung · $accountName → ${transferAccountName ?: "Konto"}")
                        isRefund -> append("Rückzahlung · ${categoryName ?: accountName}")
                        tx.fixedItemId != null -> append("Fixposten${if (!linkedFixedTitle.isNullOrBlank()) ": $linkedFixedTitle" else ""} · ${categoryName ?: accountName}")
                        else -> append("${categoryName ?: "Ohne Kategorie"} · $accountName")
                    }
                }
                Text(
                    text = metaText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                val refundSpread = refundShare?.spreadExpense?.let(FinanceCalculator::allocationSpread)
                if (isRefund && refundSpread != null) {
                    Text(
                        text = "Verteilt wie die Ausgabe über ${refundSpread.second} Monate (ab ${DateUtils.formatMonthYearGerman(refundSpread.first)})",
                        style = MaterialTheme.typography.labelSmall,
                        color = ext.accentText
                    )
                } else if (isRefund && !tx.refundTargetYearMonth.isNullOrBlank() && tx.refundTargetYearMonth != tx.yearMonth) {
                    val targetLabel = if (selectedYearMonth == tx.refundTargetYearMonth) {
                        "Gebucht am ${DateUtils.formatDateGerman(tx.dateKey)} · hier angerechnet"
                    } else {
                        "Angerechnet in ${DateUtils.formatMonthYearGerman(tx.refundTargetYearMonth)}"
                    }
                    Text(
                        text = targetLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = ext.accentText
                    )
                }

                if (isRefund && linkedExpense != null) {
                    Text(
                        text = "Verknüpft mit ${linkedExpense.merchantName} (${DateUtils.formatDateGerman(linkedExpense.dateKey)})",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (isRefund && (refundShare?.excessCents ?: 0L) > 0L) {
                    Text(
                        text = "Davon ${CurrencyUtils.formatEuro(refundShare!!.excessCents)} mehr als die Ausgabe – zählt als Einnahme",
                        style = MaterialTheme.typography.labelSmall,
                        color = ext.positive
                    )
                }
                val incomeSpread = FinanceCalculator.incomeSpread(tx)
                if (incomeSpread != null) {
                    val lastYm = DateUtils.addMonths(incomeSpread.first, incomeSpread.second - 1)
                    Text(
                        text = "Nachzahlung verteilt: ${DateUtils.formatMonthYearGerman(incomeSpread.first)} – ${DateUtils.formatMonthYearGerman(lastYm)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = ext.accentText
                    )
                }

                if (!isRefund && !isIncome && refundedTotalCents > 0L) {
                    Spacer(Modifier.height(3.dp))
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = ext.positive.copy(alpha = 0.14f)
                    ) {
                        Text(
                            text = "−${CurrencyUtils.formatEuro(refundedTotalCents)} erstattet",
                            style = MaterialTheme.typography.labelSmall,
                            color = ext.positive,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                }

                if (!isRefund && !isIncome && totalIouCents > 0L) {
                    Spacer(Modifier.height(3.dp))
                    val iouColor = if (openIouCents > 0L) ext.accentText else ext.positive
                    val iouLabel = if (openIouCents > 0L) {
                        "Auslage offen: ${CurrencyUtils.formatEuro(openIouCents)}"
                    } else {
                        "Auslage erledigt (${CurrencyUtils.formatEuro(totalIouCents)})"
                    }
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = iouColor.copy(alpha = 0.14f)
                    ) {
                        Text(
                            text = iouLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = iouColor,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                }

                if (isIncome && !settledIouNames.isNullOrBlank()) {
                    Spacer(Modifier.height(3.dp))
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = ext.positive.copy(alpha = 0.14f)
                    ) {
                        Text(
                            text = "Tilgt Auslage ($settledIouNames)",
                            style = MaterialTheme.typography.labelSmall,
                            color = ext.positive,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                }

                if (tx.categoryId == null && !isTransfer) {
                    Spacer(Modifier.height(4.dp))
                    Surface(
                        onClick = onOpenCategoryPicker,
                        shape = RoundedCornerShape(8.dp),
                        color = ext.warning.copy(alpha = 0.18f),
                        modifier = Modifier.testTag("tx_review_category_btn_${tx.id}")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Kategorie prüfen",
                                style = MaterialTheme.typography.labelSmall,
                                color = ext.warning,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(Modifier.width(2.dp))
                            Icon(
                                imageVector = Icons.Rounded.KeyboardArrowDown,
                                contentDescription = "Kategorie auswählen",
                                tint = ext.warning,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }
            }

            Column(horizontalAlignment = Alignment.End) {
                val displayAmount = when {
                    isIncome || isRefund || tx.isTransferCounterpart || viewedFromReceivingAccount ->
                        CurrencyUtils.formatEuro(displayAmountCents, showPlus = true)
                    else -> "-${CurrencyUtils.formatEuro(displayAmountCents)}"
                }
                val amountColor = when {
                    isIncome || isRefund -> ext.positive
                    isTransfer -> MaterialTheme.colorScheme.onSurfaceVariant
                    else -> MaterialTheme.colorScheme.onSurface
                }
                Text(
                    text = displayAmount,
                    style = MoneyAmountStyle,
                    color = amountColor,
                    fontWeight = FontWeight.SemiBold
                )
            }

            Box {
                IconButton(
                    onClick = { showOverflowMenu = true },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("tx_row_menu_${tx.id}")
                ) {
                    Icon(
                        Icons.Rounded.MoreVert,
                        contentDescription = "Weitere Aktionen für Buchung",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
                DropdownMenu(
                    expanded = showOverflowMenu,
                    onDismissRequest = { showOverflowMenu = false }
                ) {
                    if (tx.type == TransactionType.EXPENSE && !tx.isAutoGeneratedFixed) DropdownMenuItem(
                        text = { Text(if (totalIouCents > 0L) "Auslage bearbeiten" else "Auslage / Teilen") },
                        leadingIcon = {
                            Icon(Icons.Rounded.Groups, contentDescription = null, tint = ext.accentText)
                        },
                        onClick = {
                            showOverflowMenu = false
                            onOpenIouSplit()
                        },
                        modifier = Modifier.testTag("tx_menu_iou_${tx.id}")
                    )
                    // Only money that came in can be a refund: an expense would flip its sign and be counted twice
                    if (canMarkAsRefund(tx)) DropdownMenuItem(
                        text = {
                            Text(if (isRefund) "Rückzahlung anpassen" else "Als Rückzahlung markieren")
                        },
                        leadingIcon = {
                            Icon(Icons.Rounded.Replay, contentDescription = null, tint = ext.positive)
                        },
                        onClick = {
                            showOverflowMenu = false
                            onMarkAsRefund()
                        },
                        modifier = Modifier.testTag("tx_menu_refund_${tx.id}")
                    )
                    if (!isTransfer) DropdownMenuItem(
                        text = { Text("Kategorie ändern") },
                        leadingIcon = {
                            Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = null)
                        },
                        onClick = {
                            showOverflowMenu = false
                            onOpenCategoryPicker()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Bearbeiten") },
                        leadingIcon = {
                            Icon(Icons.Rounded.Edit, contentDescription = null)
                        },
                        onClick = {
                            showOverflowMenu = false
                            onEdit()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Verstecken") },
                        leadingIcon = {
                            Icon(Icons.Rounded.VisibilityOff, contentDescription = null)
                        },
                        onClick = {
                            showOverflowMenu = false
                            onHide()
                        },
                        modifier = Modifier.testTag("tx_menu_hide_${tx.id}")
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = "Löschen",
                                color = MaterialTheme.colorScheme.error
                            )
                        },
                        leadingIcon = {
                            Icon(
                                Icons.Rounded.DeleteOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error
                            )
                        },
                        onClick = {
                            showOverflowMenu = false
                            onDelete()
                        },
                        modifier = Modifier.testTag("tx_menu_delete_${tx.id}")
                    )
                }
            }
        }
    }
}

/** "Als Rückzahlung markieren" only for money that came in (income or an existing refund). */
internal fun canMarkAsRefund(tx: TransactionEntity): Boolean =
    tx.type == TransactionType.INCOME || tx.type == TransactionType.REFUND
