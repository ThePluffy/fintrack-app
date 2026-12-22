package com.example.domain

import com.example.data.model.AccountEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import kotlin.math.abs

/**
 * Cash deposits and ATM withdrawals in bank texts, and matching an imported row to an earlier manual (often
 * rounded) booking or cash transfer. Used by the import and [CashDepositMatcher].
 */
object CsvCashAndManualMatching {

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

    internal fun isIncomeOrRefund(type: String): Boolean =
        type == TransactionType.INCOME || type == TransactionType.REFUND

    /**
     * Matches an imported bank transaction to an earlier manual (often rounded whole-euro) booking
     * so users can skip typing cents and let CSV import automatically clean up the exact bank amount.
     * Also reconciles incoming bank cash deposits ("Bargeldeinzahlung") with manual deposits or manual
     * Bargeld -> Konto transfers, and outgoing ATM withdrawals with manual Konto -> Bargeld transfers.
     * With [incomeMayBeRefund] an incoming row also finds a typed refund, and a recognised refund a typed income: the
     * bank only sees incoming money, what it was for is what the user typed.
     */
    internal fun findBestManualReconciliationMatch(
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
        isCashWithdrawal: Boolean = false,
        incomeMayBeRefund: Boolean = false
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

        fun isOtherKindOfIncomingMoney(cand: TransactionEntity): Boolean =
            incomeMayBeRefund && cand.type != txType && isIncomeOrRefund(cand.type) && isIncomeOrRefund(txType)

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
                        isOtherKindOfIncomingMoney(cand) ||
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

                val otherKind = isOtherKindOfIncomingMoney(cand)
                // Without a common name a typed refund needs the exact amount; a recognised refund names its shop, so it
                // never confirms an income with another name
                val unnamedTolerance = when {
                    !otherKind -> 150L
                    txType == TransactionType.INCOME -> 0L
                    else -> null
                }
                val isValidMatch = when {
                    isCashPair && amountDiff == 0L -> true
                    isCashPair && amountDiff <= 500L -> true
                    merchantOverlap && amountDiff <= 500L -> true // Up to ±5,00 € rounding tolerance for same merchant
                    cand.accountId == accountId && daysDiff <= 2 &&
                        unnamedTolerance != null && amountDiff <= unnamedTolerance -> true // Same account & date ±1,50 € rounding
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
                // Of two bookings that fit alike, the one of the row's own kind is meant
                val kindPenalty = if (otherKind) 50 else 0
                val score = accountPenalty + matchScore + daysDiff * 100 + amountDiff.toInt() + kindPenalty
                cand to score
            }
            .minByOrNull { it.second }
            ?.first
    }
}
