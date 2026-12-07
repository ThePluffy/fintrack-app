package com.example.domain

import com.example.data.model.AccountEntity
import com.example.data.model.BillingInterval
import com.example.data.model.BudgetPeriod
import com.example.data.model.CategoryEntity
import com.example.data.model.ExpenseAllocationMode
import com.example.data.model.FixedItemEntity
import com.example.data.model.FixedItemType
import com.example.data.model.IncomeAllocationScope
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.model.isTransferCounterpart
import java.security.MessageDigest
import kotlin.math.abs

enum class BankCsvFormat(val label: String) {
    COMMERZBANK("Commerzbank"),
    PAYPAL("PayPal"),
    TRADE_REPUBLIC("Trade Republic"),
    GENERIC("Allgemeine CSV")
}

data class ImportPreviewItem(
    val id: String,
    val merchantName: String,
    val rawPurpose: String,
    val amountCents: Long,
    val type: String,
    val yearMonth: String,
    val dayOfMonth: Int,
    val dateKey: Int,
    val accountId: Long,
    val categoryId: Long?,
    val externalHash: String,
    val isDuplicate: Boolean,
    val isRefundDetected: Boolean,
    val needsCategoryReview: Boolean,
    val isSelectedForImport: Boolean = !isDuplicate,
    val reconcileTargetTxId: Long? = null,
    val reconcilePreviousAmountCents: Long? = null,
    val reconcilePreviousMerchant: String? = null,
    val webLookupStatus: String = "", // "", "FOUND", "SKIPPED"
    val webLookupHint: String = "",
    val rawCsvDetails: String = "",
    val hasGenericMerchantName: Boolean = false,
    val linkedRefundTxId: Long? = null,
    val linkedRefundPreviewItemId: String? = null,
    val refundTargetYearMonth: String? = null,
    val linkedFixedItemId: Long? = null,
    val linkedFixedItemTitle: String? = null,
    val replacesAutoFixedTxId: Long? = null,
    val isCategoryManual: Boolean = false,
    val transferAccountId: Long? = null,
    /**
     * Booking captured live from a push notification that this (duplicate) row confirms. The live booking keeps
     * its date – the day of purchase – and takes over this row's hash and bank text.
     */
    val upgradesLiveTxId: Long? = null,
    /** Stored booking this duplicate row stands for, so the commit does not match a second identical row to it. */
    val duplicateOfTxId: Long? = null
)

data class CsvParseResult(
    val detectedFormat: BankCsvFormat,
    val items: List<ImportPreviewItem>,
    val skippedDuplicatesCount: Int,
    val refundsCount: Int,
    val reconciledManualCount: Int = 0,
    val errorMessage: String? = null,
    /** Account balance after the latest row, if the file has a balance column. */
    val statementBalance: StatementBalance? = null,
    /** Rows without a readable date or amount: left out, the import dialog says how many. */
    val unreadableRowsCount: Int = 0,
    /** Pending ("vorgemerkt") rows: left out, the booked row comes with a later statement. */
    val pendingRowsCount: Int = 0
)

/** Balance printed in a bank statement: [cents] after all bookings up to and including [dateKey]. */
data class StatementBalance(val cents: Long, val dateKey: Int)

object CsvBankImporter {

    /** From this many incoming PayPal payments of the same person on, "Freizeit & Sport" is suggested for them. */
    const val PAYPAL_REPEAT_SENDER_MIN = 3

    fun parseCsv(
        csvContent: String,
        targetAccount: AccountEntity,
        allAccounts: List<AccountEntity>,
        categories: List<CategoryEntity>,
        rules: List<MerchantRuleEntity>,
        existingTransactions: List<TransactionEntity>,
        existingHashes: Set<String>,
        fixedItems: List<FixedItemEntity> = emptyList(),
        /** False for a row that is itself a push notification: a second purchase must not confirm the first one. */
        matchLiveCaptures: Boolean = true
    ): CsvParseResult {
        val cleanedContent = csvContent.replace("\uFEFF", "").trim()
        if (cleanedContent.startsWith("%PDF-")) {
            return CsvParseResult(
                detectedFormat = BankCsvFormat.GENERIC,
                items = emptyList(),
                skippedDuplicatesCount = 0,
                refundsCount = 0,
                errorMessage = "Du hast eine PDF-Datei gewählt. Bitte exportiere deine Umsätze als CSV-Datei (z. B. im Commerzbank Online-Banking unter „Umsätze → Exportieren → CSV“)."
            )
        }

        val delimiter = detectDelimiter(cleanedContent)
        // Proper RFC-4180 multiline record parsing (critical for Commerzbank quoted Buchungstext with newlines!)
        val records = parseCsvRecords(cleanedContent, delimiter)
            .filter { row -> row.any { it.isNotBlank() } }

        if (records.size < 2) {
            return CsvParseResult(
                detectedFormat = BankCsvFormat.GENERIC,
                items = emptyList(),
                skippedDuplicatesCount = 0,
                refundsCount = 0,
                errorMessage = "Die ausgewählte Datei enthält zu wenige Zeilen für einen CSV-Import."
            )
        }

        // Locate header row (Commerzbank/German banks often put 1-8 metadata lines before the actual table header)
        val headerIdx = records.indexOfFirst { row ->
            val lowerCells = row.map { normalizeHeader(it) }
            val hasDateHeader = lowerCells.any { isDateHeader(it) }
            val hasAmountHeader = lowerCells.any { isAmountHeader(it) || isDebitHeader(it) || isCreditHeader(it) }
            hasDateHeader && hasAmountHeader
        }

        val hasExplicitHeader = headerIdx >= 0
        val rawHeaders = if (hasExplicitHeader) records[headerIdx].map { it.trim().replace("\"", "").replace("\uFEFF", "") } else emptyList()
        val headers = if (hasExplicitHeader) rawHeaders.map { normalizeHeader(it) } else emptyList()
        val dataStartIdx = if (hasExplicitHeader) headerIdx + 1 else 0

        var dateCol = if (hasExplicitHeader) findDateColumn(headers) else -1
        var amountCol = if (hasExplicitHeader) findAmountColumn(headers) else -1
        val debitCol = if (hasExplicitHeader) headers.indexOfFirst { isDebitHeader(it) } else -1
        val creditCol = if (hasExplicitHeader) headers.indexOfFirst { isCreditHeader(it) } else -1
        val nameCol = if (hasExplicitHeader) findNameColumn(headers) else -1
        var purposeCol = if (hasExplicitHeader) findPurposeColumn(headers) else -1
        val typeCol = if (hasExplicitHeader) findTypeColumn(headers) else -1
        val statusCol = if (hasExplicitHeader) headers.indexOfFirst { it == "status" || it == "state" } else -1
        // Only real per-booking ids. A "Mandatsreferenz" is the same for every debit of a creditor and a
        // "Kundenreferenz" is often "NOTPROVIDED": as a hash key every later month counted as a duplicate.
        // Plain "Referenz" is the unique key written by BankTransactionParser.
        val txCodeCol = if (hasExplicitHeader) headers.indexOfFirst {
            it.contains("transaktionscode") ||
                it == "referenz" ||
                it.contains("transaction id") ||
                it.contains("transaction_id") ||
                it == "id" ||
                it == "tx_id"
        } else -1
        var signCol = if (hasExplicitHeader) headers.indexOfFirst { it == "soll/haben" || it == "s/h" || it == "vorzeichen" || it == "direction" } else -1

        // Fallback heuristic if header wasn't standard (e.g. headerless Commerzbank export)
        if (dateCol < 0 || (amountCol < 0 && debitCol < 0 && creditCol < 0)) {
            val sampleRows = records.drop(dataStartIdx).take(15)
            val maxCols = sampleRows.maxOfOrNull { it.size } ?: 0
            // The column that holds a date / an amount in most sample rows, not the first one with a single hit
            // (one booking text with a date in it would otherwise become the date column)
            fun bestColumn(exclude: Int, hit: (String) -> Boolean): Int {
                val counts = (0 until maxCols).filter { it != exclude }.associateWith { col -> sampleRows.count { r -> col < r.size && hit(r[col]) } }
                val best = counts.maxByOrNull { it.value } ?: return -1
                return if (best.value >= 1) counts.entries.first { it.value == best.value }.key else -1
            }
            if (dateCol < 0) {
                dateCol = bestColumn(-1) { DateUtils.parseDateStringToYearMonthAndDay(it) != null }
            }
            if (amountCol < 0 && debitCol < 0 && creditCol < 0) {
                amountCol = bestColumn(dateCol) { looksLikeAmountCell(it) }
            }
            if (purposeCol < 0) {
                purposeCol = (0 until maxCols).maxByOrNull { col ->
                    if (col == dateCol || col == amountCol || col == typeCol) 0
                    else sampleRows.sumOf { r -> r.getOrNull(col)?.length ?: 0 }
                } ?: -1
            }
        }

        // A debit/credit column without a header (e.g. Volksbank "S"/"H"): found by its content
        if (signCol < 0) {
            val sample = records.drop(dataStartIdx).take(50)
            val width = sample.maxOfOrNull { it.size } ?: 0
            signCol = (0 until width).firstOrNull { col ->
                col != dateCol && col != amountCol && col != typeCol &&
                    sample.mapNotNull { it.getOrNull(col)?.trim()?.uppercase()?.takeIf { v -> v.isNotEmpty() } }.let { vals ->
                        vals.size >= 2 && vals.all { it == "S" || it == "H" }
                    }
            } ?: -1
        }
        // Decimal point or comma: decided once for the whole file ("1,500" is 1500 in an English export)
        val dotDecimal = CurrencyUtils.usesDecimalPoint(
            records.drop(dataStartIdx).take(200).flatMap { r -> listOf(amountCol, debitCol, creditCol).mapNotNull { r.getOrNull(it) } }
        )

        val excludedFromTextCols = setOf(dateCol, amountCol, debitCol, creditCol, typeCol, statusCol, txCodeCol, signCol)
        val orderedTextCols = if (hasExplicitHeader) {
            findOrderedDescriptiveTextColumns(headers, excludedFromTextCols, nameCol, purposeCol)
        } else {
            listOf(nameCol, purposeCol).filter { it >= 0 }.distinct()
        }

        val format = detectFormat(headers, cleanedContent, targetAccount.name)

        if (dateCol < 0 || (amountCol < 0 && debitCol < 0 && creditCol < 0)) {
            return CsvParseResult(
                detectedFormat = format,
                items = emptyList(),
                skippedDuplicatesCount = 0,
                refundsCount = 0,
                errorMessage = "Datum- oder Betrag-Spalte konnte in dieser Datei nicht erkannt werden. Bitte prüfe, ob es ein gültiger CSV-Export (z. B. Commerzbank, PayPal oder Trade Republic) ist."
            )
        }

        val slashMonthFirst = DateUtils.slashDatesAreMonthFirst(records.drop(dataStartIdx).mapNotNull { it.getOrNull(dateCol) })
        // PayPal books a purchase in a foreign currency as the foreign row plus two "Währungsumrechnung" rows. The euro
        // conversion row holds what really left the euro balance, keyed by the related code (= the foreign row's code).
        val currencyCol = if (format == BankCsvFormat.PAYPAL) findCurrencyColumn(headers) else -1
        val payPalTimeCol = headers.indexOfFirst { it == "uhrzeit" || it == "time" }
        val payPalRelatedCodeCol = headers.indexOfFirst {
            it.contains("zugehörig") || it.contains("zugehoerig") || it.contains("reference txn")
        }
        val payPalEuroConversions = mutableMapOf<String, Long>()
        if (currencyCol >= 0 && typeCol >= 0) {
            for (cols in records.drop(dataStartIdx)) {
                if (!isPayPalCurrencyConversion(cols.getOrNull(typeCol)?.lowercase().orEmpty())) continue
                if (cols.getOrNull(currencyCol)?.trim()?.uppercase() != "EUR") continue
                val key = payPalConversionKey(cols, payPalRelatedCodeCol, dateCol, payPalTimeCol) ?: continue
                payPalEuroConversions[key] = extractSignedCents(cols, amountCol, debitCol, creditCol, dotDecimal) ?: continue
            }
        }

        val categoryByName = categories.associateBy { it.name.lowercase() }
        val freizeitCategory = categories.firstOrNull { it.name.contains("freizeit", ignoreCase = true) }
        val zinsenCategory = categories.firstOrNull { it.name.equals("Zinsen", ignoreCase = true) }
            ?: categories.firstOrNull { it.name.contains("zins", ignoreCase = true) }
            ?: categories.firstOrNull { it.name.equals("Einkommen", ignoreCase = true) }
        val isPayPalImport = format == BankCsvFormat.PAYPAL || targetAccount.name.contains("paypal", ignoreCase = true)

        // Existing manual entries (without externalHash and not auto-generated fixed) eligible for reconciliation.
        // A hidden one would swallow the real booking: it stays hidden and the payment is counted nowhere.
        val manualCandidates = existingTransactions.filter {
            it.externalHash.isNullOrBlank() &&
                !it.isAutoGeneratedFixed &&
                !it.isHidden
        }
        val accountById = (allAccounts + targetAccount).associateBy { it.id }
        val primaryCashAccount = CashDepositMatcher.findCashAccount(allAccounts + targetAccount)
        val activeFixedItems = fixedItems.filter { it.isActive }
        val matchedManualIds = mutableSetOf<Long>()
        val existingTxByHash = existingTransactions
            .mapNotNull { tx -> tx.externalHash?.takeIf { it.isNotBlank() }?.let { it to tx } }
            .toMap()
        // Index already-imported bookings by (accountId, dateKey, amountCents) — including the original pre-offset
        // or pre-split bank amount — so duplicate detection runs in O(1) per CSV row even after splits/offsets.
        val existingImportedByBucket = mutableMapOf<Triple<Long, Int, Long>, MutableList<TransactionEntity>>()
        for (tx in existingTransactions) {
            if (tx.isAutoGeneratedFixed || tx.externalHash.isNullOrBlank()) continue
            existingImportedByBucket.getOrPut(Triple(tx.accountId, tx.dateKey, tx.amountCents)) { mutableListOf() }.add(tx)
            val origCents = CashDepositMatcher.originalBankAmountCents(tx)
            if (origCents != null && origCents != tx.amountCents) {
                existingImportedByBucket.getOrPut(Triple(tx.accountId, tx.dateKey, origCents)) { mutableListOf() }.add(tx)
            }
        }
        val consumedExistingTxIds = mutableSetOf<Long>()
        val liveCaptureCandidates = existingTransactions.filter {
            it.accountId == targetAccount.id && !it.isHidden && it.externalHash?.startsWith(LIVE_CAPTURE_HASH_PREFIX) == true
        }

        // Precompile merchant rule regexes once (sorted longest pattern first) so 800+ row CSVs parse in ms.
        val compiledRules = compileMerchantRules(rules)

        // Fallback to Wertstellung if Buchungstag is empty (e.g. pending Commerzbank bookings)
        val valueDateCol = headers.indexOfFirst { it.contains("wertstellung") || it.contains("valuta") }
        fun rowDate(cols: List<String>): Pair<String, Int>? =
            DateUtils.parseDateStringToYearMonthAndDay(cols[dateCol].ifBlank { cols.getOrNull(valueDateCol).orEmpty() }, slashMonthFirst)

        // Apply explicit Soll/Haben or direction sign column if present
        fun applySignColumn(cols: List<String>, cents: Long): Long {
            val sh = cols.getOrNull(signCol)?.trim()?.lowercase() ?: return cents
            return when {
                (sh == "s" || sh == "soll" || sh == "d" || sh == "-" || sh == "out" || sh == "outbound" || sh == "debit") && cents > 0L -> -cents
                (sh == "h" || sh == "haben" || sh == "c" || sh == "+" || sh == "in" || sh == "inbound" || sh == "credit") && cents < 0L -> -cents
                else -> cents
            }
        }

        fun rowTypePart(cols: List<String>): String = typeCol.takeIf { it >= 0 && it < cols.size }?.let { cols[it].trim() }.orEmpty()

        // Collect ALL descriptive text columns (excluding numeric/date/type/balance columns) in priority order
        fun rowDescriptiveValues(cols: List<String>): List<String> = orderedTextCols
            .mapNotNull { colIdx ->
                cols.getOrNull(colIdx)?.replace(whitespaceRegex, " ")?.trim()?.takeIf { it.isNotBlank() }
            }
            .distinct()

        // Live bookings that some row of the file names by shop. Without this the only candidate went to whichever
        // row with the same amount came first in the file: Netflix took the REWE push and REWE was imported twice.
        val liveIdsNamedInFile: Set<Long> = if (matchLiveCaptures && liveCaptureCandidates.isNotEmpty()) {
            buildSet {
                for (i in dataStartIdx until records.size) {
                    val cols = records[i]
                    if (cols.size <= dateCol) continue
                    val date = rowDate(cols) ?: continue
                    val signed = extractSignedCents(cols, amountCol, debitCol, creditCol, dotDecimal)?.let { applySignColumn(cols, it) } ?: continue
                    val rowDateKey = DateUtils.makeDateKey(date.first, date.second)
                    val texts = rowDescriptiveValues(cols)
                    val purpose = (texts + rowTypePart(cols)).filter { it.isNotBlank() }.joinToString(" · ")
                    liveCaptureCandidates
                        .filter {
                            isLiveCaptureWindowMatch(it, targetAccount.id, rowDateKey, abs(signed), signed) &&
                                liveCaptureTextScore(it, texts, purpose) > 0
                        }
                        .forEach { add(it.id) }
                }
            }
        } else {
            emptySet()
        }

        val seenHashesInFile = mutableSetOf<String>()
        // Counts identical (date + amount + merchant) bookings inside this file so that genuinely repeated
        // purchases (e.g. two coffees at the same shop on the same day) are NOT dropped as duplicates.
        val occurrencesByBasisInFile = mutableMapOf<String, Int>()
        val previews = mutableListOf<ImportPreviewItem>()
        var dupCount = 0
        var refundCount = 0
        var reconciledCount = 0
        var unreadableRows = 0
        var pendingRows = 0

        for (i in dataStartIdx until records.size) {
            val cols = records[i]
            if (cols.all { it.isBlank() }) continue
            if (cols.size <= dateCol) {
                // Footer lines ("Kontostand am …") have no amount either; only rows with some number count as unreadable
                if (cols.any { c -> c.any { it.isDigit() } }) unreadableRows++
                continue
            }

            // Skip PayPal pending/canceled/authorization/bank-funding rows to prevent duplicates. Holds ("Einbehaltung")
            // and their release cancel each other out: the hold is pending and skipped, so its release is no income either.
            if (format == BankCsvFormat.PAYPAL) {
                val statusText = statusCol.takeIf { it >= 0 && it < cols.size }?.let { cols[it].lowercase() }.orEmpty()
                if (statusText.contains("storniert") || statusText.contains("abgelehnt") || statusText.contains("ausstehend") || statusText.contains("autorisierung")) {
                    continue
                }
                val typText = typeCol.takeIf { it >= 0 && it < cols.size }?.let { cols[it].lowercase() }.orEmpty()
                if (typText.contains("autorisierung") || isPayPalCurrencyConversion(typText) ||
                    typText.contains("bankeinzug") || typText.contains("einbehaltung")
                ) {
                    continue
                }
            }

            // Pending rows ("vorgemerkt"): booked later with their own row, often with another date – importing them
            // now would count the payment twice. A blank booking day with a value date is how Commerzbank marks them.
            if (format != BankCsvFormat.PAYPAL && isPendingRow(cols, statusCol, typeCol, dateCol, valueDateCol)) {
                pendingRows++
                continue
            }

            val parsedDate = rowDate(cols)
            val parsedCents = extractSignedCents(cols, amountCol, debitCol, creditCol, dotDecimal)
            if (parsedDate == null || parsedCents == null) {
                unreadableRows++
                continue
            }
            var signedCents: Long = parsedCents
            if (signedCents == 0L) continue

            // A PayPal row in a foreign currency counts with the euro amount of its currency conversion. Without one
            // the money stays in a foreign-currency balance and nothing left the euro account.
            if (currencyCol >= 0) {
                val currency = cols.getOrNull(currencyCol)?.trim()?.uppercase().orEmpty()
                if (currency.isNotBlank() && currency != "EUR") {
                    val euroCents = listOfNotNull(
                        payPalConversionKey(cols, txCodeCol, dateCol, -1),
                        payPalConversionKey(cols, -1, dateCol, payPalTimeCol)
                    ).firstNotNullOfOrNull { payPalEuroConversions[it] } ?: continue
                    signedCents = if (signedCents < 0L) -abs(euroCents) else abs(euroCents)
                }
            }

            signedCents = applySignColumn(cols, signedCents)

            val rawTypePart = rowTypePart(cols)
            val txCode = txCodeCol.takeIf { it >= 0 && it < cols.size }?.let { cols[it].trim() }
                ?.takeUnless { it.equals("NOTPROVIDED", ignoreCase = true) }
                .orEmpty()

            val descriptiveValues = rowDescriptiveValues(cols)

            // Build human-readable raw CSV details for the preview inspector dialog
            val rawCsvDetails = buildRawCsvDetails(rawHeaders, cols)

            val descriptivePurpose = descriptiveValues.joinToString(" · ")
            val fullRawPurpose = (descriptiveValues + listOf(rawTypePart))
                .filter { it.isNotBlank() }
                .distinct()
                .joinToString(" · ")

            // Pick the best non-technical merchant text across all descriptive columns before falling back to typeCol
            val candidateMerchantTexts = descriptiveValues.filter { !MerchantNameExtractor.isGenericTechnicalLabel(it) }
            val bestMerchantSource = candidateMerchantTexts.firstOrNull().orEmpty()
            val secondaryMerchantSource = candidateMerchantTexts.drop(1).joinToString(" · ")

            val baseCandidate = if (bestMerchantSource.isNotBlank()) {
                MerchantNameExtractor.extractBaseName(
                    rawText = listOf(bestMerchantSource, secondaryMerchantSource).filter { it.isNotBlank() }.joinToString(" · "),
                    fallbackMerchant = bestMerchantSource
                )
            } else {
                ""
            }
            val extractedCandidate = if (baseCandidate.isBlank()) "" else MerchantNameRefiner.refine(baseCandidate, bestMerchantSource)
            val hasRealMerchantText = extractedCandidate.isNotBlank() &&
                !MerchantNameExtractor.isGenericTechnicalLabel(extractedCandidate)

            val effectiveAccountName = if (format == BankCsvFormat.TRADE_REPUBLIC &&
                !targetAccount.name.contains("trade republic", ignoreCase = true)
            ) {
                "${targetAccount.name} Trade Republic"
            } else {
                targetAccount.name
            }

            val isInterest = MerchantNameExtractor.isTradeRepublicInterest(
                sourceAccountName = effectiveAccountName,
                merchantOrCounterparty = extractedCandidate.ifBlank { rawTypePart },
                rawPurpose = fullRawPurpose,
                signedCents = signedCents
            )

            val dateKey = DateUtils.makeDateKey(parsedDate.first, parsedDate.second)
            val absCents = abs(signedCents)

            // Deterministic hash prevents double import (especially PayPal exports with overlapping dates!)
            val hashMerchantBasis = (if (isInterest) "zinsen" else baseCandidate.ifBlank { rawTypePart }).lowercase()
            val hashBasis = if (txCode.isNotBlank()) {
                "${format.name}_${targetAccount.id}_$txCode"
            } else {
                val baseBasis = "${targetAccount.id}_${dateKey}_${signedCents}_$hashMerchantBasis"
                // 1st occurrence keeps the legacy hash (stays compatible with already imported data),
                // every further identical row in the same file gets a stable occurrence suffix.
                val occurrence = (occurrencesByBasisInFile[baseBasis] ?: 0) + 1
                occurrencesByBasisInFile[baseBasis] = occurrence
                if (occurrence == 1) baseBasis else "${baseBasis}#$occurrence"
            }
            val hash = sha256Short(hashBasis)

            val preliminaryMerchant = if (isInterest) "Zinsen" else extractedCandidate

            // Check learned merchant rules using precompiled whole-word regexes (ignoring technical CSV type
            // tokens like `card_transaction` so a rule for "Action" never hijacks every card purchase!).
            // Rules learned before the name recognition was improved still contain the longer bank name.
            val matchedRuleByMerchant = findRuleInMerchant(compiledRules, preliminaryMerchant)
                ?: baseCandidate.takeIf { it.isNotBlank() && !isInterest }?.let { findRuleInMerchant(compiledRules, it) }
            val matchedRule = matchedRuleByMerchant ?: findRuleInPurpose(compiledRules, descriptivePurpose)

            // Refund detection: ONLY automatic for positive incoming bookings from Amazon or AliExpress.
            // All other positive incoming bookings stay INCOME so the user can choose refunds manually.
            var isRefund = false
            var refundCategoryId: Long? = null
            var refundLinkedTxId: Long? = null
            if (!isInterest && signedCents > 0L &&
                MerchantNameExtractor.isAutoRefundMerchant(preliminaryMerchant, fullRawPurpose)
            ) {
                isRefund = true
                val matchingExpense = if (hasRealMerchantText) {
                    existingTransactions
                        .filter { tx ->
                            tx.type == TransactionType.EXPENSE &&
                                !tx.isAutoGeneratedFixed &&
                                tx.merchantName.equals(preliminaryMerchant, ignoreCase = true) &&
                                tx.amountCents >= absCents &&
                                // A refund can only belong to a purchase made before it
                                tx.dateKey <= dateKey
                        }
                        .maxByOrNull { it.dateKey }
                } else null
                refundCategoryId = matchingExpense?.categoryId
                refundLinkedTxId = matchingExpense?.id
            }

            val isCommerzbank = format == BankCsvFormat.COMMERZBANK ||
                targetAccount.name.contains("commerz", ignoreCase = true)
            val isCashWithdrawal = !isInterest && !isRefund && signedCents < 0L &&
                !CashDepositMatcher.isCashAccount(targetAccount) &&
                isBankCashWithdrawal(
                    merchantName = preliminaryMerchant.ifBlank { rawTypePart },
                    rawPurpose = fullRawPurpose,
                    isCommerzbank = isCommerzbank,
                    signedCents = signedCents
                )

            val txType = when {
                isInterest -> TransactionType.INCOME
                isRefund -> TransactionType.REFUND
                isCashWithdrawal -> TransactionType.TRANSFER
                signedCents < 0L -> TransactionType.EXPENSE
                else -> TransactionType.INCOME
            }
            val previewTransferAccountId = if (isCashWithdrawal) {
                primaryCashAccount?.id?.takeIf { it != targetAccount.id } ?: CashDepositMatcher.AUTO_CREATE_CASH_ACCOUNT_ID
            } else null

            val isCashDeposit = isBankCashDeposit(
                merchantName = preliminaryMerchant.ifBlank { rawTypePart },
                rawPurpose = fullRawPurpose,
                isCommerzbank = isCommerzbank,
                txType = txType
            )
            val hasGenericMerchantName = !isInterest && !isCashDeposit && !isCashWithdrawal && !hasRealMerchantText && matchedRule == null
            val ruleOverride = matchedRule?.displayNameOverride?.trim().orEmpty()
            val canApplyRuleOverride = ruleOverride.isNotBlank() && (
                !hasRealMerchantText ||
                    matchedRuleByMerchant != null ||
                    ruleOverride.contains(preliminaryMerchant, ignoreCase = true) ||
                    preliminaryMerchant.contains(ruleOverride, ignoreCase = true)
                )
            val displayMerchant = when {
                isInterest -> "Zinsen"
                canApplyRuleOverride -> preliminaryMerchant.takeIf { it == MerchantNameRefiner.refine(ruleOverride) } ?: ruleOverride
                isCashWithdrawal -> "Geld abheben"
                hasRealMerchantText -> preliminaryMerchant
                isCashDeposit -> "Bargeldeinzahlung"
                else -> MerchantNameExtractor.friendlyLabelForTechnicalType(
                    rawType = rawTypePart.ifBlank { descriptiveValues.firstOrNull().orEmpty() },
                    isRefund = isRefund
                )
            }

            // Two-tier duplicate detection so re-importing overlapping or duplicate statements ALWAYS strips duplicates:
            // Tier 1: Exact hash match (including cross-format txCode hashes & duplicates within the same file)
            val txCodeVariantHashes = if (txCode.isNotBlank()) {
                BankCsvFormat.entries.map { fmt -> sha256Short("${fmt.name}_${targetAccount.id}_$txCode") }
            } else {
                emptyList()
            }
            val matchedHashKey = when {
                existingHashes.contains(hash) -> hash
                else -> txCodeVariantHashes.firstOrNull { existingHashes.contains(it) }
            }
            val isHashDuplicate = matchedHashKey != null || !seenHashesInFile.add(hash)
            if (matchedHashKey != null) {
                existingTxByHash[matchedHashKey]?.let { consumedExistingTxIds.add(it.id) }
            }

            // Tier 2a: a booking captured live from a push notification. The bank settles card payments one or more
            // days after the purchase and often names the shop differently, so the date window and the text check
            // are looser than for imported bookings (see findLiveCaptureMatch).
            val liveCaptureMatch = if (!isHashDuplicate && matchLiveCaptures) {
                findLiveCaptureMatch(
                    existingTransactions = liveCaptureCandidates,
                    consumedExistingIds = consumedExistingTxIds,
                    accountId = targetAccount.id,
                    dateKey = dateKey,
                    amountCents = absCents,
                    signedCents = signedCents,
                    candidateMerchants = listOf(displayMerchant, preliminaryMerchant, bestMerchantSource),
                    candidatePurpose = fullRawPurpose,
                    reservedForTextMatchIds = liveIdsNamedInFile
                )
            } else {
                null
            }
            if (liveCaptureMatch != null) {
                consumedExistingTxIds.add(liveCaptureMatch.id)
            }

            // Tier 2b: Content-based 1-to-1 match against already-imported bookings on the same account and day
            // (catches re-imports even if merchant names, booking types, or detected CSV format changed)
            val bucketCandidates = existingImportedByBucket[Triple(targetAccount.id, dateKey, absCents)].orEmpty()
            val matchedContentDuplicate = if (!isHashDuplicate && liveCaptureMatch == null && bucketCandidates.isNotEmpty()) {
                findMatchingExistingDuplicate(
                    existingTransactions = bucketCandidates,
                    consumedExistingIds = consumedExistingTxIds,
                    accountId = targetAccount.id,
                    dateKey = dateKey,
                    amountCents = absCents,
                    signedCents = signedCents,
                    candidateMerchant = displayMerchant,
                    candidatePreliminaryMerchant = preliminaryMerchant,
                    candidatePurpose = fullRawPurpose,
                    candidateType = txType,
                    isInterest = isInterest
                )
            } else {
                null
            }
            if (matchedContentDuplicate != null) {
                consumedExistingTxIds.add(matchedContentDuplicate.id)
            }
            val upgradesLiveTx = liveCaptureMatch
                ?: matchedContentDuplicate?.takeIf { it.externalHash?.startsWith(LIVE_CAPTURE_HASH_PREFIX) == true }

            val isDuplicate = isHashDuplicate || liveCaptureMatch != null || matchedContentDuplicate != null
            if (isDuplicate) dupCount++
            if (isRefund && !isDuplicate) refundCount++

            // Automatic Fixposten matching (both fixed incomes & fixed expenses) via rule or title/provider
            val matchedFixedItem = if (!isInterest && (txType == TransactionType.EXPENSE || txType == TransactionType.INCOME)) {
                findBestFixedItemMatch(
                    txType = txType,
                    merchantName = displayMerchant,
                    rawPurpose = fullRawPurpose,
                    amountCents = absCents,
                    matchedRule = matchedRule,
                    activeFixedItems = activeFixedItems
                )
            } else null

            val replacedAutoFixedTx = if (!isDuplicate && matchedFixedItem != null) {
                findMatchingAutoFixedPlaceholder(
                    existingTransactions = existingTransactions,
                    fixedItemId = matchedFixedItem.id,
                    yearMonth = parsedDate.first,
                    txType = txType
                )
            } else null

            // Automatic reconciliation against previously entered manual (rounded) bookings,
            // manually logged cash deposits, manual Bargeld->Konto transfers, and manual ATM withdrawals.
            val manualMatch = if (!isDuplicate && (!hasGenericMerchantName || isCashDeposit || isCashWithdrawal)) {
                findBestManualReconciliationMatch(
                    candidates = manualCandidates,
                    alreadyMatchedIds = matchedManualIds,
                    merchantName = displayMerchant,
                    rawPurpose = fullRawPurpose,
                    amountCents = absCents,
                    txType = txType,
                    dateKey = dateKey,
                    accountId = targetAccount.id,
                    accountById = accountById,
                    isCashDeposit = isCashDeposit,
                    isCashWithdrawal = isCashWithdrawal
                )
            } else null

            if (manualMatch != null) {
                matchedManualIds.add(manualMatch.id)
                reconciledCount++
            }

            val resolvedCategoryId = if (txType == TransactionType.TRANSFER) {
                null
            } else {
                when {
                    isInterest -> zinsenCategory?.id
                    manualMatch?.categoryId != null -> manualMatch.categoryId
                    refundCategoryId != null -> refundCategoryId
                    matchedRule != null && matchedRule.categoryId > 0L -> matchedRule.categoryId
                    matchedFixedItem?.categoryId != null -> matchedFixedItem.categoryId
                    else -> {
                        val guessed = MerchantNameExtractor.guessCategoryName(displayMerchant, fullRawPurpose)
                        guessed?.let { categoryByName[it.lowercase()]?.id }
                    }
                }
            }

            previews.add(
                ImportPreviewItem(
                    id = "${i}_$hash",
                    merchantName = displayMerchant,
                    rawPurpose = fullRawPurpose,
                    amountCents = absCents,
                    type = txType,
                    yearMonth = parsedDate.first,
                    dayOfMonth = parsedDate.second,
                    dateKey = dateKey,
                    accountId = targetAccount.id,
                    categoryId = resolvedCategoryId,
                    externalHash = hash,
                    isDuplicate = isDuplicate,
                    isRefundDetected = isRefund,
                    needsCategoryReview = txType != TransactionType.TRANSFER && resolvedCategoryId == null,
                    reconcileTargetTxId = manualMatch?.id,
                    reconcilePreviousAmountCents = manualMatch?.let { CashDepositMatcher.originalBankAmountCents(it) ?: it.amountCents },
                    reconcilePreviousMerchant = manualMatch?.merchantName,
                    rawCsvDetails = rawCsvDetails,
                    hasGenericMerchantName = hasGenericMerchantName,
                    linkedRefundTxId = refundLinkedTxId,
                    linkedFixedItemId = matchedFixedItem?.id,
                    linkedFixedItemTitle = matchedFixedItem?.title,
                    replacesAutoFixedTxId = replacedAutoFixedTx?.id,
                    transferAccountId = previewTransferAccountId,
                    upgradesLiveTxId = upgradesLiveTx?.id,
                    duplicateOfTxId = matchedContentDuplicate?.id
                        ?: liveCaptureMatch?.id
                        ?: matchedHashKey?.let { existingTxByHash[it]?.id }
                )
            )
        }

        // PayPal rule: money a person sent repeatedly (>= PAYPAL_REPEAT_SENDER_MIN times, existing + current file) is
        // suggested as "Freizeit & Sport" – only a suggestion, the row stays marked for review
        val finalPreviews = if (isPayPalImport && freizeitCategory != null) {
            // Placeholders like "Buchung (ohne Händler)" are no sender
            val existingPayPalSenderCounts = existingTransactions
                .filter {
                    it.accountId == targetAccount.id && it.type == TransactionType.INCOME &&
                        !MerchantNameExtractor.isGenericTechnicalLabel(it.merchantName)
                }
                .groupingBy { it.merchantName.trim().lowercase() }
                .eachCount()

            val filePayPalSenderCounts = previews
                .filter { !it.isDuplicate && it.type == TransactionType.INCOME && !it.hasGenericMerchantName }
                .groupingBy { it.merchantName.trim().lowercase() }
                .eachCount()

            previews.map { item ->
                val senderKey = item.merchantName.trim().lowercase()
                val totalFromSender = (existingPayPalSenderCounts[senderKey] ?: 0) + (filePayPalSenderCounts[senderKey] ?: 0)
                // Only a fallback: a category from a rule or a reconciled manual booking is the user's choice
                if (item.type == TransactionType.INCOME &&
                    item.categoryId == null &&
                    !item.hasGenericMerchantName &&
                    !item.isRefundDetected &&
                    item.linkedFixedItemId == null &&
                    senderKey.isNotBlank() &&
                    totalFromSender >= PAYPAL_REPEAT_SENDER_MIN
                ) {
                    item.copy(
                        categoryId = freizeitCategory.id,
                        needsCategoryReview = true
                    )
                } else {
                    item
                }
            }
        } else {
            previews
        }

        if (finalPreviews.isEmpty()) {
            return CsvParseResult(
                detectedFormat = format,
                items = emptyList(),
                skippedDuplicatesCount = dupCount,
                refundsCount = refundCount,
                reconciledManualCount = reconciledCount,
                errorMessage = when {
                    pendingRows > 0 && unreadableRows == 0 && dupCount == 0 ->
                        "Die Datei enthält nur vorgemerkte Umsätze ($pendingRows). Sie werden übernommen, sobald die Bank sie gebucht hat."
                    else -> "Keine Buchungszeilen in der Datei erkannt. Prüfe, ob die CSV-Datei Umsätze mit Datum und Betrag enthält."
                },
                unreadableRowsCount = unreadableRows,
                pendingRowsCount = pendingRows
            )
        }

        return CsvParseResult(
            detectedFormat = format,
            items = finalPreviews,
            skippedDuplicatesCount = dupCount,
            refundsCount = refundCount,
            reconciledManualCount = reconciledCount,
            statementBalance = if (hasExplicitHeader) findStatementBalance(records, dataStartIdx, headers, dateCol, slashMonthFirst) else null,
            unreadableRowsCount = unreadableRows,
            pendingRowsCount = pendingRows
        )
    }

    /** A pending bank row: status "vorgemerkt"/"pending", or no booking day but a value date. */
    internal fun isPendingRow(cols: List<String>, statusCol: Int, typeCol: Int, dateCol: Int, valueDateCol: Int): Boolean {
        val status = cols.getOrNull(statusCol)?.lowercase().orEmpty()
        val type = cols.getOrNull(typeCol)?.lowercase().orEmpty()
        val pendingWords = listOf("vorgemerkt", "vormerkung", "pending", "pdng", "nicht gebucht")
        if (pendingWords.any { status.contains(it) || type.contains(it) }) return true
        return valueDateCol >= 0 && valueDateCol != dateCol &&
            cols.getOrNull(dateCol).isNullOrBlank() && !cols.getOrNull(valueDateCol).isNullOrBlank()
    }

    private fun findCurrencyColumn(headers: List<String>): Int =
        headers.indexOfFirst { it == "währung" || it == "currency" || it == "waehrung" }

    private fun isPayPalCurrencyConversion(typeText: String): Boolean =
        typeText.contains("währungsumrechnung") || typeText.contains("currency conversion")

    /** Links the rows of one PayPal currency conversion: by transaction code, else by date and time. */
    private fun payPalConversionKey(cols: List<String>, codeCol: Int, dateCol: Int, timeCol: Int): String? {
        cols.getOrNull(codeCol)?.trim()?.takeIf { it.isNotBlank() }?.let { return "code:$it" }
        val date = cols.getOrNull(dateCol)?.trim().orEmpty()
        val time = cols.getOrNull(timeCol)?.trim().orEmpty()
        return if (date.isNotBlank() && time.isNotBlank()) "time:$date|$time" else null
    }

    private fun isBalanceHeader(h: String): Boolean =
        h.contains("saldo") || h.contains("kontostand") || h.contains("guthaben") || h == "balance" || h.contains("balance")

    /**
     * Balance after the latest row of the statement, from a "Saldo"/"Kontostand"/"Guthaben"/"Balance" column.
     * The file may be sorted either way; rows of the latest day are taken in the file's own order.
     * With a currency column only euro rows count (PayPal keeps one balance per currency).
     */
    internal fun findStatementBalance(
        records: List<List<String>>,
        dataStartIdx: Int,
        headers: List<String>,
        dateCol: Int,
        slashMonthFirst: Boolean = false
    ): StatementBalance? {
        val balanceCol = headers.indexOfFirst { isBalanceHeader(it) }
        if (balanceCol < 0 || dateCol < 0) return null
        val currencyCol = findCurrencyColumn(headers)
        val rows = (dataStartIdx until records.size).mapNotNull { idx ->
            val cols = records[idx]
            if (currencyCol >= 0 && cols.getOrNull(currencyCol)?.trim()?.uppercase()?.let { it.isNotBlank() && it != "EUR" } == true) {
                return@mapNotNull null
            }
            val date = cols.getOrNull(dateCol)?.let { DateUtils.parseDateStringToYearMonthAndDay(it, slashMonthFirst) } ?: return@mapNotNull null
            val cents = cols.getOrNull(balanceCol)?.takeIf { it.isNotBlank() }?.let { CurrencyUtils.parseEuroInputToCents(it) }
                ?: return@mapNotNull null
            Triple(idx, DateUtils.makeDateKey(date.first, date.second), cents)
        }
        if (rows.isEmpty()) return null
        val ascending = rows.first().second <= rows.last().second
        val latestDay = rows.maxOf { it.second }
        val ofLatestDay = rows.filter { it.second == latestDay }
        val latest = if (ascending) ofLatestDay.last() else ofLatestDay.first()
        return StatementBalance(cents = latest.third, dateKey = latest.second)
    }

    internal fun isBankCashDeposit(
        merchantName: String,
        rawPurpose: String,
        isCommerzbank: Boolean,
        txType: String
    ): Boolean {
        if (txType != TransactionType.INCOME) return false
        val combined = "$merchantName $rawPurpose".lowercase()
        if (combined.contains("bargeldeinzahlung") ||
            combined.contains("bareinzahlung") ||
            combined.contains("bar-einzahlung") ||
            combined.contains("bar einzahlung") ||
            combined.contains("einzahlung bargeld") ||
            combined.contains("einzahlung bar") ||
            combined.contains("bargeld einzahlung") ||
            combined.contains("einzahlungsautomat") ||
            combined.contains("ga-einzahlung") ||
            combined.contains("ga einzahlung") ||
            combined.contains("cash deposit") ||
            combined.contains("cash_deposit") ||
            (combined.contains("geldautomat") && combined.contains("einzahl"))
        ) {
            return true
        }
        if (isCommerzbank && combined.contains("einzahlung")) {
            val isNonCashTransfer = combined.contains("überweisung") ||
                combined.contains("ueberweisung") ||
                combined.contains("sepa") ||
                combined.contains("gutschrift") ||
                combined.contains("echtzeit") ||
                combined.contains("paypal") ||
                combined.contains("trade republic") ||
                combined.contains("dauerauftrag") ||
                combined.contains("lastschrift")
            if (!isNonCashTransfer) return true
        }
        return false
    }

    internal fun isBankCashWithdrawal(
        merchantName: String,
        rawPurpose: String,
        isCommerzbank: Boolean,
        signedCents: Long
    ): Boolean {
        if (signedCents >= 0L) return false
        val combined = "$merchantName $rawPurpose".lowercase()
        val isNonAtm = combined.contains("überweisung") ||
            combined.contains("ueberweisung") ||
            combined.contains("sepa") ||
            combined.contains("lastschrift") ||
            combined.contains("dauerauftrag") ||
            combined.contains("paypal") ||
            combined.contains("trade republic") ||
            combined.contains("sparplan") ||
            combined.contains("einzahlung")
        if (isNonAtm) return false
        // Supermarket/retail purchases (where cash may only be a partial amount) stay normal expenses unless split
        if (MerchantNameExtractor.guessCategoryName(merchantName, rawPurpose) != null) return false

        if (combined.contains("bargeldauszahlung") ||
            combined.contains("barauszahlung") ||
            combined.contains("bar-auszahlung") ||
            combined.contains("bar auszahlung") ||
            combined.contains("auszahlung bargeld") ||
            combined.contains("auszahlung bar") ||
            combined.contains("bargeldabhebung") ||
            combined.contains("barabhebung") ||
            combined.contains("bar-abhebung") ||
            combined.contains("bar abhebung") ||
            combined.contains("bargeld am geldautomaten") ||
            combined.contains("auszahlung gaa") ||
            combined.contains("ga-auszahlung") ||
            combined.contains("ga auszahlung") ||
            combined.contains("gaa-auszahlung") ||
            combined.contains("cash withdrawal") ||
            combined.contains("cash_withdrawal") ||
            combined.contains("atm withdrawal") ||
            combined.contains("atm_withdrawal") ||
            (combined.contains("geldautomat") && !combined.contains("einzahl"))
        ) {
            return true
        }
        if (isCommerzbank && Regex("\\bga\\s*nr\\.?\\s*\\d+").containsMatchIn(combined)) {
            return true
        }
        return false
    }

    internal fun isManualCashDepositCandidate(tx: TransactionEntity): Boolean {
        val isOffsetCounterpart = tx.type == TransactionType.TRANSFER &&
            tx.transferAccountId == null &&
            tx.rawPurpose.contains(CashDepositMatcher.CASH_OFFSET_MARKER, ignoreCase = true)
        if (tx.type != TransactionType.INCOME && !isOffsetCounterpart) return false
        if (CashDepositMatcher.hasManualCashDepositMarker(tx)) return true
        val mLower = tx.merchantName.trim().lowercase()
        val combined = "${tx.merchantName} ${tx.rawPurpose}".lowercase()
        return mLower == "bar" ||
            mLower == "cash" ||
            combined.contains("bargeldeinzahlung") ||
            combined.contains("bareinzahlung") ||
            combined.contains("bar-einzahlung") ||
            combined.contains("bar einzahlung") ||
            combined.contains("bargeld") ||
            combined.contains("bar eingezahlt") ||
            combined.contains("eingezahlt") ||
            combined.contains("einzahlung") ||
            combined.contains("cash deposit") ||
            combined.contains("cash_deposit")
    }

    /**
     * Matches an imported bank transaction to an earlier manual (often rounded whole-euro) booking
     * so users can skip typing cents and let CSV import automatically clean up the exact bank amount.
     * Also reconciles incoming bank cash deposits ("Bargeldeinzahlung") with manual deposits or manual
     * Bargeld -> Konto transfers, and outgoing ATM withdrawals with manual Konto -> Bargeld transfers.
     */
    private fun findBestManualReconciliationMatch(
        candidates: List<TransactionEntity>,
        alreadyMatchedIds: Set<Long>,
        merchantName: String,
        rawPurpose: String,
        amountCents: Long,
        txType: String,
        dateKey: Int,
        accountId: Long,
        accountById: Map<Long, AccountEntity> = emptyMap(),
        isCashDeposit: Boolean = false,
        isCashWithdrawal: Boolean = false
    ): TransactionEntity? {
        val mLower = merchantName.trim().lowercase()
        val purposeLower = rawPurpose.lowercase()
        val mTokens = mLower.split(Regex("[^a-zäöüß0-9]+")).filter { it.length >= 3 }.toSet()

        fun isDirectCashDepositTransfer(cand: TransactionEntity): Boolean =
            isCashDeposit &&
                cand.type == TransactionType.TRANSFER &&
                cand.transferAccountId == accountId &&
                accountById[cand.accountId]?.let(CashDepositMatcher::isCashAccount) == true

        fun isManualCashWithdrawalTransfer(cand: TransactionEntity): Boolean =
            isCashWithdrawal &&
                cand.type == TransactionType.TRANSFER &&
                cand.accountId == accountId &&
                (cand.transferAccountId == CashDepositMatcher.AUTO_CREATE_CASH_ACCOUNT_ID ||
                    cand.transferAccountId?.let { accountById[it]?.let(CashDepositMatcher::isCashAccount) } == true)

        return candidates
            .asSequence()
            .filter { cand ->
                // A purchase recorded on a cash account was paid in cash: it never shows up on a bank statement
                // (only cash deposits/withdrawals pair with it below)
                val onOtherCashAccount = cand.accountId != accountId &&
                    accountById[cand.accountId]?.let(CashDepositMatcher::isCashAccount) == true &&
                    !isDirectCashDepositTransfer(cand) && !isManualCashWithdrawalTransfer(cand) &&
                    !(isCashDeposit && isManualCashDepositCandidate(cand))
                !onOtherCashAccount &&
                cand.id !in alreadyMatchedIds && (
                    cand.type == txType ||
                        (isCashDeposit && cand.type == TransactionType.TRANSFER && cand.transferAccountId == null && isManualCashDepositCandidate(cand)) ||
                        isDirectCashDepositTransfer(cand) ||
                        isManualCashWithdrawalTransfer(cand)
                    )
            }
            .mapNotNull { cand ->
                val daysDiff = abs(DateUtils.daysBetweenDateKeys(cand.dateKey, dateKey))
                val effectiveCandAmount = CashDepositMatcher.originalBankAmountCents(cand) ?: cand.amountCents
                val amountDiff = abs(effectiveCandAmount - amountCents)
                val directCashDeposit = isDirectCashDepositTransfer(cand)
                val manualCashWithdrawal = isManualCashWithdrawalTransfer(cand)
                val isCashPair = (isCashDeposit && (isManualCashDepositCandidate(cand) || directCashDeposit)) ||
                    manualCashWithdrawal
                val maxDays = if (isCashPair && amountDiff == 0L) 30 else 7
                if (daysDiff > maxDays) return@mapNotNull null

                val cLower = cand.merchantName.trim().lowercase()
                val cTokens = cLower.split(Regex("[^a-zäöüß0-9]+")).filter { it.length >= 3 }.toSet()
                val merchantExact = cLower == mLower
                val merchantOverlap = merchantExact ||
                    isCashPair ||
                    (cLower.length >= 3 && (mLower.contains(cLower) || purposeLower.contains(cLower))) ||
                    (mLower.length >= 3 && cLower.contains(mLower)) ||
                    (mTokens.isNotEmpty() && cTokens.any { it in mTokens })

                val isValidMatch = when {
                    isCashPair && amountDiff == 0L -> true
                    isCashPair && amountDiff <= 500L -> true
                    merchantOverlap && amountDiff <= 500L -> true // Up to ±5,00 € rounding tolerance for same merchant
                    cand.accountId == accountId && daysDiff <= 2 && amountDiff <= 150L -> true // Same account & date ±1,50 € rounding
                    else -> false
                }
                if (!isValidMatch) return@mapNotNull null

                // Lower score = better match (prefer same account, exact merchant/cash match, closest date, exact amount)
                val accountPenalty = if (cand.accountId == accountId || directCashDeposit) 0 else 1000
                val matchScore = when {
                    merchantExact -> 0
                    isCashPair -> 100
                    merchantOverlap -> 500
                    else -> 2000
                }
                val score = accountPenalty + matchScore + daysDiff * 100 + amountDiff.toInt()
                cand to score
            }
            .minByOrNull { it.second }
            ?.first
    }

    fun findMatchingAutoFixedPlaceholder(
        existingTransactions: List<TransactionEntity>,
        fixedItemId: Long?,
        yearMonth: String,
        txType: String
    ): TransactionEntity? {
        if (fixedItemId == null) return null
        return existingTransactions.firstOrNull { tx ->
            tx.isAutoGeneratedFixed &&
                tx.fixedItemId == fixedItemId &&
                tx.yearMonth == yearMonth &&
                tx.type == txType
        }
    }

    /**
     * Whether [amountCents] can be a payment of [fixed]. Prices change and repairs cost more than planned, but a
     * 200 EUR transfer to the person who shares a 1.43 EUR subscription isn't that subscription.
     */
    fun isPlausibleFixedAmount(fixed: FixedItemEntity, amountCents: Long): Boolean =
        listOf(fixed.amountCents, fixed.monthlyEquivalentCents()).any { planned ->
            planned > 0L && amountCents <= planned * MAX_FIXED_AMOUNT_FACTOR && amountCents * MAX_FIXED_AMOUNT_FACTOR >= planned
        }

    private const val MAX_FIXED_AMOUNT_FACTOR = 3L

    /**
     * Already stored bookings that belong to a newly created Fixposten. Without the link they would be counted as
     * variable spending on top of the fixed costs, and importing them again is skipped as duplicate. Deliberately strict:
     * name AND a similar amount must match, with one booking per month (non-monthly: only the latest payment).
     */
    fun findBookingsForNewFixedItem(
        fixed: FixedItemEntity,
        transactions: List<TransactionEntity>
    ): List<TransactionEntity> {
        val txType = if (fixed.type == FixedItemType.INCOME) TransactionType.INCOME else TransactionType.EXPENSE
        val names = listOf(fixed.title, fixed.providerName).map { it.trim() }.filter { it.length >= 4 }
        fun matchesName(tx: TransactionEntity): Boolean {
            val merchant = tx.merchantName.trim()
            return names.any { name ->
                containsWholeWordPattern(merchant, name) ||
                    containsWholeWordPattern(tx.rawPurpose, name) ||
                    (merchant.length >= 5 && containsWholeWordPattern(name, merchant))
            }
        }
        val matches = transactions.filter { tx ->
            tx.type == txType && !tx.isHidden && !tx.isAutoGeneratedFixed && tx.fixedItemId == null &&
                tx.allocationMode == ExpenseAllocationMode.SINGLE_MONTH &&
                FinanceCalculator.isFixedItemActiveInMonth(fixed, tx.yearMonth) &&
                abs(tx.amountCents - fixed.amountCents) * 4 <= fixed.amountCents &&
                matchesName(tx)
        }
        if (fixed.interval != BillingInterval.MONTHLY) return listOfNotNull(matches.maxByOrNull { it.dateKey })
        return matches.groupBy { it.yearMonth }.values
            .map { sameMonth -> sameMonth.minBy { abs(it.amountCents - fixed.amountCents) } }
    }

    private fun findBestFixedItemMatch(
        txType: String,
        merchantName: String,
        rawPurpose: String,
        amountCents: Long,
        matchedRule: MerchantRuleEntity?,
        activeFixedItems: List<FixedItemEntity>
    ): FixedItemEntity? {
        val targetFixedType = when (txType) {
            TransactionType.INCOME -> FixedItemType.INCOME
            TransactionType.EXPENSE -> FixedItemType.EXPENSE
            else -> return null
        }
        val compatible = activeFixedItems.filter {
            it.type == targetFixedType && isPlausibleFixedAmount(it, amountCents)
        }
        if (compatible.isEmpty()) return null

        // 1. Explicit learned merchant rule link has highest priority
        val ruleFixedId = matchedRule?.linkedFixedItemId
        if (ruleFixedId != null) {
            compatible.firstOrNull { it.id == ruleFixedId }?.let { return it }
        }

        // 2. Smart match against Fixposten title or providerName
        val mLower = merchantName.trim().lowercase()
        val pLower = rawPurpose.lowercase()
        val combined = "$mLower $pLower"
        if (mLower.length < 2 && pLower.length < 3) return null

        return compatible
            .mapNotNull { fixed ->
                val candidates = listOf(fixed.title, fixed.providerName)
                    .map { it.trim().lowercase() }
                    .filter { it.length >= 3 }
                var bestScore = Int.MAX_VALUE
                for (needle in candidates) {
                    when {
                        mLower == needle -> bestScore = minOf(bestScore, 0)
                        mLower.length >= 3 && (mLower.contains(needle) || needle.contains(mLower)) ->
                            bestScore = minOf(bestScore, 10)
                        combined.contains(needle) ->
                            bestScore = minOf(bestScore, 20)
                    }
                }
                if (bestScore < Int.MAX_VALUE) fixed to bestScore else null
            }
            .minByOrNull { it.second }
            ?.first
    }

    fun toTransactionEntity(
        item: ImportPreviewItem,
        categories: List<CategoryEntity> = emptyList(),
        fixedItems: List<FixedItemEntity> = emptyList()
    ): TransactionEntity {
        val cat = item.categoryId?.let { id -> categories.firstOrNull { it.id == id } }
        val resolvedFixedId = if (item.type == TransactionType.EXPENSE || item.type == TransactionType.INCOME) {
            item.linkedFixedItemId
        } else null
        val matchedFixed = resolvedFixedId?.let { id -> fixedItems.firstOrNull { it.id == id } }

        val (allocMode, spreadCount) = if (item.type == TransactionType.EXPENSE && matchedFixed != null) {
            when (matchedFixed.interval) {
                BillingInterval.ANNUAL -> ExpenseAllocationMode.ANNUAL_SPREAD to 12
                BillingInterval.SEMI_ANNUAL -> ExpenseAllocationMode.CUSTOM_RANGE to 6
                BillingInterval.QUARTERLY -> ExpenseAllocationMode.CUSTOM_RANGE to 3
                else -> ExpenseAllocationMode.SINGLE_MONTH to 1
            }
        } else {
            ExpenseAllocationMode.SINGLE_MONTH to 1
        }

        val resolvedIncomeScope = if (
            item.type == TransactionType.INCOME &&
            resolvedFixedId == null &&
            cat != null &&
            cat.isIncome &&
            cat.budgetPeriod == BudgetPeriod.ANNUAL
        ) {
            IncomeAllocationScope.ANNUAL
        } else {
            IncomeAllocationScope.MONTHLY
        }
        val resolvedRefundTarget = if (
            item.type == TransactionType.REFUND &&
            !item.refundTargetYearMonth.isNullOrBlank() &&
            item.refundTargetYearMonth != item.yearMonth
        ) {
            item.refundTargetYearMonth
        } else null

        return TransactionEntity(
            merchantName = item.merchantName,
            rawPurpose = item.rawPurpose,
            amountCents = item.amountCents,
            type = item.type,
            yearMonth = item.yearMonth,
            dayOfMonth = item.dayOfMonth,
            dateKey = item.dateKey,
            accountId = item.accountId,
            categoryId = if (item.type == TransactionType.TRANSFER) null else item.categoryId,
            fixedItemId = resolvedFixedId,
            allocationMode = allocMode,
            spreadStartYearMonth = item.yearMonth,
            spreadMonthsCount = spreadCount,
            incomeAllocationScope = resolvedIncomeScope,
            externalHash = item.externalHash,
            linkedRefundTxId = if (item.type == TransactionType.REFUND) item.linkedRefundTxId else null,
            refundTargetYearMonth = resolvedRefundTarget,
            isCategoryManual = if (item.type == TransactionType.TRANSFER) false else item.isCategoryManual,
            transferAccountId = if (item.type == TransactionType.TRANSFER) item.transferAccountId else null,
            isTransferReviewed = item.type == TransactionType.TRANSFER
        )
    }

    /**
     * Resolves the updated [TransactionEntity] when applying a [MerchantRuleEntity] to an existing
     * booking. Bookings whose category was manually assigned by the user ([TransactionEntity.isCategoryManual])
     * ALWAYS keep their manually chosen category and income scope even when the merchant rule changes.
     */
    fun applyMerchantRuleToTransaction(
        tx: TransactionEntity,
        rule: MerchantRuleEntity,
        catMap: Map<Long, CategoryEntity>,
        fixedMap: Map<Long, FixedItemEntity>
    ): TransactionEntity {
        val newType = tx.type
        val ruleFixed = rule.linkedFixedItemId?.let { fixedMap[it] }
        val fixedCompatible = ruleFixed != null &&
            (tx.fixedItemId == ruleFixed.id || isPlausibleFixedAmount(ruleFixed, tx.amountCents)) && (
            (newType == TransactionType.EXPENSE && ruleFixed.type == FixedItemType.EXPENSE) ||
                (newType == TransactionType.INCOME && ruleFixed.type == FixedItemType.INCOME)
            )
        val newFixedId = if (fixedCompatible) ruleFixed.id else tx.fixedItemId

        val keepManualCategory = tx.isCategoryManual && tx.categoryId != null
        val newCategoryId = when {
            keepManualCategory -> tx.categoryId
            // A transfer between own accounts has no category, the import leaves it out as well
            newType == TransactionType.TRANSFER -> tx.categoryId
            rule.categoryId > 0L -> rule.categoryId
            fixedCompatible && tx.categoryId == null && ruleFixed.categoryId != null -> ruleFixed.categoryId
            else -> tx.categoryId
        }
        // Rename only under the same condition as the import (canApplyRuleOverride): a rule "Miete" found only in the
        // purpose must not turn "Hausverwaltung Müller" into "Miete".
        val override = rule.displayNameOverride.trim()
        val canRename = override.isNotBlank() && (
            containsWholeWordPattern(tx.merchantName, rule.pattern) ||
                MerchantNameExtractor.isGenericTechnicalLabel(tx.merchantName) ||
                override.contains(tx.merchantName.trim(), ignoreCase = true) ||
                tx.merchantName.contains(override, ignoreCase = true)
            )
        val newDisplayName = if (canRename) override else tx.merchantName
        val targetCat = newCategoryId?.let { catMap[it] }
        val newIncomeScope = when {
            keepManualCategory && newFixedId == tx.fixedItemId -> tx.incomeAllocationScope
            newType == TransactionType.INCOME && newFixedId == null && targetCat?.isIncome == true -> {
                if (targetCat.budgetPeriod == BudgetPeriod.ANNUAL) IncomeAllocationScope.ANNUAL else IncomeAllocationScope.MONTHLY
            }
            newType == TransactionType.INCOME && newFixedId != null -> IncomeAllocationScope.MONTHLY
            else -> tx.incomeAllocationScope
        }
        val (newAllocMode, newSpreadCount) = if (newType == TransactionType.EXPENSE && fixedCompatible && tx.fixedItemId != newFixedId) {
            when (ruleFixed.interval) {
                BillingInterval.ANNUAL -> ExpenseAllocationMode.ANNUAL_SPREAD to 12
                BillingInterval.SEMI_ANNUAL -> ExpenseAllocationMode.CUSTOM_RANGE to 6
                BillingInterval.QUARTERLY -> ExpenseAllocationMode.CUSTOM_RANGE to 3
                else -> ExpenseAllocationMode.SINGLE_MONTH to 1
            }
        } else {
            tx.allocationMode to tx.spreadMonthsCount
        }

        return tx.copy(
            merchantName = newDisplayName,
            type = newType,
            categoryId = newCategoryId,
            fixedItemId = newFixedId,
            allocationMode = newAllocMode,
            spreadMonthsCount = newSpreadCount,
            incomeAllocationScope = newIncomeScope
        )
    }

    /**
     * Applies a chosen category to the clicked CSV preview item AND immediately to all other
     * non-duplicate, non-internal-transfer bookings of the same normalized merchant in the preview
     * (skipping bulk propagation for generic placeholder rows without a real merchant name).
     * Returns the updated list alongside the number of affected bookings.
     */
    fun applyCategoryToMerchant(
        items: List<ImportPreviewItem>,
        clickedItemId: String,
        categoryId: Long?
    ): Pair<List<ImportPreviewItem>, Int> {
        val clicked = items.firstOrNull { it.id == clickedItemId } ?: return items to 0
        val merchantKey = clicked.merchantName.trim().lowercase()
        val allowBulkByMerchant = !clicked.hasGenericMerchantName &&
            merchantKey.isNotEmpty() &&
            !MerchantNameExtractor.isGenericTechnicalLabel(clicked.merchantName)
        var affected = 0
        val updated = items.map { item ->
            val isSameMerchant = allowBulkByMerchant &&
                !item.isDuplicate &&
                item.type != TransactionType.TRANSFER &&
                !item.hasGenericMerchantName &&
                item.merchantName.trim().lowercase() == merchantKey
            if ((item.id == clickedItemId && item.type != TransactionType.TRANSFER) || isSameMerchant) {
                affected++
                item.copy(
                    categoryId = categoryId,
                    needsCategoryReview = categoryId == null
                )
            } else {
                item
            }
        }
        return updated to affected
    }

    /**
     * Updates merchant name, booking type, category, refund linking/target month, fixed-item link, and transfer target
     * for a CSV preview item (and optionally all other non-duplicate items sharing the original merchant).
     * Returns the updated item list alongside the number of affected items.
     */
    fun updatePreviewItemDetails(
        items: List<ImportPreviewItem>,
        itemId: String,
        newMerchantName: String,
        newType: String,
        newCategoryId: Long?,
        applyToSameGroup: Boolean = false,
        linkedRefundTxId: Long? = null,
        linkedRefundPreviewItemId: String? = null,
        refundTargetYearMonth: String? = null,
        linkedFixedItemId: Long? = null,
        fixedItems: List<FixedItemEntity> = emptyList(),
        existingTransactions: List<TransactionEntity> = emptyList(),
        transferAccountId: Long? = null
    ): Pair<List<ImportPreviewItem>, Int> {
        val target = items.firstOrNull { it.id == itemId } ?: return items to 0
        val cleanedMerchant = newMerchantName.trim().ifBlank { target.merchantName }
        val originalKey = target.merchantName.trim().lowercase()
        val isGenericNow = MerchantNameExtractor.isGenericTechnicalLabel(cleanedMerchant)
        val isRefund = newType == TransactionType.REFUND
        val isTransfer = newType == TransactionType.TRANSFER
        val finalCatId = if (isTransfer) null else newCategoryId

        val compatibleFixedType = when (newType) {
            TransactionType.INCOME -> FixedItemType.INCOME
            TransactionType.EXPENSE -> FixedItemType.EXPENSE
            else -> null
        }
        val resolvedFixed = if (compatibleFixedType != null && linkedFixedItemId != null) {
            fixedItems.firstOrNull { it.id == linkedFixedItemId && it.type == compatibleFixedType }
        } else null
        val finalFixedId = if (compatibleFixedType != null) (resolvedFixed?.id ?: linkedFixedItemId) else null
        val finalFixedTitle = if (finalFixedId != null) {
            resolvedFixed?.title ?: fixedItems.firstOrNull { it.id == finalFixedId }?.title ?: target.linkedFixedItemTitle
        } else null

        var affected = 0
        val updated = items.map { item ->
            val matchesGroup = applyToSameGroup &&
                !item.isDuplicate &&
                originalKey.isNotEmpty() &&
                item.merchantName.trim().lowercase() == originalKey
            if (item.id == itemId || matchesGroup) {
                affected++
                val isTargetItem = item.id == itemId
                val normalizedRefundTarget = if (isRefund && !refundTargetYearMonth.isNullOrBlank() && refundTargetYearMonth != item.yearMonth) {
                    refundTargetYearMonth
                } else null
                val replacedAuto = if (finalFixedId != null && !item.isDuplicate) {
                    findMatchingAutoFixedPlaceholder(
                        existingTransactions = existingTransactions,
                        fixedItemId = finalFixedId,
                        yearMonth = item.yearMonth,
                        txType = newType
                    )?.id
                } else null

                val isManualSingleRow = !isTransfer && !applyToSameGroup && finalCatId != null &&
                    (finalCatId != target.categoryId || target.isCategoryManual)
                val resolvedTransferTarget = if (isTransfer) {
                    (transferAccountId ?: item.transferAccountId)?.takeIf { it != item.accountId }
                } else null
                item.copy(
                    merchantName = cleanedMerchant,
                    type = newType,
                    categoryId = finalCatId,
                    isRefundDetected = isRefund,
                    needsCategoryReview = !isTransfer && finalCatId == null,
                    hasGenericMerchantName = isGenericNow,
                    linkedRefundTxId = if (isRefund && isTargetItem) linkedRefundTxId else if (isRefund) item.linkedRefundTxId else null,
                    linkedRefundPreviewItemId = if (isRefund && isTargetItem) linkedRefundPreviewItemId else if (isRefund) item.linkedRefundPreviewItemId else null,
                    refundTargetYearMonth = if (isRefund && isTargetItem) normalizedRefundTarget else if (isRefund) item.refundTargetYearMonth else null,
                    linkedFixedItemId = finalFixedId,
                    linkedFixedItemTitle = finalFixedTitle,
                    replacesAutoFixedTxId = replacedAuto,
                    isCategoryManual = if (applyToSameGroup) false else isManualSingleRow,
                    transferAccountId = resolvedTransferTarget
                )
            } else {
                item
            }
        }
        return updated to affected
    }

    private val technicalPurposeTokensRegex = Regex(
        "(?i)(?<![\\p{L}\\p{N}])(" +
            "card[\\s_]+(transaction|payment|purchase|refund|payout)|" +
            "transfer[\\s_]+(instant[\\s_]+)?(inbound|outbound)|" +
            "sepa[\\s_]+(instant[\\s_]+)?(inbound|outbound)|" +
            "interest[\\s_]+(payout|payment|credit)|" +
            "instant[\\s_]+transfer|incoming[\\s_]+transfer|outgoing[\\s_]+transfer|" +
            "bank[\\s_]+transfer|wallet[\\s_]+top[\\s_]+up|" +
            "kartentransaktion|kartenzahlung|transaction" +
            ")(?![\\p{L}\\p{N}])"
    )

    internal fun containsWholeWordPattern(text: String, pattern: String): Boolean {
        val p = pattern.trim()
        if (p.length < 2 || text.isBlank()) return false
        val regex = Regex(
            "(?<![\\p{L}\\p{N}])${Regex.escape(p)}(?![\\p{L}\\p{N}])",
            RegexOption.IGNORE_CASE
        )
        return regex.containsMatchIn(text)
    }

    /** Shorter patterns are never applied (see [compileMerchantRules]), so the rule dialog must not save them. */
    fun isValidRulePattern(pattern: String): Boolean = pattern.trim().length >= 2

    /**
     * Display name of a rule saved in the rule dialog. Editing keeps a display name that differs from the pattern
     * (learned at import or by the AI, e.g. pattern "spotify ab" shown as "Spotify") as long as it still belongs to the
     * pattern; otherwise "Regeln anwenden" renamed every booking to the raw pattern.
     */
    fun ruleDisplayNameOnSave(existing: MerchantRuleEntity?, pattern: String): String {
        val trimmed = pattern.trim()
        val previous = existing?.displayNameOverride?.trim().orEmpty()
        if (existing == null || previous.isBlank() || previous == existing.pattern.trim()) return trimmed
        val stillRelated = trimmed.equals(existing.pattern.trim(), ignoreCase = true) ||
            previous.contains(trimmed, ignoreCase = true) ||
            trimmed.contains(previous, ignoreCase = true)
        return if (stillRelated) previous else trimmed
    }

    /** Rules with precompiled whole-word regexes, the most specific (longest) pattern first. */
    fun compileMerchantRules(rules: List<MerchantRuleEntity>): List<Pair<MerchantRuleEntity, Regex>> = rules
        .filter { isValidRulePattern(it.pattern) }
        .sortedByDescending { it.pattern.trim().length }
        .map { rule ->
            rule to Regex(
                "(?<![\\p{L}\\p{N}])${Regex.escape(rule.pattern.trim())}(?![\\p{L}\\p{N}])",
                RegexOption.IGNORE_CASE
            )
        }

    private fun findRuleInMerchant(
        compiledRules: List<Pair<MerchantRuleEntity, Regex>>,
        merchantName: String
    ): MerchantRuleEntity? =
        compiledRules.firstOrNull { (_, regex) -> regex.containsMatchIn(merchantName) }?.first

    private fun findRuleInPurpose(
        compiledRules: List<Pair<MerchantRuleEntity, Regex>>,
        rawPurpose: String
    ): MerchantRuleEntity? {
        val sanitizedPurpose = rawPurpose.replace(technicalPurposeTokensRegex, " ")
        return compiledRules.firstOrNull { (_, regex) -> regex.containsMatchIn(sanitizedPurpose) }?.first
    }

    /**
     * The rule that applies to a booking, with the same priority everywhere (import, "Regeln anwenden", AI suggestion):
     * a match in the merchant name beats one in the purpose, a longer pattern beats a shorter one. Taking the first rule
     * in alphabetical order turned e.g. "Max Beispiel" into "Beispiel" and "Vinted" into "Mangopay".
     */
    fun findMerchantRule(
        merchantName: String,
        rawPurpose: String,
        compiledRules: List<Pair<MerchantRuleEntity, Regex>>
    ): MerchantRuleEntity? =
        findRuleInMerchant(compiledRules, merchantName) ?: findRuleInPurpose(compiledRules, rawPurpose)

    fun matchesMerchantRule(
        merchantName: String,
        rawPurpose: String,
        rule: MerchantRuleEntity
    ): Boolean {
        val p = rule.pattern.trim()
        if (p.length < 2) return false
        if (containsWholeWordPattern(merchantName, p)) return true
        val sanitizedPurpose = rawPurpose.replace(technicalPurposeTokensRegex, " ")
        return containsWholeWordPattern(sanitizedPurpose, p)
    }

    private fun extractSignedCents(
        cols: List<String>,
        amountCol: Int,
        debitCol: Int,
        creditCol: Int,
        decimalPoint: Boolean = false
    ): Long? {
        if (amountCol >= 0 && amountCol < cols.size) {
            val v = CurrencyUtils.parseEuroInputToCents(cols[amountCol], decimalPoint)
            if (v != null && v != 0L) return v
        }
        val debit = debitCol.takeIf { it >= 0 && it < cols.size }?.let { CurrencyUtils.parseEuroInputToCents(cols[it], decimalPoint) }
        if (debit != null && debit != 0L) return -abs(debit)
        val credit = creditCol.takeIf { it >= 0 && it < cols.size }?.let { CurrencyUtils.parseEuroInputToCents(cols[it], decimalPoint) }
        if (credit != null && credit != 0L) return abs(credit)
        return null
    }

    private fun normalizeHeader(raw: String): String {
        return raw.trim()
            .replace("\"", "")
            .replace("\uFEFF", "")
            .replace(Regex("\\s+"), " ")
            .lowercase()
    }

    private fun isDateHeader(h: String): Boolean {
        return h == "buchungstag" ||
            h.contains("buchungstag") ||
            h.contains("buchungsdatum") ||
            h == "datum" ||
            h.contains("datum") ||
            h == "date" ||
            h.contains("date") ||
            h == "timestamp" ||
            h.contains("wertstellung") ||
            h == "valuta" ||
            h == "zeitpunkt"
    }

    private fun isAmountHeader(h: String): Boolean {
        if (h.contains("wertstellung") || h.contains("saldo") || h.contains("balance")) return false
        return h == "betrag" ||
            h.contains("betrag") ||
            h == "brutto" ||
            h == "netto" ||
            h == "umsatz" ||
            h.contains("umsatz in") ||
            h.contains("amount") ||
            h == "wert" ||
            h == "value" ||
            h == "total" ||
            h == "gesamt"
    }

    private fun isDebitHeader(h: String): Boolean {
        if (h.contains("saldo") || h.contains("balance")) return false
        return h == "soll" ||
            h.contains("sollbetrag") ||
            h == "ausgabe" ||
            h == "ausgaben" ||
            h == "ausgang" ||
            h.contains("zahlungsausgang") ||
            h.contains("money out") ||
            h == "out" ||
            h == "debit" ||
            h == "belastung" ||
            h == "abgang"
    }

    private fun isCreditHeader(h: String): Boolean {
        if (h.contains("saldo") || h.contains("balance")) return false
        return h == "haben" ||
            h.contains("habenbetrag") ||
            h == "einnahme" ||
            h == "einnahmen" ||
            h == "eingang" ||
            h.contains("zahlungseingang") ||
            h.contains("money in") ||
            h == "in" ||
            h == "credit" ||
            h == "gutschrift" ||
            h == "zugang"
    }

    private fun findDateColumn(headers: List<String>): Int {
        return headers.indexOfFirst { it.contains("buchungstag") || it.contains("buchungsdatum") }
            .takeIf { it >= 0 }
            ?: headers.indexOfFirst { it == "datum" || it == "date" || it == "timestamp" }
                .takeIf { it >= 0 }
            ?: headers.indexOfFirst { isDateHeader(it) }
    }

    private fun findAmountColumn(headers: List<String>): Int {
        return headers.indexOfFirst { it == "betrag" || it.startsWith("betrag") || it == "amount" || it == "value" }
            .takeIf { it >= 0 }
            // PayPal: "Netto" is what reached or left the balance, "Brutto" still includes the fee
            ?: headers.indexOfFirst { it == "netto" }
                .takeIf { it >= 0 }
            ?: headers.indexOfFirst { it == "brutto" || it == "umsatz" || it.contains("betrag") || it.contains("amount") }
                .takeIf { it >= 0 }
            ?: headers.indexOfFirst { isAmountHeader(it) }
    }

    private fun findTypeColumn(headers: List<String>): Int {
        return headers.indexOfFirst {
            it == "typ" ||
                it == "type" ||
                it == "event_type" ||
                it == "eventtype" ||
                it == "transaction_type" ||
                it == "transaction type" ||
                it.contains("umsatzart") ||
                it.contains("vorgang") ||
                it == "art"
        }
    }

    private fun findNameColumn(headers: List<String>): Int {
        return headers.indexOfFirst {
            it == "name" ||
                it == "merchant" ||
                it == "counterparty" ||
                it == "counterparty_name" ||
                it == "gegenpartei" ||
                it == "title" ||
                it == "titel" ||
                it == "payee" ||
                it == "partner" ||
                it.contains("empfänger") ||
                it.contains("empfaenger") ||
                (it.contains("auftraggeber") && !it.contains("konto") && !it.contains("iban")) ||
                it.contains("begünstigter") ||
                it.contains("zahlungspflichtiger") ||
                it.contains("händler") ||
                it.contains("beneficiary") ||
                it.contains("recipient") ||
                it.contains("sender")
        }
    }

    private fun findPurposeColumn(headers: List<String>): Int {
        return headers.indexOfFirst {
            it.contains("buchungstext") ||
                it.contains("verwendungszweck") ||
                it.contains("beschreibung") ||
                it.contains("description") ||
                it == "subtitle" ||
                it == "untertitel" ||
                it == "note" ||
                it == "notes" ||
                it == "memo" ||
                it == "details" ||
                it.contains("artikel") ||
                it.contains("titel") ||
                it.contains("title") ||
                it.contains("notiz") ||
                it == "subject" ||
                it == "text"
        }
    }

    private fun isMetadataOrNumericHeader(h: String): Boolean {
        return h.contains("saldo") ||
            h.contains("balance") ||
            h.contains("währung") ||
            h.contains("waehrung") ||
            h == "currency" ||
            h == "isin" ||
            h == "wkn" ||
            h == "shares" ||
            h == "stück" ||
            h == "stueck" ||
            h == "fees" ||
            h == "gebühren" ||
            h == "gebuehren" ||
            h == "taxes" ||
            h == "steuern" ||
            h == "iban" ||
            h == "bic" ||
            h.contains("kontonummer") ||
            h.contains("konto") && !h.contains("inhaber") ||
            h == "id" ||
            h == "uuid"
    }

    private fun findOrderedDescriptiveTextColumns(
        headers: List<String>,
        excludedCols: Set<Int>,
        nameCol: Int,
        purposeCol: Int
    ): List<Int> {
        val result = mutableListOf<Int>()
        fun addIfValid(idx: Int) {
            if (idx >= 0 && idx !in excludedCols && idx !in result) result.add(idx)
        }

        // Priority 1: explicit name / merchant / counterparty / title column
        addIfValid(nameCol)
        headers.forEachIndexed { idx, h ->
            if (idx !in excludedCols && !isMetadataOrNumericHeader(h) && (
                    h == "name" || h == "merchant" || h == "counterparty" || h == "counterparty_name" ||
                        (h.contains("counterparty") && !h.contains("iban")) ||
                        h == "gegenpartei" || h == "title" || h == "titel" || h == "payee" ||
                        h.contains("empfänger") || h.contains("empfaenger") || h.contains("händler")
                    )
            ) {
                addIfValid(idx)
            }
        }
        // Priority 2: subtitle / description / purpose / note / memo / payment_reference
        headers.forEachIndexed { idx, h ->
            if (idx !in excludedCols && !isMetadataOrNumericHeader(h) && (
                    h == "subtitle" || h == "untertitel" || h.contains("description") ||
                        h.contains("beschreibung") || h.contains("buchungstext") ||
                        h.contains("verwendungszweck") || h == "payment_reference" ||
                        h == "note" || h == "notes" || h.contains("notiz") ||
                        h == "memo" || h == "details" || h == "subject"
                    )
            ) {
                addIfValid(idx)
            }
        }
        addIfValid(purposeCol)
        return result
    }

    private fun buildRawCsvDetails(rawHeaders: List<String>, cols: List<String>): String {
        val parts = mutableListOf<String>()
        cols.forEachIndexed { idx, rawVal ->
            val cleaned = rawVal.replace(whitespaceRegex, " ").trim()
            if (cleaned.isNotEmpty()) {
                val label = rawHeaders.getOrNull(idx)?.takeIf { it.isNotBlank() } ?: "Spalte ${idx + 1}"
                parts.add("$label: $cleaned")
            }
        }
        return parts.joinToString("\n")
    }

    private fun looksLikeAmountCell(raw: String): Boolean {
        val t = raw.trim().replace("\"", "")
        if (t.isEmpty() || DateUtils.parseDateStringToYearMonthAndDay(t) != null) return false
        if (!t.contains(",") && !t.contains(".")) return false
        return CurrencyUtils.parseEuroInputToCents(t) != null
    }

    private fun detectDelimiter(content: String): Char {
        val sampleLines = content.lines().filter { it.isNotBlank() }.take(12)
        var semiScore = 0
        var commaScore = 0
        var tabScore = 0
        for (line in sampleLines) {
            semiScore += countOutsideQuotes(line, ';')
            commaScore += countOutsideQuotes(line, ',')
            tabScore += countOutsideQuotes(line, '\t')
        }
        return when {
            semiScore >= commaScore && semiScore >= tabScore && semiScore > 0 -> ';'
            tabScore > commaScore && tabScore > 0 -> '\t'
            else -> ','
        }
    }

    private fun countOutsideQuotes(line: String, ch: Char): Int {
        var inQuotes = false
        // A quote opens a quoted field only at the start of a field (RFC 4180), see parseCsvRecords
        var atFieldStart = true
        var count = 0
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                inQuotes -> if (c == '"') {
                    if (i + 1 < line.length && line[i + 1] == '"') i++ else inQuotes = false
                }
                c == '"' && atFieldStart -> {
                    inQuotes = true
                    atFieldStart = false
                }
                c == ';' || c == ',' || c == '\t' -> {
                    if (c == ch) count++
                    atFieldStart = true
                }
                !c.isWhitespace() -> atFieldStart = false
            }
            i++
        }
        return count
    }

    /**
     * Full RFC-4180 CSV record parser supporting quoted fields containing line breaks,
     * escaped quotes (""), and CRLF/LF line endings (required for real Commerzbank exports!).
     */
    private fun parseCsvRecords(content: String, delimiter: Char): List<List<String>> {
        val records = mutableListOf<List<String>>()
        val currentRow = mutableListOf<String>()
        val cell = StringBuilder()
        var inQuotes = false
        var i = 0
        val len = content.length

        while (i < len) {
            val c = content[i]
            when {
                inQuotes -> {
                    if (c == '"') {
                        if (i + 1 < len && content[i + 1] == '"') {
                            cell.append('"')
                            i++
                        } else {
                            inQuotes = false
                        }
                    } else {
                        cell.append(c)
                    }
                }
                // Only a quote at the start of a field opens a quoted field (RFC 4180). A single quote inside a name
                // like `Gasthof "Hirsch` used to swallow every delimiter and line break up to the next quote.
                c == '"' && cell.isBlank() -> {
                    cell.clear()
                    inQuotes = true
                }
                c == delimiter -> {
                    currentRow.add(cell.toString().trim())
                    cell.clear()
                }
                c == '\r' -> {
                    if (i + 1 < len && content[i + 1] == '\n') i++
                    currentRow.add(cell.toString().trim())
                    cell.clear()
                    records.add(currentRow.toList())
                    currentRow.clear()
                }
                c == '\n' -> {
                    currentRow.add(cell.toString().trim())
                    cell.clear()
                    records.add(currentRow.toList())
                    currentRow.clear()
                }
                else -> cell.append(c)
            }
            i++
        }
        if (cell.isNotEmpty() || currentRow.isNotEmpty()) {
            currentRow.add(cell.toString().trim())
            records.add(currentRow.toList())
        }
        return records
    }

    private fun detectFormat(headers: List<String>, rawContent: String, accountName: String): BankCsvFormat {
        val joined = headers.joinToString("|")
        val contentLower = rawContent.take(2000).lowercase()
        return when {
            // 1. Explicit CSV headers take priority over body content or account name
            joined.contains("transaktionscode") || joined.contains("brutto") ->
                BankCsvFormat.PAYPAL
            joined.contains("buchungstag") || joined.contains("buchungstext") || joined.contains("umsatzart") ->
                BankCsvFormat.COMMERZBANK
            (joined.contains("wertstellung") && joined.contains("isin")) ||
                (joined.contains("zahlungseingang") && joined.contains("zahlungsausgang")) ||
                (joined.contains("account_type") && joined.contains("transaction_id")) ||
                (joined.contains("counterparty_iban") && joined.contains("mcc_code")) ||
                contentLower.contains("card_transaction") ||
                contentLower.contains("customer_inbound") ||
                contentLower.contains("customer_outbound") ||
                contentLower.contains("interest_payment") ||
                contentLower.contains("transfer_instant_inbound") ||
                contentLower.contains("interest_payout") ||
                contentLower.contains("saveback") ->
                BankCsvFormat.TRADE_REPUBLIC
            // 2. Selected target account name
            accountName.contains("paypal", true) ->
                BankCsvFormat.PAYPAL
            accountName.contains("trade republic", true) ->
                BankCsvFormat.TRADE_REPUBLIC
            accountName.contains("commerzbank", true) ->
                BankCsvFormat.COMMERZBANK
            // 3. Last resort: bank brand mentioned in file content
            contentLower.contains("trade republic") ->
                BankCsvFormat.TRADE_REPUBLIC
            contentLower.contains("commerzbank") ->
                BankCsvFormat.COMMERZBANK
            else -> BankCsvFormat.GENERIC
        }
    }

    private val whitespaceRegex = Regex("\\s+")
    private val duplicateCleanupRegex = Regex("[^a-z0-9äöüß]+")

    private fun sha256Short(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return bytes.take(10).joinToString("") { "%02x".format(it) }
    }

    private fun normalizeDuplicateText(text: String): String =
        text.lowercase().replace(duplicateCleanupRegex, " ").trim()

    /** The receiving side of a transfer is an incoming booking for the bank. */
    private fun duplicateTypeOf(tx: TransactionEntity): String =
        if (tx.isTransferCounterpart) TransactionType.INCOME else tx.type

    private fun isDirectionCompatibleForDuplicate(
        existingType: String,
        candidateType: String,
        signedCents: Long? = null
    ): Boolean {
        if (signedCents != null) {
            return if (signedCents < 0L) {
                existingType == TransactionType.EXPENSE || existingType == TransactionType.TRANSFER
            } else {
                existingType == TransactionType.INCOME || existingType == TransactionType.REFUND
            }
        }
        val positiveTypes = setOf(TransactionType.INCOME, TransactionType.REFUND)
        val negativeTypes = setOf(TransactionType.EXPENSE, TransactionType.TRANSFER)
        return existingType == candidateType ||
            (existingType in negativeTypes && candidateType in negativeTypes) ||
            (existingType in positiveTypes && candidateType in positiveTypes)
    }

    internal fun isSameBookingContent(
        existingMerchant: String,
        existingPurpose: String,
        candidateMerchant: String,
        candidatePurpose: String,
        isInterest: Boolean = false
    ): Boolean {
        if (isInterest && MerchantNameExtractor.isInterestText("$existingMerchant $existingPurpose")) {
            return true
        }
        val existingCash = isBankCashDeposit(existingMerchant, existingPurpose, isCommerzbank = false, txType = TransactionType.INCOME)
        val candCash = isBankCashDeposit(candidateMerchant, candidatePurpose, isCommerzbank = false, txType = TransactionType.INCOME)
        if (existingCash && candCash) {
            return true
        }
        val existingAtm = isBankCashWithdrawal(existingMerchant, existingPurpose, isCommerzbank = true, signedCents = -100L) ||
            existingMerchant.equals("Geld abheben", ignoreCase = true) ||
            existingMerchant.equals("Bargeldauszahlung", ignoreCase = true)
        val candAtm = isBankCashWithdrawal(candidateMerchant, candidatePurpose, isCommerzbank = true, signedCents = -100L) ||
            candidateMerchant.equals("Geld abheben", ignoreCase = true) ||
            candidateMerchant.equals("Bargeldauszahlung", ignoreCase = true)
        if (existingAtm && candAtm) {
            return true
        }

        val normExPurpose = normalizeDuplicateText(existingPurpose)
        val normCandPurpose = normalizeDuplicateText(candidatePurpose)
        if (normExPurpose.length >= 6 && normCandPurpose.length >= 6) {
            if (normExPurpose == normCandPurpose ||
                (normExPurpose.length >= 12 && normCandPurpose.contains(normExPurpose)) ||
                (normCandPurpose.length >= 12 && normExPurpose.contains(normCandPurpose))
            ) {
                return true
            }
        }

        val normExMerchant = normalizeDuplicateText(existingMerchant)
        val normCandMerchant = normalizeDuplicateText(candidateMerchant)
        if (normExMerchant.isNotBlank() && normCandMerchant.isNotBlank()) {
            if (normExMerchant == normCandMerchant) return true
            if (normExMerchant.length >= 4 && normCandMerchant.length >= 4 &&
                (normExMerchant.contains(normCandMerchant) || normCandMerchant.contains(normExMerchant))
            ) {
                return true
            }
        }

        return false
    }

    /** Days between a card purchase (push notification) and its booking in the bank's export. */
    private const val TYPICAL_SETTLEMENT_DAYS = 1

    /** Hash prefix of bookings captured live from Trade Republic push notifications. */
    const val LIVE_CAPTURE_HASH_PREFIX = "tr_notif_"

    private val liveTokenSplitRegex = Regex("[^a-z0-9äöüß*]+")
    private val liveStopTokens = setOf(
        "der", "die", "das", "und", "bei", "von", "für", "mit", "eur", "the", "and",
        "card", "transaction", "card_transaction", "kartenzahlung", "karte", "zahlung", "ausgegeben", "bezahlt",
        "gmbh", "sagt", "danke", "filiale", "online", "pay", "paypal", "sumup", "zettle"
    )

    /** Distinctive words of a shop text; "DHL*DCNQ37" also yields "dhl", the part before the star. */
    internal fun shopTokens(text: String): Set<String> {
        val tokens = mutableSetOf<String>()
        for (raw in text.lowercase().split(liveTokenSplitRegex)) {
            for (token in listOf(raw.replace("*", ""), raw.substringBefore('*'))) {
                if (token.length >= 3 && token !in liveStopTokens && token.any { it.isLetter() } &&
                    token.count { it.isDigit() } <= token.length / 2
                ) {
                    tokens.add(token)
                }
            }
        }
        return tokens
    }

    /**
     * Finds the push-notification booking confirmed by a bank row: same account, same amount and direction,
     * bank date between one day before and four days after the push (card payments settle later).
     * Among several candidates the one with matching shop words wins, then the closest date. Without any matching
     * word the row is only matched when exactly one live booking is waiting – push texts often name the shop differently.
     */
    fun findLiveCaptureMatch(
        existingTransactions: List<TransactionEntity>,
        consumedExistingIds: Set<Long>,
        accountId: Long,
        dateKey: Int,
        amountCents: Long,
        signedCents: Long,
        candidateMerchants: List<String>,
        candidatePurpose: String,
        /** Live bookings another row of the file names by shop: never handed out to a row without any common word. */
        reservedForTextMatchIds: Set<Long> = emptySet()
    ): TransactionEntity? {
        val candidates = existingTransactions.filter { tx ->
            tx.id !in consumedExistingIds && isLiveCaptureWindowMatch(tx, accountId, dateKey, amountCents, signedCents)
        }
        if (candidates.isEmpty()) return null
        val scored = candidates.map { it to liveCaptureTextScore(it, candidateMerchants, candidatePurpose) }
        // Card payments usually settle the day after the purchase: that offset wins over the same day
        val best = scored
            .filter { it.second > 0 }
            .sortedWith(
                compareByDescending<Pair<TransactionEntity, Int>> { it.second }
                    .thenBy { abs(DateUtils.daysBetweenDateKeys(it.first.dateKey, dateKey) - TYPICAL_SETTLEMENT_DAYS) }
                    .thenBy { DateUtils.daysBetweenDateKeys(it.first.dateKey, dateKey) }
                    .thenBy { it.first.id }
            )
            .firstOrNull()
            ?.first
        return best ?: candidates.filter { it.id !in reservedForTextMatchIds }.singleOrNull()
    }

    /** Whether a bank row could confirm [live] at all: same account, amount, direction and date window. */
    private fun isLiveCaptureWindowMatch(live: TransactionEntity, accountId: Long, dateKey: Int, amountCents: Long, signedCents: Long): Boolean =
        live.accountId == accountId &&
            !live.isHidden &&
            live.externalHash?.startsWith(LIVE_CAPTURE_HASH_PREFIX) == true &&
            (live.amountCents == amountCents || CashDepositMatcher.originalBankAmountCents(live) == amountCents) &&
            DateUtils.daysBetweenDateKeys(live.dateKey, dateKey) in -1..4 &&
            isDirectionCompatibleForDuplicate(duplicateTypeOf(live), "", signedCents)

    /** 2 = same shop text, 1 = a distinctive shop word in common, 0 = nothing in common. */
    internal fun liveCaptureTextScore(live: TransactionEntity, candidateMerchants: List<String>, candidatePurpose: String): Int {
        val textMatch = candidateMerchants.filter { it.isNotBlank() }.distinct().any { merchant ->
            isSameBookingContent(live.merchantName, live.rawPurpose, merchant, candidatePurpose)
        }
        if (textMatch) return 2
        val candidateTokens = (candidateMerchants + candidatePurpose).flatMap { shopTokens(it) }.toSet()
        return if (shopTokens("${live.merchantName} ${live.rawPurpose}").any { it in candidateTokens }) 1 else 0
    }

    /** The live booking after the bank confirmed it: date of purchase stays, hash and bank text are added. */
    fun upgradedLiveCapture(live: TransactionEntity, bankRow: ImportPreviewItem): TransactionEntity =
        upgradedLiveCapture(
            live = live,
            bankHash = bankRow.externalHash,
            bankMerchant = bankRow.merchantName.takeIf { !bankRow.hasGenericMerchantName }.orEmpty(),
            bankPurpose = bankRow.rawPurpose,
            bankCategoryId = bankRow.categoryId
        )

    private fun upgradedLiveCapture(
        live: TransactionEntity,
        bankHash: String,
        bankMerchant: String,
        bankPurpose: String,
        bankCategoryId: Long?
    ): TransactionEntity {
        val liveNameIsGeneric = MerchantNameExtractor.isGenericTechnicalLabel(live.merchantName) ||
            live.merchantName.startsWith("Kartenzahlung", ignoreCase = true) ||
            live.merchantName.startsWith("Buchung (ohne", ignoreCase = true)
        return live.copy(
            merchantName = if (liveNameIsGeneric && bankMerchant.isNotBlank()) bankMerchant else live.merchantName,
            rawPurpose = (live.rawPurpose.split(" · ") + bankPurpose.split(" · "))
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .distinct()
                .joinToString(" · "),
            externalHash = bankHash.ifBlank { live.externalHash },
            categoryId = live.categoryId ?: bankCategoryId
        )
    }

    /** A live booking and the bank row stored twice for it, plus the single booking that replaces both. */
    data class LiveCaptureMerge(val live: TransactionEntity, val bankRow: TransactionEntity, val merged: TransactionEntity)

    private fun signedCentsOf(tx: TransactionEntity): Long = when {
        tx.type == TransactionType.EXPENSE -> -tx.amountCents
        tx.type == TransactionType.TRANSFER && tx.transferAccountId != null -> -tx.amountCents
        else -> tx.amountCents
    }

    /**
     * Bank rows that were stored although they confirm an earlier push-notification booking (before the import
     * recognised them). The pair becomes one booking with the date of purchase. Rows another booking or a split
     * refers to are left alone. Without a common shop word the pair must be the only possible one in both directions.
     */
    fun findStoredLiveCaptureDuplicates(
        transactions: List<TransactionEntity>,
        referencedIds: Set<Long> = emptySet()
    ): List<LiveCaptureMerge> {
        // Live transfers between own accounts have their own reconciliation (OwnTransferMatcher)
        val live = transactions.filter {
            !it.isHidden && it.type != TransactionType.TRANSFER && it.externalHash?.startsWith(LIVE_CAPTURE_HASH_PREFIX) == true
        }
        if (live.isEmpty()) return emptyList()
        val bankRows = transactions
            .filter { tx ->
                !tx.isHidden && !tx.isAutoGeneratedFixed && tx.id !in referencedIds &&
                    !tx.externalHash.isNullOrBlank() && !tx.externalHash.startsWith(LIVE_CAPTURE_HASH_PREFIX) &&
                    tx.accountId in live.map { it.accountId }.toSet()
            }
            .sortedWith(compareBy<TransactionEntity> { it.dateKey }.thenBy { it.id })
        fun pairable(liveTx: TransactionEntity, bank: TransactionEntity): Boolean =
            liveTx.accountId == bank.accountId &&
                liveTx.createdAt < bank.createdAt &&
                liveTx.amountCents == bank.amountCents &&
                DateUtils.daysBetweenDateKeys(liveTx.dateKey, bank.dateKey) in -1..4 &&
                isDirectionCompatibleForDuplicate(duplicateTypeOf(liveTx), "", signedCentsOf(bank))
        val consumed = mutableSetOf<Long>()
        val result = mutableListOf<LiveCaptureMerge>()
        for (bank in bankRows) {
            val candidates = live.filter { it.id !in consumed && pairable(it, bank) }
            if (candidates.isEmpty()) continue
            val match = findLiveCaptureMatch(
                existingTransactions = candidates,
                consumedExistingIds = consumed,
                accountId = bank.accountId,
                dateKey = bank.dateKey,
                amountCents = bank.amountCents,
                signedCents = signedCentsOf(bank),
                candidateMerchants = listOf(bank.merchantName),
                candidatePurpose = bank.rawPurpose
            ) ?: continue
            if (liveCaptureTextScore(match, listOf(bank.merchantName), bank.rawPurpose) == 0 &&
                bankRows.count { other -> pairable(match, other) } != 1
            ) {
                continue
            }
            consumed.add(match.id)
            val merged = upgradedLiveCapture(
                live = match,
                bankHash = bank.externalHash.orEmpty(),
                bankMerchant = bank.merchantName.takeIf { !it.startsWith("Buchung (ohne", ignoreCase = true) }.orEmpty(),
                bankPurpose = bank.rawPurpose,
                bankCategoryId = bank.categoryId
            ).copy(
                fixedItemId = match.fixedItemId ?: bank.fixedItemId,
                isCategoryManual = match.isCategoryManual || bank.isCategoryManual
            )
            result.add(LiveCaptureMerge(match, bank, merged))
        }
        return result
    }

    /**
     * Finds an unconsumed already-imported transaction in [existingTransactions]
     * that represents the exact same booking on [accountId] on [dateKey] for [amountCents].
     * Ensures 1-to-1 matching via [consumedExistingIds] so genuinely repeated same-day purchases
     * (e.g. 2 identical coffees in one statement) are not falsely collapsed.
     */
    fun findMatchingExistingDuplicate(
        existingTransactions: List<TransactionEntity>,
        consumedExistingIds: Set<Long>,
        accountId: Long,
        dateKey: Int,
        amountCents: Long,
        signedCents: Long? = null,
        candidateMerchant: String,
        candidatePreliminaryMerchant: String = candidateMerchant,
        candidatePurpose: String,
        candidateType: String,
        isInterest: Boolean = false
    ): TransactionEntity? {
        return existingTransactions.firstOrNull { tx ->
            // Same window as findLiveCaptureMatch: the bank books a live-captured purchase from one day before to
            // four days after the push, never earlier (a row from days before is another purchase)
            val dateMatches = tx.dateKey == dateKey || (
                tx.externalHash?.startsWith(LIVE_CAPTURE_HASH_PREFIX) == true &&
                    DateUtils.daysBetweenDateKeys(tx.dateKey, dateKey) in -1..4
                )
            tx.id !in consumedExistingIds &&
                !tx.isAutoGeneratedFixed &&
                tx.accountId == accountId &&
                dateMatches &&
                (tx.amountCents == amountCents || CashDepositMatcher.originalBankAmountCents(tx) == amountCents) &&
                !tx.externalHash.isNullOrBlank() &&
                isDirectionCompatibleForDuplicate(duplicateTypeOf(tx), candidateType, signedCents) &&
                (
                    isSameBookingContent(
                        existingMerchant = tx.merchantName,
                        existingPurpose = tx.rawPurpose,
                        candidateMerchant = candidateMerchant,
                        candidatePurpose = candidatePurpose,
                        isInterest = isInterest
                    ) || (
                        candidatePreliminaryMerchant.isNotBlank() &&
                            candidatePreliminaryMerchant != candidateMerchant &&
                            isSameBookingContent(
                                existingMerchant = tx.merchantName,
                                existingPurpose = tx.rawPurpose,
                                candidateMerchant = candidatePreliminaryMerchant,
                                candidatePurpose = candidatePurpose,
                                isInterest = isInterest
                            )
                        )
                    )
        }
    }

    private fun duplicateKeepPriority(tx: TransactionEntity): Long {
        var score = 0L
        if (tx.fixedItemId != null) score += 1000L
        if (tx.categoryId != null) score += 500L
        if (tx.linkedRefundTxId != null) score += 100L
        if (!tx.externalHash.isNullOrBlank()) score += 50L
        return score
    }

    /** [duplicate] repeats [keeper]: deleting it keeps the better categorized booking. */
    data class DuplicatePair(val keeper: TransactionEntity, val duplicate: TransactionEntity) {
        /** Stable key of the pair for "Beide behalten" (independent of which side is the keeper). */
        val key: String get() = listOf(keeper.id, duplicate.id).sorted().joinToString("|")
    }

    /**
     * [certain]: the same bank booking stored twice (same `externalHash`) – safe to remove.
     * [possible]: same account, day, amount and content from two separate import runs – may as well be two real
     * purchases (two coffees at the same bakery), so only the user decides.
     */
    data class DuplicateScan(val certain: List<DuplicatePair>, val possible: List<DuplicatePair>)

    /**
     * Identifies duplicate bookings already stored in the database (e.g. from importing a bank statement twice).
     * Pass 1 finds exact `externalHash` duplicates ([DuplicateScan.certain]).
     * Pass 2 finds bookings on the same account/date/cent-amount with matching content that were stored in two
     * separate runs (`createdAt` >= 5 seconds apart, e.g. two imports or two push notifications) – genuinely identical
     * purchases imported together in a single statement are never reported. Pairs the user confirmed as two real
     * bookings ([ignoredPairKeys]) are left out.
     */
    fun findDuplicates(
        transactions: List<TransactionEntity>,
        ignoredPairKeys: Set<String> = emptySet()
    ): DuplicateScan {
        val candidates = transactions.filter { !it.isAutoGeneratedFixed }
        if (candidates.size < 2) return DuplicateScan(emptyList(), emptyList())

        val keepComparator = compareByDescending<TransactionEntity> { duplicateKeepPriority(it) }
            .thenBy { it.id }

        val certain = mutableListOf<DuplicatePair>()
        // Pass 1: Exact non-blank externalHash duplicates
        candidates
            .filter { !it.externalHash.isNullOrBlank() }
            .groupBy { it.externalHash!! }
            .values
            .filter { it.size > 1 }
            .forEach { group ->
                val sorted = group.sortedWith(keepComparator)
                sorted.drop(1).forEach { certain.add(DuplicatePair(sorted.first(), it)) }
            }
        val certainIds = certain.mapTo(HashSet()) { it.duplicate.id }

        // Pass 2: Same account + date + exact cents + same content from separate import batches
        val possible = mutableListOf<DuplicatePair>()
        candidates.filter { it.id !in certainIds }
            .groupBy { Triple(it.accountId, it.dateKey, it.amountCents) }
            .values
            .filter { it.size > 1 }
            .forEach { bucket ->
                val sorted = bucket.sortedWith(keepComparator)
                val kept = mutableListOf<TransactionEntity>()
                for (tx in sorted) {
                    val keeper = kept.firstOrNull { keeper ->
                        (!keeper.externalHash.isNullOrBlank() || !tx.externalHash.isNullOrBlank()) &&
                            abs(tx.createdAt - keeper.createdAt) >= 5_000L &&
                            isDirectionCompatibleForDuplicate(duplicateTypeOf(keeper), duplicateTypeOf(tx)) &&
                            isSameBookingContent(
                                existingMerchant = keeper.merchantName,
                                existingPurpose = keeper.rawPurpose,
                                candidateMerchant = tx.merchantName,
                                candidatePurpose = tx.rawPurpose
                            )
                    }
                    val pair = keeper?.let { DuplicatePair(it, tx) }
                    if (pair != null && pair.key !in ignoredPairKeys) {
                        possible.add(pair)
                    } else {
                        kept.add(tx)
                    }
                }
            }
        return DuplicateScan(certain, possible)
    }

    /** The bookings that are certainly stored twice (same bank booking): see [findDuplicates]. */
    fun findDuplicateTransactionsToRemove(transactions: List<TransactionEntity>): List<TransactionEntity> =
        findDuplicates(transactions).certain.map { it.duplicate }
}
