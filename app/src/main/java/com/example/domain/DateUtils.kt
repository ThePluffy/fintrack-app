package com.example.domain

import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.roundToLong

object DateUtils {
    private val germanLocale = Locale.GERMANY
    val berlinTimeZone: TimeZone = TimeZone.getTimeZone("Europe/Berlin")

    private fun berlinCalendar(): Calendar = Calendar.getInstance(berlinTimeZone, germanLocale)

    private val germanMonthNames = listOf(
        "Januar", "Februar", "März", "April", "Mai", "Juni",
        "Juli", "August", "September", "Oktober", "November", "Dezember"
    )

    private val germanShortMonthNames = listOf(
        "Jan", "Feb", "Mär", "Apr", "Mai", "Jun",
        "Jul", "Aug", "Sep", "Okt", "Nov", "Dez"
    )

    fun currentYearMonth(): String {
        val cal = berlinCalendar()
        return formatYearMonthKey(cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1)
    }

    fun currentYear(): Int = berlinCalendar().get(Calendar.YEAR)

    /** Year-month ("yyyy-MM") of an epoch timestamp in Berlin time. */
    fun yearMonthOfMillis(epochMillis: Long): String {
        val cal = berlinCalendar().apply { timeInMillis = epochMillis }
        return formatYearMonthKey(cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1)
    }

    fun currentDayOfMonth(): Int = berlinCalendar().get(Calendar.DAY_OF_MONTH)

    fun currentDateKey(): Int {
        val cal = berlinCalendar()
        return cal.get(Calendar.YEAR) * 10000 +
            (cal.get(Calendar.MONTH) + 1) * 100 +
            cal.get(Calendar.DAY_OF_MONTH)
    }

    fun formatYearMonthKey(year: Int, month1to12: Int): String {
        val safeMonth = month1to12.coerceIn(1, 12)
        return String.format(Locale.US, "%04d-%02d", year, safeMonth)
    }

    fun parseYearMonth(yearMonth: String): Pair<Int, Int> {
        val parts = yearMonth.split("-")
        val year = parts.getOrNull(0)?.toIntOrNull() ?: currentYear()
        val month = (parts.getOrNull(1)?.toIntOrNull() ?: 1).coerceIn(1, 12)
        return year to month
    }

    fun yearOf(yearMonth: String): Int = parseYearMonth(yearMonth).first

    fun monthOf(yearMonth: String): Int = parseYearMonth(yearMonth).second

    fun formatMonthYearGerman(yearMonth: String): String {
        val (year, month) = parseYearMonth(yearMonth)
        return "${germanMonthNames[month - 1]} $year"
    }

    fun formatShortMonthGerman(month1to12: Int): String {
        return germanShortMonthNames[(month1to12 - 1).coerceIn(0, 11)]
    }

    fun formatShortMonthYear(yearMonth: String): String {
        val (year, month) = parseYearMonth(yearMonth)
        return "${formatShortMonthGerman(month)} ${year % 100}"
    }

    fun addMonths(yearMonth: String, deltaMonths: Int): String {
        val (year, month) = parseYearMonth(yearMonth)
        val totalMonths = year * 12 + (month - 1) + deltaMonths
        val newYear = Math.floorDiv(totalMonths, 12)
        val newMonth = Math.floorMod(totalMonths, 12) + 1
        return formatYearMonthKey(newYear, newMonth)
    }

    fun monthsBetween(startYearMonth: String, endYearMonth: String): Int {
        val (sy, sm) = parseYearMonth(startYearMonth)
        val (ey, em) = parseYearMonth(endYearMonth)
        return (ey - sy) * 12 + (em - sm)
    }

    fun daysInMonth(yearMonth: String): Int {
        val (year, month) = parseYearMonth(yearMonth)
        val cal = berlinCalendar()
        // Set day to 1 before month/year so day 31 cannot roll over into the following month.
        cal.set(Calendar.DAY_OF_MONTH, 1)
        cal.set(Calendar.YEAR, year)
        cal.set(Calendar.MONTH, month - 1)
        return cal.getActualMaximum(Calendar.DAY_OF_MONTH)
    }

    fun remainingDaysInFinancialMonth(
        yearMonth: String,
        financialMonthStartDay: Int = 1,
        todayDateKey: Int = currentDateKey()
    ): Int {
        val todayYm = formatYearMonthKey(todayDateKey / 10000, (todayDateKey / 100) % 100)
        val totalDays = daysInMonth(yearMonth)
        return when {
            yearMonth > todayYm -> totalDays
            yearMonth < todayYm -> 0
            else -> {
                val today = (todayDateKey % 100).coerceIn(1, totalDays)
                val startDay = financialMonthStartDay.coerceIn(1, 28)
                // Remaining days AFTER today until the last day of the financial month (= startDay - 1)
                if (startDay == 1) {
                    (totalDays - today).coerceAtLeast(0)
                } else {
                    if (today >= startDay) {
                        val daysLeftThisMonth = totalDays - today
                        daysLeftThisMonth + (startDay - 1)
                    } else {
                        (startDay - 1 - today).coerceAtLeast(0)
                    }
                }
            }
        }
    }

    fun makeDateKey(yearMonth: String, dayOfMonth: Int): Int {
        val (y, m) = parseYearMonth(yearMonth)
        val safeDay = dayOfMonth.coerceIn(1, daysInMonth(yearMonth))
        return y * 10000 + m * 100 + safeDay
    }

    fun formatDateGerman(dateKey: Int): String {
        val y = dateKey / 10000
        val m = (dateKey / 100) % 100
        val d = dateKey % 100
        return String.format(Locale.GERMANY, "%02d.%02d.%04d", d, m, y)
    }

    /** Last moment of the day [dateKey] (yyyyMMdd) in Berlin. */
    fun endOfDayMillis(dateKey: Int): Long = berlinCalendar().apply {
        clear()
        set(dateKey / 10_000, dateKey / 100 % 100 - 1, dateKey % 100, 23, 59, 59)
    }.timeInMillis

    fun daysBetweenDateKeys(dateKeyA: Int, dateKeyB: Int): Int {
        fun toUtcMiddayMillis(dk: Int): Long {
            val y = dk / 10000
            val m = ((dk / 100) % 100).coerceIn(1, 12)
            val d = (dk % 100).coerceIn(1, 31)
            val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US)
            cal.clear()
            cal.set(y, m - 1, d, 12, 0, 0)
            return cal.timeInMillis
        }
        val diffMs = toUtcMiddayMillis(dateKeyB) - toUtcMiddayMillis(dateKeyA)
        return (diffMs / 86_400_000L).toInt()
    }

    /**
     * Converts a local (yearMonth, dayOfMonth) into UTC midnight millis for Material 3 DatePicker
     * without timezone off-by-one shifts.
     */
    fun yearMonthDayToUtcPickerMillis(yearMonth: String, dayOfMonth: Int): Long {
        val (y, m) = parseYearMonth(yearMonth)
        val safeDay = dayOfMonth.coerceIn(1, daysInMonth(yearMonth))
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US)
        cal.clear()
        cal.set(y, m - 1, safeDay, 0, 0, 0)
        return cal.timeInMillis
    }

    /**
     * Converts UTC midnight millis returned by Material 3 DatePicker back into (yearMonth, dayOfMonth).
     */
    fun utcPickerMillisToYearMonthAndDay(utcMillis: Long): Pair<String, Int> {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US)
        cal.timeInMillis = utcMillis
        val y = cal.get(Calendar.YEAR)
        val m = cal.get(Calendar.MONTH) + 1
        val d = cal.get(Calendar.DAY_OF_MONTH)
        return formatYearMonthKey(y, m) to d
    }

    fun formatDateTimeGerman(epochMillis: Long): String {
        if (epochMillis <= 0L) return "Noch nicht geprüft"
        val fmt = SimpleDateFormat("dd.MM.yyyy, HH:mm 'Uhr'", germanLocale).apply {
            timeZone = berlinTimeZone
        }
        return fmt.format(Date(epochMillis))
    }

    /**
     * Parses free-text month inputs like "12.2027", "3.27", "31.12.2026", "2026-12", "2026-12-31" or "12/2027"
     * into a "YYYY-MM" key. Returns null if nothing usable is recognized.
     */
    fun parseFlexibleYearMonth(raw: String): String? {
        val t = raw.trim().replace(" ", "")
        if (t.isEmpty()) return null
        parseDateStringToYearMonthAndDay(t)?.let { return it.first }
        Regex("^(\\d{4})-(\\d{1,2})$").matchEntire(t)?.let { m ->
            val y = m.groupValues[1].toInt()
            val mo = m.groupValues[2].toInt()
            return if (mo in 1..12) formatYearMonthKey(y, mo) else null
        }
        Regex("^(\\d{1,2})[./](\\d{2}|\\d{4})$").matchEntire(t)?.let { m ->
            val mo = m.groupValues[1].toInt()
            var y = m.groupValues[2].toInt()
            if (y < 100) y += 2000
            return if (mo in 1..12) formatYearMonthKey(y, mo) else null
        }
        return null
    }

    /** "2026-03" -> "03.2026" (input format of the Fixposten dialog). */
    fun formatYearMonthForInput(yearMonth: String): String {
        if (yearMonth.isBlank()) return ""
        val (y, m) = parseYearMonth(yearMonth)
        return String.format(Locale.GERMANY, "%02d.%04d", m, y)
    }

    private fun validYearMonthAndDay(year: Int, month: Int, day: Int): Pair<String, Int>? {
        if (year !in 1900..2200 || month !in 1..12) return null
        val ym = formatYearMonthKey(year, month)
        if (day !in 1..daysInMonth(ym)) return null
        return ym to day
    }

    private fun cleanDateToken(raw: String): String {
        val unquoted = raw.trim().replace("\"", "").replace("'", "")
        // An ISO time with a zone ("2026-12-05T23:30:00Z", "…+01:00") is a moment: its day is the local one
        isoInstantToLocalDate(unquoted)?.let { return it }
        return unquoted.substringBefore(" ").substringBefore("T").trim()
    }

    /** "yyyy-MM-ddTHH:mm[:ss[.SSS]]" with "Z" or an offset, as local "yyyy-MM-dd"; null for anything else. */
    internal fun isoInstantToLocalDate(value: String, zone: java.util.TimeZone = java.util.TimeZone.getDefault()): String? {
        val m = Regex("""^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})(?::(\d{2})(?:\.\d+)?)?(Z|[+-]\d{2}:?\d{2})$""")
            .matchEntire(value.trim()) ?: return null
        val (y, mo, d, h, mi) = m.destructured
        val sec = m.groupValues[6].ifBlank { "0" }.toInt()
        val zoneText = m.groupValues[7]
        val offsetMinutes = if (zoneText == "Z") 0 else {
            val digits = zoneText.drop(1).replace(":", "")
            val minutes = digits.take(2).toInt() * 60 + digits.drop(2).toInt()
            if (zoneText.startsWith("-")) -minutes else minutes
        }
        val utc = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"), Locale.US).apply {
            clear()
            set(y.toInt(), mo.toInt() - 1, d.toInt(), h.toInt(), mi.toInt(), sec)
            add(java.util.Calendar.MINUTE, -offsetMinutes)
        }
        val local = java.util.Calendar.getInstance(zone, Locale.US).apply { timeInMillis = utc.timeInMillis }
        return String.format(
            Locale.US, "%04d-%02d-%02d",
            local.get(java.util.Calendar.YEAR), local.get(java.util.Calendar.MONTH) + 1, local.get(java.util.Calendar.DAY_OF_MONTH)
        )
    }

    /**
     * True when the `xx/yy/yyyy` dates of one column are US style (month first): some date has a second part above 12
     * and none has a first part above 12. Guessing per row put "11/03/2026" on 11 March in a file with "11/24/2026".
     */
    fun slashDatesAreMonthFirst(values: List<String>): Boolean {
        var secondAbove12 = false
        for (value in values) {
            val parts = cleanDateToken(value).split("/")
            if (parts.size != 3) continue
            val p0 = parts[0].toIntOrNull() ?: continue
            val p1 = parts[1].toIntOrNull() ?: continue
            if (p0 > 12) return false
            if (p1 > 12) secondAbove12 = true
        }
        return secondAbove12
    }

    /** [monthFirst] reads `xx/yy/yyyy` as month/day for every row (see [slashDatesAreMonthFirst]). */
    fun parseDateStringToYearMonthAndDay(raw: String, monthFirst: Boolean = false): Pair<String, Int>? {
        val trimmed = cleanDateToken(raw)
        if (trimmed.isEmpty()) return null
        // DD.MM.YYYY or DD.MM.YY
        val dotParts = trimmed.split(".")
        if (dotParts.size == 3) {
            val d = dotParts[0].toIntOrNull()
            val m = dotParts[1].toIntOrNull()
            var y = dotParts[2].take(4).toIntOrNull()
            if (d != null && m != null && y != null) {
                if (y < 100) y += 2000
                validYearMonthAndDay(y, m, d)?.let { return it }
            }
        }
        // YYYY-MM-DD, or DD-MM-YYYY (read as year 3 before, so the row was dropped)
        val dashParts = trimmed.split("-")
        if (dashParts.size == 3 && dashParts[0].length <= 2 && dashParts[2].length == 4) {
            val d = dashParts[0].toIntOrNull()
            val m = dashParts[1].toIntOrNull()
            val y = dashParts[2].toIntOrNull()
            if (d != null && m != null && y != null) {
                validYearMonthAndDay(y, m, d)?.let { return it }
            }
        } else if (dashParts.size == 3) {
            val y = dashParts[0].toIntOrNull()
            val m = dashParts[1].toIntOrNull()
            val d = dashParts[2].take(2).toIntOrNull()
            if (y != null && m != null && d != null) {
                validYearMonthAndDay(y, m, d)?.let { return it }
            }
        }
        // DD/MM/YYYY (or unambiguous MM/DD/YYYY when second token > 12)
        val slashParts = trimmed.split("/")
        if (slashParts.size == 3) {
            val p0 = slashParts[0].toIntOrNull()
            val p1 = slashParts[1].toIntOrNull()
            var y = slashParts[2].take(4).toIntOrNull()
            if (p0 != null && p1 != null && y != null) {
                if (y < 100) y += 2000
                if (monthFirst || (p0 in 1..12 && p1 > 12)) {
                    validYearMonthAndDay(y, p0, p1)?.let { return it }
                } else {
                    validYearMonthAndDay(y, p1, p0)?.let { return it }
                }
            }
        }
        return null
    }
}

object CurrencyUtils {
    // NumberFormat is NOT thread-safe; formatting happens on UI and background threads concurrently
    private val euroFormatter = object : ThreadLocal<NumberFormat>() {
        override fun initialValue(): NumberFormat = NumberFormat.getCurrencyInstance(Locale.GERMANY)
    }

    fun formatEuro(cents: Long, showPlus: Boolean = false): String {
        val formatted = euroFormatter.get()!!.format(cents / 100.0)
        return if (showPlus && cents > 0) "+$formatted" else formatted
    }

    fun formatEuroCompact(cents: Long): String {
        val absEuros = abs(cents) / 100.0
        val sign = if (cents < 0) "-" else ""
        return if (cents % 100L == 0L) {
            "${sign}${String.format(Locale.GERMANY, "%,.0f €", absEuros)}"
        } else {
            formatEuro(cents)
        }
    }

    /** Largest amount accepted anywhere (99.999.999,99 €): more is a typo or a broken file, not a booking. */
    const val MAX_AMOUNT_CENTS = 9_999_999_999L

    /**
     * True when a file writes amounts with a decimal point ("-12.34", "1,234.50"): then "1,500" means 1500.
     * Decided once per file from its amount column, a single row can't tell "1,500" apart.
     */
    fun usesDecimalPoint(values: List<String>): Boolean {
        var point = false
        for (raw in values) {
            val v = raw.replace("\"", "").replace("€", "").replace("EUR", "", ignoreCase = true).replace(" ", "").trim()
            if (Regex("""^[-+(]?\d{1,3}(,\d{3})*\.\d{1,2}\)?-?$""").matches(v) || Regex("""^[-+(]?\d+\.\d{1,2}\)?-?$""").matches(v)) {
                point = true
            } else if (Regex(""",\d{1,2}\)?-?$""").containsMatchIn(v)) {
                return false
            }
        }
        return point
    }

    fun parseEuroInputToCents(raw: String, decimalPoint: Boolean = false): Long? {
        var cleaned = raw
            .replace("\"", "")
            .replace("€", "")
            .replace("EUR", "", ignoreCase = true)
            .replace("\u00A0", "")
            .replace("\u202F", "")
            .replace(" ", "")
            .replace("+", "")
            // Typographic minus (U+2212) from spreadsheet exports
            .replace('−', '-')
            .trim()
        if (cleaned.isEmpty()) return null
        // German bank exports may append debit/credit indicators ("49,90-", "49,90S", "49,90DR", "100,00H", "100,00CR")
        var trailingNegative = false
        // Accounting style "(12,34)" means a negative amount
        if (cleaned.length > 2 && cleaned.startsWith("(") && cleaned.endsWith(")")) {
            trailingNegative = true
            cleaned = cleaned.substring(1, cleaned.length - 1).trim()
        }
        when {
            cleaned.endsWith("-") -> {
                trailingNegative = true
                cleaned = cleaned.dropLast(1)
            }
            cleaned.length > 2 && cleaned.endsWith("DR", ignoreCase = true) && cleaned[cleaned.length - 3].isDigit() -> {
                trailingNegative = true
                cleaned = cleaned.dropLast(2)
            }
            cleaned.length > 2 && cleaned.endsWith("CR", ignoreCase = true) && cleaned[cleaned.length - 3].isDigit() -> {
                cleaned = cleaned.dropLast(2)
            }
            cleaned.length > 1 && cleaned.endsWith("S", ignoreCase = true) && cleaned[cleaned.length - 2].isDigit() -> {
                trailingNegative = true
                cleaned = cleaned.dropLast(1)
            }
            cleaned.length > 1 && cleaned.endsWith("H", ignoreCase = true) && cleaned[cleaned.length - 2].isDigit() -> {
                cleaned = cleaned.dropLast(1)
            }
        }
        if (cleaned.isEmpty()) return null
        val normalized = when {
            cleaned.contains(",") && cleaned.contains(".") -> {
                if (cleaned.lastIndexOf(',') > cleaned.lastIndexOf('.')) {
                    cleaned.replace(".", "").replace(",", ".")
                } else {
                    cleaned.replace(",", "")
                }
            }
            // English thousands separator in a file with decimal points: "1,500" = 1500
            decimalPoint && Regex("^-?\\d{1,3}(,\\d{3})+$").matches(cleaned) -> cleaned.replace(",", "")
            cleaned.contains(",") -> cleaned.replace(",", ".")
            // German thousands separator without decimals: "1.500" = 1500 €, "1.234.567" = 1234567 €
            // (a currency amount never has 3 decimal places, so this is unambiguous)
            cleaned.contains(".") && Regex("^-?\\d{1,3}(\\.\\d{3})+$").matches(cleaned) -> cleaned.replace(".", "")
            else -> cleaned
        }
        // isFinite: "NaN" would make roundToLong() throw, "Infinity" would become Long.MAX_VALUE cents
        val parsed = normalized.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { (it * 100.0).roundToLong() } ?: return null
        if (abs(parsed) > MAX_AMOUNT_CENTS) return null
        return if (trailingNegative && parsed > 0L) -parsed else parsed
    }

    fun centsToEditText(cents: Long): String {
        val absCents = abs(cents)
        val euros = absCents / 100
        val remainder = absCents % 100
        return if (remainder == 0L) {
            euros.toString()
        } else {
            String.format(Locale.GERMANY, "%d,%02d", euros, remainder)
        }
    }

    fun centsToSignedEditText(cents: Long): String {
        val base = centsToEditText(cents)
        return if (cents < 0L) "-$base" else base
    }
}
