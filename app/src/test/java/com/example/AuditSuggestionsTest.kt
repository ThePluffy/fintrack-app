package com.example

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.ai.AiDisabledException
import com.example.ai.FinanceAiService
import com.example.ai.sanitizePurposeForAi
import com.example.data.db.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.BalanceAnchorSource
import com.example.data.model.FixedItemEntity
import com.example.data.model.FixedItemType
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.prefs.UserPreferencesRepository
import com.example.data.repository.FinanceRepository
import com.example.domain.DateUtils
import com.example.domain.FinanceCalculator
import com.example.viewmodel.FinanzKompassViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Tests for the audit suggestions the user approved on 2026-12-07 (AI switches, wizard, calculation, import). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AuditSuggestionsTest {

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

    private suspend fun waitUntil(what: String, condition: suspend () -> Boolean) {
        repeat(100) {
            if (condition()) return
            delay(50)
        }
        throw AssertionError("Timed out waiting for: $what")
    }

    // --- Phase 1: AI switches, data sent to Google, setup wizard -------------------------------------------------

    @Test
    fun `purpose sent to the ai has no iban references or long numbers`() {
        val raw = "SVWZ+REWE Markt Berlin Kartenzahlung EREF+1234567890ABC MREF+M-2026-778899 " +
            "CRED+DE98ZZZ09999999999 IBAN+DE89370400440532013000 Kundennr. 123456789 Miete Dezember"
        val clean = sanitizePurposeForAi(raw)
        assertTrue(clean, clean.contains("REWE Markt Berlin"))
        assertTrue(clean, clean.contains("Miete Dezember"))
        listOf("DE89", "1234567890", "M-2026", "DE98ZZZ", "123456789").forEach {
            assertFalse("$it in $clean", clean.contains(it))
        }
        // Spaced IBAN in free text and a reference word without digits
        val spaced = sanitizePurposeForAi("Überweisung an Max DE89 3704 0044 0532 0130 00 Referenz Geburtstag")
        assertFalse(spaced, spaced.contains("3704"))
        assertTrue(spaced, spaced.contains("Referenz Geburtstag"))
        assertEquals("", sanitizePurposeForAi("  "))
    }

    @Test
    fun `switched off ai sends nothing and refuses every call`() = runBlocking {
        val off = FinanceAiService(
            allowFirebaseFallback = { false },
            apiKeyProvider = { "AIzaTestUserKey" },
            featuresEnabled = { false }
        )
        assertFalse(off.isAiConfigured())
        assertFalse(off.isWebSearchAllowed())
        assertTrue(off.categorizeMerchant("REWE", "", listOf("Lebensmittel")).exceptionOrNull() is AiDisabledException)
        assertTrue(off.generateBudgetSuggestions("x", listOf("Lebensmittel")).exceptionOrNull() is AiDisabledException)

        val noSearch = FinanceAiService(
            allowFirebaseFallback = { false },
            apiKeyProvider = { "AIzaTestUserKey" },
            webSearchEnabled = { false }
        )
        assertTrue(noSearch.isAiConfigured())
        assertFalse(noSearch.isWebSearchAllowed())
    }

    @Test
    fun `new defaults keep the tariff check off and hide widget amounts`() = runBlocking {
        val prefs = UserPreferencesRepository(app)
        prefs.clearAll()
        val s = prefs.getSettingsOnce()
        assertFalse(s.tariffCheckEnabled)
        assertTrue(s.hideWidgetAmountsWhenLocked)
        assertTrue(s.aiFeaturesEnabled)
        assertTrue(s.aiWebSearchEnabled)

        // Wizard: no AI switches everything off that would send data
        prefs.setAiChoices(aiEnabled = false, webSearchEnabled = true, tariffCheckEnabled = true)
        val off = prefs.getSettingsOnce()
        assertFalse(off.aiFeaturesEnabled)
        assertFalse(off.aiWebSearchEnabled)
        assertFalse(off.autoMerchantLookupEnabled)
        assertFalse(off.tariffCheckEnabled)

        prefs.setAiChoices(aiEnabled = true, webSearchEnabled = true, tariffCheckEnabled = false)
        val on = prefs.getSettingsOnce()
        assertTrue(on.aiWebSearchEnabled && on.autoMerchantLookupEnabled)
        prefs.clearAll()
    }

    @Test
    fun `placeholders due up to the anchor day are part of the typed balance`() {
        val today = 20261205
        val account = AccountEntity(
            id = 1, name = "Giro", initialBalanceCents = 200_000,
            balanceAnchorCents = 200_000, balanceAnchorDateKey = today,
            balanceAnchorMillis = 1_000L, balanceAnchorSource = BalanceAnchorSource.MANUAL
        )
        fun placeholder(day: Int, type: String, cents: Long) = TransactionEntity(
            id = day.toLong() + if (type == TransactionType.INCOME) 100 else 0,
            merchantName = "Fix", amountCents = cents, type = type,
            yearMonth = "2026-12", dayOfMonth = day, dateKey = 20261200 + day, accountId = 1,
            fixedItemId = 9, isAutoGeneratedFixed = true, createdAt = 5_000L
        )
        val txs = listOf(
            placeholder(1, TransactionType.INCOME, 250_000), // salary on the 1st: already in the typed balance
            placeholder(1, TransactionType.EXPENSE, 80_000), // rent on the 1st: already paid
            placeholder(5, TransactionType.EXPENSE, 1_000) // due on the anchor day itself: part of it
        )
        val balance = FinanceCalculator.computeAccountBalances(listOf(account), txs, today).single().balanceCents
        assertEquals(200_000L, balance)

        // A placeholder created BEFORE the anchor but due after it counts once it is due (D-M1)
        val later = placeholder(15, TransactionType.EXPENSE, 5_000).copy(createdAt = 500L)
        val onThe16th = FinanceCalculator.computeAccountBalances(listOf(account), txs + later, 20261216).single().balanceCents
        assertEquals(195_000L, onThe16th)
    }

    @Test
    fun `account from the wizard gets todays balance as anchor`() = withVm { vm, repo, _ ->
        vm.saveAccount(null, "Giro", "CHECKING", 123_45L, "account_balance", "#F59E0B", anchorNewBalance = true)
        waitUntil("account stored") { repo.getAccountsOnce().isNotEmpty() }
        val acc = repo.getAccountsOnce().single()
        assertEquals(123_45L, acc.balanceAnchorCents)
        assertEquals(BalanceAnchorSource.MANUAL, acc.balanceAnchorSource)
        assertEquals(DateUtils.currentDateKey(), acc.balanceAnchorDateKey)

        // Salary on the 1st of this month, stored afterwards: the balance stays as typed
        val ym = DateUtils.currentYearMonth()
        repo.upsertFixedItem(FixedItemEntity(title = "Einkommen", type = FixedItemType.INCOME, amountCents = 250_000, dayOfMonth = 1, startYearMonth = ym))
        repo.ensureAutoFixedTransactionsForMonth(ym)
        val balance = FinanceCalculator.computeAccountBalances(repo.getAccountsOnce(), repo.getAllTransactionsOnce()).single().balanceCents
        assertEquals(123_45L, balance)
    }

    // --- Phase 2: privacy on the device --------------------------------------------------------------------------

    @Test
    fun `budget warning shows no amounts while the app lock is on`() {
        val progress = com.example.domain.BudgetProgress(
            budget = com.example.data.model.BudgetEntity(id = 3, name = "Lebensmittel", categoryId = 1, limitCents = 30_000),
            category = null, baseLimitCents = 30_000, extraAllocatedCents = 0, effectiveLimitCents = 30_000,
            spentCents = 34_567, refundedCents = 0
        )
        val (lockedTitle, lockedBody) = com.example.system.NotificationHelper.budgetAlertTexts(progress, isOverdrawn = true, hideAmounts = true)
        assertTrue(lockedTitle.contains("Lebensmittel"))
        listOf(lockedTitle, lockedBody).forEach { assertFalse(it, it.contains("€") || it.contains("45,67") || it.contains("300")) }
        val (_, openBody) = com.example.system.NotificationHelper.budgetAlertTexts(progress, isOverdrawn = true, hideAmounts = false)
        assertTrue(openBody, openBody.contains("€"))
    }

    @Test
    fun `backup of a newer version or without ids is refused`() {
        val payload = com.example.domain.BackupSerializer.parseFullJson(
            """{"version":1,"accounts":[{"id":1,"name":"Giro"}],"categories":[],"transactions":[]}"""
        )
        assertEquals("Giro", payload.accounts.single().name)

        fun refused(json: String): String = try {
            com.example.domain.BackupSerializer.parseFullJson(json)
            throw AssertionError("not refused: $json")
        } catch (e: com.example.domain.BackupFormatException) {
            e.message.orEmpty()
        }
        assertTrue(refused("""{"version":99,"accounts":[]}""").contains("neueren"))
        assertTrue(refused("""{"accounts":[{"id":1,"name":"Giro"}]}""").contains("kein FinTrack-Backup"))
        assertTrue(refused("""{"version":1,"accounts":[{"name":"Giro"}]}""").contains("ohne ID"))
    }

    @Test
    fun `full reset removes firebase settings and keeps the app usable`() = withVm { vm, repo, _ ->
        app.getSharedPreferences("com.google.firebase.appcheck.debug.store.TEST", android.content.Context.MODE_PRIVATE)
            .edit().putString("com.google.firebase.appcheck.debug.DEBUG_SECRET", "x").commit()
        repo.upsertAccount(AccountEntity(name = "Giro"))
        vm.resetAppCompletelyNow()
        val prefsDir = java.io.File(app.applicationInfo.dataDir, "shared_prefs")
        assertFalse(prefsDir.listFiles().orEmpty().any { it.name.startsWith("com.google.firebase.appcheck") })
        // The database still works after VACUUM
        repo.upsertAccount(AccountEntity(name = "Neu"))
        assertTrue(repo.getAccountsOnce().any { it.name == "Neu" })
    }
}
