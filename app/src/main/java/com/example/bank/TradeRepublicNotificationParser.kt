package com.example.bank

import com.example.data.model.AccountEntity
import com.example.data.model.CategoryEntity
import com.example.data.model.FixedItemEntity
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.domain.CsvBankImporter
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
 * Pure parser turning local Trade Republic (`de.traderepublic.app`) push notifications into structured
 * [ParsedNotification] bookings while strictly ignoring securities orders, savings plans, Saveback/Round-up,
 * price alerts, login/3DS codes, and declined payments.
 */
object TradeRepublicNotificationParser {

    const val PACKAGE_NAME = "de.traderepublic.app"
    const val HASH_PREFIX = "tr_notif_"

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

    private val euroAmountRegex = Regex(
        """([+-]?\s*(?:€\s*\d[\d.,]*|\d[\d.,]*\s*(?:€|EUR\b)))""",
        RegexOption.IGNORE_CASE
    )

    private val ignoredSecurityOrAlertKeywords = listOf(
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
        "abhebung"
    )

    fun isTradeRepublicPackage(packageName: String?): Boolean =
        packageName?.trim()?.equals(PACKAGE_NAME, ignoreCase = true) == true

    fun parse(
        title: String?,
        text: String?,
        subText: String? = null,
        postTimeMillis: Long = System.currentTimeMillis(),
        targetAccountId: Long = 0L,
        referenceAccountName: String? = null
    ): ParsedNotification? {
        val cleanTitle = title.orEmpty().replace(Regex("\\s+"), " ").trim()
        val cleanText = text.orEmpty().replace(Regex("\\s+"), " ").trim()
        val cleanSub = subText.orEmpty().replace(Regex("\\s+"), " ").trim()
        if (cleanTitle.isEmpty() && cleanText.isEmpty()) return null

        val combined = listOf(cleanTitle, cleanText, cleanSub)
            .filter { it.isNotBlank() }
            .joinToString(" · ")
        val lower = combined.lowercase(Locale.GERMANY)

        // 1. Drop security/3DS/declined/price-alert notifications immediately
        if (ignoredSecurityOrAlertKeywords.any { lower.contains(it) }) return null
        if (ignoredSecurityWordRegex.containsMatchIn(combined)) return null
        if (Regex("\\bcode\\s*:?\\s*\\d{4,8}\\b", RegexOption.IGNORE_CASE).containsMatchIn(combined)) return null

        // 2. Allow dividends & interest explicitly, otherwise drop securities/ETF/Sparplan/Saveback notifications
        val isDividend = lower.contains("dividende") || lower.contains("dividend") || lower.contains("ausschüttung")
        val isInterest = !isDividend && (
            MerchantNameExtractor.isInterestText(combined) ||
                lower.contains("zinsen erhalten") ||
                lower.contains("zinszahlung") ||
                lower.contains("interest received")
            )
        if (!isDividend && !isInterest &&
            (ignoredInvestmentKeywords.any { lower.contains(it) } || ignoredInvestmentWordRegex.containsMatchIn(combined))
        ) {
            return null
        }

        // 3. Extract Euro amount
        val amountMatch = euroAmountRegex.find(cleanText) ?: euroAmountRegex.find(cleanTitle) ?: return null
        val rawAmountToken = amountMatch.value
        val parsedAbsCents = CurrencyUtils.parseEuroInputToCents(rawAmountToken)?.let { abs(it) } ?: return null
        if (parsedAbsCents <= 0L) return null

        // 4. Classify direction & event kind
        val isCashWithdrawal = !isDividend && !isInterest && (
            lower.contains("abgehoben") ||
                lower.contains("bargeldabhebung") ||
                lower.contains("bargeldauszahlung") ||
                lower.contains("geldautomat") ||
                lower.contains("atm ") ||
                lower.contains("withdrew") ||
                lower.contains("cash withdrawal")
            )

        val isExplicitRefund = !isDividend && !isInterest && (
            MerchantNameExtractor.isRefundKeyword(combined) ||
                lower.contains("zurückerstattet") ||
                lower.contains("refunded")
            )

        val isExplicitIncoming = isDividend || isInterest || isExplicitRefund ||
            rawAmountToken.trimStart().startsWith("+") ||
            lower.contains("erhalten") ||
            lower.contains("eingegangen") ||
            lower.contains("gutgeschrieben") ||
            lower.contains("gutschrift") ||
            lower.contains("einzahlung") ||
            lower.contains("received") ||
            lower.contains("deposited") ||
            lower.contains("incoming transfer") ||
            lower.contains("überweisung von ") ||
            lower.contains("ueberweisung von ")

        val isExplicitOutgoing = isCashWithdrawal ||
            rawAmountToken.trimStart().startsWith("-") ||
            lower.contains("bezahlt") ||
            lower.contains("gezahlt") ||
            lower.contains("ausgegeben") ||
            lower.contains("gesendet") ||
            lower.contains("überwiesen an") ||
            lower.contains("ueberwiesen an") ||
            lower.contains("überweisung an") ||
            lower.contains("ueberweisung an") ||
            lower.contains("lastschrift") ||
            lower.contains("abgebucht") ||
            lower.contains("auszahlung") ||
            lower.contains("kartenzahlung") ||
            lower.contains("you paid") ||
            lower.contains("you spent") ||
            lower.contains("sent ") ||
            lower.contains("direct debit")

        // Require at least one clear payment/transfer/yield signal so random marketing numbers with "€" aren't booked
        if (!isExplicitIncoming && !isExplicitOutgoing) return null

        val isIncoming = isExplicitIncoming && !isCashWithdrawal && !rawAmountToken.trimStart().startsWith("-")
        val signedCents = if (isIncoming) parsedAbsCents else -parsedAbsCents

        val extractedMerchant = extractCounterparty(cleanTitle, cleanText, isInterest, isDividend, isCashWithdrawal)

        // Check whether this is an own-account top-up or payout (e.g. "Einzahlung eingegangen" without third-party sender,
        // or mentioning the user's configured reference Girokonto)
        val refLower = referenceAccountName?.trim()?.lowercase(Locale.GERMANY).orEmpty()
        val mentionsReferenceBank = refLower.length >= 3 && lower.contains(refLower)
        val isGenericOwnTopUp = isIncoming && !isInterest && !isDividend && !isExplicitRefund && (
            mentionsReferenceBank ||
                lower.contains("deine einzahlung") ||
                lower.contains("your deposit") ||
                lower.contains("einzahlung eingegangen") ||
                lower.contains("dein konto") ||
                lower.contains("deinem konto") ||
                lower.contains("eigenes konto") ||
                lower.contains("referenzkonto") ||
                ((lower.contains("einzahlung") || lower.contains("aufgeladen")) &&
                    (extractedMerchant.isBlank() ||
                        extractedMerchant.equals("Einzahlung", ignoreCase = true) ||
                        extractedMerchant.equals("Trade Republic", ignoreCase = true) ||
                        isGenericTitle(extractedMerchant) ||
                        MerchantNameExtractor.isGenericTechnicalLabel(extractedMerchant)))
            )
        val isGenericOwnPayout = !isIncoming && !isCashWithdrawal && (
            mentionsReferenceBank ||
                lower.contains("auszahlung auf dein") ||
                lower.contains("referenzkonto") ||
                (lower.contains("auszahlung") &&
                    (extractedMerchant.isBlank() ||
                        extractedMerchant.equals("Auszahlung", ignoreCase = true) ||
                        extractedMerchant.equals("Trade Republic", ignoreCase = true)))
            )

        val autoRefundByMerchant = isIncoming && !isInterest && !isDividend && !isGenericOwnTopUp &&
            MerchantNameExtractor.isAutoRefundMerchant(extractedMerchant, combined)

        val kind = when {
            isInterest -> EventKind.INTEREST
            isDividend -> EventKind.DIVIDEND
            isCashWithdrawal -> EventKind.CASH_WITHDRAWAL
            isGenericOwnTopUp -> EventKind.OWN_TOPUP_TRANSFER
            isGenericOwnPayout -> EventKind.OWN_PAYOUT_TRANSFER
            isExplicitRefund || autoRefundByMerchant -> EventKind.REFUND
            isIncoming -> EventKind.INCOMING_TRANSFER
            lower.contains("überweisung") || lower.contains("ueberweisung") ||
                lower.contains("lastschrift") || lower.contains("gesendet") ||
                lower.contains("direct debit") -> EventKind.OUTGOING_TRANSFER
            else -> EventKind.CARD_EXPENSE
        }

        val finalMerchant = when (kind) {
            EventKind.INTEREST -> "Zinsen"
            EventKind.CASH_WITHDRAWAL -> "Geld abheben"
            EventKind.OWN_TOPUP_TRANSFER -> referenceAccountName?.takeIf { it.isNotBlank() } ?: "Eigene Einzahlung"
            EventKind.OWN_PAYOUT_TRANSFER -> referenceAccountName?.takeIf { it.isNotBlank() } ?: "Eigene Auszahlung"
            EventKind.DIVIDEND -> if (extractedMerchant.isNotBlank() && !extractedMerchant.equals("Dividende", true)) {
                "Dividende · $extractedMerchant"
            } else {
                "Dividende"
            }
            else -> extractedMerchant.ifBlank {
                if (isIncoming) "Geldeingang (Trade Republic)" else "Kartenzahlung"
            }
        }

        val cal = Calendar.getInstance(DateUtils.berlinTimeZone, Locale.GERMANY).apply {
            timeInMillis = postTimeMillis
        }
        val year = cal.get(Calendar.YEAR)
        val month = cal.get(Calendar.MONTH) + 1
        val day = cal.get(Calendar.DAY_OF_MONTH)
        val ym = DateUtils.formatYearMonthKey(year, month)
        val dateKey = DateUtils.makeDateKey(ym, day)

        // 2-minute bucket deduplicates Android group/summary re-posts while allowing real repeat purchases later the same day
        val twoMinuteBucket = postTimeMillis / 120_000L
        val normMerchant = finalMerchant.lowercase(Locale.GERMANY).trim()
        val dedupBasis = "$targetAccountId|$dateKey|$signedCents|$normMerchant|$twoMinuteBucket"
        val hashHex = sha256Short("tr_live|$dedupBasis")

        return ParsedNotification(
            kind = kind,
            signedCents = signedCents,
            amountCents = parsedAbsCents,
            merchantName = finalMerchant,
            rawPurpose = combined,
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
            .replace(Regex("(?i)\\b(du hast|sie haben|zahlung|kartenzahlung|bezahlt|gezahlt|erhalten|eingegangen|gesendet|überweisung|ueberweisung|lastschrift|rückerstattung|erstattung|dividende|bei|von|an|über|fuer|für|you paid|you received)\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim(' ', '.', '!', '-', '–', ':', '·')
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
        return norm in genericNotificationTitles || MerchantNameExtractor.isGenericTechnicalLabel(norm)
    }

    private fun sha256Short(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return bytes.take(10).joinToString("") { "%02x".format(it) }
    }
}
