// Buchungen tab: TransactionsScreen with its list state, filtering, sorting, highlight jumps and dialogs.
// Split-out parts in this package: TransactionListLogic.kt (types and pure list helpers),
// TransactionListControls.kt (header row, search, filter chips, + button), TransactionListSections.kt
// (not-booked group, group headers, empty state), TransactionRowCard.kt and TransactionFilterDialog.kt.

package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.model.IouShareEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.model.isTransferCounterpart
import com.example.domain.BookingImpactCalculations
import com.example.domain.CashDepositMatcher
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.domain.FixedItemCalculations
import com.example.domain.IouAndLinkedCostCalculations
import com.example.domain.displayName
import com.example.ui.components.ChoiceDropdown
import com.example.ui.components.DropdownOption
import com.example.ui.components.MonthSelectorBar
import com.example.ui.sheets.CategoryPickerDialog
import com.example.ui.sheets.MarkAsRefundDialog
import com.example.viewmodel.FinanzKompassUiState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val TX_LIST_HEADER_KEY = "tx_list_header"
private const val TX_EMPTY_KEY = "tx_empty"
private const val TX_NOT_BOOKED_KEY = "tx_not_booked"
private const val DAY_HEADER_KEY_PREFIX = "day_header_"

private fun dayHeaderKey(dateKey: Int): String = "$DAY_HEADER_KEY_PREFIX$dateKey"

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
    onQuickConvertToRefund: (TransactionEntity, Long?, Long?, String?, Long?) -> Unit = { _, _, _, _, _ -> },
    onOpenIouSplit: (TransactionEntity) -> Unit = {},
    onTopBarActionsChange: (TxTopBarActions?) -> Unit = {}
) {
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
    val refundShares = remember(state.allTransactions, iouShares) {
        BookingImpactCalculations.buildRefundShares(state.allTransactions, iouShares)
    }
    val refundsByExpenseId = remember(state.allTransactions) {
        state.allTransactions
            .filter { it.type == TransactionType.REFUND && it.linkedRefundTxId != null }
            .groupBy { it.linkedRefundTxId!! }
    }
    val iouSharesByExpenseId = remember(iouShares) {
        iouShares.groupBy { it.expenseTransactionId }
    }
    val iouShareMaps = remember(iouShares, state.allTransactions) {
        IouAndLinkedCostCalculations.buildExclusionMaps(iouShares, state.allTransactions)
    }
    val linkedCostMaps = remember(state.allTransactions) {
        IouAndLinkedCostCalculations.buildLinkedCostMaps(state.allTransactions)
    }
    /** Bookings that paid back lent money, with the rows they paid back. */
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

    val unreviewedCount = remember(state.transactionsForMonth) {
        state.transactionsForMonth.count {
            isShownInTransactionList(it) && it.categoryId == null && it.type != TransactionType.TRANSFER
        }
    }

    val isSearching = searchQuery.trim().isNotEmpty()
    /** Month whose bookings are listed, null while searching over all months. */
    val listYearMonth = state.selectedYearMonth.takeUnless { isSearching && searchAllMonths }
    val coverageKeys = remember(state.allTransactions) {
        FixedItemCalculations.realFixedCoverageKeys(state.allTransactions)
    }
    val sourceTransactions = remember(isSearching, searchAllMonths, state.allTransactions, state.transactionsForMonth, coverageKeys) {
        if (isSearching && searchAllMonths) {
            state.allTransactions.filter {
                isShownInTransactionList(it) && !FixedItemCalculations.isSupersededAutoPlaceholder(it, coverageKeys)
            }
        } else {
            state.transactionsForMonth.filter(::isShownInTransactionList)
        }
    }

    val filtered = remember(sourceTransactions, selectedFilter, selectedCategoryIds, variableOnlyFilter, hideAnnual, activeAccountFilterId, searchQuery, catMap, listYearMonth, refundShares, settledSharesByIncomeId) {
        val q = searchQuery.trim().lowercase()
        // "12,50" / "12.50" / "12" also find bookings by amount
        val queryCents = if (q.isEmpty()) null else CurrencyUtils.parseEuroInputToCents(q)?.takeIf { it > 0L }
        sourceTransactions.filter { tx ->
            val shownAmt = rowAmountCents(tx, listYearMonth, refundShares)
            val matchesFilter = when (selectedFilter) {
                TxFilter.ALL -> true
                TxFilter.UNREVIEWED -> tx.categoryId == null && tx.type != TransactionType.TRANSFER
                TxFilter.EXPENSES -> tx.type == TransactionType.EXPENSE || tx.type == TransactionType.REFUND
                TxFilter.INCOME -> tx.type == TransactionType.INCOME
                TxFilter.REFUNDS -> tx.type == TransactionType.REFUND || tx.id in settledSharesByIncomeId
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
                (shownAmt > 0L && CurrencyUtils.centsToEditText(shownAmt).startsWith(q)) ||
                CurrencyUtils.centsToEditText(tx.amountCents).startsWith(q)
            val matchesCategory = selectedCategoryIds.isEmpty() ||
                (tx.categoryId in selectedCategoryIds && tx.type != TransactionType.TRANSFER)
            matchesFilter && matchesVariableOnly && matchesAnnual && matchesCategory && matchesAccount && matchesQuery
        }
    }

    val searchNetCents = remember(filtered, isSearching, listYearMonth, refundShares) {
        if (!isSearching) 0L else filtered.sumOf { signedRowCents(it, rowAmountCents(it, listYearMonth, refundShares)) }
    }

    fun categoryLabel(id: Long?): String = catMap[id]?.name ?: "Ohne Kategorie"
    val monthCategoryIds = remember(sourceTransactions, catMap) {
        sourceTransactions
            .filter { it.type != TransactionType.TRANSFER }
            .map { it.categoryId }
            .distinct()
            .sortedWith(compareBy<Long?> { it == null }.thenBy { categoryLabel(it).lowercase() })
    }
    // Real bookings first; open Fixposten and shares of earlier payments are hidden behind one line at the end.
    // Transfers only with their filter or while searching
    val sections = remember(filtered, selectedFilter, isSearching, sortMode, listYearMonth, refundShares) {
        val raw = partitionTransactionSections(
            filtered,
            listYearMonth = listYearMonth,
            showTransfers = selectedFilter == TxFilter.TRANSFERS || isSearching
        )
        raw.copy(
            pending = sortTransactions(raw.pending, sortMode),
            spread = sortTransactions(raw.spread, sortMode) { rowAmountCents(it, listYearMonth, refundShares) }
        )
    }
    val notBookedParts = remember(sections, listYearMonth, refundShares) {
        listOf("Offene Fixposten" to sections.pending, "Umgelegte Beträge" to sections.spread)
            .filter { (_, txs) -> txs.isNotEmpty() }
            .map { (title, txs) ->
                NotBookedPart(title, txs, txs.sumOf { signedRowCents(it, rowAmountCents(it, listYearMonth, refundShares)) })
            }
    }
    // Sorted by date, every day gets a heading and the rows leave out the date
    val showDayHeaders = sortMode == TxSortMode.DATE_DESC
    val dayHeaderReferenceYear = listYearMonth?.let(DateUtils::yearOf) ?: DateUtils.currentYear()
    val dayLabel: ((Int) -> String)? = if (showDayHeaders) {
        { dateKey -> dayHeaderLabel(dateKey, referenceYear = dayHeaderReferenceYear) }
    } else {
        null
    }
    val dayGroups: List<Pair<Int, List<TransactionEntity>>> = remember(sections, showDayHeaders) {
        if (showDayHeaders) groupByDay(sections.regular) else emptyList()
    }
    val groups: List<Pair<Long?, List<TransactionEntity>>> = remember(sections, sortMode, catMap) {
        if (sortMode != TxSortMode.CATEGORY) {
            listOf(null to sortTransactions(sections.regular, sortMode))
        } else {
            // Stable grouping: inside a category the bookings keep their date order
            sections.regular.groupBy { it.categoryId }.toList()
                .sortedWith(compareBy<Pair<Long?, List<TransactionEntity>>> { it.first == null }
                    .thenBy { categoryLabel(it.first).lowercase() })
        }
    }

    // Month whose not-booked part was opened, so it is closed again in every other month
    var notBookedOpenFor by remember { mutableStateOf<String?>(null) }
    // Booking that was jumped to (e.g. from the Fixkosten tab), briefly outlined
    var highlightedTxId by remember { mutableStateOf<Long?>(null) }
    var pendingHighlightRequest by remember { mutableStateOf<Long?>(null) }
    // Search hits and bookings to review must not be overlooked behind the line
    val notBookedAlwaysOpen = isSearching || selectedFilter == TxFilter.UNREVIEWED
    val notBookedExpanded = notBookedAlwaysOpen || notBookedOpenFor == state.selectedYearMonth
    val showEmptyCard = sections.regular.isEmpty() && (notBookedParts.isEmpty() || !notBookedAlwaysOpen)

    // LazyColumn keys in render order, used to find the index of a booking to scroll to.
    // The not-booked entries live inside the single group item, so they map to its key.
    val renderedKeys: List<Any> = buildList {
        add(TX_LIST_HEADER_KEY)
        if (showEmptyCard) add(TX_EMPTY_KEY)
        if (showDayHeaders) {
            dayGroups.forEach { (dateKey, dayTxs) ->
                add(dayHeaderKey(dateKey))
                dayTxs.forEach { add(it.id) }
            }
        } else {
            groups.forEach { (categoryId, groupTxs) ->
                if (sortMode == TxSortMode.CATEGORY) add("cat_header_$categoryId")
                groupTxs.forEach { add(it.id) }
            }
        }
        if (notBookedParts.isNotEmpty()) add(TX_NOT_BOOKED_KEY)
    }
    val currentRenderedKeys by rememberUpdatedState(renderedKeys)
    val currentNotBookedIds by rememberUpdatedState((sections.pending + sections.spread).mapTo(HashSet()) { it.id })
    val currentYearMonth by rememberUpdatedState(state.selectedYearMonth)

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
                val key: Any = if (targetId in currentNotBookedIds) TX_NOT_BOOKED_KEY else targetId
                currentRenderedKeys.indexOf(key)
            }.first { it >= 0 }
        }
        if (index != null) {
            if (targetId in currentNotBookedIds) notBookedOpenFor = currentYearMonth
            // Show the day heading above the booking too
            val headerAbove = (currentRenderedKeys.getOrNull(index - 1) as? String)?.startsWith(DAY_HEADER_KEY_PREFIX) == true
            listState.animateScrollToItem(if (headerAbove) index - 1 else index)
        }
        delay(2_500L)
        if (highlightedTxId == targetId) highlightedTxId = null
        pendingHighlightRequest = null
    }

    val toggleNotBooked: () -> Unit = {
        if (notBookedExpanded) {
            notBookedOpenFor = null
        } else {
            notBookedOpenFor = state.selectedYearMonth
            // The rows open below the screen edge: bring the line to the top once they are there
            coroutineScope.launch {
                delay(NOT_BOOKED_ANIMATION_MS.toLong())
                val index = currentRenderedKeys.indexOf(TX_NOT_BOOKED_KEY)
                if (index >= 0) listState.animateScrollToItem(index)
            }
        }
    }

    // One booking row – shared by the regular list and the not-booked group
    val txRow: @Composable (TransactionEntity) -> Unit = { tx ->
        val cat = catMap[tx.categoryId]

        val isAnnualBudget = isAnnualBooking(tx, cat)
        val savingsGoalName = tx.savingsGoalId?.let { savingsGoalById[it]?.name }

        val linkedExpense = tx.linkedRefundTxId?.let { txById[it] }
        // Anything refunded beyond the purchase counts as income, not as refund of this expense
        val refundedTotalCents = if (tx.type == TransactionType.EXPENSE) {
            // Without paid back lent money, which has its own line
            (refundsByExpenseId[tx.id]?.sumOf { refundShares[it.id]?.refundPartCents ?: it.amountCents } ?: 0L)
                .coerceAtMost(tx.amountCents)
        } else 0L
        val txIouShares = iouSharesByExpenseId[tx.id].orEmpty()
        val openIouCents = txIouShares.filter { !it.isSettled }.sumOf { it.amountCents }
        val totalIouCents = txIouShares.sumOf { it.amountCents }
        val settledIouNames = settledSharesByIncomeId[tx.id]
            ?.map { it.displayName }
            ?.distinct()
            ?.takeIf { it.isNotEmpty() }
            ?.joinToString(", ")
        val incomeCostCents = linkedCostMaps.costByIncome[tx.id] ?: 0L
        val costOfIncome = tx.costOfIncomeTxId
            ?.takeIf { linkedCostMaps.coveredByExpense.containsKey(tx.id) }
            ?.let { txById[it] }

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
            listYearMonth = listYearMonth,
            displayAmountCents = rowAmountCents(tx, listYearMonth, refundShares),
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
            viewedFromReceivingAccount = viewedFromReceivingAccount,
            spread = if (isPaidInOtherMonth(tx, listYearMonth)) null else spreadDisplay(tx, fixedById),
            linkedExpense = linkedExpense,
            refundedTotalCents = refundedTotalCents,
            refundShare = refundShares[tx.id],
            openIouCents = openIouCents,
            totalIouCents = totalIouCents,
            settledIouNames = settledIouNames,
            incomeCostCents = incomeCostCents,
            costOfIncome = costOfIncome,
            onEdit = { onEditTransaction(tx) },
            onOpenCategoryPicker = { categoryPickerTx = tx },
            onMarkAsRefund = { refundDialogTx = tx },
            onOpenIouSplit = { onOpenIouSplit(tx) },
            highlighted = tx.id == highlightedTxId,
            showDate = !showDayHeaders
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
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 88.dp),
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
                    // Same 14 dp gap below the month bar as on the other tabs (8 dp column spacing + 6 dp)
                    Spacer(Modifier.height(6.dp))

                    TransactionListActionsRow(
                        selectedYearMonth = state.selectedYearMonth,
                        bookingCount = sections.regular.size,
                        sortMode = sortMode,
                        showSortMenu = showSortMenu,
                        onShowSortMenuChange = { showSortMenu = it },
                        onSortModeChange = onSortModeChange,
                        activeFilterCount = activeFilterCount,
                        onOpenFilter = { showFilterDialog = true },
                        showSearchField = showSearchField,
                        onToggleSearch = {
                            showSearchField = !showSearchField
                            if (!showSearchField) searchQuery = ""
                        },
                        onButtonRowBottomChange = { buttonRowBottomPx = it }
                    )

                    if (showSearchField) {
                        TransactionSearchField(
                            searchQuery = searchQuery,
                            onSearchQueryChange = { searchQuery = it },
                            focusRequester = searchFocusRequester,
                            isSearching = isSearching,
                            searchAllMonths = searchAllMonths,
                            onSearchAllMonthsChange = { searchAllMonths = it },
                            selectedYearMonth = state.selectedYearMonth,
                            resultCount = filtered.size,
                            searchNetCents = searchNetCents
                        )
                    }

                    ChoiceDropdown(
                        label = "Anzeigen",
                        options = TxFilter.entries.map { filter ->
                            val optionLabel = if (filter == TxFilter.UNREVIEWED && unreviewedCount > 0) {
                                "${filter.label} ($unreviewedCount)"
                            } else {
                                filter.label
                            }
                            DropdownOption(filter, optionLabel, "tx_filter_${filter.name.lowercase()}")
                        },
                        selected = selectedFilter,
                        onSelect = { filter ->
                            selectedFilter = filter
                            if (filter == TxFilter.FIXED) variableOnlyFilter = false
                        },
                        fieldTestTag = "tx_filter_dropdown"
                    )

                    // Show compact removable chips ONLY when account/category/variable filters or a custom sort are active
                    if (activeAccountFilterId != null || selectedCategoryIds.isNotEmpty() || variableOnlyFilter || hideAnnual || sortMode != TxSortMode.DATE_DESC) {
                        ActiveTransactionFilterChips(
                            hideAnnual = hideAnnual,
                            onHideAnnualChange = onHideAnnualChange,
                            variableOnlyFilter = variableOnlyFilter,
                            onClearVariableOnly = { variableOnlyFilter = false },
                            activeAccountFilterId = activeAccountFilterId,
                            accMap = accMap,
                            onClearAccountFilter = { selectedAccountFilterId = null },
                            selectedCategoryIds = selectedCategoryIds,
                            categoryLabel = ::categoryLabel,
                            onClearCategories = { selectedCategoryIds = emptySet() },
                            sortMode = sortMode,
                            onSortModeChange = onSortModeChange
                        )
                    }
                }
            }

            if (showEmptyCard) {
                item(key = TX_EMPTY_KEY) {
                    EmptyTransactionsCard()
                }
            }
            if (dayLabel != null) {
                dayGroups.forEach { (dateKey, dayTxs) ->
                    item(key = dayHeaderKey(dateKey)) { DayHeader(dayLabel(dateKey)) }
                    items(dayTxs, key = { it.id }) { tx -> txRow(tx) }
                }
            } else groups.forEach { (categoryId, groupTxs) ->
                if (sortMode == TxSortMode.CATEGORY) {
                    item(key = "cat_header_$categoryId") {
                        ListGroupHeader(
                            title = "${categoryLabel(categoryId)} (${groupTxs.size})",
                            totalCents = groupTxs.sumOf {
                                signedRowCents(
                                    tx = it,
                                    amountCents = it.amountCents,
                                    frontedCents = iouShareMaps.first[it.id] ?: 0L,
                                    repaidCents = iouShareMaps.second[it.id] ?: 0L
                                )
                            }
                        )
                    }
                }
                items(groupTxs, key = { it.id }) { tx -> txRow(tx) }
            }
            if (notBookedParts.isNotEmpty()) {
                item(key = TX_NOT_BOOKED_KEY) {
                    NotBookedGroup(
                        title = if (listYearMonth == null) "Noch nicht gebucht" else "Nicht in diesem Monat gebucht",
                        parts = notBookedParts,
                        expanded = notBookedExpanded,
                        highlightedTxId = highlightedTxId,
                        onToggle = toggleNotBooked.takeUnless { notBookedAlwaysOpen },
                        dayLabel = dayLabel,
                        txRow = txRow
                    )
                }
            }
        }

        // Bottom-right + FAB with clean action menu (Manual / Receipt Scan / CSV Import)
        TransactionAddFab(
            expanded = showFabMenu,
            onExpandedChange = { showFabMenu = it },
            aiEnabled = state.settings.aiFeaturesEnabled,
            onAddManualTransaction = onAddManualTransaction,
            onOpenReceiptScan = onOpenReceiptScan,
            onOpenCsvImport = onOpenCsvImport,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp)
        )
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
            subtitle = "${targetTx.merchantName} · Ohne Haken nur für diese Buchung",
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
            iouShares = iouShares,
            onConfirm = { catId, linkedExpenseId, targetYm, repaidShareId ->
                onQuickConvertToRefund(targetTx, catId, linkedExpenseId, targetYm, repaidShareId)
                refundDialogTx = null
            },
            onDismiss = { refundDialogTx = null }
        )
    }
}
