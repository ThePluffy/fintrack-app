package com.example

import com.example.data.model.AccountEntity
import com.example.data.model.BudgetAllocationEntity
import com.example.data.model.BudgetEntity
import com.example.data.model.BudgetPeriod
import com.example.data.model.CategoryEntity
import com.example.data.model.ExpenseAllocationMode
import com.example.data.model.FixedItemEntity
import com.example.data.model.FixedItemType
import com.example.data.model.IncomeAllocationScope
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.MonthlySavingsEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.domain.AccountBalanceCalculations
import com.example.domain.AnnualPoolCalculations
import com.example.domain.BackupSerializer
import com.example.domain.BookingImpactCalculations
import com.example.domain.BudgetCalculations
import com.example.domain.CsvBankImporter
import com.example.domain.CsvMerchantRuleMatching
import com.example.domain.CsvPreviewEditing
import com.example.domain.DateUtils
import com.example.domain.FixedItemCalculations
import com.example.domain.MerchantNameExtractor
import com.example.domain.MonthlyTotalCalculations
import com.example.domain.OverviewCalculations
import com.example.domain.PlannerCalculations
import com.example.domain.PlannerItem
import com.example.domain.TrendAndForecastCalculations
import com.example.system.AppErrorLogger
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FinanceEngineUnitTest {

    @Test
    fun `merchant name extractor strips verbose bank and paypal text`() {
        val clean1 = MerchantNameExtractor.extractCleanName("PP.8123.PP . DEICHMANN SAGT DANKE 12.03.2026 Mandatsreferenz 9912")
        val clean2 = MerchantNameExtractor.extractCleanName("SEPA-Lastschrift REWE MARKT 55123 DE EREF+12345")
        assertEquals("Deichmann", clean1)
        assertEquals("REWE", clean2)
    }

    @Test
    fun `commerzbank csv bookings parse as normal expenses and affect balance and budget`() {
        val commerzbank = AccountEntity(id = 1, name = "Commerzbank", initialBalanceCents = 100_000L)
        val paypal = AccountEntity(id = 2, name = "PayPal", initialBalanceCents = 0L)
        val shopping = CategoryEntity(id = 10, name = "Shopping", iconKey = "shopping", colorHex = "#857AF5")
        val budget = BudgetEntity(id = 1, name = "Shopping", categoryId = 10, limitCents = 20_000L, period = BudgetPeriod.MONTHLY)

        val csv = """
            Buchungstag;Wertstellung;Umsatzart;Buchungstext;Betrag
            14.03.2026;14.03.2026;Lastschrift;PayPal (Europe) S.a.r.l. et Cie, S.C.A. PP.9123.PP;-49,90
            15.03.2026;15.03.2026;Kartenzahlung;ZALANDO SE BERLIN;-50,00
        """.trimIndent()

        val parsed = CsvBankImporter.parseCsv(
            csvContent = csv,
            targetAccount = commerzbank,
            allAccounts = listOf(commerzbank, paypal),
            categories = listOf(shopping),
            rules = emptyList(),
            existingTransactions = emptyList(),
            existingHashes = emptySet()
        )

        assertEquals(2, parsed.items.size)
        assertEquals(TransactionType.EXPENSE, parsed.items[0].type)
        assertEquals(TransactionType.EXPENSE, parsed.items[1].type)

        val entities = parsed.items.map { CsvPreviewEditing.toTransactionEntity(it) }
        val balances = AccountBalanceCalculations.computeAccountBalances(listOf(commerzbank, paypal), entities)
        assertEquals(100_000L - 4_990L - 5_000L, balances.first { it.account.id == 1L }.balanceCents)

        val progress = BudgetCalculations.computeBudgetProgressList(
            budgets = listOf(budget),
            categories = listOf(shopping),
            transactions = entities,
            allocations = emptyList(),
            selectedYearMonth = "2026-03"
        ).first()
        assertEquals(5_000L, progress.netSpentCents)
    }

    @Test
    fun `paypal csv duplicate detection skips overlapping exports and pending rows`() {
        val paypal = AccountEntity(id = 2, name = "PayPal", initialBalanceCents = 0L)
        val shopping = CategoryEntity(id = 10, name = "Shopping", iconKey = "shopping", colorHex = "#857AF5")

        val csv = """
            Datum;Name;Typ;Status;Brutto;Transaktionscode
            14.03.2026;Deichmann SE;Express-Checkout-Zahlung;Abgeschlossen;-49,90;TX123456
            14.03.2026;Deichmann SE;Express-Checkout-Zahlung;Abgeschlossen;-49,90;TX123456
            14.03.2026;Deichmann SE;Autorisierung;Ausstehend;-49,90;TX999999
        """.trimIndent()

        val parsed = CsvBankImporter.parseCsv(
            csvContent = csv,
            targetAccount = paypal,
            allAccounts = listOf(paypal),
            categories = listOf(shopping),
            rules = emptyList(),
            existingTransactions = emptyList(),
            existingHashes = emptySet()
        )

        // Pending authorization row skipped; second identical TX123456 flagged as duplicate
        assertEquals(2, parsed.items.size)
        assertFalse(parsed.items[0].isDuplicate)
        assertTrue(parsed.items[1].isDuplicate)
        assertEquals(1, parsed.skippedDuplicatesCount)
    }

    @Test
    fun `refund is automatically subtracted from matching budget`() {
        val shopping = CategoryEntity(id = 10, name = "Shopping", iconKey = "shopping", colorHex = "#857AF5")
        val budget = BudgetEntity(id = 1, name = "Shopping", categoryId = 10, limitCents = 20_000L, period = BudgetPeriod.MONTHLY)

        val txs = listOf(
            TransactionEntity(
                id = 1, merchantName = "Zalando", amountCents = 10_000L,
                type = TransactionType.EXPENSE, yearMonth = "2026-03", dayOfMonth = 10, dateKey = 20260310,
                accountId = 1, categoryId = 10
            ),
            TransactionEntity(
                id = 2, merchantName = "Zalando", amountCents = 4_000L,
                type = TransactionType.REFUND, yearMonth = "2026-03", dayOfMonth = 15, dateKey = 20260315,
                accountId = 1, categoryId = 10
            )
        )

        val progress = BudgetCalculations.computeBudgetProgressList(
            budgets = listOf(budget),
            categories = listOf(shopping),
            transactions = txs,
            allocations = emptyList(),
            selectedYearMonth = "2026-03"
        ).first()

        assertEquals(10_000L, progress.spentCents)
        assertEquals(4_000L, progress.refundedCents)
        assertEquals(6_000L, progress.netSpentCents)
        assertEquals(30, progress.percentInt)
    }

    @Test
    fun `annual spread without fixposten and custom range spread calculate monthly slices`() {
        val vacation = TransactionEntity(
            merchantName = "Urlaub Spanien", amountCents = 120_000L,
            type = TransactionType.EXPENSE, yearMonth = "2026-03", dayOfMonth = 1, dateKey = 20260301,
            accountId = 1, categoryId = 5,
            allocationMode = ExpenseAllocationMode.ANNUAL_SPREAD,
            spreadStartYearMonth = "2026-03",
            spreadMonthsCount = 12,
            fixedItemId = null
        )
        val semesterTicket = TransactionEntity(
            merchantName = "Semesterticket", amountCents = 30_000L,
            type = TransactionType.EXPENSE, yearMonth = "2026-03", dayOfMonth = 1, dateKey = 20260301,
            accountId = 1, categoryId = 6,
            allocationMode = ExpenseAllocationMode.CUSTOM_RANGE,
            spreadStartYearMonth = "2026-03",
            spreadMonthsCount = 3
        )

        assertEquals(10_000L, BookingImpactCalculations.expenseImpactForMonth(vacation, "2026-03"))
        assertEquals(10_000L, BookingImpactCalculations.expenseImpactForMonth(vacation, "2026-08"))
        assertEquals(0L, BookingImpactCalculations.expenseImpactForMonth(vacation, "2027-03"))

        assertEquals(10_000L, BookingImpactCalculations.expenseImpactForMonth(semesterTicket, "2026-03"))
        assertEquals(10_000L, BookingImpactCalculations.expenseImpactForMonth(semesterTicket, "2026-05"))
        assertEquals(0L, BookingImpactCalculations.expenseImpactForMonth(semesterTicket, "2026-06"))
    }

    @Test
    fun `protected monthly savings do not flow into free year money and partial allocations transfer cleanly`() {
        val income = FixedItemEntity(id = 1, title = "Gehalt", amountCents = 200_000L, type = FixedItemType.INCOME)
        val rent = FixedItemEntity(id = 2, title = "Miete", amountCents = 80_000L, type = FixedItemType.EXPENSE)
        val expense = TransactionEntity(
            id = 1, merchantName = "REWE", amountCents = 20_000L,
            type = TransactionType.EXPENSE, yearMonth = "2025-01", dayOfMonth = 10, dateKey = 20250110,
            accountId = 1, categoryId = 1
        )
        val bonusAnnual = TransactionEntity(
            id = 2, merchantName = "Steuererstattung", amountCents = 50_000L,
            type = TransactionType.INCOME, yearMonth = "2025-01", dayOfMonth = 20, dateKey = 20250120,
            accountId = 1, categoryId = 2, incomeAllocationScope = IncomeAllocationScope.ANNUAL
        )
        // Month net = 2000 - 800 - 200 = 1000 EUR; User protects 400 EUR as savings -> 600 EUR left + 500 EUR annual bonus = 1100 EUR
        val saved = listOf(MonthlySavingsEntity(yearMonth = "2025-01", savedCents = 40_000L))
        // User allocates 300 EUR of free year money to a budget -> 800 EUR free year money left
        val allocations = listOf(BudgetAllocationEntity(budgetId = 1, year = 2025, targetYearMonth = "2025-01", amountCents = 30_000L))

        val freeYear = AnnualPoolCalculations.computeFreeYearMoneyCents(
            year = 2025,
            fixedItems = listOf(income, rent),
            transactions = listOf(expense, bonusAnnual),
            monthlySavings = saved,
            allocations = allocations
        )
        assertEquals(80_000L, freeYear)
    }

    @Test
    fun `what-if planner divides shared costs and detects deficit`() {
        val items = listOf(
            PlannerItem(id = "1", title = "BAföG", amountCents = 90_000L, isIncome = true),
            PlannerItem(id = "2", title = "Miete", amountCents = 120_000L, divisor = 2), // 600 EUR
            PlannerItem(id = "3", title = "Internet", amountCents = 4_000L, divisor = 2), // 20 EUR
            PlannerItem(id = "4", title = "Lebensmittel", amountCents = 35_000L, isBudget = true)
        )
        val result = PlannerCalculations.computePlannerResult(items)
        assertEquals(90_000L, result.totalIncomeCents)
        assertEquals(62_000L, result.totalFixedExpensesCents)
        assertEquals(35_000L, result.totalBudgetsCents)
        assertEquals(-7_000L, result.netBalanceCents)
        assertTrue(result.isInDeficit)
        assertTrue(result.recommendations.isNotEmpty())
    }

    @Test
    fun `commerzbank csv with metadata preamble multiline quoted text and trailing minus parses cleanly`() {
        val commerzbank = AccountEntity(id = 1, name = "Commerzbank", initialBalanceCents = 100_000L)
        val food = CategoryEntity(id = 1, name = "Lebensmittel", iconKey = "shopping_cart", colorHex = "#34D3C5")

        val csv = """
            "Kontonummer";"DE1234567890"
            "Zeitraum";"01.03.2026 - 31.03.2026"

            "Buchungstag";"Wertstellung";"Umsatzart";"Buchungstext";"Betrag";"Währung"
            "18.03.2026";"18.03.2026";"Lastschrift";"REWE MARKT 55123
            EREF+998877
            KREF+112233";"42,50-";"EUR"
            "19.03.2026";"19.03.2026";"Gutschrift";"ARBEITGEBER GMBH
            GEHALT MAERZ";"2.450,00";"EUR"
        """.trimIndent()

        val parsed = CsvBankImporter.parseCsv(
            csvContent = csv,
            targetAccount = commerzbank,
            allAccounts = listOf(commerzbank),
            categories = listOf(food),
            rules = emptyList(),
            existingTransactions = emptyList(),
            existingHashes = emptySet()
        )

        assertEquals(2, parsed.items.size)
        assertEquals(4_250L, parsed.items[0].amountCents)
        assertEquals(TransactionType.EXPENSE, parsed.items[0].type)
        assertEquals("2026-03", parsed.items[0].yearMonth)
        assertEquals(245_000L, parsed.items[1].amountCents)
        assertEquals(TransactionType.INCOME, parsed.items[1].type)
    }

    @Test
    fun `paypal repeated incoming transfers from same person auto-categorize to Freizeit and offset budget`() {
        val paypal = AccountEntity(id = 2, name = "PayPal", initialBalanceCents = 0L)
        val freizeit = CategoryEntity(id = 5, name = "Freizeit & Sport", iconKey = "sports", colorHex = "#857AF5")
        val budget = BudgetEntity(id = 1, name = "Freizeit", categoryId = 5, limitCents = 15_000L, period = BudgetPeriod.MONTHLY)

        val csv = """
            Datum;Name;Typ;Status;Brutto;Transaktionscode
            10.03.2026;Max Mustermann;Zahlung erhalten;Abgeschlossen;15,00;PP001
            14.03.2026;Max Mustermann;Zahlung erhalten;Abgeschlossen;20,00;PP002
            15.03.2026;Einmalig Person;Zahlung erhalten;Abgeschlossen;10,00;PP003
            20.03.2026;Max Mustermann;Zahlung erhalten;Abgeschlossen;5,00;PP004
        """.trimIndent()

        val parsed = CsvBankImporter.parseCsv(
            csvContent = csv,
            targetAccount = paypal,
            allAccounts = listOf(paypal),
            categories = listOf(freizeit),
            rules = emptyList(),
            existingTransactions = emptyList(),
            existingHashes = emptySet()
        )

        assertEquals(4, parsed.items.size)
        // Max Mustermann appears 3 times (PAYPAL_REPEAT_SENDER_MIN) -> Freizeit & Sport as a guess, still to review
        assertEquals(5L, parsed.items[0].categoryId)
        assertTrue(parsed.items[0].needsCategoryReview)
        assertEquals(5L, parsed.items[1].categoryId)
        assertEquals(5L, parsed.items[3].categoryId)
        // Einmalig Person appears only 1 time -> stays uncategorized
        assertTrue(parsed.items[2].categoryId == null)

        // Check that incoming Freizeit repayments offset Freizeit spending
        val kinoExpense = TransactionEntity(
            id = 99, merchantName = "Cinestar", amountCents = 6_000L,
            type = TransactionType.EXPENSE, yearMonth = "2026-03", dayOfMonth = 9, dateKey = 20260309,
            accountId = 2, categoryId = 5
        )
        val allTxs = listOf(kinoExpense) + parsed.items.map { CsvPreviewEditing.toTransactionEntity(it) }
        val progress = BudgetCalculations.computeBudgetProgressList(
            budgets = listOf(budget),
            categories = listOf(freizeit),
            transactions = allTxs,
            allocations = emptyList(),
            selectedYearMonth = "2026-03"
        ).first()
        assertEquals(6_000L, progress.spentCents)
        assertEquals(4_000L, progress.refundedCents)
        assertEquals(2_000L, progress.netSpentCents)
    }

    @Test
    fun `manual rounded euro booking is automatically matched for reconciliation during csv import`() {
        val commerzbank = AccountEntity(id = 1, name = "Commerzbank", initialBalanceCents = 100_000L)
        val food = CategoryEntity(id = 1, name = "Lebensmittel", iconKey = "shopping_cart", colorHex = "#34D3C5")
        val manualRewe = TransactionEntity(
            id = 42L,
            merchantName = "REWE",
            amountCents = 2_000L, // User entered 20 € rounded without cents
            type = TransactionType.EXPENSE,
            yearMonth = "2026-03",
            dayOfMonth = 17,
            dateKey = 20260317,
            accountId = 1L,
            categoryId = 1L,
            externalHash = null,
            isAutoGeneratedFixed = false
        )

        val csv = """
            Buchungstag;Wertstellung;Umsatzart;Buchungstext;Betrag
            18.03.2026;18.03.2026;Lastschrift;REWE MARKT 55123 DE;-19,87
        """.trimIndent()

        val parsed = CsvBankImporter.parseCsv(
            csvContent = csv,
            targetAccount = commerzbank,
            allAccounts = listOf(commerzbank),
            categories = listOf(food),
            rules = emptyList(),
            existingTransactions = listOf(manualRewe),
            existingHashes = emptySet()
        )

        assertEquals(1, parsed.items.size)
        assertEquals(1, parsed.reconciledManualCount)
        assertEquals(42L, parsed.items[0].reconcileTargetTxId)
        assertEquals(2_000L, parsed.items[0].reconcilePreviousAmountCents)
        assertEquals(1_987L, parsed.items[0].amountCents)
        assertEquals(1L, parsed.items[0].categoryId)
        assertFalse(parsed.items[0].needsCategoryReview)
    }

    @Test
    fun `trade republic interest payout is categorized as Zinsen income and not Trade Republic`() {
        val tr = AccountEntity(id = 3, name = "Trade Republic", initialBalanceCents = 500_000L)
        val zinsenCat = CategoryEntity(
            id = 20,
            name = "Zinsen",
            iconKey = "trending_up",
            colorHex = "#10B981",
            isIncome = true
        )

        val csv = """
            Datum;Typ;Beschreibung;Betrag
            01.03.2026;Zinsen;Trade Republic Zinszahlung Februar;14,28
        """.trimIndent()

        val parsed = CsvBankImporter.parseCsv(
            csvContent = csv,
            targetAccount = tr,
            allAccounts = listOf(tr),
            categories = listOf(zinsenCat),
            rules = emptyList(),
            existingTransactions = emptyList(),
            existingHashes = emptySet()
        )

        assertEquals(1, parsed.items.size)
        val item = parsed.items[0]
        assertEquals("Zinsen", item.merchantName)
        assertEquals(TransactionType.INCOME, item.type)
        assertEquals(20L, item.categoryId)
        assertEquals(1_428L, item.amountCents)
        assertFalse(item.needsCategoryReview)
    }

    @Test
    fun `csv import classifies bookings cleanly as expense or income`() {
        val commerzbank = AccountEntity(id = 1, name = "Commerzbank", initialBalanceCents = 100_000L)
        val tr = AccountEntity(id = 3, name = "Trade Republic", initialBalanceCents = 200_000L)
        val food = CategoryEntity(id = 1, name = "Lebensmittel", iconKey = "shopping_cart", colorHex = "#34D3C5")

        val csv = """
            Buchungstag;Wertstellung;Umsatzart;Buchungstext;Betrag
            10.03.2026;10.03.2026;Überweisung;Erika Muster Umbuchung;-250,00
            11.03.2026;11.03.2026;Gutschrift;Max Beispiel;120,00
            12.03.2026;12.03.2026;Lastschrift;REWE MARKT 55123;-32,40
        """.trimIndent()

        val parsed = CsvBankImporter.parseCsv(
            csvContent = csv,
            targetAccount = commerzbank,
            allAccounts = listOf(commerzbank, tr),
            categories = listOf(food),
            rules = emptyList(),
            existingTransactions = emptyList(),
            existingHashes = emptySet()
        )

        assertEquals(3, parsed.items.size)
        assertEquals(TransactionType.EXPENSE, parsed.items[0].type)
        assertEquals(TransactionType.INCOME, parsed.items[1].type)
        assertEquals(TransactionType.EXPENSE, parsed.items[2].type)
    }

    @Test
    fun `date utils strictly uses Europe Berlin timezone and calculates date key gaps`() {
        assertEquals("Europe/Berlin", DateUtils.berlinTimeZone.id)
        assertEquals(1, DateUtils.daysBetweenDateKeys(20260317, 20260318))
        assertEquals(3, DateUtils.daysBetweenDateKeys(20260227, 20260302))
    }

    @Test
    fun `app error logger persists entries formats clipboard text and clears cleanly`() {
        val tmpFile = File.createTempFile("fk_error_log_test", ".json")
        try {
            AppErrorLogger.initForFile(tmpFile)
            AppErrorLogger.clearAll()

            AppErrorLogger.logError("CSV-Import", "Kopfzeile nicht erkannt", details = "Zeile 1 leer")
            AppErrorLogger.logError("Google-Suche", "Zeitlimit überschritten", details = "Händler: XYZ")

            val logged = AppErrorLogger.logs.value
            assertEquals(2, logged.size)
            assertEquals("Google-Suche", logged[0].source)
            assertNotNull(logged[0].id)

            // Re-init from disk to verify persistence
            AppErrorLogger.initForFile(tmpFile)
            assertEquals(2, AppErrorLogger.logs.value.size)

            val clipText = AppErrorLogger.formatAllForClipboard()
            assertTrue(clipText.contains("CSV-Import"))
            assertTrue(clipText.contains("Google-Suche"))

            AppErrorLogger.removeEntry(logged[0].id)
            assertEquals(1, AppErrorLogger.logs.value.size)

            AppErrorLogger.clearAll()
            assertTrue(AppErrorLogger.logs.value.isEmpty())
        } finally {
            tmpFile.delete()
        }
    }

    @Test
    fun `applyCategoryToMerchant updates all matching non-duplicate bookings immediately`() {
        val commerzbank = AccountEntity(id = 1, name = "Commerzbank", initialBalanceCents = 100_000L)
        val paypal = AccountEntity(id = 2, name = "PayPal", initialBalanceCents = 0L)
        val food = CategoryEntity(id = 1, name = "Lebensmittel", iconKey = "shopping_cart", colorHex = "#34D3C5")
        val shopping = CategoryEntity(id = 2, name = "Shopping", iconKey = "shopping", colorHex = "#857AF5")

        val csv = """
            Buchungstag;Wertstellung;Umsatzart;Buchungstext;Betrag
            01.03.2026;01.03.2026;Kartenzahlung;Kaffeerösterei Nord GmbH;-4,50
            05.03.2026;05.03.2026;Kartenzahlung;Kaffeerösterei Nord GmbH;-8,20
            09.03.2026;09.03.2026;Kartenzahlung;Kaffeerösterei Nord GmbH;-6,00
            10.03.2026;10.03.2026;Kartenzahlung;Buchladen Mitte;-19,99
        """.trimIndent()

        val parsed = CsvBankImporter.parseCsv(
            csvContent = csv,
            targetAccount = commerzbank,
            allAccounts = listOf(commerzbank, paypal),
            categories = listOf(food, shopping),
            rules = emptyList(),
            existingTransactions = emptyList(),
            existingHashes = emptySet()
        )
        assertEquals(4, parsed.items.size)

        val firstCoffeeId = parsed.items[0].id
        val (updated, count) = CsvPreviewEditing.applyCategoryToMerchant(parsed.items, firstCoffeeId, food.id)

        assertEquals(3, count)
        // All 3 bookings of the same merchant now have categoryId == food.id and needsCategoryReview == false
        assertEquals(food.id, updated[0].categoryId)
        assertEquals(food.id, updated[1].categoryId)
        assertEquals(food.id, updated[2].categoryId)
        assertFalse(updated[0].needsCategoryReview)
        assertFalse(updated[1].needsCategoryReview)
        assertFalse(updated[2].needsCategoryReview)
        // Other merchant remains untouched
        assertTrue(updated[3].categoryId == null)
    }

    @Test
    fun `matchesMerchantRule matches both clean merchant name and raw purpose case-insensitively`() {
        val rule = MerchantRuleEntity(
            id = 1,
            pattern = "deichmann",
            displayNameOverride = "Deichmann",
            categoryId = 2L
        )
        assertTrue(CsvMerchantRuleMatching.matchesMerchantRule("Deichmann", "Kartenzahlung", rule))
        assertTrue(CsvMerchantRuleMatching.matchesMerchantRule("Unbekannt", "SEPA DEICHMANN SE FILIALE 42", rule))
        assertFalse(CsvMerchantRuleMatching.matchesMerchantRule("REWE", "SEPA REWE MARKT", rule))
    }

    @Test
    fun `date utils utc picker millis round-trips calendar dates without timezone shift`() {
        val cases = listOf(
            "2026-01" to 1,
            "2024-02" to 29, // leap day
            "2026-03" to 29, // EU DST spring forward in Europe/Berlin
            "2026-10" to 25, // EU DST fall back in Europe/Berlin
            "2026-12" to 31
        )
        for ((ym, day) in cases) {
            val utcMillis = DateUtils.yearMonthDayToUtcPickerMillis(ym, day)
            val (outYm, outDay) = DateUtils.utcPickerMillisToYearMonthAndDay(utcMillis)
            assertEquals("YearMonth mismatch for $ym-$day", ym, outYm)
            assertEquals("Day mismatch for $ym-$day", day, outDay)
        }
    }

    @Test
    fun `trade republic english csv extracts merchants parses transfer_instant_inbound as income and isolates generic rows`() {
        val tr = AccountEntity(id = 3, name = "Trade Republic", initialBalanceCents = 500_000L)
        val food = CategoryEntity(id = 1, name = "Essen & Trinken", iconKey = "restaurant", colorHex = "#F59E0B")
        val zinsen = CategoryEntity(id = 2, name = "Zinsen", iconKey = "trending_up", colorHex = "#10B981", isIncome = true)

        val csv = """
            date;type;title;subtitle;amount
            28.01.2026;card_transaction;Unperfekthaus;Kartenzahlung;-12,50
            28.01.2026;card_transaction;Card transaction;Bäckerei Schmidt;-4,20
            28.01.2026;card_transaction;;;-2,66
            28.01.2026;card_transaction;;;-2,86
            29.01.2026;transfer_instant_inbound;;;1.000,00
            30.01.2026;card_refund;Amazon;Erstattung;39,90
            31.01.2026;interest_payout;Interest;;14,50
        """.trimIndent()

        val parsed = CsvBankImporter.parseCsv(
            csvContent = csv,
            targetAccount = tr,
            allAccounts = listOf(tr),
            categories = listOf(food, zinsen),
            rules = emptyList(),
            existingTransactions = emptyList(),
            existingHashes = emptySet()
        )

        assertEquals(7, parsed.items.size)

        // Row 0: real merchant from title
        assertEquals("Unperfekthaus", parsed.items[0].merchantName)
        assertEquals(TransactionType.EXPENSE, parsed.items[0].type)
        assertFalse(parsed.items[0].hasGenericMerchantName)
        assertTrue(parsed.items[0].rawCsvDetails.contains("Unperfekthaus"))

        // Row 1: generic "Card transaction" in title skipped -> real merchant picked from subtitle!
        assertEquals("Bäckerei Schmidt", parsed.items[1].merchantName)
        assertFalse(parsed.items[1].hasGenericMerchantName)

        // Rows 2 & 3: genuinely missing merchant -> friendly German label + generic flag set
        assertEquals("Kartenzahlung (ohne Händler)", parsed.items[2].merchantName)
        assertTrue(parsed.items[2].hasGenericMerchantName)
        assertTrue(parsed.items[3].hasGenericMerchantName)

        // Assigning category to row 2 must NOT blindly bulk-update unrelated generic row 3!
        val (afterCat, affectedCount) = CsvPreviewEditing.applyCategoryToMerchant(parsed.items, parsed.items[2].id, food.id)
        assertEquals(1, affectedCount)
        assertEquals(food.id, afterCat[2].categoryId)
        assertTrue(afterCat[3].categoryId == null)

        // Row 4: transfer_instant_inbound -> regular INCOME
        assertEquals(TransactionType.INCOME, parsed.items[4].type)
        assertEquals("Einzahlung (Überweisung)", parsed.items[4].merchantName)

        // Row 5: positive Amazon booking -> automatically Refund
        assertEquals(TransactionType.REFUND, parsed.items[5].type)
        assertTrue(parsed.items[5].isRefundDetected)

        // Row 6: interest_payout -> Zinsen income
        assertEquals("Zinsen", parsed.items[6].merchantName)
        assertEquals(TransactionType.INCOME, parsed.items[6].type)
        assertEquals(zinsen.id, parsed.items[6].categoryId)

        // Interactive edit of row 2 gives it a real merchant name and clears hasGenericMerchantName
        val (edited, editCount) = CsvPreviewEditing.updatePreviewItemDetails(
            items = parsed.items,
            itemId = parsed.items[2].id,
            newMerchantName = "Kiosk Bahnhof",
            newType = TransactionType.EXPENSE,
            newCategoryId = food.id,
            applyToSameGroup = false
        )
        assertEquals(1, editCount)
        assertEquals("Kiosk Bahnhof", edited[2].merchantName)
        assertFalse(edited[2].hasGenericMerchantName)
        assertEquals(food.id, edited[2].categoryId)
        assertFalse(edited[2].needsCategoryReview)
    }

    @Test
    fun `trade republic german statement csv with Zahlungseingang and Zahlungsausgang parses signs cleanly`() {
        val tr = AccountEntity(id = 3, name = "Trade Republic", initialBalanceCents = 0L)
        val food = CategoryEntity(id = 1, name = "Lebensmittel", iconKey = "shopping_cart", colorHex = "#34D3C5")

        val csv = """
            Datum;Typ;Beschreibung;Zahlungseingang;Zahlungsausgang;Saldo
            28.01.2026;Kartentransaktion;REWE Markt 123;;18,45;981,55
            29.01.2026;Überweisung;Einzahlung von Girokonto;1.000,00;;1.981,55
        """.trimIndent()

        val parsed = CsvBankImporter.parseCsv(
            csvContent = csv,
            targetAccount = tr,
            allAccounts = listOf(tr),
            categories = listOf(food),
            rules = emptyList(),
            existingTransactions = emptyList(),
            existingHashes = emptySet()
        )

        assertEquals(2, parsed.items.size)
        assertEquals("REWE", parsed.items[0].merchantName)
        assertEquals(TransactionType.EXPENSE, parsed.items[0].type)
        assertEquals(1_845L, parsed.items[0].amountCents)
        assertEquals(food.id, parsed.items[0].categoryId)

        assertEquals(TransactionType.INCOME, parsed.items[1].type)
        assertEquals(100_000L, parsed.items[1].amountCents)
    }

    @Test
    fun `annual expense category does not reduce monthly available or trends but counts in annual budget and free year pool`() {
        val salary = FixedItemEntity(id = 1, title = "Gehalt", amountCents = 300_000L, type = FixedItemType.INCOME)
        val rent = FixedItemEntity(id = 2, title = "Miete", amountCents = 100_000L, type = FixedItemType.EXPENSE)

        val foodCat = CategoryEntity(
            id = 1, name = "Lebensmittel", iconKey = "shopping_cart", colorHex = "#34D3C5",
            isIncome = false, budgetPeriod = BudgetPeriod.MONTHLY
        )
        val urlaubCat = CategoryEntity(
            id = 2, name = "Urlaub", iconKey = "flight", colorHex = "#38BDF8",
            isIncome = false, budgetPeriod = BudgetPeriod.ANNUAL
        )
        val elektronikCat = CategoryEntity(
            id = 3, name = "Elektronik", iconKey = "devices", colorHex = "#857AF5",
            isIncome = false, budgetPeriod = BudgetPeriod.ANNUAL
        )
        val categories = listOf(foodCat, urlaubCat, elektronikCat)

        val foodBudget = BudgetEntity(
            id = 10, name = "Lebensmittel", categoryId = 1, limitCents = 40_000L, period = BudgetPeriod.MONTHLY
        )
        val urlaubBudget = BudgetEntity(
            id = 11, name = "Urlaub", categoryId = 2, limitCents = 120_000L, period = BudgetPeriod.ANNUAL
        )
        val budgets = listOf(foodBudget, urlaubBudget)

        val txs = listOf(
            // Monthly expense inside food budget: 150 EUR
            TransactionEntity(
                id = 1, merchantName = "REWE", amountCents = 15_000L,
                type = TransactionType.EXPENSE, yearMonth = "2025-03", dayOfMonth = 5, dateKey = 20250305,
                accountId = 1, categoryId = 1
            ),
            // Annual expense in Urlaub (has annual budget): 600 EUR
            TransactionEntity(
                id = 2, merchantName = "Lufthansa", amountCents = 60_000L,
                type = TransactionType.EXPENSE, yearMonth = "2025-03", dayOfMonth = 10, dateKey = 20250310,
                accountId = 1, categoryId = 2
            ),
            // Annual expense in Elektronik (NO annual budget yet): 200 EUR
            TransactionEntity(
                id = 3, merchantName = "MediaMarkt", amountCents = 20_000L,
                type = TransactionType.EXPENSE, yearMonth = "2025-03", dayOfMonth = 12, dateKey = 20250312,
                accountId = 1, categoryId = 3
            )
        )

        val progressList = BudgetCalculations.computeBudgetProgressList(
            budgets = budgets,
            categories = categories,
            transactions = txs,
            allocations = emptyList(),
            selectedYearMonth = "2025-03"
        )
        val urlaubProgress = progressList.first { it.budget.id == 11L }
        assertEquals(60_000L, urlaubProgress.netSpentCents)
        assertEquals(50, urlaubProgress.percentInt)

        val overview = OverviewCalculations.computeOverviewSummary(
            selectedYearMonth = "2025-03",
            financialMonthStartDay = 1,
            fixedItems = listOf(salary, rent),
            budgets = budgets,
            categories = categories,
            transactions = txs,
            allocations = emptyList()
        )
        // Monthly available = 3000 - 1000 (Miete) - 150 (spent from the food budget) = 1850 EUR.
        // Urlaub (600 EUR) & Elektronik (200 EUR) must NOT reduce monthly available!
        assertEquals(185_000L, overview.availableCents)
        assertEquals(0L, overview.unbudgetedVariableExpensesCents)
        assertEquals(80_000L, overview.annualCategoryExpensesInMonthCents)

        // Monthly Trends exclude annual-category expenses (only Miete 1000 + REWE 150 = 1150 EUR)
        val trends = TrendAndForecastCalculations.computeTrends(
            selectedYearMonth = "2025-03",
            fixedItems = listOf(salary, rent),
            transactions = txs,
            categories = categories,
            budgets = budgets
        )
        assertEquals(115_000L, trends.last().expenseCents)

        // Annual Pool Breakdown (for 2025, only 2025-03 has transactions):
        // Month surplus (excl. annual expenses) = 3000 - 1000 - 150 = 1850 EUR
        // Annual category expenses = 600 + 200 = 800 EUR (200 EUR unbudgeted)
        // Free year money = 1850 - 800 = 1050 EUR
        val pool = AnnualPoolCalculations.computeAnnualPoolBreakdown(
            year = 2025,
            fixedItems = listOf(salary, rent),
            transactions = txs,
            monthlySavings = emptyList(),
            allocations = emptyList(),
            categories = categories,
            budgets = budgets
        )
        assertEquals(80_000L, pool.annualCategoryExpensesCents)
        assertEquals(20_000L, pool.unbudgetedAnnualExpensesCents)
        assertEquals(105_000L, pool.freeYearMoneyCents)
    }

    @Test
    fun `annual income category flows into free year money instead of monthly income and csv importer sets annual scope`() {
        val tr = AccountEntity(id = 3, name = "Trade Republic", initialBalanceCents = 500_000L)
        val zinsenCat = CategoryEntity(
            id = 20, name = "Zinsen", iconKey = "trending_up", colorHex = "#10B981",
            isIncome = true, budgetPeriod = BudgetPeriod.ANNUAL
        )
        val gehaltCat = CategoryEntity(
            id = 21, name = "Einkommen", iconKey = "payments", colorHex = "#10B981",
            isIncome = true, budgetPeriod = BudgetPeriod.MONTHLY
        )
        val categories = listOf(zinsenCat, gehaltCat)

        val csv = """
            Datum;Typ;Beschreibung;Betrag
            01.03.2025;Zinsen;Trade Republic Zinszahlung Februar;45,00
        """.trimIndent()

        val parsed = CsvBankImporter.parseCsv(
            csvContent = csv,
            targetAccount = tr,
            allAccounts = listOf(tr),
            categories = categories,
            rules = emptyList(),
            existingTransactions = emptyList(),
            existingHashes = emptySet()
        )
        val importedTx = CsvPreviewEditing.toTransactionEntity(parsed.items.single(), categories)
        assertEquals(IncomeAllocationScope.ANNUAL, importedTx.incomeAllocationScope)

        val salary = FixedItemEntity(id = 1, title = "Gehalt", amountCents = 200_000L, type = FixedItemType.INCOME)
        // Monthly income must NOT include annual-scoped Zinsen (stays 2000 EUR)
        val monthlyIncome = MonthlyTotalCalculations.computeMonthlyIncomeCents(
            yearMonth = "2025-03",
            fixedItems = listOf(salary),
            transactions = listOf(importedTx),
            categories = categories
        )
        assertEquals(200_000L, monthlyIncome)

        // Annual pool includes Zinsen (+45 EUR) directly in annualScopedIncomeCents & freeYearMoneyCents
        val pool = AnnualPoolCalculations.computeAnnualPoolBreakdown(
            year = 2025,
            fixedItems = listOf(salary),
            transactions = listOf(importedTx),
            monthlySavings = emptyList(),
            allocations = emptyList(),
            categories = categories,
            budgets = emptyList()
        )
        assertEquals(4_500L, pool.annualScopedIncomeCents)
        assertEquals(204_500L, pool.freeYearMoneyCents)
    }

    @Test
    fun `backup serializer resolves explicit category budgetPeriod and infers annual period for legacy backups`() {
        val annualBudgetCatIds = setOf(4L)

        // Explicit budgetPeriod values from current backups are preserved (even if overriding defaults)
        assertEquals(
            BudgetPeriod.MONTHLY,
            BackupSerializer.resolveRestoredCategoryBudgetPeriod(BudgetPeriod.MONTHLY, 2L, "Urlaub", annualBudgetCatIds)
        )
        assertEquals(
            BudgetPeriod.ANNUAL,
            BackupSerializer.resolveRestoredCategoryBudgetPeriod(BudgetPeriod.ANNUAL, 1L, "Lebensmittel", annualBudgetCatIds)
        )

        // Legacy backups without budgetPeriod infer ANNUAL for Urlaub, Zinsen, and categories linked to ANNUAL budgets
        assertEquals(
            BudgetPeriod.MONTHLY,
            BackupSerializer.resolveRestoredCategoryBudgetPeriod(null, 1L, "Lebensmittel", annualBudgetCatIds)
        )
        assertEquals(
            BudgetPeriod.ANNUAL,
            BackupSerializer.resolveRestoredCategoryBudgetPeriod(null, 2L, "Urlaub", annualBudgetCatIds)
        )
        assertEquals(
            BudgetPeriod.ANNUAL,
            BackupSerializer.resolveRestoredCategoryBudgetPeriod(null, 3L, "Zinsen", annualBudgetCatIds)
        )
        assertEquals(
            BudgetPeriod.ANNUAL,
            BackupSerializer.resolveRestoredCategoryBudgetPeriod(null, 4L, "Elektronik", annualBudgetCatIds)
        )
    }

    @Test
    fun `cross-month refund offsets target purchase month in budgets overview trends and ytd while preserving bank balance`() {
        val acc = AccountEntity(id = 1, name = "Commerzbank", initialBalanceCents = 100_000L)
        val salary = FixedItemEntity(id = 1, title = "Gehalt", amountCents = 200_000L, type = FixedItemType.INCOME)
        val shopping = CategoryEntity(
            id = 10, name = "Shopping", iconKey = "shopping", colorHex = "#857AF5",
            isIncome = false, budgetPeriod = BudgetPeriod.MONTHLY
        )
        val shoppingBudget = BudgetEntity(
            id = 1, name = "Shopping", categoryId = 10, limitCents = 20_000L, period = BudgetPeriod.MONTHLY
        )

        val purchase = TransactionEntity(
            id = 100L, merchantName = "Zalando", amountCents = 10_000L,
            type = TransactionType.EXPENSE, yearMonth = "2025-02", dayOfMonth = 27, dateKey = 20250227,
            accountId = 1L, categoryId = 10L
        )
        val crossMonthRefund = TransactionEntity(
            id = 101L, merchantName = "Zalando", amountCents = 4_000L,
            type = TransactionType.REFUND, yearMonth = "2025-03", dayOfMonth = 4, dateKey = 20250304,
            accountId = 1L, categoryId = 10L,
            linkedRefundTxId = 100L,
            refundTargetYearMonth = "2025-02"
        )
        val txs = listOf(purchase, crossMonthRefund)

        // February budget receives the 40 EUR refund -> netSpent = 60 EUR
        val febProgress = BudgetCalculations.computeBudgetProgressList(
            budgets = listOf(shoppingBudget),
            categories = listOf(shopping),
            transactions = txs,
            allocations = emptyList(),
            selectedYearMonth = "2025-02"
        ).first()
        assertEquals(10_000L, febProgress.spentCents)
        assertEquals(4_000L, febProgress.refundedCents)
        assertEquals(6_000L, febProgress.netSpentCents)

        // March budget does NOT get the refund (it was attributed to February)
        val marProgress = BudgetCalculations.computeBudgetProgressList(
            budgets = listOf(shoppingBudget),
            categories = listOf(shopping),
            transactions = txs,
            allocations = emptyList(),
            selectedYearMonth = "2025-03"
        ).first()
        assertEquals(0L, marProgress.spentCents)
        assertEquals(0L, marProgress.refundedCents)
        assertEquals(0L, marProgress.netSpentCents)

        // Trends: Feb has 60 EUR net expense, Mar has 0 EUR
        val trends = TrendAndForecastCalculations.computeTrends(
            selectedYearMonth = "2025-03",
            fixedItems = listOf(salary),
            transactions = txs,
            categories = listOf(shopping),
            budgets = listOf(shoppingBudget)
        )
        val febTrend = trends.first { it.yearMonth == "2025-02" }
        val marTrend = trends.first { it.yearMonth == "2025-03" }
        assertEquals(6_000L, febTrend.expenseCents)
        assertEquals(0L, marTrend.expenseCents)

        // Account balance stays exact (1000 - 100 + 40 = 940 EUR)
        val balances = AccountBalanceCalculations.computeAccountBalances(listOf(acc), txs)
        assertEquals(94_000L, balances.single().balanceCents)

        // YTD 2025 includes the cross-month refund attributed to 2025-02 -> ongoingExpensesCents == 60 EUR
        val ytd2025 = TrendAndForecastCalculations.computeYearToDateSummary(
            year = 2025,
            transactions = txs
        )
        assertEquals(6_000L, ytd2025.ongoingExpensesCents)

        // Cross-year refund (booked in 2026-01, attributed to 2025-12) reduces 2025 YTD and not 2026 YTD
        val crossYearRefund = TransactionEntity(
            id = 102L, merchantName = "Zalando", amountCents = 1_000L,
            type = TransactionType.REFUND, yearMonth = "2026-01", dayOfMonth = 3, dateKey = 20260103,
            accountId = 1L, categoryId = 10L,
            linkedRefundTxId = 100L,
            refundTargetYearMonth = "2025-12"
        )
        assertEquals(
            5_000L,
            TrendAndForecastCalculations.computeYearToDateSummary(2025, txs + crossYearRefund).ongoingExpensesCents
        )
        assertEquals(
            0L,
            TrendAndForecastCalculations.computeYearToDateSummary(2026, txs + crossYearRefund).ongoingExpensesCents
        )
    }

    @Test
    fun `linked real booking overrides planned fixed item amount both lower and higher and ignores duplicate auto placeholder`() {
        val salaryFix = FixedItemEntity(id = 1L, title = "Gehalt", amountCents = 250_000L, type = FixedItemType.INCOME)
        val rentFix = FixedItemEntity(id = 2L, title = "Miete", amountCents = 90_000L, type = FixedItemType.EXPENSE)
        val powerFix = FixedItemEntity(id = 3L, title = "Strom", amountCents = 10_000L, type = FixedItemType.EXPENSE)
        val fixedItems = listOf(salaryFix, rentFix, powerFix)

        val txsMarch = listOf(
            // Real salary booking LOWER than planned (2200 instead of 2500) + duplicate auto placeholder
            TransactionEntity(
                id = 10L, merchantName = "Arbeitgeber", amountCents = 220_000L,
                type = TransactionType.INCOME, yearMonth = "2025-03", dayOfMonth = 28, dateKey = 20250328,
                accountId = 1L, fixedItemId = 1L, isAutoGeneratedFixed = false
            ),
            TransactionEntity(
                id = 11L, merchantName = "Gehalt", amountCents = 250_000L,
                type = TransactionType.INCOME, yearMonth = "2025-03", dayOfMonth = 1, dateKey = 20250301,
                accountId = 1L, fixedItemId = 1L, isAutoGeneratedFixed = true
            ),
            // Real rent booking HIGHER than planned (950 instead of 900)
            TransactionEntity(
                id = 12L, merchantName = "Vermieter", amountCents = 95_000L,
                type = TransactionType.EXPENSE, yearMonth = "2025-03", dayOfMonth = 3, dateKey = 20250303,
                accountId = 1L, fixedItemId = 2L, isAutoGeneratedFixed = false
            )
            // No booking for Strom -> must use planned 100 EUR
        )

        val marchIncome = MonthlyTotalCalculations.computeMonthlyIncomeCents("2025-03", fixedItems, txsMarch)
        val marchFixedExp = MonthlyTotalCalculations.computeMonthlyFixedExpensesCents("2025-03", fixedItems, txsMarch)
        assertEquals(220_000L, marchIncome)
        assertEquals(105_000L, marchFixedExp)

        // Now test LOWER real fixed expense (e.g., 800 instead of 900) -> actual 800 replaces planned 900!
        val txsLowerRent = listOf(
            TransactionEntity(
                id = 13L, merchantName = "Vermieter", amountCents = 80_000L,
                type = TransactionType.EXPENSE, yearMonth = "2025-04", dayOfMonth = 3, dateKey = 20250403,
                accountId = 1L, fixedItemId = 2L, isAutoGeneratedFixed = false
            )
        )
        val aprilFixedExp = MonthlyTotalCalculations.computeMonthlyFixedExpensesCents("2025-04", fixedItems, txsLowerRent)
        assertEquals(90_000L, aprilFixedExp) // 800 real rent + 100 planned Strom
    }

    @Test
    fun `resolveLatestFixedDayOfMonth returns latest real booking day including 29 to 31 and ignores auto placeholders`() {
        val txs = listOf(
            TransactionEntity(
                id = 1L, merchantName = "Arbeitgeber", amountCents = 250_000L,
                type = TransactionType.INCOME, yearMonth = "2025-01", dayOfMonth = 15, dateKey = 20250115,
                accountId = 1L, fixedItemId = 5L, isAutoGeneratedFixed = false
            ),
            TransactionEntity(
                id = 2L, merchantName = "Arbeitgeber", amountCents = 250_000L,
                type = TransactionType.INCOME, yearMonth = "2025-03", dayOfMonth = 31, dateKey = 20250331,
                accountId = 1L, fixedItemId = 5L, isAutoGeneratedFixed = false
            ),
            TransactionEntity(
                id = 3L, merchantName = "Arbeitgeber", amountCents = 250_000L,
                type = TransactionType.INCOME, yearMonth = "2025-02", dayOfMonth = 28, dateKey = 20250228,
                accountId = 1L, fixedItemId = 5L, isAutoGeneratedFixed = false
            ),
            // Newer auto-generated placeholder MUST be ignored
            TransactionEntity(
                id = 4L, merchantName = "Gehalt", amountCents = 250_000L,
                type = TransactionType.INCOME, yearMonth = "2025-04", dayOfMonth = 1, dateKey = 20250401,
                accountId = 1L, fixedItemId = 5L, isAutoGeneratedFixed = true
            )
        )

        assertEquals(31, FixedItemCalculations.resolveLatestFixedDayOfMonth(5L, txs))
        assertEquals(null, FixedItemCalculations.resolveLatestFixedDayOfMonth(99L, txs))
    }

    @Test
    fun `csv importer auto-links fixed income and expense detects auto placeholder replacement and links refunds`() {
        val acc = AccountEntity(id = 1, name = "Commerzbank", initialBalanceCents = 100_000L)
        val incomeCat = CategoryEntity(id = 21, name = "Einkommen", iconKey = "payments", colorHex = "#10B981", isIncome = true)
        val aboCat = CategoryEntity(id = 30, name = "Abos", iconKey = "subscriptions", colorHex = "#857AF5")
        val shoppingCat = CategoryEntity(id = 40, name = "Shopping", iconKey = "shopping", colorHex = "#F59E0B")

        val salaryFix = FixedItemEntity(
            id = 10L, title = "Gehalt", amountCents = 250_000L,
            type = FixedItemType.INCOME, dayOfMonth = 1, categoryId = 21L, accountId = 1L
        )
        val netflixFix = FixedItemEntity(
            id = 11L, title = "Netflix", providerName = "Netflix", amountCents = 1_399L,
            type = FixedItemType.EXPENSE, dayOfMonth = 15, categoryId = 30L, accountId = 1L
        )
        val salaryRule = MerchantRuleEntity(
            id = 1L, pattern = "arbeitgeber gmbh", displayNameOverride = "Arbeitgeber GmbH",
            categoryId = 21L, linkedFixedItemId = 10L
        )
        val existingAutoNetflix = TransactionEntity(
            id = 500L, merchantName = "Netflix", amountCents = 1_399L,
            type = TransactionType.EXPENSE, yearMonth = "2026-03", dayOfMonth = 15, dateKey = 20260315,
            accountId = 1L, categoryId = 30L, fixedItemId = 11L, isAutoGeneratedFixed = true
        )
        val existingAmazon = TransactionEntity(
            id = 600L, merchantName = "Amazon", amountCents = 4_990L,
            type = TransactionType.EXPENSE, yearMonth = "2026-02", dayOfMonth = 26, dateKey = 20260226,
            accountId = 1L, categoryId = 40L
        )

        val csv = """
            Buchungstag;Wertstellung;Umsatzart;Buchungstext;Betrag
            28.03.2026;28.03.2026;Gutschrift;ARBEITGEBER GMBH GEHALT MAERZ;2.650,00
            15.03.2026;15.03.2026;Lastschrift;NETFLIX.COM AMSTERDAM;-13,99
            05.03.2026;05.03.2026;Gutschrift;AMAZON EU S.A.R.L.;49,90
        """.trimIndent()

        val parsed = CsvBankImporter.parseCsv(
            csvContent = csv,
            targetAccount = acc,
            allAccounts = listOf(acc),
            categories = listOf(incomeCat, aboCat, shoppingCat),
            rules = listOf(salaryRule),
            existingTransactions = listOf(existingAutoNetflix, existingAmazon),
            existingHashes = emptySet(),
            fixedItems = listOf(salaryFix, netflixFix)
        )

        assertEquals(3, parsed.items.size)

        // Row 0: Fixed Income matched via MerchantRule.linkedFixedItemId
        assertEquals(TransactionType.INCOME, parsed.items[0].type)
        assertEquals(10L, parsed.items[0].linkedFixedItemId)
        assertEquals(21L, parsed.items[0].categoryId)

        // Row 1: Fixed Expense matched via title/provider + detects auto-generated placeholder to replace
        assertEquals(TransactionType.EXPENSE, parsed.items[1].type)
        assertEquals(11L, parsed.items[1].linkedFixedItemId)
        assertEquals(500L, parsed.items[1].replacesAutoFixedTxId)
        assertEquals(30L, parsed.items[1].categoryId)

        // Row 2: Amazon positive booking auto-detected as Refund & linked to existing Amazon expense
        assertEquals(TransactionType.REFUND, parsed.items[2].type)
        assertEquals(600L, parsed.items[2].linkedRefundTxId)
        assertEquals(40L, parsed.items[2].categoryId)

        // Verify toTransactionEntity persists fixedItemId, linkedRefundTxId & refundTargetYearMonth
        val salaryEntity = CsvPreviewEditing.toTransactionEntity(
            parsed.items[0],
            categories = listOf(incomeCat, aboCat, shoppingCat),
            fixedItems = listOf(salaryFix, netflixFix)
        )
        assertEquals(10L, salaryEntity.fixedItemId)
        assertEquals(28, salaryEntity.dayOfMonth)

        val refundEntity = CsvPreviewEditing.toTransactionEntity(
            parsed.items[2].copy(refundTargetYearMonth = "2026-02"),
            categories = listOf(incomeCat, aboCat, shoppingCat),
            fixedItems = listOf(salaryFix, netflixFix)
        )
        assertEquals(600L, refundEntity.linkedRefundTxId)
        assertEquals("2026-02", refundEntity.refundTargetYearMonth)
    }

    @Test
    fun `opposite bookings in same income category net out automatically without double counting`() {
        val salesCat = CategoryEntity(
            id = 50L,
            name = "Verkäufe",
            iconKey = "sell",
            colorHex = "#10B981",
            isIncome = true,
            budgetPeriod = BudgetPeriod.MONTHLY
        )
        val cats = listOf(salesCat)
        // Sale +50.00 EUR, shipping cost -5.49 EUR in the same "Verkäufe" category -> +44.51 EUR net income, 0 EUR expense
        val txs = listOf(
            TransactionEntity(
                id = 1L, merchantName = "eBay Verkauf", amountCents = 5_000L,
                type = TransactionType.INCOME, yearMonth = "2025-05", dayOfMonth = 10, dateKey = 20250510,
                accountId = 1L, categoryId = 50L
            ),
            TransactionEntity(
                id = 2L, merchantName = "DHL Versand", amountCents = 549L,
                type = TransactionType.EXPENSE, yearMonth = "2025-05", dayOfMonth = 11, dateKey = 20250511,
                accountId = 1L, categoryId = 50L
            )
        )

        val monthlyIncome = MonthlyTotalCalculations.computeMonthlyIncomeCents("2025-05", emptyList(), txs, cats)
        val overview = OverviewCalculations.computeOverviewSummary(
            selectedYearMonth = "2025-05",
            financialMonthStartDay = 1,
            fixedItems = emptyList(),
            budgets = emptyList(),
            categories = cats,
            transactions = txs,
            allocations = emptyList()
        )

        assertEquals(4_451L, monthlyIncome)
        assertEquals(4_451L, overview.totalMonthlyIncomeCents)
        assertEquals(0L, overview.unbudgetedVariableExpensesCents)
        assertEquals(4_451L, overview.availableCents)
        // Bank balance matches exact cashflow (+50.00 - 5.49 = +44.51)
        val acc = AccountEntity(id = 1L, name = "Giro", initialBalanceCents = 0L)
        assertEquals(4_451L, AccountBalanceCalculations.computeAccountBalances(listOf(acc), txs).single().balanceCents)

        // Deficit case: shipping (-70 EUR) exceeds sale (+50 EUR) -> 0 EUR net income, 20 EUR unbudgeted expense, -20 EUR available
        val deficitTxs = listOf(
            txs[0],
            txs[1].copy(amountCents = 7_000L)
        )
        val deficitOverview = OverviewCalculations.computeOverviewSummary(
            selectedYearMonth = "2025-05",
            financialMonthStartDay = 1,
            fixedItems = emptyList(),
            budgets = emptyList(),
            categories = cats,
            transactions = deficitTxs,
            allocations = emptyList()
        )
        assertEquals(0L, deficitOverview.totalMonthlyIncomeCents)
        assertEquals(2_000L, deficitOverview.unbudgetedVariableExpensesCents)
        assertEquals(-2_000L, deficitOverview.availableCents)
    }

    @Test
    fun `opposite income booking in expense category offsets budget and prevents double counting in overview and surplus`() {
        val hobbyCat = CategoryEntity(
            id = 60L,
            name = "Hobby & Verkauf",
            iconKey = "sports",
            colorHex = "#6366F1",
            isIncome = false,
            budgetPeriod = BudgetPeriod.MONTHLY
        )
        val budget = BudgetEntity(
            id = 1L,
            name = "Hobby",
            categoryId = 60L,
            limitCents = 10_000L,
            period = BudgetPeriod.MONTHLY
        )
        val cats = listOf(hobbyCat)

        // Partial offset: -80 EUR expense + +50 EUR income in same expense category -> 30 EUR net spent, 0 EUR extra income
        val partialTxs = listOf(
            TransactionEntity(
                id = 1L, merchantName = "Ausrüstung", amountCents = 8_000L,
                type = TransactionType.EXPENSE, yearMonth = "2025-06", dayOfMonth = 5, dateKey = 20250605,
                accountId = 1L, categoryId = 60L
            ),
            TransactionEntity(
                id = 2L, merchantName = "Weiterverkauf", amountCents = 5_000L,
                type = TransactionType.INCOME, yearMonth = "2025-06", dayOfMonth = 8, dateKey = 20250608,
                accountId = 1L, categoryId = 60L
            )
        )

        val partialProgress = BudgetCalculations.computeBudgetProgressList(
            budgets = listOf(budget),
            categories = cats,
            transactions = partialTxs,
            allocations = emptyList(),
            selectedYearMonth = "2025-06"
        )
        assertEquals(3_000L, partialProgress.single().netSpentCents)
        assertEquals(7_000L, partialProgress.single().remainingCents)

        val partialOverview = OverviewCalculations.computeOverviewSummary(
            selectedYearMonth = "2025-06",
            financialMonthStartDay = 1,
            fixedItems = emptyList(),
            budgets = listOf(budget),
            categories = cats,
            transactions = partialTxs,
            allocations = emptyList()
        )
        // Income must be 0 because the 50 EUR was fully consumed to offset the 80 EUR expense (zero double counting!)
        assertEquals(0L, partialOverview.totalMonthlyIncomeCents)
        assertEquals(0L, partialOverview.unbudgetedVariableExpensesCents)

        // Surplus case: -80 EUR expense + +100 EUR income -> 0 EUR net spent, +20 EUR net income
        val surplusTxs = listOf(
            partialTxs[0],
            partialTxs[1].copy(amountCents = 10_000L)
        )
        val surplusProgress = BudgetCalculations.computeBudgetProgressList(
            budgets = listOf(budget),
            categories = cats,
            transactions = surplusTxs,
            allocations = emptyList(),
            selectedYearMonth = "2025-06"
        )
        assertEquals(0L, surplusProgress.single().netSpentCents)

        val surplusOverview = OverviewCalculations.computeOverviewSummary(
            selectedYearMonth = "2025-06",
            financialMonthStartDay = 1,
            fixedItems = emptyList(),
            budgets = listOf(budget),
            categories = cats,
            transactions = surplusTxs,
            allocations = emptyList()
        )
        assertEquals(2_000L, surplusOverview.totalMonthlyIncomeCents)
        assertEquals(0L, surplusOverview.unbudgetedVariableExpensesCents)
    }

    @Test
    fun `sortCategoriesByUsage orders most used categories first and budgets follow category sortOrder`() {
        val catA = CategoryEntity(id = 1L, name = "Alpha", iconKey = "tag", colorHex = "#111111", isIncome = false, sortOrder = 0)
        val catB = CategoryEntity(id = 2L, name = "Beta", iconKey = "tag", colorHex = "#222222", isIncome = false, sortOrder = 1)
        val catC = CategoryEntity(id = 3L, name = "Gamma", iconKey = "tag", colorHex = "#333333", isIncome = false, sortOrder = 2)
        val incA = CategoryEntity(id = 4L, name = "Gehalt", iconKey = "payments", colorHex = "#444444", isIncome = true, sortOrder = 0)
        val incB = CategoryEntity(id = 5L, name = "Verkäufe", iconKey = "sell", colorHex = "#555555", isIncome = true, sortOrder = 1)

        val txs = listOf(
            TransactionEntity(id = 1L, merchantName = "M1", amountCents = 100L, type = TransactionType.EXPENSE, yearMonth = "2025-05", dayOfMonth = 1, dateKey = 20250501, accountId = 1L, categoryId = 3L),
            TransactionEntity(id = 2L, merchantName = "M2", amountCents = 100L, type = TransactionType.EXPENSE, yearMonth = "2025-05", dayOfMonth = 2, dateKey = 20250502, accountId = 1L, categoryId = 3L),
            TransactionEntity(id = 3L, merchantName = "M3", amountCents = 100L, type = TransactionType.EXPENSE, yearMonth = "2025-05", dayOfMonth = 3, dateKey = 20250503, accountId = 1L, categoryId = 3L),
            TransactionEntity(id = 4L, merchantName = "M4", amountCents = 100L, type = TransactionType.EXPENSE, yearMonth = "2025-05", dayOfMonth = 4, dateKey = 20250504, accountId = 1L, categoryId = 2L),
            TransactionEntity(id = 5L, merchantName = "S1", amountCents = 500L, type = TransactionType.INCOME, yearMonth = "2025-05", dayOfMonth = 5, dateKey = 20250505, accountId = 1L, categoryId = 5L),
            TransactionEntity(id = 6L, merchantName = "S2", amountCents = 500L, type = TransactionType.INCOME, yearMonth = "2025-05", dayOfMonth = 6, dateKey = 20250506, accountId = 1L, categoryId = 5L)
        )

        val sorted = BudgetCalculations.sortCategoriesByUsage(listOf(catA, catB, catC, incA, incB), txs)
        val sortedExp = sorted.filter { !it.isIncome }.sortedBy { it.sortOrder }
        val sortedInc = sorted.filter { it.isIncome }.sortedBy { it.sortOrder }

        assertEquals(listOf(3L, 2L, 1L), sortedExp.map { it.id })
        assertEquals(listOf(0, 1, 2), sortedExp.map { it.sortOrder })
        assertEquals(listOf(5L, 4L), sortedInc.map { it.id })
        assertEquals(listOf(0, 1), sortedInc.map { it.sortOrder })

        // Verify computeBudgetProgressList respects category sortOrder!
        val budgets = listOf(
            BudgetEntity(id = 10L, name = "Alpha Budget", categoryId = 1L, limitCents = 10_000L, period = BudgetPeriod.MONTHLY),
            BudgetEntity(id = 11L, name = "Gamma Budget", categoryId = 3L, limitCents = 10_000L, period = BudgetPeriod.MONTHLY),
            BudgetEntity(id = 12L, name = "Beta Budget", categoryId = 2L, limitCents = 10_000L, period = BudgetPeriod.MONTHLY)
        )
        val orderedBudgets = BudgetCalculations.computeBudgetProgressList(
            budgets = budgets,
            categories = sorted,
            transactions = txs,
            allocations = emptyList(),
            selectedYearMonth = "2025-05"
        )
        assertEquals(listOf(11L, 12L, 10L), orderedBudgets.map { it.budget.id })
    }
}

