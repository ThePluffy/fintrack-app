package com.example.domain

import com.example.data.model.AccountEntity
import com.example.data.model.CategoryEntity
import com.example.data.model.FixedItemEntity
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import kotlin.math.abs

/**
 * Bank CSV import: [parseCsv] (below) turns a bank export into preview rows; the layers match those rows to existing
 * bookings, edit them and turn them into bookings. Call sites use `CsvBankImporter.someFunction(...)`.
 *
 * A Kotlin object cannot span several files, so the helpers live in topic classes, one file each, that form a single
 * inheritance chain. Each layer may use everything below it, and this object at the top offers all of them under one
 * name. From the bottom up:
 *
 * 1. [CsvFormatDetection]: delimiter, records, header/column detection and bank format
 * 2. [CsvAmountParsing]: amounts, pending rows, PayPal currency conversions and the statement balance
 * 3. [CsvMerchantRuleMatching]: learned merchant rules
 * 4. [CsvCashAndManualMatching]: cash deposits/withdrawals and earlier manual bookings
 * 5. [CsvFixedItemMatching]: Fixposten and their auto-generated placeholders
 * 6. [CsvDuplicateDetection]: duplicates of already stored bookings
 * 7. [CsvLiveCaptureMatching]: bookings captured live from push notifications
 * 8. [CsvPreviewEditing]: edits in the import preview and conversion into stored bookings
 *
 * The layer classes are sealed, so nothing outside this package can extend them; helpers shared between layers are
 * `protected`, which keeps them as hidden from callers as the former private functions. The import types are in
 * CsvImportModels.kt. The constants and nested types below stay here so that names like
 * `CsvBankImporter.LIVE_CAPTURE_HASH_PREFIX` keep working (a nested class cannot be reached through a subclass).
 */
object CsvBankImporter : CsvPreviewEditing() {

    /** From this many incoming PayPal payments of the same person on, "Freizeit & Sport" is suggested for them. */
    const val PAYPAL_REPEAT_SENDER_MIN = 3

    /** Hash prefix of bookings captured live from Trade Republic push notifications. */
    const val LIVE_CAPTURE_HASH_PREFIX = "tr_notif_"

    /** A live booking and the bank row stored twice for it, plus the single booking that replaces both. */
    data class LiveCaptureMerge(val live: TransactionEntity, val bankRow: TransactionEntity, val merged: TransactionEntity)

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
}
