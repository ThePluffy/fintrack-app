package com.example.data.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.example.data.model.AccountEntity
import com.example.data.model.BudgetAllocationEntity
import com.example.data.model.BudgetEntity
import com.example.data.model.CategoryEntity
import com.example.data.model.FixedItemEntity
import com.example.data.model.InsuranceCheckEntity
import com.example.data.model.IouShareEntity
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.MonthSettingEntity
import com.example.data.model.MonthlySavingsEntity
import com.example.data.model.PlannerScenarioEntity
import com.example.data.model.SavingsGoalEntity
import com.example.data.model.TariffAlertEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.UserLifeProfileEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface FinanzKompassDao {
    // Accounts
    @Query("SELECT * FROM accounts ORDER BY sortOrder ASC, id ASC")
    fun observeAccounts(): Flow<List<AccountEntity>>

    @Query("SELECT * FROM accounts ORDER BY sortOrder ASC, id ASC")
    suspend fun getAccountsOnce(): List<AccountEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAccount(account: AccountEntity): Long

    @Delete
    suspend fun deleteAccount(account: AccountEntity)

    @Query("DELETE FROM accounts")
    suspend fun clearAccounts()

    // Categories
    @Query("SELECT * FROM categories ORDER BY isIncome ASC, sortOrder ASC, name ASC")
    fun observeCategories(): Flow<List<CategoryEntity>>

    @Query("SELECT * FROM categories ORDER BY isIncome ASC, sortOrder ASC, name ASC")
    suspend fun getCategoriesOnce(): List<CategoryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCategory(category: CategoryEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCategories(categories: List<CategoryEntity>)

    @Delete
    suspend fun deleteCategory(category: CategoryEntity)

    @Query("DELETE FROM categories")
    suspend fun clearCategories()

    @Query("UPDATE transactions SET categoryId = :newCategoryId WHERE categoryId = :oldCategoryId")
    suspend fun reassignTransactionsCategory(oldCategoryId: Long, newCategoryId: Long)

    @Query("UPDATE fixed_items SET categoryId = :newCategoryId WHERE categoryId = :oldCategoryId")
    suspend fun reassignFixedItemsCategory(oldCategoryId: Long, newCategoryId: Long)

    @Query("UPDATE merchant_rules SET categoryId = :newCategoryId WHERE categoryId = :oldCategoryId")
    suspend fun reassignMerchantRulesCategory(oldCategoryId: Long, newCategoryId: Long)

    @Query("UPDATE budget_allocations SET budgetId = :newBudgetId WHERE budgetId = :oldBudgetId")
    suspend fun reassignBudgetAllocations(oldBudgetId: Long, newBudgetId: Long)

    @Transaction
    suspend fun deleteCategoryAndReassign(category: CategoryEntity, targetCategoryId: Long) {
        if (category.id == targetCategoryId) return
        reassignTransactionsCategory(category.id, targetCategoryId)
        reassignFixedItemsCategory(category.id, targetCategoryId)
        reassignMerchantRulesCategory(category.id, targetCategoryId)

        val targetCategory = getCategoriesOnce().firstOrNull { it.id == targetCategoryId }
        val allBudgets = getBudgetsOnce()
        val oldBudgets = allBudgets.filter { it.categoryId == category.id }
        val targetBudgetsByPeriod = allBudgets
            .filter { it.categoryId == targetCategoryId }
            .associateBy { it.period }
            .toMutableMap()

        for (oldBudget in oldBudgets) {
            val targetPeriod = targetCategory?.budgetPeriod ?: oldBudget.period
            val existingTarget = targetBudgetsByPeriod[targetPeriod]
            if (existingTarget != null) {
                val merged = existingTarget.copy(limitCents = existingTarget.limitCents + oldBudget.limitCents)
                upsertBudget(merged)
                targetBudgetsByPeriod[targetPeriod] = merged
                reassignBudgetAllocations(oldBudget.id, existingTarget.id)
                deleteBudget(oldBudget)
            } else {
                val moved = oldBudget.copy(categoryId = targetCategoryId, period = targetPeriod)
                upsertBudget(moved)
                targetBudgetsByPeriod[targetPeriod] = moved
            }
        }

        deleteCategory(category)
    }

    // Budgets
    @Query("SELECT * FROM budgets ORDER BY period ASC, name ASC")
    fun observeBudgets(): Flow<List<BudgetEntity>>

    @Query("SELECT * FROM budgets ORDER BY period ASC, name ASC")
    suspend fun getBudgetsOnce(): List<BudgetEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBudget(budget: BudgetEntity): Long

    @Delete
    suspend fun deleteBudget(budget: BudgetEntity)

    @Query("DELETE FROM budgets")
    suspend fun clearBudgets()

    // Budget Allocations (Partial allocation from Free Year Money)
    @Query("SELECT * FROM budget_allocations ORDER BY createdAt DESC")
    fun observeBudgetAllocations(): Flow<List<BudgetAllocationEntity>>

    @Query("SELECT * FROM budget_allocations ORDER BY createdAt DESC")
    suspend fun getBudgetAllocationsOnce(): List<BudgetAllocationEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBudgetAllocation(allocation: BudgetAllocationEntity): Long

    @Delete
    suspend fun deleteBudgetAllocation(allocation: BudgetAllocationEntity)

    @Query("DELETE FROM budget_allocations")
    suspend fun clearBudgetAllocations()

    // Fixed Items
    @Query("SELECT * FROM fixed_items ORDER BY type DESC, title ASC")
    fun observeFixedItems(): Flow<List<FixedItemEntity>>

    @Query("SELECT * FROM fixed_items ORDER BY type DESC, title ASC")
    suspend fun getFixedItemsOnce(): List<FixedItemEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFixedItem(item: FixedItemEntity): Long

    @Update
    suspend fun updateFixedItem(item: FixedItemEntity)

    @Delete
    suspend fun deleteFixedItem(item: FixedItemEntity)

    @Query("DELETE FROM fixed_items")
    suspend fun clearFixedItems()

    // Transactions
    @Query("SELECT * FROM transactions ORDER BY dateKey DESC, id DESC")
    fun observeAllTransactions(): Flow<List<TransactionEntity>>

    @Query("SELECT * FROM transactions ORDER BY dateKey DESC, id DESC")
    suspend fun getAllTransactionsOnce(): List<TransactionEntity>

    @Query("SELECT * FROM transactions WHERE id = :id LIMIT 1")
    suspend fun getTransactionById(id: Long): TransactionEntity?

    @Query("SELECT externalHash FROM transactions WHERE externalHash IS NOT NULL")
    suspend fun getAllExternalHashes(): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTransaction(tx: TransactionEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTransactions(txs: List<TransactionEntity>): List<Long>

    @Delete
    suspend fun deleteTransaction(tx: TransactionEntity)

    @Query("DELETE FROM transactions WHERE id = :id")
    suspend fun deleteTransactionById(id: Long)

    @Query("DELETE FROM transactions")
    suspend fun clearTransactions()

    // Merchant Rules
    @Query("SELECT * FROM merchant_rules ORDER BY pattern ASC")
    fun observeMerchantRules(): Flow<List<MerchantRuleEntity>>

    @Query("SELECT * FROM merchant_rules ORDER BY pattern ASC")
    suspend fun getMerchantRulesOnce(): List<MerchantRuleEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMerchantRule(rule: MerchantRuleEntity): Long

    @Delete
    suspend fun deleteMerchantRule(rule: MerchantRuleEntity)

    @Query("DELETE FROM merchant_rules")
    suspend fun clearMerchantRules()

    // Monthly Savings
    @Query("SELECT * FROM monthly_savings ORDER BY yearMonth DESC")
    fun observeMonthlySavings(): Flow<List<MonthlySavingsEntity>>

    @Query("SELECT * FROM monthly_savings ORDER BY yearMonth DESC")
    suspend fun getMonthlySavingsOnce(): List<MonthlySavingsEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMonthlySavings(entry: MonthlySavingsEntity)

    @Query("DELETE FROM monthly_savings WHERE yearMonth = :yearMonth")
    suspend fun deleteMonthlySavings(yearMonth: String)

    @Query("DELETE FROM monthly_savings")
    suspend fun clearMonthlySavings()

    // Month settings
    @Query("SELECT * FROM month_settings ORDER BY yearMonth ASC")
    fun observeMonthSettings(): Flow<List<MonthSettingEntity>>

    @Query("SELECT * FROM month_settings ORDER BY yearMonth ASC")
    suspend fun getMonthSettingsOnce(): List<MonthSettingEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMonthSetting(entry: MonthSettingEntity)

    @Delete
    suspend fun deleteMonthSetting(entry: MonthSettingEntity)

    @Query("DELETE FROM month_settings")
    suspend fun clearMonthSettings()

    // Planner scenarios
    @Query("SELECT * FROM planner_scenarios ORDER BY name COLLATE NOCASE ASC")
    fun observePlannerScenarios(): Flow<List<PlannerScenarioEntity>>

    @Query("SELECT * FROM planner_scenarios ORDER BY name COLLATE NOCASE ASC")
    suspend fun getPlannerScenariosOnce(): List<PlannerScenarioEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPlannerScenario(scenario: PlannerScenarioEntity): Long

    @Query("DELETE FROM planner_scenarios WHERE id = :id")
    suspend fun deletePlannerScenario(id: Long)

    @Query("DELETE FROM planner_scenarios")
    suspend fun clearPlannerScenarios()

    // Savings Goals
    @Query("SELECT * FROM savings_goals ORDER BY id ASC")
    fun observeSavingsGoals(): Flow<List<SavingsGoalEntity>>

    @Query("SELECT * FROM savings_goals ORDER BY id ASC")
    suspend fun getSavingsGoalsOnce(): List<SavingsGoalEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSavingsGoal(goal: SavingsGoalEntity): Long

    @Delete
    suspend fun deleteSavingsGoal(goal: SavingsGoalEntity)

    @Query("DELETE FROM savings_goals")
    suspend fun clearSavingsGoals()

    // Insurance Checks
    @Query("SELECT * FROM insurance_checks ORDER BY id ASC")
    fun observeInsuranceChecks(): Flow<List<InsuranceCheckEntity>>

    @Query("SELECT * FROM insurance_checks ORDER BY id ASC")
    suspend fun getInsuranceChecksOnce(): List<InsuranceCheckEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertInsuranceCheck(check: InsuranceCheckEntity): Long

    @Delete
    suspend fun deleteInsuranceCheck(check: InsuranceCheckEntity)

    @Query("DELETE FROM insurance_checks")
    suspend fun clearInsuranceChecks()

    // User Life Profile
    @Query("SELECT * FROM user_life_profile WHERE id = 1 LIMIT 1")
    fun observeLifeProfile(): Flow<UserLifeProfileEntity?>

    @Query("SELECT * FROM user_life_profile WHERE id = 1 LIMIT 1")
    suspend fun getLifeProfileOnce(): UserLifeProfileEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLifeProfile(profile: UserLifeProfileEntity)

    @Query("DELETE FROM user_life_profile")
    suspend fun clearLifeProfile()

    // Tariff Alerts
    @Query("SELECT * FROM tariff_alerts WHERE isDismissed = 0 ORDER BY createdAt DESC")
    fun observeActiveTariffAlerts(): Flow<List<TariffAlertEntity>>

    @Query("SELECT * FROM tariff_alerts ORDER BY createdAt DESC")
    suspend fun getAllTariffAlertsOnce(): List<TariffAlertEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTariffAlert(alert: TariffAlertEntity): Long

    @Query("UPDATE tariff_alerts SET isDismissed = 1 WHERE id = :id")
    suspend fun dismissTariffAlert(id: Long)

    @Delete
    suspend fun deleteTariffAlert(alert: TariffAlertEntity)

    @Query("DELETE FROM tariff_alerts")
    suspend fun clearTariffAlerts()

    // IOU shares (verliehenes Geld)
    @Query("SELECT * FROM iou_shares ORDER BY isSettled ASC, createdAt DESC, id ASC")
    fun observeIouShares(): Flow<List<IouShareEntity>>

    @Query("SELECT * FROM iou_shares ORDER BY isSettled ASC, createdAt DESC, id ASC")
    suspend fun getIouSharesOnce(): List<IouShareEntity>

    @Query("SELECT * FROM iou_shares WHERE expenseTransactionId = :expenseTxId ORDER BY id ASC")
    suspend fun getIouSharesForExpenseOnce(expenseTxId: Long): List<IouShareEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertIouShare(share: IouShareEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertIouShares(shares: List<IouShareEntity>): List<Long>

    @Delete
    suspend fun deleteIouShare(share: IouShareEntity)

    @Query("DELETE FROM iou_shares WHERE expenseTransactionId = :expenseTxId")
    suspend fun deleteIouSharesForExpense(expenseTxId: Long)

    @Query("DELETE FROM iou_shares")
    suspend fun clearIouShares()

    /** One transaction: an abort in between must not leave the bookings without their IOU shares. */
    @Transaction
    suspend fun clearTransactionsAndIouShares() {
        clearIouShares()
        clearTransactions()
    }

    @Transaction
    suspend fun clearAllTablesData() {
        clearIouShares()
        clearTransactions()
        clearBudgetAllocations()
        clearBudgets()
        clearFixedItems()
        clearMerchantRules()
        clearMonthlySavings()
        clearMonthSettings()
        clearPlannerScenarios()
        clearSavingsGoals()
        clearInsuranceChecks()
        clearLifeProfile()
        clearTariffAlerts()
        clearAccounts()
        clearCategories()
    }

    /**
     * Atomically wipes all tables and re-seeds defaults. If anything fails, the old data stays untouched.
     */
    @Transaction
    suspend fun clearAllAndReseedAtomically() {
        clearAllTablesData()
        AppDatabase.seedDefaultsIfEmpty(this)
    }

    /**
     * Atomically replaces the complete database content (backup restore / undo of a full reset).
     * Runs in ONE transaction so a failure half-way can never leave the user with partially deleted data.
     */
    @Transaction
    suspend fun replaceAllData(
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
        tariffAlerts: List<TariffAlertEntity>,
        iouShares: List<IouShareEntity> = emptyList(),
        monthSettings: List<MonthSettingEntity> = emptyList(),
        plannerScenarios: List<PlannerScenarioEntity> = emptyList()
    ) {
        clearAllTablesData()
        accounts.forEach { upsertAccount(it) }
        categories.forEach { upsertCategory(it) }
        budgets.forEach { upsertBudget(it) }
        allocations.forEach { upsertBudgetAllocation(it) }
        fixedItems.forEach { upsertFixedItem(it) }
        if (transactions.isNotEmpty()) insertTransactions(transactions)
        if (iouShares.isNotEmpty()) upsertIouShares(iouShares)
        rules.forEach { upsertMerchantRule(it) }
        monthlySavings.forEach { upsertMonthlySavings(it) }
        savingsGoals.forEach { upsertSavingsGoal(it) }
        insuranceChecks.forEach { upsertInsuranceCheck(it) }
        if (lifeProfile != null) upsertLifeProfile(lifeProfile)
        tariffAlerts.forEach { upsertTariffAlert(it) }
        monthSettings.forEach { upsertMonthSetting(it) }
        plannerScenarios.forEach { upsertPlannerScenario(it) }
        AppDatabase.seedDefaultsIfEmpty(this)
    }
}
