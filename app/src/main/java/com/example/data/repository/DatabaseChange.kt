package com.example.data.repository

/** The rows to put back were changed (or are needed) by something newer: putting them back would lose that. */
class DataChangedMeanwhileException : Exception("Rows changed meanwhile")

/** Every row a block of writes added, changed or removed, see [DatabaseChangeRecorder]. */
class DatabaseChange internal constructor(private val tables: List<TableChange<*>>) {

    /**
     * Puts all rows back to how they were before the recorded writes. Only call it inside one database transaction:
     * it throws [DataChangedMeanwhileException] when one of the rows is no longer as the recorded writes left it.
     */
    suspend fun revert() = tables.forEach { it.revert() }
}

/** How to read and write one table; [key] is its primary key. */
internal class RecordedTable<T : Any>(
    val key: (T) -> Any,
    val load: suspend () -> List<T>,
    val delete: suspend (T) -> Unit,
    val save: suspend (List<T>) -> Unit
) {
    /** Reads the table now; the returned function compares that with the table at the time it is called. */
    suspend fun startRecording(): suspend () -> TableChange<T> {
        val before = load().associateBy(key)
        return {
            val after = load().associateBy(key)
            TableChange(this, (before.keys + after.keys).filter { before[it] != after[it] }.map { before[it] to after[it] })
        }
    }
}

/** [rows]: each changed row before and after; null means it did not exist. */
internal class TableChange<T : Any>(private val table: RecordedTable<T>, private val rows: List<Pair<T?, T?>>) {

    suspend fun revert() {
        if (rows.isEmpty()) return
        val now = table.load().associateBy(table.key)
        val isUntouched = rows.all { (before, after) -> now[table.key((before ?: after)!!)] == after }
        if (!isUntouched) throw DataChangedMeanwhileException()
        rows.forEach { (before, after) -> if (before == null) table.delete(after!!) }
        table.save(rows.mapNotNull { (before, _) -> before })
    }
}

/**
 * Finds out what a block of writes changed in the database by comparing all tables before and after it. This way the
 * undo steps of all features can be redone without each of them describing its redo.
 */
class DatabaseChangeRecorder(private val repository: FinanceRepository) {

    private val tables: List<RecordedTable<*>> = with(repository) {
        listOf(
            RecordedTable({ it.id }, ::getAccountsOnce, ::deleteAccount) { rows -> rows.forEach { upsertAccount(it) } },
            RecordedTable({ it.id }, ::getCategoriesOnce, ::deleteCategory) { rows -> upsertCategories(rows) },
            RecordedTable({ it.id }, ::getBudgetsOnce, ::deleteBudget) { rows -> rows.forEach { upsertBudget(it) } },
            RecordedTable({ it.id }, ::getBudgetAllocationsOnce, ::deleteBudgetAllocation) { rows ->
                rows.forEach { upsertBudgetAllocation(it) }
            },
            RecordedTable({ it.id }, ::getFixedItemsOnce, ::deleteFixedItem) { rows -> rows.forEach { upsertFixedItem(it) } },
            RecordedTable({ it.id }, ::getAllTransactionsOnce, ::deleteTransaction) { rows -> insertTransactions(rows) },
            RecordedTable({ it.id }, ::getIouSharesOnce, ::deleteIouShare) { rows -> upsertIouShares(rows) },
            RecordedTable({ it.id }, ::getMerchantRulesOnce, ::deleteMerchantRule) { rows -> rows.forEach { upsertMerchantRule(it) } },
            RecordedTable({ it.yearMonth }, ::getMonthlySavingsOnce, { deleteMonthlySavings(it.yearMonth) }) { rows ->
                rows.forEach { upsertMonthlySavings(it) }
            },
            RecordedTable({ it.yearMonth }, ::getMonthSettingsOnce, ::deleteMonthSetting) { rows -> rows.forEach { upsertMonthSetting(it) } },
            RecordedTable({ it.id }, ::getPlannerScenariosOnce, { deletePlannerScenario(it.id) }) { rows ->
                rows.forEach { upsertPlannerScenario(it) }
            },
            RecordedTable({ it.id }, ::getSavingsGoalsOnce, ::deleteSavingsGoal) { rows -> rows.forEach { upsertSavingsGoal(it) } },
            RecordedTable({ it.id }, ::getInsuranceChecksOnce, ::deleteInsuranceCheck) { rows -> rows.forEach { upsertInsuranceCheck(it) } },
            RecordedTable({ it.id }, ::getAllTariffAlertsOnce, ::deleteTariffAlert) { rows -> rows.forEach { upsertTariffAlert(it) } },
            // One row that always exists for the app (default when missing), so it is never deleted
            RecordedTable({ it.id }, { listOf(getLifeProfileOnce()) }, { }) { rows -> rows.forEach { upsertLifeProfile(it) } }
        )
    }

    /** Runs [block] in one database transaction and returns everything it changed there. */
    suspend fun record(block: suspend () -> Unit): DatabaseChange = repository.atomically {
        val recordings = tables.map { it.startRecording() }
        block()
        DatabaseChange(recordings.map { finish -> finish() })
    }

    /** Reverts [change] completely or, with a [DataChangedMeanwhileException], not at all. */
    suspend fun revert(change: DatabaseChange) = repository.atomically {
        val accountsBefore = repository.getAccountsOnce()
        change.revert()
        // A booking that arrived meanwhile must not lose its account: it would vanish from the balances but still
        // count in the budgets
        val deletedIds = accountsBefore.map { it.id }.toSet() - repository.getAccountsOnce().map { it.id }.toSet()
        if (deletedIds.isNotEmpty() &&
            repository.getAllTransactionsOnce().any { it.accountId in deletedIds || it.transferAccountId in deletedIds }
        ) {
            throw DataChangedMeanwhileException()
        }
    }
}
