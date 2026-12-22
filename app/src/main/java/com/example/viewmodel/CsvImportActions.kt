package com.example.viewmodel

import android.net.Uri
import com.example.ai.MERCHANT_LOOKUP_TIMEOUT_MS
import com.example.bank.BankSyncManager
import com.example.bank.FirstImport
import com.example.data.model.AccountEntity
import com.example.domain.CsvPreviewEditing
import com.example.data.model.BalanceAnchorSource
import com.example.data.model.CategoryEntity
import com.example.data.model.TransactionType
import com.example.domain.AccountBalanceCalculations
import com.example.domain.BankCsvFormat
import com.example.domain.CashDepositMatcher
import com.example.domain.CsvBankImporter
import com.example.domain.CsvParseResult
import com.example.domain.CurrencyUtils
import com.example.domain.ImportPreviewItem
import com.example.domain.MerchantNameExtractor
import com.example.domain.StatementBalance
import com.example.system.AppErrorLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * CSV import of [FinanzKompassViewModel]: parse a bank CSV into the import preview, look up unknown merchants,
 * edit the preview and commit it. The bank connection reuses this preview (see [BankConnectionActions]).
 * Also holds the CSV size limit helpers that the UI uses.
 */
class CsvImportActions(
    private val core: ViewModelCore,
    private val transferActions: TransferActions,
    private val aiAssistActions: AiAssistActions,
    private val bankStatus: BankStatus,
    private val uiState: StateFlow<FinanzKompassUiState>
) {
    private val repository = core.repository
    private val importCommitter = core.importCommitter
    private val preferences = core.preferences
    private val aiService = core.aiService
    private val bankStore = core.bankStore

    /** The bank's first import while it is shown in the preview; confirmed when the preview is committed. */
    @Volatile
    private var pendingFirstImport: FirstImport? = null

    /** Reading and parsing of the chosen CSV file; cancelled when the preview closes or another import starts. */
    internal var csvParseJob: Job? = null
        private set

    private var csvWebLookupJob: Job? = null
    private val isCommittingCsvImport = java.util.concurrent.atomic.AtomicBoolean(false)

    /** True while [commitCsvImport] writes the preview into the database. */
    val isCommitting: Boolean get() = isCommittingCsvImport.get()

    // --- CSV Import & AI Receipt Scan & AI Categorization ---

    /**
     * Reads the picked document URI and parses it directly inside [viewModelScope] so Activity
     * recreation or Compose scope cancellation after returning from the system file picker can never
     * silently drop the CSV import.
     */
    fun parseCsvFromUri(uri: Uri, targetAccountId: Long?) {
        csvWebLookupJob?.cancel()
        pendingFirstImport = null
        core.aiState.update {
            it.copy(
                isParsingCsv = true,
                csvPreview = null,
                isBankPreview = false,
                isLookingUpCsvMerchants = false,
                csvLookupCompleted = 0,
                csvLookupTotal = 0,
                csvLookupSkippedCount = 0,
                csvCategoryBulkFeedback = null
            )
        }
        csvParseJob?.cancel()
        csvParseJob = core.launchIo {
            try {
                var unreadableReason: String? = null
                val csvContent = try {
                    readCsvUriText(uri)
                } catch (e: CsvTooLargeException) {
                    unreadableReason = e.message
                    null
                }
                if (csvContent == null) {
                    val msg = unreadableReason
                        ?: "Die ausgewählte CSV-Datei konnte nicht gelesen werden. Bitte wähle die Datei erneut aus."
                    AppErrorLogger.logError("CSV-Import", msg)
                    core.aiState.update {
                        it.copy(
                            isParsingCsv = false,
                            csvPreview = CsvParseResult(
                                detectedFormat = BankCsvFormat.GENERIC,
                                items = emptyList(),
                                skippedDuplicatesCount = 0,
                                refundsCount = 0,
                                errorMessage = msg
                            )
                        )
                    }
                    return@launchIo
                }

                var accounts = repository.getAccountsOnce()
                if (accounts.isEmpty()) {
                    repository.initializeDefaults()
                    accounts = repository.getAccountsOnce()
                }
                val targetAccount = accounts.firstOrNull { it.id == targetAccountId }
                    ?: CashDepositMatcher.firstNonCashAccount(accounts)
                if (targetAccount == null) {
                    val msg = "Kein Zielkonto vorhanden. Bitte lege zuerst ein Konto an."
                    AppErrorLogger.logError("CSV-Import", msg)
                    core.aiState.update {
                        it.copy(
                            isParsingCsv = false,
                            csvPreview = CsvParseResult(
                                detectedFormat = BankCsvFormat.GENERIC,
                                items = emptyList(),
                                skippedDuplicatesCount = 0,
                                refundsCount = 0,
                                errorMessage = msg
                            )
                        )
                    }
                    return@launchIo
                }

                parseCsvContentInternal(csvContent, targetAccount, accounts)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = "CSV-Import fehlgeschlagen: ${e.localizedMessage ?: "Unbekannter Fehler"}"
                AppErrorLogger.logError("CSV-Import", "Unerwarteter Fehler beim CSV-Import (${e.javaClass.simpleName})")
                core.aiState.update {
                    it.copy(
                        isParsingCsv = false,
                        csvPreview = CsvParseResult(
                            detectedFormat = BankCsvFormat.GENERIC,
                            items = emptyList(),
                            skippedDuplicatesCount = 0,
                            refundsCount = 0,
                            errorMessage = msg
                        )
                    )
                }
            }
        }
    }

    fun parseCsvText(csvContent: String, targetAccount: AccountEntity) {
        csvWebLookupJob?.cancel()
        pendingFirstImport = null
        core.aiState.update {
            it.copy(
                isParsingCsv = true,
                csvPreview = null,
                isBankPreview = false,
                isLookingUpCsvMerchants = false,
                csvLookupCompleted = 0,
                csvLookupTotal = 0,
                csvLookupSkippedCount = 0,
                csvCategoryBulkFeedback = null
            )
        }
        csvParseJob?.cancel()
        csvParseJob = core.launchIo {
            try {
                val accounts = repository.getAccountsOnce()
                parseCsvContentInternal(csvContent, targetAccount, accounts)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = "CSV-Import fehlgeschlagen: ${e.localizedMessage ?: "Unbekannter Fehler"}"
                AppErrorLogger.logError("CSV-Import", "Unerwarteter Fehler beim CSV-Parsing (${e.javaClass.simpleName})")
                core.aiState.update {
                    it.copy(
                        isParsingCsv = false,
                        csvPreview = CsvParseResult(
                            detectedFormat = BankCsvFormat.GENERIC,
                            items = emptyList(),
                            skippedDuplicatesCount = 0,
                            refundsCount = 0,
                            errorMessage = msg
                        )
                    )
                }
            }
        }
    }

    private suspend fun parseCsvContentInternal(
        csvContent: String,
        targetAccount: AccountEntity,
        accounts: List<AccountEntity>
    ) {
        val categories = repository.getCategoriesOnce()
        val rules = repository.getMerchantRulesOnce()
        // Include hidden transactions & hashes so previously hidden bookings are NOT re-imported as duplicates.
        val txs = repository.getAllTransactionsOnce()
        val hashes = repository.getAllExternalHashes()
        val fixedItems = repository.getFixedItemsOnce()

        val parsed = CsvBankImporter.parseCsv(
            csvContent = csvContent,
            targetAccount = targetAccount,
            allAccounts = accounts,
            categories = categories,
            rules = rules,
            existingTransactions = txs,
            existingHashes = hashes,
            fixedItems = fixedItems
        )
        if (parsed.errorMessage != null) {
            AppErrorLogger.logError(
                source = "CSV-Import",
                message = parsed.errorMessage,
                details = "Dateilänge: ${csvContent.length} Zeichen"
            )
        }
        // Closed or replaced meanwhile (another file, bank preview): this result must not come back
        currentCoroutineContext().ensureActive()
        core.aiState.update {
            it.copy(
                isParsingCsv = false,
                csvPreview = parsed,
                isBankPreview = false,
                isLookingUpCsvMerchants = false,
                csvLookupCompleted = 0,
                csvLookupTotal = 0,
                csvLookupSkippedCount = 0,
                csvCategoryBulkFeedback = null
            )
        }

        // Automatically look up unknown merchants in the background with a strict time limit per merchant!
        if (parsed.errorMessage == null) {
            startCsvUnknownMerchantWebLookup(parsed, categories)
        }
    }

    private fun readCsvUriText(uri: Uri): String? {
        return runCatching {
            val bytes = core.app.contentResolver
                .openInputStream(uri)?.use { input ->
                    // A bank statement is a few hundred KB; anything far larger is not one and would exhaust memory
                    val limited = input.readNBytesCompat(MAX_CSV_BYTES + 1)
                    if (limited.size > MAX_CSV_BYTES) throw CsvTooLargeException()
                    limited
                } ?: return null
            if (bytes.size >= 2) {
                val b0 = bytes[0].toInt() and 0xFF
                val b1 = bytes[1].toInt() and 0xFF
                if (b0 == 0xFF && b1 == 0xFE) {
                    return@runCatching String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
                }
                if (b0 == 0xFE && b1 == 0xFF) {
                    return@runCatching String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
                }
            }
            if (bytes.size >= 3) {
                val b0 = bytes[0].toInt() and 0xFF
                val b1 = bytes[1].toInt() and 0xFF
                val b2 = bytes[2].toInt() and 0xFF
                if (b0 == 0xEF && b1 == 0xBB && b2 == 0xBF) {
                    return@runCatching String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
                }
            }
            val utf8 = String(bytes, Charsets.UTF_8)
            // German Commerzbank exports often use Windows-1252 / ISO-8859-1 (umlauts & €)
            if (utf8.contains("\uFFFD")) {
                val cp1252 = runCatching { java.nio.charset.Charset.forName("windows-1252") }
                    .getOrDefault(Charsets.ISO_8859_1)
                String(bytes, cp1252)
            } else {
                utf8
            }
        }.getOrElse { if (it is CsvTooLargeException) throw it else null }
    }

    fun startCsvUnknownMerchantWebLookup(
        parsed: CsvParseResult,
        categories: List<CategoryEntity>
    ) {
        val unknownByKey = parsed.items
            .filter {
                !it.isDuplicate &&
                    !it.hasGenericMerchantName &&
                    it.categoryId == null &&
                    it.merchantName.isNotBlank() &&
                    !MerchantNameExtractor.isGenericTechnicalLabel(it.merchantName)
            }
            .groupBy { it.merchantName.trim().lowercase() }
            .entries
            .take(15) // Cap batch to keep imports snappy

        if (unknownByKey.isEmpty()) return

        csvWebLookupJob?.cancel()
        csvWebLookupJob = core.launchIo {
            // Switched off in the settings: unknown merchants stay open for the user, nothing is sent to Google
            if (!preferences.getSettingsOnce().autoMerchantLookupEnabled) return@launchIo
            if (!aiService.isAiConfigured() || !aiService.isWebSearchAllowed()) return@launchIo
            val catNames = categories.map { it.name }
            var completed = 0
            var skipped = 0
            // All preview mutations go through core.aiState.update (atomic): this job runs on an IO thread while the
            // user edits categories on the main thread – a plain read-modify-write could drop the user's choice.
            core.aiState.update {
                it.copy(
                    isLookingUpCsvMerchants = true,
                    csvLookupCompleted = 0,
                    csvLookupTotal = unknownByKey.size,
                    csvLookupSkippedCount = 0
                )
            }

            for ((merchantKey, groupItems) in unknownByKey) {
                // Skip lookup immediately if the user already manually assigned this merchant!
                val stillNeedsLookup = core.aiState.value.csvPreview?.items?.any {
                    it.merchantName.trim().lowercase() == merchantKey &&
                        !it.isDuplicate &&
                        it.categoryId == null
                } ?: false
                if (!stillNeedsLookup) {
                    completed++
                    val completedSoFar = completed
                    core.aiState.update { it.copy(csvLookupCompleted = completedSoFar) }
                    continue
                }

                val sample = groupItems.first()
                // Strict per-merchant time limit: if the lookup takes too long, skip this merchant!
                val res = aiService.categorizeMerchant(
                    merchantName = sample.merchantName,
                    rawPurpose = sample.rawPurpose,
                    availableCategories = catNames,
                    allowGoogleSearch = true,
                    timeoutMs = MERCHANT_LOOKUP_TIMEOUT_MS
                )
                completed++

                val matchedCat = res.getOrNull()?.let { sug ->
                    if (!sug.needsManualInput || sug.suggestedCategoryName.isNotBlank()) {
                        aiAssistActions.resolveCategoryMatch(sug.suggestedCategoryName, categories)
                    } else null
                }
                val hint = res.getOrNull()?.reason.orEmpty()

                if (matchedCat == null) {
                    skipped++
                }

                val completedSoFar = completed
                val skippedSoFar = skipped
                core.aiState.update { st ->
                    val currentPreview = st.csvPreview ?: return@update st
                    val updatedItems = currentPreview.items.map { item ->
                        if (item.merchantName.trim().lowercase() == merchantKey && item.categoryId == null) {
                            if (matchedCat != null) {
                                item.copy(
                                    categoryId = matchedCat.id,
                                    needsCategoryReview = false,
                                    webLookupStatus = "FOUND",
                                    webLookupHint = hint
                                )
                            } else {
                                item.copy(
                                    webLookupStatus = "SKIPPED",
                                    webLookupHint = if (res.exceptionOrNull() is TimeoutCancellationException) {
                                        "Zeitlimit überschritten – übersprungen"
                                    } else {
                                        ""
                                    }
                                )
                            }
                        } else {
                            item
                        }
                    }
                    st.copy(
                        csvPreview = currentPreview.copy(items = updatedItems),
                        csvLookupCompleted = completedSoFar,
                        csvLookupSkippedCount = skippedSoFar
                    )
                }
            }

            core.aiState.update { it.copy(isLookingUpCsvMerchants = false) }
        }
    }

    /** Stops the merchant lookup without touching the preview (app reset). */
    fun cancelWebLookupJob() {
        csvWebLookupJob?.cancel()
    }

    fun cancelCsvWebLookup() {
        csvWebLookupJob?.cancel()
        csvWebLookupJob = null
        core.aiState.update { it.copy(isLookingUpCsvMerchants = false) }
    }

    fun clearCsvPreview() {
        cancelCsvWebLookup()
        csvParseJob?.cancel()
        pendingFirstImport = null
        core.aiState.update {
            it.copy(
                isParsingCsv = false,
                csvPreview = null,
                isBankPreview = false,
                csvLookupCompleted = 0,
                csvLookupTotal = 0,
                csvLookupSkippedCount = 0,
                csvCategoryBulkFeedback = null
            )
        }
    }

    /** Shows the first bookings of a bank connection in the import preview (see [BankConnectionActions]). */
    suspend fun showBankImportPreview(first: FirstImport) {
        clearCsvPreview()
        pendingFirstImport = first
        core.aiState.update { it.copy(csvPreview = first.result, isBankPreview = true) }
        startCsvUnknownMerchantWebLookup(first.result, repository.getCategoriesOnce())
    }

    private fun confirmFirstBankImport(first: FirstImport) {
        pendingFirstImport = null
        core.bankSync.confirmFirstImport(first)
        bankStatus.refresh()
    }

    fun updateCsvPreviewItemCategory(itemId: String, categoryId: Long?) {
        val catName = uiState.value.categories.firstOrNull { it.id == categoryId }?.name
        core.aiState.update { st ->
            val current = st.csvPreview ?: return@update st
            val clickedItem = current.items.firstOrNull { it.id == itemId } ?: return@update st
            val (updated, affectedCount) = CsvPreviewEditing.applyCategoryToMerchant(
                items = current.items,
                clickedItemId = itemId,
                categoryId = categoryId
            )
            val feedback = if (affectedCount > 1 && catName != null) {
                "Kategorie „$catName“ für alle $affectedCount Buchungen von „${clickedItem.merchantName}“ übernommen"
            } else {
                null
            }
            st.copy(
                csvPreview = current.copy(items = updated),
                csvCategoryBulkFeedback = feedback
            )
        }
    }

    fun updateCsvPreviewItemDetails(
        itemId: String,
        newMerchantName: String,
        newType: String,
        newCategoryId: Long?,
        applyToSameGroup: Boolean,
        linkedRefundTxId: Long?,
        linkedRefundPreviewItemId: String?,
        refundTargetYearMonth: String?,
        linkedFixedItemId: Long?,
        transferAccountId: Long?
    ) {
        val state = uiState.value
        val allFixedItems = state.fixedIncomeItems + state.fixedExpenseItems
        core.aiState.update { st ->
            val current = st.csvPreview ?: return@update st
            val (updated, affectedCount) = CsvPreviewEditing.updatePreviewItemDetails(
                items = current.items,
                itemId = itemId,
                newMerchantName = newMerchantName,
                newType = newType,
                newCategoryId = newCategoryId,
                applyToSameGroup = applyToSameGroup,
                linkedRefundTxId = linkedRefundTxId,
                linkedRefundPreviewItemId = linkedRefundPreviewItemId,
                refundTargetYearMonth = refundTargetYearMonth,
                linkedFixedItemId = linkedFixedItemId,
                fixedItems = allFixedItems,
                existingTransactions = state.allTransactions,
                transferAccountId = transferAccountId
            )
            val newRefundCount = updated.count { !it.isDuplicate && it.type == TransactionType.REFUND }
            val feedback = if (affectedCount > 1) {
                "$affectedCount Buchungen in der Vorschau angepasst"
            } else {
                null
            }
            st.copy(
                csvPreview = current.copy(
                    items = updated,
                    refundsCount = newRefundCount
                ),
                csvCategoryBulkFeedback = feedback
            )
        }
    }

    fun setAllCsvPreviewItemsSelected(selected: Boolean) {
        core.aiState.update { st ->
            val current = st.csvPreview ?: return@update st
            val updated = current.items.map { item ->
                if (item.isDuplicate) item else item.copy(isSelectedForImport = selected)
            }
            st.copy(csvPreview = current.copy(items = updated))
        }
    }

    fun toggleCsvPreviewItemSelected(itemId: String) {
        core.aiState.update { st ->
            val current = st.csvPreview ?: return@update st
            val updated = current.items.map { item ->
                if (item.id == itemId) item.copy(isSelectedForImport = !item.isSelectedForImport) else item
            }
            st.copy(csvPreview = current.copy(items = updated))
        }
    }

    fun commitCsvImport(items: List<ImportPreviewItem>, rememberCategoriesAsRules: Boolean) {
        if (!isCommittingCsvImport.compareAndSet(false, true)) return
        cancelCsvWebLookup()
        core.launchIo {
            try {
                val firstImport = pendingFirstImport
                val statement = core.aiState.value.csvPreview?.statementBalance?.takeIf { !core.aiState.value.isBankPreview }
                val result = importCommitter.commit(items, rememberCategoriesAsRules)
                // For the undo: before the first bank import the bank state (otherwise the removed bookings count as
                // "seen" and never come back), before taking over a statement balance the account's anchor
                val bankSnapshot = if (firstImport != null) bankStore.load() else null
                if (firstImport != null) confirmFirstBankImport(firstImport)
                val statementAccountId = items.firstOrNull()?.accountId
                val accountBeforeStatement = if (statement != null && statementAccountId != null) {
                    repository.getAccountsOnce().firstOrNull { it.id == statementAccountId }
                } else {
                    null
                }
                if (statement != null && statementAccountId != null) adoptStatementBalance(statementAccountId, statement)
                clearCsvPreview()
                if (result.importedCount == 0) {
                    core.emitMessage(result.label)
                    return@launchIo
                }
                core.pushUndo(result.label, touchesSettings = bankSnapshot != null) {
                    result.revert()
                    bankSnapshot?.let { bankStatus.restore(it) }
                    accountBeforeStatement?.let { before ->
                        repository.getAccountsOnce().firstOrNull { it.id == before.id }?.let { now ->
                            repository.upsertAccount(
                                now.copy(
                                    balanceAnchorCents = before.balanceAnchorCents,
                                    balanceAnchorDateKey = before.balanceAnchorDateKey,
                                    balanceAnchorMillis = before.balanceAnchorMillis,
                                    balanceAnchorSource = before.balanceAnchorSource,
                                    openFundingCents = before.openFundingCents
                                )
                            )
                        }
                    }
                }
                transferActions.markCertainTransfers()
                core.applyPayPalPurposes()
                result.latestYearMonth?.let { latestYm ->
                    // Never silently pull the user back into a finished past month when importing older history.
                    if (latestYm >= core.selectedYearMonth.value) {
                        core.selectedYearMonth.value = latestYm
                    }
                    core.checkAndNotifyBudgets(latestYm)
                }
            } finally {
                isCommittingCsvImport.set(false)
            }
        }
    }

    /**
     * The balance printed in an imported statement becomes the account's real balance, unless the account already
     * has a newer one (bank connection or typed by hand).
     */
    private suspend fun adoptStatementBalance(accountId: Long, statement: StatementBalance) {
        val account = repository.getAccountsOnce().firstOrNull { it.id == accountId } ?: return
        if (account.balanceAnchorCents != null && account.balanceAnchorDateKey > statement.dateKey) return
        BankSyncManager.adoptBalance(
            repository, accountId, statement.cents, statement.dateKey, System.currentTimeMillis(), BalanceAnchorSource.CSV
        )
        val balance = AccountBalanceCalculations.computeAccountBalances(
            repository.getAccountsOnce(),
            repository.getAllTransactionsOnce(),
            core.todayDateKey.value
        ).firstOrNull { it.account.id == accountId }?.balanceCents ?: return
        core.emitMessage("Kontostand ${account.name} aus der CSV übernommen: ${CurrencyUtils.formatEuro(balance)}")
    }
}

/** Largest CSV file read for an import (20 MB). */
internal const val MAX_CSV_BYTES = 20 * 1024 * 1024

internal class CsvTooLargeException : Exception("Die Datei ist größer als 20 MB – das ist keine Kontoauszugs-CSV.")

/** Reads at most [limit] bytes (InputStream.readNBytes needs API 33). */
internal fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    var total = 0
    while (total < limit) {
        val read = read(buffer, 0, minOf(buffer.size, limit - total))
        if (read < 0) break
        out.write(buffer, 0, read)
        total += read
    }
    return out.toByteArray()
}
