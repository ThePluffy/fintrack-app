import Foundation

/// Cash deposits and ATM withdrawals in bank texts, and matching an imported row to an earlier manual booking.
enum CsvCashAndManualMatching {
    static func isBankCashDeposit(_ merchantName: String, _ rawPurpose: String, isCommerzbank: Bool, txType: String) -> Bool {
        if txType != TransactionType.INCOME { return false }
        let c = "\(merchantName) \(rawPurpose)".lowercased()
        if c.hasAny(["bargeldeinzahlung", "bareinzahlung", "bar-einzahlung", "bar einzahlung", "einzahlung bargeld", "einzahlung bar",
                     "bargeld einzahlung", "einzahlungsautomat", "ga-einzahlung", "ga einzahlung", "cash deposit", "cash_deposit"])
            || (c.has("geldautomat") && c.has("einzahl")) { return true }
        return isCommerzbank && c.has("einzahlung") && !c.hasAny(
            ["überweisung", "ueberweisung", "sepa", "gutschrift", "echtzeit", "paypal", "trade republic", "dauerauftrag", "lastschrift"])
    }

    private static let gaRegex = KRegex("\\bga\\s*nr\\.?\\s*\\d+")
    static func isBankCashWithdrawal(_ merchantName: String, _ rawPurpose: String, isCommerzbank: Bool, signedCents: Int) -> Bool {
        if signedCents >= 0 { return false }
        let c = "\(merchantName) \(rawPurpose)".lowercased()
        if c.hasAny(["überweisung", "ueberweisung", "sepa", "lastschrift", "dauerauftrag", "paypal", "trade republic", "sparplan", "einzahlung"]) { return false }
        let hit = c.hasAny(["bargeldauszahlung", "barauszahlung", "bar-auszahlung", "bar auszahlung", "auszahlung bargeld", "auszahlung bar",
                            "bargeldabhebung", "barabhebung", "bar-abhebung", "bar abhebung", "bargeld am geldautomaten", "auszahlung gaa",
                            "ga-auszahlung", "ga auszahlung", "gaa-auszahlung", "cash withdrawal", "cash_withdrawal", "atm withdrawal", "atm_withdrawal"])
            || (c.has("geldautomat") && !c.has("einzahl")) || (isCommerzbank && gaRegex.containsMatch(c))
        // Supermarket purchases (where cash may only be a partial amount) stay normal expenses unless split
        return hit && MerchantNameExtractor.guessCategoryName(merchantName, rawPurpose) == nil
    }

    static func isManualCashDepositCandidate(_ tx: TransactionEntity) -> Bool {
        let isOffset = tx.type == TransactionType.TRANSFER && tx.transferAccountId == nil
            && tx.rawPurpose.containsIgnoreCase(CashDepositMatcher.CASH_OFFSET_MARKER)
        if tx.type != TransactionType.INCOME && !isOffset { return false }
        if CashDepositMatcher.hasManualCashDepositMarker(tx) { return true }
        let m = tx.merchantName.trimmed.lowercased()
        return m == "bar" || m == "cash" || "\(tx.merchantName) \(tx.rawPurpose)".lowercased().hasAny(
            ["bar-einzahlung", "bargeld", "eingezahlt", "einzahlung", "cash deposit", "cash_deposit"])
    }

    private static let tokenSplit = KRegex("[^a-zäöüß0-9]+")
    private static func tokens(_ s: String) -> Set<String> { Set(tokenSplit.split(s).filter { $0.kLength >= 3 }) }

    /// Matches an imported bank row to an earlier manual (often rounded) booking, a manual cash deposit or a manual
    /// cash transfer, so the import cleans up the exact bank amount.
    static func findBestManualReconciliationMatch(
        candidates: [TransactionEntity], alreadyMatchedIds: Set<Int>, merchantName: String, rawPurpose: String, amountCents: Int, txType: String,
        dateKey: Int, accountId: Int, accountById: [Int: AccountEntity] = [:], isCashDeposit: Bool = false, isCashWithdrawal: Bool = false
    ) -> TransactionEntity? {
        let mLower = merchantName.trimmed.lowercased(), purposeLower = rawPurpose.lowercased(), mTokens = tokens(mLower)
        func isCash(_ id: Int?) -> Bool { id.flatMap { accountById[$0] }.map(CashDepositMatcher.isCashAccount) ?? false }
        func directDeposit(_ c: TransactionEntity) -> Bool {
            isCashDeposit && c.type == TransactionType.TRANSFER && c.transferAccountId == accountId && isCash(c.accountId)
        }
        func manualWithdrawal(_ c: TransactionEntity) -> Bool {
            isCashWithdrawal && c.type == TransactionType.TRANSFER && c.accountId == accountId
                && (c.transferAccountId == CashDepositMatcher.AUTO_CREATE_CASH_ACCOUNT_ID || isCash(c.transferAccountId))
        }
        var best: (tx: TransactionEntity, score: Int)?
        for cand in candidates where !alreadyMatchedIds.contains(cand.id) {
            let daysDiff = abs(DateUtils.daysBetweenDateKeys(cand.dateKey, dateKey))
            if daysDiff > 30 { continue }
            let direct = directDeposit(cand), withdrawal = manualWithdrawal(cand)
            // A purchase on a cash account was paid in cash: it never shows up on a bank statement
            if cand.accountId != accountId && isCash(cand.accountId) && !direct && !withdrawal
                && !(isCashDeposit && isManualCashDepositCandidate(cand)) { continue }
            guard cand.type == txType || direct || withdrawal
                || (isCashDeposit && cand.type == TransactionType.TRANSFER && cand.transferAccountId == nil && isManualCashDepositCandidate(cand))
            else { continue }
            let amountDiff = abs((CashDepositMatcher.originalBankAmountCents(cand) ?? cand.amountCents) - amountCents)
            let isCashPair = (isCashDeposit && (isManualCashDepositCandidate(cand) || direct)) || withdrawal
            if daysDiff > (isCashPair && amountDiff == 0 ? 30 : 7) { continue }
            let cLower = cand.merchantName.trimmed.lowercased()
            let exact = cLower == mLower
            let overlap = exact || isCashPair || (cLower.kLength >= 3 && (mLower.has(cLower) || purposeLower.has(cLower)))
                || (mLower.kLength >= 3 && cLower.has(mLower)) || !tokens(cLower).isDisjoint(with: mTokens)
            // Up to ±5,00 € rounding for the same merchant, ±1,50 € on the same account around the same day
            guard (overlap && amountDiff <= 500) || (cand.accountId == accountId && daysDiff <= 2 && amountDiff <= 150) else { continue }
            // Lower score = better match
            let score = (cand.accountId == accountId || direct ? 0 : 1000) + (exact ? 0 : isCashPair ? 100 : overlap ? 500 : 2000)
                + daysDiff * 100 + amountDiff
            if best == nil || score < best!.score { best = (cand, score) }
        }
        return best?.tx
    }
}
