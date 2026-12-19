package com.example

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.ai.PER_MODEL_TIMEOUT_CONTRACT_MS
import com.example.ai.UploadedContractAnalysis
import com.example.ai.perModelTimeoutMs
import com.example.ai.removeContractIdentifiers
import com.example.data.db.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.BillingInterval
import com.example.data.model.FixedItemEntity
import com.example.data.repository.FinanceRepository
import com.example.domain.BackupSerializer
import com.example.domain.ContractOffers
import com.example.domain.FullBackupPayload
import com.example.domain.IndividualTariff
import com.example.domain.TariffFinding
import com.example.viewmodel.FinanzKompassViewModel
import com.example.viewmodel.withContractData
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Data read thoroughly from a contract document and the current offers the tariff check compares it with. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ContractReadingTest {

    private val now = 1_795_000_000_000L
    private val phone = FixedItemEntity(
        id = 12, title = "Handyvertrag", providerName = "Musterfunk", amountCents = 1_999, isContract = true,
        contractEndDate = "12.2026", tariffDetails = "Datenvolumen: 10 GB\nFür die Arbeit genutzt",
        contractExtract = "Tarifname: Alt"
    )
    private val analysis = UploadedContractAnalysis(
        title = "Mobilfunk L", providerName = "Musterfunk GmbH", amountCents = 2_499, interval = BillingInterval.MONTHLY,
        dayOfMonth = 7, cancellationNoticeDays = -1, contractEndDate = "30.06.2028", suggestedCategoryName = "",
        isInsurance = false, insuranceType = "", hasCheaperOption = false, estimatedMonthlySavingsCents = 0L,
        assessmentSummary = "", individualDetails = "Datenvolumen: 50 GB", cancellationNoticeMonths = 1,
        contractExtract = "Tarifname: Mobil L\nPreis nach Aktion: 29,99 €"
    )

    @Test
    fun `identifiers are removed but sums and postcode stay`() {
        val text = """
            Kundennummer: 4711 0815
            Versicherungsschein-Nr.: KR 123-456
            Deckungssumme: 10.000.000 €
            Beitragskonto: DE02 1203 0000 0000 2020 51
            Verbrauch: 2500 kWh, 10115
        """.trimIndent()
        assertEquals("Deckungssumme: 10.000.000 €\nBeitragskonto:\nVerbrauch: 2500 kWh, 10115", removeContractIdentifiers(text))
        assertEquals("Vertragslaufzeit: 24 Monate", removeContractIdentifiers("Vertragslaufzeit: 24 Monate"))
    }

    @Test
    fun `extract is told to the AI but its clauses are no benefit of the user`() {
        val item = phone.copy(contractExtract = "Rabattschutz: gegen Aufpreis möglich\nSelbstbeteiligung: 150 €")
        assertTrue(IndividualTariff.describe(item, now).contains("Auszug aus dem Vertrag: Rabattschutz: gegen Aufpreis möglich; Selbstbeteiligung: 150 €"))
        assertFalse(IndividualTariff.hasNonTransferableBenefits(item))
    }

    @Test
    fun `details with the labels of the questions are not asked again`() {
        val car = FixedItemEntity(id = 1, title = "KFZ-Versicherung", amountCents = 60_000, isContract = true)
        val read = car.copy(tariffDetails = IndividualTariff.questionLabels.joinToString("\n") { "$it: laut Vertrag" })
        assertTrue(IndividualTariff.openQuestions(car, now).isNotEmpty())
        assertTrue(IndividualTariff.openQuestions(read, now).isEmpty())
    }

    @Test
    fun `document data replaces the same topics and keeps everything else`() {
        val merged = phone.withContractData(analysis)
        assertEquals("Datenvolumen: 50 GB\nFür die Arbeit genutzt", merged.tariffDetails)
        assertEquals(analysis.contractExtract, merged.contractExtract)
        assertEquals(Triple(12L, "Handyvertrag", 1), Triple(merged.id, merged.title, merged.dayOfMonth))
        assertEquals(2_499L, merged.amountCents)
        assertEquals(1 to 30, merged.cancellationNoticeMonths to merged.cancellationNoticeDays)

        val nothingRead = analysis.copy(
            providerName = "", amountCents = 0, interval = BillingInterval.ANNUAL, contractEndDate = "", individualDetails = "",
            cancellationNoticeMonths = 0, contractExtract = ""
        )
        assertEquals(phone, phone.withContractData(nothingRead))
    }

    @Test
    fun `only contracts with a fair chance of a usable price are searched`() {
        val energy = FixedItemEntity(id = 1, title = "Strom", amountCents = 9_000, isContract = true)
        val known = energy.copy(id = 2, tariffDetails = "2.500 kWh, 10115")
        val items = listOf(
            phone.copy(contractEndDate = ""), energy, known, phone.copy(id = 3, bestTariffConfirmedAt = now), phone.copy(id = 4, isContract = false),
            FixedItemEntity(id = 5, title = "Autosteuer", amountCents = 99_000, isContract = true)
        )
        assertEquals(listOf(2L, 12L), IndividualTariff.contractsToSearch(items, "2026-12", now).map { it.id })
        val many = (1L..20L).map { known.copy(id = it, amountCents = it * 100) }
        assertEquals((20L downTo 13L).toList(), IndividualTariff.contractsToSearch(many, "2026-12", now).map { it.id })
    }

    @Test
    fun `the hint says whether the price was found or estimated`() {
        val offers = ContractOffers("Beispielnetz Flat 50 | 9,99 € | 24 Monate", listOf("beispielnetz.de"))
        assertEquals(listOf("beispielnetz.de"), IndividualTariff.sourcesOf("Beispielnetz Flat 50", offers))
        assertTrue("not among the results", IndividualTariff.sourcesOf("Erfunden XL", offers).isEmpty())
        assertTrue(IndividualTariff.sourcesOf("", offers).isEmpty())
        assertTrue(IndividualTariff.sourcesOf("Beispielnetz", null).isEmpty())

        fun summary(sources: List<String>) = IndividualTariff.acceptedFindings(
            listOf(TariffFinding(phone.title, true, 1_000, "Wechseln.", true, priceSources = sources)), listOf(phone), now
        ).single().summary
        assertEquals("Wechseln. ${IndividualTariff.ESTIMATED_PRICE_NOTE}", summary(emptyList()))
        assertTrue(summary(listOf("beispielnetz.de")).contains(Regex("Preis aus Google-Suche \\(beispielnetz\\.de\\), Stand \\d{2}\\.\\d{2}\\.2026\\.")))
    }

    @Test
    fun `reading a contract gets more time than a receipt`() {
        assertEquals(60_000L, perModelTimeoutMs(150_000L, hasFile = true, singleAttempt = false, fileCapMs = PER_MODEL_TIMEOUT_CONTRACT_MS))
    }

    @Test
    fun `saving the read contract updates the Fixposten and undo restores it`() {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            runBlocking {
                val repo = FinanceRepository(db.dao())
                val vm = FinanzKompassViewModel(ApplicationProvider.getApplicationContext(), dbOverride = db, runStartupSync = false)
                repo.upsertAccount(AccountEntity(id = 1L, name = "Giro"))
                val stored = phone.copy(accountId = 1L)
                repo.upsertFixedItem(stored)
                val read = stored.withContractData(analysis)
                vm.saveFixedItem(
                    existing = stored, title = read.title, type = read.type, amountCents = read.amountCents, interval = read.interval,
                    dayOfMonth = read.dayOfMonth, categoryId = null, accountId = 1L, isContract = true, providerName = read.providerName,
                    cancellationNoticeDays = read.cancellationNoticeDays, cancellationNoticeMonths = read.cancellationNoticeMonths,
                    contractEndDate = read.contractEndDate, tariffDetails = read.tariffDetails,
                    switchDisadvantages = read.switchDisadvantages, contractExtract = read.contractExtract
                )
                withTimeout(10_000) { while (repo.getFixedItemsOnce().single() != read) delay(20) }
                withTimeout(10_000) {
                    while (repo.getFixedItemsOnce().single() != stored) {
                        vm.undoLastActionNow()
                        delay(20)
                    }
                }
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun `extract survives a backup and older backups have none`() {
        val payload = FullBackupPayload(
            accounts = emptyList(), categories = emptyList(), budgets = emptyList(), allocations = emptyList(),
            fixedItems = listOf(phone), transactions = emptyList(), rules = emptyList(), monthlySavings = emptyList(),
            savingsGoals = emptyList(), insuranceChecks = emptyList(), lifeProfile = null
        )
        val json = BackupSerializer.exportFullJson(payload)
        assertEquals(phone, BackupSerializer.parseFullJson(json).fixedItems.single())
        val old = org.json.JSONObject(json).apply { getJSONArray("fixedItems").getJSONObject(0).remove("contractExtract") }
        assertEquals("", BackupSerializer.parseFullJson(old.toString()).fixedItems.single().contractExtract)
    }

    @Test
    fun `migration 15 to 16 keeps the contracts`() {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext<Context>())
                .name(null)
                .callback(object : SupportSQLiteOpenHelper.Callback(15) {
                    override fun onCreate(db: SupportSQLiteDatabase) =
                        db.execSQL("CREATE TABLE `fixed_items` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `title` TEXT NOT NULL)")

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        helper.use {
            val db = it.writableDatabase
            db.execSQL("INSERT INTO fixed_items (id, title) VALUES (1, 'Strom')")
            AppDatabase.MIGRATION_15_16.migrate(db)
            db.query("SELECT title, contractExtract FROM fixed_items").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("Strom" to "", c.getString(0) to c.getString(1))
            }
        }
        assertEquals(17, AppDatabase.ALL_MIGRATIONS.last().endVersion)
        assertNull(AppDatabase.ALL_MIGRATIONS.toList().zipWithNext().firstOrNull { (a, b) -> a.endVersion != b.startVersion })
    }
}
