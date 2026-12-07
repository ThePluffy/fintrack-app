package com.example

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import androidx.compose.runtime.saveable.SaverScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.bank.SecretBox
import com.example.data.db.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.BillingInterval
import com.example.data.model.BudgetEntity
import com.example.data.model.CategoryEntity
import com.example.data.model.FixedItemEntity
import com.example.data.model.FixedItemType
import com.example.data.model.IouShareEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.prefs.UserPreferencesRepository
import com.example.data.repository.FinanceRepository
import com.example.domain.DateUtils
import com.example.system.AppErrorLogger
import com.example.system.BudgetAlerts
import com.example.ui.screens.OnboardingFixedDraft
import com.example.viewmodel.FinanzKompassViewModel
import java.io.File
import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Regression tests for the bugs found in the audit of December 2026 (storage, settings and system services). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AuditFixesBTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun <T> withVm(block: suspend (FinanzKompassViewModel, FinanceRepository, AppDatabase) -> T): T = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        val vm = FinanzKompassViewModel(app, dbOverride = db, runStartupSync = false)
        try {
            block(vm, FinanceRepository(db.dao()), db)
        } finally {
            vm.preferences.clearAll()
            db.close()
        }
    }

    // --- 1: a broken backup file never ends up in the error log or the snackbar -----------------------------

    @Test
    fun `a broken backup file does not put its content into the log or the snackbar`() = withVm { vm, repo, _ ->
        val logFile = File.createTempFile("fk_error_log_b", ".tsv")
        val messages = Collections.synchronizedList(mutableListOf<String>())
        val collector = CoroutineScope(Dispatchers.Unconfined).launch { vm.snackbarEvents.collect { messages += it.message } }
        try {
            AppErrorLogger.initForFile(logFile)
            AppErrorLogger.clearAll()
            repo.upsertAccount(AccountEntity(name = "Giro"))

            // Cut off in the middle (aborted download) and valid JSON of the wrong shape
            vm.restoreFromJsonBackupNow("{\"accounts\":[{\"name\":\"GEHEIMHAENDLER\"")
            vm.restoreFromJsonBackupNow("[ {\"x\":\"GEHEIMHAENDLER\"} ]")

            val logs = AppErrorLogger.logs.value
            assertEquals(2, logs.size)
            assertTrue(logs.none { "GEHEIMHAENDLER" in it.message || "GEHEIMHAENDLER" in it.details })
            assertEquals(2, messages.count { it.startsWith("Backup-Import fehlgeschlagen") })
            assertTrue(messages.none { "GEHEIMHAENDLER" in it })
            assertEquals(listOf("Giro"), repo.getAccountsOnce().map { it.name })
        } finally {
            collector.cancel()
            AppErrorLogger.clearAll()
            logFile.delete()
        }
    }

    @Test
    fun `error log messages are capped`() {
        val logFile = File.createTempFile("fk_error_log_b", ".tsv")
        try {
            AppErrorLogger.initForFile(logFile)
            AppErrorLogger.clearAll()
            AppErrorLogger.logError("Test", "a".repeat(5_000))
            assertEquals(AppErrorLogger.MAX_MESSAGE_LENGTH, AppErrorLogger.logs.value.single().message.length)
        } finally {
            AppErrorLogger.clearAll()
            logFile.delete()
        }
    }

    // --- 3: the wizard keeps "saved" for income and rent outside the step ------------------------------------

    @Test
    fun `wizard draft of income and rent survives saving and restoring`() {
        val draft = OnboardingFixedDraft(incomeText = "2500", incomeSaved = true, rentText = "800", rentSaved = false)
        val scope = SaverScope { true }
        val saved = with(OnboardingFixedDraft.Saver) { scope.save(draft) }!!
        assertEquals(draft, OnboardingFixedDraft.Saver.restore(saved))
    }

    // --- 5: a warning that can't be shown is not used up -----------------------------------------------------

    @Test
    fun `budget warning comes once notifications are allowed again`() = runBlocking {
        val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shown = { shadowOf(manager).size() }
        val preferences = UserPreferencesRepository(app)
        preferences.clearNotifiedBudgetKeys()
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val repository = FinanceRepository(db.dao())
            val now = DateUtils.currentYearMonth()
            val categoryId = repository.upsertCategory(CategoryEntity(name = "Essen"))
            repository.upsertBudget(BudgetEntity(id = 900, name = "Essen", categoryId = categoryId, limitCents = 10_000))
            repository.upsertTransaction(
                TransactionEntity(
                    merchantName = "T", amountCents = 15_000, type = TransactionType.EXPENSE, yearMonth = now,
                    dateKey = now.replace("-", "").toInt() * 100 + 1, accountId = 1, categoryId = categoryId
                )
            )
            suspend fun check() = BudgetAlerts.checkAndNotify(app, repository, preferences, now)

            shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
            check()
            shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            shadowOf(manager).setNotificationsEnabled(false)
            check()
            assertEquals(0, shown())

            shadowOf(manager).setNotificationsEnabled(true)
            check()
            assertEquals(1, shown())
        } finally {
            shadowOf(manager).setNotificationsEnabled(true)
            manager.cancelAll()
            db.close()
            preferences.clearNotifiedBudgetKeys()
        }
    }

    @Test
    fun `contract reminder comes once notifications are allowed again`() = runBlocking {
        val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val preferences = UserPreferencesRepository(app)
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val repository = FinanceRepository(db.dao())
            repository.upsertFixedItem(
                FixedItemEntity(
                    id = 4L, title = "DSL", type = FixedItemType.EXPENSE, amountCents = 3_999L,
                    interval = BillingInterval.MONTHLY, isContract = true, cancellationNoticeDays = 30,
                    contractEndDate = "31.12.2026"
                )
            )
            suspend fun check() = BudgetAlerts.checkAndNotifyContractDeadlines(app, repository, preferences, 20261120)

            shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
            check()
            assertEquals(0, shadowOf(manager).size())
            shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            check()
            assertEquals(1, shadowOf(manager).size())
        } finally {
            manager.cancelAll()
            db.close()
            preferences.clearContractDeadlineKeysFor(4L)
        }
    }

    // --- 6: undo brings back the warnings already sent -------------------------------------------------------

    @Test
    fun `undo after deleting keeps budget warnings that were already sent`() = withVm { vm, repo, _ ->
        val giro = repo.upsertAccount(AccountEntity(name = "Giro"))
        repo.upsertTransaction(
            TransactionEntity(
                merchantName = "T", amountCents = 1_000, type = TransactionType.EXPENSE, yearMonth = "2026-11",
                dayOfMonth = 10, dateKey = 20261110, accountId = giro
            )
        )
        val key = "900_2026-11_100"
        val preferences = vm.preferences

        preferences.claimBudgetKey(key)
        vm.deleteAllTransactionsOnlyNow()
        assertFalse(preferences.hasNotifiedBudgetKey(key))
        vm.undoLastActionNow()
        assertTrue(preferences.hasNotifiedBudgetKey(key))

        vm.deleteEverythingAndResetNow()
        assertFalse(preferences.hasNotifiedBudgetKey(key))
        vm.undoLastActionNow()
        assertTrue(preferences.hasNotifiedBudgetKey(key))
        assertEquals(1, repo.getAllTransactionsOnce().size)
    }

    // --- 9: "Alles löschen" drops the live capture assignments, undo brings them back ------------------------

    @Test
    fun `deleting everything clears live capture assignments until undo`() = withVm { vm, repo, _ ->
        val giro = repo.upsertAccount(AccountEntity(name = "Giro"))
        val depot = repo.upsertAccount(AccountEntity(name = "Depot"))
        val preferences = vm.preferences
        preferences.setTradeRepublicAccountId(depot)
        preferences.setTradeRepublicReferenceAccountId(giro)
        preferences.setLiveCaptureBankAccounts(mapOf("n26" to giro))

        vm.deleteEverythingAndResetNow()
        preferences.getSettingsOnce().let {
            assertNull(it.tradeRepublicAccountId)
            assertNull(it.tradeRepublicReferenceAccountId)
            assertTrue(it.liveCaptureBankAccounts.isEmpty())
        }

        vm.undoLastActionNow()
        preferences.getSettingsOnce().let {
            assertEquals(depot, it.tradeRepublicAccountId)
            assertEquals(giro, it.tradeRepublicReferenceAccountId)
            assertEquals(mapOf("n26" to giro), it.liveCaptureBankAccounts)
        }
    }

    // --- 13: deleting all bookings is one transaction --------------------------------------------------------

    @Test
    fun `deleting all bookings keeps the iou shares when it fails half way`() = withVm { _, repo, db ->
        val giro = repo.upsertAccount(AccountEntity(name = "Giro"))
        val txId = repo.upsertTransaction(
            TransactionEntity(
                merchantName = "Kino", amountCents = 2_400, type = TransactionType.EXPENSE, yearMonth = "2026-11",
                dayOfMonth = 5, dateKey = 20261105, accountId = giro
            )
        )
        repo.upsertIouShare(IouShareEntity(expenseTransactionId = txId, personName = "Anna", amountCents = 1_200))
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_tx BEFORE DELETE ON transactions BEGIN SELECT RAISE(ABORT, 'boom'); END"
        )

        try {
            repo.clearTransactionsOnly()
            fail("The trigger must abort the delete")
        } catch (_: Exception) {
            // expected
        }
        assertEquals(1, repo.getIouSharesOnce().size)
        assertEquals(1, repo.getAllTransactionsOnce().size)
    }

    // --- 16: a newer plain key next to the encrypted one wins and is removed ---------------------------------

    private object XorBox : SecretBox {
        override fun encrypt(plain: ByteArray) = plain.map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
        override fun decrypt(encrypted: ByteArray) = encrypt(encrypted)
    }

    @Test
    fun `plain key written after a downgrade replaces the encrypted one and is removed`() = runBlocking {
        val prefs = UserPreferencesRepository(app, XorBox)
        try {
            prefs.clearAll()
            prefs.setGeminiApiKey("AIzaOld")
            prefs.putLegacyPlainKeyForTest("AIzaNew")

            prefs.prepareGeminiApiKey()

            assertEquals("AIzaNew", UserPreferencesRepository(app, XorBox).getSettingsOnce().geminiApiKey)
            assertNull(prefs.legacyPlainKeyForTest())
        } finally {
            prefs.clearAll()
        }
    }
}
