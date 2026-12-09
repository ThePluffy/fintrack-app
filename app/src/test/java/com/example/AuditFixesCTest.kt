package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.AccountType
import com.example.data.model.CategoryEntity
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.repository.FinanceRepository
import com.example.data.repository.ImportCommitter
import com.example.domain.CsvBankImporter
import com.example.domain.CsvDuplicateDetection
import com.example.domain.CsvMerchantRuleMatching
import com.example.domain.CsvParseResult
import com.example.domain.CsvPreviewEditing
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.domain.MerchantNameExtractor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Regression tests for the confirmed bugs of audit area C (CSV import and categorisation). Made-up data only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AuditFixesCTest {

    private val giro = AccountEntity(id = 1L, name = "Girokonto", accountType = AccountType.CHECKING)
    private val tr = AccountEntity(id = 2L, name = "Trade Republic", accountType = AccountType.SAVINGS_DEPOT)
    private val paypal = AccountEntity(id = 3L, name = "PayPal", accountType = AccountType.WALLET)

    private fun parse(
        csv: String,
        account: AccountEntity = giro,
        existing: List<TransactionEntity> = emptyList(),
        hashes: Set<String> = existing.mapNotNull { it.externalHash }.toSet(),
        categories: List<CategoryEntity> = emptyList(),
        rules: List<MerchantRuleEntity> = emptyList()
    ): CsvParseResult = CsvBankImporter.parseCsv(
        csvContent = csv.trimIndent(),
        targetAccount = account,
        allAccounts = listOf(account),
        categories = categories,
        rules = rules,
        existingTransactions = existing,
        existingHashes = hashes
    )

    private fun tx(
        id: Long,
        dateKey: Int,
        cents: Long,
        merchant: String,
        account: AccountEntity = giro,
        type: String = TransactionType.EXPENSE,
        purpose: String = merchant,
        hash: String? = "h$id",
        categoryId: Long? = null
    ) = TransactionEntity(
        id = id,
        merchantName = merchant,
        rawPurpose = purpose,
        amountCents = cents,
        type = type,
        yearMonth = DateUtils.formatYearMonthKey(dateKey / 10000, dateKey / 100 % 100),
        dayOfMonth = dateKey % 100,
        dateKey = dateKey,
        accountId = account.id,
        categoryId = categoryId,
        externalHash = hash,
        createdAt = 1_000L * id
    )

    private fun withRepo(block: suspend (FinanceRepository) -> Unit) = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            block(FinanceRepository(db.dao()))
        } finally {
            db.close()
        }
    }

    // --- H1: reference columns that are no transaction id ---

    private val dkbHeader =
        "Buchungsdatum;Wertstellung;Status;Zahlungspflichtige*r;Zahlungsempfänger*in;Verwendungszweck;Umsatztyp;IBAN;Betrag (€);Gläubiger-ID;Mandatsreferenz;Kundenreferenz"

    private fun dkbRow(date: String, month: String, end: String = "") =
        "$date;$date;Gebucht;Ich;Muster Versicherung AG;Beitrag $month;Lastschrift;DE89370400440532013000;-45,00;DE98ZZZ09999999999;M-12345;$end"

    @Test
    fun `monthly debits with the same mandate reference are no duplicates`() {
        val first = parse(listOf(dkbHeader, dkbRow("02.11.26", "11/26"), dkbRow("02.12.26", "12/26", "NOTPROVIDED")).joinToString("\n"))
        assertEquals(2, first.items.size)
        assertTrue(first.items.none { it.isDuplicate })
        assertNotEquals(first.items[0].externalHash, first.items[1].externalHash)

        val again = parse(
            listOf(dkbHeader, dkbRow("02.11.26", "11/26"), dkbRow("02.12.26", "12/26", "NOTPROVIDED")).joinToString("\n"),
            hashes = first.items.map { it.externalHash }.toSet()
        )
        assertTrue("A re-import is still recognised", again.items.all { it.isDuplicate })

        val nextMonth = parse(listOf(dkbHeader, dkbRow("02.01.27", "01/27")).joinToString("\n"), hashes = first.items.map { it.externalHash }.toSet())
        assertFalse(nextMonth.items.single().isDuplicate)
    }

    // --- H2: PayPal rows in a foreign currency ---

    @Test
    fun `paypal purchase in usd is imported with the euro amount of its conversion`() {
        val header = "Datum;Uhrzeit;Name;Typ;Status;Währung;Brutto;Transaktionscode;Zugehöriger Transaktionscode"
        val usd = "05.12.2026;18:00:00;Shop US;Allgemeine Zahlung;Abgeschlossen;USD;-10,00;T4;"
        val result = parse(
            listOf(
                header,
                usd,
                "05.12.2026;18:00:00;;Allgemeine Währungsumrechnung;Abgeschlossen;USD;10,00;T5;T4",
                "05.12.2026;18:00:00;;Allgemeine Währungsumrechnung;Abgeschlossen;EUR;-9,23;T6;T4"
            ).joinToString("\n"),
            account = paypal
        )
        val item = result.items.single()
        assertEquals(923L, item.amountCents)
        assertEquals(TransactionType.EXPENSE, item.type)
        assertEquals("Shop US", item.merchantName)

        val withoutConversion = parse(listOf(header, usd).joinToString("\n"), account = paypal)
        assertTrue("No euro left the account, so no booking", withoutConversion.items.isEmpty())
    }

    // --- M1: content duplicate found in the preview is reserved in the commit ---

    @Test
    fun `second identical purchase survives the commit when the first matched a booking by content`() = withRepo { repo ->
        repo.upsertAccount(giro)
        repo.insertTransactions(listOf(tx(0, 20261205, 320, "Bäckerei X", hash = "bank_sync_1")))
        val csv = """
            Buchungstag;Wertstellung;Umsatzart;Buchungstext;Betrag
            05.12.2026;05.12.2026;Kartenzahlung;Bäckerei X;-3,20
            05.12.2026;05.12.2026;Kartenzahlung;Bäckerei X;-3,20
        """
        val preview = parse(csv, existing = repo.getAllTransactionsOnce(), hashes = repo.getAllExternalHashes())
        assertEquals(1, preview.items.count { it.isDuplicate })

        val result = ImportCommitter(repo).commit(preview.items, rememberCategoriesAsRules = false)
        assertEquals(1, result.importedCount)
        assertEquals(2, repo.getAllTransactionsOnce().count { it.amountCents == 320L && it.dateKey == 20261205 })
    }

    // --- M2: live bookings are only matched from one day before to four days after the push ---

    @Test
    fun `commit check does not match a bank row from days before the push`() {
        val live = tx(1, 20261210, 320, "Bäckerei X", hash = "tr_notif_a")
        fun match(dateKey: Int) = CsvDuplicateDetection.findMatchingExistingDuplicate(
            existingTransactions = listOf(live),
            consumedExistingIds = emptySet(),
            accountId = giro.id,
            dateKey = dateKey,
            amountCents = 320,
            signedCents = -320,
            candidateMerchant = "Bäckerei X",
            candidatePurpose = "Bäckerei X",
            candidateType = TransactionType.EXPENSE
        )
        assertNull("Three days before the push is another purchase", match(20261207))
        assertEquals(live, match(20261209))
        assertEquals(live, match(20261211))
    }

    // --- M5: brand names only as whole words ---

    @Test
    fun `category guess needs whole brand words`() {
        assertNull(MerchantNameExtractor.guessCategoryName("Thomas Huber", "Geburtstag"))
        assertNull(MerchantNameExtractor.guessCategoryName("Gruber Elektro", ""))
        assertNull(MerchantNameExtractor.guessCategoryName("Ergotherapie Praxis", ""))
        assertNull(MerchantNameExtractor.guessCategoryName("Klimabeitrag", "CO2 Ausgleich"))

        assertEquals("Mobilität", MerchantNameExtractor.guessCategoryName("Uber", ""))
        assertEquals("Lebensmittel", MerchantNameExtractor.guessCategoryName("REWE Markt", ""))
        assertEquals("Essen & Trinken", MerchantNameExtractor.guessCategoryName("Stadtbäckerei Muster", ""))
        assertEquals("Einkommen", MerchantNameExtractor.guessCategoryName("Arbeitgeber", "LOHN/GEHALT 11/26"))
        assertEquals("Internet & Mobilfunk", MerchantNameExtractor.guessCategoryName("O2 Germany", ""))
    }

    // --- M6: PayPal sender heuristic is only a fallback ---

    @Test
    fun `paypal sender heuristic keeps rule categories and ignores rows without a name`() {
        val categories = listOf(CategoryEntity(id = 1, name = "Wohnen"), CategoryEntity(id = 2, name = "Freizeit & Sport"))
        val header = "Datum;Uhrzeit;Name;Typ;Status;Währung;Brutto;Transaktionscode"
        val withName = parse(
            """
            $header
            01.11.2026;10:00:00;Max Mustermann;Zahlung erhalten;Abgeschlossen;EUR;300,00;P1
            01.12.2026;10:00:00;Max Mustermann;Zahlung erhalten;Abgeschlossen;EUR;300,00;P2
            """,
            account = paypal,
            categories = categories,
            rules = listOf(MerchantRuleEntity(id = 1, pattern = "Max Mustermann", displayNameOverride = "Max Mustermann", categoryId = 1))
        )
        assertEquals(listOf(1L, 1L), withName.items.map { it.categoryId })

        val withoutName = parse(
            """
            $header
            01.11.2026;10:00:00;;Zahlung erhalten;Abgeschlossen;EUR;300,00;P3
            01.12.2026;10:00:00;;Zahlung erhalten;Abgeschlossen;EUR;300,00;P4
            """,
            account = paypal,
            categories = categories
        )
        assertEquals(listOf(null, null), withoutName.items.map { it.categoryId })
    }

    // --- M7: rules rename only when the merchant matches; editing keeps the learned display name ---

    @Test
    fun `rule found only in the purpose sets the category but keeps the merchant name`() {
        val rent = tx(1, 20261201, 80_000, "Hausverwaltung Müller", purpose = "Hausverwaltung Müller · Miete Dezember")
        val rule = MerchantRuleEntity(id = 1, pattern = "Miete", displayNameOverride = "Miete", categoryId = 5)
        val updated = CsvPreviewEditing.applyMerchantRuleToTransaction(rent, rule, emptyMap(), emptyMap())
        assertEquals("Hausverwaltung Müller", updated.merchantName)
        assertEquals(5L, updated.categoryId)

        val spotify = tx(2, 20261201, 999, "Spotify AB")
        val spotifyRule = MerchantRuleEntity(id = 2, pattern = "Spotify", displayNameOverride = "Spotify", categoryId = 6)
        assertEquals("Spotify", CsvPreviewEditing.applyMerchantRuleToTransaction(spotify, spotifyRule, emptyMap(), emptyMap()).merchantName)
    }

    @Test
    fun `editing a rule keeps a display name that differs from the pattern`() {
        val learned = MerchantRuleEntity(id = 1, pattern = "spotify ab", displayNameOverride = "Spotify", categoryId = 6)
        assertEquals("Spotify", CsvMerchantRuleMatching.ruleDisplayNameOnSave(learned, "spotify ab"))
        assertEquals("Spotify", CsvMerchantRuleMatching.ruleDisplayNameOnSave(learned, "spotify"))
        assertEquals("Netflix", CsvMerchantRuleMatching.ruleDisplayNameOnSave(learned, "Netflix"))
        assertEquals("REWE", CsvMerchantRuleMatching.ruleDisplayNameOnSave(null, " REWE "))
        val plain = MerchantRuleEntity(id = 2, pattern = "Rewe", displayNameOverride = "Rewe", categoryId = 1)
        assertEquals("REWE Markt", CsvMerchantRuleMatching.ruleDisplayNameOnSave(plain, "REWE Markt"))
    }

    // --- M9: one date order per file ---

    @Test
    fun `us dates are read month first for the whole file`() {
        val us = parse(
            """
            Date,Description,Amount
            11/24/2026,Shop A,-1.00
            11/03/2026,Shop B,-2.00
            """
        )
        assertEquals(listOf("2026-11", "2026-11"), us.items.map { it.yearMonth })
        assertEquals(listOf(24, 3), us.items.map { it.dayOfMonth })

        val german = parse(
            """
            Date,Description,Amount
            03/11/2026,Shop C,-1.00
            """
        )
        assertEquals("2026-11", german.items.single().yearMonth)
        assertEquals(3, german.items.single().dayOfMonth)
    }

    // --- N1: a refund belongs to an earlier purchase ---

    @Test
    fun `amazon refund links the latest purchase before it`() {
        val march = tx(1, 20260310, 5_000, "Amazon")
        val november = tx(2, 20261120, 5_000, "Amazon")
        val result = parse(
            """
            Buchungstag;Wertstellung;Umsatzart;Buchungstext;Betrag
            15.03.2026;15.03.2026;Gutschrift;AMAZON EU S.A R.L.;20,00
            """,
            existing = listOf(march, november)
        )
        assertEquals(1L, result.items.single().linkedRefundTxId)
    }

    // --- N2: salary from Amazon as employer ---

    @Test
    fun `salary from amazon stays income`() {
        val item = parse(
            """
            Buchungstag;Wertstellung;Umsatzart;Buchungstext;Betrag
            27.11.2026;27.11.2026;Gutschrift;AMAZON DEUTSCHLAND SERVICES GMBH Gehalt 11/26;2.500,00
            """
        ).items.single()
        assertEquals(TransactionType.INCOME, item.type)
        assertFalse(item.isRefundDetected)
        assertTrue(MerchantNameExtractor.isAutoRefundMerchant("Amazon", "Erstattung Bestellung 123"))
    }

    // --- N3: PayPal net amount ---

    @Test
    fun `paypal sale with a fee is imported with the net amount`() {
        val item = parse(
            """
            Datum;Uhrzeit;Name;Typ;Status;Währung;Brutto;Gebühr;Netto;Transaktionscode
            05.12.2026;12:00:00;Käufer;Zahlung erhalten;Abgeschlossen;EUR;100,00;-2,49;97,51;S1
            """,
            account = paypal
        ).items.single()
        assertEquals(9_751L, item.amountCents)
    }

    // --- N4: DD-MM-YYYY ---

    @Test
    fun `day month year with dashes is a date`() {
        assertEquals("2026-11" to 3, DateUtils.parseDateStringToYearMonthAndDay("03-11-2026"))
        assertEquals("2026-11" to 3, DateUtils.parseDateStringToYearMonthAndDay("2026-11-03"))
    }

    // --- N5: a single quote inside an unquoted field ---

    @Test
    fun `quote inside a field does not swallow the following rows`() {
        val result = parse(
            """
            Buchungstag;Wertstellung;Umsatzart;Buchungstext;Betrag
            05.12.2026;05.12.2026;Lastschrift;Gasthof "Hirsch;-25,00
            06.12.2026;06.12.2026;Lastschrift;REWE;-3,10
            """
        )
        assertEquals(listOf(2_500L, 310L), result.items.map { it.amountCents })
        assertTrue(result.items.first().rawPurpose.contains("Gasthof \"Hirsch"))

        val quoted = parse(
            """
            "Buchungstag";"Wertstellung";"Umsatzart";"Buchungstext";"Betrag"
            "05.12.2026";"05.12.2026";"Lastschrift";"Gasthof ""Hirsch""; Zeile";"-25,00"
            """
        )
        assertEquals(2_500L, quoted.items.single().amountCents)
        assertTrue(quoted.items.single().rawPurpose.contains("Gasthof \"Hirsch\"; Zeile"))
    }

    // --- N6: amount formats ---

    @Test
    fun `typographic minus and brackets are negative amounts`() {
        assertEquals(-1_234L, CurrencyUtils.parseEuroInputToCents("−12,34"))
        assertEquals(-1_234L, CurrencyUtils.parseEuroInputToCents("(12,34)"))
        assertEquals(-1_234L, CurrencyUtils.parseEuroInputToCents("(12,34 €)"))
    }

    // --- N9: live booking without a text match goes to the row that names it ---

    private val trCsvHeader =
        "\"datetime\",\"date\",\"account_type\",\"category\",\"type\",\"asset_class\",\"name\",\"symbol\",\"shares\",\"price\",\"amount\",\"fee\",\"tax\",\"currency\",\"original_amount\",\"original_currency\",\"fx_rate\",\"description\",\"transaction_id\",\"counterparty_name\",\"counterparty_iban\",\"payment_reference\",\"mcc_code\""

    private fun trCardRow(date: String, time: String, amount: String, name: String, id: String) =
        "\"${date}T$time.000000Z\",\"$date\",\"DEFAULT\",\"CASH\",\"CARD_TRANSACTION\",\"\",\"$name\",\"\",\"\",\"\",\"$amount\",\"\",\"\",\"EUR\",\"\",\"\",\"\",\"\",\"$id\",\"\",\"\",\"\",\"5814\""

    @Test
    fun `a row without common shop words does not take the push of a later row`() {
        val live = tx(1, 20261207, 1_299, "REWE", account = tr, purpose = "REWE · 12,99 € bei REWE ausgegeben · card_transaction", hash = "tr_notif_live1")
        val result = parse(
            listOf(
                trCsvHeader,
                trCardRow("2026-12-08", "09:00:00", "-12.990000", "Netflix", "n1"),
                trCardRow("2026-12-08", "10:00:00", "-12.990000", "REWE Markt", "r1")
            ).joinToString("\n"),
            account = tr,
            existing = listOf(live)
        )
        val netflix = result.items.single { it.merchantName.contains("Netflix") }
        val rewe = result.items.single { it.merchantName.contains("REWE", ignoreCase = true) }
        assertFalse(netflix.isDuplicate)
        assertEquals(1L, rewe.upgradesLiveTxId)

        // Unchanged: a single waiting push with another shop name is still confirmed
        val single = parse(
            listOf(trCsvHeader, trCardRow("2026-12-08", "09:00:00", "-12.990000", "Netflix", "n1")).joinToString("\n"),
            account = tr,
            existing = listOf(live)
        )
        assertEquals(1L, single.items.single().upgradesLiveTxId)
    }

    // --- N10: transfers get no category ---

    @Test
    fun `rules do not give transfers a category`() {
        val transfer = tx(1, 20261201, 5_000, "PayPal", type = TransactionType.TRANSFER)
        val rule = MerchantRuleEntity(id = 1, pattern = "PayPal", displayNameOverride = "PayPal", categoryId = 5)
        assertNull(CsvPreviewEditing.applyMerchantRuleToTransaction(transfer, rule, emptyMap(), emptyMap()).categoryId)
    }

    @Test
    fun `paypal debit turned into a transfer loses its category`() = withRepo { repo ->
        repo.upsertAccount(giro)
        repo.upsertAccount(paypal)
        repo.insertTransactions(
            listOf(
                tx(10, 20261105, 1_807, "Vinted", account = paypal, categoryId = 1),
                tx(11, 20261109, 1_807, "PayPal", purpose = "PayPal Europe S.a.r.l.", categoryId = 1)
            )
        )
        ImportCommitter(repo).markCertainTransfers()
        val debit = repo.getAllTransactionsOnce().single { it.id == 11L }
        assertEquals(TransactionType.TRANSFER, debit.type)
        assertNull(debit.categoryId)
    }

    // --- N11: patterns of one character are never applied ---

    @Test
    fun `rule pattern needs two characters`() {
        assertFalse(CsvMerchantRuleMatching.isValidRulePattern("A"))
        assertFalse(CsvMerchantRuleMatching.isValidRulePattern(" A "))
        assertTrue(CsvMerchantRuleMatching.isValidRulePattern(" AB "))
    }
}
