package com.example

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.AccountType
import com.example.data.model.BillingInterval
import com.example.data.model.ExpenseAllocationMode
import com.example.data.model.FixedItemEntity
import com.example.data.model.FixedItemType
import com.example.data.model.IncomeAllocationScope
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.repository.FinanceRepository
import com.example.domain.AccountBalanceCalculations
import com.example.domain.CashDepositMatcher
import com.example.domain.DateUtils
import com.example.ui.screens.shouldStartOnboarding
import com.example.viewmodel.FinanzKompassViewModel
import com.example.viewmodel.TransactionSplitSpec
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * "Bargeld" exists from the start: created once for new and existing installs, never brought back after it was deleted,
 * and never used in place of a bank account (setup wizard, transfers, Fixposten, deleting an account).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DefaultCashAccountTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    private class Env(val vm: FinanzKompassViewModel, val repo: FinanceRepository) {
        /** What an app start does with the stored data. */
        suspend fun startApp() = vm.prepareStoredDefaults()
        suspend fun accounts() = repo.getAccountsOnce()
        suspend fun cash() = accounts().single(CashDepositMatcher::isCashAccount)
        suspend fun balanceOf(account: AccountEntity) = AccountBalanceCalculations
            .computeAccountBalances(accounts(), repo.getAllTransactionsOnce())
            .single { it.account.id == account.id }.balanceCents
        suspend fun wizardStarts() = shouldStartOnboarding(
            vm.preferences.getSettingsOnce().onboardingDone, accounts(), repo.getAllTransactionsOnce()
        )
    }

    private fun withVm(block: suspend Env.() -> Unit) = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val vm = FinanzKompassViewModel(app, dbOverride = db, runStartupSync = false)
            vm.preferences.clearAll()
            try {
                Env(vm, FinanceRepository(db.dao())).block()
            } finally {
                vm.preferences.clearAll()
            }
        } finally {
            db.close()
        }
    }

    private suspend fun waitUntil(what: String, condition: suspend () -> Boolean) {
        repeat(200) {
            if (condition()) return
            delay(25)
        }
        throw AssertionError("Timeout: $what")
    }

    private fun booking(
        accountId: Long,
        cents: Long = 1_000,
        type: String = TransactionType.EXPENSE,
        transferTo: Long? = null,
        hidden: Boolean = false
    ) = TransactionEntity(
        merchantName = "X", amountCents = cents, type = type, yearMonth = "2026-11", dayOfMonth = 3, dateKey = 20261103,
        accountId = accountId, transferAccountId = transferTo, isHidden = hidden
    )

    private suspend fun Env.save(
        accountId: Long,
        type: String,
        transferTo: Long? = null,
        cents: Long = 2_000,
        existing: TransactionEntity? = null,
        split: TransactionSplitSpec? = null
    ) = vm.saveTransactionNow(
        existing = existing, merchantInput = existing?.merchantName ?: "Kiosk", rawPurpose = "", amountCents = cents,
        type = type, yearMonth = "2026-11", dayOfMonth = 10, accountId = accountId, categoryId = null,
        allocationMode = ExpenseAllocationMode.SINGLE_MONTH, spreadMonthsCount = 1,
        incomeAllocationScope = IncomeAllocationScope.MONTHLY, fixedItemId = null, rememberMerchantRule = false,
        transferAccountId = transferTo, splitSpec = split
    )

    private fun splitOff(type: String) = TransactionSplitSpec(
        splitAmountCents = 500, splitType = type, splitMerchantName = "", splitCategoryId = null, splitTransferTargetAccountId = null
    )

    // --- Creating it once ---------------------------------------------------------------------------------------

    @Test
    fun `deleted cash stays deleted on restart but a reset brings it back`() = withVm {
        startApp()
        repo.upsertAccount(AccountEntity(name = "Giro"))
        // Below the bank accounts, also those added later
        assertEquals(listOf("Giro", "Bargeld"), accounts().map { it.name })

        repo.deleteAccount(cash())
        startApp()
        assertEquals(listOf("Giro"), accounts().map { it.name })

        vm.deleteEverythingAndResetNow()
        assertEquals("Bargeld", accounts().single().name)
    }

    @Test
    fun `cash deleted after the full reset does not come back`() = withVm {
        startApp()
        vm.resetAppCompletelyNow()
        assertEquals("Bargeld", accounts().single().name)
        assertTrue(wizardStarts())

        repo.upsertAccount(AccountEntity(name = "Giro"))
        repo.deleteAccount(cash())
        startApp()
        assertEquals(listOf("Giro"), accounts().map { it.name })
    }

    @Test
    fun `existing install without cash gets it exactly once`() = withVm {
        // Data from an older version: everything is there except cash and the marker
        repo.initializeDefaults()
        repo.deleteAccount(cash())
        repo.upsertAccount(AccountEntity(name = "Giro"))

        startApp()
        startApp()
        assertEquals(listOf("Giro", "Bargeld"), accounts().map { it.name })
        assertEquals(0L, balanceOf(cash()))

        repo.deleteAccount(cash())
        startApp()
        assertEquals(listOf("Giro"), accounts().map { it.name })
    }

    @Test
    fun `existing install with cash gets no second one and none after deleting it`() = withVm {
        repo.initializeDefaults()
        repo.deleteAccount(cash())
        repo.upsertAccount(AccountEntity(name = "Giro"))
        // Recognised by its name, as the withdrawals do
        val own = AccountEntity(name = "Mein Bargeld", initialBalanceCents = 4_000)
        val ownId = repo.upsertAccount(own)

        startApp()
        assertEquals(listOf("Giro", "Mein Bargeld"), accounts().map { it.name })

        repo.deleteAccount(own.copy(id = ownId))
        startApp()
        assertEquals(listOf("Giro"), accounts().map { it.name })
    }

    @Test
    fun `restoring a backup adds no account`() = withVm {
        startApp()
        vm.restoreFromJsonBackupNow(
            """{"version":1,"accounts":[{"id":1,"name":"Giro"}],"categories":[],"transactions":[]}"""
        )
        assertEquals(listOf("Giro"), accounts().map { it.name })
        assertTrue(repo.getCategoriesOnce().isNotEmpty())
        startApp()
        assertEquals(listOf("Giro"), accounts().map { it.name })
    }

    // --- Setup wizard -------------------------------------------------------------------------------------------

    @Test
    fun `untouched means no booking, no starting balance and no typed balance`() {
        val cash = CashDepositMatcher.newDefaultCashAccount().copy(id = 1)
        fun untouched(account: AccountEntity, vararg tx: TransactionEntity) =
            CashDepositMatcher.isUntouchedCashAccount(account, tx.toList())

        assertTrue(untouched(cash))
        assertTrue(untouched(cash, booking(accountId = 2)))
        assertFalse(untouched(cash.copy(initialBalanceCents = 100)))
        // Typed as 0 € on purpose
        assertFalse(untouched(cash.copy(balanceAnchorCents = 0)))
        assertFalse(untouched(cash, booking(accountId = 1)))
        assertFalse(untouched(cash, booking(accountId = 1, hidden = true)))
        assertFalse(untouched(cash, booking(accountId = 2, type = TransactionType.TRANSFER, transferTo = 1)))
        assertFalse(untouched(AccountEntity(id = 1, name = "Giro")))
    }

    @Test
    fun `wizard starts despite untouched cash but not once an amount is typed there`() = withVm {
        startApp()
        assertTrue(wizardStarts())

        vm.addOnboardingAccount("Bargeld", AccountType.CASH, 5_000, "payments", "#10B981")
        waitUntil("cash updated") { cash().balanceAnchorCents == 5_000L }
        assertFalse(wizardStarts())
        startApp()
        assertTrue(vm.preferences.getSettingsOnce().onboardingDone)
    }

    @Test
    fun `cash chosen in the wizard fills the untouched account`() = withVm {
        startApp()
        val before = cash()
        vm.addOnboardingAccount("Geldbeutel", AccountType.CASH, 5_000, "payments", "#10B981")
        waitUntil("cash updated") { cash().name == "Geldbeutel" }
        assertEquals(before.id, accounts().single().id)
        assertEquals(5_000L, balanceOf(cash()))

        vm.undoLastActionNow()
        assertEquals(before, accounts().single())
    }

    @Test
    fun `restarted wizard keeps name and balance of cash in use`() = withVm {
        startApp()
        val used = cash().copy(name = "Geldbeutel", balanceAnchorCents = 7_500, balanceAnchorDateKey = DateUtils.currentDateKey())
        repo.upsertAccount(used)

        // Chosen without an amount, which counts as 0 €
        vm.addOnboardingAccount("Bargeld", AccountType.CASH, 0, "payments", "#10B981")
        waitUntil("second cash account") { accounts().size == 2 }
        assertEquals(used, accounts().single { it.id == used.id })
        assertEquals(7_500L, balanceOf(used))
        assertEquals("Bargeld", accounts().single { it.id != used.id }.name)
    }

    // --- Transfers without a second account ---------------------------------------------------------------------

    @Test
    fun `with cash only a withdrawal is neither saved nor turned into an expense`() = withVm {
        startApp()
        val cash = cash()
        save(cash.id, TransactionType.TRANSFER, transferTo = cash.id)
        save(cash.id, TransactionType.TRANSFER, transferTo = null)
        save(cash.id, TransactionType.EXPENSE, split = splitOff(TransactionType.TRANSFER))
        assertTrue(repo.getAllTransactionsOnce().isEmpty())

        save(cash.id, TransactionType.EXPENSE)
        save(cash.id, TransactionType.INCOME, cents = 5_000)
        assertEquals(
            setOf(TransactionType.EXPENSE, TransactionType.INCOME),
            repo.getAllTransactionsOnce().map { it.type }.toSet()
        )
        assertEquals(3_000L, balanceOf(cash))

        save(cash.id, TransactionType.EXPENSE, split = splitOff(TransactionType.EXPENSE))
        assertEquals(1_000L, balanceOf(cash))
    }

    @Test
    fun `with a bank account a withdrawal is saved as transfer`() = withVm {
        startApp()
        val giro = repo.upsertAccount(AccountEntity(name = "Giro", initialBalanceCents = 10_000))
        save(giro, TransactionType.TRANSFER, transferTo = cash().id)
        assertEquals(TransactionType.TRANSFER, repo.getAllTransactionsOnce().single().type)
        assertEquals(2_000L, balanceOf(cash()))
    }

    @Test
    fun `the receiving side of a transfer stays editable with cash only`() = withVm {
        startApp()
        val cash = cash()
        val id = repo.upsertTransaction(booking(cash.id, type = TransactionType.TRANSFER))
        val received = repo.getAllTransactionsOnce().single { it.id == id }
        save(cash.id, TransactionType.TRANSFER, cents = 1_500, existing = received)
        val saved = repo.getAllTransactionsOnce().single()
        assertEquals(TransactionType.TRANSFER, saved.type)
        assertEquals(1_500L, saved.amountCents)
    }

    @Test
    fun `the booking dialog refuses a transfer only while cash is the only account`() {
        val cash = CashDepositMatcher.newDefaultCashAccount().copy(id = 1)
        val giro = AccountEntity(id = 2, name = "Giro")
        fun refused(type: String, accounts: List<AccountEntity>, accountId: Long? = 1, target: Long? = null, existing: TransactionEntity? = null) =
            CashDepositMatcher.isTransferWithoutSecondAccount(type, existing, accountId, target, accounts)

        assertTrue(refused(TransactionType.TRANSFER, listOf(cash)))
        // Template "Geld abheben" without a bank account: no source, cash as target
        assertTrue(refused(TransactionType.TRANSFER, listOf(cash), accountId = null, target = 1))
        assertFalse(refused(TransactionType.EXPENSE, listOf(cash)))
        assertFalse(refused(TransactionType.INCOME, listOf(cash)))
        assertFalse(refused(TransactionType.TRANSFER, listOf(giro, cash)))
        // "Bargeld" is created on demand
        assertFalse(refused(TransactionType.TRANSFER, listOf(giro), accountId = 2))
        val received = booking(accountId = 1, type = TransactionType.TRANSFER)
        assertFalse(refused(TransactionType.TRANSFER, listOf(cash), existing = received))
        assertTrue(refused(TransactionType.TRANSFER, listOf(cash), target = 1, existing = received))
    }

    // --- Never the default account ------------------------------------------------------------------------------

    @Test
    fun `cash is never the default account, so deleting the only bank account preselects nothing`() {
        val cash = AccountEntity(id = 1, name = "Bargeld", accountType = AccountType.CASH, sortOrder = 0)
        val giro = AccountEntity(id = 2, name = "Giro", sortOrder = 1)
        assertNull(CashDepositMatcher.firstNonCashAccount(listOf(cash)))
        assertNull(CashDepositMatcher.firstNonCashAccount(emptyList()))
        assertEquals(giro, CashDepositMatcher.firstNonCashAccount(listOf(cash, giro)))
    }

    @Test
    fun `fixed items go to the first bank account and to cash only when chosen`() = withVm {
        startApp()
        val month = DateUtils.currentYearMonth()
        val rent = repo.upsertFixedItem(FixedItemEntity(title = "Miete", type = FixedItemType.EXPENSE, amountCents = 50_000))
        val cleaning = repo.upsertFixedItem(
            FixedItemEntity(title = "Putzhilfe", type = FixedItemType.EXPENSE, amountCents = 4_000, accountId = cash().id)
        )

        assertEquals(1, repo.ensureAutoFixedTransactionsForMonth(month))
        assertEquals(cleaning, repo.getAllTransactionsOnce().single().fixedItemId)
        assertEquals(cash().id, repo.getAllTransactionsOnce().single().accountId)

        // The rent follows as soon as there is a bank account
        val giro = repo.upsertAccount(AccountEntity(name = "Giro"))
        assertEquals(1, repo.ensureAutoFixedTransactionsForMonth(month))
        assertEquals(giro, repo.getAllTransactionsOnce().single { it.fixedItemId == rent }.accountId)
    }

    @Test
    fun `an adopted insurance gets no account while there is only cash`() = withVm {
        startApp()
        vm.adoptInsuranceAsFixedItem(repo.getInsuranceChecksOnce().first(), 6_000, BillingInterval.MONTHLY, "")
        waitUntil("fixed item stored") { repo.getFixedItemsOnce().isNotEmpty() }
        assertNull(repo.getFixedItemsOnce().single().accountId)
    }
}
