import Foundation

/// Reading the file structure: delimiter, RFC-4180 records, header and column detection, and the bank format.
enum CsvFormatDetection {
    // Everything works on unicode scalars: Swift treats "\r\n" as one Character
    static func detectDelimiter(_ content: String) -> Character {
        var semi = 0, comma = 0, tab = 0
        for line in content.kLines().lazy.filter(\.isNotBlank).prefix(12) {
            semi += countOutsideQuotes(line, ";")
            comma += countOutsideQuotes(line, ",")
            tab += countOutsideQuotes(line, "\t")
        }
        if semi >= comma && semi >= tab && semi > 0 { return ";" }
        return tab > comma && tab > 0 ? "\t" : ","
    }

    private static func countOutsideQuotes(_ text: String, _ ch: Unicode.Scalar) -> Int {
        let line = Array(text.unicodeScalars)
        // A quote opens a quoted field only at the start of a field (RFC 4180)
        var inQuotes = false, atFieldStart = true, count = 0, i = 0
        while i < line.count {
            let c = line[i]
            if inQuotes {
                if c == "\"" { if i + 1 < line.count && line[i + 1] == "\"" { i += 1 } else { inQuotes = false } }
            } else if c == "\"" && atFieldStart {
                inQuotes = true
                atFieldStart = false
            } else if c == ";" || c == "," || c == "\t" {
                if c == ch { count += 1 }
                atFieldStart = true
            } else if !c.properties.isWhitespace {
                atFieldStart = false
            }
            i += 1
        }
        return count
    }

    /// RFC-4180 record parser: quoted fields with line breaks, escaped quotes, CRLF/LF/CR line endings.
    static func parseCsvRecords(_ content: String, _ delimiter: Character) -> [[String]] {
        let text = Array(content.unicodeScalars), delim = delimiter.unicodeScalars.first!
        var records: [[String]] = [], row: [String] = [], cell = String.UnicodeScalarView()
        var inQuotes = false, cellBlank = true, i = 0
        func take() -> String { defer { cell = .init(); cellBlank = true }; return String(cell).trimmed }
        func endRow() { row.append(take()); records.append(row); row = [] }
        while i < text.count {
            let c = text[i]
            if inQuotes {
                if c == "\"" {
                    if i + 1 < text.count && text[i + 1] == "\"" { cell.append(c); cellBlank = false; i += 1 } else { inQuotes = false }
                } else {
                    cell.append(c)
                    if !c.properties.isWhitespace { cellBlank = false }
                }
            } else if c == "\"" && cellBlank {
                // A single quote inside a name must not swallow the following delimiters
                cell = .init()
                inQuotes = true
            } else if c == delim {
                row.append(take())
            } else if c == "\r" {
                if i + 1 < text.count && text[i + 1] == "\n" { i += 1 }
                endRow()
            } else if c == "\n" {
                endRow()
            } else {
                cell.append(c)
                if !c.properties.isWhitespace { cellBlank = false }
            }
            i += 1
        }
        if !cell.isEmpty || !row.isEmpty { endRow() }
        return records
    }

    /// Where each value sits in the rows. The header is the first row with a date and an amount header; without one
    /// the columns are guessed from the content.
    static func detectColumns(_ records: [[String]]) -> CsvColumns {
        let headerIdx = records.firstIndexOrMinus1(isHeaderRow)
        let explicit = headerIdx >= 0
        let rawHeaders = explicit ? records[headerIdx].map { $0.trimmed.replacing("\"", "").replacing("\u{FEFF}", "") } : []
        let start = explicit ? headerIdx + 1 : 0
        let dataRows = Array(records.dropFirst(start))
        var columns = columnsFromHeaders(rawHeaders, explicit, start)
        if !columns.hasDateAndAmount { columns = guessColumnsFromContent(columns, Array(dataRows.prefix(15))) }
        // A debit/credit column without a header (e.g. Volksbank "S"/"H") is found by its content
        if columns.sign < 0 { columns.sign = findSignColumnByContent(columns, Array(dataRows.prefix(50))) }
        columns.orderedText = orderedTextColumns(columns)
        return columns
    }

    private static func isHeaderRow(_ row: [String]) -> Bool {
        let cells = row.map(normalizeHeader)
        return cells.contains(where: isDateHeader) && cells.contains { isAmountHeader($0) || isDebitHeader($0) || isCreditHeader($0) }
    }

    private static func columnsFromHeaders(_ rawHeaders: [String], _ explicit: Bool, _ start: Int) -> CsvColumns {
        let headers = rawHeaders.map(normalizeHeader)
        func idx(_ p: (String) -> Bool) -> Int { headers.firstIndexOrMinus1(p) }
        return CsvColumns(
            hasExplicitHeader: explicit, rawHeaders: rawHeaders, headers: headers, dataStartIdx: start,
            date: findDateColumn(headers),
            valueDate: idx { $0.hasAny(["wertstellung", "valuta"]) },
            amount: findAmountColumn(headers),
            debit: idx(isDebitHeader), credit: idx(isCreditHeader),
            name: findNameColumn(headers), purpose: findPurposeColumn(headers), type: findTypeColumn(headers),
            status: idx { $0 == "status" || $0 == "state" },
            // Only real per-booking ids: a "Mandatsreferenz" is the same for every debit of a creditor
            txCode: idx { $0.hasAny(["transaktionscode", "transaction id", "transaction_id"]) || ["referenz", "id", "tx_id"].contains($0) },
            sign: idx { ["soll/haben", "s/h", "vorzeichen", "direction"].contains($0) },
            payPalTime: idx { $0 == "uhrzeit" || $0 == "time" },
            payPalRelatedCode: idx { $0.hasAny(["zugehörig", "zugehoerig", "reference txn"]) })
    }

    private static func guessColumnsFromContent(_ columns: CsvColumns, _ sample: [[String]]) -> CsvColumns {
        let maxCols = sample.map(\.count).max() ?? 0
        // The column that holds a date / an amount in most sample rows, not the first one with a single hit
        func bestColumn(_ exclude: Int, _ hit: (String) -> Bool) -> Int {
            let counts = (0..<maxCols).filter { $0 != exclude }.map { col in (col, sample.countOf { col < $0.count && hit($0[col]) }) }
            guard let best = counts.maxBy({ $0.1 }), best.1 >= 1 else { return -1 }
            return best.0
        }
        var c = columns
        if c.date < 0 { c.date = bestColumn(-1) { DateUtils.parseDateStringToYearMonthAndDay($0) != nil } }
        if !columns.hasAmount { c.amount = bestColumn(c.date, CsvAmountParsing.looksLikeAmountCell) }
        if c.purpose < 0 {
            c.purpose = (0..<maxCols).maxBy { col in
                col == c.date || col == c.amount || col == c.type ? 0 : sample.sumOf { $0.at(col)?.kLength ?? 0 }
            } ?? -1
        }
        return c
    }

    private static func findSignColumnByContent(_ c: CsvColumns, _ sample: [[String]]) -> Int {
        (0..<(sample.map(\.count).max() ?? 0)).first { col in
            if col == c.date || col == c.amount || col == c.type { return false }
            let vals = sample.compactMap { $0.at(col)?.trimmed.uppercased() }.filter { !$0.isEmpty }
            return vals.count >= 2 && vals.allSatisfy { $0 == "S" || $0 == "H" }
        } ?? -1
    }

    /// All descriptive text columns, most important first.
    private static func orderedTextColumns(_ c: CsvColumns) -> [Int] {
        if !c.hasExplicitHeader { return [c.name, c.purpose].filter { $0 >= 0 }.distinct() }
        return findOrderedDescriptiveTextColumns(
            c.headers, [c.date, c.amount, c.debit, c.credit, c.type, c.status, c.txCode, c.sign], c.name, c.purpose)
    }

    static func normalizeHeader(_ raw: String) -> String {
        whitespaceRegex.replace(raw.trimmed.replacing("\"", "").replacing("\u{FEFF}", ""), " ").lowercased()
    }
    private static func isDateHeader(_ h: String) -> Bool {
        h.hasAny(["buchungstag", "datum", "date", "wertstellung"]) || ["timestamp", "valuta", "zeitpunkt"].contains(h)
    }
    private static func isAmountHeader(_ h: String) -> Bool {
        if h.hasAny(["wertstellung", "saldo", "balance"]) { return false }
        return h.hasAny(["betrag", "umsatz in", "amount"]) || ["brutto", "netto", "umsatz", "wert", "value", "total", "gesamt"].contains(h)
    }
    private static func isDebitHeader(_ h: String) -> Bool {
        if h.hasAny(["saldo", "balance"]) { return false }
        return h.hasAny(["sollbetrag", "zahlungsausgang", "money out"])
            || ["soll", "ausgabe", "ausgaben", "ausgang", "out", "debit", "belastung", "abgang"].contains(h)
    }
    private static func isCreditHeader(_ h: String) -> Bool {
        if h.hasAny(["saldo", "balance"]) { return false }
        return h.hasAny(["habenbetrag", "zahlungseingang", "money in"])
            || ["haben", "einnahme", "einnahmen", "eingang", "in", "credit", "gutschrift", "zugang"].contains(h)
    }
    private static func firstOf(_ headers: [String], _ tests: [(String) -> Bool]) -> Int {
        for t in tests { if let i = headers.firstIndex(where: t) { return i } }
        return -1
    }
    private static func findDateColumn(_ headers: [String]) -> Int {
        firstOf(headers, [{ $0.hasAny(["buchungstag", "buchungsdatum"]) }, { ["datum", "date", "timestamp"].contains($0) }, isDateHeader])
    }
    private static func findAmountColumn(_ headers: [String]) -> Int {
        firstOf(headers, [
            { $0.hasPrefix("betrag") || $0 == "amount" || $0 == "value" },
            // PayPal: "Netto" is what reached or left the balance, "Brutto" still includes the fee
            { $0 == "netto" },
            { $0 == "brutto" || $0 == "umsatz" || $0.hasAny(["betrag", "amount"]) },
            isAmountHeader,
        ])
    }
    private static func findTypeColumn(_ headers: [String]) -> Int {
        headers.firstIndexOrMinus1 {
            ["typ", "type", "event_type", "eventtype", "transaction_type", "transaction type", "art"].contains($0) || $0.hasAny(["umsatzart", "vorgang"])
        }
    }
    private static func findNameColumn(_ headers: [String]) -> Int {
        headers.firstIndexOrMinus1 {
            ["name", "merchant", "counterparty", "counterparty_name", "gegenpartei", "title", "titel", "payee", "partner"].contains($0)
                || $0.hasAny(["empfänger", "empfaenger", "begünstigter", "zahlungspflichtiger", "händler", "beneficiary", "recipient", "sender"])
                || ($0.has("auftraggeber") && !$0.has("konto") && !$0.has("iban"))
        }
    }
    private static func findPurposeColumn(_ headers: [String]) -> Int {
        headers.firstIndexOrMinus1 {
            $0.hasAny(["buchungstext", "verwendungszweck", "beschreibung", "description", "artikel", "titel", "title", "notiz"])
                || ["subtitle", "untertitel", "note", "notes", "memo", "details", "subject", "text"].contains($0)
        }
    }
    private static func isMetadataOrNumericHeader(_ h: String) -> Bool {
        h.hasAny(["saldo", "balance", "währung", "waehrung", "kontonummer"]) || (h.has("konto") && !h.has("inhaber"))
            || ["currency", "isin", "wkn", "shares", "stück", "stueck", "fees", "gebühren", "gebuehren", "taxes", "steuern", "iban", "bic", "id", "uuid"].contains(h)
    }
    private static func findOrderedDescriptiveTextColumns(_ headers: [String], _ excluded: Set<Int>, _ nameCol: Int, _ purposeCol: Int) -> [Int] {
        var result: [Int] = []
        func add(_ i: Int) { if i >= 0 && !excluded.contains(i) && !result.contains(i) { result.append(i) } }
        func addWhere(_ p: (String) -> Bool) {
            for (i, h) in headers.enumerated() where !excluded.contains(i) && !isMetadataOrNumericHeader(h) && p(h) { add(i) }
        }
        // Priority 1: explicit name / merchant / counterparty / title column
        add(nameCol)
        addWhere { h in
            ["name", "merchant", "counterparty", "counterparty_name", "gegenpartei", "title", "titel", "payee"].contains(h)
                || (h.has("counterparty") && !h.has("iban")) || h.hasAny(["empfänger", "empfaenger", "händler"])
        }
        // Priority 2: subtitle / description / purpose / note / memo
        addWhere { h in
            ["subtitle", "untertitel", "payment_reference", "note", "notes", "memo", "details", "subject"].contains(h)
                || h.hasAny(["description", "beschreibung", "buchungstext", "verwendungszweck", "notiz"])
        }
        add(purposeCol)
        return result
    }
    static func findCurrencyColumn(_ headers: [String]) -> Int { headers.firstIndexOrMinus1 { ["währung", "currency", "waehrung"].contains($0) } }
    static func isBalanceHeader(_ h: String) -> Bool { h.hasAny(["saldo", "kontostand", "guthaben", "balance"]) }

    static let whitespaceRegex = KRegex("\\s+")
    static func buildRawCsvDetails(_ rawHeaders: [String], _ cols: [String]) -> String {
        cols.enumerated().compactMap { idx, raw in
            let cleaned = whitespaceRegex.replace(raw, " ").trimmed
            if cleaned.isEmpty { return nil }
            return "\(rawHeaders.at(idx).takeIf { $0.isNotBlank } ?? "Spalte \(idx + 1)"): \(cleaned)"
        }.joined(separator: "\n")
    }

    static func detectFormat(_ headers: [String], _ rawContent: String, _ accountName: String) -> BankCsvFormat {
        let joined = headers.joined(separator: "|")
        let content = rawContent.take(2000).lowercased()
        // 1. Explicit CSV headers take priority over body content or account name
        if joined.hasAny(["transaktionscode", "brutto"]) { return .paypal }
        if joined.hasAny(["buchungstag", "buchungstext", "umsatzart"]) { return .commerzbank }
        if (joined.has("wertstellung") && joined.has("isin")) || (joined.has("zahlungseingang") && joined.has("zahlungsausgang"))
            || (joined.has("account_type") && joined.has("transaction_id")) || (joined.has("counterparty_iban") && joined.has("mcc_code"))
            || content.hasAny(["card_transaction", "customer_inbound", "customer_outbound", "interest_payment", "transfer_instant_inbound", "interest_payout", "saveback"]) {
            return .tradeRepublic
        }
        // 2. Selected target account name
        if accountName.containsIgnoreCase("paypal") { return .paypal }
        if accountName.containsIgnoreCase("trade republic") { return .tradeRepublic }
        if accountName.containsIgnoreCase("commerzbank") { return .commerzbank }
        // 3. Last resort: bank brand mentioned in file content
        if content.has("trade republic") { return .tradeRepublic }
        return content.has("commerzbank") ? .commerzbank : .generic
    }
}

/// Where each value sits in the rows of a bank export; -1 = no such column.
struct CsvColumns: Equatable {
    var hasExplicitHeader: Bool
    /// Header cells as written; empty without a header row.
    var rawHeaders: [String]
    /// Normalized header cells (lowercase, single spaces).
    var headers: [String]
    var dataStartIdx: Int
    var date: Int
    /// Wertstellung/Valuta: the date of pending rows whose booking day is still blank.
    var valueDate: Int
    /// Signed amount; banks without one have separate debit and credit columns.
    var amount: Int
    var debit: Int
    var credit: Int
    var name: Int
    var purpose: Int
    var type: Int
    var status: Int
    /// Unique id of a booking at the bank.
    var txCode: Int
    /// Soll/Haben or direction marker that decides the sign of the amount.
    var sign: Int
    var payPalTime: Int
    /// PayPal "Zugehöriger Transaktionscode": links currency conversion rows to their purchase.
    var payPalRelatedCode: Int
    var orderedText: [Int] = []

    var hasAmount: Bool { amount >= 0 || debit >= 0 || credit >= 0 }
    var hasDateAndAmount: Bool { date >= 0 && hasAmount }
}
