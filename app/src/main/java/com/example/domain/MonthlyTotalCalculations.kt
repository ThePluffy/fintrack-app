package com.example.domain

import com.example.data.model.BillingInterval
import com.example.data.model.BudgetEntity
import com.example.data.model.BudgetPeriod
import com.example.data.model.CategoryEntity
import com.example.data.model.FixedItemEntity
import com.example.data.model.FixedItemType
import com.example.data.model.IncomeAllocationScope
import com.example.data.model.IouShareEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.domain.BookingImpactCalculations.RefundShare
import kotlin.math.min

/**
 * Totals of one month: fixed income and fixed costs per Fixposten (real bookings replace the plan) and the net
 * variable income/expense per category. Uses [BookingImpactCalculations], [FixedItemCalculations] and
 * [IouAndLinkedCostCalculations].
 */
object MonthlyTotalCalculations {

    /**
     * Net amounts of one category over a period (month or year): refunds offset the expenses first, then variable
     * income of the same category offsets what is left (not for bookings without category).
     */
    internal data class CategoryPeriodNet(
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

    /** Net expenses of [nets] after refunds beyond the expenses; negative when those refunds are larger. */
    internal fun signedNetExpenseCents(nets: Collection<CategoryPeriodNet>): Long =
        nets.sumOf { it.netExpenseCents } - nets.sumOf { it.excessRefundCents }

    /** The period whose share of each booking is counted: one month or one whole year. */
    internal sealed interface Period {
        data class Month(val yearMonth: String) : Period
        data class Year(val year: Int) : Period
    }

    /**
     * Net amounts per ANNUAL-scoped category ([annualCatIds], see [annualScopedCategoryIds]) of the visible variable
     * bookings in [period]: expenses (without fronted IOU shares and income costs), refunds and incomes (not those
     * assigned to a savings goal) of the same category offset each other. Only categories with a share are included.
     */
    internal fun annualCategoryNets(
        period: Period,
        transactions: List<TransactionEntity>,
        iouShares: List<IouShareEntity>,
        annualCatIds: Set<Long>
    ): Map<Long, CategoryPeriodNet> =
        annualCategoryBookings(period, transactions, iouShares, annualCatIds).mapValues { (catId, bookings) -> netOf(catId, bookings) }

    private fun netOf(categoryId: Long, bookings: List<AnnualExpenseBooking>): CategoryPeriodNet {
        fun sum(type: String) = bookings.filter { it.tx.type == type }.sumOf { it.amountCents }
        return CategoryPeriodNet(
            categoryId = categoryId,
            grossExpenseCents = sum(TransactionType.EXPENSE),
            refundCents = sum(TransactionType.REFUND),
            variableIncomeCents = sum(TransactionType.INCOME)
        )
    }

    /** The bookings behind [annualCategoryNets] with their share in [period], per category. */
    private fun annualCategoryBookings(
        period: Period,
        transactions: List<TransactionEntity>,
        iouShares: List<IouShareEntity>,
        annualCatIds: Set<Long>
    ): Map<Long, List<AnnualExpenseBooking>> {
        val (frontedByExp, repaidByInc) = IouAndLinkedCostCalculations.buildExclusionMaps(iouShares, transactions)
        val refundShares = BookingImpactCalculations.buildRefundShares(transactions, iouShares)
        val result = linkedMapOf<Long, MutableList<AnnualExpenseBooking>>()
        for (tx in transactions) {
            if (tx.isHidden || tx.fixedItemId != null) continue
            val catId = tx.categoryId ?: continue
            if (catId !in annualCatIds) continue
            val cents = when (tx.type) {
                TransactionType.EXPENSE -> period.expenseShare(tx, frontedByExp[tx.id] ?: 0L)
                TransactionType.REFUND -> period.refundShare(tx, BookingImpactCalculations.refundShareOf(tx, refundShares))
                TransactionType.INCOME ->
                    if (BookingImpactCalculations.isAssignedToSavingsGoal(tx)) 0L else period.incomeShare(tx, repaidByInc[tx.id] ?: 0L)
                else -> 0L
            }
            if (cents > 0L) result.getOrPut(catId) { mutableListOf() }.add(AnnualExpenseBooking(tx, cents))
        }
        return result
    }

    /**
     * What was spent in [year] in the annual categories, highest amount first: the list behind
     * [AnnualPoolBreakdown.annualCategoryExpensesCents]. Categories that only brought in money are left out.
     */
    fun annualExpenseCategories(
        year: Int,
        transactions: List<TransactionEntity>,
        categories: List<CategoryEntity>,
        budgets: List<BudgetEntity>,
        iouShares: List<IouShareEntity> = emptyList()
    ): List<AnnualExpenseCategory> {
        val budgetedCatIds = budgets.filter { it.period == BudgetPeriod.ANNUAL }.map { it.categoryId }.toSet()
        val savingsCatIds = savingsCategoryIds(categories)
        return annualCategoryBookings(Period.Year(year), transactions, iouShares, annualScopedCategoryIds(categories, budgets))
            .mapNotNull { (catId, bookings) ->
                val net = netOf(catId, bookings)
                if (net.grossExpenseCents + net.refundCents == 0L || net.netIncomeCents > 0L && net.netExpenseCents + net.excessRefundCents == 0L) {
                    return@mapNotNull null
                }
                AnnualExpenseCategory(
                    categoryId = catId,
                    hasAnnualBudget = catId in budgetedCatIds,
                    netExpenseCents = signedNetExpenseCents(listOf(net)),
                    bookings = bookings.sortedWith(
                        compareByDescending<AnnualExpenseBooking> { it.tx.dateKey }.thenByDescending { it.tx.id }
                    ),
                    isSavings = catId in savingsCatIds
                )
            }
            .sortedByDescending { it.netExpenseCents }
    }

    private fun Period.expenseShare(tx: TransactionEntity, frontedCents: Long): Long = when (this) {
        is Period.Month -> BookingImpactCalculations.expenseImpactForMonth(tx, yearMonth, frontedCents)
        is Period.Year -> BookingImpactCalculations.expenseImpactForYear(tx, year, frontedCents)
    }

    private fun Period.refundShare(tx: TransactionEntity, share: RefundShare): Long = when (this) {
        is Period.Month -> BookingImpactCalculations.refundImpactForMonth(tx, yearMonth, share)
        is Period.Year -> BookingImpactCalculations.refundImpactForYear(tx, year, share)
    }

    private fun Period.incomeShare(tx: TransactionEntity, repaidCents: Long): Long = when (this) {
        is Period.Month -> BookingImpactCalculations.incomeImpactForMonth(tx, yearMonth, repaidCents)
        is Period.Year -> BookingImpactCalculations.incomeImpactForYear(tx, year, repaidCents)
    }

    private val savingsCategoryNames = setOf("sparen", "sparplan", "sparpläne", "etf-sparplan", "etf-sparpläne", "geldanlage")

    /** Category for money put aside or invested, recognised by its name ("Sparen", "Sparplan", "Geldanlage"). */
    fun isSavingsCategory(category: CategoryEntity): Boolean =
        !category.isIncome && category.name.trim().lowercase() in savingsCategoryNames

    internal fun savingsCategoryIds(categories: List<CategoryEntity>): Set<Long> =
        categories.filter(::isSavingsCategory).mapTo(HashSet()) { it.id }

    /**
     * Categories whose variable bookings belong to the annual pool rather than the monthly budget
     * (either marked as ANNUAL on the category itself or linked to an ANNUAL budget without a MONTHLY budget).
     */
    internal fun annualScopedCategoryIds(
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
     *
     * With [spreadOnly] only the shares of bookings spread over several months count (see
     * [BookingImpactCalculations.isSpread]): what is already known of a month that has not started yet.
     */
    internal fun computeMonthlyVariableCategoryNets(
        yearMonth: String,
        transactions: List<TransactionEntity>,
        categories: List<CategoryEntity>,
        budgets: List<BudgetEntity>,
        iouShares: List<IouShareEntity> = emptyList(),
        spreadOnly: Boolean = false
    ): Map<Long?, CategoryPeriodNet> {
        val annualCatIds = annualScopedCategoryIds(categories, budgets)
        val (frontedByExp, repaidByInc) = IouAndLinkedCostCalculations.buildExclusionMaps(iouShares, transactions)
        val expByCat = mutableMapOf<Long?, Long>()
        val refByCat = mutableMapOf<Long?, Long>()
        val incByCat = mutableMapOf<Long?, Long>()
        val keys = mutableSetOf<Long?>()
        val refundShares = BookingImpactCalculations.buildRefundShares(transactions, iouShares)

        for (tx in transactions) {
            if (tx.isHidden) continue
            if (tx.fixedItemId != null) continue
            if (spreadOnly && !BookingImpactCalculations.isSpread(tx, refundShares)) continue
            val catId = tx.categoryId
            // The excess of a refund is never spread, it counts in one month only
            if (tx.type == TransactionType.REFUND && !spreadOnly) {
                // What was refunded beyond the linked expense is plain variable income of the month –
                // kept without category so it isn't netted against the category's expenses again
                val share = BookingImpactCalculations.refundShareOf(tx, refundShares)
                val excess = BookingImpactCalculations.refundExcessForMonth(tx, yearMonth, share)
                if (excess > 0L) {
                    keys.add(null)
                    incByCat[null] = (incByCat[null] ?: 0L) + excess
                }
            }
            if (catId != null && catId in annualCatIds) continue

            when (tx.type) {
                TransactionType.EXPENSE -> {
                    val impact = BookingImpactCalculations.expenseImpactForMonth(tx, yearMonth, frontedByExp[tx.id] ?: 0L)
                    if (impact > 0L) {
                        keys.add(catId)
                        expByCat[catId] = (expByCat[catId] ?: 0L) + impact
                    }
                }
                TransactionType.REFUND -> {
                    val share = BookingImpactCalculations.refundShareOf(tx, refundShares)
                    val impact = BookingImpactCalculations.refundImpactForMonth(tx, yearMonth, share)
                    if (impact > 0L) {
                        keys.add(catId)
                        refByCat[catId] = (refByCat[catId] ?: 0L) + impact
                    }
                }
                TransactionType.INCOME -> {
                    val ownInc = BookingImpactCalculations.incomeImpactForMonth(tx, yearMonth, repaidByInc[tx.id] ?: 0L)
                    if (tx.incomeAllocationScope != IncomeAllocationScope.ANNUAL &&
                        !BookingImpactCalculations.isAssignedToSavingsGoal(tx) &&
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
     * What paid back lent money ([iouShares]) is no income, just as the lent money is no expense.
     */
    fun computeMonthlyFixedIncomeCents(
        yearMonth: String,
        fixedItems: List<FixedItemEntity>,
        transactions: List<TransactionEntity>,
        iouShares: List<IouShareEntity> = emptyList()
    ): Long {
        val repaidByInc = IouAndLinkedCostCalculations.buildExclusionMaps(iouShares, transactions).second
        fun ownCents(tx: TransactionEntity) = BookingImpactCalculations.effectiveOwnIncomeCents(tx, repaidByInc[tx.id] ?: 0L)
        fun impact(tx: TransactionEntity) = BookingImpactCalculations.incomeImpactForMonth(tx, yearMonth, repaidByInc[tx.id] ?: 0L)

        val activeFixedIncomes = fixedItems.filter {
            it.type == FixedItemType.INCOME && FixedItemCalculations.isFixedItemActiveInMonth(it, yearMonth)
        }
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
            val (spreadTxs, regularTxs) = realTxs.partition { BookingImpactCalculations.incomeSpread(it) != null }
            val spreadInMonth = spreadTxs.sumOf(::impact)
            val hasSpreadInMonth = spreadTxs.any { tx ->
                BookingImpactCalculations.incomeSpread(tx)?.let { yearMonth in BookingImpactCalculations.spreadMonths(it) } == true
            }
            val coveringTxs = regularTxs.filter { DateUtils.monthsBetween(it.yearMonth, yearMonth) in 0 until monthsCovered }
            val autoInMonth = autoTxs.filter { it.yearMonth == yearMonth }
            resolvedFixedIncome += when {
                coveringTxs.isNotEmpty() || hasSpreadInMonth ->
                    coveringTxs.sumOf { BillingInterval.monthlyEquivalent(ownCents(it), fixed.interval) } + spreadInMonth
                autoInMonth.isNotEmpty() -> autoInMonth.sumOf(::ownCents)
                fixed.id in dismissedIds -> 0L
                else -> fixed.monthlyEquivalentCents()
            }
        }
        val orphanRealLinkedIncome = linkedIncomes
            .filter { !it.isAutoGeneratedFixed && it.fixedItemId !in activeIds }
            .sumOf(::impact)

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
        val fixedIncome = computeMonthlyFixedIncomeCents(yearMonth, fixedItems, transactions, iouShares)
        val monthlyNets = computeMonthlyVariableCategoryNets(yearMonth, transactions, categories, budgets, iouShares)
        val variableMonthlyIncome = monthlyNets.values.sumOf { it.netIncomeCents }
        return fixedIncome + variableMonthlyIncome
    }

    /**
     * Computes monthly fixed expenses per Fixposten: if a real booking (or edited auto-booking)
     * linked to a fixed expense affects [yearMonth], its actual impact overrides the planned
     * monthly equivalent (whether lower OR higher). Unbooked fixed expenses keep their planned value,
     * unless the user removed the auto-booking of that month. Lent parts of a booking ([iouShares]) don't count;
     * a fully lent booking counts 0, not the planned value.
     */
    fun computeMonthlyFixedExpensesCents(
        yearMonth: String,
        fixedItems: List<FixedItemEntity>,
        transactions: List<TransactionEntity>,
        iouShares: List<IouShareEntity> = emptyList()
    ): Long = computeMonthlyFixedExpensesByCategory(yearMonth, fixedItems, transactions, iouShares).values.sum()

    /** Same amounts per category: booked costs by the category of the booking, unbooked ones by the Fixposten. */
    private fun computeMonthlyFixedExpensesByCategory(
        yearMonth: String,
        fixedItems: List<FixedItemEntity>,
        transactions: List<TransactionEntity>,
        iouShares: List<IouShareEntity>
    ): Map<Long?, Long> {
        val activeFixedExpenses = fixedItems.filter {
            it.type == FixedItemType.EXPENSE && FixedItemCalculations.isFixedItemActiveInMonth(it, yearMonth)
        }
        val activeIds = activeFixedExpenses.map { it.id }.toSet()

        val frontedByExp = IouAndLinkedCostCalculations.buildExclusionMaps(iouShares, transactions).first
        // Whether a booking belongs to the month depends on its full amount, what it counts on the own part of it
        val linkedExpensesWithImpact = transactions
            .filter { !it.isHidden && it.type == TransactionType.EXPENSE && it.fixedItemId != null }
            .filter { BookingImpactCalculations.expenseImpactForMonth(it, yearMonth) > 0L }
            .map { it to BookingImpactCalculations.expenseImpactForMonth(it, yearMonth, frontedByExp[it.id] ?: 0L) }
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
}
