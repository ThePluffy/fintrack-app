package com.example

import android.app.Application
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.BudgetAllocationEntity
import com.example.data.model.BudgetEntity
import com.example.data.model.BudgetPeriod
import com.example.data.model.CategoryEntity
import com.example.data.model.IncomeAllocationScope
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.repository.FinanceRepository
import com.example.viewmodel.FinanzKompassViewModel
import com.example.viewmodel.SnackbarEvent
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Characterization tests of `saveCategory`: sort order, budgets following the category (renamed, recoloured, merged
 * on a period change), income scopes following a period or income change, the undo label and a full undo.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SaveCategoryCharacterizationTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    private class Env(val vm: FinanzKompassViewModel, val repo: FinanceRepository, val events: MutableList<SnackbarEvent>)

    private fun withVm(block: suspend Env.() -> Unit) = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val vm = FinanzKompassViewModel(app, dbOverride = db, runStartupSync = false)
            val events = java.util.Collections.synchronizedList(mutableListOf<SnackbarEvent>())
            val collector = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                vm.snackbarEvents.collect { events += it }
            }
            try {
                Env(vm, FinanceRepository(db.dao()), events).block()
            } finally {
                collector.cancel()
            }
        } finally {
            db.close()
        }
    }

    private suspend fun Env.dump(): String = buildString {
        repo.getCategoriesOnce().sortedBy { it.id }.forEach { appendLine(it) }
        repo.getBudgetsOnce().sortedBy { it.id }.forEach { appendLine(it) }
        repo.getBudgetAllocationsOnce().sortedBy { it.id }.forEach { appendLine(it) }
        repo.getAllTransactionsOnce().sortedBy { it.id }.forEach { appendLine(it) }
    }

    /** Waits for the next snackbar event of the background action (running the main looper for `onSaved`). */
    private suspend fun Env.awaitEvent(countBefore: Int): SnackbarEvent {
        repeat(200) {
            shadowOf(Looper.getMainLooper()).idle()
            if (events.size > countBefore) return events[countBefore]
            delay(25)
        }
        throw AssertionError("No snackbar event")
    }

    private suspend fun Env.saveAndUndo(expectedLabel: String, save: suspend () -> Unit, afterSave: suspend () -> Unit) {
        val before = dump()
        val count = events.size
        save()
        val event = awaitEvent(count)
        assertTrue(event.canUndo)
        assertEquals(expectedLabel, event.message)
        afterSave()
        vm.undoLastActionNow()
        assertEquals(before, dump())
    }

    private suspend fun Env.category(id: Long) = repo.getCategoriesOnce().single { it.id == id }
    private suspend fun Env.budget(id: Long) = repo.getBudgetsOnce().single { it.id == id }

    private fun income(categoryId: Long, scope: String = IncomeAllocationScope.MONTHLY) = TransactionEntity(
        merchantName = "Firma", amountCents = 1_000, type = TransactionType.INCOME, yearMonth = "2026-11", dayOfMonth = 1,
        dateKey = 20261101, accountId = 1, categoryId = categoryId, incomeAllocationScope = scope, createdAt = 1L
    )

    @Test
    fun `a new category goes to the end of its group, onSaved gets its id`() = withVm {
        repo.upsertCategory(CategoryEntity(name = "Essen", sortOrder = 4))
        repo.upsertCategory(CategoryEntity(name = "Gehalt", isIncome = true, sortOrder = 9))
        var savedId = -1L
        saveAndUndo(
            "Kategorie „Reisen“ (Monatsbudget) erstellt",
            { vm.saveCategory(null, " Reisen ", "flight", "#123456", isIncome = false, budgetPeriod = "QUATSCH", onSaved = { savedId = it }) }
        ) {
            val created = category(savedId)
            assertEquals("Reisen", created.name)
            assertEquals(5, created.sortOrder)
            assertEquals(BudgetPeriod.MONTHLY, created.budgetPeriod)
            assertEquals("flight", created.iconKey)
            assertEquals("#123456", created.colorHex)
            assertFalse(created.isDefault)
        }
        saveAndUndo(
            "Kategorie „Bonus“ (Jahresbudget) erstellt",
            { vm.saveCategory(null, "Bonus", "star", "#000000", isIncome = true, budgetPeriod = BudgetPeriod.ANNUAL) }
        ) {
            val created = repo.getCategoriesOnce().single { it.name == "Bonus" }
            assertEquals(10, created.sortOrder)
            assertEquals(BudgetPeriod.ANNUAL, created.budgetPeriod)
        }
        repo.getCategoriesOnce().forEach { repo.deleteCategory(it) }
        saveAndUndo(
            "Kategorie „Erste“ (Monatsbudget) erstellt",
            { vm.saveCategory(null, "Erste", "a", "#1", isIncome = false) }
        ) {
            assertEquals(0, repo.getCategoriesOnce().single().sortOrder)
        }
    }

    @Test
    fun `renaming keeps sort order and default flag and syncs name, icon and colour of the linked budgets`() = withVm {
        val id = repo.upsertCategory(CategoryEntity(name = "Essen", iconKey = "food", colorHex = "#111111", isDefault = true, sortOrder = 3))
        val sameName = repo.upsertBudget(BudgetEntity(name = "essen", categoryId = id, limitCents = 30_000, iconKey = "food", colorHex = "#111111"))
        val ownName = repo.upsertBudget(BudgetEntity(name = "Lebensmittel", categoryId = id, limitCents = 10_000, period = BudgetPeriod.ANNUAL, iconKey = "x", colorHex = "#111111"))
        val untouched = repo.upsertBudget(BudgetEntity(name = "Lebensmittel", categoryId = id, limitCents = 5_000, iconKey = "cart", colorHex = "#222222"))
        val otherCategory = repo.upsertBudget(BudgetEntity(name = "Essen", categoryId = 99, limitCents = 1_000))
        saveAndUndo(
            "Kategorie „Lebensmittel“ aktualisiert · 2 Budgets synchronisiert",
            { vm.saveCategory(category(id), "Lebensmittel", "cart", "#222222", isIncome = false) }
        ) {
            val saved = category(id)
            assertEquals(3, saved.sortOrder)
            assertTrue(saved.isDefault)
            assertEquals("Lebensmittel", budget(sameName).name)
            assertEquals("cart", budget(sameName).iconKey)
            assertEquals("#222222", budget(sameName).colorHex)
            assertEquals("Lebensmittel", budget(ownName).name)
            assertEquals(BudgetPeriod.ANNUAL, budget(ownName).period)
            assertEquals("cart", budget(ownName).iconKey)
            assertEquals("Essen", budget(otherCategory).name)
            assertEquals(5_000L, budget(untouched).limitCents)
        }
        saveAndUndo(
            "Kategorie „Essen“ aktualisiert",
            { vm.saveCategory(category(id), "Essen", "food", "#111111", isIncome = false) }
        ) {}
    }

    @Test
    fun `a period change merges the category's budgets into the first one (by period and name) and moves the allocations`() = withVm {
        val id = repo.upsertCategory(CategoryEntity(name = "Urlaub", iconKey = "sun", colorHex = "#1"))
        val first = repo.upsertBudget(BudgetEntity(name = "URLAUB", categoryId = id, limitCents = 20_000))
        val second = repo.upsertBudget(BudgetEntity(name = "Zusatz", categoryId = id, limitCents = 5_000))
        val alloc = repo.upsertBudgetAllocation(BudgetAllocationEntity(year = 2026, budgetId = second, amountCents = 700, createdAt = 1L))
        val otherAlloc = repo.upsertBudgetAllocation(BudgetAllocationEntity(year = 2026, budgetId = first, amountCents = 300, createdAt = 1L))
        saveAndUndo(
            "„Ferien“ auf Jahresbudget umgestellt · 2 Budgets angepasst",
            { vm.saveCategory(category(id), "Ferien", "plane", "#2", isIncome = false, budgetPeriod = BudgetPeriod.ANNUAL) }
        ) {
            val merged = repo.getBudgetsOnce().single()
            assertEquals(first, merged.id)
            assertEquals("Ferien", merged.name)
            assertEquals(25_000L, merged.limitCents)
            assertEquals(BudgetPeriod.ANNUAL, merged.period)
            assertEquals("plane", merged.iconKey)
            assertEquals("#2", merged.colorHex)
            assertEquals(first, repo.getBudgetAllocationsOnce().single { it.id == alloc }.budgetId)
            assertEquals(first, repo.getBudgetAllocationsOnce().single { it.id == otherAlloc }.budgetId)
            assertEquals(BudgetPeriod.ANNUAL, category(id).budgetPeriod)
        }
        repo.getBudgetsOnce().forEach { repo.deleteBudget(it) }
        saveAndUndo(
            "„Urlaub“ auf Jahresbudget umgestellt",
            { vm.saveCategory(category(id), "Urlaub", "sun", "#1", isIncome = false, budgetPeriod = BudgetPeriod.ANNUAL) }
        ) {}
    }

    @Test
    fun `an income category switched to annual moves its variable incomes to the annual scope`() = withVm {
        repo.upsertAccount(AccountEntity(id = 1, name = "Giro"))
        val id = repo.upsertCategory(CategoryEntity(name = "Bonus", isIncome = true))
        val variable = repo.upsertTransaction(income(id))
        val alreadyAnnual = repo.upsertTransaction(income(id, IncomeAllocationScope.ANNUAL))
        val withFixed = repo.upsertTransaction(income(id).copy(fixedItemId = 5))
        val withGoal = repo.upsertTransaction(income(id, IncomeAllocationScope.SAVINGS_GOAL).copy(savingsGoalId = 3))
        val expense = repo.upsertTransaction(income(id).copy(type = TransactionType.EXPENSE))
        saveAndUndo(
            "„Bonus“ auf Jahresbudget umgestellt · 1 Einnahme angepasst",
            { vm.saveCategory(category(id), "Bonus", "category", "#857AF5", isIncome = true, budgetPeriod = BudgetPeriod.ANNUAL) }
        ) {
            val scopes = repo.getAllTransactionsOnce().associate { it.id to it.incomeAllocationScope }
            assertEquals(IncomeAllocationScope.ANNUAL, scopes[variable])
            assertEquals(IncomeAllocationScope.ANNUAL, scopes[alreadyAnnual])
            assertEquals(IncomeAllocationScope.MONTHLY, scopes[withFixed])
            assertEquals(IncomeAllocationScope.SAVINGS_GOAL, scopes[withGoal])
            assertEquals(IncomeAllocationScope.MONTHLY, scopes[expense])
        }
    }

    @Test
    fun `turning an annual income category into an expense category puts its incomes back to monthly`() = withVm {
        repo.upsertAccount(AccountEntity(id = 1, name = "Giro"))
        repo.upsertCategory(CategoryEntity(name = "Miete", sortOrder = 7))
        val id = repo.upsertCategory(CategoryEntity(name = "Prämie", isIncome = true, budgetPeriod = BudgetPeriod.ANNUAL, sortOrder = 2))
        val first = repo.upsertTransaction(income(id, IncomeAllocationScope.ANNUAL))
        val second = repo.upsertTransaction(income(id, IncomeAllocationScope.ANNUAL))
        saveAndUndo(
            "Kategorie „Prämie“ aktualisiert · 2 Buchungen angepasst",
            { vm.saveCategory(category(id), "Prämie", "category", "#857AF5", isIncome = false) }
        ) {
            assertEquals(8, category(id).sortOrder)
            assertFalse(category(id).isIncome)
            assertEquals(IncomeAllocationScope.MONTHLY, repo.getAllTransactionsOnce().single { it.id == first }.incomeAllocationScope)
            assertEquals(IncomeAllocationScope.MONTHLY, repo.getAllTransactionsOnce().single { it.id == second }.incomeAllocationScope)
        }
        val expenseId = repo.upsertCategory(CategoryEntity(name = "Sonstiges"))
        repo.upsertTransaction(income(expenseId).copy(type = TransactionType.EXPENSE))
        saveAndUndo(
            "„Sonstiges“ auf Jahresbudget umgestellt",
            { vm.saveCategory(category(expenseId), "Sonstiges", "category", "#857AF5", isIncome = false, budgetPeriod = BudgetPeriod.ANNUAL) }
        ) {}
    }
}
