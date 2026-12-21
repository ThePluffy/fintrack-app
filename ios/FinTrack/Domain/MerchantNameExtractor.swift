import Foundation

/// Extracts concise merchant names from verbose German bank/PayPal texts, and classifies refunds and categories.
enum MerchantNameExtractor {
    private static let knownMerchants: [(String, String)] = [
        ("REWE", "Lebensmittel"), ("EDEKA", "Lebensmittel"), ("ALDI", "Lebensmittel"), ("LIDL", "Lebensmittel"), ("PENNY", "Lebensmittel"),
        ("NETTO", "Lebensmittel"), ("KAUFLAND", "Lebensmittel"), ("ROSSMANN", "Drogerie"), ("DM-DROGERIE", "Drogerie"),
        ("DM ", "Drogerie"), ("DEICHMANN", "Shopping"), ("ZALANDO", "Shopping"), ("AMAZON", "Shopping"), ("AMZN", "Shopping"),
        ("ALIEXPRESS", "Shopping"), ("ALI EXPRESS", "Shopping"), ("H&M", "Shopping"), ("IKEA", "Wohnen"), ("MEDIA MARKT", "Elektronik"),
        ("MEDIAMARKT", "Elektronik"), ("SATURN", "Elektronik"), ("APPLE", "Elektronik"), ("SPOTIFY", "Abos & Streaming"),
        ("NETFLIX", "Abos & Streaming"), ("DISNEY", "Abos & Streaming"), ("TELEKOM", "Internet & Mobilfunk"),
        ("VODAFONE", "Internet & Mobilfunk"), ("O2 ", "Internet & Mobilfunk"), ("1&1", "Internet & Mobilfunk"),
        ("DEUTSCHE BAHN", "Mobilität"), ("DB VERTRIEB", "Mobilität"), ("BVG", "Mobilität"), ("MVG", "Mobilität"), ("UBER", "Mobilität"),
        ("ARAL", "Mobilität"), ("SHELL", "Mobilität"), ("TOTALENERGIES", "Mobilität"), ("LIEFERANDO", "Essen & Trinken"),
        ("WOLT", "Essen & Trinken"), ("MCDONALDS", "Essen & Trinken"), ("MCDONALD", "Essen & Trinken"), ("STARBUCKS", "Essen & Trinken"),
        ("BÄCKEREI", "Essen & Trinken"), ("ALLIANZ", "Versicherungen"), ("HUK-COBURG", "Versicherungen"), ("HUK24", "Versicherungen"),
        ("ERGO", "Versicherungen"), ("AXA", "Versicherungen"), ("TK ", "Versicherungen"), ("TECHNIKER KRANKENKASSE", "Versicherungen"),
        ("AOK", "Versicherungen"), ("VATTENFALL", "Wohnen"), ("E.ON", "Wohnen"), ("BAFÖG", "Einkommen"), ("BAFOEG", "Einkommen"),
        ("GEHALT", "Einkommen"), ("LOHN", "Einkommen"), ("KINDERGELD", "Einkommen"), ("BOOKING.COM", "Urlaub"), ("AIRBNB", "Urlaub"),
        ("LUFTHANSA", "Urlaub"), ("RYANAIR", "Urlaub"), ("FITX", "Freizeit & Sport"), ("MCFIT", "Freizeit & Sport"),
        ("URBAN SPORTS", "Freizeit & Sport"), ("APOTHEKE", "Gesundheit"),
    ]

    private static let noisePatterns: [KRegex] = [
        "(?i)^pp\\.\\d+\\.pp\\s*[.,\\-]*\\s*",
        "(?i)^paypal\\s*\\*\\s*",
        "(?i)^sepa[-\\s]*(basis)?lastschrift\\s*",
        "(?i)^kartenzahlung\\s*[:\\-–]?\\s*",
        "(?i)^kartentransaktion\\s*[:\\-–]?\\s*",
        "(?i)^card[\\s_]+(transaction|payment|purchase|refund)\\s*[:\\-–]?\\s*",
        "(?i)^(debit|visa|mastercard)\\s*(card)?\\s*[:\\-–]?\\s*",
        "(?i)^ec[-\\s]*pos\\s*",
        "(?i)^lastschrift\\s*",
        "(?i)^(sepa[-\\s]*)?(eingehende|ausgehende|echtzeit[-\\s]*)?(überweisung|ueberweisung)\\s*(von|an)?\\s*",
        "(?i)^(incoming|outgoing|instant|bank|sepa)[-\\s]+transfer\\s*(from|to)?\\s*",
        "(?i)^gutschrift\\s*(von)?\\s*",
        "(?i)^dauerauftrag\\s*",
        "(?i)\\bsagt\\s+danke.*$",
        "(?i)\\bihr\\s+einkauf\\s+bei\\s*",
        "(?i)\\bmandatsreferenz.*$",
        "(?i)\\bgläubiger-?id.*$",
        "(?i)\\bend-to-end.*$",
        "(?i)\\beref\\+.*$",
        "(?i)\\bmref\\+.*$",
        "(?i)\\bcred\\+.*$",
        "(?i)\\bdatum\\s+\\d{2}\\.\\d{2}\\.\\d{2,4}.*$",
        "(?i)\\b\\d{2}\\.\\d{2}\\.\\d{2,4}\\b",
        "\\b[A-Z]{2}\\d{2}[A-Z0-9]{10,30}\\b",
        "//.*$",
        "\\b\\d{5,}\\b",
    ].map { KRegex($0) }

    private static let genericTechnicalLabels: Set<String> = [
        "card_transaction", "card transaction", "card_payment", "card payment", "card_purchase", "card purchase", "card_refund",
        "card refund", "card_payout", "card payout", "kartentransaktion", "kartenzahlung", "kartenzahlung (ohne händler)",
        "karten-rückerstattung", "transfer_instant_inbound", "transfer_instant_outbound", "transfer_inbound", "transfer_outbound",
        "sepa_inbound", "sepa_outbound", "sepa_instant_inbound", "sepa_instant_outbound", "instant_transfer", "instant transfer",
        "incoming_transfer", "incoming transfer", "outgoing_transfer", "outgoing transfer", "bank_transfer", "bank transfer", "transfer",
        "eingehende überweisung", "ausgehende überweisung", "echtzeit-überweisung", "echtzeitüberweisung", "sepa-überweisung",
        "sepa überweisung", "sepa-gutschrift", "sepa gutschrift", "sepa-lastschrift", "sepa lastschrift", "einzahlung", "auszahlung",
        "einzahlung (überweisung)", "auszahlung (überweisung)", "deposit", "withdrawal", "cash_in", "cash_out", "top_up", "topup",
        "wallet_top_up", "interest_payout", "interest_payment", "interest", "saveback", "round_up", "roundup", "cashback", "payment",
        "purchase", "buchung", "buchung (ohne händler)", "unbekannte buchung", "lastschrift", "überweisung", "gutschrift",
    ]
    private static let technicalSnakeCaseRegex = KRegex("^[a-z]+(_[a-z0-9]+)+$")

    /// True for a technical bank event type or a generic placeholder instead of a merchant name.
    static func isGenericTechnicalLabel(_ text: String) -> Bool {
        let norm = multiSpaceRegex.replace(text.trimmed.lowercased(), " ")
        return norm.isEmpty || genericTechnicalLabels.contains(norm) || technicalSnakeCaseRegex.matches(norm)
    }

    /// Readable German label for a raw event type when the row names no merchant.
    static func friendlyLabelForTechnicalType(_ rawType: String, _ isRefund: Bool = false) -> String {
        let n = rawType.trimmed.lowercased().replacing("-", "_")
        if n.hasAny(["interest", "zins"]) { return "Zinsen" }
        if n.has("saveback") { return "Trade Republic Saveback" }
        if n.hasAny(["round_up", "roundup"]) { return "Trade Republic Round-up" }
        if n.has("cashback") { return "Cashback" }
        if n.has("card_refund") || (n.has("card") && isRefund) { return "Karten-Rückerstattung" }
        if n.hasAny(["card", "karten"]) { return "Kartenzahlung (ohne Händler)" }
        if n.hasAny(["inbound", "incoming", "deposit", "cash_in", "top_up", "einzahlung"]) { return "Einzahlung (Überweisung)" }
        if n.hasAny(["outbound", "outgoing", "withdrawal", "cash_out", "auszahlung"]) { return "Auszahlung (Überweisung)" }
        if n.hasAny(["transfer", "sepa"]) { return "Überweisung" }
        return isRefund ? "Rückerstattung (ohne Händler)" : "Buchung (ohne Händler)"
    }

    private static let nonBrandCategoryKeywords: Set<String> = ["BÄCKEREI", "APOTHEKE", "GEHALT", "LOHN"]

    /// A keyword with a whole-word check; the fast literal search spares most texts the regex.
    private struct Matcher {
        let key: String
        let regex: KRegex?
        let value: String
        func matches(_ upper: String) -> Bool { upper.has(key) && (regex?.containsMatch(upper) ?? true) }
    }
    private static func wholeWord(_ key: String) -> KRegex { KRegex("(?<![\\p{L}\\p{N}])\(KRegex.escape(key))(?![\\p{L}\\p{N}])") }
    private static let brandMatchers: [Matcher] = knownMerchants.map { $0.0.trimmed }.filter { !nonBrandCategoryKeywords.contains($0) }
        .map { Matcher(key: $0, regex: wholeWord($0), value: formatBrandDisplay($0)) }
    // Generic words keep the substring match so that "Stadtbäckerei" or "Lohnzahlung" are still recognised
    private static let categoryMatchers: [Matcher] = knownMerchants.map { key, category in
        let k = key.trimmed
        return Matcher(key: k, regex: nonBrandCategoryKeywords.contains(k) ? nil : wholeWord(k), value: category)
    }

    private static let trailingCountryRegex = KRegex("\\s+(DE|DEU|GERMANY|LU|LUX|IE|NL|GB)$", ignoreCase: true)
    private static let trailingStoreNumRegex = KRegex("\\s+#?\\d{2,6}$")
    private static let legalSuffixRegex = KRegex("\\s+(GmbH|AG|SE|KG|UG|Co\\.|Inc\\.|Ltd\\.|S\\.a\\.r\\.l\\.?)\\b.*$", ignoreCase: true)
    private static let multiSpaceRegex = KRegex("\\s+")

    /// Display name of a merchant: the base name plus the recognition of brands, branches and payment providers.
    static func extractCleanName(_ rawText: String, _ fallbackMerchant: String = "") -> String {
        MerchantNameRefiner.refine(extractBaseName(rawText, fallbackMerchant), fallbackMerchant.ifBlank(rawText))
    }

    /// Must stay stable: the duplicate hash of imported bookings is built from it.
    static func extractBaseName(_ rawText: String, _ fallbackMerchant: String = "") -> String {
        let source = fallbackMerchant.isNotBlank ? fallbackMerchant : rawText
        let upper = source.uppercased()
        if let brand = brandMatchers.first(where: { $0.matches(upper) }) { return brand.value }
        var cleaned = source.trimmed
        for p in noisePatterns { cleaned = p.replace(cleaned, " ") }
        // The first meaningful clause before commas, semicolons, middle dots, or multiple spaces
        cleaned = clauseRegex.split(cleaned).map(\.trimmed).first { $0.kLength >= 2 } ?? cleaned
        cleaned = legalSuffixRegex.replace(trailingStoreNumRegex.replace(trailingCountryRegex.replace(cleaned, ""), ""), "")
        cleaned = multiSpaceRegex.replace(cleaned, " ").trimmed(of: " -.*/:")
        if cleaned.isBlank { cleaned = source.trimmed.take(28) }
        // ALL CAPS bank strings become Title Case (except short acronyms)
        if cleaned.kLength > 3 && cleaned == cleaned.uppercased() {
            return cleaned.lowercased().splitBy(" ").map(\.titlecasedFirst).joined(separator: " ").take(32)
        }
        return cleaned.take(32)
    }
    private static let clauseRegex = KRegex(" · |·|,|;|\\||  ")

    private static func formatBrandDisplay(_ key: String) -> String {
        switch key {
        case "REWE", "EDEKA", "ALDI", "LIDL", "PENNY", "NETTO", "IKEA", "H&M", "DM", "BVG", "MVG", "AOK", "TK", "O2", "1&1", "E.ON": key
        case "AMZN": "Amazon"
        case "ALIEXPRESS", "ALI EXPRESS": "AliExpress"
        case "DM-DROGERIE": "dm"
        case "MEDIA MARKT", "MEDIAMARKT": "MediaMarkt"
        case "DB VERTRIEB", "DEUTSCHE BAHN": "Deutsche Bahn"
        case "BAFÖG", "BAFOEG": "BAföG"
        case "HUK-COBURG": "HUK-COBURG"
        case "BOOKING.COM": "Booking.com"
        case "MCDONALD", "MCDONALDS": "McDonald's"
        case "FITX": "FitX"
        case "MCFIT": "McFIT"
        default: key.lowercased().splitBy(" ").map(\.titlecasedFirst).joined(separator: " ")
        }
    }

    static func guessCategoryName(_ merchantName: String, _ rawPurpose: String) -> String? {
        let c = "\(merchantName.uppercased()) \(rawPurpose.uppercased())"
        if isInterestText(c) { return "Zinsen" }
        if let b = MerchantNameRefiner.brandCategory(merchantName) { return b }
        if let m = categoryMatchers.first(where: { $0.matches(c) }) { return m.value }
        if c.hasAny(["MIETE", "STROM", "RUNDFUNK"]) { return "Wohnen" }
        if c.hasAny(["VERSICHERUNG", "HAFTPFLICHT", "HAUSRAT"]) { return "Versicherungen" }
        if c.hasAny(["RESTAURANT", "CAFE", "PIZZA", "DÖNER"]) { return "Essen & Trinken" }
        if c.hasAny(["TANKSTELLE", "PARKEN", "TICKET"]) { return "Mobilität" }
        if c.hasAny(["HOTEL", "FLUG", "URLAUB"]) { return "Urlaub" }
        return nil
    }

    private static let interestRegex = KRegex("\\binterest(\\s+payment|\\s+payout|\\s+credit)?\\b")
    static func isInterestText(_ text: String) -> Bool {
        let l = text.lowercased()
        return l.hasAny(["zinsen", "zinsgutschrift", "zins_gutschrift", "zinszahlung", "zinsabrechnung", "tagesgeldzins",
                         "interest_payout", "interest_payment", "interest_credit"]) || (l.has("interest") && interestRegex.containsMatch(l))
    }

    /// Trade Republic sometimes labels interest payouts simply as "Trade Republic".
    static func isTradeRepublicInterest(_ sourceAccountName: String, _ merchant: String, _ rawPurpose: String, _ signedCents: Int) -> Bool {
        if signedCents <= 0 { return false }
        let combined = "\(merchant) \(rawPurpose)"
        if isInterestText(combined) { return true }
        let l = combined.lowercased()
        return sourceAccountName.containsIgnoreCase("trade republic") && l.hasAny(["trade republic", "cash", "payout"])
            && !l.hasAny(["einzahlung", "auszahlung", "überweisung", "ueberweisung", "kauf", "sparplan", "dividende", "card", "kartenzahlung"])
    }

    private static let amznRegex = KRegex("\\bamzn\\b")
    /// Only credits of Amazon and AliExpress are automatically a refund; a salary from Amazon is income.
    static func isAutoRefundMerchant(_ merchant: String, _ rawPurpose: String = "") -> Bool {
        let c = "\(merchant) \(rawPurpose)".lowercased()
        if isRegularIncomeText(c) { return false }
        return c.hasAny(["amazon", "aliexpress", "ali express"]) || (c.has("amzn") && amznRegex.containsMatch(c))
    }
    private static func isRegularIncomeText(_ l: String) -> Bool {
        l.hasAny(["gehalt", "lohn", "bafög", "bafoeg", "kindergeld", "rente"]) || isInterestText(l)
    }
    static func isRefundKeyword(_ text: String) -> Bool {
        let l = text.lowercased()
        return !isRegularIncomeText(l) && l.hasAny(["rückzahlung", "rueckzahlung", "retoure", "chargeback", "refund", "storno", "erstattung"])
    }
}
