package com.example.domain

import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.model.isTransferCounterpart
import java.security.MessageDigest
import kotlin.math.abs

/**
 * Duplicate detection: row hashes, whether two bookings have the same content, matching a row to an already
 * imported booking, and scanning stored bookings for duplicates. Part of the CSV import, see [CsvBankImporter].
 */
object CsvDuplicateDetection {

    /** [duplicate] repeats [keeper]: deleting it keeps the visible or else the better categorized booking. */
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

    private val duplicateCleanupRegex = Regex("[^a-z0-9äöüß]+")

    internal fun sha256Short(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return bytes.take(10).joinToString("") { "%02x".format(it) }
    }

    private fun normalizeDuplicateText(text: String): String =
        text.lowercase().replace(duplicateCleanupRegex, " ").trim()

    /** The receiving side of a transfer is an incoming booking for the bank. */
    internal fun duplicateTypeOf(tx: TransactionEntity): String =
        if (tx.isTransferCounterpart) TransactionType.INCOME else tx.type

    internal fun isDirectionCompatibleForDuplicate(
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
        val existingCash = CsvCashAndManualMatching.isBankCashDeposit(existingMerchant, existingPurpose, isCommerzbank = false, txType = TransactionType.INCOME)
        val candCash = CsvCashAndManualMatching.isBankCashDeposit(candidateMerchant, candidatePurpose, isCommerzbank = false, txType = TransactionType.INCOME)
        if (existingCash && candCash) {
            return true
        }
        val existingAtm = CsvCashAndManualMatching.isBankCashWithdrawal(existingMerchant, existingPurpose, isCommerzbank = true, signedCents = -100L) ||
            existingMerchant.equals("Geld abheben", ignoreCase = true) ||
            existingMerchant.equals("Bargeldauszahlung", ignoreCase = true)
        val candAtm = CsvCashAndManualMatching.isBankCashWithdrawal(candidateMerchant, candidatePurpose, isCommerzbank = true, signedCents = -100L) ||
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
                tx.externalHash?.startsWith(CsvLiveCaptureMatching.LIVE_CAPTURE_HASH_PREFIX) == true &&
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

        // A visible booking always wins: with the hidden one kept instead, the money would be gone from the balance
        val keepComparator = compareBy<TransactionEntity> { it.isHidden }
            .thenByDescending { duplicateKeepPriority(it) }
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
