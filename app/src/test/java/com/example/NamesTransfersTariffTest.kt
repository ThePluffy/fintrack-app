package com.example

import com.example.data.model.AccountEntity
import com.example.data.model.BillingInterval
import com.example.data.model.CategoryEntity
import com.example.data.model.FixedItemEntity
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.model.isTransferCounterpart
import com.example.domain.AccountBalanceCalculations
import com.example.domain.BackupSerializer
import com.example.domain.CsvBankImporter
import com.example.domain.CsvDuplicateDetection
import com.example.domain.CsvPreviewEditing
import com.example.domain.FullBackupPayload
import com.example.domain.IndividualTariff
import com.example.domain.MerchantNameExtractor
import com.example.domain.MerchantNameRefiner
import com.example.domain.OverviewCalculations
import com.example.domain.OwnTransferMatcher
import com.example.domain.PayPalTransferMatcher
import com.example.domain.TariffFinding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Merchant recognition, transfers between own accounts and the check of individual tariffs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NamesTransfersTariffTest {

    private val bank = AccountEntity(id = 1, name = "Commerzbank", initialBalanceCents = 100_000)
    private val broker = AccountEntity(id = 2, name = "Trade Republic", initialBalanceCents = 500_000)
    private val paypal = AccountEntity(id = 3, name = "PayPal")
    private val accounts = listOf(bank, broker, paypal)

    private val bankPurpose = "Erika Muster · Erika Muster TRBKDEBB DE75100123450600000001 Sparbetrag · Überweisung"
    private val brokerPurpose = "Incoming transfer from Erika Muster (DE75330400010000000001) · TRANSFER_INSTANT_INBOUND"

    private fun tx(
        id: Long, dateKey: Int, cents: Long, accountId: Long, type: String, name: String = "Erika Muster", purpose: String = ""
    ): TransactionEntity = TransactionEntity(
        id = id, merchantName = name, rawPurpose = purpose, amountCents = cents, type = type,
        yearMonth = "%04d-%02d".format(dateKey / 10_000, dateKey / 100 % 100), dayOfMonth = dateKey % 100,
        dateKey = dateKey, accountId = accountId, categoryId = 1, externalHash = "h$id"
    )

    private val sent = tx(1, 20261103, 60_000, 1, TransactionType.EXPENSE, purpose = bankPurpose)
    private val received = tx(2, 20261102, 60_000, 2, TransactionType.INCOME, purpose = brokerPurpose)

    private fun balances(txs: List<TransactionEntity>) =
        AccountBalanceCalculations.computeAccountBalances(accounts, txs, 20261231).associate { it.account.id to it.balanceCents }

    // --- Merchant names ---

    @Test
    fun `card labels become the names people know`() {
        val expected = mapOf(
            "SumUp *Asia Wok" to "Asia Wok",
            "LSP*LOsteria Musterstadt" to "L'Osteria",
            "UZR*SUNNY POKE BOWL" to "Sunny Poke Bowl",
            "MGP*Vinted" to "Vinted",
            "Hema EV1234 Musterstadt" to "HEMA",
            "HIT 042 Musterstadt-Nord" to "HIT",
            "BACKWERK 0815" to "BackWerk",
            "Baeckerei Sonnenschein FL 31" to "Bäckerei Sonnenschein",
            "MC DONALDS 1168" to "McDonald's",
            "HANS-PETER BEISPIEL E.K" to "Hans-Peter Beispiel",
            "Post Apotheke OHG" to "Post Apotheke",
            "Only Stores Germany" to "ONLY",
            "NEW YORKER Retail Deut" to "New Yorker",
            "BKK XY" to "BKK XY",
            "BARGELDEINZAHLUNG KARTE 0" to "Bargeldeinzahlung",
            "Parkhaus Lindenstrasse" to "Parkhaus Lindenstraße",
            "Total Nb001234 Musterort" to "TotalEnergies",
            "Muster, Peter Paul" to "Peter Paul Muster",
            "Erika Maria Muster Und" to "Erika Maria Muster"
        )
        expected.forEach { (raw, name) ->
            assertEquals(raw, name, MerchantNameExtractor.extractCleanName(raw))
            assertEquals("stable: $name", name, MerchantNameRefiner.refine(name))
        }
    }

    @Test
    fun `persons, securities and unclear names stay as they are`() {
        listOf(
            "Max Mustermann", "R. Muster", "Thomas Huber", "Lena Star", "Core S&P 500 USD (Acc)", "Core MSCI World USD (Acc)",
            "Hochschule Musterstadt-Nord", "Mensa St. Musterort", "PayPal", "Mangopay", "Drillisch Online", "kleinanzeigen.de", "REWE"
        ).forEach { assertEquals(it, MerchantNameRefiner.refine(it)) }
    }

    @Test
    fun `better names keep learned rules and don't import bookings twice`() {
        val food = CategoryEntity(id = 10, name = "Lebensmittel")
        val rule = MerchantRuleEntity(id = 1, pattern = "HIT 042 Musterstadt-Nord", displayNameOverride = "HIT 042 Musterstadt-Nord", categoryId = 10)
        val csv = "Buchungstag;Buchungstext;Betrag\n12.05.2026;HIT 042 Musterstadt-Nord;-7,66\n"
        fun parse(existing: List<TransactionEntity>) = CsvBankImporter.parseCsv(
            csv, broker, accounts, listOf(food), listOf(rule), existing, existing.mapNotNull { it.externalHash }.toSet()
        )
        val item = parse(emptyList()).items.single()
        assertEquals("HIT", item.merchantName)
        assertEquals(10L, item.categoryId)

        val stored = CsvPreviewEditing.toTransactionEntity(item).copy(id = 5, merchantName = "HIT 042 Musterstadt-Nord")
        assertTrue(parse(listOf(stored)).items.single().isDuplicate)
        assertTrue("other hash, same content", parse(listOf(stored.copy(externalHash = "old"))).items.single().isDuplicate)
    }

    // --- Transfers between own accounts ---

    @Test
    fun `both sides of an own transfer are neither income nor expense and keep the balances`() {
        val before = balances(listOf(sent, received))
        val pair = OwnTransferMatcher.analyze(accounts, listOf(sent, received)).certain.single()
        val txs = OwnTransferMatcher.toTransfers(pair)
        assertEquals(before, balances(txs))
        assertEquals(listOf(40_000L, 560_000L, 0L), accounts.map { balances(txs)[it.id] })
        val income = CategoryEntity(id = 1, name = "Einkommen", isIncome = true)
        val overview = OverviewCalculations.computeOverviewSummary("2026-11", 1, emptyList(), emptyList(), listOf(income), txs, emptyList())
        assertEquals(0L, overview.totalMonthlyIncomeCents)
        assertEquals(0L, overview.unbudgetedVariableExpensesCents)
        assertTrue(OwnTransferMatcher.analyze(accounts, txs).certain.isEmpty())
    }

    @Test
    fun `same amount from a friend, without bank evidence or already decided is no own transfer`() {
        fun certain(vararg txs: TransactionEntity) = OwnTransferMatcher.analyze(accounts, txs.toList()).certain
        assertTrue(certain(sent, received.copy(merchantName = "Max Mustermann")).isEmpty())
        assertTrue(certain(sent.copy(rawPurpose = "Pizza"), received.copy(rawPurpose = "Pizza")).isEmpty())
        assertTrue(certain(sent, received.copy(amountCents = 60_001)).isEmpty())
        assertTrue(certain(sent, received.copy(dateKey = 20261110)).isEmpty())
        assertTrue(certain(sent.copy(isTransferReviewed = true), received).isEmpty())
        assertTrue(certain(sent, received.copy(accountId = 1)).isEmpty())
    }

    @Test
    fun `two equal transfers on one day are matched one to one`() {
        val txs = listOf(sent, received, sent.copy(id = 3), received.copy(id = 4))
        val pairs = OwnTransferMatcher.analyze(accounts, txs).certain
        assertEquals(setOf(1L, 3L), pairs.map { it.outgoing.id }.toSet())
        assertEquals(setOf(2L, 4L), pairs.map { it.incoming.id }.toSet())
    }

    @Test
    fun `hidden own transfers are only suggested because they change the balances`() {
        val txs = listOf(sent.copy(isHidden = true), received.copy(isHidden = true))
        val result = OwnTransferMatcher.analyze(accounts, txs)
        assertTrue(result.certain.isEmpty())
        val transfers = OwnTransferMatcher.toTransfers(result.hidden.single())
        assertEquals(100_000L, balances(txs)[1L])
        assertEquals(40_000L, balances(transfers)[1L])
        assertEquals(560_000L, balances(transfers)[2L])
    }

    @Test
    fun `payout from PayPal to the bank is a transfer, a purchase with the same amount is not`() {
        val payout = tx(1, 20260805, 22_098, 3, TransactionType.EXPENSE, "Buchung (ohne Händler)", "Von Nutzer eingeleitete Abbuchung")
        val purchase = tx(2, 20260805, 22_098, 3, TransactionType.EXPENSE, "Shop", "Handyzahlung")
        val arrival = tx(3, 20260806, 22_098, 1, TransactionType.INCOME, "PayPal", "PAYPAL INSTANT TRANSFER")
        val pair = OwnTransferMatcher.analyze(accounts, listOf(purchase, payout, arrival)).certain.single()
        assertEquals(1L, pair.outgoing.id)
        assertTrue(OwnTransferMatcher.analyze(accounts, listOf(purchase, arrival)).certain.isEmpty())
        // The payout is no purchase that a bank debit could pay
        val debit = tx(4, 20260807, 22_098, 1, TransactionType.EXPENSE, "PayPal", "PayPal Europe")
        val txs = OwnTransferMatcher.toTransfers(pair) + debit
        val result = PayPalTransferMatcher.analyze(accounts, txs)
        assertEquals(listOf(4L), result.certain.map { it.id })
        assertTrue(result.openPurchases.isEmpty())
    }

    @Test
    fun `removing one side turns the other one back into a normal booking`() {
        val (out, incoming) = OwnTransferMatcher.toTransfers(OwnTransferMatcher.TransferPair(sent, received))
        val txs = listOf(out, incoming)
        val freedIncoming = OwnTransferMatcher.releasedPartner(out, txs)
        assertEquals(TransactionType.INCOME, freedIncoming?.type)
        assertEquals(2L, freedIncoming?.id)
        val freedOutgoing = OwnTransferMatcher.releasedPartner(incoming, txs)
        assertEquals(TransactionType.EXPENSE, freedOutgoing?.type)
        assertNull(freedOutgoing?.transferAccountId)
        assertNull(OwnTransferMatcher.releasedPartner(sent, listOf(sent, received)))
        // A PayPal debit has no second side
        val debit = sent.copy(id = 9, type = TransactionType.TRANSFER, transferAccountId = 3)
        assertNull(OwnTransferMatcher.releasedPartner(debit, listOf(debit, incoming)))
    }

    @Test
    fun `importing the statement again recognizes both sides of a transfer`() {
        val (out, incoming) = OwnTransferMatcher.toTransfers(OwnTransferMatcher.TransferPair(sent, received))
        assertTrue(incoming.isTransferCounterpart)
        fun duplicate(existing: TransactionEntity, signed: Long, type: String) = CsvDuplicateDetection.findMatchingExistingDuplicate(
            existingTransactions = listOf(existing), consumedExistingIds = emptySet(), accountId = existing.accountId,
            dateKey = existing.dateKey, amountCents = existing.amountCents, signedCents = signed,
            candidateMerchant = "Erika Muster", candidatePurpose = existing.rawPurpose, candidateType = type
        )
        assertNotNull(duplicate(incoming, 60_000, TransactionType.INCOME))
        assertNull(duplicate(incoming, -60_000, TransactionType.EXPENSE))
        assertNotNull(duplicate(out, -60_000, TransactionType.EXPENSE))
    }

    // --- Individual tariffs ---

    private val now = 1_795_000_000_000L
    private val car = FixedItemEntity(
        id = 11, title = "Kraftfahrtversicherung (BASIS-Tarif)", providerName = "Muster Versicherung AG", amountCents = 61_200,
        interval = BillingInterval.ANNUAL, isContract = true
    )
    private val phone = FixedItemEntity(id = 12, title = "10GB Internet Handy", providerName = "sim.de", amountCents = 499, isContract = true)
    private fun finding(title: String, savings: Long = 1_250, individual: Boolean = true, lost: String = "", newPrice: Long = 0) =
        TariffFinding(title, true, savings, "Vergleichen lohnt sich.", individual, lost, newPrice)

    private fun accepted(f: TariffFinding, item: FixedItemEntity) = IndividualTariff.acceptedFindings(listOf(f), listOf(item), now)

    @Test
    fun `contracts are recognized by kind and taxes are not comparable`() {
        fun kind(title: String, provider: String = "") = IndividualTariff.kindOf(FixedItemEntity(title = title, providerName = provider, amountCents = 1))
        assertEquals(IndividualTariff.Kind.CAR, IndividualTariff.kindOf(car))
        assertEquals(IndividualTariff.Kind.PHONE_INTERNET, IndividualTariff.kindOf(phone))
        assertEquals(IndividualTariff.Kind.NOT_COMPARABLE, kind("Autosteuer"))
        assertEquals(IndividualTariff.Kind.NOT_COMPARABLE, kind("Semesterbeitrag"))
        assertEquals(IndividualTariff.Kind.NOT_COMPARABLE, kind("Autoinspektion"))
        assertEquals(IndividualTariff.Kind.HOME, kind("Privathaftpflicht", "HUK"))
        assertEquals(IndividualTariff.Kind.SUBSCRIPTION, kind("YouTube Premium"))
        assertEquals(IndividualTariff.Kind.ENERGY, kind("Strom", "Stadtwerke"))
        assertFalse(IndividualTariff.isCheckable(FixedItemEntity(title = "Autosteuer", amountCents = 4_500), "2026-11"))
    }

    @Test
    fun `car insurance without individual data gets questions instead of a saving`() {
        assertTrue(accepted(finding(car.title), car).isEmpty())
        val questions = IndividualTariff.openQuestions(car, now)
        assertTrue(questions.any { it.question.contains("Sondereinstufung") })
        assertEquals(11L, IndividualTariff.contractIdOf(questions.first().key))
        assertNull(IndividualTariff.contractIdOf("wohnflaeche_qm"))
    }

    @Test
    fun `answers are stored with the contract and not asked again`() {
        var item = car
        IndividualTariff.openQuestions(car, now).forEach { item = IndividualTariff.withAnswer(item, it.question, "Antwort") }
        assertTrue(IndividualTariff.openQuestions(item, now).isEmpty())
        val first = IndividualTariff.openQuestions(car, now).first()
        val changed = IndividualTariff.withAnswer(item, first.question, "Neu")
        assertEquals(item.tariffDetails.lines().size, changed.tariffDetails.lines().size)
        assertTrue(changed.tariffDetails.contains("Neu"))
    }

    @Test
    fun `young driver upgrade that ends with the contract blocks a general saving`() {
        val withBenefit = car.copy(tariffDetails = "SF 4 / 55 %", switchDisadvantages = "Young-Driver-Hochstufung entfällt")
        assertTrue(IndividualTariff.hasNonTransferableBenefits(withBenefit))
        assertTrue(accepted(finding(car.title), withBenefit).isEmpty())
        assertTrue("small saving", accepted(finding(car.title, 300, true, "Hochstufung", 5_600), withBenefit).isEmpty())
        assertTrue(IndividualTariff.keepNotes(listOf(finding(car.title)), listOf(withBenefit), now).single().contains("Young-Driver"))
        // Still much cheaper although the upgrade is gone
        val result = accepted(finding(car.title, 2_000, true, "Young-Driver-Hochstufung", 4_000), withBenefit).single()
        assertEquals(1_100L, result.monthlySavingsCents) // 612 € a year = 51 € a month, minus 40 €
        assertTrue(result.summary.contains("Entfällt beim Wechsel"))
    }

    @Test
    fun `denied benefits are none`() {
        assertFalse(IndividualTariff.hasNonTransferableBenefits(car.copy(tariffDetails = "Sondereinstufung oder Rabatt nur bei diesem Versicherer: keine")))
        assertFalse(IndividualTariff.hasNonTransferableBenefits(car.copy(tariffDetails = "SF 4, 55 %")))
    }

    @Test
    fun `confirmed best tariff is respected for a year`() {
        val confirmed = car.copy(tariffDetails = "SF 4", bestTariffConfirmedAt = now)
        assertTrue(accepted(finding(car.title, 3_000, true, "x", 2_000), confirmed).isEmpty())
        assertTrue(IndividualTariff.openQuestions(confirmed, now).isEmpty())
        val nextYear = now + 366L * 24 * 60 * 60 * 1000
        assertFalse(IndividualTariff.isConfirmedBest(confirmed, nextYear))
    }

    @Test
    fun `general market prices and impossible savings are no finding`() {
        assertTrue(accepted(finding(phone.title, 100, individual = false), phone).isEmpty())
        assertEquals(100L, accepted(finding(phone.title, 100), phone).single().monthlySavingsCents)
        assertTrue("more expensive", accepted(finding(phone.title, 100, true, "", 600), phone).isEmpty())
        assertTrue("unknown contract", accepted(finding("Gibt es nicht", 100), phone).isEmpty())
    }

    @Test
    fun `individual tariff survives a backup`() {
        val item = car.copy(tariffDetails = "SF 4\n9.000 km", switchDisadvantages = "Hochstufung", bestTariffConfirmedAt = now)
        val payload = FullBackupPayload(
            accounts = accounts, categories = emptyList(), budgets = emptyList(), allocations = emptyList(),
            fixedItems = listOf(item), transactions = emptyList(), rules = emptyList(), monthlySavings = emptyList(),
            savingsGoals = emptyList(), insuranceChecks = emptyList(), lifeProfile = null
        )
        assertEquals(item, BackupSerializer.parseFullJson(BackupSerializer.exportFullJson(payload)).fixedItems.single())
    }
}
