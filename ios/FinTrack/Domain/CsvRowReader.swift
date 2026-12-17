import Foundation

/// A booking row with its date and its signed euro amount (negative = money left the account).
struct CsvBookingRow {
    var cols: [String]
    var yearMonth: String
    var dayOfMonth: Int
    var signedCents: Int
    var dateKey: Int { DateUtils.makeDateKey(yearMonth, dayOfMonth) }
}

enum CsvRow {
    /// Not a booking and not worth a hint: zero amount, PayPal bookkeeping, footer text, foreign money without euro.
    case ignored
    /// Looks like a booking (has numbers) but its date or amount cannot be read.
    case unreadable
    /// Not booked yet ("vorgemerkt"): the bank books it later with its own row.
    case pending
    case booking(CsvBookingRow)
}

/// Reads the values of the data rows of one file. Column layout, number style, date style and PayPal's currency
/// conversions are decided once for the whole file.
final class CsvRowReader {
    let columns: CsvColumns
    let format: BankCsvFormat
    private let dotDecimal: Bool
    let slashMonthFirst: Bool
    private let currencyCol: Int
    private var payPalEuroConversions: [String: Int] = [:]

    init(_ columns: CsvColumns, _ format: BankCsvFormat, _ dataRows: [[String]]) {
        self.columns = columns
        self.format = format
        dotDecimal = CurrencyUtils.usesDecimalPoint(
            dataRows.prefix(200).flatMap { r in [columns.amount, columns.debit, columns.credit].compactMap { r.at($0) } })
        slashMonthFirst = DateUtils.slashDatesAreMonthFirst(dataRows.compactMap { $0.at(columns.date) })
        currencyCol = format == .paypal ? CsvFormatDetection.findCurrencyColumn(columns.headers) : -1
        collectPayPalEuroConversions(dataRows)
    }

    func read(_ cols: [String]) -> CsvRow {
        if cols.count <= columns.date {
            // Footer lines have no amount either; only rows with some number count as unreadable
            return cols.contains { $0.contains(where: \.isNumber) } ? .unreadable : .ignored
        }
        if format == .paypal {
            if isPayPalBookkeepingRow(cols) { return .ignored }
        } else if CsvAmountParsing.isPendingRow(cols, columns.status, columns.type, columns.date, columns.valueDate) {
            // Importing a pending row now would count the payment twice
            return .pending
        }
        guard let date = date(cols), let cents = amountCents(cols) else { return .unreadable }
        guard cents != 0, let euro = euroCents(cols, cents) else { return .ignored }
        return .booking(CsvBookingRow(cols: cols, yearMonth: date.yearMonth, dayOfMonth: date.day, signedCents: applySignColumn(cols, euro)))
    }

    /// Booking day; the value date when the booking day is blank.
    func date(_ cols: [String]) -> (yearMonth: String, day: Int)? {
        guard let cell = cols.at(columns.date) else { return nil }
        return DateUtils.parseDateStringToYearMonthAndDay(cell.ifBlank(cols.at(columns.valueDate).orEmpty), monthFirst: slashMonthFirst)
    }
    func amountCents(_ cols: [String]) -> Int? {
        CsvAmountParsing.extractSignedCents(cols, columns.amount, columns.debit, columns.credit, dotDecimal)
    }
    /// Applies an explicit Soll/Haben or direction column, if the file has one.
    func applySignColumn(_ cols: [String], _ cents: Int) -> Int {
        guard let sh = cols.at(columns.sign)?.trimmed.lowercased() else { return cents }
        if ["s", "soll", "d", "-", "out", "outbound", "debit"].contains(sh) && cents > 0 { return -cents }
        if ["h", "haben", "c", "+", "in", "inbound", "credit"].contains(sh) && cents < 0 { return -cents }
        return cents
    }
    func typeText(_ cols: [String]) -> String { cols.at(columns.type).orEmpty.trimmed }
    /// The bank's id of the booking; "NOTPROVIDED" counts as none.
    func txCode(_ cols: [String]) -> String {
        let c = cols.at(columns.txCode).orEmpty.trimmed
        return c.equalsIgnoreCase("NOTPROVIDED") ? "" : c
    }
    /// The non-blank descriptive texts of the row, most important column first, without repeats.
    func descriptiveValues(_ cols: [String]) -> [String] {
        columns.orderedText.compactMap { cols.at($0).map { CsvFormatDetection.whitespaceRegex.replace($0, " ").trimmed } }
            .filter(\.isNotBlank).distinct()
    }
    func rawDetails(_ cols: [String]) -> String { CsvFormatDetection.buildRawCsvDetails(columns.rawHeaders, cols) }

    /// PayPal pending/canceled/authorization/bank-funding rows would import a payment twice.
    private func isPayPalBookkeepingRow(_ cols: [String]) -> Bool {
        if cols.at(columns.status).orEmpty.lowercased().hasAny(["storniert", "abgelehnt", "ausstehend", "autorisierung"]) { return true }
        let type = cols.at(columns.type).orEmpty.lowercased()
        return type.hasAny(["autorisierung", "bankeinzug", "einbehaltung"]) || CsvAmountParsing.isPayPalCurrencyConversion(type)
    }

    /// A PayPal row in a foreign currency counts with the euro amount of its conversion; without one nothing left
    /// the euro account.
    private func euroCents(_ cols: [String], _ signedCents: Int) -> Int? {
        if currencyCol < 0 { return signedCents }
        let currency = cols.at(currencyCol).orEmpty.trimmed.uppercased()
        if currency.isBlank || currency == "EUR" { return signedCents }
        let keys = [
            CsvAmountParsing.payPalConversionKey(cols, columns.txCode, columns.date, -1),
            CsvAmountParsing.payPalConversionKey(cols, -1, columns.date, columns.payPalTime),
        ].compactMap { $0 }
        guard let euro = keys.lazy.compactMap({ self.payPalEuroConversions[$0] }).first else { return nil }
        return signedCents < 0 ? -abs(euro) : abs(euro)
    }
    private func collectPayPalEuroConversions(_ dataRows: [[String]]) {
        if currencyCol < 0 || columns.type < 0 { return }
        for cols in dataRows {
            guard CsvAmountParsing.isPayPalCurrencyConversion(cols.at(columns.type).orEmpty.lowercased()),
                  cols.at(currencyCol)?.trimmed.uppercased() == "EUR",
                  let key = CsvAmountParsing.payPalConversionKey(cols, columns.payPalRelatedCode, columns.date, columns.payPalTime),
                  let cents = amountCents(cols) else { continue }
            payPalEuroConversions[key] = cents
        }
    }
}
