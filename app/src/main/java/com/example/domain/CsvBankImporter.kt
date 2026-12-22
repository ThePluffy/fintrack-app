package com.example.domain

import com.example.data.model.AccountEntity
import com.example.data.model.CategoryEntity
import com.example.data.model.FixedItemEntity
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import kotlin.math.abs

/**
 * Bank CSV import: [parseCsv] turns a bank export into preview rows. The helpers live in plain topic objects, one
 * file each, that call each other by name; callers outside the import use them directly:
 *
 * - [CsvFormatDetection]: delimiter, records, header/column detection ([CsvColumns]) and bank format
 * - [CsvRowReader]: the values of one row (date, signed euro amount, texts) and which rows are skipped
 * - [CsvAmountParsing]: amounts, pending rows, PayPal currency conversions and the statement balance
 * - [CsvMerchantRuleMatching]: learned merchant rules
 * - [CsvCashAndManualMatching]: cash deposits/withdrawals and earlier manual bookings
 * - [CsvFixedItemMatching]: Fixposten and their auto-generated placeholders
 * - [CsvDuplicateDetection]: duplicates of already stored bookings
 * - [CsvLiveCaptureMatching]: bookings captured live from push notifications
 * - [CsvPreviewEditing]: edits in the import preview and conversion into stored bookings
 *
 * Helpers used only inside one object are private; helpers shared within the import are `internal`. The import
 * types are in CsvImportModels.kt.
 */
object CsvBankImporter {

    /** From this many incoming PayPal payments of the same person on, "Freizeit & Sport" is suggested for them. */
    const val PAYPAL_REPEAT_SENDER_MIN = 3

    private const val PDF_FILE_ERROR =
        "Du hast eine PDF-Datei gewählt. Bitte exportiere deine Umsätze als CSV-Datei (z. B. im Commerzbank Online-Banking unter „Umsätze → Exportieren → CSV“)."
    private const val TOO_FEW_ROWS_ERROR = "Die ausgewählte Datei enthält zu wenige Zeilen für einen CSV-Import."
    private const val NO_DATE_OR_AMOUNT_ERROR =
        "Datum- oder Betrag-Spalte konnte in dieser Datei nicht erkannt werden. Bitte prüfe, ob es ein gültiger CSV-Export (z. B. Commerzbank, PayPal oder Trade Republic) ist."

    /**
     * Turns a bank export into preview rows, step by step: read the records, find the header and the columns,
     * detect the bank, read each row ([CsvRowReader]) and classify and match it ([CsvImportRun]), then finish
     * the result (PayPal sender suggestion, statement balance, hint when nothing was found).
     */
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
        val content = csvContent.replace("\uFEFF", "").trim()
        if (content.startsWith("%PDF-")) return failure(BankCsvFormat.GENERIC, PDF_FILE_ERROR)

        // Proper RFC-4180 multiline record parsing (critical for Commerzbank quoted Buchungstext with newlines!)
        val records = CsvFormatDetection.parseCsvRecords(content, CsvFormatDetection.detectDelimiter(content))
            .filter { row -> row.any { it.isNotBlank() } }
        if (records.size < 2) return failure(BankCsvFormat.GENERIC, TOO_FEW_ROWS_ERROR)

        val columns = CsvFormatDetection.detectColumns(records)
        val format = CsvFormatDetection.detectFormat(columns.headers, content, targetAccount.name)
        if (!columns.hasDateAndAmount) return failure(format, NO_DATE_OR_AMOUNT_ERROR)

        val dataRows = records.drop(columns.dataStartIdx)
        val run = CsvImportRun(
            reader = CsvRowReader(columns, format, dataRows),
            dataRows = dataRows,
            targetAccount = targetAccount,
            allAccounts = allAccounts,
            categories = categories,
            rules = rules,
            existingTransactions = existingTransactions,
            existingHashes = existingHashes,
            fixedItems = fixedItems,
            matchLiveCaptures = matchLiveCaptures
        )
        // The row index in the records is part of the preview id
        for (index in columns.dataStartIdx until records.size) run.addRow(index, records[index])
        return run.result(records)
    }

    private fun failure(format: BankCsvFormat, message: String) = CsvParseResult(
        detectedFormat = format,
        items = emptyList(),
        skippedDuplicatesCount = 0,
        refundsCount = 0,
        errorMessage = message
    )
}

/** The texts of a row and the merchant name recognised in them. */
private class RowTexts(
    /** The booking type text, e.g. "Lastschrift" or `card_transaction`. */
    val typeText: String,
    val txCode: String,
    val descriptiveValues: List<String>,
    /** The descriptive texts joined; learned rules search it when the merchant name does not match. */
    val descriptivePurpose: String,
    /** Descriptive texts and type: what is stored as the booking's purpose and searched by most matchers. */
    val fullRawPurpose: String,
    /** The first descriptive text that is no technical label: where the merchant name comes from. */
    val bestMerchantSource: String,
    /** Merchant name cut out of the bank text, before refining; basis of the row hash. */
    val baseName: String,
    /** The refined merchant name, empty if none was found. */
    val merchant: String,
    val hasRealMerchantText: Boolean
)

/** What kind of booking a row is. */
private data class RowKind(
    val isInterest: Boolean,
    /** Merchant before rules and placeholders: "Zinsen" for interest, else the recognised name. */
    val merchant: String,
    val isRefund: Boolean,
    /** The earlier purchase a refund belongs to. */
    val refundedExpense: TransactionEntity?,
    val isCashWithdrawal: Boolean,
    val isCashDeposit: Boolean,
    val type: String
)

private class RuleMatch(
    /** A rule found in the merchant name; may rename even a real merchant name. */
    val byMerchant: MerchantRuleEntity?,
    /** [byMerchant], else a rule found in the purpose text. */
    val rule: MerchantRuleEntity?
)

/** Whether a row repeats a stored booking (or an earlier row of the file), and which one. */
private class DuplicateCheck(
    val isDuplicate: Boolean,
    val duplicateOf: TransactionEntity? = null,
    /** A live-captured booking the row confirms: it gets the bank data instead of a second booking. */
    val upgradesLiveTx: TransactionEntity? = null
)

/**
 * One import of one file into [targetAccount]. Turns each row into a preview row and keeps what links the rows of a
 * file: hash occurrences, stored bookings already matched to a row, reconciled manual bookings and the counters.
 */
private class CsvImportRun(
    private val reader: CsvRowReader,
    dataRows: List<List<String>>,
    private val targetAccount: AccountEntity,
    allAccounts: List<AccountEntity>,
    categories: List<CategoryEntity>,
    rules: List<MerchantRuleEntity>,
    private val existingTransactions: List<TransactionEntity>,
    private val existingHashes: Set<String>,
    fixedItems: List<FixedItemEntity>,
    private val matchLiveCaptures: Boolean
) {
    private val format = reader.format
    private val columns = reader.columns

    // ---- Lookups, built once per file

    private val categoryByName = categories.associateBy { it.name.lowercase() }
    private val freizeitCategory = categories.firstOrNull { it.name.contains("freizeit", ignoreCase = true) }
    private val zinsenCategory = categories.firstOrNull { it.name.equals("Zinsen", ignoreCase = true) }
        ?: categories.firstOrNull { it.name.contains("zins", ignoreCase = true) }
        ?: categories.firstOrNull { it.name.equals("Einkommen", ignoreCase = true) }
    private val isPayPalImport = format == BankCsvFormat.PAYPAL || targetAccount.name.contains("paypal", ignoreCase = true)
    private val isCommerzbank = format == BankCsvFormat.COMMERZBANK || targetAccount.name.contains("commerz", ignoreCase = true)

    /** Trade Republic interest is recognised by the account name: a TR export counts even in an account named otherwise. */
    private val interestAccountName = if (format == BankCsvFormat.TRADE_REPUBLIC &&
        !targetAccount.name.contains("trade republic", ignoreCase = true)
    ) {
        "${targetAccount.name} Trade Republic"
    } else {
        targetAccount.name
    }

    // Existing manual entries (without externalHash and not auto-generated fixed) eligible for reconciliation.
    // A hidden one would swallow the real booking: it stays hidden and the payment is counted nowhere.
    private val manualCandidates = existingTransactions.filter {
        it.externalHash.isNullOrBlank() && !it.isAutoGeneratedFixed && !it.isHidden
    }
    private val accountById = (allAccounts + targetAccount).associateBy { it.id }
    private val primaryCashAccount = CashDepositMatcher.findCashAccount(allAccounts + targetAccount)
    private val activeFixedItems = fixedItems.filter { it.isActive }
    private val existingTxByHash = existingTransactions
        .mapNotNull { tx -> tx.externalHash?.takeIf { it.isNotBlank() }?.let { it to tx } }
        .toMap()
    private val existingImportedByBucket = indexImportedByDayAndAmount(existingTransactions)
    private val liveCaptureCandidates = existingTransactions.filter {
        it.accountId == targetAccount.id && !it.isHidden &&
            it.externalHash?.startsWith(CsvLiveCaptureMatching.LIVE_CAPTURE_HASH_PREFIX) == true
    }

    // Precompile merchant rule regexes once (sorted longest pattern first) so 800+ row CSVs parse in ms.
    private val compiledRules = CsvMerchantRuleMatching.compileMerchantRules(rules)

    /** Live booking id -> record indices of the rows that name it. */
    private val rowsNamingLiveCapture: Map<Long, Set<Int>> =
        if (matchLiveCaptures && liveCaptureCandidates.isNotEmpty()) liveCapturesNamedIn(dataRows) else emptyMap()

    // ---- State that links the rows of the file

    private val seenHashesInFile = mutableSetOf<String>()

    // Counts identical (date + amount + merchant) bookings inside this file so that genuinely repeated
    // purchases (e.g. two coffees at the same shop on the same day) are NOT dropped as duplicates.
    private val occurrencesByBasisInFile = mutableMapOf<String, Int>()
    private val consumedExistingTxIds = mutableSetOf<Long>()
    private val matchedManualIds = mutableSetOf<Long>()
    private val previews = mutableListOf<ImportPreviewItem>()
    private var dupCount = 0
    private var refundCount = 0
    private var reconciledCount = 0
    private var unreadableRows = 0
    private var pendingRows = 0

    fun addRow(index: Int, cols: List<String>) {
        when (val row = reader.read(cols)) {
            CsvRow.Ignored -> Unit
            CsvRow.Unreadable -> unreadableRows++
            CsvRow.Pending -> pendingRows++
            is CsvRow.Booking -> previews.add(preview(index, row))
        }
    }

    fun result(records: List<List<String>>): CsvParseResult {
        val items = suggestFreizeitForRepeatSenders(previews)
        if (items.isEmpty()) {
            return CsvParseResult(
                detectedFormat = format,
                items = emptyList(),
                skippedDuplicatesCount = dupCount,
                refundsCount = refundCount,
                reconciledManualCount = reconciledCount,
                errorMessage = if (pendingRows > 0 && unreadableRows == 0 && dupCount == 0) {
                    "Die Datei enthält nur vorgemerkte Umsätze ($pendingRows). Sie werden übernommen, sobald die Bank sie gebucht hat."
                } else {
                    "Keine Buchungszeilen in der Datei erkannt. Prüfe, ob die CSV-Datei Umsätze mit Datum und Betrag enthält."
                },
                unreadableRowsCount = unreadableRows,
                pendingRowsCount = pendingRows
            )
        }
        return CsvParseResult(
            detectedFormat = format,
            items = items,
            skippedDuplicatesCount = dupCount,
            refundsCount = refundCount,
            reconciledManualCount = reconciledCount,
            statementBalance = if (columns.hasExplicitHeader) {
                CsvAmountParsing.findStatementBalance(records, reader)
            } else {
                null
            },
            unreadableRowsCount = unreadableRows,
            pendingRowsCount = pendingRows
        )
    }

    /** Classifies one booking row and matches it against the stored bookings. */
    private fun preview(index: Int, row: CsvRow.Booking): ImportPreviewItem {
        val dateKey = row.dateKey
        val absCents = abs(row.signedCents)
        val texts = readTexts(row.cols)
        val kind = classify(texts, row.signedCents, absCents, dateKey)
        val hash = rowHash(texts, kind.isInterest, dateKey, row.signedCents)
        val ruleMatch = matchRule(texts, kind)
        val hasGenericMerchantName = !kind.isInterest && !kind.isCashDeposit && !kind.isCashWithdrawal &&
            !texts.hasRealMerchantText && ruleMatch.rule == null
        val displayMerchant = displayMerchant(texts, kind, ruleMatch)

        val duplicate = checkDuplicate(index, hash, texts, kind, dateKey, absCents, row.signedCents, displayMerchant)
        if (duplicate.isDuplicate) dupCount++

        // Automatic Fixposten matching (both fixed incomes & fixed expenses) via rule or title/provider
        val fixedItem = if (!kind.isInterest && (kind.type == TransactionType.EXPENSE || kind.type == TransactionType.INCOME)) {
            CsvFixedItemMatching.findBestFixedItemMatch(kind.type, displayMerchant, texts.fullRawPurpose, absCents, ruleMatch.rule, activeFixedItems)
        } else {
            null
        }
        val replacedPlaceholder = if (!duplicate.isDuplicate && fixedItem != null) {
            CsvFixedItemMatching.findMatchingAutoFixedPlaceholder(existingTransactions, fixedItem.id, row.yearMonth, kind.type)
        } else {
            null
        }
        // A generic name ("Kartenzahlung") would pair with any manual booking; cash rows pair by their own rules
        val manualMatch = if (!duplicate.isDuplicate && (!hasGenericMerchantName || kind.isCashDeposit || kind.isCashWithdrawal)) {
            reconcileWithManualBooking(displayMerchant, texts, absCents, kind, dateKey, isFixedItem = fixedItem != null)
        } else {
            null
        }
        val confirmedKind = asTyped(kind, manualMatch)
        if (confirmedKind.isRefund && !duplicate.isDuplicate) refundCount++
        val categoryId = resolveCategory(confirmedKind, manualMatch, ruleMatch.rule, fixedItem, displayMerchant, texts)

        return ImportPreviewItem(
            id = "${index}_$hash",
            merchantName = displayMerchant,
            rawPurpose = texts.fullRawPurpose,
            amountCents = absCents,
            type = confirmedKind.type,
            yearMonth = row.yearMonth,
            dayOfMonth = row.dayOfMonth,
            dateKey = dateKey,
            accountId = targetAccount.id,
            categoryId = categoryId,
            externalHash = hash,
            isDuplicate = duplicate.isDuplicate,
            isRefundDetected = confirmedKind.isRefund,
            needsCategoryReview = kind.type != TransactionType.TRANSFER && categoryId == null,
            reconcileTargetTxId = manualMatch?.id,
            reconcilePreviousAmountCents = manualMatch?.let { CashDepositMatcher.originalBankAmountCents(it) ?: it.amountCents },
            reconcilePreviousMerchant = manualMatch?.merchantName,
            rawCsvDetails = reader.rawDetails(row.cols),
            hasGenericMerchantName = hasGenericMerchantName,
            linkedRefundTxId = confirmedKind.refundedExpense?.id,
            linkedFixedItemId = fixedItem?.id,
            linkedFixedItemTitle = fixedItem?.title,
            replacesAutoFixedTxId = replacedPlaceholder?.id,
            transferAccountId = if (kind.isCashWithdrawal) cashWithdrawalTarget() else null,
            upgradesLiveTxId = duplicate.upgradesLiveTx?.id,
            duplicateOfTxId = duplicate.duplicateOf?.id
        )
    }

    private fun readTexts(cols: List<String>): RowTexts {
        val typeText = reader.typeText(cols)
        val descriptiveValues = reader.descriptiveValues(cols)
        // Pick the best non-technical merchant text across all descriptive columns before falling back to the type
        val merchantTexts = descriptiveValues.filter { !MerchantNameExtractor.isGenericTechnicalLabel(it) }
        val bestMerchantSource = merchantTexts.firstOrNull().orEmpty()
        val secondaryMerchantSource = merchantTexts.drop(1).joinToString(" · ")
        val baseName = if (bestMerchantSource.isNotBlank()) {
            MerchantNameExtractor.extractBaseName(
                rawText = listOf(bestMerchantSource, secondaryMerchantSource).filter { it.isNotBlank() }.joinToString(" · "),
                fallbackMerchant = bestMerchantSource
            )
        } else {
            ""
        }
        val merchant = if (baseName.isBlank()) "" else MerchantNameRefiner.refine(baseName, bestMerchantSource)
        return RowTexts(
            typeText = typeText,
            txCode = reader.txCode(cols),
            descriptiveValues = descriptiveValues,
            descriptivePurpose = descriptiveValues.joinToString(" · "),
            fullRawPurpose = (descriptiveValues + listOf(typeText)).filter { it.isNotBlank() }.distinct().joinToString(" · "),
            bestMerchantSource = bestMerchantSource,
            baseName = baseName,
            merchant = merchant,
            hasRealMerchantText = merchant.isNotBlank() && !MerchantNameExtractor.isGenericTechnicalLabel(merchant)
        )
    }

    private fun classify(texts: RowTexts, signedCents: Long, absCents: Long, dateKey: Int): RowKind {
        val isInterest = MerchantNameExtractor.isTradeRepublicInterest(
            sourceAccountName = interestAccountName,
            merchantOrCounterparty = texts.merchant.ifBlank { texts.typeText },
            rawPurpose = texts.fullRawPurpose,
            signedCents = signedCents
        )
        val merchant = if (isInterest) "Zinsen" else texts.merchant
        // Refund detection: ONLY automatic for positive incoming bookings from Amazon or AliExpress.
        // All other positive incoming bookings stay INCOME so the user can choose refunds manually.
        val isRefund = !isInterest && signedCents > 0L && MerchantNameExtractor.isAutoRefundMerchant(merchant, texts.fullRawPurpose)
        val refundedExpense = if (isRefund && texts.hasRealMerchantText) findRefundedExpense(merchant, absCents, dateKey) else null
        val cashText = merchant.ifBlank { texts.typeText }
        val isCashWithdrawal = !isInterest && !isRefund && signedCents < 0L &&
            !CashDepositMatcher.isCashAccount(targetAccount) &&
            CsvCashAndManualMatching.isBankCashWithdrawal(cashText, texts.fullRawPurpose, isCommerzbank, signedCents)
        val type = when {
            isInterest -> TransactionType.INCOME
            isRefund -> TransactionType.REFUND
            isCashWithdrawal -> TransactionType.TRANSFER
            signedCents < 0L -> TransactionType.EXPENSE
            else -> TransactionType.INCOME
        }
        return RowKind(
            isInterest = isInterest,
            merchant = merchant,
            isRefund = isRefund,
            refundedExpense = refundedExpense,
            isCashWithdrawal = isCashWithdrawal,
            isCashDeposit = CsvCashAndManualMatching.isBankCashDeposit(cashText, texts.fullRawPurpose, isCommerzbank, type),
            type = type
        )
    }

    /** The latest earlier purchase at the same merchant that is at least as large as the refund. */
    private fun findRefundedExpense(merchant: String, absCents: Long, dateKey: Int): TransactionEntity? = existingTransactions
        .filter { tx ->
            tx.type == TransactionType.EXPENSE &&
                !tx.isAutoGeneratedFixed &&
                !tx.isHidden &&
                tx.merchantName.equals(merchant, ignoreCase = true) &&
                tx.amountCents >= absCents &&
                // A refund can only belong to a purchase made before it
                tx.dateKey <= dateKey
        }
        .maxByOrNull { it.dateKey }

    /** The cash account an ATM withdrawal moves the money to; a placeholder id creates one on import. */
    private fun cashWithdrawalTarget(): Long =
        primaryCashAccount?.id?.takeIf { it != targetAccount.id } ?: CashDepositMatcher.AUTO_CREATE_CASH_ACCOUNT_ID

    /**
     * Deterministic hash that prevents a double import (especially PayPal exports with overlapping dates). The bank's
     * booking id is the best key; without one it is account, day, amount and merchant.
     */
    private fun rowHash(texts: RowTexts, isInterest: Boolean, dateKey: Int, signedCents: Long): String {
        if (texts.txCode.isNotBlank()) return CsvDuplicateDetection.sha256Short(txCodeHashBasis(format, texts.txCode))
        val merchantBasis = (if (isInterest) "zinsen" else texts.baseName.ifBlank { texts.typeText }).lowercase()
        val basis = "${targetAccount.id}_${dateKey}_${signedCents}_$merchantBasis"
        // 1st occurrence keeps the legacy hash (stays compatible with already imported data),
        // every further identical row in the same file gets a stable occurrence suffix.
        val occurrence = (occurrencesByBasisInFile[basis] ?: 0) + 1
        occurrencesByBasisInFile[basis] = occurrence
        return CsvDuplicateDetection.sha256Short(if (occurrence == 1) basis else "$basis#$occurrence")
    }

    private fun txCodeHashBasis(format: BankCsvFormat, txCode: String) = "${format.name}_${targetAccount.id}_$txCode"

    /**
     * Learned merchant rules via precompiled whole-word regexes (ignoring technical CSV type tokens like
     * `card_transaction` so a rule for "Action" never hijacks every card purchase!). Rules learned before the name
     * recognition was improved still contain the longer bank name, hence the second try with the base name.
     */
    private fun matchRule(texts: RowTexts, kind: RowKind): RuleMatch {
        val byMerchant = CsvMerchantRuleMatching.findRuleInMerchant(compiledRules, kind.merchant)
            ?: texts.baseName.takeIf { it.isNotBlank() && !kind.isInterest }?.let { CsvMerchantRuleMatching.findRuleInMerchant(compiledRules, it) }
        return RuleMatch(byMerchant, byMerchant ?: CsvMerchantRuleMatching.findRuleInPurpose(compiledRules, texts.descriptivePurpose))
    }

    private fun displayMerchant(texts: RowTexts, kind: RowKind, ruleMatch: RuleMatch): String {
        // A rule found only in the purpose may rename a real merchant only if the names belong together
        val ruleOverride = ruleMatch.rule?.displayNameOverride?.trim().orEmpty()
        val canApplyRuleOverride = ruleOverride.isNotBlank() && (
            !texts.hasRealMerchantText ||
                ruleMatch.byMerchant != null ||
                ruleOverride.contains(kind.merchant, ignoreCase = true) ||
                kind.merchant.contains(ruleOverride, ignoreCase = true)
            )
        return when {
            kind.isInterest -> "Zinsen"
            canApplyRuleOverride -> kind.merchant.takeIf { it == MerchantNameRefiner.refine(ruleOverride) } ?: ruleOverride
            kind.isCashWithdrawal -> "Geld abheben"
            texts.hasRealMerchantText -> kind.merchant
            kind.isCashDeposit -> "Bargeldeinzahlung"
            else -> MerchantNameExtractor.friendlyLabelForTechnicalType(
                rawType = texts.typeText.ifBlank { texts.descriptiveValues.firstOrNull().orEmpty() },
                isRefund = kind.isRefund
            )
        }
    }

    /**
     * Duplicate detection in tiers, so re-importing overlapping or duplicate statements ALWAYS strips duplicates.
     * Each stored booking is matched to at most one row ([consumedExistingTxIds]).
     */
    private fun checkDuplicate(
        index: Int,
        hash: String,
        texts: RowTexts,
        kind: RowKind,
        dateKey: Int,
        absCents: Long,
        signedCents: Long,
        displayMerchant: String
    ): DuplicateCheck {
        // Tier 1: Exact hash match (including cross-format txCode hashes & duplicates within the same file).
        // A hash found in the stored bookings is not remembered for the file.
        val storedHash = findStoredHash(hash, texts.txCode)
        if (storedHash != null || !seenHashesInFile.add(hash)) {
            val stored = storedHash?.let { existingTxByHash[it] }
            stored?.let { consumedExistingTxIds.add(it.id) }
            return DuplicateCheck(isDuplicate = true, duplicateOf = stored)
        }

        // Tier 2a: a booking captured live from a push notification. The bank settles card payments one or more
        // days after the purchase and often names the shop differently, so the date window and the text check
        // are looser than for imported bookings (see CsvLiveCaptureMatching.findLiveCaptureMatch).
        val liveCapture = if (matchLiveCaptures) {
            CsvLiveCaptureMatching.findLiveCaptureMatch(
                existingTransactions = liveCaptureCandidates,
                consumedExistingIds = consumedExistingTxIds,
                accountId = targetAccount.id,
                dateKey = dateKey,
                amountCents = absCents,
                signedCents = signedCents,
                candidateMerchants = listOf(displayMerchant, kind.merchant, texts.bestMerchantSource),
                candidatePurpose = texts.fullRawPurpose,
                reservedForTextMatchIds = rowsNamingLiveCapture.keys,
                namedOnlyByThisRowIds = rowsNamingLiveCapture.filterValues { it == setOf(index) }.keys
            )
        } else {
            null
        }
        if (liveCapture != null) {
            consumedExistingTxIds.add(liveCapture.id)
            return DuplicateCheck(isDuplicate = true, duplicateOf = liveCapture, upgradesLiveTx = liveCapture)
        }

        // Tier 2b: Content-based 1-to-1 match against already-imported bookings on the same account and day
        // (catches re-imports even if merchant names, booking types, or detected CSV format changed)
        val contentDuplicate = CsvDuplicateDetection.findMatchingExistingDuplicate(
            existingTransactions = existingImportedByBucket[Triple(targetAccount.id, dateKey, absCents)].orEmpty(),
            consumedExistingIds = consumedExistingTxIds,
            accountId = targetAccount.id,
            dateKey = dateKey,
            amountCents = absCents,
            signedCents = signedCents,
            candidateMerchant = displayMerchant,
            candidatePreliminaryMerchant = kind.merchant,
            candidatePurpose = texts.fullRawPurpose,
            candidateType = kind.type,
            isInterest = kind.isInterest
        ) ?: return DuplicateCheck(isDuplicate = false)
        consumedExistingTxIds.add(contentDuplicate.id)
        return DuplicateCheck(
            isDuplicate = true,
            duplicateOf = contentDuplicate,
            // A stored live booking with the bank's date (imported once before) is confirmed as well
            upgradesLiveTx = contentDuplicate.takeIf {
                it.externalHash?.startsWith(CsvLiveCaptureMatching.LIVE_CAPTURE_HASH_PREFIX) == true
            }
        )
    }

    /** The stored hash this row repeats: its own, or the txCode hash an import as another bank format would have made. */
    private fun findStoredHash(hash: String, txCode: String): String? {
        if (existingHashes.contains(hash)) return hash
        if (txCode.isBlank()) return null
        return BankCsvFormat.entries
            .map { fmt -> CsvDuplicateDetection.sha256Short(txCodeHashBasis(fmt, txCode)) }
            .firstOrNull { existingHashes.contains(it) }
    }

    /**
     * Automatic reconciliation against previously entered manual (rounded) bookings, manually logged cash
     * deposits, manual Bargeld->Konto transfers, and manual ATM withdrawals.
     */
    private fun reconcileWithManualBooking(
        displayMerchant: String,
        texts: RowTexts,
        absCents: Long,
        kind: RowKind,
        dateKey: Int,
        isFixedItem: Boolean
    ): TransactionEntity? {
        val match = CsvCashAndManualMatching.findBestManualReconciliationMatch(
            candidates = manualCandidates,
            alreadyMatchedIds = matchedManualIds,
            merchantName = displayMerchant,
            rawPurpose = texts.fullRawPurpose,
            amountCents = absCents,
            txType = kind.type,
            dateKey = dateKey,
            accountId = targetAccount.id,
            accountById = accountById,
            isCashDeposit = kind.isCashDeposit,
            isCashWithdrawal = kind.isCashWithdrawal,
            incomeMayBeRefund = !kind.isInterest && !kind.isCashDeposit && !isFixedItem
        ) ?: return null
        matchedManualIds.add(match.id)
        reconciledCount++
        return match
    }

    /** Whether incoming money is an income or a refund, and of which purchase, the user already said in [manual]. */
    private fun asTyped(kind: RowKind, manual: TransactionEntity?): RowKind {
        if (manual == null || !CsvCashAndManualMatching.isIncomeOrRefund(kind.type) ||
            !CsvCashAndManualMatching.isIncomeOrRefund(manual.type)
        ) {
            return kind
        }
        val isRefund = manual.type == TransactionType.REFUND
        val refundedExpense = existingTransactions.firstOrNull { it.id == manual.linkedRefundTxId } ?: kind.refundedExpense
        return kind.copy(type = manual.type, isRefund = isRefund, refundedExpense = refundedExpense.takeIf { isRefund })
    }

    /** Category in priority order; transfers have none. Without any source it is guessed from the merchant. */
    private fun resolveCategory(
        kind: RowKind,
        manualMatch: TransactionEntity?,
        rule: MerchantRuleEntity?,
        fixedItem: FixedItemEntity?,
        displayMerchant: String,
        texts: RowTexts
    ): Long? {
        if (kind.type == TransactionType.TRANSFER) return null
        return when {
            kind.isInterest -> zinsenCategory?.id
            manualMatch?.categoryId != null -> manualMatch.categoryId
            kind.refundedExpense?.categoryId != null -> kind.refundedExpense.categoryId
            rule != null && rule.categoryId > 0L -> rule.categoryId
            fixedItem?.categoryId != null -> fixedItem.categoryId
            else -> MerchantNameExtractor.guessCategoryName(displayMerchant, texts.fullRawPurpose)
                ?.let { categoryByName[it.lowercase()]?.id }
        }
    }

    /**
     * PayPal rule: money a person sent repeatedly (>= PAYPAL_REPEAT_SENDER_MIN times, existing + current file) is
     * suggested as "Freizeit & Sport" – only a suggestion, the row stays marked for review.
     */
    private fun suggestFreizeitForRepeatSenders(previews: List<ImportPreviewItem>): List<ImportPreviewItem> {
        if (!isPayPalImport || freizeitCategory == null) return previews
        // Placeholders like "Buchung (ohne Händler)" are no sender
        val existingSenderCounts = existingTransactions
            .filter {
                it.accountId == targetAccount.id && it.type == TransactionType.INCOME &&
                    !MerchantNameExtractor.isGenericTechnicalLabel(it.merchantName)
            }
            .groupingBy { it.merchantName.trim().lowercase() }
            .eachCount()
        val fileSenderCounts = previews
            .filter { !it.isDuplicate && it.type == TransactionType.INCOME && !it.hasGenericMerchantName }
            .groupingBy { it.merchantName.trim().lowercase() }
            .eachCount()

        return previews.map { item ->
            val senderKey = item.merchantName.trim().lowercase()
            val totalFromSender = (existingSenderCounts[senderKey] ?: 0) + (fileSenderCounts[senderKey] ?: 0)
            // Only a fallback: a category from a rule or a reconciled manual booking is the user's choice
            val suggest = item.type == TransactionType.INCOME &&
                item.categoryId == null &&
                !item.hasGenericMerchantName &&
                !item.isRefundDetected &&
                item.linkedFixedItemId == null &&
                senderKey.isNotBlank() &&
                totalFromSender >= CsvBankImporter.PAYPAL_REPEAT_SENDER_MIN
            if (suggest) item.copy(categoryId = freizeitCategory.id, needsCategoryReview = true) else item
        }
    }

    /**
     * Live bookings that some row of the file names by shop, with the record indices of the rows naming them. Without this the only candidate went to whichever
     * row with the same amount came first in the file: Netflix took the REWE push and REWE was imported twice.
     * Deliberately looser than the row reading: pending, PayPal bookkeeping and foreign currency rows count too.
     */
    private fun liveCapturesNamedIn(dataRows: List<List<String>>): Map<Long, Set<Int>> {
        val rowsByLiveId = mutableMapOf<Long, MutableSet<Int>>()
        for ((i, cols) in dataRows.withIndex()) {
            if (cols.size <= columns.date) continue
            val date = reader.date(cols) ?: continue
            val signed = reader.amountCents(cols)?.let { reader.applySignColumn(cols, it) } ?: continue
            val rowDateKey = DateUtils.makeDateKey(date.first, date.second)
            val texts = reader.descriptiveValues(cols)
            val purpose = (texts + reader.typeText(cols)).filter { it.isNotBlank() }.joinToString(" · ")
            liveCaptureCandidates
                .filter {
                    CsvLiveCaptureMatching.isLiveCaptureWindowMatch(it, targetAccount.id, rowDateKey, abs(signed), signed) &&
                        CsvLiveCaptureMatching.liveCaptureTextScore(it, texts, purpose) > 0
                }
                .forEach { rowsByLiveId.getOrPut(it.id) { mutableSetOf() }.add(columns.dataStartIdx + i) }
        }
        return rowsByLiveId
    }

    /**
     * Already-imported bookings by (accountId, dateKey, amountCents) — also under the original pre-offset or
     * pre-split bank amount — so duplicate detection runs in O(1) per CSV row even after splits/offsets.
     */
    private fun indexImportedByDayAndAmount(
        transactions: List<TransactionEntity>
    ): Map<Triple<Long, Int, Long>, List<TransactionEntity>> {
        val index = mutableMapOf<Triple<Long, Int, Long>, MutableList<TransactionEntity>>()
        for (tx in transactions) {
            if (tx.isAutoGeneratedFixed || tx.externalHash.isNullOrBlank()) continue
            index.getOrPut(Triple(tx.accountId, tx.dateKey, tx.amountCents)) { mutableListOf() }.add(tx)
            val origCents = CashDepositMatcher.originalBankAmountCents(tx)
            if (origCents != null && origCents != tx.amountCents) {
                index.getOrPut(Triple(tx.accountId, tx.dateKey, origCents)) { mutableListOf() }.add(tx)
            }
        }
        return index
    }
}
