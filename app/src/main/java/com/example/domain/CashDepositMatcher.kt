package com.example.domain

import com.example.data.model.AccountEntity
import com.example.data.model.AccountType
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.model.isProratedFixedShare
import com.example.data.model.isTransferCounterpart
import kotlin.math.min

/**
 * Offsets cash deposits onto a bank/card account against previously recorded cash ("Bargeld")
 * earnings so accumulated cash isn't counted twice as income and the cash account drops to 0 €.
 *
 * Example: 200 € earned in cash over several months, then 300 € deposited onto the card:
 * - 200 € is moved via TRANSFER from Bargeld -> Card (Bargeld becomes 0 €, Card gets +200 €)
 * - The deposit on Card is reduced from 300 € to 100 € INCOME (Card gets +100 € -> +300 € total,
 *   and only the 100 € not previously recorded in Bargeld counts as new income).
 * If the entire deposit is covered by Bargeld (e.g. 200 € cash, 200 € deposit), the deposit turns
 * into the transfer counterpart (0 € new income, Card gets +200 €, Bargeld becomes 0 €).
 */
object CashDepositMatcher {

    /** Sentinel ID used when the user or CSV importer targets a cash account that does not exist yet. */
    const val AUTO_CREATE_CASH_ACCOUNT_ID = -1L

    const val CASH_OFFSET_MARKER = "aus Bargeld abgezogen"
    const val MANUAL_CASH_DEPOSIT_MARKER = "Manuelle Bareinzahlung"
    const val SPLIT_MARKER = "abgetrennt"

    private val originalAmountRegex = Regex("""Urspr\.[\s\u00A0\u202F]*([0-9.]+,\d{2})[\s\u00A0\u202F]*€""")
    private val deductedAmountRegex = Regex("""([0-9.]+,\d{2})[\s\u00A0\u202F]*€[\s\u00A0\u202F]*aus Bargeld abgezogen""")
    private val splitAmountRegex = Regex("""([0-9.]+,\d{2})[\s\u00A0\u202F]*€[\s\u00A0\u202F]*abgetrennt""")
    private val fullSplitNoteRegex = Regex(
        """Urspr\.[\s\u00A0\u202F]*([0-9.]+,\d{2})[\s\u00A0\u202F]*€\s*·\s*([0-9.]+,\d{2})[\s\u00A0\u202F]*€[\s\u00A0\u202F]*abgetrennt"""
    )

    data class DepositOffset(
        val originalDeposit: TransactionEntity,
        val updatedDeposit: TransactionEntity,
        val cashTransfers: List<TransactionEntity>,
        val deductedCents: Long
    )

    fun isCashAccount(account: AccountEntity): Boolean {
        if (account.accountType == AccountType.CASH) return true
        val lower = account.name.trim().lowercase()
        return lower.contains("bargeld") || lower == "bar" || lower == "cash"
    }

    fun findCashAccount(accounts: List<AccountEntity>): AccountEntity? =
        accounts
            .filter { isCashAccount(it) }
            .sortedWith(
                compareByDescending<AccountEntity> { it.accountType == AccountType.CASH }
                    .thenBy { it.sortOrder }
                    .thenBy { it.id }
            )
            .firstOrNull()

    /** Sort order of the cash account every install starts with: below the bank accounts added later. */
    private const val DEFAULT_CASH_SORT_ORDER = 1_000

    /** The account to use when none is chosen: the first one that isn't cash, null while there is only cash. */
    fun firstNonCashAccount(accounts: List<AccountEntity>): AccountEntity? = accounts.firstOrNull { !isCashAccount(it) }

    /**
     * The cash account every install starts with, never used so far: no bookings ([transactions] must include the
     * hidden ones), no starting balance and no balance typed in the setup wizard (that is only stored as anchor).
     */
    fun isUntouchedCashAccount(account: AccountEntity, transactions: List<TransactionEntity>): Boolean =
        isCashAccount(account) &&
            account.initialBalanceCents == 0L &&
            account.balanceAnchorCents == null &&
            transactions.none { it.accountId == account.id || it.transferAccountId == account.id }

    fun findUntouchedCashAccount(accounts: List<AccountEntity>, transactions: List<TransactionEntity>): AccountEntity? =
        findCashAccount(accounts.filter { isUntouchedCashAccount(it, transactions) })

    /** Whether the user already entered something: a booking or an account besides the untouched cash account. */
    fun hasOwnData(accounts: List<AccountEntity>, transactions: List<TransactionEntity>): Boolean =
        transactions.isNotEmpty() || accounts.any { !isUntouchedCashAccount(it, transactions) }

    /**
     * True when the only account is cash: a transfer has no second account then. With a bank account as the only one
     * there is always a second one, because "Bargeld" is created on demand ([AUTO_CREATE_CASH_ACCOUNT_ID]).
     */
    fun hasOnlyOneCashAccount(accounts: List<AccountEntity>): Boolean =
        accounts.size == 1 && isCashAccount(accounts.single())

    /**
     * True when a booking of [type] is a transfer that can't be saved because there is no second account: it would
     * silently become an expense. The unchanged receiving side of a transfer never has a target and stays allowed.
     */
    fun isTransferWithoutSecondAccount(
        type: String,
        existing: TransactionEntity?,
        accountId: Long?,
        transferAccountId: Long?,
        accounts: List<AccountEntity>
    ): Boolean {
        if (type != TransactionType.TRANSFER) return false
        val isUnchangedCounterpart = existing?.isTransferCounterpart == true &&
            existing.accountId == accountId &&
            transferAccountId == null
        return !isUnchangedCounterpart && hasOnlyOneCashAccount(accounts)
    }

    fun newDefaultCashAccount(sortOrder: Int = DEFAULT_CASH_SORT_ORDER): AccountEntity = AccountEntity(
        name = "Bargeld",
        accountType = AccountType.CASH,
        initialBalanceCents = 0L,
        iconKey = "payments",
        colorHex = "#10B981",
        sortOrder = sortOrder
    )

    fun hasManualCashDepositMarker(tx: TransactionEntity): Boolean =
        tx.rawPurpose.contains(MANUAL_CASH_DEPOSIT_MARKER, ignoreCase = true)

    fun withManualCashDepositMarker(rawPurpose: String, enabled: Boolean): String {
        val stripped = rawPurpose
            .split(" · ")
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.equals(MANUAL_CASH_DEPOSIT_MARKER, ignoreCase = true) }
            .joinToString(" · ")
        return when {
            !enabled -> stripped
            stripped.isBlank() -> MANUAL_CASH_DEPOSIT_MARKER
            else -> "$stripped · $MANUAL_CASH_DEPOSIT_MARKER"
        }
    }

    fun isCashDepositCandidate(
        tx: TransactionEntity,
        accountById: Map<Long, AccountEntity>
    ): Boolean {
        if (tx.type != TransactionType.INCOME ||
            tx.isHidden ||
            tx.isAutoGeneratedFixed ||
            tx.fixedItemId != null ||
            tx.isTransferReviewed ||
            tx.amountCents <= 0L
        ) {
            return false
        }
        val account = accountById[tx.accountId] ?: return false
        if (isCashAccount(account)) return false

        if (tx.externalHash.isNullOrBlank() && hasManualCashDepositMarker(tx)) {
            return true
        }

        val isCommerzbank = account.name.contains("commerz", ignoreCase = true)
        if (CsvCashAndManualMatching.isBankCashDeposit(tx.merchantName, tx.rawPurpose, isCommerzbank, tx.type)) {
            return true
        }
        // Manual booking on a card/bank account (not imported from bank CSV)
        if (tx.externalHash.isNullOrBlank() && CsvCashAndManualMatching.isManualCashDepositCandidate(tx)) {
            val combined = "${tx.merchantName} ${tx.rawPurpose}".lowercase()
            val explicitCash = combined.contains("bargeld") ||
                combined.contains("bareinzahlung") ||
                combined.contains("bar-einzahlung") ||
                combined.contains("bar einzahlung") ||
                combined.contains("bar eingezahlt") ||
                combined.contains("cash deposit") ||
                tx.merchantName.trim().lowercase() in setOf("bar", "cash")
            if (explicitCash) return true
            val isNonCashTransfer = combined.contains("überweisung") ||
                combined.contains("ueberweisung") ||
                combined.contains("sepa") ||
                combined.contains("paypal") ||
                combined.contains("trade republic") ||
                combined.contains("dauerauftrag") ||
                combined.contains("lastschrift") ||
                combined.contains("zinsen")
            return !isNonCashTransfer
        }
        return false
    }

    /**
     * Returns the original deposit amount before cash offset if [tx] was partially offset,
     * or `tx.amountCents` if [tx] was fully offset into a transfer counterpart, or null otherwise.
     */
    fun originalAmountCentsIfOffset(tx: TransactionEntity): Long? {
        if (!tx.rawPurpose.contains(CASH_OFFSET_MARKER, ignoreCase = true)) return null
        originalAmountRegex.find(tx.rawPurpose)?.groupValues?.getOrNull(1)?.let { raw ->
            return CurrencyUtils.parseEuroInputToCents(raw)
        }
        return if (tx.type == TransactionType.TRANSFER) tx.amountCents else null
    }

    /**
     * Returns the original bank booking amount before a cash offset or partial booking split,
     * or null if [tx] still carries its unmodified original amount.
     */
    fun originalBankAmountCents(tx: TransactionEntity): Long? {
        originalAmountCentsIfOffset(tx)?.let { return it }
        if (!tx.rawPurpose.contains(SPLIT_MARKER, ignoreCase = true)) return null
        fullSplitNoteRegex.find(tx.rawPurpose)?.groupValues?.getOrNull(1)?.let { raw ->
            return CurrencyUtils.parseEuroInputToCents(raw)
        }
        originalAmountRegex.find(tx.rawPurpose)?.groupValues?.getOrNull(1)?.let { raw ->
            return CurrencyUtils.parseEuroInputToCents(raw)
        }
        val splitCents = splitDeductedAmountCents(tx)
        return if (splitCents > 0L) tx.amountCents + splitCents else null
    }

    /** Returns how many cents were already split off from [tx] into separate partial bookings, or 0 if none. */
    fun splitDeductedAmountCents(tx: TransactionEntity): Long {
        if (!tx.rawPurpose.contains(SPLIT_MARKER, ignoreCase = true)) return 0L
        fullSplitNoteRegex.find(tx.rawPurpose)?.groupValues?.getOrNull(2)?.let { raw ->
            return CurrencyUtils.parseEuroInputToCents(raw) ?: 0L
        }
        return splitAmountRegex.findAll(tx.rawPurpose)
            .mapNotNull { m -> m.groupValues.getOrNull(1)?.let { CurrencyUtils.parseEuroInputToCents(it) } }
            .lastOrNull() ?: 0L
    }

    fun appendSplitNote(
        rawPurpose: String,
        currentBeforeSplitCents: Long,
        newlySplitCents: Long
    ): String {
        val existingMatch = fullSplitNoteRegex.find(rawPurpose)
        val prevOrig = existingMatch?.groupValues?.getOrNull(1)?.let { CurrencyUtils.parseEuroInputToCents(it) }
        val prevSplit = existingMatch?.groupValues?.getOrNull(2)?.let { CurrencyUtils.parseEuroInputToCents(it) } ?: 0L
        val trueOriginal = prevOrig ?: (currentBeforeSplitCents + prevSplit)
        val totalSplit = prevSplit + newlySplitCents
        val stripped = rawPurpose
            .replace(fullSplitNoteRegex, "")
            .split(" · ")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(" · ")
        val note = "Urspr. ${CurrencyUtils.formatEuro(trueOriginal)} · ${CurrencyUtils.formatEuro(totalSplit)} $SPLIT_MARKER"
        return if (stripped.isBlank()) note else "$stripped · $note"
    }

    /** Returns how many cents were already deducted from a cash account for [tx], or 0 if none. */
    fun deductedAmountCents(tx: TransactionEntity): Long {
        if (!tx.rawPurpose.contains(CASH_OFFSET_MARKER, ignoreCase = true)) return 0L
        deductedAmountRegex.find(tx.rawPurpose)?.groupValues?.getOrNull(1)?.let { raw ->
            return CurrencyUtils.parseEuroInputToCents(raw) ?: 0L
        }
        return 0L
    }

    private val fullCashOffsetNoteRegex = Regex(
        """(?:Urspr\.[\s\u00A0\u202F]*[0-9.]+,\d{2}[\s\u00A0\u202F]*€\s*·\s*)?[0-9.]+,\d{2}[\s\u00A0\u202F]*€[\s\u00A0\u202F]*aus Bargeld abgezogen"""
    )

    /** Removes an existing cash-offset note from [rawPurpose], so a new one is not appended a second time. */
    fun withoutCashOffsetNote(rawPurpose: String): String =
        rawPurpose
            .replace(fullCashOffsetNoteRegex, "")
            .split(" · ")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(" · ")

    fun appendCashOffsetNote(
        rawPurpose: String,
        originalCents: Long,
        deductedCents: Long,
        fullOffset: Boolean
    ): String {
        val note = if (fullOffset) {
            "${CurrencyUtils.formatEuro(deductedCents)} $CASH_OFFSET_MARKER"
        } else {
            "Urspr. ${CurrencyUtils.formatEuro(originalCents)} · ${CurrencyUtils.formatEuro(deductedCents)} $CASH_OFFSET_MARKER"
        }
        val cleaned = rawPurpose.trim()
        return if (cleaned.isBlank()) note else "$cleaned · $note"
    }

    fun analyze(
        accounts: List<AccountEntity>,
        transactions: List<TransactionEntity>
    ): List<DepositOffset> {
        val cashAccounts = accounts
            .filter { isCashAccount(it) }
            .sortedWith(
                compareByDescending<AccountEntity> { it.accountType == AccountType.CASH }
                    .thenBy { it.sortOrder }
                    .thenBy { it.id }
            )
        if (cashAccounts.isEmpty()) return emptyList()

        val accountById = accounts.associateBy { it.id }
        val visibleTransactions = transactions.filter { !it.isHidden }
        val coverageKeys = FixedItemCalculations.realFixedCoverageKeys(visibleTransactions)
        val balanceTransactions = visibleTransactions.filter {
            !it.isProratedFixedShare && !FixedItemCalculations.isSupersededAutoPlaceholder(it, coverageKeys)
        }

        val candidates = visibleTransactions
            .filter { isCashDepositCandidate(it, accountById) }
            .sortedWith(compareBy<TransactionEntity> { it.dateKey }.thenBy { it.id })
        if (candidates.isEmpty()) return emptyList()

        // Track transfers we plan during this pass so multiple chronological deposits share running balances
        val plannedCashOutflows = mutableMapOf<Long, MutableList<Pair<Int, Long>>>()

        fun cashBalanceFor(cashAcc: AccountEntity, upToDateKey: Int?): Long {
            var balance = cashAcc.initialBalanceCents
            for (tx in balanceTransactions) {
                if (upToDateKey != null && tx.dateKey > upToDateKey) continue
                when (tx.type) {
                    TransactionType.INCOME, TransactionType.REFUND -> {
                        if (tx.accountId == cashAcc.id) balance += tx.amountCents
                    }
                    TransactionType.EXPENSE -> {
                        if (tx.accountId == cashAcc.id) balance -= tx.amountCents
                    }
                    TransactionType.TRANSFER -> {
                        val target = tx.transferAccountId
                        if (target != null) {
                            if (tx.accountId == cashAcc.id) balance -= tx.amountCents
                            if (target == cashAcc.id) balance += tx.amountCents
                        }
                    }
                }
            }
            plannedCashOutflows[cashAcc.id]?.forEach { (dateKey, cents) ->
                if (upToDateKey == null || dateKey <= upToDateKey) {
                    balance -= cents
                }
            }
            return balance
        }

        val offsets = mutableListOf<DepositOffset>()
        for (deposit in candidates) {
            val bankAcc = accountById[deposit.accountId] ?: continue
            var remaining = deposit.amountCents
            val transfers = mutableListOf<TransactionEntity>()

            for (cashAcc in cashAccounts) {
                if (remaining <= 0L) break
                val balanceAtDeposit = cashBalanceFor(cashAcc, upToDateKey = deposit.dateKey)
                val currentTotalBalance = cashBalanceFor(cashAcc, upToDateKey = null)
                val available = min(balanceAtDeposit, currentTotalBalance).coerceAtLeast(0L)
                if (available <= 0L) continue

                val take = min(remaining, available)
                remaining -= take
                plannedCashOutflows.getOrPut(cashAcc.id) { mutableListOf() }.add(deposit.dateKey to take)
                transfers.add(
                    TransactionEntity(
                        merchantName = "Bargeldeinzahlung",
                        rawPurpose = "Einzahlung auf ${bankAcc.name}",
                        amountCents = take,
                        type = TransactionType.TRANSFER,
                        yearMonth = deposit.yearMonth,
                        dayOfMonth = deposit.dayOfMonth,
                        dateKey = deposit.dateKey,
                        accountId = cashAcc.id,
                        categoryId = null,
                        transferAccountId = bankAcc.id,
                        isTransferReviewed = true
                    )
                )
            }

            val deducted = deposit.amountCents - remaining
            if (deducted <= 0L) continue

            val updatedDeposit = if (remaining == 0L) {
                deposit.copy(
                    type = TransactionType.TRANSFER,
                    transferAccountId = null,
                    isTransferReviewed = true,
                    rawPurpose = appendCashOffsetNote(
                        rawPurpose = deposit.rawPurpose,
                        originalCents = deposit.amountCents,
                        deductedCents = deducted,
                        fullOffset = true
                    )
                )
            } else {
                deposit.copy(
                    amountCents = remaining,
                    type = TransactionType.INCOME,
                    isTransferReviewed = true,
                    rawPurpose = appendCashOffsetNote(
                        rawPurpose = deposit.rawPurpose,
                        originalCents = deposit.amountCents,
                        deductedCents = deducted,
                        fullOffset = false
                    )
                )
            }

            offsets.add(
                DepositOffset(
                    originalDeposit = deposit,
                    updatedDeposit = updatedDeposit,
                    cashTransfers = transfers,
                    deductedCents = deducted
                )
            )
        }

        return offsets
    }
}
