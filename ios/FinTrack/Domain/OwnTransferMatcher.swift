import Foundation

/// Finds money the user moved between two own accounts that are both imported. Both sides are in the app, so they
/// looked like an expense and an income.
enum OwnTransferMatcher {
    struct TransferPair: Equatable { var outgoing: TransactionEntity; var incoming: TransactionEntity }
    /// certain pairs are visible on both accounts; hidden pairs were (partly) hidden by the user.
    struct Result: Equatable { var certain: [TransferPair] = []; var hidden: [TransferPair] = [] }

    /// Banks book both sides on the same day, around holidays a few days apart.
    private static let MAX_DAYS_BETWEEN_SIDES = 4
    private static let PAYPAL_WITHDRAWAL_TEXT = "eingeleitete Abbuchung"

    /// Account name pattern to the BIC or bank code by which the other side shows this bank.
    private static let bankMarkers: [(KRegex, KRegex)] = [
        (KRegex("commerz", ignoreCase: true), KRegex("COBADE|DE\\d{2} ?\\d{3}4\\d{4}\\d{10}")),
        (KRegex("trade republic", ignoreCase: true), KRegex("TRBKDEBB|DE\\d{2} ?10012345\\d{10}")),
        (KRegex("(?<!\\p{L})ing(?!\\p{L})", ignoreCase: true), KRegex("INGDDEFF|DE\\d{2} ?50010517\\d{10}")),
        (KRegex("dkb", ignoreCase: true), KRegex("BYLADEM1001|DE\\d{2} ?12030000\\d{10}")),
        (KRegex("n26", ignoreCase: true), KRegex("NTSBDEB1|DE\\d{2} ?10011001\\d{10}")),
    ]
    private static let whitespace = KRegex("\\s")

    static func analyze(_ accounts: [AccountEntity], _ transactions: [TransactionEntity]) -> Result {
        if accounts.count < 2 { return Result() }
        let byId = accounts.associateBy(\.id), paypalId = PayPalTransferMatcher.findPayPalAccount(accounts)?.id
        let candidates = transactions.filter { isCandidate($0) && byId[$0.accountId] != nil }
        // Buckets by amount keep large histories fast; the order inside a bucket is the original one
        var openIncomings = Dictionary(grouping: candidates.filter { $0.type == TransactionType.INCOME }, by: \.amountCents)
        var result = Result()
        for out in candidates.filter({ $0.type == TransactionType.EXPENSE }).sortedStable(byDate) {
            let matches = (openIncomings[out.amountCents] ?? []).filter {
                $0.accountId != out.accountId && daysBetween($0, out) <= MAX_DAYS_BETWEEN_SIDES && isOwnTransfer(out, $0, byId, paypalId)
            }
            guard let inc = matches.sortedStable({
                compare(daysBetween($0, out), daysBetween($1, out)).then(compare($0.isHidden != out.isHidden, $1.isHidden != out.isHidden))
            }).first else { continue }
            openIncomings[out.amountCents]?.removeAll { $0.id == inc.id }
            let pair = TransferPair(outgoing: out, incoming: inc)
            if out.isHidden || inc.isHidden { result.hidden.append(pair) } else { result.certain.append(pair) }
        }
        return result
    }

    /// Both sides as transfer: the outgoing one moves the money, the incoming one stays visible but counts nothing.
    static func toTransfers(_ pair: TransferPair) -> [TransactionEntity] {
        [
            pair.outgoing.copy { $0.type = TransactionType.TRANSFER; $0.transferAccountId = pair.incoming.accountId; $0.isHidden = false },
            pair.incoming.copy { $0.type = TransactionType.TRANSFER; $0.transferAccountId = nil; $0.isHidden = false },
        ]
    }

    /// The other side of a transfer that is edited, hidden or deleted, as the plain income or expense it was.
    static func releasedPartner(_ tx: TransactionEntity, _ transactions: [TransactionEntity]) -> TransactionEntity? {
        partnerOf(tx, transactions)?.copy {
            $0.type = tx.isTransferCounterpart ? TransactionType.EXPENSE : TransactionType.INCOME
            if tx.isTransferCounterpart { $0.transferAccountId = nil }
            $0.isTransferReviewed = true
        }
    }

    /// The other side of a stored transfer (same amount, close date), or nil.
    static func partnerOf(_ tx: TransactionEntity, _ transactions: [TransactionEntity]) -> TransactionEntity? {
        partnerIndex(tx, transactions).map { transactions[$0] }
    }
    static func partnerIndex(_ tx: TransactionEntity, _ transactions: [TransactionEntity]) -> Int? {
        if tx.type != TransactionType.TRANSFER { return nil }
        var best: (i: Int, days: Int)?
        for (i, p) in transactions.enumerated() where p.id != tx.id && p.type == TransactionType.TRANSFER && !p.isHidden && p.amountCents == tx.amountCents {
            let fits = tx.isTransferCounterpart ? p.transferAccountId == tx.accountId : p.isTransferCounterpart && p.accountId == tx.transferAccountId
            if !fits { continue }
            let days = daysBetween(p, tx)
            if days <= MAX_DAYS_BETWEEN_SIDES && days < (best?.days ?? Int.max) { best = (i, days) }
        }
        return best?.i
    }

    struct PrebookedReconciliation: Equatable {
        var toUpsert: [TransactionEntity] = []
        var toDeleteIds: [Int] = []
        var undoRestoreUpsert: [TransactionEntity] = []
    }

    /// Reconciles transfers that the Android app pre-booked live before the reference account was imported.
    static func findPrebookedTransferReconciliations(_ accounts: [AccountEntity], _ transactions: [TransactionEntity]) -> PrebookedReconciliation {
        var r = PrebookedReconciliation()
        if accounts.count < 2 { return r }
        let byId = accounts.associateBy(\.id)
        var used = Set<Int>()
        func names(_ tx: TransactionEntity, _ acc: AccountEntity?) -> Bool {
            let text = "\(tx.merchantName) \(tx.rawPurpose)"
            return mentionsBank(tx, acc) || (acc.map { text.containsIgnoreCase($0.name) } ?? false) || text.containsIgnoreCase("trade republic")
        }
        let imported = transactions.filter { !$0.isHidden && !$0.isAutoGeneratedFixed && !$0.externalHash.isNullOrBlank }
        // 1. Unhashed live-created outgoing transfer matched by an imported expense on the reference account
        for pre in transactions where !pre.isHidden && pre.type == TransactionType.TRANSFER && pre.transferAccountId != nil
            && pre.externalHash.isNullOrBlank && pre.rawPurpose.containsIgnoreCase("Live-Umbuchung") {
            guard let m = imported.first(where: {
                $0.type == TransactionType.EXPENSE && !used.contains($0.id) && $0.accountId == pre.accountId && $0.amountCents == pre.amountCents
                    && daysBetween($0, pre) <= MAX_DAYS_BETWEEN_SIDES && names($0, byId[pre.transferAccountId!])
            }) else { continue }
            used.formUnion([pre.id, m.id])
            r.undoRestoreUpsert += [pre, m]
            r.toUpsert.append(pre.copy {
                $0.dateKey = m.dateKey
                $0.yearMonth = m.yearMonth
                $0.dayOfMonth = m.dayOfMonth
                $0.rawPurpose = m.rawPurpose.ifBlank(pre.rawPurpose)
                $0.externalHash = m.externalHash
                $0.isTransferReviewed = true
            })
            r.toDeleteIds.append(m.id)
        }
        // 2. Live outgoing transfer matched by a newly imported income on the reference account
        let counterparts = transactions.filter { !$0.isHidden && $0.isTransferCounterpart }
        for out in transactions where !out.isHidden && out.type == TransactionType.TRANSFER && CsvLiveCaptureMatching.isLiveCapture(out) {
            guard let dest = out.transferAccountId else { continue }
            if counterparts.contains(where: {
                $0.accountId == dest && $0.amountCents == out.amountCents && daysBetween($0, out) <= MAX_DAYS_BETWEEN_SIDES
            }) { continue }
            guard let inc = imported.first(where: {
                $0.type == TransactionType.INCOME && !$0.isTransferReviewed && !used.contains($0.id) && $0.accountId == dest
                    && $0.amountCents == out.amountCents && daysBetween($0, out) <= MAX_DAYS_BETWEEN_SIDES && names($0, byId[out.accountId])
            }) else { continue }
            used.insert(inc.id)
            r.undoRestoreUpsert.append(inc)
            r.toUpsert.append(inc.copy {
                $0.type = TransactionType.TRANSFER
                $0.transferAccountId = nil
                $0.categoryId = nil
                $0.isTransferReviewed = true
            })
        }
        return r
    }

    private static func isCandidate(_ tx: TransactionEntity) -> Bool {
        !tx.isAutoGeneratedFixed && tx.fixedItemId == nil && !tx.isTransferReviewed && tx.allocationMode == ExpenseAllocationMode.SINGLE_MONTH
    }
    private static func isOwnTransfer(_ out: TransactionEntity, _ inc: TransactionEntity, _ accounts: [Int: AccountEntity], _ paypalId: Int?) -> Bool {
        if out.accountId == paypalId {
            return out.rawPurpose.containsIgnoreCase(PAYPAL_WITHDRAWAL_TEXT) && "\(inc.merchantName) \(inc.rawPurpose)".containsIgnoreCase("paypal")
        }
        if inc.accountId == paypalId { return false }
        // Same name on both sides alone isn't enough: a friend can pay back the same amount to the other account
        return normalizedName(out.merchantName) == normalizedName(inc.merchantName)
            && (mentionsBank(out, accounts[inc.accountId]) || mentionsBank(inc, accounts[out.accountId]))
    }
    private static func mentionsBank(_ tx: TransactionEntity, _ other: AccountEntity?) -> Bool {
        guard let name = other?.name, let marker = bankMarkers.first(where: { $0.0.containsMatch(name) }) else { return false }
        // IBANs are usually printed in blocks of four
        return marker.1.containsMatch(whitespace.replace(tx.rawPurpose, ""))
    }
    private static func normalizedName(_ n: String) -> String { n.lowercased().filter(\.isLetter) }
    private static func daysBetween(_ a: TransactionEntity, _ b: TransactionEntity) -> Int { abs(DateUtils.daysBetweenDateKeys(a.dateKey, b.dateKey)) }
    static func byDate(_ a: TransactionEntity, _ b: TransactionEntity) -> ComparisonResult { compare(a.dateKey, b.dateKey).then(compare(a.id, b.id)) }
}
