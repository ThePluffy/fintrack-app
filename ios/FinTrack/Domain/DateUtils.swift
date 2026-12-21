import Foundation

/// yearMonth is "YYYY-MM", dateKey is YYYYMMDD. "Today" is always the day in Berlin, like on Android.
enum DateUtils {
    static let berlinTimeZone = TimeZone(identifier: "Europe/Berlin")!

    private static let berlinCalendar: Calendar = {
        var c = Calendar(identifier: .gregorian)
        c.timeZone = berlinTimeZone
        c.locale = Locale(identifier: "de_DE")
        return c
    }()
    static let utcCalendar: Calendar = {
        var c = Calendar(identifier: .gregorian)
        c.timeZone = TimeZone(identifier: "UTC")!
        c.locale = Locale(identifier: "en_US_POSIX")
        return c
    }()

    static let germanMonthNames = [
        "Januar", "Februar", "März", "April", "Mai", "Juni",
        "Juli", "August", "September", "Oktober", "November", "Dezember",
    ]
    private static let germanShortMonthNames = [
        "Jan", "Feb", "Mär", "Apr", "Mai", "Jun", "Jul", "Aug", "Sep", "Okt", "Nov", "Dez",
    ]

    private static func berlinParts(_ date: Date = Date()) -> (y: Int, m: Int, d: Int) {
        let c = berlinCalendar.dateComponents([.year, .month, .day], from: date)
        return (c.year!, c.month!, c.day!)
    }
    private static func date(_ millis: Int) -> Date { Date(timeIntervalSince1970: Double(millis) / 1000) }

    static func currentYearMonth() -> String { let p = berlinParts(); return formatYearMonthKey(p.y, p.m) }
    static func currentYear() -> Int { berlinParts().y }
    /// Year-month of an epoch timestamp in Berlin time.
    static func yearMonthOfMillis(_ epochMillis: Int) -> String {
        let p = berlinParts(date(epochMillis)); return formatYearMonthKey(p.y, p.m)
    }
    static func currentDayOfMonth() -> Int { berlinParts().d }
    static func currentDateKey() -> Int { let p = berlinParts(); return p.y * 10000 + p.m * 100 + p.d }

    static func pad(_ n: Int, _ width: Int) -> String {
        let s = String(abs(n))
        return (n < 0 ? "-" : "") + (s.count >= width ? s : String(repeating: "0", count: width - s.count) + s)
    }
    static func formatYearMonthKey(_ year: Int, _ month1to12: Int) -> String {
        "\(pad(year, 4))-\(pad(month1to12.coerceIn(1, 12), 2))"
    }

    static func parseYearMonth(_ yearMonth: String) -> (year: Int, month: Int) {
        let parts = yearMonth.split(separator: "-", omittingEmptySubsequences: false)
        let year = parts.first.flatMap { String($0).toIntOrNull() } ?? currentYear()
        let month = (parts.count > 1 ? String(parts[1]).toIntOrNull() : nil) ?? 1
        return (year, month.coerceIn(1, 12))
    }
    static func isYearMonth(_ s: String) -> Bool {
        let u = Array(s.utf8)
        return u.count == 7 && u[4] == 45 && [0, 1, 2, 3, 5, 6].allSatisfy { u[$0] >= 48 && u[$0] <= 57 }
    }

    static func yearOf(_ yearMonth: String) -> Int { parseYearMonth(yearMonth).year }
    static func monthOf(_ yearMonth: String) -> Int { parseYearMonth(yearMonth).month }

    static func formatMonthYearGerman(_ yearMonth: String) -> String {
        let (y, m) = parseYearMonth(yearMonth)
        return "\(germanMonthNames[m - 1]) \(y)"
    }
    static func formatShortMonthGerman(_ month1to12: Int) -> String {
        germanShortMonthNames[(month1to12 - 1).coerceIn(0, 11)]
    }
    static func formatShortMonthYear(_ yearMonth: String) -> String {
        let (y, m) = parseYearMonth(yearMonth)
        return "\(formatShortMonthGerman(m)) \(y % 100)"
    }

    static func addMonths(_ yearMonth: String, _ deltaMonths: Int) -> String {
        let (y, m) = parseYearMonth(yearMonth)
        let total = y * 12 + (m - 1) + deltaMonths
        return formatYearMonthKey(Int.floorDiv(total, 12), Int.floorMod(total, 12) + 1)
    }
    static func monthsBetween(_ start: String, _ end: String) -> Int {
        let (sy, sm) = parseYearMonth(start)
        let (ey, em) = parseYearMonth(end)
        return (ey - sy) * 12 + (em - sm)
    }

    static func daysInMonth(_ yearMonth: String) -> Int {
        let (y, m) = parseYearMonth(yearMonth)
        switch m {
        case 2: return (y % 4 == 0 && y % 100 != 0) || y % 400 == 0 ? 29 : 28
        case 4, 6, 9, 11: return 30
        default: return 31
        }
    }

    static func remainingDaysInFinancialMonth(
        _ yearMonth: String, financialMonthStartDay: Int = 1, todayDateKey: Int = currentDateKey()
    ) -> Int {
        let todayYm = formatYearMonthKey(todayDateKey / 10000, (todayDateKey / 100) % 100)
        let totalDays = daysInMonth(yearMonth)
        if yearMonth > todayYm { return totalDays }
        if yearMonth < todayYm { return 0 }
        let today = (todayDateKey % 100).coerceIn(1, totalDays)
        let startDay = financialMonthStartDay.coerceIn(1, 28)
        // Remaining days AFTER today until the last day of the financial month (= startDay - 1)
        if startDay == 1 { return (totalDays - today).atLeast(0) }
        if today >= startDay { return totalDays - today + (startDay - 1) }
        return (startDay - 1 - today).atLeast(0)
    }

    static func makeDateKey(_ yearMonth: String, _ dayOfMonth: Int) -> Int {
        let (y, m) = parseYearMonth(yearMonth)
        return y * 10000 + m * 100 + dayOfMonth.coerceIn(1, daysInMonth(yearMonth))
    }
    static func formatDateGerman(_ dateKey: Int) -> String {
        "\(pad(dateKey % 100, 2)).\(pad((dateKey / 100) % 100, 2)).\(pad(dateKey / 10000, 4))"
    }

    /// Days since 1970-01-01; a day beyond the end of the month rolls over like a lenient Java calendar.
    static func epochDay(_ y0: Int, _ m: Int, _ d: Int) -> Int {
        let y = m <= 2 ? y0 - 1 : y0
        let era = Int.floorDiv(y, 400)
        let yoe = y - era * 400
        let doy = (153 * (m + (m > 2 ? -3 : 9)) + 2) / 5
        let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146097 + doe - 719468 + (d - 1)
    }
    static func dateKeyOfEpochDay(_ days: Int) -> Int {
        let c = utcCalendar.dateComponents([.year, .month, .day], from: Date(timeIntervalSince1970: Double(days) * 86400 + 43200))
        return c.year! * 10000 + c.month! * 100 + c.day!
    }
    static func epochDay(_ dateKey: Int) -> Int {
        epochDay(dateKey / 10000, ((dateKey / 100) % 100).coerceIn(1, 12), (dateKey % 100).coerceIn(1, 31))
    }
    static func daysBetweenDateKeys(_ a: Int, _ b: Int) -> Int { epochDay(b) - epochDay(a) }

    /// Noon UTC of a booking day, for date pickers that run in UTC.
    static func pickerDate(_ yearMonth: String, _ dayOfMonth: Int) -> Date {
        Date(timeIntervalSince1970: Double(epochDay(makeDateKey(yearMonth, dayOfMonth))) * 86400 + 43200)
    }
    static func yearMonthAndDay(ofPickerDate d: Date) -> (yearMonth: String, day: Int) {
        let c = utcCalendar.dateComponents([.year, .month, .day], from: d)
        return (formatYearMonthKey(c.year!, c.month!), c.day!)
    }

    private static let dateTimeFormatter: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "de_DE")
        f.timeZone = berlinTimeZone
        f.dateFormat = "dd.MM.yyyy, HH:mm 'Uhr'"
        return f
    }()
    static func formatDateTimeGerman(_ epochMillis: Int) -> String {
        epochMillis <= 0 ? "Noch nicht geprüft" : dateTimeFormatter.string(from: date(epochMillis))
    }

    private static let isoYm = KRegex("^([0-9]{4})-([0-9]{1,2})$")
    private static let shortYm = KRegex("^([0-9]{1,2})[./]([0-9]{2}|[0-9]{4})$")

    /// Free-text months like "12.2027", "3.27", "31.12.2026", "2026-12" or "12/2027" as "YYYY-MM", else nil.
    static func parseFlexibleYearMonth(_ raw: String) -> String? {
        let t = raw.trimmed.replacing(" ", "")
        if t.isEmpty { return nil }
        if let p = parseDateStringToYearMonthAndDay(t) { return p.yearMonth }
        if let m = isoYm.matchEntire(t) {
            let mo = Int(m.group(2))!
            return (1...12).contains(mo) ? formatYearMonthKey(Int(m.group(1))!, mo) : nil
        }
        if let m = shortYm.matchEntire(t) {
            let mo = Int(m.group(1))!
            var y = Int(m.group(2))!
            if y < 100 { y += 2000 }
            return (1...12).contains(mo) ? formatYearMonthKey(y, mo) : nil
        }
        return nil
    }

    /// "2026-03" -> "03.2026" (input format of the Fixposten sheet).
    static func formatYearMonthForInput(_ yearMonth: String) -> String {
        if yearMonth.isBlank { return "" }
        let (y, m) = parseYearMonth(yearMonth)
        return "\(pad(m, 2)).\(pad(y, 4))"
    }

    private static func valid(_ year: Int, _ month: Int, _ day: Int) -> (yearMonth: String, day: Int)? {
        guard (1900...2200).contains(year), (1...12).contains(month) else { return nil }
        let ym = formatYearMonthKey(year, month)
        return (1...daysInMonth(ym)).contains(day) ? (ym, day) : nil
    }

    private static func cleanDateToken(_ raw: String) -> String {
        let unquoted = raw.trimmed.replacing("\"", "").replacing("'", "")
        // An ISO time with a zone is a moment: its day is the local one
        if let local = isoInstantToLocalDate(unquoted) { return local }
        return unquoted.substringBefore(" ").substringBefore("T").trimmed
    }

    private static let isoInstant = KRegex(
        #"^([0-9]{4})-([0-9]{2})-([0-9]{2})T([0-9]{2}):([0-9]{2})(?::([0-9]{2})(?:\.[0-9]+)?)?(Z|[+-][0-9]{2}:?[0-9]{2})$"#)

    static func isoInstantToLocalDate(_ value: String, zone: TimeZone = .current) -> String? {
        guard value.count >= 17, let m = isoInstant.matchEntire(value.trimmed) else { return nil }
        let n = (1...5).map { Int(m.group($0))! }
        let sec = Int(m.group(6).ifBlank("0"))!
        var offset = 0
        if m.group(7) != "Z" {
            let digits = m.group(7).dropFirst().replacingOccurrences(of: ":", with: "")
            offset = Int(digits.prefix(2))! * 60 + Int(digits.dropFirst(2))!
            if m.group(7).hasPrefix("-") { offset = -offset }
        }
        let secs = epochDay(n[0], n[1], n[2]) * 86400 + n[3] * 3600 + n[4] * 60 + sec - offset * 60
        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = zone
        let c = cal.dateComponents([.year, .month, .day], from: Date(timeIntervalSince1970: Double(secs)))
        return "\(pad(c.year!, 4))-\(pad(c.month!, 2))-\(pad(c.day!, 2))"
    }

    /// True when the `xx/yy/yyyy` dates of one column are US style (month first).
    static func slashDatesAreMonthFirst(_ values: [String]) -> Bool {
        var secondAbove12 = false
        for value in values {
            let parts = cleanDateToken(value).splitBy("/")
            guard parts.count == 3, let p0 = parts[0].toIntOrNull(), let p1 = parts[1].toIntOrNull() else { continue }
            if p0 > 12 { return false }
            if p1 > 12 { secondAbove12 = true }
        }
        return secondAbove12
    }

    static func parseDateStringToYearMonthAndDay(_ raw: String, monthFirst: Bool = false) -> (yearMonth: String, day: Int)? {
        let t = cleanDateToken(raw)
        if t.isEmpty { return nil }
        let dot = t.splitBy(".")
        if dot.count == 3, let d = dot[0].toIntOrNull(), let m = dot[1].toIntOrNull(), var y = dot[2].take(4).toIntOrNull() {
            if y < 100 { y += 2000 }
            if let r = valid(y, m, d) { return r }
        }
        // YYYY-MM-DD, or DD-MM-YYYY
        let dash = t.splitBy("-")
        if dash.count == 3 && dash[0].count <= 2 && dash[2].count == 4 {
            if let d = dash[0].toIntOrNull(), let m = dash[1].toIntOrNull(), let y = dash[2].toIntOrNull(), let r = valid(y, m, d) { return r }
        } else if dash.count == 3 {
            if let y = dash[0].toIntOrNull(), let m = dash[1].toIntOrNull(), let d = dash[2].take(2).toIntOrNull(), let r = valid(y, m, d) { return r }
        }
        // DD/MM/YYYY (or unambiguous MM/DD/YYYY when the second token is above 12)
        let slash = t.splitBy("/")
        if slash.count == 3, let p0 = slash[0].toIntOrNull(), let p1 = slash[1].toIntOrNull(), var y = slash[2].take(4).toIntOrNull() {
            if y < 100 { y += 2000 }
            if monthFirst || ((1...12).contains(p0) && p1 > 12) {
                if let r = valid(y, p0, p1) { return r }
            } else if let r = valid(y, p1, p0) { return r }
        }
        return nil
    }
}

enum CurrencyUtils {
    /// Largest amount accepted anywhere (99.999.999,99 €): more is a typo or a broken file, not a booking.
    static let MAX_AMOUNT_CENTS = 9_999_999_999

    private static func grouped(_ n: Int) -> String {
        let s = Array(String(n))
        var out = ""
        for (i, ch) in s.enumerated() {
            if i > 0 && (s.count - i) % 3 == 0 { out.append(".") }
            out.append(ch)
        }
        return out
    }

    /// "1.234,56 €" with a no-break space, like Java's NumberFormat for Germany. Integer arithmetic only.
    static func formatEuro(_ cents: Int, showPlus: Bool = false) -> String {
        let a = abs(cents)
        let text = "\(cents < 0 ? "-" : "")\(grouped(a / 100)),\(DateUtils.pad(a % 100, 2))\u{00A0}€"
        return showPlus && cents > 0 ? "+" + text : text
    }
    static func formatEuroCompact(_ cents: Int) -> String {
        cents % 100 == 0 ? "\(cents < 0 ? "-" : "")\(grouped(abs(cents) / 100)) €" : formatEuro(cents)
    }

    private static let pointA = KRegex(#"^[-+(]?[0-9]{1,3}(,[0-9]{3})*\.[0-9]{1,2}\)?-?$"#)
    private static let pointB = KRegex(#"^[-+(]?[0-9]+\.[0-9]{1,2}\)?-?$"#)
    private static let comma = KRegex(#",[0-9]{1,2}\)?-?$"#)

    private static func dropEUR(_ s: String) -> String { s.replacingOccurrences(of: "EUR", with: "", options: .caseInsensitive) }

    /// True when a file writes amounts with a decimal point ("-12.34", "1,234.50"): then "1,500" means 1500.
    static func usesDecimalPoint(_ values: [String]) -> Bool {
        var point = false
        for raw in values {
            let v = dropEUR(raw.replacing("\"", "").replacing("€", "")).replacing(" ", "").trimmed
            if pointA.matches(v) || pointB.matches(v) { point = true } else if comma.containsMatch(v) { return false }
        }
        return point
    }

    private static let enThousands = KRegex("^-?[0-9]{1,3}(,[0-9]{3})+$")
    private static let deThousands = KRegex("^-?[0-9]{1,3}(\\.[0-9]{3})+$")

    static func parseEuroInputToCents(_ raw: String, decimalPoint: Bool = false) -> Int? {
        var c = dropEUR(raw.replacing("\"", "").replacing("€", ""))
            .replacing("\u{00A0}", "").replacing("\u{202F}", "").replacing(" ", "").replacing("+", "")
            .replacing("\u{2212}", "-").trimmed
        if c.isEmpty { return nil }
        // German bank exports may append debit/credit indicators ("49,90-", "49,90S", "100,00H", "100,00CR")
        var trailingNegative = false
        if c.count > 2 && c.hasPrefix("(") && c.hasSuffix(")") {
            trailingNegative = true
            c = String(c.dropFirst().dropLast()).trimmed
        }
        func digitBefore(_ n: Int) -> Bool { c.count > n && c[c.index(c.endIndex, offsetBy: -(n + 1))].isNumber }
        let up = c.uppercased()
        if c.hasSuffix("-") {
            trailingNegative = true
            c = String(c.dropLast())
        } else if up.hasSuffix("DR") && digitBefore(2) {
            trailingNegative = true
            c = String(c.dropLast(2))
        } else if up.hasSuffix("CR") && digitBefore(2) {
            c = String(c.dropLast(2))
        } else if up.hasSuffix("S") && digitBefore(1) {
            trailingNegative = true
            c = String(c.dropLast())
        } else if up.hasSuffix("H") && digitBefore(1) {
            c = String(c.dropLast())
        }
        if c.isEmpty { return nil }
        let normalized: String
        if let lc = c.lastIndex(of: ","), let lp = c.lastIndex(of: ".") {
            normalized = lc > lp ? c.replacing(".", "").replacing(",", ".") : c.replacing(",", "")
        } else if decimalPoint && enThousands.matches(c) {
            normalized = c.replacing(",", "")
        } else if c.contains(",") {
            normalized = c.replacing(",", ".")
        } else if c.contains(".") && deThousands.matches(c) {
            normalized = c.replacing(".", "")
        } else {
            normalized = c
        }
        guard let parsed = centsOfDecimal(normalized) else { return nil }
        if abs(parsed) > MAX_AMOUNT_CENTS { return nil }
        return trailingNegative && parsed > 0 ? -parsed : parsed
    }

    private static let plainNumber = KRegex(#"^[+-]?([0-9]+\.?[0-9]*|\.[0-9]+)([eE][+-]?[0-9]+)?$"#)

    /// Same result as Kotlin's `(toDouble() * 100.0).roundToLong()`; nil for anything that is no finite number.
    private static func centsOfDecimal(_ s: String) -> Int? {
        guard plainNumber.matches(s) else { return nil }
        guard let d = Double(s.hasPrefix(".") ? "0" + s : s), d.isFinite, abs(d) < 1e15 else { return nil }
        return kRound(d * 100)
    }

    static func centsToEditText(_ cents: Int) -> String {
        let a = abs(cents)
        return a % 100 == 0 ? String(a / 100) : "\(a / 100),\(DateUtils.pad(a % 100, 2))"
    }
    static func centsToSignedEditText(_ cents: Int) -> String { (cents < 0 ? "-" : "") + centsToEditText(cents) }
}
