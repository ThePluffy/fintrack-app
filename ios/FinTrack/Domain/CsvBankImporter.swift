import Foundation

/// Bank CSV import: `parseCsv` turns a bank export into preview rows. The helpers live in the Csv* topic enums.
enum CsvBankImporter {
    /// From this many incoming PayPal payments of the same person on, "Freizeit & Sport" is suggested for them.
    static let PAYPAL_REPEAT_SENDER_MIN = 3

    private static let PDF_FILE_ERROR =
        "Du hast eine PDF-Datei gewählt. Bitte exportiere deine Umsätze als CSV-Datei (z. B. im Commerzbank Online-Banking unter „Umsätze → Exportieren → CSV“)."
    private static let TOO_FEW_ROWS_ERROR = "Die ausgewählte Datei enthält zu wenige Zeilen für einen CSV-Import."
    private static let NO_DATE_OR_AMOUNT_ERROR =
        "Datum- oder Betrag-Spalte konnte in dieser Datei nicht erkannt werden. Bitte prüfe, ob es ein gültiger CSV-Export (z. B. Commerzbank, PayPal oder Trade Republic) ist."

    static func parseCsv(
        csvContent: String, targetAccount: AccountEntity, allAccounts: [AccountEntity], categories: [CategoryEntity],
        rules: [MerchantRuleEntity], existingTransactions: [TransactionEntity], existingHashes: Set<String>,
        fixedItems: [FixedItemEntity] = [], matchLiveCaptures: Bool = true
    ) -> CsvParseResult {
        let content = csvContent.replacing("\u{FEFF}", "").trimmed
        if content.hasPrefix("%PDF-") { return failure(.generic, PDF_FILE_ERROR) }
        let records = CsvFormatDetection.parseCsvRecords(content, CsvFormatDetection.detectDelimiter(content))
            .filter { $0.contains(where: \.isNotBlank) }
        if records.count < 2 { return failure(.generic, TOO_FEW_ROWS_ERROR) }
        let columns = CsvFormatDetection.detectColumns(records)
        let format = CsvFormatDetection.detectFormat(columns.headers, content, targetAccount.name)
        if !columns.hasDateAndAmount { return failure(format, NO_DATE_OR_AMOUNT_ERROR) }

        let dataRows = Array(records.dropFirst(columns.dataStartIdx))
        let run = CsvImportRun(
            reader: CsvRowReader(columns, format, dataRows), dataRows: dataRows, targetAccount: targetAccount, allAccounts: allAccounts,
            categories: categories, rules: rules, existingTransactions: existingTransactions, existingHashes: existingHashes,
            fixedItems: fixedItems, matchLiveCaptures: matchLiveCaptures)
        // The row index in the records is part of the preview id
        for (i, cols) in dataRows.enumerated() { run.addRow(columns.dataStartIdx + i, cols) }
        return run.result(records)
    }

    private static func failure(_ format: BankCsvFormat, _ message: String) -> CsvParseResult {
        CsvParseResult(detectedFormat: format, items: [], skippedDuplicatesCount: 0, refundsCount: 0, errorMessage: message)
    }
}

private struct RowTexts {
    var typeText: String
    var txCode: String
    var descriptiveValues: [String]
    /// The descriptive texts joined; learned rules search it when the merchant name does not match.
    var descriptivePurpose: String
    /// Descriptive texts and type: what is stored as the booking's purpose.
    var fullRawPurpose: String
    var bestMerchantSource: String
    /// Merchant name cut out of the bank text, before refining; basis of the row hash.
    var baseName: String
    var merchant: String
    var hasRealMerchantText: Bool
}

private struct RowKind {
    var isInterest: Bool
    var merchant: String
    var isRefund: Bool
    var refundedExpense: TransactionEntity?
    var isCashWithdrawal: Bool
    var isCashDeposit: Bool
    var type: String
}

private struct DuplicateCheck {
    var isDuplicate: Bool
    var duplicateOf: TransactionEntity? = nil
    /// A live-captured booking the row confirms: it gets the bank data instead of a second booking.
    var upgradesLiveTx: TransactionEntity? = nil
}

private struct DayAmountKey: Hashable { var accountId: Int; var dateKey: Int; var cents: Int }

/// One import of one file: turns each row into a preview row and keeps what links the rows of a file.
private final class CsvImportRun {
    private let reader: CsvRowReader
    private let targetAccount: AccountEntity
    private let existingTransactions: [TransactionEntity]
    private let existingHashes: Set<String>
    private let matchLiveCaptures: Bool
    private let format: BankCsvFormat
    private let columns: CsvColumns
    private let categoryByName: [String: CategoryEntity]
    private let freizeitCategory: CategoryEntity?
    private let zinsenCategory: CategoryEntity?
    private let isPayPalImport: Bool
    private let isCommerzbank: Bool
    private let interestAccountName: String
    private let manualCandidates: [TransactionEntity]
    private let accountById: [Int: AccountEntity]
    private let primaryCashAccount: AccountEntity?
    private let activeFixedItems: [FixedItemEntity]
    private let existingTxByHash: [String: TransactionEntity]
    private var existingImportedByBucket: [DayAmountKey: [TransactionEntity]] = [:]
    private let liveCaptureCandidates: [TransactionEntity]
    private let compiledRules: [CsvMerchantRuleMatching.CompiledRule]
    private var rowsNamingLiveCapture: [Int: Set<Int>] = [:]

    private var seenHashesInFile = Set<String>()
    // Identical (date + amount + merchant) rows of one file are real repeated purchases, not duplicates
    private var occurrencesByBasisInFile: [String: Int] = [:]
    private var consumedExistingTxIds = Set<Int>()
    private var matchedManualIds = Set<Int>()
    private var previews: [ImportPreviewItem] = []
    private var dupCount = 0, refundCount = 0, reconciledCount = 0, unreadableRows = 0, pendingRows = 0

    init(reader: CsvRowReader, dataRows: [[String]], targetAccount: AccountEntity, allAccounts: [AccountEntity], categories: [CategoryEntity],
         rules: [MerchantRuleEntity], existingTransactions: [TransactionEntity], existingHashes: Set<String>, fixedItems: [FixedItemEntity],
         matchLiveCaptures: Bool) {
        self.reader = reader
        self.targetAccount = targetAccount
        self.existingTransactions = existingTransactions
        self.existingHashes = existingHashes
        self.matchLiveCaptures = matchLiveCaptures
        format = reader.format
        columns = reader.columns
        categoryByName = categories.associateBy { $0.name.lowercased() }
        freizeitCategory = categories.first { $0.name.containsIgnoreCase("freizeit") }
        zinsenCategory = categories.first { $0.name.equalsIgnoreCase("Zinsen") } ?? categories.first { $0.name.containsIgnoreCase("zins") }
            ?? categories.first { $0.name.equalsIgnoreCase("Einkommen") }
        isPayPalImport = format == .paypal || targetAccount.name.containsIgnoreCase("paypal")
        isCommerzbank = format == .commerzbank || targetAccount.name.containsIgnoreCase("commerz")
        // Trade Republic interest is recognised by the account name: a TR export counts in any account
        interestAccountName = format == .tradeRepublic && !targetAccount.name.containsIgnoreCase("trade republic")
            ? "\(targetAccount.name) Trade Republic" : targetAccount.name
        // A hidden manual booking would swallow the real one: it stays hidden and the payment is counted nowhere
        manualCandidates = existingTransactions.filter { $0.externalHash.isNullOrBlank && !$0.isAutoGeneratedFixed && !$0.isHidden }
        accountById = (allAccounts + [targetAccount]).associateBy(\.id)
        primaryCashAccount = CashDepositMatcher.findCashAccount(allAccounts + [targetAccount])
        activeFixedItems = fixedItems.filter(\.isActive)
        existingTxByHash = existingTransactions.filter { !$0.externalHash.isNullOrBlank }.associateBy { $0.externalHash! }
        liveCaptureCandidates = existingTransactions.filter {
            $0.accountId == targetAccount.id && !$0.isHidden && CsvLiveCaptureMatching.isLiveCapture($0)
        }
        compiledRules = CsvMerchantRuleMatching.compileMerchantRules(rules)
        // Also under the original pre-offset or pre-split bank amount
        for tx in existingTransactions where !tx.isAutoGeneratedFixed && !tx.externalHash.isNullOrBlank {
            existingImportedByBucket[DayAmountKey(accountId: tx.accountId, dateKey: tx.dateKey, cents: tx.amountCents), default: []].append(tx)
            if let orig = CashDepositMatcher.originalBankAmountCents(tx), orig != tx.amountCents {
                existingImportedByBucket[DayAmountKey(accountId: tx.accountId, dateKey: tx.dateKey, cents: orig), default: []].append(tx)
            }
        }
        if matchLiveCaptures && !liveCaptureCandidates.isEmpty { rowsNamingLiveCapture = liveCapturesNamedIn(dataRows) }
    }

    func addRow(_ index: Int, _ cols: [String]) {
        switch reader.read(cols) {
        case .ignored: break
        case .unreadable: unreadableRows += 1
        case .pending: pendingRows += 1
        case .booking(let row): previews.append(preview(index, row))
        }
    }

    func result(_ records: [[String]]) -> CsvParseResult {
        let items = suggestFreizeitForRepeatSenders(previews)
        var r = CsvParseResult(
            detectedFormat: format, items: items, skippedDuplicatesCount: dupCount, refundsCount: refundCount,
            reconciledManualCount: reconciledCount, unreadableRowsCount: unreadableRows, pendingRowsCount: pendingRows)
        if items.isEmpty {
            r.errorMessage = pendingRows > 0 && unreadableRows == 0 && dupCount == 0
                ? "Die Datei enthält nur vorgemerkte Umsätze (\(pendingRows)). Sie werden übernommen, sobald die Bank sie gebucht hat."
                : "Keine Buchungszeilen in der Datei erkannt. Prüfe, ob die CSV-Datei Umsätze mit Datum und Betrag enthält."
        } else if columns.hasExplicitHeader {
            r.statementBalance = CsvAmountParsing.findStatementBalance(
                records, columns.dataStartIdx, columns.headers, columns.date, slashMonthFirst: reader.slashMonthFirst)
        }
        return r
    }

    private func preview(_ index: Int, _ row: CsvBookingRow) -> ImportPreviewItem {
        let dateKey = row.dateKey, absCents = abs(row.signedCents)
        let texts = readTexts(row.cols)
        let kind = classify(texts, row.signedCents, absCents, dateKey)
        let hash = rowHash(texts, kind.isInterest, dateKey, row.signedCents)
        let (byMerchant, rule) = matchRule(texts, kind)
        let isCash = kind.isCashDeposit || kind.isCashWithdrawal
        let generic = !kind.isInterest && !isCash && !texts.hasRealMerchantText && rule == nil
        let display = displayMerchant(texts, kind, byMerchant, rule)

        let dup = checkDuplicate(index, hash, texts, kind, dateKey, absCents, row.signedCents, display)
        if dup.isDuplicate { dupCount += 1 }
        if kind.isRefund && !dup.isDuplicate { refundCount += 1 }

        let fixed = !kind.isInterest && (kind.type == TransactionType.EXPENSE || kind.type == TransactionType.INCOME)
            ? CsvFixedItemMatching.findBestFixedItemMatch(kind.type, display, texts.fullRawPurpose, absCents, rule, activeFixedItems) : nil
        let replaced = dup.isDuplicate ? nil
            : CsvFixedItemMatching.findMatchingAutoFixedPlaceholder(existingTransactions, fixed?.id, row.yearMonth, kind.type)
        // A generic name ("Kartenzahlung") would pair with any manual booking; cash rows pair by their own rules
        let manual = !dup.isDuplicate && (!generic || isCash) ? reconcileWithManualBooking(display, texts, absCents, kind, dateKey) : nil
        let categoryId = resolveCategory(kind, manual, rule, fixed, display, texts)
        return ImportPreviewItem(
            id: "\(index)_\(hash)", merchantName: display, rawPurpose: texts.fullRawPurpose, amountCents: absCents, type: kind.type,
            yearMonth: row.yearMonth, dayOfMonth: row.dayOfMonth, dateKey: dateKey, accountId: targetAccount.id, categoryId: categoryId,
            externalHash: hash, isDuplicate: dup.isDuplicate, isRefundDetected: kind.isRefund,
            needsCategoryReview: kind.type != TransactionType.TRANSFER && categoryId == nil, reconcileTargetTxId: manual?.id,
            reconcilePreviousAmountCents: manual.map { CashDepositMatcher.originalBankAmountCents($0) ?? $0.amountCents },
            reconcilePreviousMerchant: manual?.merchantName, rawCsvDetails: reader.rawDetails(row.cols), hasGenericMerchantName: generic,
            linkedRefundTxId: kind.refundedExpense?.id, linkedFixedItemId: fixed?.id, linkedFixedItemTitle: fixed?.title,
            replacesAutoFixedTxId: replaced?.id, transferAccountId: kind.isCashWithdrawal ? cashWithdrawalTarget() : nil,
            upgradesLiveTxId: dup.upgradesLiveTx?.id, duplicateOfTxId: dup.duplicateOf?.id)
    }

    private func readTexts(_ cols: [String]) -> RowTexts {
        let typeText = reader.typeText(cols), values = reader.descriptiveValues(cols)
        // Pick the best non-technical merchant text across all descriptive columns before falling back to the type
        let merchantTexts = values.filter { !MerchantNameExtractor.isGenericTechnicalLabel($0) }
        let best = merchantTexts.first.orEmpty
        let base = best.isBlank ? "" : MerchantNameExtractor.extractBaseName(
            merchantTexts.filter(\.isNotBlank).joined(separator: " · "), best)
        let merchant = base.isBlank ? "" : MerchantNameRefiner.refine(base, best)
        return RowTexts(
            typeText: typeText, txCode: reader.txCode(cols), descriptiveValues: values, descriptivePurpose: values.joined(separator: " · "),
            fullRawPurpose: (values + [typeText]).filter(\.isNotBlank).distinct().joined(separator: " · "), bestMerchantSource: best,
            baseName: base, merchant: merchant,
            hasRealMerchantText: merchant.isNotBlank && !MerchantNameExtractor.isGenericTechnicalLabel(merchant))
    }

    private func classify(_ texts: RowTexts, _ signedCents: Int, _ absCents: Int, _ dateKey: Int) -> RowKind {
        let isInterest = MerchantNameExtractor.isTradeRepublicInterest(
            interestAccountName, texts.merchant.ifBlank(texts.typeText), texts.fullRawPurpose, signedCents)
        let merchant = isInterest ? "Zinsen" : texts.merchant
        // Only Amazon or AliExpress refunds are detected automatically; everything else stays income
        let isRefund = !isInterest && signedCents > 0 && MerchantNameExtractor.isAutoRefundMerchant(merchant, texts.fullRawPurpose)
        let cashText = merchant.ifBlank(texts.typeText)
        let isWithdrawal = !isInterest && !isRefund && signedCents < 0 && !CashDepositMatcher.isCashAccount(targetAccount)
            && CsvCashAndManualMatching.isBankCashWithdrawal(cashText, texts.fullRawPurpose, isCommerzbank: isCommerzbank, signedCents: signedCents)
        let type = isInterest ? TransactionType.INCOME : isRefund ? TransactionType.REFUND : isWithdrawal ? TransactionType.TRANSFER
            : signedCents < 0 ? TransactionType.EXPENSE : TransactionType.INCOME
        return RowKind(
            isInterest: isInterest, merchant: merchant, isRefund: isRefund,
            refundedExpense: isRefund && texts.hasRealMerchantText ? findRefundedExpense(merchant, absCents, dateKey) : nil,
            isCashWithdrawal: isWithdrawal,
            isCashDeposit: CsvCashAndManualMatching.isBankCashDeposit(cashText, texts.fullRawPurpose, isCommerzbank: isCommerzbank, txType: type),
            type: type)
    }

    /// The latest earlier purchase at the same merchant that is at least as large as the refund.
    private func findRefundedExpense(_ merchant: String, _ absCents: Int, _ dateKey: Int) -> TransactionEntity? {
        existingTransactions.filter {
            $0.type == TransactionType.EXPENSE && !$0.isAutoGeneratedFixed && $0.amountCents >= absCents && $0.dateKey <= dateKey
                && $0.merchantName.equalsIgnoreCase(merchant)
        }.maxBy(\.dateKey)
    }

    /// The cash account an ATM withdrawal moves the money to; a placeholder id creates one on import.
    private func cashWithdrawalTarget() -> Int {
        (primaryCashAccount?.id).takeIf { $0 != targetAccount.id } ?? CashDepositMatcher.AUTO_CREATE_CASH_ACCOUNT_ID
    }

    /// Deterministic hash that prevents a double import; byte-identical with the Android app.
    private func rowHash(_ texts: RowTexts, _ isInterest: Bool, _ dateKey: Int, _ signedCents: Int) -> String {
        if texts.txCode.isNotBlank { return CsvDuplicateDetection.sha256Short(txCodeHashBasis(format, texts.txCode)) }
        let merchantBasis = (isInterest ? "zinsen" : texts.baseName.ifBlank(texts.typeText)).lowercased()
        let basis = "\(targetAccount.id)_\(dateKey)_\(signedCents)_\(merchantBasis)"
        let n = (occurrencesByBasisInFile[basis] ?? 0) + 1
        occurrencesByBasisInFile[basis] = n
        return CsvDuplicateDetection.sha256Short(n == 1 ? basis : "\(basis)#\(n)")
    }
    private func txCodeHashBasis(_ f: BankCsvFormat, _ code: String) -> String { "\(f.name)_\(targetAccount.id)_\(code)" }

    private func matchRule(_ texts: RowTexts, _ kind: RowKind) -> (byMerchant: MerchantRuleEntity?, rule: MerchantRuleEntity?) {
        typealias R = CsvMerchantRuleMatching
        var by = R.findRuleInMerchant(compiledRules, kind.merchant)
        // Older rules still contain the longer bank name, hence the second try with the base name
        if by == nil && texts.baseName.isNotBlank && !kind.isInterest { by = R.findRuleInMerchant(compiledRules, texts.baseName) }
        return (by, by ?? R.findRuleInPurpose(compiledRules, texts.descriptivePurpose))
    }

    private func displayMerchant(_ texts: RowTexts, _ kind: RowKind, _ byMerchant: MerchantRuleEntity?, _ rule: MerchantRuleEntity?) -> String {
        if kind.isInterest { return "Zinsen" }
        // A rule found only in the purpose may rename a real merchant only if the names belong together
        let o = (rule?.displayNameOverride).orEmpty.trimmed
        if o.isNotBlank && (!texts.hasRealMerchantText || byMerchant != nil || o.containsIgnoreCase(kind.merchant) || kind.merchant.containsIgnoreCase(o)) {
            return kind.merchant == MerchantNameRefiner.refine(o) ? kind.merchant : o
        }
        if kind.isCashWithdrawal { return "Geld abheben" }
        if texts.hasRealMerchantText { return kind.merchant }
        if kind.isCashDeposit { return "Bargeldeinzahlung" }
        return MerchantNameExtractor.friendlyLabelForTechnicalType(texts.typeText.ifBlank(texts.descriptiveValues.first.orEmpty), kind.isRefund)
    }

    /// Duplicate detection in tiers; each stored booking is matched to at most one row.
    private func checkDuplicate(
        _ index: Int, _ hash: String, _ texts: RowTexts, _ kind: RowKind, _ dateKey: Int, _ absCents: Int, _ signedCents: Int, _ display: String
    ) -> DuplicateCheck {
        // Tier 1: exact hash match (including cross-format txCode hashes and duplicates within the same file)
        let stored = findStoredHash(hash, texts.txCode)
        if stored != nil || !seenHashesInFile.insert(hash).inserted {
            let tx = stored.flatMap { existingTxByHash[$0] }
            if let tx { consumedExistingTxIds.insert(tx.id) }
            return DuplicateCheck(isDuplicate: true, duplicateOf: tx)
        }
        // Tier 2a: a booking captured live from a push notification on Android (comes with a backup)
        if matchLiveCaptures, let live = CsvLiveCaptureMatching.findLiveCaptureMatch(
            existingTransactions: liveCaptureCandidates, consumedExistingIds: consumedExistingTxIds, accountId: targetAccount.id, dateKey: dateKey,
            amountCents: absCents, signedCents: signedCents, candidateMerchants: [display, kind.merchant, texts.bestMerchantSource],
            candidatePurpose: texts.fullRawPurpose, reservedForTextMatchIds: Set(rowsNamingLiveCapture.keys),
            namedOnlyByThisRowIds: Set(rowsNamingLiveCapture.filter { $0.value == [index] }.keys)) {
            consumedExistingTxIds.insert(live.id)
            return DuplicateCheck(isDuplicate: true, duplicateOf: live, upgradesLiveTx: live)
        }
        // Tier 2b: content match against already imported bookings on the same account and day
        guard let dup = CsvDuplicateDetection.findMatchingExistingDuplicate(
            existingTransactions: existingImportedByBucket[DayAmountKey(accountId: targetAccount.id, dateKey: dateKey, cents: absCents)] ?? [],
            consumedExistingIds: consumedExistingTxIds, accountId: targetAccount.id, dateKey: dateKey, amountCents: absCents,
            signedCents: signedCents, candidateMerchant: display, candidatePreliminaryMerchant: kind.merchant,
            candidatePurpose: texts.fullRawPurpose, candidateType: kind.type, isInterest: kind.isInterest)
        else { return DuplicateCheck(isDuplicate: false) }
        consumedExistingTxIds.insert(dup.id)
        return DuplicateCheck(isDuplicate: true, duplicateOf: dup, upgradesLiveTx: CsvLiveCaptureMatching.isLiveCapture(dup) ? dup : nil)
    }

    /// The stored hash this row repeats: its own, or the txCode hash an import as another bank format would have made.
    private func findStoredHash(_ hash: String, _ txCode: String) -> String? {
        if existingHashes.contains(hash) { return hash }
        if txCode.isBlank { return nil }
        return [BankCsvFormat.commerzbank, .paypal, .tradeRepublic, .generic]
            .map { CsvDuplicateDetection.sha256Short(txCodeHashBasis($0, txCode)) }.first(where: existingHashes.contains)
    }

    private func reconcileWithManualBooking(_ display: String, _ texts: RowTexts, _ absCents: Int, _ kind: RowKind, _ dateKey: Int) -> TransactionEntity? {
        guard let match = CsvCashAndManualMatching.findBestManualReconciliationMatch(
            candidates: manualCandidates, alreadyMatchedIds: matchedManualIds, merchantName: display, rawPurpose: texts.fullRawPurpose,
            amountCents: absCents, txType: kind.type, dateKey: dateKey, accountId: targetAccount.id, accountById: accountById,
            isCashDeposit: kind.isCashDeposit, isCashWithdrawal: kind.isCashWithdrawal) else { return nil }
        matchedManualIds.insert(match.id)
        reconciledCount += 1
        return match
    }

    /// Category in priority order; transfers have none. Without any source it is guessed from the merchant.
    private func resolveCategory(
        _ kind: RowKind, _ manual: TransactionEntity?, _ rule: MerchantRuleEntity?, _ fixed: FixedItemEntity?, _ display: String, _ texts: RowTexts
    ) -> Int? {
        if kind.type == TransactionType.TRANSFER { return nil }
        if kind.isInterest { return zinsenCategory?.id }
        if let c = manual?.categoryId ?? kind.refundedExpense?.categoryId { return c }
        if let rule, rule.categoryId > 0 { return rule.categoryId }
        if let c = fixed?.categoryId { return c }
        return MerchantNameExtractor.guessCategoryName(display, texts.fullRawPurpose).flatMap { categoryByName[$0.lowercased()]?.id }
    }

    /// Money a person sent repeatedly via PayPal is suggested as "Freizeit & Sport", still marked for review.
    private func suggestFreizeitForRepeatSenders(_ previews: [ImportPreviewItem]) -> [ImportPreviewItem] {
        guard isPayPalImport, let freizeitCategory else { return previews }
        var counts: [String: Int] = [:]
        for t in existingTransactions where t.accountId == targetAccount.id && t.type == TransactionType.INCOME
            && !MerchantNameExtractor.isGenericTechnicalLabel(t.merchantName) { counts[t.merchantName.trimmed.lowercased(), default: 0] += 1 }
        for p in previews where !p.isDuplicate && p.type == TransactionType.INCOME && !p.hasGenericMerchantName {
            counts[p.merchantName.trimmed.lowercased(), default: 0] += 1
        }
        return previews.map { item in
            let key = item.merchantName.trimmed.lowercased()
            // Only a fallback: a category from a rule or a reconciled manual booking is the user's choice
            let suggest = item.type == TransactionType.INCOME && item.categoryId == nil && !item.hasGenericMerchantName
                && !item.isRefundDetected && item.linkedFixedItemId == nil && key.isNotBlank
                && (counts[key] ?? 0) >= CsvBankImporter.PAYPAL_REPEAT_SENDER_MIN
            return suggest ? item.copy { $0.categoryId = freizeitCategory.id; $0.needsCategoryReview = true } : item
        }
    }

    /// Live bookings that some row of the file names by shop, with the record indices of these rows.
    private func liveCapturesNamedIn(_ dataRows: [[String]]) -> [Int: Set<Int>] {
        var out: [Int: Set<Int>] = [:]
        for (i, cols) in dataRows.enumerated() where cols.count > columns.date {
            guard let date = reader.date(cols), let cents = reader.amountCents(cols) else { continue }
            let signed = reader.applySignColumn(cols, cents), key = DateUtils.makeDateKey(date.yearMonth, date.day)
            let texts = reader.descriptiveValues(cols)
            let purpose = (texts + [reader.typeText(cols)]).filter(\.isNotBlank).joined(separator: " · ")
            for live in liveCaptureCandidates
                where CsvLiveCaptureMatching.isLiveCaptureWindowMatch(live, targetAccount.id, key, abs(signed), signed)
                && CsvLiveCaptureMatching.liveCaptureTextScore(live, texts, purpose) > 0 {
                out[live.id, default: []].insert(columns.dataStartIdx + i)
            }
        }
        return out
    }
}
