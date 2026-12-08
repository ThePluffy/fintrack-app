package com.example.domain

import com.example.ai.AiBudgetSuggestion
import com.example.data.model.AccountEntity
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
import com.example.data.model.IouShareEntity
import com.example.data.model.MonthlySavingsEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.model.isProratedFixedShare
import com.example.data.model.isTransferCounterpart
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

data class AccountBalanceSummary(
    val account: AccountEntity,
    val balanceCents: Long
)

data class BudgetProgress(
    val budget: BudgetEntity,
    val category: CategoryEntity?,
    val baseLimitCents: Long,
    val extraAllocatedCents: Long,
    val effectiveLimitCents: Long,
    val spentCents: Long,
    val refundedCents: Long
) {
    /** How close the budget is to its limit; spending without any limit counts as furthest beyond it. */
    val limitProximity: Float
        get() = if (effectiveLimitCents <= 0L && netSpentCents > 0L) Float.MAX_VALUE else progressRatio
    val signedNetSpentCents: Long get() = spentCents - refundedCents
    val netSpentCents: Long get() = signedNetSpentCents.coerceAtLeast(0L)
    /** Positive credit when refunds/offsets exceed expenses in this budget (negative budget balance). */
    val excessCreditCents: Long get() = (refundedCents - spentCents).coerceAtLeast(0L)
    val remainingCents: Long get() = effectiveLimitCents - netSpentCents
    val overdrawnCents: Long get() = (netSpentCents - effectiveLimitCents).coerceAtLeast(0L)
    val progressRatio: Float
        get() = if (effectiveLimitCents <= 0L) 0f else (netSpentCents.toFloat() / effectiveLimitCents.toFloat())
    val percentInt: Int get() = (progressRatio * 100f).roundToLong().toInt()
}

data class BarSegment(
    val id: String,
    val label: String,
    val amountCents: Long,
    val colorHex: String,
    val targetTab: Int,
    val targetBudgetId: Long? = null,
    /** Categories whose bookings make up this segment (null = without category); empty = no category filter */
    val categoryIds: Set<Long?> = emptySet()
)

data class OverviewSummary(
    val selectedYearMonth: String,
    val remainingDays: Int,
    val totalMonthlyIncomeCents: Long,
    val fixedExpensesCents: Long,
    val budgetSpentCents: Long,
    val unbudgetedVariableExpensesCents: Long,
    val availableCents: Long,
    val segments: List<BarSegment>,
    val annualCategoryExpensesInMonthCents: Long = 0L,
    val annualCategoryIdsInMonth: Set<Long?> = emptySet(),
    /** Categories of all bookings behind [variableExpensesCents] */
    val variableCategoryIds: Set<Long?> = emptySet(),
    /** Variable expenses only (all spent monthly budgets + unbudgeted), excluding fixed costs & free money */
    val variableExpenseSegments: List<BarSegment> = emptyList(),
    /** Net excess refunds beyond expenses in unbudgeted/budgeted monthly categories that increase [availableCents]. */
    val unbudgetedExcessRefundCents: Long = 0L,
    /** Safe-to-spend amount per remaining day (including today) for the active/future month (>= 0). */
    val dailyAvailableCents: Long = 0L
) {
    /** Everything spent this month beyond the fixed costs: inside and outside of budgets */
    val variableExpensesCents: Long get() = budgetSpentCents + unbudgetedVariableExpensesCents
}

data class AnnualPoolBreakdown(
    val freeYearMoneyCents: Long = 0L,
    val annualScopedIncomeCents: Long = 0L,
    val annualCategoryExpensesCents: Long = 0L,
    val unbudgetedAnnualExpensesCents: Long = 0L,
    /** Credit rolled over from monthly budgets that ended negative (e.g. refunds exceeding expenses). */
    val negativeBudgetCreditsCents: Long = 0L
)

data class MonthlyTrendPoint(
    val yearMonth: String,
    val label: String,
    val incomeCents: Long,
    val expenseCents: Long
)

data class PlannedFreeMoneySummary(
    val plannedFixedIncomeCents: Long = 0L,
    val plannedFixedExpensesCents: Long = 0L,
    val plannedMonthlyBudgetsCents: Long = 0L,
    val extraAllocatedMonthlyCents: Long = 0L,
    val budgetSpentCents: Long = 0L,
    val unbudgetedSpentCents: Long = 0L,
    val excessRefundCents: Long = 0L
) {
    val plannedFreeCents: Long get() = plannedFixedIncomeCents - plannedFixedExpensesCents
    /** Positive when monthly budget limits exceed [plannedFreeCents] ("drüber"), negative when below ("drunter"). */
    val budgetsVsPlannedFreeDeltaCents: Long get() = plannedMonthlyBudgetsCents - plannedFreeCents
    /** Unplanned buffer remaining from [plannedFreeCents] after subtracting monthly budget limits (>= 0). */
    val unplannedFreeCents: Long get() = (plannedFreeCents - plannedMonthlyBudgetsCents).coerceAtLeast(0L)
    /** Amount by which monthly budget limits exceed [plannedFreeCents] (>= 0). */
    val overPlannedBudgetsCents: Long get() = (plannedMonthlyBudgetsCents - plannedFreeCents).coerceAtLeast(0L)
    val netVariableSpentCents: Long
        get() = (budgetSpentCents + unbudgetedSpentCents - excessRefundCents).coerceAtLeast(0L)
    val remainingPlannedFreeCents: Long
        get() = plannedFreeCents - budgetSpentCents - unbudgetedSpentCents + excessRefundCents
}

data class YearToDateSummary(
    val year: Int,
    val fixedCostsCents: Long,
    val fixedIncomeCents: Long,
    val ongoingExpensesCents: Long,
    val ongoingIncomeCents: Long
) {
    val totalIncomeCents: Long get() = fixedIncomeCents + ongoingIncomeCents
    val totalExpensesCents: Long get() = fixedCostsCents + ongoingExpensesCents
    val netBalanceCents: Long get() = totalIncomeCents - totalExpensesCents
    val isSurplus: Boolean get() = netBalanceCents >= 0L
}

data class NextMonthForecast(
    val nextYearMonth: String,
    val expectedIncomeCents: Long,
    val expectedFixedExpensesCents: Long,
    val expectedBudgetsCents: Long,
    val expectedFreeCents: Long,
    /** Known share of costs that were spread over several months without a Fixposten. */
    val expectedSpreadCents: Long = 0L
)

data class PlannerItem(
    val id: String,
    val title: String,
    val amountCents: Long,
    val divisor: Int = 1,
    val isIncome: Boolean = false,
    val isBudget: Boolean = false,
    val isEnabled: Boolean = true,
    val startYearMonth: String = "",
    val endYearMonth: String = ""
) {
    val effectiveCents: Long
        get() = if (!isEnabled) 0L else (amountCents / divisor.coerceAtLeast(1).toDouble()).roundToLong()

    fun isActiveInMonth(yearMonth: String): Boolean {
        if (!isEnabled) return false
        if (startYearMonth.isNotBlank() && yearMonth < startYearMonth) return false
        if (endYearMonth.isNotBlank() && yearMonth > endYearMonth) return false
        return true
    }
}

data class PlannerMonthPoint(
    val monthOffset: Int,
    val yearMonth: String,
    val shortLabel: String,
    val simulatedIncomeCents: Long,
    val simulatedExpensesCents: Long,
    val simulatedNetCents: Long,
    val simulatedCumulativeCents: Long,
    val baselineNetCents: Long,
    val baselineCumulativeCents: Long
)

data class PlannerProjection(
    val startYearMonth: String = DateUtils.currentYearMonth(),
    val startingWealthCents: Long = 0L,
    val horizonMonths: Int = 12,
    val points: List<PlannerMonthPoint> = emptyList(),
    val hasBaselineDifference: Boolean = false
) {
    val endSimulatedWealthCents: Long
        get() = points.lastOrNull()?.simulatedCumulativeCents ?: startingWealthCents
    val endBaselineWealthCents: Long
        get() = points.lastOrNull()?.baselineCumulativeCents ?: startingWealthCents
    val cumulativeSimulatedDeltaCents: Long
        get() = endSimulatedWealthCents - startingWealthCents
    val differenceToBaselineCents: Long
        get() = endSimulatedWealthCents - endBaselineWealthCents
}

data class PlannerResult(
    val totalIncomeCents: Long,
    val totalFixedExpensesCents: Long,
    val totalBudgetsCents: Long,
    val netBalanceCents: Long,
    val isInDeficit: Boolean,
    val recommendations: List<String>
)

object FinanceCalculator {

    private val ymRegex = Regex("\\d{4}-\\d{2}")
    private const val MAX_INDIVIDUAL_BUDGET_SEGMENTS = 4

    /**
     * Returns the month in which a refund offsets expenses/budgets (defaults to its bank booking month,
     * or the user-chosen purchase/target month for cross-month refunds).
     */
    fun effectiveRefundYearMonth(tx: TransactionEntity): String {
        val target = tx.refundTargetYearMonth
        return if (!target.isNullOrBlank() && target.matches(ymRegex)) target else tx.yearMonth
    }

    /**
     * How a refund counts: [refundPartCents] offsets its category (at most what is left of the linked expense),
     * [excessCents] beyond the linked expense counts as variable income. A refund linked to a spread expense
     * ([spreadExpense]) is spread over the same months as that expense.
     */
    data class RefundShare(
        val refundPartCents: Long,
        val excessCents: Long,
        val spreadExpense: TransactionEntity? = null
    )

    /**
     * Splits every visible refund that is linked to a visible expense: linked refunds fill the expense amount in
     * chronological order, whatever goes beyond it is excess. Refunds without a usable link are not in the map
     * (see [refundShareOf]).
     */
    fun buildRefundShares(transactions: List<TransactionEntity>): Map<Long, RefundShare> {
        val expensesById = transactions
            .filter { !it.isHidden && it.type == TransactionType.EXPENSE }
            .associateBy { it.id }
        val result = mutableMapOf<Long, RefundShare>()
        transactions
            .filter { !it.isHidden && it.type == TransactionType.REFUND && it.linkedRefundTxId != null }
            .filter { expensesById.containsKey(it.linkedRefundTxId) }
            .groupBy { it.linkedRefundTxId!! }
            .forEach { (expenseId, refunds) ->
                val expense = expensesById.getValue(expenseId)
                val spread = expense.takeIf { allocationSpread(it) != null }
                var remaining = expense.amountCents.coerceAtLeast(0L)
                refunds.sortedWith(compareBy<TransactionEntity> { it.dateKey }.thenBy { it.id }).forEach { refund ->
                    val amount = refund.amountCents.coerceAtLeast(0L)
                    val part = min(amount, remaining)
                    remaining -= part
                    result[refund.id] = RefundShare(part, amount - part, spread)
                }
            }
        return result
    }

    fun refundShareOf(tx: TransactionEntity, shares: Map<Long, RefundShare>): RefundShare =
        shares[tx.id] ?: RefundShare(tx.amountCents.coerceAtLeast(0L), 0L, null)

    /** (first month, number of months) of a booking spread over several months, null for a single month. */
    fun allocationSpread(tx: TransactionEntity): Pair<String, Int>? {
        val start = tx.spreadStartYearMonth.ifBlank { tx.yearMonth }
        return when (tx.allocationMode) {
            ExpenseAllocationMode.ANNUAL_SPREAD -> start to 12
            ExpenseAllocationMode.CUSTOM_RANGE -> start to tx.spreadMonthsCount.coerceIn(1, 60)
            else -> null
        }
    }

    /** Spread of an income (back payment over several months); incomes only use CUSTOM_RANGE. */
    fun incomeSpread(tx: TransactionEntity): Pair<String, Int>? =
        if (tx.type == TransactionType.INCOME && tx.allocationMode == ExpenseAllocationMode.CUSTOM_RANGE) {
            allocationSpread(tx)
        } else null

    /** All months covered by a spread (first month, count). */
    fun spreadMonths(spread: Pair<String, Int>): List<String> =
        (0 until spread.second).map { DateUtils.addMonths(spread.first, it) }

    /**
     * Share of month [index] when [amount] is spread evenly over [count] months: the cents that don't divide go to
     * the first months, so that the months add up to exactly the amount (rounding each month would not).
     */
    private fun evenSlice(amount: Long, count: Int, index: Int): Long =
        if (index !in 0 until count) 0L else amount / count + if (index < amount % count) 1L else 0L

    private fun spreadSliceForMonth(amount: Long, spread: Pair<String, Int>, yearMonth: String): Long {
        if (amount <= 0L) return 0L
        return evenSlice(amount, spread.second, DateUtils.monthsBetween(spread.first, yearMonth))
    }

    private fun spreadSliceForYear(amount: Long, spread: Pair<String, Int>, year: Int): Long {
        if (amount <= 0L) return 0L
        val startYear = DateUtils.yearOf(spread.first)
        val endYear = DateUtils.yearOf(DateUtils.addMonths(spread.first, spread.second - 1))
        if (year < startYear || year > endYear) return 0L
        if (startYear == year && endYear == year) return amount
        return (1..12).sumOf { m -> spreadSliceForMonth(amount, spread, DateUtils.formatYearMonthKey(year, m)) }
    }

    /** Part of a refund that offsets expenses in [yearMonth] (spread like its linked expense, if that one is spread). */
    fun refundImpactForMonth(tx: TransactionEntity, yearMonth: String, share: RefundShare): Long {
        if (tx.type != TransactionType.REFUND) return 0L
        val part = share.refundPartCents
        if (part <= 0L) return 0L
        val spread = share.spreadExpense?.let(::allocationSpread)
        if (spread != null) return spreadSliceForMonth(part, spread, yearMonth)
        return if (effectiveRefundYearMonth(tx) == yearMonth) part else 0L
    }

    fun refundImpactForYear(tx: TransactionEntity, year: Int, share: RefundShare): Long {
        if (tx.type != TransactionType.REFUND) return 0L
        val part = share.refundPartCents
        if (part <= 0L) return 0L
        val spread = share.spreadExpense?.let(::allocationSpread)
        if (spread != null) return spreadSliceForYear(part, spread, year)
        return if (DateUtils.yearOf(effectiveRefundYearMonth(tx)) == year) part else 0L
    }

    /** Month in which the excess of a refund counts as variable income. */
    fun refundExcessYearMonth(tx: TransactionEntity, share: RefundShare): String =
        if (share.spreadExpense != null) tx.yearMonth else effectiveRefundYearMonth(tx)

    fun refundExcessForMonth(tx: TransactionEntity, yearMonth: String, share: RefundShare): Long =
        if (tx.type == TransactionType.REFUND && share.excessCents > 0L && refundExcessYearMonth(tx, share) == yearMonth) {
            share.excessCents
        } else 0L

    fun refundExcessForYear(tx: TransactionEntity, year: Int, share: RefundShare): Long =
        if (tx.type == TransactionType.REFUND && share.excessCents > 0L && DateUtils.yearOf(refundExcessYearMonth(tx, share)) == year) {
            share.excessCents
        } else 0L

    /** All months in which a refund has any effect (refund part or excess). */
    fun refundEffectMonths(tx: TransactionEntity, share: RefundShare): Set<String> {
        val months = mutableSetOf<String>()
        val spread = share.spreadExpense?.let(::allocationSpread)
        if (share.refundPartCents > 0L) {
            if (spread != null) months.addAll(spreadMonths(spread)) else months.add(effectiveRefundYearMonth(tx))
        }
        if (share.excessCents > 0L) months.add(refundExcessYearMonth(tx, share))
        return months
    }

    /** Own share of an income in [yearMonth]: its booking month, or a slice when spread as a back payment. */
    fun incomeImpactForMonth(tx: TransactionEntity, yearMonth: String, repaidCents: Long = 0L): Long {
        if (tx.type != TransactionType.INCOME) return 0L
        val own = effectiveOwnIncomeCents(tx, repaidCents)
        val spread = incomeSpread(tx)
        if (spread != null) return spreadSliceForMonth(own, spread, yearMonth)
        return if (tx.yearMonth == yearMonth) own else 0L
    }

    fun incomeImpactForYear(tx: TransactionEntity, year: Int, repaidCents: Long = 0L): Long {
        if (tx.type != TransactionType.INCOME) return 0L
        val own = effectiveOwnIncomeCents(tx, repaidCents)
        val spread = incomeSpread(tx)
        if (spread != null) return spreadSliceForYear(own, spread, year)
        return if (DateUtils.yearOf(tx.yearMonth) == year) own else 0L
    }

    /**
     * Returns the day-of-month (1..31) of the chronologically latest real (non-auto) booking
     * linked to [fixedItemId], or null if no real linked booking exists.
     */
    fun resolveLatestFixedDayOfMonth(
        fixedItemId: Long,
        transactions: List<TransactionEntity>
    ): Int? {
        return transactions
            .filter {
                !it.isHidden &&
                    it.fixedItemId == fixedItemId &&
                    !it.isAutoGeneratedFixed
            }
            .maxWithOrNull(
                compareBy<TransactionEntity> { it.dateKey }
                    .thenBy { it.createdAt }
                    .thenBy { it.id }
            )
            ?.dayOfMonth
            ?.coerceIn(1, 31)
    }

    /**
     * Sorts categories within each group (Ausgaben / Einnahmen) by transaction usage count descending,
     * preserving previous sortOrder and alphabetical order as tie-breakers, and assigns sequential sortOrder values.
     */
    fun sortCategoriesByUsage(
        categories: List<CategoryEntity>,
        transactions: List<TransactionEntity>
    ): List<CategoryEntity> {
        val usageCounts = transactions
            .filter { !it.isHidden && it.categoryId != null }
            .groupingBy { it.categoryId!! }
            .eachCount()

        val comparator = compareByDescending<CategoryEntity> { usageCounts[it.id] ?: 0 }
            .thenBy { it.sortOrder }
            .thenBy { it.name.lowercase() }

        val expenses = categories
            .filter { !it.isIncome }
            .sortedWith(comparator)
            .mapIndexed { idx, cat -> cat.copy(sortOrder = idx) }
        val incomes = categories
            .filter { it.isIncome }
            .sortedWith(comparator)
            .mapIndexed { idx, cat -> cat.copy(sortOrder = idx) }
        return expenses + incomes
    }

    /**
     * Returns ONLY months that have real transaction data (or active spread slices / refund target months),
     * always ensuring the current month is selectable so the app never has an empty selector.
     */
    fun computeAvailableYearMonths(transactions: List<TransactionEntity>): List<String> {
        val current = DateUtils.currentYearMonth()
        val months = mutableSetOf(current)
        val refundShares = buildRefundShares(transactions)
        for (tx in transactions) {
            if (tx.isHidden) continue
            if (tx.yearMonth.matches(ymRegex)) {
                months.add(tx.yearMonth)
            }
            if (tx.type == TransactionType.REFUND) {
                refundEffectMonths(tx, refundShareOf(tx, refundShares))
                    .filter { it.matches(ymRegex) && (it <= current || it == effectiveRefundYearMonth(tx)) }
                    .forEach { months.add(it) }
            }
            incomeSpread(tx)?.let { spread ->
                spreadMonths(spread).filter { it.matches(ymRegex) && it <= current }.forEach { months.add(it) }
            }
            if (tx.type == TransactionType.EXPENSE && tx.allocationMode != ExpenseAllocationMode.SINGLE_MONTH) {
                val startYm = tx.spreadStartYearMonth.ifBlank { tx.yearMonth }
                val count = if (tx.allocationMode == ExpenseAllocationMode.ANNUAL_SPREAD) 12 else tx.spreadMonthsCount.coerceIn(1, 60)
                for (i in 0 until count) {
                    val ym = DateUtils.addMonths(startYm, i)
                    if (ym <= current) {
                        months.add(ym)
                    }
                }
            }
        }
        return months.sorted()
    }

    /**
     * Whether a Fixposten applies in [yearMonth]: it must be active, already started ([FixedItemEntity.startYearMonth])
     * and – if a parsable contract end ("Laufzeit bis") is set – not yet expired.
     */
    fun isFixedItemActiveInMonth(item: FixedItemEntity, yearMonth: String): Boolean {
        if (!item.isActive) return false
        if (item.startYearMonth.isNotBlank() && yearMonth < item.startYearMonth) return false
        // A contract renews on its own unless it was cancelled: "Laufzeit bis" alone doesn't end it. Other
        // Fixposten (e.g. an instalment loan) end with it.
        val endYm = contractEndYearMonth(item)
        if (endYm != null && yearMonth > endYm && (!item.isContract || item.isCancelled)) return false
        return true
    }

    /** Month after which the Fixposten no longer applies: null for none and for uncancelled contracts (they renew). */
    fun effectiveEndYearMonth(item: FixedItemEntity): String? =
        if (item.isContract && !item.isCancelled) null else contractEndYearMonth(item)

    /** Parsed contract end month of a Fixposten, or null if none / not parsable. */
    fun contractEndYearMonth(item: FixedItemEntity): String? =
        item.contractEndDate.takeIf { it.isNotBlank() }?.let { DateUtils.parseFlexibleYearMonth(it) }

    /**
     * Keys (fixedItemId, yearMonth, type) that are already covered by a REAL booking of a Fixposten –
     * including every month over which a real annual/quarterly/semi-annual booking is spread.
     * Auto-generated placeholders matching such a key are superseded and must not be counted again.
     */
    fun realFixedCoverageKeys(transactions: List<TransactionEntity>): Set<Triple<Long, String, String>> {
        val keys = mutableSetOf<Triple<Long, String, String>>()
        for (tx in transactions) {
            if (tx.isHidden) continue
            val fixedId = tx.fixedItemId ?: continue
            if (tx.isAutoGeneratedFixed) continue
            // A payment spread over other months (e.g. paid in June for September onwards) doesn't cover its own month
            val incomeSpreadRange = incomeSpread(tx)
            if (incomeSpreadRange != null) {
                spreadMonths(incomeSpreadRange).forEach { keys.add(Triple(fixedId, it, TransactionType.INCOME)) }
            } else if (tx.type != TransactionType.EXPENSE || expenseImpactForMonth(tx, tx.yearMonth) > 0L) {
                keys.add(Triple(fixedId, tx.yearMonth, tx.type))
            }
            if (tx.type == TransactionType.EXPENSE && tx.allocationMode != ExpenseAllocationMode.SINGLE_MONTH) {
                val start = tx.spreadStartYearMonth.ifBlank { tx.yearMonth }
                val count = if (tx.allocationMode == ExpenseAllocationMode.ANNUAL_SPREAD) 12 else tx.spreadMonthsCount.coerceIn(1, 60)
                for (i in 0 until count) {
                    keys.add(Triple(fixedId, DateUtils.addMonths(start, i), TransactionType.EXPENSE))
                }
            }
        }
        return keys
    }

    fun isSupersededAutoPlaceholder(
        tx: TransactionEntity,
        coverageKeys: Set<Triple<Long, String, String>>
    ): Boolean {
        val fixedId = tx.fixedItemId ?: return false
        return tx.isAutoGeneratedFixed && Triple(fixedId, tx.yearMonth, tx.type) in coverageKeys
    }

    /**
     * Whether [tx] changes the balance of an account whose real balance was anchored at [anchorDateKey] /
     * [anchorMillis]. Bookings already stored when the balance was taken are part of it. Later ones count,
     * except old bookings imported afterwards (they were already in the bank's balance). A CSV statement balance
     * refers to its last row, so bookings dated after that day count even if they were stored earlier (e.g. a push
     * notification that arrived after the export). A balance from the bank connection is the balance at the moment
     * it was read – the reference date banks send is unreliable (Commerzbank sends an old one with today's amount),
     * and bookings the bank already booked with a future date are part of it.
     * The receiving side of a transfer is judged by its own booking on the receiving account when there is one
     * ([receivingRowsOf]). Without it, it counts only when the sending booking was stored after the anchor: the bank
     * or PayPal already credited money that was known when the balance was read, whatever date the sender booked it on.
     */
    fun countsAfterAnchor(
        tx: TransactionEntity,
        anchorDateKey: Int,
        anchorMillis: Long,
        anchorSource: String,
        isReceivingSide: Boolean = false
    ): Boolean {
        // Fixposten placeholders are judged by their due day, not by when they were stored: one due up to the anchor
        // day is part of the real balance (e.g. salary and rent on the 1st when the balance is typed on the 5th),
        // one due later moves it – even if it was created before the anchor.
        if (tx.isAutoGeneratedFixed) return tx.dateKey > anchorDateKey
        val storedLater = tx.createdAt > anchorMillis
        if (isReceivingSide) return storedLater
        if (anchorSource == BalanceAnchorSource.CSV && tx.dateKey > anchorDateKey) return true
        return storedLater && DateUtils.daysBetweenDateKeys(tx.dateKey, anchorDateKey) <= ANCHOR_LATE_BOOKING_DAYS
    }

    /** Bookings dated up to this many days before the anchor still count when stored later (late bank bookings). */
    const val ANCHOR_LATE_BOOKING_DAYS = 7

    /** Balance-relevant bookings: hidden ones, superseded placeholders, monthly shares and future auto-bookings don't move money. */
    private fun balanceRelevantTransactions(
        transactions: List<TransactionEntity>,
        todayKey: Int
    ): List<TransactionEntity> {
        val visibleTransactions = transactions.filter { !it.isHidden }
        val coverageKeys = realFixedCoverageKeys(visibleTransactions)
        return visibleTransactions.filter { tx ->
            !tx.isProratedFixedShare &&
                !isSupersededAutoPlaceholder(tx, coverageKeys) &&
                !(tx.isAutoGeneratedFixed && tx.dateKey > todayKey)
        }
    }

    /**
     * The stored receiving side ([isTransferCounterpart]) of each sending transfer in [relevant], paired like
     * [OwnTransferMatcher.partnerOf] so that balances and editing use the same pair; each one is used once.
     * Whether the receiving account already contained the money depends on when *that* account learned of it
     * (e.g. its CSV was imported before the sender's), not on when the sending booking was stored.
     */
    private fun receivingRowsOf(relevant: List<TransactionEntity>): Map<TransactionEntity, TransactionEntity> {
        val open = relevant.filter { it.isTransferCounterpart }
            .sortedWith(compareBy<TransactionEntity> { it.dateKey }.thenBy { it.id })
            .toMutableList()
        val result = java.util.IdentityHashMap<TransactionEntity, TransactionEntity>()
        if (open.isEmpty()) return result
        relevant.filter { it.type == TransactionType.TRANSFER && it.transferAccountId != null }
            .sortedWith(compareBy<TransactionEntity> { it.dateKey }.thenBy { it.id })
            .forEach { tx ->
                val partner = OwnTransferMatcher.partnerOf(tx, open) ?: return@forEach
                result[tx] = partner
                open.removeAt(open.indexOfFirst { it === partner })
            }
        return result
    }

    /**
     * Computes the net balance delta (in cents) of all balance-relevant bookings per account up to [todayKey].
     * Auto-generated Fixposten placeholders that are already covered by a real booking are ignored
     * (otherwise e.g. an annual insurance would be deducted once in full AND monthly as placeholder), and so are
     * the monthly shares of non-monthly Fixposten, which the bank never debits. Auto-bookings count from their due day on.
     * For accounts in [anchoredAccounts] with a real balance only the bookings after that balance count ([countsAfterAnchor]).
     */
    fun computeAccountTransactionDeltas(
        transactions: List<TransactionEntity>,
        todayKey: Int = DateUtils.currentDateKey(),
        anchoredAccounts: List<AccountEntity> = emptyList()
    ): Map<Long, Long> {
        val anchors = anchoredAccounts.filter { it.balanceAnchorCents != null }.associateBy { it.id }
        fun counts(tx: TransactionEntity, accountId: Long, receiving: Boolean): Boolean {
            val anchor = anchors[accountId] ?: return true
            return countsAfterAnchor(tx, anchor.balanceAnchorDateKey, anchor.balanceAnchorMillis, anchor.balanceAnchorSource, receiving)
        }
        val deltas = mutableMapOf<Long, Long>()
        fun add(accountId: Long, cents: Long) {
            deltas[accountId] = (deltas[accountId] ?: 0L) + cents
        }
        val relevant = balanceRelevantTransactions(transactions, todayKey)
        val receivingRows = receivingRowsOf(relevant)
        for (tx in relevant) {
            when (tx.type) {
                TransactionType.INCOME, TransactionType.REFUND -> if (counts(tx, tx.accountId, false)) add(tx.accountId, tx.amountCents)
                TransactionType.EXPENSE -> if (counts(tx, tx.accountId, false)) add(tx.accountId, -tx.amountCents)
                TransactionType.TRANSFER -> tx.transferAccountId?.let { target ->
                    if (counts(tx, tx.accountId, false)) add(tx.accountId, -tx.amountCents)
                    val receivingRow = receivingRows[tx]
                    val countsOnTarget = if (receivingRow != null) counts(receivingRow, target, false) else counts(tx, target, true)
                    if (countsOnTarget) add(target, tx.amountCents)
                }
            }
        }
        return deltas
    }

    /**
     * Computes live balance per account: the anchored real balance plus later bookings, or the starting balance
     * plus all bookings for accounts without a real balance.
     */
    fun computeAccountBalances(
        accounts: List<AccountEntity>,
        transactions: List<TransactionEntity>,
        todayKey: Int = DateUtils.currentDateKey()
    ): List<AccountBalanceSummary> {
        val deltas = computeAccountTransactionDeltas(transactions, todayKey, accounts)
        return accounts.map { acc ->
            AccountBalanceSummary(
                account = acc,
                balanceCents = (acc.balanceAnchorCents ?: acc.initialBalanceCents) + (deltas[acc.id] ?: 0L)
            )
        }
    }

    /** Bookings that would be added on top of a real balance taken at the given anchor (number and net sum). */
    data class BookingsSinceAnchor(val count: Int, val sumCents: Long)

    fun bookingsSinceAnchor(
        accountId: Long,
        anchorDateKey: Int,
        anchorMillis: Long,
        anchorSource: String,
        transactions: List<TransactionEntity>,
        todayKey: Int = DateUtils.currentDateKey()
    ): BookingsSinceAnchor {
        var count = 0
        var sum = 0L
        val relevant = balanceRelevantTransactions(transactions, todayKey)
        val receivingRows = receivingRowsOf(relevant)
        for (tx in relevant) {
            val cents = when {
                tx.accountId == accountId && tx.type in setOf(TransactionType.INCOME, TransactionType.REFUND) -> tx.amountCents
                tx.accountId == accountId && tx.type == TransactionType.EXPENSE -> -tx.amountCents
                tx.accountId == accountId && tx.type == TransactionType.TRANSFER && tx.transferAccountId != null -> -tx.amountCents
                tx.type == TransactionType.TRANSFER && tx.transferAccountId == accountId && tx.accountId != accountId -> tx.amountCents
                else -> continue
            }
            val receivingRow = if (tx.accountId != accountId) receivingRows[tx] else null
            val counts = if (receivingRow != null) {
                countsAfterAnchor(receivingRow, anchorDateKey, anchorMillis, anchorSource)
            } else {
                countsAfterAnchor(tx, anchorDateKey, anchorMillis, anchorSource, isReceivingSide = tx.accountId != accountId)
            }
            if (counts) {
                count++
                sum += cents
            }
        }
        return BookingsSinceAnchor(count, sum)
    }

    /**
     * Computes the [AccountEntity.initialBalanceCents] needed so that [accountId]'s live balance
     * equals [targetCurrentBalanceCents] given all balance-relevant bookings up to [todayKey].
     */
    fun initialBalanceForTargetBalance(
        accountId: Long,
        targetCurrentBalanceCents: Long,
        transactions: List<TransactionEntity>,
        todayKey: Int = DateUtils.currentDateKey()
    ): Long {
        val delta = computeAccountTransactionDeltas(transactions, todayKey)[accountId] ?: 0L
        return targetCurrentBalanceCents - delta
    }

    /**
     * Builds lookup maps for fronted IOU shares:
     * - first: total fronted cents per expenseTransactionId (always excluded from own expenses/budgets)
     * - second: total repaid cents per incoming settledByTransactionId (excluded from own income)
     */
    fun buildIouShareMaps(iouShares: List<IouShareEntity>): Pair<Map<Long, Long>, Map<Long, Long>> {
        if (iouShares.isEmpty()) return emptyMap<Long, Long>() to emptyMap()
        val frontedByExp = mutableMapOf<Long, Long>()
        val repaidByInc = mutableMapOf<Long, Long>()
        for (share in iouShares) {
            if (share.amountCents <= 0L) continue
            frontedByExp[share.expenseTransactionId] = (frontedByExp[share.expenseTransactionId] ?: 0L) + share.amountCents
            val incId = share.settledByTransactionId
            if (share.isSettled && incId != null) {
                repaidByInc[incId] = (repaidByInc[incId] ?: 0L) + share.amountCents
            }
        }
        return frontedByExp to repaidByInc
    }

    /**
     * Costs linked to an income ("Versand für Verkauf", [TransactionEntity.costOfIncomeTxId]):
     * - [coveredByExpense]: cents of each cost expense paid out of its income (no longer own spending)
     * - [costByIncome]: cents deducted from each income, which then counts net (also towards its savings goal)
     */
    data class LinkedCostMaps(
        val coveredByExpense: Map<Long, Long>,
        val costByIncome: Map<Long, Long>
    )

    /** Whether [tx] can carry costs: a visible variable income. */
    fun canCarryCosts(tx: TransactionEntity): Boolean =
        !tx.isHidden && tx.type == TransactionType.INCOME && tx.fixedItemId == null

    /** Whether [tx] can be linked as a cost of an income: a visible variable expense. */
    fun canBeIncomeCost(tx: TransactionEntity): Boolean =
        !tx.isHidden && tx.type == TransactionType.EXPENSE && tx.fixedItemId == null

    /**
     * Links every visible variable expense with [TransactionEntity.costOfIncomeTxId] to its visible variable income.
     * The costs fill the income amount in chronological order; what goes beyond it stays normal own spending.
     */
    fun buildLinkedCostMaps(transactions: List<TransactionEntity>): LinkedCostMaps {
        val incomesById = transactions.filter(::canCarryCosts).associateBy { it.id }
        val covered = mutableMapOf<Long, Long>()
        val costs = mutableMapOf<Long, Long>()
        transactions
            .filter { canBeIncomeCost(it) && it.costOfIncomeTxId != null && incomesById.containsKey(it.costOfIncomeTxId) }
            .groupBy { it.costOfIncomeTxId!! }
            .forEach { (incomeId, expenses) ->
                var remaining = incomesById.getValue(incomeId).amountCents.coerceAtLeast(0L)
                expenses.sortedWith(compareBy<TransactionEntity> { it.dateKey }.thenBy { it.id }).forEach { expense ->
                    val part = min(expense.amountCents.coerceAtLeast(0L), remaining)
                    remaining -= part
                    if (part > 0L) {
                        covered[expense.id] = part
                        costs[incomeId] = (costs[incomeId] ?: 0L) + part
                    }
                }
            }
        return LinkedCostMaps(covered, costs)
    }

    /**
     * [buildIouShareMaps] plus the income costs of [transactions]: first = cents per expense that are not own spending
     * (fronted for others or paid out of an income), second = cents per income that are not own income (repaid IOUs or
     * linked costs).
     */
    fun buildExclusionMaps(
        iouShares: List<IouShareEntity>,
        transactions: List<TransactionEntity>
    ): Pair<Map<Long, Long>, Map<Long, Long>> {
        val (frontedByExp, repaidByInc) = buildIouShareMaps(iouShares)
        val costs = buildLinkedCostMaps(transactions)
        if (costs.coveredByExpense.isEmpty()) return frontedByExp to repaidByInc
        val excludedExp = frontedByExp.toMutableMap()
        costs.coveredByExpense.forEach { (id, cents) -> excludedExp[id] = (excludedExp[id] ?: 0L) + cents }
        val excludedInc = repaidByInc.toMutableMap()
        costs.costByIncome.forEach { (id, cents) -> excludedInc[id] = (excludedInc[id] ?: 0L) + cents }
        return excludedExp to excludedInc
    }

    /** What a savings-goal income credits to its goal: its amount minus the costs linked to it. */
    fun netGoalCreditCents(income: TransactionEntity, costByIncome: Map<Long, Long>): Long =
        (income.amountCents - (costByIncome[income.id] ?: 0L)).coerceAtLeast(0L)

    fun effectiveOwnExpenseCents(tx: TransactionEntity, frontedCents: Long = 0L): Long =
        (tx.amountCents - frontedCents.coerceAtLeast(0L)).coerceAtLeast(0L)

    fun effectiveOwnIncomeCents(tx: TransactionEntity, repaidCents: Long = 0L): Long =
        (tx.amountCents - repaidCents.coerceAtLeast(0L)).coerceAtLeast(0L)

    /**
     * Computes how much of an expense transaction belongs to [targetYearMonth],
     * respecting single-month, annual spread (with or without Fixposten), custom variable ranges, and fronted IOUs!
     */
    fun expenseImpactForMonth(tx: TransactionEntity, targetYearMonth: String, frontedCents: Long = 0L): Long {
        if (tx.type != TransactionType.EXPENSE) return 0L
        val ownAmount = effectiveOwnExpenseCents(tx, frontedCents)
        if (ownAmount <= 0L) return 0L
        return when (tx.allocationMode) {
            ExpenseAllocationMode.ANNUAL_SPREAD -> {
                val start = tx.spreadStartYearMonth.ifBlank { tx.yearMonth }
                evenSlice(ownAmount, 12, DateUtils.monthsBetween(start, targetYearMonth))
            }
            ExpenseAllocationMode.CUSTOM_RANGE -> {
                val start = tx.spreadStartYearMonth.ifBlank { tx.yearMonth }
                val count = tx.spreadMonthsCount.coerceIn(1, 60)
                evenSlice(ownAmount, count, DateUtils.monthsBetween(start, targetYearMonth))
            }
            else -> if (tx.yearMonth == targetYearMonth) ownAmount else 0L
        }
    }

    /**
     * Computes how much of an expense transaction belongs to [targetYear]:
     * exact own amount when single-month or when the entire spread lies inside [targetYear],
     * and the sum of monthly slices in [targetYear] when a spread crosses a year boundary.
     */
    fun expenseImpactForYear(tx: TransactionEntity, targetYear: Int, frontedCents: Long = 0L): Long {
        if (tx.type != TransactionType.EXPENSE) return 0L
        val ownAmount = effectiveOwnExpenseCents(tx, frontedCents)
        if (ownAmount <= 0L) return 0L
        return when (tx.allocationMode) {
            ExpenseAllocationMode.ANNUAL_SPREAD, ExpenseAllocationMode.CUSTOM_RANGE -> {
                val start = tx.spreadStartYearMonth.ifBlank { tx.yearMonth }
                val count = if (tx.allocationMode == ExpenseAllocationMode.ANNUAL_SPREAD) {
                    12
                } else {
                    tx.spreadMonthsCount.coerceIn(1, 60)
                }
                val end = DateUtils.addMonths(start, count - 1)
                val startYear = DateUtils.yearOf(start)
                val endYear = DateUtils.yearOf(end)
                if (targetYear < startYear || targetYear > endYear) return 0L
                if (startYear == targetYear && endYear == targetYear) return ownAmount
                var sum = 0L
                for (m in 1..12) {
                    sum += expenseImpactForMonth(tx, DateUtils.formatYearMonthKey(targetYear, m), frontedCents)
                }
                sum
            }
            else -> if (DateUtils.yearOf(tx.yearMonth) == targetYear) ownAmount else 0L
        }
    }

    /** Contribution of a booking to the month: income and refunds positive, expenses (or their share) negative. */
    fun signedImpactForMonth(
        tx: TransactionEntity,
        yearMonth: String,
        frontedCents: Long = 0L,
        repaidCents: Long = 0L,
        refundShare: RefundShare? = null
    ): Long = when (tx.type) {
        TransactionType.EXPENSE -> -expenseImpactForMonth(tx, yearMonth, frontedCents)
        TransactionType.REFUND -> {
            val share = refundShare ?: RefundShare(tx.amountCents.coerceAtLeast(0L), 0L, null)
            refundImpactForMonth(tx, yearMonth, share) + refundExcessForMonth(tx, yearMonth, share)
        }
        TransactionType.INCOME -> incomeImpactForMonth(tx, yearMonth, repaidCents)
        else -> 0L
    }

    fun isAssignedToSavingsGoal(tx: TransactionEntity): Boolean =
        tx.type == TransactionType.INCOME &&
            (tx.savingsGoalId != null || tx.incomeAllocationScope == IncomeAllocationScope.SAVINGS_GOAL)

    /**
     * Whether the reallocation (Umlegung) [alloc] raises [budget] in [yearMonth]: an annual budget for the whole
     * year, a monthly one only in its target month. The annual pool gives the money only once, so an allocation
     * without target month (annual budget switched to monthly, old backups) counts once as well: in the month it
     * was made, or January when that lies in another year.
     */
    fun allocationAppliesTo(alloc: BudgetAllocationEntity, budget: BudgetEntity, yearMonth: String): Boolean {
        if (alloc.budgetId != budget.id || alloc.year != DateUtils.yearOf(yearMonth)) return false
        if (budget.period == BudgetPeriod.ANNUAL) return true
        val target = alloc.targetYearMonth.ifBlank {
            DateUtils.yearMonthOfMillis(alloc.createdAt).takeIf { DateUtils.yearOf(it) == alloc.year }
                ?: DateUtils.formatYearMonthKey(alloc.year, 1)
        }
        return target == yearMonth
    }

    /**
     * Computes progress per budget for [selectedYearMonth] (or the full year for annual budgets).
     * Fixed costs (`fixedItemId != null`, including monthly, quarterly, semi-annual, and annual Fixposten)
     * are already tracked separately under Fixkosten and do not count against budgets – matching the
     * monthly breakdown in the Overview.
     */
    fun computeBudgetProgressList(
        budgets: List<BudgetEntity>,
        categories: List<CategoryEntity>,
        transactions: List<TransactionEntity>,
        allocations: List<BudgetAllocationEntity>,
        selectedYearMonth: String,
        iouShares: List<IouShareEntity> = emptyList()
    ): List<BudgetProgress> {
        val visibleTransactions = transactions.filter { !it.isHidden }
        val (frontedByExp, repaidByInc) = buildExclusionMaps(iouShares, visibleTransactions)
        val refundShares = buildRefundShares(visibleTransactions)
        val catMap = categories.associateBy { it.id }
        val selectedYear = DateUtils.yearOf(selectedYearMonth)

        return budgets.map { budget ->
            val extraAllocated = allocations
                .filter { allocationAppliesTo(it, budget, selectedYearMonth) }
                .sumOf { it.amountCents }

            var spent = 0L
            var refunded = 0L

            for (tx in visibleTransactions) {
                if (tx.categoryId != budget.categoryId) continue
                if (tx.fixedItemId != null) continue

                if (budget.period == BudgetPeriod.MONTHLY) {
                    if (tx.type == TransactionType.EXPENSE) {
                        spent += expenseImpactForMonth(tx, selectedYearMonth, frontedByExp[tx.id] ?: 0L)
                    } else if (tx.type == TransactionType.REFUND) {
                        refunded += refundImpactForMonth(tx, selectedYearMonth, refundShareOf(tx, refundShares))
                    } else if (tx.type == TransactionType.INCOME && !isAssignedToSavingsGoal(tx) &&
                        tx.incomeAllocationScope != IncomeAllocationScope.ANNUAL
                    ) {
                        // Income assigned to the annual budget goes to the annual pool, not into this month's budget
                        refunded += incomeImpactForMonth(tx, selectedYearMonth, repaidByInc[tx.id] ?: 0L)
                    }
                } else {
                    // Annual budget aggregates the full selected year (including cross-year spread slices)
                    if (tx.type == TransactionType.EXPENSE) {
                        spent += expenseImpactForYear(tx, selectedYear, frontedByExp[tx.id] ?: 0L)
                    } else if (tx.type == TransactionType.REFUND) {
                        refunded += refundImpactForYear(tx, selectedYear, refundShareOf(tx, refundShares))
                    } else if (tx.type == TransactionType.INCOME && !isAssignedToSavingsGoal(tx)) {
                        refunded += incomeImpactForYear(tx, selectedYear, repaidByInc[tx.id] ?: 0L)
                    }
                }
            }

            BudgetProgress(
                budget = budget,
                category = catMap[budget.categoryId],
                baseLimitCents = budget.limitCents,
                extraAllocatedCents = extraAllocated,
                effectiveLimitCents = budget.limitCents + extraAllocated,
                spentCents = spent,
                refundedCents = refunded
            )
        }.sortedWith(
            compareBy<BudgetProgress> { it.category?.sortOrder ?: Int.MAX_VALUE }
                .thenBy { it.budget.name.lowercase() }
        )
    }

    fun computeOverdrawnTotalCents(budgetProgressList: List<BudgetProgress>): Long {
        return budgetProgressList.sumOf { it.overdrawnCents }
    }

    private data class CategoryPeriodNet(
        val categoryId: Long?,
        val grossExpenseCents: Long,
        val refundCents: Long,
        val variableIncomeCents: Long
    ) {
        val offsetByRefundCents: Long get() = min(grossExpenseCents, refundCents)
        val remainingExpAfterRefundCents: Long get() = grossExpenseCents - offsetByRefundCents
        val excessRefundCents: Long get() = refundCents - offsetByRefundCents
        val offsetByIncomeCents: Long
            get() = if (categoryId == null) 0L else min(remainingExpAfterRefundCents, variableIncomeCents)
        val netExpenseCents: Long get() = remainingExpAfterRefundCents - offsetByIncomeCents
        val netIncomeCents: Long get() = variableIncomeCents - offsetByIncomeCents
    }

    /**
     * Categories whose variable bookings belong to the annual pool rather than the monthly budget
     * (either marked as ANNUAL on the category itself or linked to an ANNUAL budget without a MONTHLY budget).
     */
    private fun annualScopedCategoryIds(
        categories: List<CategoryEntity>,
        budgets: List<BudgetEntity> = emptyList()
    ): Set<Long> {
        val monthlyBudgetCatIds = budgets
            .filter { it.period == BudgetPeriod.MONTHLY }
            .map { it.categoryId }
            .toSet()
        val fromCategories = categories
            .filter { it.budgetPeriod == BudgetPeriod.ANNUAL }
            .map { it.id }
            .toSet()
        val fromAnnualBudgets = budgets
            .filter { it.period == BudgetPeriod.ANNUAL }
            .map { it.categoryId }
            .toSet()
        return (fromCategories + fromAnnualBudgets) - monthlyBudgetCatIds
    }

    /**
     * Computes net income and net expense per category for all MONTHLY-scoped variable (non-fixed)
     * transactions in [yearMonth]. Opposite bookings sharing the same category automatically offset
     * each other (e.g. +50 EUR sale and -5.49 EUR shipping -> +44.51 EUR net income, 0 EUR expense)
     * without double counting.
     */
    private fun computeMonthlyVariableCategoryNets(
        yearMonth: String,
        transactions: List<TransactionEntity>,
        categories: List<CategoryEntity>,
        budgets: List<BudgetEntity>,
        iouShares: List<IouShareEntity> = emptyList()
    ): Map<Long?, CategoryPeriodNet> {
        val annualCatIds = annualScopedCategoryIds(categories, budgets)
        val (frontedByExp, repaidByInc) = buildExclusionMaps(iouShares, transactions)
        val expByCat = mutableMapOf<Long?, Long>()
        val refByCat = mutableMapOf<Long?, Long>()
        val incByCat = mutableMapOf<Long?, Long>()
        val keys = mutableSetOf<Long?>()
        val refundShares = buildRefundShares(transactions)

        for (tx in transactions) {
            if (tx.isHidden) continue
            if (tx.fixedItemId != null) continue
            val catId = tx.categoryId
            if (tx.type == TransactionType.REFUND) {
                // What was refunded beyond the linked expense is plain variable income of the month –
                // kept without category so it isn't netted against the category's expenses again
                val excess = refundExcessForMonth(tx, yearMonth, refundShareOf(tx, refundShares))
                if (excess > 0L) {
                    keys.add(null)
                    incByCat[null] = (incByCat[null] ?: 0L) + excess
                }
            }
            if (catId != null && catId in annualCatIds) continue

            when (tx.type) {
                TransactionType.EXPENSE -> {
                    val impact = expenseImpactForMonth(tx, yearMonth, frontedByExp[tx.id] ?: 0L)
                    if (impact > 0L) {
                        keys.add(catId)
                        expByCat[catId] = (expByCat[catId] ?: 0L) + impact
                    }
                }
                TransactionType.REFUND -> {
                    val impact = refundImpactForMonth(tx, yearMonth, refundShareOf(tx, refundShares))
                    if (impact > 0L) {
                        keys.add(catId)
                        refByCat[catId] = (refByCat[catId] ?: 0L) + impact
                    }
                }
                TransactionType.INCOME -> {
                    val ownInc = incomeImpactForMonth(tx, yearMonth, repaidByInc[tx.id] ?: 0L)
                    if (tx.incomeAllocationScope != IncomeAllocationScope.ANNUAL &&
                        !isAssignedToSavingsGoal(tx) &&
                        ownInc > 0L
                    ) {
                        keys.add(catId)
                        incByCat[catId] = (incByCat[catId] ?: 0L) + ownInc
                    }
                }
            }
        }

        return keys.associateWith { catId ->
            CategoryPeriodNet(
                categoryId = catId,
                grossExpenseCents = expByCat[catId] ?: 0L,
                refundCents = refByCat[catId] ?: 0L,
                variableIncomeCents = incByCat[catId] ?: 0L
            )
        }
    }

    /**
     * Fixposten whose auto-booking the user removed in [yearMonth]: nothing is due in that month, so the planned value
     * must not be counted either. Only works with the hidden bookings included in [transactions].
     */
    private fun dismissedFixedIds(yearMonth: String, type: String, transactions: List<TransactionEntity>): Set<Long> =
        transactions
            .filter { it.isHidden && it.isAutoGeneratedFixed && it.yearMonth == yearMonth && it.type == type }
            .mapNotNull { it.fixedItemId }
            .toSet()

    /**
     * Computes monthly fixed income per Fixposten: if a real booking (or edited auto-booking) is linked
     * to a fixed income in [yearMonth], its actual amount replaces the planned monthly equivalent
     * (whether lower OR higher). Unbooked fixed incomes use their planned value unless dismissed.
     */
    fun computeMonthlyFixedIncomeCents(
        yearMonth: String,
        fixedItems: List<FixedItemEntity>,
        transactions: List<TransactionEntity>
    ): Long {
        val activeFixedIncomes = fixedItems.filter { it.type == FixedItemType.INCOME && isFixedItemActiveInMonth(it, yearMonth) }
        val activeIds = activeFixedIncomes.map { it.id }.toSet()

        val linkedIncomes = transactions.filter {
            !it.isHidden && it.type == TransactionType.INCOME && it.fixedItemId != null
        }
        val linkedByFixedId = linkedIncomes.groupBy { it.fixedItemId!! }
        val dismissedIds = dismissedFixedIds(yearMonth, TransactionType.INCOME, transactions)

        var resolvedFixedIncome = 0L
        for (fixed in activeFixedIncomes) {
            val monthsCovered = BillingInterval.monthsCovered(fixed.interval)
            val (autoTxs, realTxs) = linkedByFixedId[fixed.id].orEmpty().partition { it.isAutoGeneratedFixed }
            // A back payment spread over several months is the real payment of each of those months
            val (spreadTxs, regularTxs) = realTxs.partition { incomeSpread(it) != null }
            val spreadInMonth = spreadTxs.sumOf { incomeImpactForMonth(it, yearMonth) }
            val hasSpreadInMonth = spreadTxs.any { tx -> incomeSpread(tx)?.let { yearMonth in spreadMonths(it) } == true }
            val coveringTxs = regularTxs.filter { DateUtils.monthsBetween(it.yearMonth, yearMonth) in 0 until monthsCovered }
            val autoInMonth = autoTxs.filter { it.yearMonth == yearMonth }
            resolvedFixedIncome += when {
                coveringTxs.isNotEmpty() || hasSpreadInMonth ->
                    coveringTxs.sumOf { BillingInterval.monthlyEquivalent(it.amountCents, fixed.interval) } + spreadInMonth
                autoInMonth.isNotEmpty() -> autoInMonth.sumOf { it.amountCents }
                fixed.id in dismissedIds -> 0L
                else -> fixed.monthlyEquivalentCents()
            }
        }
        val orphanRealLinkedIncome = linkedIncomes
            .filter { !it.isAutoGeneratedFixed && it.fixedItemId !in activeIds }
            .sumOf { incomeImpactForMonth(it, yearMonth) }

        return resolvedFixedIncome + orphanRealLinkedIncome
    }

    /**
     * Computes total monthly income (fixed income + netted variable monthly income).
     */
    fun computeMonthlyIncomeCents(
        yearMonth: String,
        fixedItems: List<FixedItemEntity>,
        transactions: List<TransactionEntity>,
        categories: List<CategoryEntity> = emptyList(),
        budgets: List<BudgetEntity> = emptyList(),
        iouShares: List<IouShareEntity> = emptyList()
    ): Long {
        val fixedIncome = computeMonthlyFixedIncomeCents(yearMonth, fixedItems, transactions)
        val monthlyNets = computeMonthlyVariableCategoryNets(yearMonth, transactions, categories, budgets, iouShares)
        val variableMonthlyIncome = monthlyNets.values.sumOf { it.netIncomeCents }
        return fixedIncome + variableMonthlyIncome
    }

    /**
     * Computes monthly fixed expenses per Fixposten: if a real booking (or edited auto-booking)
     * linked to a fixed expense affects [yearMonth], its actual impact overrides the planned
     * monthly equivalent (whether lower OR higher). Unbooked fixed expenses keep their planned value,
     * unless the user removed the auto-booking of that month.
     */
    fun computeMonthlyFixedExpensesCents(
        yearMonth: String,
        fixedItems: List<FixedItemEntity>,
        transactions: List<TransactionEntity>
    ): Long = computeMonthlyFixedExpensesByCategory(yearMonth, fixedItems, transactions).values.sum()

    /** Same amounts per category: booked costs by the category of the booking, unbooked ones by the Fixposten. */
    private fun computeMonthlyFixedExpensesByCategory(
        yearMonth: String,
        fixedItems: List<FixedItemEntity>,
        transactions: List<TransactionEntity>
    ): Map<Long?, Long> {
        val activeFixedExpenses = fixedItems.filter { it.type == FixedItemType.EXPENSE && isFixedItemActiveInMonth(it, yearMonth) }
        val activeIds = activeFixedExpenses.map { it.id }.toSet()

        val linkedExpensesWithImpact = transactions
            .filter { !it.isHidden && it.type == TransactionType.EXPENSE && it.fixedItemId != null }
            .mapNotNull { tx ->
                val impact = expenseImpactForMonth(tx, yearMonth)
                if (impact > 0L) tx to impact else null
            }
        val linkedByFixedId = linkedExpensesWithImpact.groupBy { it.first.fixedItemId!! }
        val dismissedIds = dismissedFixedIds(yearMonth, TransactionType.EXPENSE, transactions)

        val byCategory = mutableMapOf<Long?, Long>()
        fun add(categoryId: Long?, cents: Long) {
            byCategory[categoryId] = (byCategory[categoryId] ?: 0L) + cents
        }
        for (fixed in activeFixedExpenses) {
            val pairs = linkedByFixedId[fixed.id].orEmpty()
            val realPairs = pairs.filter { !it.first.isAutoGeneratedFixed }
            val booked = realPairs.ifEmpty { pairs }
            if (booked.isNotEmpty()) {
                booked.forEach { (tx, impact) -> add(tx.categoryId, impact) }
            } else if (fixed.id !in dismissedIds) {
                add(fixed.categoryId, fixed.monthlyEquivalentCents())
            }
        }
        // Real bookings of Fixposten that are no longer (or not yet) active
        linkedExpensesWithImpact
            .filter { !it.first.isAutoGeneratedFixed && it.first.fixedItemId !in activeIds }
            .forEach { (tx, impact) -> add(tx.categoryId, impact) }

        return byCategory
    }

    /**
     * Computes "Freies Geld dieses Jahr" and its transparent annual breakdown:
     * = Sum of monthly surpluses in the selected year (Monthly Income - Fixed - Monthly Variable Expenses + Monthly Refunds - Saved Amount)
     * + net variable incomes allocated to ANNUAL scope or an ANNUAL category (e.g. Zinsen, Verkäufe (Jahr))
     * - net expenses in ANNUAL categories (e.g. Urlaub) across the selected year
     * - partial allocations already transferred onto specific budgets!
     * Saved amounts (MonthlySavingsEntity) are deliberately PROTECTED and NOT part of free annual money.
     */
    fun computeAnnualPoolBreakdown(
        year: Int,
        fixedItems: List<FixedItemEntity>,
        transactions: List<TransactionEntity>,
        monthlySavings: List<MonthlySavingsEntity>,
        allocations: List<BudgetAllocationEntity>,
        categories: List<CategoryEntity> = emptyList(),
        budgets: List<BudgetEntity> = emptyList(),
        currentYearMonth: String = DateUtils.currentYearMonth(),
        iouShares: List<IouShareEntity> = emptyList()
    ): AnnualPoolBreakdown {
        val visibleTransactions = transactions.filter { !it.isHidden }
        val (frontedByExp, repaidByInc) = buildExclusionMaps(iouShares, transactions)
        val refundShares = buildRefundShares(visibleTransactions)
        val annualCatIds = annualScopedCategoryIds(categories, budgets)
        val monthlyBudgetCatIds = budgets
            .filter { it.period == BudgetPeriod.MONTHLY }
            .map { it.categoryId }
            .toSet()
        val annualBudgetedCatIds = budgets
            .filter { it.period == BudgetPeriod.ANNUAL }
            .map { it.categoryId }
            .toSet()

        val savingsByMonth = monthlySavings.associateBy { it.yearMonth }
        val currentYear = DateUtils.yearOf(currentYearMonth)
        // Completed past years accrue all active months in that year; the current year accrues only up to currentYearMonth
        // so future-dated bookings don't prematurely pull next month's planned salary surplus into today's free pool.
        val maxAccrualYm: String? = when {
            year < currentYear -> "$year-12"
            year == currentYear -> currentYearMonth
            else -> null
        }
        val activeMonthsInYear = mutableSetOf<String>()
        if (maxAccrualYm != null) {
            fun addIfEligible(ym: String) {
                if (ym.matches(ymRegex) && DateUtils.yearOf(ym) == year && ym <= maxAccrualYm) {
                    activeMonthsInYear.add(ym)
                }
            }
            for (tx in visibleTransactions) {
                addIfEligible(tx.yearMonth)
                if (tx.type == TransactionType.REFUND) {
                    refundEffectMonths(tx, refundShareOf(tx, refundShares)).forEach(::addIfEligible)
                }
                incomeSpread(tx)?.let { spread -> spreadMonths(spread).forEach(::addIfEligible) }
                if (tx.type == TransactionType.EXPENSE &&
                    tx.allocationMode != ExpenseAllocationMode.SINGLE_MONTH &&
                    (tx.categoryId == null || tx.categoryId !in annualCatIds)
                ) {
                    val startYm = tx.spreadStartYearMonth.ifBlank { tx.yearMonth }
                    val count = if (tx.allocationMode == ExpenseAllocationMode.ANNUAL_SPREAD) {
                        12
                    } else {
                        tx.spreadMonthsCount.coerceIn(1, 60)
                    }
                    for (i in 0 until count) {
                        addIfEligible(DateUtils.addMonths(startYm, i))
                    }
                }
            }
            for (saving in monthlySavings) {
                if (saving.savedCents > 0L) {
                    addIfEligible(saving.yearMonth)
                }
            }
            if (year == currentYear) {
                activeMonthsInYear.add(currentYearMonth)
            }
        }

        var accumulatedSurplus = 0L
        var negativeBudgetCredits = 0L
        for (ym in activeMonthsInYear) {
            val income = computeMonthlyIncomeCents(ym, fixedItems, transactions, categories, budgets, iouShares)
            val fixedExp = computeMonthlyFixedExpensesCents(ym, fixedItems, transactions)
            val monthlyNets = computeMonthlyVariableCategoryNets(ym, visibleTransactions, categories, budgets, iouShares)
            val varNetExp = monthlyNets.values.sumOf { it.netExpenseCents }
            val excessRefunds = monthlyNets.values.sumOf { it.excessRefundCents }
            val saved = savingsByMonth[ym]?.savedCents ?: 0L

            if (ym < currentYearMonth && monthlyBudgetCatIds.isNotEmpty()) {
                // Completed month: any monthly budget that ended negative (refunds/credits > expenses)
                // transfers its credit directly into the yearly budget pool without double-counting.
                val budgetedNets = monthlyNets.filterKeys { it != null && it in monthlyBudgetCatIds }.values
                val budgetExcessRefunds = budgetedNets.sumOf { it.excessRefundCents }
                val budgetExcessIncome = budgetedNets.sumOf { it.netIncomeCents }
                val monthBudgetCredit = budgetExcessRefunds + budgetExcessIncome
                negativeBudgetCredits += monthBudgetCredit

                val regularIncome = (income - budgetExcessIncome).coerceAtLeast(0L)
                val unbudgetedExcessRefunds = excessRefunds - budgetExcessRefunds
                val monthNet = regularIncome - fixedExp - varNetExp + unbudgetedExcessRefunds
                accumulatedSurplus += monthNet - saved
            } else {
                val monthNet = income - fixedExp - varNetExp + excessRefunds
                accumulatedSurplus += monthNet - saved
            }
        }
        // A month in the red and saving more than was left over both use up money of the pool; the pool itself
        // never goes below zero
        accumulatedSurplus = accumulatedSurplus.coerceAtLeast(0L)

        // Per-category net offsetting across all ANNUAL-scoped categories in this year
        val annualExpByCat = mutableMapOf<Long, Long>()
        val annualRefByCat = mutableMapOf<Long, Long>()
        val annualIncByCat = mutableMapOf<Long, Long>()
        val annualActiveCats = mutableSetOf<Long>()
        var adHocAnnualIncome = 0L

        for (tx in visibleTransactions) {
            if (tx.fixedItemId != null) continue
            val catId = tx.categoryId
            if (catId != null && catId in annualCatIds) {
                when (tx.type) {
                    TransactionType.EXPENSE -> {
                        val impact = expenseImpactForYear(tx, year, frontedByExp[tx.id] ?: 0L)
                        if (impact > 0L) {
                            annualActiveCats.add(catId)
                            annualExpByCat[catId] = (annualExpByCat[catId] ?: 0L) + impact
                        }
                    }
                    TransactionType.REFUND -> {
                        val impact = refundImpactForYear(tx, year, refundShareOf(tx, refundShares))
                        if (impact > 0L) {
                            annualActiveCats.add(catId)
                            annualRefByCat[catId] = (annualRefByCat[catId] ?: 0L) + impact
                        }
                    }
                    TransactionType.INCOME -> {
                        val ownInc = incomeImpactForYear(tx, year, repaidByInc[tx.id] ?: 0L)
                        if (!isAssignedToSavingsGoal(tx) && ownInc > 0L) {
                            annualActiveCats.add(catId)
                            annualIncByCat[catId] = (annualIncByCat[catId] ?: 0L) + ownInc
                        }
                    }
                }
            } else if (tx.type == TransactionType.INCOME &&
                !isAssignedToSavingsGoal(tx) &&
                tx.incomeAllocationScope == IncomeAllocationScope.ANNUAL
            ) {
                adHocAnnualIncome += incomeImpactForYear(tx, year, repaidByInc[tx.id] ?: 0L)
            }
        }

        val annualCatNets = annualActiveCats.associateWith { catId ->
            CategoryPeriodNet(
                categoryId = catId,
                grossExpenseCents = annualExpByCat[catId] ?: 0L,
                refundCents = annualRefByCat[catId] ?: 0L,
                variableIncomeCents = annualIncByCat[catId] ?: 0L
            )
        }

        val annualScopedVariableIncome = annualCatNets.values.sumOf { it.netIncomeCents } + adHocAnnualIncome
        val netAnnualCategoryExpenses = (
            annualCatNets.values.sumOf { it.netExpenseCents } -
                annualCatNets.values.sumOf { it.excessRefundCents }
            ).coerceAtLeast(0L)

        val unbudgetedAnnualNets = annualCatNets.filterKeys { it !in annualBudgetedCatIds }.values
        val netUnbudgetedAnnual = (
            unbudgetedAnnualNets.sumOf { it.netExpenseCents } -
                unbudgetedAnnualNets.sumOf { it.excessRefundCents }
            ).coerceAtLeast(0L)

        val transferredToBudgets = allocations
            .filter { it.year == year }
            .sumOf { it.amountCents }

        val freeYearMoney = (
            accumulatedSurplus +
                negativeBudgetCredits +
                annualScopedVariableIncome -
                netAnnualCategoryExpenses -
                transferredToBudgets
            ).coerceAtLeast(0L)

        return AnnualPoolBreakdown(
            freeYearMoneyCents = freeYearMoney,
            annualScopedIncomeCents = annualScopedVariableIncome,
            annualCategoryExpensesCents = netAnnualCategoryExpenses,
            unbudgetedAnnualExpensesCents = netUnbudgetedAnnual,
            negativeBudgetCreditsCents = negativeBudgetCredits
        )
    }

    fun computeFreeYearMoneyCents(
        year: Int,
        fixedItems: List<FixedItemEntity>,
        transactions: List<TransactionEntity>,
        monthlySavings: List<MonthlySavingsEntity>,
        allocations: List<BudgetAllocationEntity>,
        categories: List<CategoryEntity> = emptyList(),
        budgets: List<BudgetEntity> = emptyList(),
        currentYearMonth: String = DateUtils.currentYearMonth(),
        iouShares: List<IouShareEntity> = emptyList()
    ): Long {
        return computeAnnualPoolBreakdown(
            year = year,
            fixedItems = fixedItems,
            transactions = transactions,
            monthlySavings = monthlySavings,
            allocations = allocations,
            categories = categories,
            budgets = budgets,
            currentYearMonth = currentYearMonth,
            iouShares = iouShares
        ).freeYearMoneyCents
    }

    fun computeTotalSavedInYearCents(
        year: Int,
        monthlySavings: List<MonthlySavingsEntity>,
        transactions: List<TransactionEntity> = emptyList()
    ): Long {
        val fromMonthly = monthlySavings
            .filter { DateUtils.yearOf(it.yearMonth) == year }
            .sumOf { it.savedCents }
        val costByIncome = buildLinkedCostMaps(transactions).costByIncome
        val fromGoalIncomes = transactions
            .filter {
                !it.isHidden &&
                    isAssignedToSavingsGoal(it) &&
                    DateUtils.yearOf(it.yearMonth) == year &&
                    it.amountCents > 0L
            }
            .sumOf { netGoalCreditCents(it, costByIncome) }
        return fromMonthly + fromGoalIncomes
    }

    fun computePlannedFreeMoneySummary(
        selectedYearMonth: String,
        fixedItems: List<FixedItemEntity>,
        overview: OverviewSummary,
        budgets: List<BudgetEntity> = emptyList(),
        allocations: List<BudgetAllocationEntity> = emptyList()
    ): PlannedFreeMoneySummary {
        val plannedIncome = fixedItems
            .filter { it.type == FixedItemType.INCOME && isFixedItemActiveInMonth(it, selectedYearMonth) }
            .sumOf { it.monthlyEquivalentCents() }
        val plannedFixed = fixedItems
            .filter { it.type == FixedItemType.EXPENSE && isFixedItemActiveInMonth(it, selectedYearMonth) }
            .sumOf { it.monthlyEquivalentCents() }
        val monthlyBudgets = budgets.filter { it.period == BudgetPeriod.MONTHLY }
        val plannedMonthlyBudgets = monthlyBudgets.sumOf { it.limitCents }
        val extraAllocatedMonthly = allocations
            .filter { alloc -> monthlyBudgets.any { allocationAppliesTo(alloc, it, selectedYearMonth) } }
            .sumOf { it.amountCents }
        return PlannedFreeMoneySummary(
            plannedFixedIncomeCents = plannedIncome,
            plannedFixedExpensesCents = plannedFixed,
            plannedMonthlyBudgetsCents = plannedMonthlyBudgets,
            extraAllocatedMonthlyCents = extraAllocatedMonthly,
            budgetSpentCents = overview.budgetSpentCents,
            unbudgetedSpentCents = overview.unbudgetedVariableExpensesCents,
            excessRefundCents = overview.unbudgetedExcessRefundCents
        )
    }

    fun computeOverviewSummary(
        selectedYearMonth: String,
        financialMonthStartDay: Int,
        fixedItems: List<FixedItemEntity>,
        budgets: List<BudgetEntity>,
        categories: List<CategoryEntity>,
        transactions: List<TransactionEntity>,
        allocations: List<BudgetAllocationEntity>,
        todayDateKey: Int = DateUtils.currentDateKey(),
        iouShares: List<IouShareEntity> = emptyList()
    ): OverviewSummary {
        val remainingDays = DateUtils.remainingDaysInFinancialMonth(
            selectedYearMonth,
            financialMonthStartDay,
            todayDateKey
        )
        val (frontedByExp, repaidByInc) = buildExclusionMaps(iouShares, transactions)
        val totalIncome = computeMonthlyIncomeCents(selectedYearMonth, fixedItems, transactions, categories, budgets, iouShares)
        val fixedExp = computeMonthlyFixedExpensesCents(selectedYearMonth, fixedItems, transactions)

        val monthlyProgress = computeBudgetProgressList(
            budgets = budgets.filter { it.period == BudgetPeriod.MONTHLY },
            categories = categories,
            transactions = transactions,
            allocations = allocations,
            selectedYearMonth = selectedYearMonth,
            iouShares = iouShares
        )
        val budgetedCategoryIds = monthlyProgress.map { it.budget.categoryId }.toSet()
        val annualCatIds = annualScopedCategoryIds(categories, budgets)

        // Budgets only count variable bookings (Fixposten are already part of fixedExp)
        val budgetSpent = monthlyProgress.sumOf { it.netSpentCents }

        val monthlyNets = computeMonthlyVariableCategoryNets(selectedYearMonth, transactions, categories, budgets, iouShares)
        val unbudgetedNets = monthlyNets.filterKeys { it == null || it !in budgetedCategoryIds }.values
        val unbudgetedCategoryIds = unbudgetedNets
            .filter { it.netExpenseCents > 0L || it.excessRefundCents > 0L }
            .map { it.categoryId }
            .toSet()
        val signedNetUnbudgeted = unbudgetedNets.sumOf { it.netExpenseCents } -
            unbudgetedNets.sumOf { it.excessRefundCents }
        val netUnbudgeted = signedNetUnbudgeted.coerceAtLeast(0L)
        val budgetedExcessRefunds = monthlyNets
            .filterKeys { it != null && it in budgetedCategoryIds }
            .values
            .sumOf { it.excessRefundCents }
        val netMonthlyExcessRefunds = (-signedNetUnbudgeted).coerceAtLeast(0L) + budgetedExcessRefunds

        // Net annual-category expenses occurring in the selected month (informational badge only)
        val annualMonthExpByCat = mutableMapOf<Long, Long>()
        val annualMonthRefByCat = mutableMapOf<Long, Long>()
        val annualMonthIncByCat = mutableMapOf<Long, Long>()
        val annualMonthCats = mutableSetOf<Long>()
        val refundShares = buildRefundShares(transactions)
        for (tx in transactions) {
            if (tx.isHidden) continue
            if (tx.fixedItemId != null) continue
            val catId = tx.categoryId ?: continue
            if (catId !in annualCatIds) continue
            when (tx.type) {
                TransactionType.EXPENSE -> {
                    val impact = expenseImpactForMonth(tx, selectedYearMonth, frontedByExp[tx.id] ?: 0L)
                    if (impact > 0L) {
                        annualMonthCats.add(catId)
                        annualMonthExpByCat[catId] = (annualMonthExpByCat[catId] ?: 0L) + impact
                    }
                }
                TransactionType.REFUND -> {
                    val impact = refundImpactForMonth(tx, selectedYearMonth, refundShareOf(tx, refundShares))
                    if (impact > 0L) {
                        annualMonthCats.add(catId)
                        annualMonthRefByCat[catId] = (annualMonthRefByCat[catId] ?: 0L) + impact
                    }
                }
                TransactionType.INCOME -> {
                    val ownInc = incomeImpactForMonth(tx, selectedYearMonth, repaidByInc[tx.id] ?: 0L)
                    if (!isAssignedToSavingsGoal(tx) && ownInc > 0L) {
                        annualMonthCats.add(catId)
                        annualMonthIncByCat[catId] = (annualMonthIncByCat[catId] ?: 0L) + ownInc
                    }
                }
            }
        }
        val annualMonthNets = annualMonthCats.map { catId ->
            CategoryPeriodNet(
                categoryId = catId,
                grossExpenseCents = annualMonthExpByCat[catId] ?: 0L,
                refundCents = annualMonthRefByCat[catId] ?: 0L,
                variableIncomeCents = annualMonthIncByCat[catId] ?: 0L
            )
        }
        val netAnnualInMonth = (
            annualMonthNets.sumOf { it.netExpenseCents } -
                annualMonthNets.sumOf { it.excessRefundCents }
            ).coerceAtLeast(0L)

        val available = totalIncome - fixedExp - budgetSpent - signedNetUnbudgeted + budgetedExcessRefunds

        val segments = mutableListOf<BarSegment>()
        if (fixedExp > 0L) {
            segments.add(
                BarSegment(
                    id = "fixed",
                    label = "Fixkosten",
                    amountCents = fixedExp,
                    colorHex = "#857AF5",
                    targetTab = 2
                )
            )
        }
        // Only money that is really spent; the unspent rest of a budget is still part of "Frei".
        // The first budgets are shown individually, all further ones together with
        // the unbudgeted spending as "Weitere Ausgaben".
        val spentBudgets = monthlyProgress.filter { it.netSpentCents > 0L }
        spentBudgets.take(MAX_INDIVIDUAL_BUDGET_SEGMENTS).forEach { bp ->
            segments.add(
                BarSegment(
                    id = "budget_${bp.budget.id}",
                    label = bp.budget.name,
                    amountCents = bp.netSpentCents,
                    colorHex = bp.budget.colorHex,
                    targetTab = 3,
                    targetBudgetId = bp.budget.id,
                    categoryIds = setOf(bp.budget.categoryId)
                )
            )
        }
        val restBudgets = spentBudgets.drop(MAX_INDIVIDUAL_BUDGET_SEGMENTS)
        val otherExpenses = restBudgets.sumOf { it.netSpentCents } + netUnbudgeted
        if (otherExpenses > 0L) {
            val restCategoryIds = restBudgets.map { it.budget.categoryId }.toSet()
            segments.add(
                BarSegment(
                    id = "other",
                    label = "Weitere Ausgaben",
                    amountCents = otherExpenses,
                    colorHex = "#F59E0B",
                    targetTab = 3,
                    categoryIds = if (netUnbudgeted > 0L) restCategoryIds + unbudgetedCategoryIds else restCategoryIds
                )
            )
        }
        if (available > 0L) {
            segments.add(
                BarSegment(
                    id = "free",
                    label = "Frei",
                    amountCents = available,
                    colorHex = "#34D3C5",
                    targetTab = 1
                )
            )
        }

        val variableExpenseSegments = mutableListOf<BarSegment>()
        spentBudgets
            .sortedByDescending { it.netSpentCents }
            .forEach { bp ->
                variableExpenseSegments.add(
                    BarSegment(
                        id = "budget_${bp.budget.id}",
                        label = bp.budget.name,
                        amountCents = bp.netSpentCents,
                        colorHex = bp.budget.colorHex,
                        targetTab = 3,
                        targetBudgetId = bp.budget.id,
                        categoryIds = setOf(bp.budget.categoryId)
                    )
                )
            }
        if (netUnbudgeted > 0L) {
            variableExpenseSegments.add(
                BarSegment(
                    id = "unbudgeted",
                    label = "Weitere Ausgaben",
                    amountCents = netUnbudgeted,
                    colorHex = "#94A3B8",
                    targetTab = 3,
                    categoryIds = unbudgetedCategoryIds
                )
            )
        }

        val todayYm = DateUtils.formatYearMonthKey(todayDateKey / 10000, (todayDateKey / 100) % 100)
        // remainingDays counts the days after today; a future month has no "today" in it, all its days are left already
        val inclusiveDaysLeft = (if (selectedYearMonth == todayYm) remainingDays + 1 else remainingDays).coerceAtLeast(1)
        // With a month start other than the 1st the days run until the day before the next start: the money for
        // them has to follow the same period (Fixposten belong to the period in which they are due)
        val periodMoney = if (selectedYearMonth == todayYm) {
            available + financialPeriodFixedAdjustment(fixedItems, todayDateKey, financialMonthStartDay)
        } else {
            available
        }
        val dailyAvailable = when {
            selectedYearMonth < todayYm -> 0L
            periodMoney <= 0L -> 0L
            else -> (periodMoney / inclusiveDaysLeft.toDouble()).roundToLong()
        }

        return OverviewSummary(
            selectedYearMonth = selectedYearMonth,
            remainingDays = remainingDays,
            totalMonthlyIncomeCents = totalIncome,
            fixedExpensesCents = fixedExp,
            budgetSpentCents = budgetSpent,
            unbudgetedVariableExpensesCents = netUnbudgeted,
            availableCents = available,
            segments = segments,
            annualCategoryExpensesInMonthCents = netAnnualInMonth,
            annualCategoryIdsInMonth = annualMonthCats.toSet(),
            variableCategoryIds = segments.filter { it.id != "fixed" && it.id != "free" }
                .flatMap { it.categoryIds }
                .toSet(),
            variableExpenseSegments = variableExpenseSegments,
            unbudgetedExcessRefundCents = netMonthlyExcessRefunds,
            dailyAvailableCents = dailyAvailable
        )
    }

    /**
     * Correction of the calendar month's free money to the financial period of [todayDateKey] (month start
     * [startDay], e.g. payday on the 15th). Before the start day the period ends this month: Fixposten due from the
     * start day on already belong to the next period. From the start day on the period reaches into next month:
     * that month's Fixposten due before the start day are paid from today's money. 0 for a month start on the 1st.
     */
    internal fun financialPeriodFixedAdjustment(fixedItems: List<FixedItemEntity>, todayDateKey: Int, startDay: Int): Long {
        val start = startDay.coerceIn(1, 28)
        if (start == 1) return 0L
        val todayYm = DateUtils.formatYearMonthKey(todayDateKey / 10000, (todayDateKey / 100) % 100)
        val today = todayDateKey % 100
        fun signed(item: FixedItemEntity): Long =
            if (item.type == FixedItemType.INCOME) item.monthlyEquivalentCents() else -item.monthlyEquivalentCents()
        return if (today < start) {
            -fixedItems.filter { isFixedItemActiveInMonth(it, todayYm) && it.dayOfMonth >= start }.sumOf(::signed)
        } else {
            val nextYm = DateUtils.addMonths(todayYm, 1)
            fixedItems.filter { isFixedItemActiveInMonth(it, nextYm) && it.dayOfMonth < start }.sumOf(::signed)
        }
    }

    fun computeTrends(
        selectedYearMonth: String,
        fixedItems: List<FixedItemEntity>,
        transactions: List<TransactionEntity>,
        categories: List<CategoryEntity> = emptyList(),
        budgets: List<BudgetEntity> = emptyList(),
        iouShares: List<IouShareEntity> = emptyList()
    ): List<MonthlyTrendPoint> {
        return (-5..0).map { offset ->
            val ym = DateUtils.addMonths(selectedYearMonth, offset)
            val income = computeMonthlyIncomeCents(ym, fixedItems, transactions, categories, budgets, iouShares)
            val fixedExp = computeMonthlyFixedExpensesCents(ym, fixedItems, transactions)
            val monthlyNets = computeMonthlyVariableCategoryNets(ym, transactions, categories, budgets, iouShares)
            val varNetExp = monthlyNets.values.sumOf { it.netExpenseCents }
            val excessRefunds = monthlyNets.values.sumOf { it.excessRefundCents }
            MonthlyTrendPoint(
                yearMonth = ym,
                label = DateUtils.formatShortMonthGerman(DateUtils.monthOf(ym)),
                incomeCents = income,
                expenseCents = (fixedExp + varNetExp - excessRefunds).coerceAtLeast(0L)
            )
        }
    }

    /**
     * Forecast for the month after [selectedYearMonth]. Payments already known for that month replace the plan, exactly
     * like the Overview will count them: an inspection that cost 600 instead of 240 EUR stays at 50 EUR per month.
     */
    fun computeNextMonthForecast(
        selectedYearMonth: String,
        fixedItems: List<FixedItemEntity>,
        budgets: List<BudgetEntity>,
        transactions: List<TransactionEntity> = emptyList(),
        categories: List<CategoryEntity> = emptyList(),
        allocations: List<BudgetAllocationEntity> = emptyList(),
        iouShares: List<IouShareEntity> = emptyList()
    ): NextMonthForecast {
        val nextYm = DateUtils.addMonths(selectedYearMonth, 1)
        val (frontedByExp, _) = buildExclusionMaps(iouShares, transactions)
        val expectedIncome = computeMonthlyFixedIncomeCents(nextYm, fixedItems, transactions)
        val expectedFixed = computeMonthlyFixedExpensesCents(nextYm, fixedItems, transactions)

        val annualCatIds = annualScopedCategoryIds(categories, budgets)
        val spreadByCategory = transactions
            .filter {
                !it.isHidden && it.fixedItemId == null &&
                    it.allocationMode != ExpenseAllocationMode.SINGLE_MONTH && it.categoryId !in annualCatIds
            }
            .groupBy { it.categoryId }
            .mapValues { (_, txs) -> txs.sumOf { expenseImpactForMonth(it, nextYm, frontedByExp[it.id] ?: 0L) } }
        val monthlyBudgets = budgets.filter { it.period == BudgetPeriod.MONTHLY }
        val budgetedCategoryIds = monthlyBudgets.map { it.categoryId }.toSet()
        // Budgets cover variable spending only (Fixposten are already counted in expectedFixed)
        val expectedBudgets = monthlyBudgets.sumOf { budget ->
            val extraAllocated = allocations
                .filter { allocationAppliesTo(it, budget, nextYm) }
                .sumOf { it.amountCents }
            max(budget.limitCents + extraAllocated, spreadByCategory[budget.categoryId] ?: 0L)
        }
        // Spread costs in a budgeted category are part of that budget
        val expectedSpread = spreadByCategory.filterKeys { it == null || it !in budgetedCategoryIds }.values.sum()
        return NextMonthForecast(
            nextYearMonth = nextYm,
            expectedIncomeCents = expectedIncome,
            expectedFixedExpensesCents = expectedFixed,
            expectedBudgetsCents = expectedBudgets,
            expectedFreeCents = expectedIncome - expectedFixed - expectedBudgets - expectedSpread,
            expectedSpreadCents = expectedSpread
        )
    }

    fun computeYearToDateSummary(
        year: Int,
        transactions: List<TransactionEntity>,
        iouShares: List<IouShareEntity> = emptyList()
    ): YearToDateSummary {
        val visibleTransactions = transactions.filter { !it.isHidden }
        val (frontedByExp, repaidByInc) = buildExclusionMaps(iouShares, transactions)
        val coverageKeys = realFixedCoverageKeys(visibleTransactions)
        val eligibleTx = visibleTransactions.filter {
            !it.isProratedFixedShare && !isSupersededAutoPlaceholder(it, coverageKeys)
        }
        val fixedCosts = eligibleTx
            .filter { it.type == TransactionType.EXPENSE && it.fixedItemId != null && DateUtils.yearOf(it.yearMonth) == year }
            .sumOf { effectiveOwnExpenseCents(it, frontedByExp[it.id] ?: 0L) }
        val fixedIncome = eligibleTx
            .filter { it.type == TransactionType.INCOME && it.fixedItemId != null }
            .sumOf { incomeImpactForYear(it, year, repaidByInc[it.id] ?: 0L) }
        val refundShares = buildRefundShares(eligibleTx)

        val varExpByCat = mutableMapOf<Long?, Long>()
        val varRefByCat = mutableMapOf<Long?, Long>()
        val varIncByCat = mutableMapOf<Long?, Long>()
        val varKeys = mutableSetOf<Long?>()
        for (tx in eligibleTx) {
            if (tx.fixedItemId != null) continue
            val catId = tx.categoryId
            when (tx.type) {
                TransactionType.EXPENSE -> {
                    val impact = expenseImpactForYear(tx, year, frontedByExp[tx.id] ?: 0L)
                    if (impact > 0L) {
                        varKeys.add(catId)
                        varExpByCat[catId] = (varExpByCat[catId] ?: 0L) + impact
                    }
                }
                TransactionType.REFUND -> {
                    val share = refundShareOf(tx, refundShares)
                    val impact = refundImpactForYear(tx, year, share)
                    if (impact > 0L) {
                        varKeys.add(catId)
                        varRefByCat[catId] = (varRefByCat[catId] ?: 0L) + impact
                    }
                    val excess = refundExcessForYear(tx, year, share)
                    if (excess > 0L) {
                        varKeys.add(null)
                        varIncByCat[null] = (varIncByCat[null] ?: 0L) + excess
                    }
                }
                TransactionType.INCOME -> {
                    val ownInc = incomeImpactForYear(tx, year, repaidByInc[tx.id] ?: 0L)
                    if (ownInc > 0L) {
                        varKeys.add(catId)
                        varIncByCat[catId] = (varIncByCat[catId] ?: 0L) + ownInc
                    }
                }
            }
        }
        val varNets = varKeys.map { catId ->
            CategoryPeriodNet(
                categoryId = catId,
                grossExpenseCents = varExpByCat[catId] ?: 0L,
                refundCents = varRefByCat[catId] ?: 0L,
                variableIncomeCents = varIncByCat[catId] ?: 0L
            )
        }
        val ongoingExpenses = (
            varNets.sumOf { it.netExpenseCents } -
                varNets.sumOf { it.excessRefundCents }
            ).coerceAtLeast(0L)
        val ongoingIncome = varNets.sumOf { it.netIncomeCents }

        return YearToDateSummary(
            year = year,
            fixedCostsCents = fixedCosts,
            fixedIncomeCents = fixedIncome,
            ongoingExpensesCents = ongoingExpenses,
            ongoingIncomeCents = ongoingIncome
        )
    }

    fun computePlannerResult(allItems: List<PlannerItem>, yearMonth: String? = null): PlannerResult {
        // The monthly result is about [yearMonth]: items that start later or already ended don't count there
        val items = if (yearMonth == null) allItems else allItems.filter { it.isActiveInMonth(yearMonth) || !it.isEnabled }
        val income = items.filter { it.isIncome }.sumOf { it.effectiveCents }
        val fixed = items.filter { !it.isIncome && !it.isBudget }.sumOf { it.effectiveCents }
        val budgets = items.filter { it.isBudget }.sumOf { it.effectiveCents }
        val net = income - fixed - budgets
        val inDeficit = net < 0L

        val recs = mutableListOf<String>()
        if (inDeficit) {
            val topFixed = items.filter { !it.isIncome && !it.isBudget && it.isEnabled }
                .maxByOrNull { it.effectiveCents }
            if (topFixed != null && income > 0 && topFixed.effectiveCents > income * 0.4) {
                recs.add("${topFixed.title} macht über 40 % deiner Einnahmen aus – prüfe Kostenteilung (z. B. :2) oder günstigere Alternativen.")
            } else {
                recs.add("Fixkosten oder Budgets sind um ${CurrencyUtils.formatEuro(-net)} zu hoch für die geplanten Einnahmen.")
            }
            if (budgets > 0 && budgets >= -net) {
                recs.add("Alternativ könntest du variable Budgets um ${CurrencyUtils.formatEuro(-net)} reduzieren oder Zusatzeinkommen einplanen.")
            } else {
                recs.add("Zusätzliche Einnahmen (z. B. Nebenjob/Gehaltsanpassung) von mindestens ${CurrencyUtils.formatEuro(-net)} monatlich gleichen das Minus aus.")
            }
        } else if (income > 0) {
            val savingsRate = ((net.toDouble() / income.toDouble()) * 100.0).roundToLong()
            recs.add("Starkes Ergebnis: Du bleibst ${CurrencyUtils.formatEuro(net)} im Plus (Sparquote ca. $savingsRate %).")
        } else {
            recs.add("Füge Einnahmen, Fixkosten oder Budgets hinzu, um deine persönliche Prognose zu simulieren.")
        }

        return PlannerResult(
            totalIncomeCents = income,
            totalFixedExpensesCents = fixed,
            totalBudgetsCents = budgets,
            netBalanceCents = net,
            isInDeficit = inDeficit,
            recommendations = recs
        )
    }

    /**
     * Multi-month projection for the What-If Planner comparing simulated items against the unmodified baseline
     * over [horizonMonths] (starting from [startingWealthCents] at [startYearMonth]).
     */
    fun computePlannerProjection(
        startYearMonth: String,
        startingWealthCents: Long,
        simulatedItems: List<PlannerItem>,
        baselineItems: List<PlannerItem> = emptyList(),
        horizonMonths: Int = 12
    ): PlannerProjection {
        val safeHorizon = horizonMonths.coerceIn(1, 60)
        val points = mutableListOf<PlannerMonthPoint>()
        var simCum = startingWealthCents
        var baseCum = startingWealthCents

        points.add(
            PlannerMonthPoint(
                monthOffset = 0,
                yearMonth = startYearMonth,
                shortLabel = "Start",
                simulatedIncomeCents = 0L,
                simulatedExpensesCents = 0L,
                simulatedNetCents = 0L,
                simulatedCumulativeCents = startingWealthCents,
                baselineNetCents = 0L,
                baselineCumulativeCents = startingWealthCents
            )
        )

        for (offset in 1..safeHorizon) {
            val ym = DateUtils.addMonths(startYearMonth, offset)
            val simInc = simulatedItems.filter { it.isIncome && it.isActiveInMonth(ym) }.sumOf { it.effectiveCents }
            val simExp = simulatedItems.filter { !it.isIncome && it.isActiveInMonth(ym) }.sumOf { it.effectiveCents }
            val simNet = simInc - simExp
            simCum += simNet

            val baseInc = baselineItems.filter { it.isIncome && it.isActiveInMonth(ym) }.sumOf { it.effectiveCents }
            val baseExp = baselineItems.filter { !it.isIncome && it.isActiveInMonth(ym) }.sumOf { it.effectiveCents }
            val baseNet = if (baselineItems.isEmpty()) simNet else (baseInc - baseExp)
            baseCum += baseNet

            points.add(
                PlannerMonthPoint(
                    monthOffset = offset,
                    yearMonth = ym,
                    shortLabel = DateUtils.formatShortMonthYear(ym),
                    simulatedIncomeCents = simInc,
                    simulatedExpensesCents = simExp,
                    simulatedNetCents = simNet,
                    simulatedCumulativeCents = simCum,
                    baselineNetCents = baseNet,
                    baselineCumulativeCents = baseCum
                )
            )
        }

        val hasDiff = baselineItems.isNotEmpty() && points.any {
            it.simulatedCumulativeCents != it.baselineCumulativeCents || it.simulatedNetCents != it.baselineNetCents
        }
        return PlannerProjection(
            startYearMonth = startYearMonth,
            startingWealthCents = startingWealthCents,
            horizonMonths = safeHorizon,
            points = points,
            hasBaselineDifference = hasDiff
        )
    }

    /**
     * Post-filters AI budget suggestions:
     * 1) Preserves existing budget names (or clean category names for new budgets) so adopting never renames budgets.
     * 2) Supports simultaneous budget reallocations (lowering one budget while raising another in the same period),
     *    both when returned explicitly via [AiBudgetSuggestion.reduceCategoryName] and when returned as separate
     *    reduction + increase items in any order!
     * 3) Never allows net budget increases when monthly/annual income cannot cover them.
     * 4) Drops empty or no-op suggestions so AI hints stay hidden when there is nothing meaningful to say.
     */
    fun filterValidBudgetSuggestions(
        suggestions: List<AiBudgetSuggestion>,
        categories: List<CategoryEntity>,
        existingBudgets: List<BudgetEntity>,
        monthlyIncomeCents: Long,
        monthlyFixedExpensesCents: Long,
        freeYearMoneyCents: Long = 0L
    ): List<AiBudgetSuggestion> {
        val expenseCategories = categories.filter { !it.isIncome }
        fun matchExpenseCategory(raw: String): CategoryEntity? {
            val needle = raw.trim()
            if (needle.isEmpty()) return null
            return expenseCategories.firstOrNull { it.name.trim().equals(needle, ignoreCase = true) }
                ?: expenseCategories.firstOrNull {
                    it.name.contains(needle, ignoreCase = true) || needle.contains(it.name, ignoreCase = true)
                }
        }

        val availableForMonthlyBudgets = monthlyIncomeCents - monthlyFixedExpensesCents
        val existingMonthlyTotal = existingBudgets
            .filter { it.period == BudgetPeriod.MONTHLY }
            .sumOf { it.limitCents }
        val initialMonthlyHeadroom = availableForMonthlyBudgets - existingMonthlyTotal
        var remainingMonthlyHeadroom = initialMonthlyHeadroom
        var remainingAnnualHeadroom = freeYearMoneyCents.coerceAtLeast(0L) +
            initialMonthlyHeadroom.coerceAtLeast(0L) * 12L

        data class NormalizedCandidate(
            val sug: AiBudgetSuggestion,
            val targetCat: CategoryEntity,
            val existingTarget: BudgetEntity?,
            val reduceCat: CategoryEntity?,
            val existingReduce: BudgetEntity?,
            val period: String,
            val targetDelta: Long,
            val freedByReduce: Long
        ) {
            val netDelta: Long get() = targetDelta - freedByReduce
        }

        val rawCandidates = mutableListOf<NormalizedCandidate>()
        for (sug in suggestions) {
            val cleanReason = sug.reason.trim()
            if (cleanReason.isBlank() || sug.suggestedLimitCents <= 0L) continue
            val targetCat = matchExpenseCategory(sug.categoryName) ?: continue
            val normalizedPeriod = if (sug.period.equals(BudgetPeriod.ANNUAL, ignoreCase = true)) {
                BudgetPeriod.ANNUAL
            } else {
                BudgetPeriod.MONTHLY
            }
            val existingTarget = existingBudgets.firstOrNull {
                it.categoryId == targetCat.id && it.period == normalizedPeriod
            }
            val targetDelta = sug.suggestedLimitCents - (existingTarget?.limitCents ?: 0L)

            if (sug.isReallocation) {
                val reduceCat = matchExpenseCategory(sug.reduceCategoryName) ?: continue
                if (reduceCat.id == targetCat.id) continue
                val existingReduce = existingBudgets.firstOrNull {
                    it.categoryId == reduceCat.id && it.period == normalizedPeriod
                } ?: continue
                val reduceLimit = sug.reduceToLimitCents.coerceAtLeast(100L)
                val freed = existingReduce.limitCents - reduceLimit
                // Reallocation must genuinely lower the source budget (>= 1 EUR) and raise/create the target budget (>= 1 EUR)
                if (freed < 100L || targetDelta < 100L) continue
                rawCandidates.add(
                    NormalizedCandidate(
                        sug = sug.copy(
                            title = existingTarget?.name ?: targetCat.name,
                            categoryName = targetCat.name,
                            period = normalizedPeriod,
                            reason = cleanReason,
                            reduceCategoryName = reduceCat.name,
                            reduceToLimitCents = reduceLimit,
                            reduceBudgetTitle = existingReduce.name
                        ),
                        targetCat = targetCat,
                        existingTarget = existingTarget,
                        reduceCat = reduceCat,
                        existingReduce = existingReduce,
                        period = normalizedPeriod,
                        targetDelta = targetDelta,
                        freedByReduce = freed
                    )
                )
            } else {
                if (kotlin.math.abs(targetDelta) < 100L) continue
                rawCandidates.add(
                    NormalizedCandidate(
                        sug = sug.copy(
                            title = existingTarget?.name ?: targetCat.name,
                            categoryName = targetCat.name,
                            period = normalizedPeriod,
                            reason = cleanReason,
                            reduceCategoryName = "",
                            reduceToLimitCents = 0L,
                            reduceBudgetTitle = ""
                        ),
                        targetCat = targetCat,
                        existingTarget = existingTarget,
                        reduceCat = null,
                        existingReduce = null,
                        period = normalizedPeriod,
                        targetDelta = targetDelta,
                        freedByReduce = 0L
                    )
                )
            }
        }

        // If the AI returned a standalone reduction and a standalone increase in the same period where the increase
        // wouldn't fit into the initial headroom on its own, pair them into one simultaneous reallocation suggestion
        // so they work regardless of array order AND cannot be applied half-way into a deficit!
        val consumedIndices = mutableSetOf<Int>()
        val mergedCandidates = mutableListOf<NormalizedCandidate>()

        for (i in rawCandidates.indices) {
            if (i in consumedIndices) continue
            val cand = rawCandidates[i]
            if (!cand.sug.isReallocation && cand.targetDelta > 0L) {
                val standaloneFits = if (cand.period == BudgetPeriod.MONTHLY) {
                    availableForMonthlyBudgets > 0L && cand.targetDelta <= initialMonthlyHeadroom
                } else {
                    (availableForMonthlyBudgets > 0L || freeYearMoneyCents > 0L) && cand.targetDelta <= remainingAnnualHeadroom
                }
                if (!standaloneFits) {
                    val partnerIdx = rawCandidates.indices.firstOrNull { j ->
                        j != i && j !in consumedIndices &&
                            !rawCandidates[j].sug.isReallocation &&
                            rawCandidates[j].period == cand.period &&
                            rawCandidates[j].existingTarget != null &&
                            rawCandidates[j].targetCat.id != cand.targetCat.id &&
                            rawCandidates[j].targetDelta < 0L
                    }
                    if (partnerIdx != null) {
                        val reducer = rawCandidates[partnerIdx]
                        val reduceBudget = reducer.existingTarget!!
                        val freed = -reducer.targetDelta
                        consumedIndices.add(i)
                        consumedIndices.add(partnerIdx)
                        val combinedReason = if (cand.sug.reason.equals(reducer.sug.reason, ignoreCase = true)) {
                            cand.sug.reason
                        } else {
                            "${reducer.sug.reason.trimEnd('.')} · ${cand.sug.reason}"
                        }
                        mergedCandidates.add(
                            cand.copy(
                                sug = cand.sug.copy(
                                    reason = combinedReason,
                                    reduceCategoryName = reducer.targetCat.name,
                                    reduceToLimitCents = reducer.sug.suggestedLimitCents,
                                    reduceBudgetTitle = reduceBudget.name
                                ),
                                reduceCat = reducer.targetCat,
                                existingReduce = reduceBudget,
                                freedByReduce = freed
                            )
                        )
                        continue
                    }
                }
            }
        }
        rawCandidates.indices.filter { it !in consumedIndices }.forEach { mergedCandidates.add(rawCandidates[it]) }

        // Evaluate reductions & neutral/saving reallocations before pure increases so freed headroom is always respected
        val ordered = mergedCandidates.sortedBy { it.netDelta }
        val touchedKeys = mutableSetOf<Pair<Long, String>>()
        val accepted = mutableListOf<AiBudgetSuggestion>()

        for (cand in ordered) {
            val targetKey = cand.targetCat.id to cand.period
            val reduceKey = cand.reduceCat?.let { it.id to cand.period }
            if (targetKey in touchedKeys || (reduceKey != null && reduceKey in touchedKeys)) continue

            val net = cand.netDelta
            if (net > 0L) {
                if (cand.period == BudgetPeriod.MONTHLY) {
                    if (availableForMonthlyBudgets <= 0L || net > remainingMonthlyHeadroom) continue
                    remainingMonthlyHeadroom -= net
                } else {
                    if ((availableForMonthlyBudgets <= 0L && freeYearMoneyCents <= 0L) || net > remainingAnnualHeadroom) continue
                    remainingAnnualHeadroom -= net
                }
            } else {
                // Net zero or net reduction: even when currently in deficit, ensure the resulting total budgets
                // after a reallocation don't exceed availableForMonthlyBudgets unless it actively reduces total budgets!
                if (cand.sug.isReallocation && cand.period == BudgetPeriod.MONTHLY && net == 0L && availableForMonthlyBudgets <= 0L) {
                    continue
                }
                if (cand.period == BudgetPeriod.MONTHLY) {
                    remainingMonthlyHeadroom -= net // net <= 0 -> increases or keeps headroom
                } else {
                    remainingAnnualHeadroom -= net
                }
            }

            touchedKeys.add(targetKey)
            if (reduceKey != null) touchedKeys.add(reduceKey)
            accepted.add(cand.sug)
        }
        return accepted
    }
}
