package com.example.data.repository

import com.example.data.db.AppDatabase
import com.example.data.db.FinanzKompassDao
import com.example.data.model.AccountEntity
import com.example.data.model.BudgetAllocationEntity
import com.example.data.model.BudgetEntity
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
import com.example.data.model.autoFixedPurpose
import com.example.domain.BookingImpactCalculations
import com.example.domain.CashDepositMatcher
import com.example.domain.DateUtils
import com.example.domain.FixedItemCalculations
import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow

/**
 * [database]: when given, [atomically] runs several writes as one database transaction (all or nothing).
 * Without it (tests, background services that only read or write single rows) the block simply runs.
 */
class FinanceRepository(private val dao: FinanzKompassDao, private val database: AppDatabase? = null) {

    suspend fun <T> atomically(block: suspend () -> T): T =
        if (database == null) block() else database.withTransaction { block() }

    val accounts: Flow<List<AccountEntity>> = dao.observeAccounts()
    val categories: Flow<List<CategoryEntity>> = dao.observeCategories()
    val budgets: Flow<List<BudgetEntity>> = dao.observeBudgets()
    val budgetAllocations: Flow<List<BudgetAllocationEntity>> = dao.observeBudgetAllocations()
    val fixedItems: Flow<List<FixedItemEntity>> = dao.observeFixedItems()
    val transactions: Flow<List<TransactionEntity>> = dao.observeAllTransactions()
    val merchantRules: Flow<List<MerchantRuleEntity>> = dao.observeMerchantRules()
    val monthlySavings: Flow<List<MonthlySavingsEntity>> = dao.observeMonthlySavings()
    val monthSettings: Flow<List<MonthSettingEntity>> = dao.observeMonthSettings()
    val plannerScenarios: Flow<List<PlannerScenarioEntity>> = dao.observePlannerScenarios()
    val savingsGoals: Flow<List<SavingsGoalEntity>> = dao.observeSavingsGoals()
    val insuranceChecks: Flow<List<InsuranceCheckEntity>> = dao.observeInsuranceChecks()
    val lifeProfile: Flow<UserLifeProfileEntity?> = dao.observeLifeProfile()
    val activeTariffAlerts: Flow<List<TariffAlertEntity>> = dao.observeActiveTariffAlerts()
    val iouShares: Flow<List<IouShareEntity>> = dao.observeIouShares()

    suspend fun initializeDefaults() {
        AppDatabase.seedDefaultsIfEmpty(dao)
    }

    suspend fun getAccountsOnce() = dao.getAccountsOnce()
    suspend fun getCategoriesOnce() = dao.getCategoriesOnce()
    suspend fun getBudgetsOnce() = dao.getBudgetsOnce()
    suspend fun getBudgetAllocationsOnce() = dao.getBudgetAllocationsOnce()
    suspend fun getFixedItemsOnce() = dao.getFixedItemsOnce()
    suspend fun getAllTransactionsOnce() = dao.getAllTransactionsOnce()
    suspend fun getMerchantRulesOnce() = dao.getMerchantRulesOnce()
    suspend fun getMonthlySavingsOnce() = dao.getMonthlySavingsOnce()
    suspend fun getMonthSettingsOnce() = dao.getMonthSettingsOnce()
    suspend fun getPlannerScenariosOnce() = dao.getPlannerScenariosOnce()
    suspend fun getSavingsGoalsOnce() = dao.getSavingsGoalsOnce()
    suspend fun getInsuranceChecksOnce() = dao.getInsuranceChecksOnce()
    suspend fun getLifeProfileOnce() = dao.getLifeProfileOnce() ?: UserLifeProfileEntity(id = 1)
    suspend fun getAllExternalHashes() = dao.getAllExternalHashes().toSet()
    suspend fun getIouSharesOnce() = dao.getIouSharesOnce()
    suspend fun getIouSharesForExpenseOnce(expenseTxId: Long) = dao.getIouSharesForExpenseOnce(expenseTxId)

    suspend fun upsertAccount(account: AccountEntity): Long = dao.upsertAccount(account)
    suspend fun deleteAccount(account: AccountEntity) = dao.deleteAccount(account)

    suspend fun upsertCategory(category: CategoryEntity): Long = dao.upsertCategory(category)
    suspend fun upsertCategories(categories: List<CategoryEntity>) = dao.upsertCategories(categories)
    suspend fun deleteCategory(category: CategoryEntity) = dao.deleteCategory(category)
    suspend fun deleteCategoryAndReassign(category: CategoryEntity, targetCategoryId: Long) =
        dao.deleteCategoryAndReassign(category, targetCategoryId)

    suspend fun upsertBudget(budget: BudgetEntity): Long = dao.upsertBudget(budget)
    suspend fun deleteBudget(budget: BudgetEntity) = dao.deleteBudget(budget)

    suspend fun upsertBudgetAllocation(allocation: BudgetAllocationEntity): Long =
        dao.upsertBudgetAllocation(allocation)

    suspend fun deleteBudgetAllocation(allocation: BudgetAllocationEntity) =
        dao.deleteBudgetAllocation(allocation)

    suspend fun upsertFixedItem(item: FixedItemEntity): Long = dao.upsertFixedItem(item)
    suspend fun deleteFixedItem(item: FixedItemEntity) = dao.deleteFixedItem(item)

    suspend fun upsertTransaction(tx: TransactionEntity): Long = dao.upsertTransaction(tx)
    suspend fun insertTransactions(txs: List<TransactionEntity>): List<Long> = dao.insertTransactions(txs)
    suspend fun deleteTransaction(tx: TransactionEntity) = dao.deleteTransaction(tx)
    suspend fun deleteTransactionById(id: Long) = dao.deleteTransactionById(id)

    /**
     * Deletes a booking the user removed. Auto-generated Fixposten bookings are only hidden: the stored hash tells
     * [ensureAutoFixedTransactionsForMonth] that this month was handled – a really deleted one came back on every
     * app start. Returns true if the booking was kept hidden.
     */
    suspend fun deleteTransactionByUser(tx: TransactionEntity): Boolean {
        val keepHidden = tx.isAutoGeneratedFixed && tx.fixedItemId != null && !tx.externalHash.isNullOrBlank()
        if (keepHidden) dao.upsertTransaction(tx.copy(isHidden = true)) else dao.deleteTransaction(tx)
        return keepHidden
    }

    suspend fun upsertMerchantRule(rule: MerchantRuleEntity): Long = dao.upsertMerchantRule(rule)
    suspend fun deleteMerchantRule(rule: MerchantRuleEntity) = dao.deleteMerchantRule(rule)

    suspend fun upsertMonthlySavings(entry: MonthlySavingsEntity) = dao.upsertMonthlySavings(entry)
    suspend fun deleteMonthlySavings(yearMonth: String) = dao.deleteMonthlySavings(yearMonth)

    suspend fun upsertMonthSetting(entry: MonthSettingEntity) = dao.upsertMonthSetting(entry)
    suspend fun deleteMonthSetting(entry: MonthSettingEntity) = dao.deleteMonthSetting(entry)

    suspend fun upsertPlannerScenario(scenario: PlannerScenarioEntity): Long = dao.upsertPlannerScenario(scenario)
    suspend fun deletePlannerScenario(id: Long) = dao.deletePlannerScenario(id)

    suspend fun upsertSavingsGoal(goal: SavingsGoalEntity): Long = dao.upsertSavingsGoal(goal)
    suspend fun deleteSavingsGoal(goal: SavingsGoalEntity) = dao.deleteSavingsGoal(goal)

    suspend fun upsertInsuranceCheck(check: InsuranceCheckEntity): Long = dao.upsertInsuranceCheck(check)
    suspend fun deleteInsuranceCheck(check: InsuranceCheckEntity) = dao.deleteInsuranceCheck(check)
    suspend fun upsertLifeProfile(profile: UserLifeProfileEntity) = dao.upsertLifeProfile(profile)

    suspend fun upsertTariffAlert(alert: TariffAlertEntity): Long = dao.upsertTariffAlert(alert)
    suspend fun deleteTariffAlert(alert: TariffAlertEntity) = dao.deleteTariffAlert(alert)
    suspend fun dismissTariffAlert(id: Long) = dao.dismissTariffAlert(id)

    suspend fun dismissTariffAlertsOf(fixedItemId: Long) {
        dao.getAllTariffAlertsOnce()
            .filter { it.fixedItemId == fixedItemId && !it.isDismissed }
            .forEach { dao.dismissTariffAlert(it.id) }
    }

    /**
     * Stores a tariff alert, updating the still visible alert for the same contract instead of adding another one –
     * otherwise every manual or monthly check listed the same "Günstigerer Tarif" again.
     */
    suspend fun upsertActiveTariffAlert(alert: TariffAlertEntity): Long {
        val existing = dao.getAllTariffAlertsOnce().firstOrNull { current ->
            !current.isDismissed && if (alert.fixedItemId != null) {
                current.fixedItemId == alert.fixedItemId
            } else {
                current.fixedItemId == null && current.title.equals(alert.title, ignoreCase = true)
            }
        }
        if (existing == null) return dao.upsertTariffAlert(alert)
        dao.upsertTariffAlert(alert.copy(id = existing.id))
        return existing.id
    }

    suspend fun upsertIouShare(share: IouShareEntity): Long = dao.upsertIouShare(share)
    suspend fun upsertIouShares(shares: List<IouShareEntity>): List<Long> = dao.upsertIouShares(shares)
    suspend fun deleteIouShare(share: IouShareEntity) = dao.deleteIouShare(share)
    suspend fun deleteIouSharesForExpense(expenseTxId: Long) = dao.deleteIouSharesForExpense(expenseTxId)

    suspend fun clearTransactionsOnly() {
        dao.clearTransactionsAndIouShares()
    }

    suspend fun clearAllAndReseed() {
        dao.clearAllAndReseedAtomically()
    }

    suspend fun getAllTariffAlertsOnce() = dao.getAllTariffAlertsOnce()

    /** Deletes a Fixposten together with its auto-generated placeholder bookings (used by undo paths). */
    suspend fun deleteFixedItemWithAutoPlaceholders(item: FixedItemEntity) {
        dao.getAllTransactionsOnce()
            .filter { it.isAutoGeneratedFixed && it.fixedItemId == item.id }
            .forEach { dao.deleteTransaction(it) }
        dao.deleteFixedItem(item)
    }

    /**
     * Automatically records due fixed-cost & fixed-income transactions for a given yearMonth
     * idempotently using a deterministic externalHash so they are never duplicated.
     */
    suspend fun ensureAutoFixedTransactionsForMonth(yearMonth: String): Int {
        // Only Fixposten that already started and whose contract hasn't ended (no retroactive bookings
        // when browsing older months, no bookings after "Laufzeit bis")
        val fixedList = dao.getFixedItemsOnce().filter { FixedItemCalculations.isFixedItemActiveInMonth(it, yearMonth) }
        if (fixedList.isEmpty()) return 0

        val accounts = dao.getAccountsOnce()
        if (accounts.isEmpty()) return 0
        // Salary and rent never land on cash by default: without a bank account only Fixposten with an own account are booked
        val defaultAccountId = CashDepositMatcher.firstNonCashAccount(accounts)?.id
        val existingHashes = dao.getAllExternalHashes().toSet()
        val existingTx = dao.getAllTransactionsOnce()

        val toInsert = mutableListOf<TransactionEntity>()

        for (fixed in fixedList) {
            val accountId = fixed.accountId ?: defaultAccountId ?: continue
            val hash = "auto_fixed_${fixed.id}_$yearMonth"
            if (existingHashes.contains(hash)) continue

            // Also avoid duplicating if user manually/CSV imported a linked tx for this fixed item in this month
            // ...or if a real (e.g. annual/quarterly) booking of this Fixposten is already spread over this month –
            // otherwise the prorated placeholder would count the same cost a second time.
            val alreadyLinkedThisMonth = existingTx.any {
                it.fixedItemId == fixed.id && (
                    it.yearMonth == yearMonth ||
                        (!it.isAutoGeneratedFixed && (
                            BookingImpactCalculations.expenseImpactForMonth(it, yearMonth) > 0L ||
                                BookingImpactCalculations.incomeImpactForMonth(it, yearMonth) > 0L
                            ))
                    )
            }
            if (alreadyLinkedThisMonth) continue

            val monthlyAmount = fixed.monthlyEquivalentCents()
            if (monthlyAmount <= 0L) continue

            // Record every month using the prorated monthly rate (or full amount for monthly items)
            val txType = if (fixed.type == FixedItemType.INCOME) {
                TransactionType.INCOME
            } else {
                TransactionType.EXPENSE
            }
            val safeDay = fixed.dayOfMonth.coerceIn(1, DateUtils.daysInMonth(yearMonth))

            toInsert.add(
                TransactionEntity(
                    merchantName = fixed.title,
                    rawPurpose = autoFixedPurpose(fixed.interval),
                    amountCents = monthlyAmount,
                    type = txType,
                    yearMonth = yearMonth,
                    dayOfMonth = safeDay,
                    dateKey = DateUtils.makeDateKey(yearMonth, safeDay),
                    accountId = accountId,
                    categoryId = fixed.categoryId,
                    fixedItemId = fixed.id,
                    allocationMode = ExpenseAllocationMode.SINGLE_MONTH,
                    spreadStartYearMonth = yearMonth,
                    spreadMonthsCount = 1,
                    externalHash = hash,
                    isAutoGeneratedFixed = true
                )
            )
        }

        if (toInsert.isNotEmpty()) {
            dao.insertTransactions(toInsert)
        }
        return toInsert.size
    }

    suspend fun restoreFullSnapshot(
        accounts: List<AccountEntity>,
        categories: List<CategoryEntity>,
        budgets: List<BudgetEntity>,
        allocations: List<BudgetAllocationEntity>,
        fixedItems: List<FixedItemEntity>,
        transactions: List<TransactionEntity>,
        rules: List<MerchantRuleEntity>,
        monthlySavings: List<MonthlySavingsEntity>,
        savingsGoals: List<SavingsGoalEntity>,
        insuranceChecks: List<InsuranceCheckEntity>,
        lifeProfile: UserLifeProfileEntity?,
        tariffAlerts: List<TariffAlertEntity> = emptyList(),
        iouShares: List<IouShareEntity> = emptyList(),
        monthSettings: List<MonthSettingEntity> = emptyList(),
        plannerScenarios: List<PlannerScenarioEntity> = emptyList()
    ) {
        dao.replaceAllData(
            accounts = accounts,
            categories = categories,
            budgets = budgets,
            allocations = allocations,
            fixedItems = fixedItems,
            transactions = transactions,
            rules = rules,
            monthlySavings = monthlySavings,
            savingsGoals = savingsGoals,
            insuranceChecks = insuranceChecks,
            lifeProfile = lifeProfile,
            tariffAlerts = tariffAlerts,
            iouShares = iouShares,
            monthSettings = monthSettings,
            plannerScenarios = plannerScenarios
        )
    }
}
