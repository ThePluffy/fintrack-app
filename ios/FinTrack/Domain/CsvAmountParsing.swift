import Foundation

/// Values of a single row: signed amount, pending rows, PayPal currency conversions, and the statement balance.
enum CsvAmountParsing {
    static func extractSignedCents(_ cols: [String], _ amountCol: Int, _ debitCol: Int, _ creditCol: Int, _ decimalPoint: Bool = false) -> Int? {
        func value(_ col: Int) -> Int? {
            cols.at(col).flatMap { CurrencyUtils.parseEuroInputToCents($0, decimalPoint: decimalPoint) }.takeIf { $0 != 0 }
        }
        return value(amountCol) ?? value(debitCol).map { -abs($0) } ?? value(creditCol).map { abs($0) }
    }

    static func looksLikeAmountCell(_ raw: String) -> Bool {
        let t = raw.trimmed.replacing("\"", "")
        if t.isEmpty || DateUtils.parseDateStringToYearMonthAndDay(t) != nil { return false }
        return t.hasAny([",", "."]) && CurrencyUtils.parseEuroInputToCents(t) != nil
    }

    /// A pending bank row: status "vorgemerkt"/"pending", or no booking day but a value date.
    static func isPendingRow(_ cols: [String], _ statusCol: Int, _ typeCol: Int, _ dateCol: Int, _ valueDateCol: Int) -> Bool {
        let words = ["vorgemerkt", "vormerkung", "pending", "pdng", "nicht gebucht"]
        if cols.at(statusCol).orEmpty.lowercased().hasAny(words) || cols.at(typeCol).orEmpty.lowercased().hasAny(words) { return true }
        return valueDateCol >= 0 && valueDateCol != dateCol && cols.at(dateCol).isNullOrBlank && !cols.at(valueDateCol).isNullOrBlank
    }

    static func isPayPalCurrencyConversion(_ typeText: String) -> Bool { typeText.hasAny(["währungsumrechnung", "currency conversion"]) }

    /// Links the rows of one PayPal currency conversion: by transaction code, else by date and time.
    static func payPalConversionKey(_ cols: [String], _ codeCol: Int, _ dateCol: Int, _ timeCol: Int) -> String? {
        if let code = cols.at(codeCol)?.trimmed.nilIfBlank { return "code:\(code)" }
        let date = cols.at(dateCol).orEmpty.trimmed, time = cols.at(timeCol).orEmpty.trimmed
        return date.isNotBlank && time.isNotBlank ? "time:\(date)|\(time)" : nil
    }

    /// Balance after the latest row of the statement. The file may be sorted either way; with a currency column only
    /// euro rows count.
    static func findStatementBalance(
        _ records: [[String]], _ dataStartIdx: Int, _ headers: [String], _ dateCol: Int, slashMonthFirst: Bool = false
    ) -> StatementBalance? {
        let balanceCol = headers.firstIndexOrMinus1(CsvFormatDetection.isBalanceHeader)
        if balanceCol < 0 || dateCol < 0 { return nil }
        let currencyCol = CsvFormatDetection.findCurrencyColumn(headers)
        let rows = records.dropFirst(dataStartIdx).compactMap { cols -> StatementBalance? in
            if let cur = cols.at(currencyCol)?.trimmed.uppercased(), cur.isNotBlank, cur != "EUR" { return nil }
            guard let date = cols.at(dateCol).flatMap({ DateUtils.parseDateStringToYearMonthAndDay($0, monthFirst: slashMonthFirst) }),
                  let cents = cols.at(balanceCol)?.nilIfBlank.flatMap({ CurrencyUtils.parseEuroInputToCents($0) }) else { return nil }
            return StatementBalance(cents: cents, dateKey: DateUtils.makeDateKey(date.yearMonth, date.day))
        }
        guard let first = rows.first, let last = rows.last, let latestDay = rows.map(\.dateKey).max() else { return nil }
        let ofLatest = rows.filter { $0.dateKey == latestDay }
        return first.dateKey <= last.dateKey ? ofLatest.last : ofLatest.first
    }
}
