package com.example.domain

/**
 * Extracts concise, clean merchant display names from verbose German bank/PayPal transfer text,
 * and classifies refunds and heuristic categories.
 */
object MerchantNameExtractor {

    private val knownMerchants = listOf(
        "REWE" to "Lebensmittel",
        "EDEKA" to "Lebensmittel",
        "ALDI" to "Lebensmittel",
        "LIDL" to "Lebensmittel",
        "PENNY" to "Lebensmittel",
        "NETTO" to "Lebensmittel",
        "KAUFLAND" to "Lebensmittel",
        "ROSSMANN" to "Drogerie",
        "DM-DROGERIE" to "Drogerie",
        "DM " to "Drogerie",
        "DEICHMANN" to "Shopping",
        "ZALANDO" to "Shopping",
        "AMAZON" to "Shopping",
        "AMZN" to "Shopping",
        "ALIEXPRESS" to "Shopping",
        "ALI EXPRESS" to "Shopping",
        "H&M" to "Shopping",
        "IKEA" to "Wohnen",
        "MEDIA MARKT" to "Elektronik",
        "MEDIAMARKT" to "Elektronik",
        "SATURN" to "Elektronik",
        "APPLE" to "Elektronik",
        "SPOTIFY" to "Abos & Streaming",
        "NETFLIX" to "Abos & Streaming",
        "DISNEY" to "Abos & Streaming",
        "TELEKOM" to "Internet & Mobilfunk",
        "VODAFONE" to "Internet & Mobilfunk",
        "O2 " to "Internet & Mobilfunk",
        "1&1" to "Internet & Mobilfunk",
        "DEUTSCHE BAHN" to "Mobilität",
        "DB VERTRIEB" to "Mobilität",
        "BVG" to "Mobilität",
        "MVG" to "Mobilität",
        "UBER" to "Mobilität",
        "ARAL" to "Mobilität",
        "SHELL" to "Mobilität",
        "TOTALENERGIES" to "Mobilität",
        "LIEFERANDO" to "Essen & Trinken",
        "WOLT" to "Essen & Trinken",
        "MCDONALDS" to "Essen & Trinken",
        "MCDONALD" to "Essen & Trinken",
        "STARBUCKS" to "Essen & Trinken",
        "BÄCKEREI" to "Essen & Trinken",
        "ALLIANZ" to "Versicherungen",
        "HUK-COBURG" to "Versicherungen",
        "HUK24" to "Versicherungen",
        "ERGO" to "Versicherungen",
        "AXA" to "Versicherungen",
        "TK " to "Versicherungen",
        "TECHNIKER KRANKENKASSE" to "Versicherungen",
        "AOK" to "Versicherungen",
        "VATTENFALL" to "Wohnen",
        "E.ON" to "Wohnen",
        "BAFÖG" to "Einkommen",
        "BAFOEG" to "Einkommen",
        "GEHALT" to "Einkommen",
        "LOHN" to "Einkommen",
        "KINDERGELD" to "Einkommen",
        "BOOKING.COM" to "Urlaub",
        "AIRBNB" to "Urlaub",
        "LUFTHANSA" to "Urlaub",
        "RYANAIR" to "Urlaub",
        "FITX" to "Freizeit & Sport",
        "MCFIT" to "Freizeit & Sport",
        "URBAN SPORTS" to "Freizeit & Sport",
        "APOTHEKE" to "Gesundheit"
    )

    private val noisePatterns = listOf(
        Regex("(?i)^pp\\.\\d+\\.pp\\s*[.,\\-]*\\s*"),
        Regex("(?i)^paypal\\s*\\*\\s*"),
        Regex("(?i)^sepa[-\\s]*(basis)?lastschrift\\s*"),
        Regex("(?i)^kartenzahlung\\s*[:\\-–]?\\s*"),
        Regex("(?i)^kartentransaktion\\s*[:\\-–]?\\s*"),
        Regex("(?i)^card[\\s_]+(transaction|payment|purchase|refund)\\s*[:\\-–]?\\s*"),
        Regex("(?i)^(debit|visa|mastercard)\\s*(card)?\\s*[:\\-–]?\\s*"),
        Regex("(?i)^ec[-\\s]*pos\\s*"),
        Regex("(?i)^lastschrift\\s*"),
        Regex("(?i)^(sepa[-\\s]*)?(eingehende|ausgehende|echtzeit[-\\s]*)?(überweisung|ueberweisung)\\s*(von|an)?\\s*"),
        Regex("(?i)^(incoming|outgoing|instant|bank|sepa)[-\\s]+transfer\\s*(from|to)?\\s*"),
        Regex("(?i)^gutschrift\\s*(von)?\\s*"),
        Regex("(?i)^dauerauftrag\\s*"),
        Regex("(?i)\\bsagt\\s+danke.*$"),
        Regex("(?i)\\bihr\\s+einkauf\\s+bei\\s*"),
        Regex("(?i)\\bmandatsreferenz.*$"),
        Regex("(?i)\\bgläubiger-?id.*$"),
        Regex("(?i)\\bend-to-end.*$"),
        Regex("(?i)\\beref\\+.*$"),
        Regex("(?i)\\bmref\\+.*$"),
        Regex("(?i)\\bcred\\+.*$"),
        Regex("(?i)\\bdatum\\s+\\d{2}\\.\\d{2}\\.\\d{2,4}.*$"),
        Regex("(?i)\\b\\d{2}\\.\\d{2}\\.\\d{2,4}\\b"),
        Regex("\\b[A-Z]{2}\\d{2}[A-Z0-9]{10,30}\\b"),
        Regex("//.*$"),
        Regex("\\b\\d{5,}\\b")
    )

    private val genericTechnicalLabels = setOf(
        "card_transaction",
        "card transaction",
        "card_payment",
        "card payment",
        "card_purchase",
        "card purchase",
        "card_refund",
        "card refund",
        "card_payout",
        "card payout",
        "kartentransaktion",
        "kartenzahlung",
        "kartenzahlung (ohne händler)",
        "karten-rückerstattung",
        "transfer_instant_inbound",
        "transfer_instant_outbound",
        "transfer_inbound",
        "transfer_outbound",
        "sepa_inbound",
        "sepa_outbound",
        "sepa_instant_inbound",
        "sepa_instant_outbound",
        "instant_transfer",
        "instant transfer",
        "incoming_transfer",
        "incoming transfer",
        "outgoing_transfer",
        "outgoing transfer",
        "bank_transfer",
        "bank transfer",
        "transfer",
        "eingehende überweisung",
        "ausgehende überweisung",
        "echtzeit-überweisung",
        "echtzeitüberweisung",
        "sepa-überweisung",
        "sepa überweisung",
        "sepa-gutschrift",
        "sepa gutschrift",
        "sepa-lastschrift",
        "sepa lastschrift",
        "einzahlung",
        "auszahlung",
        "einzahlung (überweisung)",
        "auszahlung (überweisung)",
        "deposit",
        "withdrawal",
        "cash_in",
        "cash_out",
        "top_up",
        "topup",
        "wallet_top_up",
        "interest_payout",
        "interest_payment",
        "interest",
        "saveback",
        "round_up",
        "roundup",
        "cashback",
        "payment",
        "purchase",
        "buchung",
        "buchung (ohne händler)",
        "unbekannte buchung",
        "lastschrift",
        "überweisung",
        "gutschrift"
    )

    private val technicalSnakeCaseRegex = Regex("^[a-z]+(_[a-z0-9]+)+$")

    /**
     * Returns true if the given string is merely a technical bank/Trade Republic event type
     * or generic placeholder rather than an actual merchant name.
     */
    fun isGenericTechnicalLabel(text: String): Boolean {
        val norm = text.trim().lowercase().replace(Regex("\\s+"), " ")
        if (norm.isEmpty()) return true
        if (norm in genericTechnicalLabels) return true
        if (technicalSnakeCaseRegex.matches(norm)) return true
        return false
    }

    /**
     * Converts raw technical event types (e.g. `card_transaction`, `transfer_instant_inbound`)
     * into readable German labels when no actual merchant/counterparty name exists in the CSV row.
     */
    fun friendlyLabelForTechnicalType(
        rawType: String,
        isRefund: Boolean = false
    ): String {
        val norm = rawType.trim().lowercase().replace('-', '_')
        return when {
            norm.contains("interest") || norm.contains("zins") -> "Zinsen"
            norm.contains("saveback") -> "Trade Republic Saveback"
            norm.contains("round_up") || norm.contains("roundup") -> "Trade Republic Round-up"
            norm.contains("cashback") -> "Cashback"
            norm.contains("card_refund") || (norm.contains("card") && isRefund) -> "Karten-Rückerstattung"
            norm.contains("card") || norm.contains("karten") -> "Kartenzahlung (ohne Händler)"
            norm.contains("inbound") || norm.contains("incoming") || norm.contains("deposit") ||
                norm.contains("cash_in") || norm.contains("top_up") || norm.contains("einzahlung") ->
                "Einzahlung (Überweisung)"
            norm.contains("outbound") || norm.contains("outgoing") || norm.contains("withdrawal") ||
                norm.contains("cash_out") || norm.contains("auszahlung") ->
                "Auszahlung (Überweisung)"
            norm.contains("transfer") || norm.contains("sepa") -> "Überweisung"
            isRefund -> "Rückerstattung (ohne Händler)"
            else -> "Buchung (ohne Händler)"
        }
    }

    private val nonBrandCategoryKeywords = setOf("BÄCKEREI", "APOTHEKE", "GEHALT", "LOHN")

    // Precompiled once at class load so large CSV imports (800+ rows) do not recompile 70+ regexes per row.
    private val precompiledBrandMatchers: List<Pair<Regex, String>> = knownMerchants
        .map { it.first.trim() }
        .filter { it !in nonBrandCategoryKeywords }
        .map { trimmedKey ->
            Regex("(?<![\\p{L}\\p{N}])${Regex.escape(trimmedKey)}(?![\\p{L}\\p{N}])") to formatBrandDisplay(trimmedKey)
        }

    private val trailingCountryRegex = Regex("\\s+(DE|DEU|GERMANY|LU|LUX|IE|NL|GB)$", RegexOption.IGNORE_CASE)
    private val trailingStoreNumRegex = Regex("\\s+#?\\d{2,6}$")
    private val legalSuffixRegex = Regex("\\s+(GmbH|AG|SE|KG|UG|Co\\.|Inc\\.|Ltd\\.|S\\.a\\.r\\.l\\.?)\\b.*$", RegexOption.IGNORE_CASE)
    private val multiSpaceRegex = Regex("\\s+")

    /** Display name of a merchant: [extractBaseName] plus the recognition of brands, branches and payment providers. */
    fun extractCleanName(rawText: String, fallbackMerchant: String = ""): String =
        MerchantNameRefiner.refine(
            name = extractBaseName(rawText, fallbackMerchant),
            source = fallbackMerchant.ifBlank { rawText }
        )

    /** Must stay stable: the duplicate hash of imported bookings is built from it. */
    fun extractBaseName(rawText: String, fallbackMerchant: String = ""): String {
        val source = if (fallbackMerchant.isNotBlank()) fallbackMerchant else rawText
        val upper = source.uppercase()

        // Match well-known German brands cleanly using whole-word boundaries so substrings
        // inside unrelated names (e.g. "Huber" -> "Uber", "Vivaldi" -> "Aldi") never collide.
        for ((brandRegex, displayName) in precompiledBrandMatchers) {
            if (brandRegex.containsMatchIn(upper)) {
                return displayName
            }
        }

        var cleaned = source.trim()
        for (pattern in noisePatterns) {
            cleaned = cleaned.replace(pattern, " ")
        }

        // Take the first meaningful clause before commas, semicolons, middle dots, or multiple spaces
        cleaned = cleaned
            .split(" · ", "·", ",", ";", "|", "  ")
            .map { it.trim() }
            .firstOrNull { it.length >= 2 }
            ?: cleaned

        // Trim trailing city/country suffixes and store numbers
        cleaned = cleaned
            .replace(trailingCountryRegex, "")
            .replace(trailingStoreNumRegex, "")
            .replace(legalSuffixRegex, "")
            .replace(multiSpaceRegex, " ")
            .trim(' ', '-', '.', '*', '/', ':')

        if (cleaned.isBlank()) {
            cleaned = source.trim().take(28)
        }

        // Convert ALL CAPS bank strings into clean Title Case (except short acronyms <= 3 chars)
        return if (cleaned.length > 3 && cleaned == cleaned.uppercase()) {
            cleaned.lowercase().split(" ").joinToString(" ") { word ->
                word.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
            }.take(32)
        } else {
            cleaned.take(32)
        }
    }

    private fun formatBrandDisplay(key: String): String {
        return when (key) {
            "REWE", "EDEKA", "ALDI", "LIDL", "PENNY", "NETTO", "IKEA", "H&M", "DM", "BVG", "MVG", "AOK", "TK", "O2", "1&1", "E.ON" -> key
            "AMZN" -> "Amazon"
            "ALIEXPRESS", "ALI EXPRESS" -> "AliExpress"
            "DM-DROGERIE" -> "dm"
            "MEDIA MARKT", "MEDIAMARKT" -> "MediaMarkt"
            "DB VERTRIEB", "DEUTSCHE BAHN" -> "Deutsche Bahn"
            "BAFÖG", "BAFOEG" -> "BAföG"
            "HUK-COBURG" -> "HUK-COBURG"
            "BOOKING.COM" -> "Booking.com"
            "MCDONALD", "MCDONALDS" -> "McDonald's"
            "FITX" -> "FitX"
            "MCFIT" -> "McFIT"
            else -> key.lowercase().split(" ").joinToString(" ") { w ->
                w.replaceFirstChar { it.titlecase() }
            }
        }
    }

    // Brands need whole words like in extractBaseName ("Huber" is no Uber, "Ergotherapie" no ERGO). Generic words keep
    // the substring match so that "Stadtbäckerei", "Marienapotheke" or "Lohnzahlung" are still recognised.
    private val categoryMatchers: List<Pair<(String) -> Boolean, String>> = knownMerchants.map { (key, categoryName) ->
        val trimmedKey = key.trim()
        val matcher: (String) -> Boolean = if (trimmedKey in nonBrandCategoryKeywords) {
            { combined -> combined.contains(trimmedKey) }
        } else {
            val regex = Regex("(?<![\\p{L}\\p{N}])${Regex.escape(trimmedKey)}(?![\\p{L}\\p{N}])")
            ({ combined -> regex.containsMatchIn(combined) })
        }
        matcher to categoryName
    }

    fun guessCategoryName(merchantName: String, rawPurpose: String): String? {
        val combined = "${merchantName.uppercase()} ${rawPurpose.uppercase()}"
        if (isInterestText(combined)) return "Zinsen"
        MerchantNameRefiner.brandCategory(merchantName)?.let { return it }
        for ((matches, categoryName) in categoryMatchers) {
            if (matches(combined)) return categoryName
        }
        return when {
            combined.contains("MIETE") || combined.contains("STROM") || combined.contains("RUNDFUNK") -> "Wohnen"
            combined.contains("VERSICHERUNG") || combined.contains("HAFTPFLICHT") || combined.contains("HAUSRAT") -> "Versicherungen"
            combined.contains("RESTAURANT") || combined.contains("CAFE") || combined.contains("PIZZA") || combined.contains("DÖNER") -> "Essen & Trinken"
            combined.contains("TANKSTELLE") || combined.contains("PARKEN") || combined.contains("TICKET") -> "Mobilität"
            combined.contains("HOTEL") || combined.contains("FLUG") || combined.contains("URLAUB") -> "Urlaub"
            combined.contains("GEHALT") || combined.contains("LOHN") || combined.contains("BAFÖG") -> "Einkommen"
            else -> null
        }
    }

    fun isInterestText(text: String): Boolean {
        val lower = text.lowercase()
        return lower.contains("zinsen") ||
            lower.contains("zinsgutschrift") ||
            lower.contains("zins_gutschrift") ||
            lower.contains("zinszahlung") ||
            lower.contains("zinsabrechnung") ||
            lower.contains("habenzinsen") ||
            lower.contains("tagesgeldzins") ||
            lower.contains("interest_payout") ||
            lower.contains("interest_payment") ||
            lower.contains("interest_credit") ||
            Regex("\\binterest(\\s+payment|\\s+payout|\\s+credit)?\\b").containsMatchIn(lower)
    }

    fun isTradeRepublicInterest(
        sourceAccountName: String,
        merchantOrCounterparty: String,
        rawPurpose: String,
        signedCents: Long
    ): Boolean {
        if (signedCents <= 0L) return false
        val combined = "$merchantOrCounterparty $rawPurpose"
        if (isInterestText(combined)) return true
        // Trade Republic sometimes labels interest payouts simply as "Trade Republic" / "Trade Republic Bank GmbH"
        val isTrAccount = sourceAccountName.contains("trade republic", ignoreCase = true)
        val lower = combined.lowercase()
        if (isTrAccount &&
            (lower.contains("trade republic") || lower.contains("cash") || lower.contains("payout")) &&
            !lower.contains("einzahlung") &&
            !lower.contains("auszahlung") &&
            !lower.contains("überweisung") &&
            !lower.contains("ueberweisung") &&
            !lower.contains("kauf") &&
            !lower.contains("verkauf") &&
            !lower.contains("sparplan") &&
            !lower.contains("dividende") &&
            !lower.contains("card") &&
            !lower.contains("kartenzahlung")
        ) {
            return true
        }
        return false
    }

    /**
     * Returns true ONLY for merchants whose positive incoming transfers/credits should automatically
     * be classified as a refund (Amazon and AliExpress). All other positive incoming bookings stay
     * normal INCOME so the user can decide manually whether to mark them as a refund.
     */
    fun isAutoRefundMerchant(merchantOrCounterparty: String, rawPurpose: String = ""): Boolean {
        val combined = "$merchantOrCounterparty $rawPurpose".lowercase()
        // A salary from Amazon as employer is income, not a refund of a purchase
        if (isRegularIncomeText(combined)) return false
        return combined.contains("amazon") ||
            Regex("\\bamzn\\b").containsMatchIn(combined) ||
            combined.contains("aliexpress") ||
            combined.contains("ali express")
    }

    /** Salary, regular income or interest: never a shopping refund. */
    private fun isRegularIncomeText(lower: String): Boolean =
        lower.contains("gehalt") || lower.contains("lohn") || lower.contains("bafög") ||
            lower.contains("bafoeg") || lower.contains("kindergeld") || lower.contains("rente") ||
            isInterestText(lower)

    fun isRefundKeyword(merchantOrPurpose: String): Boolean {
        val lower = merchantOrPurpose.lowercase()
        // Never treat salary/regular income/interest credits as shopping refunds
        if (isRegularIncomeText(lower)) return false
        return lower.contains("rückerstattung") ||
            lower.contains("rueckerstattung") ||
            lower.contains("rückzahlung") ||
            lower.contains("rueckzahlung") ||
            lower.contains("retoure") ||
            lower.contains("card_refund") ||
            lower.contains("card refund") ||
            lower.contains("chargeback") ||
            lower.contains("refund") ||
            lower.contains("storno") ||
            lower.contains("kaufpreiserstattung") ||
            lower.contains("erstattung")
    }
}
