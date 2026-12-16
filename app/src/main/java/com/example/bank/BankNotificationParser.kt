package com.example.bank

import com.example.data.model.AccountEntity
import com.example.data.model.CategoryEntity
import com.example.data.model.FixedItemEntity
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.domain.CsvBankImporter
import com.example.domain.CsvLiveCaptureMatching
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.domain.ImportPreviewItem
import com.example.domain.MerchantNameExtractor
import com.example.domain.MerchantNameRefiner
import java.security.MessageDigest
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

/**
 * Pure parser turning local push notifications of banking apps (see [LiveCaptureBanks]) into structured
 * [ParsedNotification] bookings while strictly ignoring securities orders, savings plans, Saveback/Round-up,
 * price alerts, balance alerts, login/TAN/3DS codes, and declined payments.
 */
object BankNotificationParser {

    /** Shared by every bank; imports recognise live captures by it ([CsvLiveCaptureMatching.LIVE_CAPTURE_HASH_PREFIX]). */
    const val HASH_PREFIX = CsvLiveCaptureMatching.LIVE_CAPTURE_HASH_PREFIX

    enum class EventKind {
        CARD_EXPENSE,
        OUTGOING_TRANSFER,
        OWN_PAYOUT_TRANSFER,
        OWN_TOPUP_TRANSFER,
        CASH_WITHDRAWAL,
        REFUND,
        INCOMING_TRANSFER,
        INTEREST,
        DIVIDEND
    }

    data class ParsedNotification(
        val kind: EventKind,
        val signedCents: Long,
        val amountCents: Long,
        val merchantName: String,
        val rawPurpose: String,
        val yearMonth: String,
        val dayOfMonth: Int,
        val dateKey: Int,
        val dedupWindowKey: String,
        val externalHash: String
    )

    /** An amount in another currency: "50,00 USD", "$12.99", "£5", "CHF 20". */
    private val foreignAmountRegex = Regex(
        """(?:\d[\d.,]*\s*(?:USD|GBP|CHF|PLN|CZK|SEK|NOK|DKK|HUF|TRY|JPY|\$|£)(?![A-Za-z])|(?:\bUSD|\bGBP|\bCHF|\$|£)\s*\d)"""
    )

    /** "-12,50 €", "€24.99", "12,50 EUR", "EUR -12,50", "−8,00 €" (typographic minus). */
    internal val euroAmountRegex = Regex(
        """([+\-−]?\s*(?:(?:€|\bEUR)\s*[+\-−]?\s*\d(?:[\d.,]*\d)?|\d[\d.,]*\s*(?:€|EUR\b)))""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Balance figures ("Kontostand: 1.234,56 €", "verfügbar 300 €") are not bookings. They are cut out before the
     * amount is read, so "Neuer Umsatz -12,50 € · Kontostand 987,65 €" still books -12,50 € and a pure balance
     * alert books nothing.
     */
    private val balanceClauseRegex = Regex(
        """(?i)\b(?:neuer\s+|aktueller\s+|dein\s+|ihr\s+)?(?:kontostand|saldo|verfügbarer?\s+betrag|verfügbar|(?:available|new|current)\s+balance)\b""" +
            """[\s:=]*(?:(?:beträgt|ist|jetzt|nun|now|is|von|of)\s*)*""" +
            """[+\-−]?\s*(?:(?:€|\bEUR)\s*[+\-−]?\s*\d[\d.,]*|\d[\d.,]*\s*(?:€|EUR\b))"""
    )

    private val ignoredSecurityOrAlertKeywords = listOf(
        // Money requests between people are no booking ("Max hat dir eine Zahlungsanforderung gesendet")
        "zahlungsanforderung",
        "geldanforderung",
        "fordert ",
        "angefordert",
        "payment request",
        "money request",
        "requested",
        "abgelehnt",
        "fehlgeschlagen",
        "nicht erfolgreich",
        "unzureichend",
        "declined",
        "failed",
        "insufficient",
        "bestätige",
        "bestätigen",
        "bestätigungscode",
        "freigeben",
        "freigabe",
        "verifizierung",
        "sicherheitscode",
        "telefonierst",
        "anmeldung",
        "neues gerät",
        "preisalarm",
        "price alert",
        "kursziel",
        "kontoauszug",
        "jahressteuer",
        "steuerübersicht",
        "vorgemerkt"
    )
    private val ignoredSecurityWordRegex = Regex("""(?i)\b(?:pin|tan|otp|2fa)\b""")

    /** Securities trades, savings plans, Saveback and Round-up are deliberately ignored (per user preference). */
    private val ignoredInvestmentKeywords = listOf(
        "sparplan",
        "savings plan",
        "saveback",
        "round up",
        "round-up",
        "roundup",
        "aufrunden",
        "knock-out",
        "optionsschein",
        "kauforder",
        "verkaufsorder",
        "limit-order",
        "stop-order",
        "market-order",
        "order ausgeführt",
        "order wurde ausgeführt",
        "buy order",
        "sell order",
        "du hast investiert",
        "investiert in"
    )
    private val ignoredInvestmentWordRegex = Regex(
        """(?i)\b(?:etf|etfs|aktie|aktien|derivat|derivate|krypto|crypto|anleihe|anleihen|anteile|shares|gekauft|verkauft|bought|sold)\b"""
    )

    private val genericNotificationTitles = setOf(
        "trade republic",
        "zahlung",
        "kartenzahlung",
        "kartentransaktion",
        "card payment",
        "payment",
        "überweisung",
        "ueberweisung",
        "einzahlung",
        "einzahlung eingegangen",
        "deine einzahlung",
        "auszahlung",
        "auszahlung gesendet",
        "auszahlung ausgeführt",
        "gutschrift",
        "lastschrift",
        "rückerstattung",
        "rueckerstattung",
        "erstattung",
        "refund",
        "geld eingegangen",
        "geldeingang",
        "bargeldabhebung",
        "abhebung",
        "umsatz",
        "neuer umsatz",
        "kontoumsatz",
        "neue buchung",
        "buchung",
        "kontobewegung",
        "zahlungseingang",
        "zahlungsausgang",
        "kontowecker",
        "girokonto",
        "kreditkarte",
        "mitteilung",
        "neue mitteilung"
    )

    private val whitespaceRegex = Regex("\\s+")
    private val confirmationCodeRegex = Regex("\\bcode\\s*:?\\s*\\d{4,8}\\b", RegexOption.IGNORE_CASE)

    private val cashWithdrawalKeywords = listOf(
        "abgehoben", "bargeldabhebung", "bargeldauszahlung", "geldautomat", "atm ", "withdrew", "cash withdrawal"
    )

    private val incomingKeywords = listOf(
        "erhalten", "eingegangen", "gutgeschrieben", "gutschrift", "einzahlung", "zahlungseingang", "geldeingang",
        "received", "deposited", "incoming transfer", "überweisung von ", "ueberweisung von ",
        // Money from another person: "Max hat dir 20 € gesendet", "Max sent you €20", "Max paid you €20"
        "hat dir ", "sent you", "paid you"
    )

    private val outgoingKeywords = listOf(
        "bezahlt", "gezahlt", "ausgegeben", "gesendet", "überwiesen an", "ueberwiesen an", "überweisung an",
        "ueberweisung an", "lastschrift", "abgebucht", "abbuchung", "belastet", "belastung", "zahlungsausgang",
        "auszahlung", "kartenzahlung", "you paid", "you spent", "sent ", "direct debit"
    )

    /** Outgoing money that is a transfer or debit rather than a card payment. */
    private val outgoingTransferKeywords = listOf("überweisung", "ueberweisung", "lastschrift", "gesendet", "direct debit")

    /** Wording of an own top-up of a broker-like account from the reference Girokonto. */
    private val ownTopUpKeywords = listOf(
        "deine einzahlung", "your deposit", "einzahlung eingegangen", "dein konto", "deinem konto", "eigenes konto", "referenzkonto"
    )

    /**
     * @param bankName shown when a notification names no counterparty ("Geldeingang (N26)").
     * @param detectOwnTransfers whether "Einzahlung eingegangen"-style texts are own top-ups/payouts of a
     *   broker-like account that is funded from a reference Girokonto. Only meaningful for Trade Republic; at a
     *   normal bank "auf dein Konto" is how every salary or incoming transfer is worded.
     */
    fun parse(
        title: String?,
        text: String?,
        subText: String? = null,
        postTimeMillis: Long = System.currentTimeMillis(),
        targetAccountId: Long = 0L,
        referenceAccountName: String? = null,
        bankName: String = LiveCaptureBanks.TRADE_REPUBLIC.displayName,
        detectOwnTransfers: Boolean = true
    ): ParsedNotification? {
        val note = NotificationText.of(title, text, subText) ?: return null
        // 1. Drop security/3DS/declined/price-alert notifications immediately
        if (isSecurityOrAlert(note)) return null
        // 2. Allow dividends & interest explicitly, otherwise drop securities/ETF/Sparplan/Saveback notifications
        val yieldKind = yieldKindOf(note)
        if (yieldKind == null && isInvestment(note)) return null
        // 3. Extract Euro amount
        val amount = readEuroAmount(note) ?: return null
        // 4. Classify direction & event kind
        val signals = Signals.of(note, amount.sign, yieldKind) ?: return null
        val counterparty = extractCounterparty(note.title, note.text, signals.isInterest, signals.isDividend, signals.isCashWithdrawal)
        val ownTransfer = if (detectOwnTransfers) ownTransferKind(note.lower, signals, counterparty, referenceAccountName, bankName) else null
        val isAutoRefund = signals.isIncoming && !signals.isYield && ownTransfer != EventKind.OWN_TOPUP_TRANSFER &&
            MerchantNameExtractor.isAutoRefundMerchant(counterparty, note.combined)
        val kind = when {
            signals.isInterest -> EventKind.INTEREST
            signals.isDividend -> EventKind.DIVIDEND
            signals.isCashWithdrawal -> EventKind.CASH_WITHDRAWAL
            ownTransfer != null -> ownTransfer
            signals.isExplicitRefund || isAutoRefund -> EventKind.REFUND
            signals.isIncoming -> EventKind.INCOMING_TRANSFER
            outgoingTransferKeywords.any { note.lower.contains(it) } -> EventKind.OUTGOING_TRANSFER
            else -> EventKind.CARD_EXPENSE
        }
        return booking(
            kind = kind,
            signedCents = if (signals.isIncoming) amount.absCents else -amount.absCents,
            amountCents = amount.absCents,
            merchantName = displayMerchant(kind, counterparty, signals.isIncoming, referenceAccountName, bankName),
            rawPurpose = note.combined,
            postTimeMillis = postTimeMillis,
            targetAccountId = targetAccountId
        )
    }

    /** Whitespace-normalized texts of a notification; balance figures are cut out of text and subtext. */
    private class NotificationText(val title: String, val text: String, val combined: String) {
        val lower = combined.lowercase(Locale.GERMANY)

        companion object {
            fun of(title: String?, text: String?, subText: String?): NotificationText? {
                val cleanTitle = title.orEmpty().replace(whitespaceRegex, " ").trim()
                val cleanText = text.orEmpty().replace(whitespaceRegex, " ").trim()
                    .replace(balanceClauseRegex, " ").replace(whitespaceRegex, " ").trim()
                val cleanSub = subText.orEmpty().replace(whitespaceRegex, " ").trim()
                    .replace(balanceClauseRegex, " ").trim()
                if (cleanTitle.isEmpty() && cleanText.isEmpty()) return null
                val combined = listOf(cleanTitle, cleanText, cleanSub)
                    .filter { it.isNotBlank() }
                    .joinToString(" · ")
                return NotificationText(cleanTitle, cleanText, combined)
            }
        }
    }

    private fun isSecurityOrAlert(note: NotificationText): Boolean =
        ignoredSecurityOrAlertKeywords.any { note.lower.contains(it) } ||
            ignoredSecurityWordRegex.containsMatchIn(note.combined) ||
            confirmationCodeRegex.containsMatchIn(note.combined)

    /** [EventKind.DIVIDEND], [EventKind.INTEREST] or null; a dividend is never interest. */
    private fun yieldKindOf(note: NotificationText): EventKind? {
        val lower = note.lower
        if (lower.contains("dividende") || lower.contains("dividend") || lower.contains("ausschüttung")) return EventKind.DIVIDEND
        val isInterest = MerchantNameExtractor.isInterestText(note.combined) ||
            lower.contains("zinsen erhalten") ||
            lower.contains("zinszahlung") ||
            lower.contains("interest received")
        return if (isInterest) EventKind.INTEREST else null
    }

    private fun isInvestment(note: NotificationText): Boolean =
        ignoredInvestmentKeywords.any { note.lower.contains(it) } || ignoredInvestmentWordRegex.containsMatchIn(note.combined)

    /** Booked euro amount: [absCents] > 0, [sign] -1/+1 when the amount carries one, else 0. */
    private class EuroAmount(val absCents: Long, val sign: Int)

    private fun readEuroAmount(note: NotificationText): EuroAmount? {
        // A title like "Kontostand 1.234,56 €" is a balance, not a booking
        val titleForAmount = note.title.replace(balanceClauseRegex, " ")
        val textMatch = euroAmountRegex.find(note.text)
        val source = if (textMatch != null) note.text else titleForAmount
        val amountMatch = textMatch ?: euroAmountRegex.find(titleForAmount) ?: return null
        // A payment in a foreign currency: the first amount is not in euro, a euro amount after it is only a fee
        // ("50,00 USD … Gebühr 0,50 €"). The euro debit comes with the bank's statement, nothing is booked here.
        // Positions only compare within the string the euro amount came from (the title is read before the text).
        val foreignMatch = foreignAmountRegex.find(source)
        if (foreignMatch != null && foreignMatch.range.first < amountMatch.range.first) return null
        val token = amountMatch.value
        val absCents = CurrencyUtils.parseEuroInputToCents(token.replace('−', '-').replace("-", ""))
            ?.let { abs(it) } ?: return null
        if (absCents <= 0L) return null
        return EuroAmount(absCents, signOf(token))
    }

    /** What the wording and the amount's sign say about the direction of the money. */
    private class Signals(
        val isDividend: Boolean,
        val isInterest: Boolean,
        val isCashWithdrawal: Boolean,
        val isExplicitRefund: Boolean,
        val isIncoming: Boolean
    ) {
        val isYield get() = isDividend || isInterest

        companion object {
            /** Null without any clear payment/transfer/yield signal, so random marketing numbers with "€" aren't booked. */
            fun of(note: NotificationText, amountSign: Int, yieldKind: EventKind?): Signals? {
                val lower = note.lower
                val isYield = yieldKind != null
                val isCashWithdrawal = !isYield && cashWithdrawalKeywords.any { lower.contains(it) }
                val isExplicitRefund = !isYield && (
                    MerchantNameExtractor.isRefundKeyword(note.combined) ||
                        lower.contains("zurückerstattet") ||
                        lower.contains("refunded")
                    )
                val hasIncomingSignal = isYield || isExplicitRefund || amountSign > 0 ||
                    incomingKeywords.any { lower.contains(it) }
                val hasOutgoingSignal = isCashWithdrawal || amountSign < 0 ||
                    outgoingKeywords.any { lower.contains(it) } ||
                    (lower.contains("paid ") && !lower.contains("got paid") && !lower.contains("paid you"))
                if (!hasIncomingSignal && !hasOutgoingSignal) return null
                return Signals(
                    isDividend = yieldKind == EventKind.DIVIDEND,
                    isInterest = yieldKind == EventKind.INTEREST,
                    isCashWithdrawal = isCashWithdrawal,
                    isExplicitRefund = isExplicitRefund,
                    isIncoming = hasIncomingSignal && !isCashWithdrawal && amountSign >= 0
                )
            }
        }
    }

    /**
     * Own-account top-up or payout (e.g. "Einzahlung eingegangen" without third-party sender, or mentioning the
     * user's configured reference Girokonto): [EventKind.OWN_TOPUP_TRANSFER], [EventKind.OWN_PAYOUT_TRANSFER] or null.
     */
    private fun ownTransferKind(
        lower: String,
        signals: Signals,
        counterparty: String,
        referenceAccountName: String?,
        bankName: String
    ): EventKind? {
        val refLower = referenceAccountName?.trim()?.lowercase(Locale.GERMANY).orEmpty()
        val mentionsReferenceBank = refLower.length >= 3 && lower.contains(refLower)
        if (signals.isIncoming) {
            if (signals.isYield || signals.isExplicitRefund) return null
            val namesNoSender = counterparty.isBlank() ||
                counterparty.equals("Einzahlung", ignoreCase = true) ||
                counterparty.equals(bankName, ignoreCase = true) ||
                isGenericTitle(counterparty) ||
                MerchantNameExtractor.isGenericTechnicalLabel(counterparty)
            val isTopUp = mentionsReferenceBank ||
                ownTopUpKeywords.any { lower.contains(it) } ||
                ((lower.contains("einzahlung") || lower.contains("aufgeladen")) && namesNoSender)
            return if (isTopUp) EventKind.OWN_TOPUP_TRANSFER else null
        }
        if (signals.isCashWithdrawal) return null
        val namesNoRecipient = counterparty.isBlank() ||
            counterparty.equals("Auszahlung", ignoreCase = true) ||
            counterparty.equals(bankName, ignoreCase = true)
        val isPayout = mentionsReferenceBank ||
            lower.contains("auszahlung auf dein") ||
            lower.contains("referenzkonto") ||
            (lower.contains("auszahlung") && namesNoRecipient)
        return if (isPayout) EventKind.OWN_PAYOUT_TRANSFER else null
    }

    private fun displayMerchant(
        kind: EventKind,
        counterparty: String,
        isIncoming: Boolean,
        referenceAccountName: String?,
        bankName: String
    ): String = when (kind) {
        EventKind.INTEREST -> "Zinsen"
        EventKind.CASH_WITHDRAWAL -> "Geld abheben"
        EventKind.OWN_TOPUP_TRANSFER -> referenceAccountName?.takeIf { it.isNotBlank() } ?: "Eigene Einzahlung"
        EventKind.OWN_PAYOUT_TRANSFER -> referenceAccountName?.takeIf { it.isNotBlank() } ?: "Eigene Auszahlung"
        EventKind.DIVIDEND -> if (counterparty.isNotBlank() && !counterparty.equals("Dividende", true)) {
            "Dividende · $counterparty"
        } else {
            "Dividende"
        }
        else -> counterparty.ifBlank { if (isIncoming) "Geldeingang ($bankName)" else "Kartenzahlung" }
    }

    /** Dates the booking on the day of the push (Berlin time) and gives it its dedup key and hash. */
    private fun booking(
        kind: EventKind,
        signedCents: Long,
        amountCents: Long,
        merchantName: String,
        rawPurpose: String,
        postTimeMillis: Long,
        targetAccountId: Long
    ): ParsedNotification {
        val cal = Calendar.getInstance(DateUtils.berlinTimeZone, Locale.GERMANY).apply {
            timeInMillis = postTimeMillis
        }
        val ym = DateUtils.formatYearMonthKey(cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1)
        val day = cal.get(Calendar.DAY_OF_MONTH)
        val dateKey = DateUtils.makeDateKey(ym, day)

        // 2-minute bucket deduplicates Android group/summary re-posts while allowing real repeat purchases later the same day
        val twoMinuteBucket = postTimeMillis / 120_000L
        val normMerchant = merchantName.lowercase(Locale.GERMANY).trim()
        val dedupBasis = "$targetAccountId|$dateKey|$signedCents|$normMerchant|$twoMinuteBucket"
        val hashHex = sha256Short("tr_live|$dedupBasis")

        return ParsedNotification(
            kind = kind,
            signedCents = signedCents,
            amountCents = amountCents,
            merchantName = merchantName,
            rawPurpose = rawPurpose,
            yearMonth = ym,
            dayOfMonth = day,
            dateKey = dateKey,
            dedupWindowKey = dedupBasis,
            externalHash = "$HASH_PREFIX$hashHex"
        )
    }

    /**
     * Converts a [ParsedNotification] into an [ImportPreviewItem] using the exact same merchant rules,
     * category heuristics, Fixposten matching, and duplicate checks as CSV/PSD2 imports.
     */
    fun toImportPreviewItem(
        parsed: ParsedNotification,
        targetAccount: AccountEntity,
        allAccounts: List<AccountEntity>,
        categories: List<CategoryEntity>,
        rules: List<MerchantRuleEntity>,
        existingTransactions: List<TransactionEntity>,
        existingHashes: Set<String>,
        fixedItems: List<FixedItemEntity>
    ): ImportPreviewItem {
        val typeLabel = when (parsed.kind) {
            EventKind.INTEREST -> "interest_payout"
            EventKind.REFUND -> "card_refund"
            EventKind.CASH_WITHDRAWAL -> "atm_withdrawal"
            EventKind.INCOMING_TRANSFER, EventKind.DIVIDEND -> "transfer_inbound"
            EventKind.OUTGOING_TRANSFER -> "sepa_outbound"
            else -> "card_transaction"
        }
        val amountFormatted = (if (parsed.signedCents < 0) "-" else "") +
            String.format(Locale.GERMANY, "%d,%02d", parsed.amountCents / 100, parsed.amountCents % 100)
        val isoDate = String.format(
            Locale.US,
            "%04d-%02d-%02d",
            parsed.dateKey / 10000,
            (parsed.dateKey / 100) % 100,
            parsed.dateKey % 100
        )
        fun q(v: String) = "\"" + v.replace("\"", "\"\"") + "\""
        val syntheticCsv = buildString {
            appendLine("\"Datum\";\"Typ\";\"Auftraggeber\";\"Buchungstext\";\"Betrag\"")
            appendLine("${q(isoDate)};${q(typeLabel)};${q(parsed.merchantName)};${q(parsed.rawPurpose)};${q(amountFormatted)}")
        }
        val parseResult = CsvBankImporter.parseCsv(
            csvContent = syntheticCsv,
            targetAccount = targetAccount,
            allAccounts = allAccounts,
            categories = categories,
            rules = rules,
            existingTransactions = existingTransactions,
            existingHashes = existingHashes,
            fixedItems = fixedItems,
            matchLiveCaptures = false
        )
        val baseItem = parseResult.items.firstOrNull()
        val isDup = parsed.externalHash in existingHashes || (baseItem?.isDuplicate == true)

        // Explicit refund notifications (even for non-Amazon merchants like Zalando/H&M) become REFUND
        val forcedType = when {
            parsed.kind == EventKind.REFUND -> TransactionType.REFUND
            parsed.kind == EventKind.CASH_WITHDRAWAL -> TransactionType.TRANSFER
            else -> baseItem?.type ?: if (parsed.signedCents < 0) TransactionType.EXPENSE else TransactionType.INCOME
        }
        val matchedPriorExpense = if (forcedType == TransactionType.REFUND && baseItem?.linkedRefundTxId == null) {
            existingTransactions
                .filter { tx ->
                    !tx.isHidden &&
                        !tx.isAutoGeneratedFixed &&
                        tx.type == TransactionType.EXPENSE &&
                        tx.merchantName.equals(parsed.merchantName, ignoreCase = true) &&
                        tx.amountCents >= parsed.amountCents
                }
                .maxByOrNull { it.dateKey }
        } else null

        val resolvedCategoryId = when {
            forcedType == TransactionType.TRANSFER -> null
            parsed.kind == EventKind.DIVIDEND && baseItem?.categoryId == null -> {
                categories.firstOrNull { it.name.equals("Zinsen", ignoreCase = true) }?.id
                    ?: categories.firstOrNull { it.isIncome }?.id
            }
            forcedType == TransactionType.REFUND -> baseItem?.categoryId ?: matchedPriorExpense?.categoryId
            else -> baseItem?.categoryId
        }

        return if (baseItem != null) {
            baseItem.copy(
                merchantName = if (parsed.kind == EventKind.DIVIDEND) parsed.merchantName else baseItem.merchantName,
                type = forcedType,
                categoryId = resolvedCategoryId,
                externalHash = parsed.externalHash,
                isDuplicate = isDup,
                isSelectedForImport = !isDup,
                isRefundDetected = forcedType == TransactionType.REFUND,
                linkedRefundTxId = baseItem.linkedRefundTxId ?: matchedPriorExpense?.id,
                needsCategoryReview = forcedType != TransactionType.TRANSFER && resolvedCategoryId == null
            )
        } else {
            ImportPreviewItem(
                id = "1_${parsed.externalHash}",
                merchantName = parsed.merchantName,
                rawPurpose = parsed.rawPurpose,
                amountCents = parsed.amountCents,
                type = forcedType,
                yearMonth = parsed.yearMonth,
                dayOfMonth = parsed.dayOfMonth,
                dateKey = parsed.dateKey,
                accountId = targetAccount.id,
                categoryId = resolvedCategoryId,
                externalHash = parsed.externalHash,
                isDuplicate = isDup,
                isRefundDetected = forcedType == TransactionType.REFUND,
                needsCategoryReview = forcedType != TransactionType.TRANSFER && resolvedCategoryId == null,
                isSelectedForImport = !isDup,
                linkedRefundTxId = matchedPriorExpense?.id
            )
        }
    }

    private fun extractCounterparty(
        title: String,
        text: String,
        isInterest: Boolean,
        isDividend: Boolean,
        isCashWithdrawal: Boolean
    ): String {
        if (isInterest) return "Zinsen"
        if (isCashWithdrawal) return "Geld abheben"

        // 1. Check explicit patterns in notification body first ("bei REWE bezahlt", "von Max Mustermann erhalten", "at Starbucks")
        val bodyPatterns = listOf(
            Regex("""(?i)\bbei\s+(.+?)\s+(?:bezahlt|gezahlt|ausgegeben|eingekauft)\b"""),
            Regex("""(?i)\b(?:zahlung|kartenzahlung|einkauf)\s+bei\s+(.+?)(?:\s+über|\s+für|[.!]?$)"""),
            Regex("""(?i)\b(?:rückerstattung|erstattung|gutschrift)\s+von\s+(.+?)(?:\s+über|\s+erhalten|[.!]?$)"""),
            Regex("""(?i)\bvon\s+(.+?)\s+(?:erhalten|eingegangen|gutgeschrieben)\b"""),
            Regex("""(?i)\büberweisung\s+von\s+(.+?)(?:\s+über|[.!]?$)"""),
            Regex("""(?i)\ban\s+(.+?)\s+(?:gesendet|überwiesen|ueberwiesen|gezahlt)\b"""),
            Regex("""(?i)^(.+?)\s+hat\s+dir\b"""),
            Regex("""(?i)^(.+?)\s+(?:sent|paid)\s+you\b"""),
            Regex("""(?i)\b(?:paid|spent)\s+[^\s]+\s+(?:€|EUR)?\s*at\s+(.+?)[.!]?$"""),
            Regex("""(?i)\bat\s+(.+?)\s+for\s+"""),
            Regex("""(?i)\bdividende\s+(?:von\s+|für\s+)?(.+?)(?:\s+erhalten|[.!]?$)""")
        )
        for (regex in bodyPatterns) {
            val candidate = regex.find(text)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            // Skip false captures where "von <500,00 €> ist eingegangen" matched the amount instead of a sender name
            if (euroAmountRegex.containsMatchIn(candidate)) continue
            val cleaned = cleanMerchantCandidate(candidate)
            if (cleaned.isNotBlank() && !isGenericTitle(cleaned)) {
                return cleaned
            }
        }

        // 2. If notification title itself is the merchant name (e.g. Title = "REWE", Text = "Du hast 12,49 € bezahlt")
        val cleanedTitle = cleanMerchantCandidate(title)
        if (cleanedTitle.isNotBlank() && !isGenericTitle(cleanedTitle) && !euroAmountRegex.matches(cleanedTitle)) {
            return cleanedTitle
        }

        // 3. Fallback: strip amount and boilerplate verbs from text
        var stripped = text.replace(euroAmountRegex, " ")
        stripped = stripped
            .replace(Regex("(?i)\\b(du hast|sie haben|zahlung|kartenzahlung|bezahlt|gezahlt|erhalten|eingegangen|gesendet|überweisung|ueberweisung|lastschrift|rückerstattung|erstattung|dividende|bei|von|an|über|fuer|für|you paid|you received" +
                "|neuer|neue|umsatz|kontoumsatz|kartenumsatz|buchung|belastung|belastet|abbuchung|abgebucht" +
                "|zahlungseingang|zahlungsausgang|geldeingang|auf (?:dein(?:em)?|ihr(?:em)?) (?:giro)?konto|girokonto|kreditkarte|karte|konto|geld" +
                "|sind|ist|wurde|wurden|hat|dir)\\b"), " ")
            .replace(Regex("\\s*:\\s*"), " ")
            .replace(Regex("\\s+"), " ")
            .trim(' ', '.', '!', '-', '–', ':', '·', ',')
        val fallback = cleanMerchantCandidate(stripped)
        if (fallback.isNotBlank() && !isGenericTitle(fallback)) {
            return fallback
        }
        return if (isDividend) "Dividende" else ""
    }

    private fun cleanMerchantCandidate(raw: String): String {
        val trimmed = raw.replace(euroAmountRegex, " ").replace(Regex("\\s+"), " ").trim(' ', '.', '!', ',', '-', '–', ':')
        if (trimmed.length < 2) return ""
        val base = MerchantNameExtractor.extractBaseName(trimmed, trimmed)
        return MerchantNameRefiner.refine(base, trimmed)
    }

    private fun isGenericTitle(text: String): Boolean {
        val norm = text.trim().lowercase(Locale.GERMANY)
        return norm in genericNotificationTitles ||
            norm in LiveCaptureBanks.lowerCaseNames ||
            MerchantNameExtractor.isGenericTechnicalLabel(norm)
    }

    /** -1 for "-12,50 €" / "EUR −12,50", +1 for "+500 €", 0 when the amount carries no sign. */
    private fun signOf(amountToken: String): Int {
        val beforeDigits = amountToken.takeWhile { !it.isDigit() }
        return when {
            beforeDigits.any { it == '-' || it == '−' } -> -1
            beforeDigits.contains('+') -> 1
            else -> 0
        }
    }

    private fun sha256Short(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return bytes.take(10).joinToString("") { "%02x".format(it) }
    }
}
