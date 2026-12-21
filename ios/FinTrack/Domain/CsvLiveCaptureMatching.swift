import Foundation

/// Bookings the Android app captured live from push notifications. iOS cannot capture them, but a restored backup
/// contains them: a later bank row must confirm such a booking instead of adding it a second time.
enum CsvLiveCaptureMatching {
    /// Days between a card purchase (push notification) and its booking in the bank's export.
    private static let TYPICAL_SETTLEMENT_DAYS = 1
    static let LIVE_CAPTURE_HASH_PREFIX = "tr_notif_"
    static func isLiveCapture(_ tx: TransactionEntity) -> Bool { tx.externalHash?.hasPrefix(LIVE_CAPTURE_HASH_PREFIX) == true }

    struct LiveCaptureMerge: Equatable {
        var live: TransactionEntity
        var bankRow: TransactionEntity
        var merged: TransactionEntity
    }

    private static let tokenSplit = KRegex("[^a-z0-9äöüß*]+")
    private static let stopTokens: Set<String> = [
        "der", "die", "das", "und", "bei", "von", "für", "mit", "eur", "the", "and", "card", "transaction", "card_transaction", "kartenzahlung",
        "karte", "zahlung", "ausgegeben", "bezahlt", "gmbh", "sagt", "danke", "filiale", "online", "pay", "paypal", "sumup", "zettle",
    ]

    /// Distinctive words of a shop text; "DHL*DCNQ37" also yields "dhl", the part before the star.
    private static func shopTokens(_ text: String) -> Set<String> {
        var out = Set<String>()
        for raw in tokenSplit.split(text.lowercased()) {
            for t in [raw.replacing("*", ""), raw.substringBefore("*")]
                where t.kLength >= 3 && !stopTokens.contains(t) && t.contains(where: \.isLetter) && t.countOf(\.isNumber) <= t.kLength / 2 {
                out.insert(t)
            }
        }
        return out
    }

    static func findLiveCaptureMatch(
        existingTransactions: [TransactionEntity], consumedExistingIds: Set<Int>, accountId: Int, dateKey: Int, amountCents: Int, signedCents: Int,
        candidateMerchants: [String], candidatePurpose: String, reservedForTextMatchIds: Set<Int> = [], namedOnlyByThisRowIds: Set<Int> = []
    ) -> TransactionEntity? {
        let candidates = existingTransactions.filter {
            !consumedExistingIds.contains($0.id) && isLiveCaptureWindowMatch($0, accountId, dateKey, amountCents, signedCents)
        }
        if candidates.isEmpty { return nil }
        func days(_ t: TransactionEntity) -> Int { DateUtils.daysBetweenDateKeys(t.dateKey, dateKey) }
        // Card payments usually settle the day after the purchase: that offset wins over the same day
        let best = candidates.map { ($0, liveCaptureTextScore($0, candidateMerchants, candidatePurpose)) }.filter { $0.1 > 0 }.sortedStable { a, b in
            compare(b.1, a.1).then(compare(abs(days(a.0) - TYPICAL_SETTLEMENT_DAYS), abs(days(b.0) - TYPICAL_SETTLEMENT_DAYS)))
                .then(compare(days(a.0), days(b.0))).then(compare(a.0.id, b.0.id))
        }.first?.0
        return best ?? candidates.filter { namedOnlyByThisRowIds.contains($0.id) }.singleOrNull
            ?? candidates.filter { !reservedForTextMatchIds.contains($0.id) }.singleOrNull
    }

    /// Whether a bank row could confirm the live booking at all: same account, amount, direction and date window.
    static func isLiveCaptureWindowMatch(_ live: TransactionEntity, _ accountId: Int, _ dateKey: Int, _ amountCents: Int, _ signedCents: Int) -> Bool {
        live.accountId == accountId && !live.isHidden && isLiveCapture(live)
            && (live.amountCents == amountCents || CashDepositMatcher.originalBankAmountCents(live) == amountCents)
            && (-1...4).contains(DateUtils.daysBetweenDateKeys(live.dateKey, dateKey))
            && CsvDuplicateDetection.isDirectionCompatibleForDuplicate(CsvDuplicateDetection.duplicateTypeOf(live), "", signedCents)
    }

    /// 2 = same shop text, 1 = a distinctive shop word in common, 0 = nothing in common.
    static func liveCaptureTextScore(_ live: TransactionEntity, _ merchants: [String], _ purpose: String) -> Int {
        if merchants.filter(\.isNotBlank).distinct().contains(where: {
            CsvDuplicateDetection.isSameBookingContent(live.merchantName, live.rawPurpose, $0, purpose)
        }) { return 2 }
        let tokens = Set((merchants + [purpose]).flatMap(shopTokens))
        return shopTokens("\(live.merchantName) \(live.rawPurpose)").isDisjoint(with: tokens) ? 0 : 1
    }

    /// The live booking after the bank confirmed it: the date of purchase stays, hash and bank text are added.
    static func upgradedLiveCapture(_ live: TransactionEntity, _ row: ImportPreviewItem) -> TransactionEntity {
        upgraded(live, row.externalHash, row.hasGenericMerchantName ? "" : row.merchantName, row.rawPurpose, row.categoryId)
    }
    private static func upgraded(_ live: TransactionEntity, _ hash: String, _ merchant: String, _ purpose: String, _ categoryId: Int?) -> TransactionEntity {
        let lower = live.merchantName.lowercased()
        let generic = MerchantNameExtractor.isGenericTechnicalLabel(live.merchantName) || lower.hasPrefix("kartenzahlung") || lower.hasPrefix("buchung (ohne")
        return live.copy {
            if generic && merchant.isNotBlank { $0.merchantName = merchant }
            $0.rawPurpose = (live.rawPurpose.splitBy(" · ") + purpose.splitBy(" · ")).map(\.trimmed).filter(\.isNotBlank).distinct().joined(separator: " · ")
            $0.externalHash = hash.nilIfBlank ?? live.externalHash
            $0.categoryId = live.categoryId ?? categoryId
        }
    }

    private static func signedCentsOf(_ tx: TransactionEntity) -> Int {
        tx.type == TransactionType.EXPENSE || (tx.type == TransactionType.TRANSFER && tx.transferAccountId != nil) ? -tx.amountCents : tx.amountCents
    }

    /// Bank rows that were stored although they confirm an earlier push-notification booking: the pair becomes one
    /// booking with the date of purchase. Rows another booking or a split refers to are left alone.
    static func findStoredLiveCaptureDuplicates(_ transactions: [TransactionEntity], referencedIds: Set<Int> = []) -> [LiveCaptureMerge] {
        let live = transactions.filter { !$0.isHidden && $0.type != TransactionType.TRANSFER && isLiveCapture($0) }
        if live.isEmpty { return [] }
        let accountIds = Set(live.map(\.accountId))
        let bankRows = transactions.filter {
            !$0.isHidden && !$0.isAutoGeneratedFixed && !referencedIds.contains($0.id) && !$0.externalHash.isNullOrBlank && !isLiveCapture($0)
                && accountIds.contains($0.accountId)
        }.sortedStable { compare($0.dateKey, $1.dateKey).then(compare($0.id, $1.id)) }
        func pairable(_ l: TransactionEntity, _ b: TransactionEntity) -> Bool {
            l.accountId == b.accountId && l.createdAt < b.createdAt && l.amountCents == b.amountCents
                && (-1...4).contains(DateUtils.daysBetweenDateKeys(l.dateKey, b.dateKey))
                && CsvDuplicateDetection.isDirectionCompatibleForDuplicate(CsvDuplicateDetection.duplicateTypeOf(l), "", signedCentsOf(b))
        }
        var consumed = Set<Int>(), result: [LiveCaptureMerge] = []
        for bank in bankRows {
            let candidates = live.filter { !consumed.contains($0.id) && pairable($0, bank) }
            guard !candidates.isEmpty, let match = findLiveCaptureMatch(
                existingTransactions: candidates, consumedExistingIds: consumed, accountId: bank.accountId, dateKey: bank.dateKey,
                amountCents: bank.amountCents, signedCents: signedCentsOf(bank), candidateMerchants: [bank.merchantName],
                candidatePurpose: bank.rawPurpose) else { continue }
            if liveCaptureTextScore(match, [bank.merchantName], bank.rawPurpose) == 0 && bankRows.countOf({ pairable(match, $0) }) != 1 { continue }
            consumed.insert(match.id)
            let name = bank.merchantName.lowercased().hasPrefix("buchung (ohne") ? "" : bank.merchantName
            let merged = upgraded(match, bank.externalHash.orEmpty, name, bank.rawPurpose, bank.categoryId).copy {
                $0.fixedItemId = match.fixedItemId ?? bank.fixedItemId
                $0.isCategoryManual = match.isCategoryManual || bank.isCategoryManual
            }
            result.append(LiveCaptureMerge(live: match, bankRow: bank, merged: merged))
        }
        return result
    }
}
