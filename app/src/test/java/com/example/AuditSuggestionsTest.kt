package com.example

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.ai.AiDisabledException
import com.example.ai.FinanceAiService
import com.example.ai.sanitizePurposeForAi
import com.example.bank.BankNotificationParser
import com.example.bank.TradeRepublicNotificationService
import com.example.data.db.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.AccountType
import com.example.data.model.BalanceAnchorSource
import com.example.data.model.FixedItemEntity
import com.example.data.model.FixedItemType
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.prefs.UserPreferencesRepository
import com.example.data.repository.FinanceRepository
import com.example.domain.CsvAmountParsing
import com.example.domain.AccountBalanceCalculations
import com.example.domain.AnnualPoolCalculations
import com.example.domain.CsvBankImporter
import com.example.domain.CsvDuplicateDetection
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.domain.FixedItemCalculations
import com.example.domain.OverviewCalculations
import com.example.domain.PlannerCalculations
import com.example.viewmodel.FinanzKompassViewModel
import com.example.viewmodel.MAX_CSV_BYTES
import com.example.viewmodel.TransactionSplitSpec
import com.example.viewmodel.readNBytesCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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

    /** The undo step follows only once the change is stored, so the changed data alone does not mean it is there. */
    private suspend fun FinanzKompassViewModel.awaitUndoStep(labelEnd: String) =
        withTimeout(10_000) { uiState.first { it.lastUndoLabel?.endsWith(labelEnd) == true } }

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
        val balance = AccountBalanceCalculations.computeAccountBalances(listOf(account), txs, today).single().balanceCents
        assertEquals(200_000L, balance)

        // A placeholder created BEFORE the anchor but due after it counts once it is due (D-M1)
        val later = placeholder(15, TransactionType.EXPENSE, 5_000).copy(createdAt = 500L)
        val onThe16th = AccountBalanceCalculations.computeAccountBalances(listOf(account), txs + later, 20261216).single().balanceCents
        assertEquals(195_000L, onThe16th)
    }

    @Test
    fun `account from the wizard gets todays balance as anchor`() = withVm { vm, repo, _ ->
        vm.addOnboardingAccount("Giro", "CHECKING", 123_45L, "account_balance", "#F59E0B")
        waitUntil("account stored") { repo.getAccountsOnce().isNotEmpty() }
        val acc = repo.getAccountsOnce().single()
        assertEquals(123_45L, acc.balanceAnchorCents)
        assertEquals(BalanceAnchorSource.MANUAL, acc.balanceAnchorSource)
        assertEquals(DateUtils.currentDateKey(), acc.balanceAnchorDateKey)

        // Salary on the 1st of this month, stored afterwards: the balance stays as typed
        val ym = DateUtils.currentYearMonth()
        repo.upsertFixedItem(FixedItemEntity(title = "Einkommen", type = FixedItemType.INCOME, amountCents = 250_000, dayOfMonth = 1, startYearMonth = ym))
        repo.ensureAutoFixedTransactionsForMonth(ym)
        val balance = AccountBalanceCalculations.computeAccountBalances(repo.getAccountsOnce(), repo.getAllTransactionsOnce()).single().balanceCents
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

    // --- Phase 3: calculation and planning ----------------------------------------------------------------------

    @Test
    fun `uncancelled contract keeps running after its term and reminds for the next term`() {
        val dsl = FixedItemEntity(
            id = 7, title = "DSL", amountCents = 3_000, isContract = true,
            contractEndDate = "30.06.2026", cancellationNoticeDays = 0, cancellationNoticeMonths = 3
        )
        assertTrue(FixedItemCalculations.isFixedItemActiveInMonth(dsl, "2026-09"))
        assertFalse(FixedItemCalculations.isFixedItemActiveInMonth(dsl.copy(isCancelled = true), "2026-09"))
        // Not a contract (e.g. an instalment loan): ends with its date
        assertFalse(FixedItemCalculations.isFixedItemActiveInMonth(dsl.copy(isContract = false), "2026-09"))
        assertEquals(null, FixedItemCalculations.effectiveEndYearMonth(dsl))

        // "3 Monate zum 30.06." -> 31.03., not 01.04. (90 days)
        assertEquals(20260331, com.example.domain.ContractDeadlines.deadlineDateKey(dsl, 20260630))
        assertEquals(20260401, com.example.domain.ContractDeadlines.deadlineDateKey(dsl.copy(cancellationNoticeMonths = 0, cancellationNoticeDays = 90), 20260630))
        assertEquals(20260315, com.example.domain.ContractDeadlines.deadlineDateKey(dsl, 20260615))

        // In Feb 2027 the term ending 30.06.2026 is over: the reminder is about 30.06.2027 (deadline 31.03.2027)
        val warnings = com.example.domain.ContractDeadlines.computeActiveWarnings(listOf(dsl), todayDateKey = 20270320, leadDays = 14)
        assertEquals(20270331, warnings.single().deadlineDateKey)
        assertEquals(20270630, warnings.single().endDateKey)
    }

    @Test
    fun `annual pool counts months in the red and over saving`() {
        val cats = listOf(com.example.data.model.CategoryEntity(id = 1, name = "Sonstiges"))
        fun tx(id: Long, ym: String, type: String, cents: Long) = TransactionEntity(
            id = id, merchantName = "x", amountCents = cents, type = type, yearMonth = ym, dayOfMonth = 5,
            dateKey = DateUtils.makeDateKey(ym, 5), accountId = 1, categoryId = 1
        )
        val txs = listOf(
            tx(1, "2026-01", TransactionType.INCOME, 50_000),
            tx(2, "2026-02", TransactionType.EXPENSE, 30_000)
        )
        val pool = AnnualPoolCalculations.computeAnnualPoolBreakdown(
            year = 2026, fixedItems = emptyList(), transactions = txs, monthlySavings = emptyList(),
            allocations = emptyList(), categories = cats, budgets = emptyList(), currentYearMonth = "2026-03"
        )
        // +500 in January, -300 in February: 200 are left, not 500
        assertEquals(20_000L, pool.freeYearMoneyCents)
    }

    @Test
    fun `per day value follows the financial month`() {
        val salary = FixedItemEntity(id = 1, title = "Gehalt", type = FixedItemType.INCOME, amountCents = 300_000, dayOfMonth = 15)
        val rent = FixedItemEntity(id = 2, title = "Miete", amountCents = 100_000, dayOfMonth = 1)
        // 05.01., payday 15th: the salary of the 15th belongs to the next period
        assertEquals(-300_000L, OverviewCalculations.financialPeriodFixedAdjustment(listOf(salary, rent), 20270105, 15))
        // 20.01.: the period runs to 14.02. – the rent of 01.02. is paid from today's money
        assertEquals(-100_000L, OverviewCalculations.financialPeriodFixedAdjustment(listOf(salary, rent), 20270120, 15))
        assertEquals(0L, OverviewCalculations.financialPeriodFixedAdjustment(listOf(salary, rent), 20270120, 1))
    }

    @Test
    fun `paypal debit without a matching purchase is a transfer without asking`() {
        val accounts = listOf(
            AccountEntity(id = 1, name = "Giro", initialBalanceCents = 100_000),
            AccountEntity(id = 2, name = "PayPal", accountType = "WALLET")
        )
        val debit = TransactionEntity(
            id = 10, merchantName = "PayPal Europe S.a.r.l.", rawPurpose = "PayPal Europe Lastschrift",
            amountCents = 8_000, type = TransactionType.EXPENSE, yearMonth = "2026-11", dayOfMonth = 10,
            dateKey = 20261110, accountId = 1
        )
        // A PayPal booking in that period so that the debit is "covered" but has no matching purchase
        val other = TransactionEntity(
            id = 11, merchantName = "Shop", amountCents = 2_000, type = TransactionType.EXPENSE, yearMonth = "2026-11",
            dayOfMonth = 9, dateKey = 20261109, accountId = 2, externalHash = "PAYPAL_x"
        )
        val all = listOf(debit, other)
        val result = com.example.domain.PayPalTransferMatcher.analyze(accounts, all)
        assertEquals(listOf(10L), result.certain.map { it.id })
        val settled = com.example.domain.PayPalTransferMatcher.withRecognisedTransfers(accounts, all)
        assertEquals(TransactionType.TRANSFER, settled.first { it.id == 10L }.type)
        assertEquals(2L, settled.first { it.id == 10L }.transferAccountId)
        assertEquals(TransactionType.EXPENSE, settled.first { it.id == 11L }.type)
    }

    @Test
    fun `planner result only counts items active in the month`() {
        val items = listOf(
            com.example.domain.PlannerItem(id = "a", title = "Gehalt", amountCents = 300_000, isIncome = true),
            com.example.domain.PlannerItem(id = "b", title = "Neue Miete", amountCents = 120_000, startYearMonth = "2027-04")
        )
        val now = PlannerCalculations.computePlannerResult(items, "2027-01")
        val later = PlannerCalculations.computePlannerResult(items, "2027-05")
        assertTrue(now.toString(), later.toString() != now.toString())
    }

    @Test
    fun `migration 13 to 14 keeps fixed items and bookings`() {
        val name = "migration-13-14.db"
        app.deleteDatabase(name)
        val schema = org.json.JSONObject(java.io.File("schemas/com.example.data.db.AppDatabase/13.json").readText()).getJSONObject("database")
        androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
            androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(app)
                .name(name)
                .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(13) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        val entities = schema.getJSONArray("entities")
                        for (i in 0 until entities.length()) {
                            val entity = entities.getJSONObject(i)
                            val table = entity.getString("tableName")
                            db.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                            val indices = entity.optJSONArray("indices") ?: continue
                            for (j in 0 until indices.length()) {
                                db.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                            }
                        }
                        val setup = schema.getJSONArray("setupQueries")
                        for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
                        db.execSQL("INSERT INTO accounts (id, name, accountType, initialBalanceCents, iconKey, colorHex, sortOrder) VALUES (1, 'Giro', 'CHECKING', 0, 'a', '#000000', 0)")
                        db.execSQL("INSERT INTO fixed_items (id, title, type, amountCents, interval, dayOfMonth, isContract, providerName, cancellationNoticeDays, contractEndDate, isActive, startYearMonth) VALUES (1, 'DSL', 'EXPENSE', 3000, 'MONTHLY', 1, 1, 'X', 30, '', 1, '')")
                        db.execSQL("INSERT INTO transactions (id, merchantName, rawPurpose, amountCents, type, yearMonth, dayOfMonth, dateKey, accountId, allocationMode, spreadStartYearMonth, spreadMonthsCount, incomeAllocationScope, isAutoGeneratedFixed, isHidden, isCategoryManual, createdAt) VALUES (1, 'REWE', '', 310, 'EXPENSE', '2026-12', 5, 20261205, 1, 'SINGLE_MONTH', '2026-12', 1, 'MONTHLY', 0, 0, 0, 0)")
                    }

                    override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        ).use { it.writableDatabase }

        val db = Room.databaseBuilder(app, AppDatabase::class.java, name)
            .addMigrations(*AppDatabase.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()
        try {
            val fixed = runBlocking { db.dao().getFixedItemsOnce() }.single()
            assertEquals(0, fixed.cancellationNoticeMonths)
            assertEquals(30, fixed.cancellationNoticeDays)
            val tx = runBlocking { db.dao().getAllTransactionsOnce() }.single()
            assertEquals(null, tx.splitParentTxId)
            assertEquals(310L, tx.amountCents)
        } finally {
            db.close()
            app.deleteDatabase(name)
        }
    }

    // --- Phase 4: import, duplicates, live capture, rare formats ---------------------------------------------

    private val giro = AccountEntity(id = 1, name = "Girokonto", accountType = AccountType.CHECKING, initialBalanceCents = 0L)

    private fun parse(csv: String, existing: List<TransactionEntity> = emptyList(), accounts: List<AccountEntity> = listOf(giro)) =
        CsvBankImporter.parseCsv(
            csvContent = csv.trimIndent(),
            targetAccount = giro,
            allAccounts = accounts,
            categories = emptyList(),
            rules = emptyList(),
            existingTransactions = existing,
            existingHashes = emptySet()
        )

    @Test
    fun `possible duplicate is only removed after the user confirms and links move to the kept twin`() = withVm { vm, repo, _ ->
        val accId = repo.upsertAccount(giro.copy(id = 0))
        fun coffee(hash: String, createdAt: Long, categoryId: Long? = null) = TransactionEntity(
            merchantName = "Bäckerei Kamps", rawPurpose = "Kartenzahlung Bäckerei Kamps", amountCents = 350L,
            type = TransactionType.EXPENSE, yearMonth = "2026-12", dayOfMonth = 3, dateKey = 20261203,
            accountId = accId, categoryId = categoryId, externalHash = hash, createdAt = createdAt
        )
        val keeperId = repo.upsertTransaction(coffee("h1", 1_000_000L, categoryId = null).copy(merchantName = "Bäckerei Kamps"))
        val twinId = repo.upsertTransaction(coffee("h2", 1_060_000L))
        val refundId = repo.upsertTransaction(
            TransactionEntity(
                merchantName = "Bäckerei Kamps", amountCents = 350L, type = TransactionType.INCOME, yearMonth = "2026-12",
                dayOfMonth = 4, dateKey = 20261204, accountId = accId, linkedRefundTxId = twinId
            )
        )

        val scan = CsvDuplicateDetection.findDuplicates(repo.getAllTransactionsOnce())
        assertTrue("same hash only counts as certain", scan.certain.isEmpty())
        assertEquals(1, scan.possible.size)
        val pair = scan.possible.single()
        // Nothing happens on its own: the possible pair is offered on the overview
        val collector = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch { vm.uiState.collect {} }
        waitUntil("possible duplicate offered") { vm.uiState.value.possibleDuplicates.size == 1 }
        collector.cancel()

        // "Beide behalten": the pair is not offered again, the booking stays
        vm.resolvePossibleDuplicatesNow(setOf(pair.duplicate.id), remove = false)
        assertTrue(vm.preferences.getSettingsOnce().keptDuplicatePairs.contains(pair.key))
        assertTrue(CsvDuplicateDetection.findDuplicates(repo.getAllTransactionsOnce(), vm.preferences.getSettingsOnce().keptDuplicatePairs).possible.isEmpty())
        assertEquals(3, repo.getAllTransactionsOnce().size)

        // "Doppelt – löschen": the repeated booking goes, the refund now points at the kept twin
        vm.preferences.removeKeptDuplicatePairs(listOf(pair.key))
        vm.resolvePossibleDuplicatesNow(setOf(pair.duplicate.id), remove = true)
        val after = repo.getAllTransactionsOnce()
        assertEquals(2, after.size)
        assertTrue(after.none { it.id == pair.duplicate.id })
        assertEquals(pair.keeper.id, after.single { it.id == refundId }.linkedRefundTxId)
        assertEquals(keeperId, pair.keeper.id)
        assertEquals(twinId, pair.duplicate.id)
    }

    @Test
    fun `a re-posted notification is skipped but a second equal purchase is booked`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        val preferences = UserPreferencesRepository(app)
        try {
            val repo = FinanceRepository(db.dao())
            val trId = repo.upsertAccount(AccountEntity(name = "Trade Republic", accountType = AccountType.CHECKING))
            preferences.setLiveCaptureEnabled(true)
            preferences.setTradeRepublicAccountId(trId)
            val ts = System.currentTimeMillis()
            suspend fun post(identity: String) = TradeRepublicNotificationService.processIncomingNotification(
                context = app, repository = repo, preferences = preferences, aiService = FinanceAiService { "" },
                title = "BÄCKEREI KAMPS", text = "Du hast 3,50 € bezahlt", postTimeMillis = ts,
                notificationIdentity = identity
            )
            assertEquals(1, post("0|de.traderepublic.app|7|null|10001|$ts"))
            // The same notification again (app restart, update of the notification): nothing new
            assertEquals(0, post("0|de.traderepublic.app|7|null|10001|$ts"))
            assertEquals(1, repo.getAllTransactionsOnce().size)
            // A second notification with the same content: a second coffee, booked
            assertEquals(1, post("0|de.traderepublic.app|8|null|10001|${ts + 1}"))
            val stored = repo.getAllTransactionsOnce()
            assertEquals(2, stored.size)
            // Stored at different moments, the two are offered to the user as a possible duplicate
            val spread = listOf(stored[0], stored[1].copy(createdAt = stored[0].createdAt + 60_000L))
            assertEquals(1, CsvDuplicateDetection.findDuplicates(spread).possible.size)
        } finally {
            preferences.clearAll()
            db.close()
        }
    }

    @Test
    fun `bank row never matches a purchase recorded on the cash account`() {
        val cash = AccountEntity(id = 2, name = "Portemonnaie", accountType = AccountType.CASH)
        fun rewe(accountId: Long) = TransactionEntity(
            id = 40L + accountId, merchantName = "REWE", amountCents = 2_000L, type = TransactionType.EXPENSE,
            yearMonth = "2026-03", dayOfMonth = 17, dateKey = 20260317, accountId = accountId
        )
        val csv = """
            Buchungstag;Wertstellung;Umsatzart;Buchungstext;Betrag
            18.03.2026;18.03.2026;Lastschrift;REWE MARKT 55123 DE;-19,87
        """
        val onCash = parse(csv, existing = listOf(rewe(2L)), accounts = listOf(giro, cash))
        assertEquals(1, onCash.items.size)
        assertEquals(null, onCash.items[0].reconcileTargetTxId)
        assertEquals(0, onCash.reconciledManualCount)
        // Recorded on the Girokonto itself it still pairs
        val onGiro = parse(csv, existing = listOf(rewe(1L)), accounts = listOf(giro, cash))
        assertEquals(41L, onGiro.items[0].reconcileTargetTxId)
    }

    @Test
    fun `pending and unreadable rows are left out and counted`() {
        val parsed = parse(
            """
            Buchungstag;Wertstellung;Status;Buchungstext;Betrag
            02.12.2026;02.12.2026;Gebucht;REWE;-10,00
            ;05.12.2026;Vorgemerkt;ALDI;-5,00
            03.12.2026;03.12.2026;vorgemerkt;LIDL;-7,00
            kaputt;;Gebucht;EDEKA;abc
            """
        )
        assertEquals(listOf("REWE"), parsed.items.map { it.merchantName.uppercase().substringBefore(" ") })
        assertEquals(2, parsed.pendingRowsCount)
        assertEquals(1, parsed.unreadableRowsCount)
        assertTrue(CsvAmountParsing.isPendingRow(listOf("", "05.12.2026", "", "X", "-1"), 2, -1, 0, 1))
        assertFalse(CsvAmountParsing.isPendingRow(listOf("04.12.2026", "05.12.2026", "Gebucht", "X", "-1"), 2, -1, 0, 1))
    }

    @Test
    fun `amounts follow the decimal convention of the whole file and are capped`() {
        assertEquals(150_000L, CurrencyUtils.parseEuroInputToCents("1,500", decimalPoint = true))
        assertEquals(150L, CurrencyUtils.parseEuroInputToCents("1,500"))
        assertTrue(CurrencyUtils.usesDecimalPoint(listOf("1,500", "12.99", "-3.50")))
        assertFalse(CurrencyUtils.usesDecimalPoint(listOf("1.500,00", "12,99")))
        assertEquals(null, CurrencyUtils.parseEuroInputToCents("100000000,00"))
        assertEquals(9_999_999_999L, CurrencyUtils.parseEuroInputToCents("99999999,99"))

        val parsed = parse(
            """
            Date,Description,Amount
            2026-12-01,Rent,"-1,500"
            2026-12-02,Coffee,-3.50
            """
        )
        assertEquals(listOf(150_000L, 350L), parsed.items.map { it.amountCents })
    }

    @Test
    fun `iso times with a zone are booked on the local day`() {
        val berlin = java.util.TimeZone.getTimeZone("Europe/Berlin")
        assertEquals("2026-12-06", DateUtils.isoInstantToLocalDate("2026-12-05T23:30:00Z", berlin))
        assertEquals("2026-12-05", DateUtils.isoInstantToLocalDate("2026-12-05T23:30:00+01:00", berlin))
        assertEquals("2026-12-05", DateUtils.isoInstantToLocalDate("2026-12-06T01:30:00.123+03:00", berlin))
        assertEquals(null, DateUtils.isoInstantToLocalDate("2026-12-05", berlin))
    }

    @Test
    fun `headerless file with a soll haben column gets the sign from it`() {
        val parsed = parse(
            """
            01.12.2026;REWE Markt;12,50;S
            02.12.2026;Gehalt Firma;2.000,00;H
            03.12.2026;Bäckerei;3,10;S
            """
        )
        assertEquals(3, parsed.items.size)
        assertEquals(listOf(TransactionType.EXPENSE, TransactionType.INCOME, TransactionType.EXPENSE), parsed.items.map { it.type })
        assertEquals(200_000L, parsed.items[1].amountCents)
    }

    @Test
    fun `push about a payment in a foreign currency books nothing`() {
        assertEquals(null, BankNotificationParser.parse(title = "Amazon US", text = "Du hast 50,00 USD bezahlt. Gebühr 0,88 €"))
        assertEquals(null, BankNotificationParser.parse(title = "Steam", text = "Kartenzahlung \$12.99 – Fremdwährungsgebühr 0,20 €"))
        val euro = BankNotificationParser.parse(title = "REWE", text = "Du hast 14,50 € bezahlt")
        assertEquals(1_450L, euro!!.amountCents)
    }

    // --- Phase 5: editing, saving, deleting ----------------------------------------------------------------------

    private suspend fun FinanzKompassViewModel.save(existing: TransactionEntity?, accId: Long, cents: Long, split: TransactionSplitSpec? = null) =
        saveTransaction(
            existing = existing, merchantInput = "Elektromarkt", rawPurpose = existing?.rawPurpose.orEmpty(), amountCents = cents,
            type = TransactionType.EXPENSE, yearMonth = "2026-12", dayOfMonth = 5, accountId = accId, categoryId = null,
            allocationMode = com.example.data.model.ExpenseAllocationMode.SINGLE_MONTH, spreadMonthsCount = 1,
            incomeAllocationScope = com.example.data.model.IncomeAllocationScope.MONTHLY, fixedItemId = null,
            rememberMerchantRule = false, splitSpec = split
        )

    @Test
    fun `saving applies the form to the current booking and does not bring back a deleted one`() = withVm { vm, repo, _ ->
        val accId = repo.upsertAccount(giro.copy(id = 0))
        val id = repo.upsertTransaction(
            TransactionEntity(
                merchantName = "Elektromarkt", amountCents = 10_000L, type = TransactionType.EXPENSE, yearMonth = "2026-12",
                dayOfMonth = 5, dateKey = 20261205, accountId = accId
            )
        )
        val formState = repo.getAllTransactionsOnce().single()
        // Meanwhile the bank import confirmed the booking
        repo.upsertTransaction(formState.copy(externalHash = "bank-row-1"))
        vm.save(formState, accId, 12_000L)
        waitUntil("amount saved") { repo.getAllTransactionsOnce().single().amountCents == 12_000L }
        assertEquals("bank-row-1", repo.getAllTransactionsOnce().single { it.id == id }.externalHash)

        // Deleted meanwhile: saving the open form does not create it again
        repo.deleteTransactionById(id)
        vm.save(formState, accId, 13_000L)
        delay(500)
        assertTrue(repo.getAllTransactionsOnce().isEmpty())
    }

    @Test
    fun `split part remembers its booking and is deleted with it on request`() = withVm { vm, repo, _ ->
        val accId = repo.upsertAccount(giro.copy(id = 0))
        vm.save(null, accId, 10_000L, TransactionSplitSpec(splitAmountCents = 3_000L, splitType = TransactionType.EXPENSE, splitMerchantName = "Garantie"))
        waitUntil("split saved") { repo.getAllTransactionsOnce().size == 2 }
        val all = repo.getAllTransactionsOnce()
        val main = all.single { it.splitParentTxId == null }
        val part = all.single { it.splitParentTxId != null }
        assertEquals(main.id, part.splitParentTxId)
        assertEquals(7_000L, main.amountCents)
        assertTrue(vm.linkedBookingsHint(main, all)!!.contains("1 Teilbuchung"))

        // Only the main booking: the part stays, without a link into the void
        vm.deleteTransaction(main)
        waitUntil("main deleted") { repo.getAllTransactionsOnce().size == 1 }
        assertEquals(null, repo.getAllTransactionsOnce().single().splitParentTxId)
        vm.awaitUndoStep("“ gelöscht")
        vm.undoLastActionNow()
        assertEquals(main.id, repo.getAllTransactionsOnce().single { it.id == part.id }.splitParentTxId)

        // With its parts: both go
        vm.deleteTransactionWithSplitParts(repo.getAllTransactionsOnce().single { it.id == main.id })
        waitUntil("both deleted") { repo.getAllTransactionsOnce().isEmpty() }
        vm.awaitUndoStep("mit 1 Teilbuchung(en) gelöscht")

        // One Undo brings both back, still linked: the booking alone would miss the split-off amount
        vm.undoLastActionNow()
        val restored = repo.getAllTransactionsOnce()
        assertEquals(setOf(main.id, part.id), restored.map { it.id }.toSet())
        assertEquals(main.id, restored.single { it.id == part.id }.splitParentTxId)
        assertEquals(7_000L, restored.single { it.id == main.id }.amountCents)
    }

    @Test
    fun `a failing write leaves nothing half saved`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val repo = FinanceRepository(db.dao(), db)
            val accId = repo.upsertAccount(giro.copy(id = 0))
            runCatching {
                repo.atomically {
                    repo.upsertTransaction(
                        TransactionEntity(merchantName = "A", amountCents = 1L, type = TransactionType.EXPENSE,
                            yearMonth = "2026-12", dayOfMonth = 1, dateKey = 20261201, accountId = accId)
                    )
                    error("second write failed")
                }
            }
            assertTrue(repo.getAllTransactionsOnce().isEmpty())
        } finally {
            db.close()
        }
    }

    @Test
    fun `month counts outside the range are refused and huge files are not read`() {
        assertFalse(com.example.ui.sheets.isValidSpreadMonths("1"))
        assertFalse(com.example.ui.sheets.isValidSpreadMonths("61"))
        assertTrue(com.example.ui.sheets.isValidSpreadMonths("12"))
        assertFalse(com.example.ui.sheets.isValidBackPayMonths("99"))
        assertTrue(com.example.ui.sheets.isValidBackPayMonths("1"))
        val bytes = ByteArray(300_000) { 1 }
        assertEquals(200_001, java.io.ByteArrayInputStream(bytes).readNBytesCompat(200_001).size)
        assertEquals(300_000, java.io.ByteArrayInputStream(bytes).readNBytesCompat(MAX_CSV_BYTES + 1).size)
    }
}
