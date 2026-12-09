package com.example.domain

import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import kotlin.math.abs

/** Days between a card purchase (push notification) and its booking in the bank's export. */
private const val TYPICAL_SETTLEMENT_DAYS = 1

/**
 * Bookings captured live from push notifications: matching them to the bank row that confirms them later and
 * merging pairs that were stored twice. Part of the CSV import, see [CsvBankImporter].
 */
object CsvLiveCaptureMatching {

    /** Hash prefix of bookings captured live from Trade Republic push notifications. */
    const val LIVE_CAPTURE_HASH_PREFIX = "tr_notif_"

    /** A live booking and the bank row stored twice for it, plus the single booking that replaces both. */
    data class LiveCaptureMerge(val live: TransactionEntity, val bankRow: TransactionEntity, val merged: TransactionEntity)

    private val liveTokenSplitRegex = Regex("[^a-z0-9äöüß*]+")
    private val liveStopTokens = setOf(
        "der", "die", "das", "und", "bei", "von", "für", "mit", "eur", "the", "and",
        "card", "transaction", "card_transaction", "kartenzahlung", "karte", "zahlung", "ausgegeben", "bezahlt",
        "gmbh", "sagt", "danke", "filiale", "online", "pay", "paypal", "sumup", "zettle"
    )

    /** Distinctive words of a shop text; "DHL*DCNQ37" also yields "dhl", the part before the star. */
    private fun shopTokens(text: String): Set<String> {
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
    internal fun findLiveCaptureMatch(
        existingTransactions: List<TransactionEntity>,
        consumedExistingIds: Set<Long>,
        accountId: Long,
        dateKey: Int,
        amountCents: Long,
        signedCents: Long,
        candidateMerchants: List<String>,
        candidatePurpose: String,
        /** Live bookings another row of the file names by shop: never handed out to a row without any common word. */
        reservedForTextMatchIds: Set<Long> = emptySet(),
        /**
         * Live bookings only this row names (by any of its texts, e.g. a generic "Kartenzahlung" subtitle). Without a
         * shop match they are this row's first choice: their reservation must not keep them from the row itself.
         */
        namedOnlyByThisRowIds: Set<Long> = emptySet()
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
        return best
            ?: candidates.filter { it.id in namedOnlyByThisRowIds }.singleOrNull()
            ?: candidates.filter { it.id !in reservedForTextMatchIds }.singleOrNull()
    }

    /** Whether a bank row could confirm [live] at all: same account, amount, direction and date window. */
    internal fun isLiveCaptureWindowMatch(live: TransactionEntity, accountId: Long, dateKey: Int, amountCents: Long, signedCents: Long): Boolean =
        live.accountId == accountId &&
            !live.isHidden &&
            live.externalHash?.startsWith(LIVE_CAPTURE_HASH_PREFIX) == true &&
            (live.amountCents == amountCents || CashDepositMatcher.originalBankAmountCents(live) == amountCents) &&
            DateUtils.daysBetweenDateKeys(live.dateKey, dateKey) in -1..4 &&
            CsvDuplicateDetection.isDirectionCompatibleForDuplicate(CsvDuplicateDetection.duplicateTypeOf(live), "", signedCents)

    /** 2 = same shop text, 1 = a distinctive shop word in common, 0 = nothing in common. */
    internal fun liveCaptureTextScore(live: TransactionEntity, candidateMerchants: List<String>, candidatePurpose: String): Int {
        val textMatch = candidateMerchants.filter { it.isNotBlank() }.distinct().any { merchant ->
            CsvDuplicateDetection.isSameBookingContent(live.merchantName, live.rawPurpose, merchant, candidatePurpose)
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
                CsvDuplicateDetection.isDirectionCompatibleForDuplicate(CsvDuplicateDetection.duplicateTypeOf(liveTx), "", signedCentsOf(bank))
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
}
