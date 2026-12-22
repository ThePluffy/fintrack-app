package com.example.domain

import com.example.data.model.ExpenseAllocationMode
import com.example.data.model.IncomeAllocationScope
import com.example.data.model.IouShareEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import kotlin.math.min

/**
 * How much of a single booking counts in a month or year: refund shares, bookings spread over several months,
 * own shares of expenses and incomes, and the months a booking touches. Uses no other calculation object.
 */
object BookingImpactCalculations {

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

    internal val ymRegex = Regex("\\d{4}-\\d{2}")

    /**
     * Returns the month in which a refund offsets expenses/budgets (defaults to its bank booking month,
     * or the user-chosen purchase/target month for cross-month refunds).
     */
    fun effectiveRefundYearMonth(tx: TransactionEntity): String {
        val target = tx.refundTargetYearMonth
        return if (!target.isNullOrBlank() && target.matches(ymRegex)) target else tx.yearMonth
    }

    /**
     * Splits every visible refund that is linked to a visible expense: linked refunds fill the expense amount in
     * chronological order, whatever goes beyond it is excess. The part of a refund that pays back lent money
     * ([iouShares]) is left out on both sides: that money was never own spending. Refunds without a usable link are
     * only in the map when they pay back lent money (see [refundShareOf]).
     */
    fun buildRefundShares(transactions: List<TransactionEntity>, iouShares: List<IouShareEntity>): Map<Long, RefundShare> {
        val repaidShares = iouShares.filter { it.isSettled && it.settledByTransactionId != null && it.amountCents > 0L }
        val repaidByTx = repaidShares.groupBy { it.settledByTransactionId!! }.mapValues { (_, s) -> s.sumOf { it.amountCents } }
        val repaidForExpense = repaidShares.groupBy { it.expenseTransactionId }.mapValues { (_, s) -> s.sumOf { it.amountCents } }
        fun ownCents(refund: TransactionEntity) = (refund.amountCents - (repaidByTx[refund.id] ?: 0L)).coerceAtLeast(0L)
        val expensesById = transactions
            .filter { !it.isHidden && it.type == TransactionType.EXPENSE }
            .associateBy { it.id }
        val result = mutableMapOf<Long, RefundShare>()
        transactions
            .filter { !it.isHidden && it.type == TransactionType.REFUND && repaidByTx.containsKey(it.id) }
            .forEach { result[it.id] = RefundShare(ownCents(it), 0L, null) }
        transactions
            .filter { !it.isHidden && it.type == TransactionType.REFUND && it.linkedRefundTxId != null }
            .filter { expensesById.containsKey(it.linkedRefundTxId) }
            .groupBy { it.linkedRefundTxId!! }
            .forEach { (expenseId, refunds) ->
                val expense = expensesById.getValue(expenseId)
                val spread = expense.takeIf { allocationSpread(it) != null }
                var remaining = (expense.amountCents - (repaidForExpense[expenseId] ?: 0L)).coerceAtLeast(0L)
                refunds.sortedWith(compareBy<TransactionEntity> { it.dateKey }.thenBy { it.id }).forEach { refund ->
                    val amount = ownCents(refund)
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

    /** Whether [tx] counts in several months: a spread expense or income, or a refund of a spread expense. */
    internal fun isSpread(tx: TransactionEntity, refundShares: Map<Long, RefundShare>): Boolean = when (tx.type) {
        TransactionType.EXPENSE -> allocationSpread(tx) != null
        TransactionType.REFUND -> refundShareOf(tx, refundShares).spreadExpense != null
        else -> incomeSpread(tx) != null
    }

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
    private fun refundExcessYearMonth(tx: TransactionEntity, share: RefundShare): String =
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

    fun effectiveOwnExpenseCents(tx: TransactionEntity, frontedCents: Long = 0L): Long =
        (tx.amountCents - frontedCents.coerceAtLeast(0L)).coerceAtLeast(0L)

    internal fun effectiveOwnIncomeCents(tx: TransactionEntity, repaidCents: Long = 0L): Long =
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
     * Returns ONLY months that have real transaction data (or active spread slices / refund target months),
     * always ensuring the current month is selectable so the app never has an empty selector.
     */
    fun computeAvailableYearMonths(transactions: List<TransactionEntity>, iouShares: List<IouShareEntity>): List<String> {
        val current = DateUtils.currentYearMonth()
        val months = mutableSetOf(current)
        val refundShares = buildRefundShares(transactions, iouShares)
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
}
