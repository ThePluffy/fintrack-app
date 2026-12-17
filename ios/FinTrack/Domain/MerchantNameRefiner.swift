import Foundation

/// Second step of the merchant recognition: turns the raw card/bank label ("SumUp *Eiscafe") into the name people know.
/// `refine` is idempotent. Names of persons and securities stay as they are.
enum MerchantNameRefiner {
    /// The pattern is matched against the folded name (lowercase, ä -> ae, no apostrophes).
    private struct Brand {
        let display: String
        let category: String?
        let regex: KRegex
        init(_ display: String, _ category: String?, _ pattern: String) {
            self.display = display
            self.category = category
            regex = KRegex(pattern)
        }
    }
    private static let FOOD = "Lebensmittel", EAT = "Essen & Trinken", SHOP = "Shopping", MOBILITY = "Mobilität"
    private static let LEISURE = "Freizeit & Sport", SUBSCRIPTION = "Abos & Streaming"

    // Anchored on purpose: "Metro", "Star" or "Otto" can also be part of a person's name
    private static let brands: [Brand] = [
        Brand("HIT", FOOD, "^hit (\\d{2,}|markt|ullrich|frische|verbrauchermarkt)"),
        Brand("Metro", FOOD, "^metro( sagt| cash| deutschland| markt|$)"),
        Brand("Netto", FOOD, "^netto marken"),
        Brand("Kaufland", FOOD, "^kaufland"),
        Brand("tegut", FOOD, "^tegut"),
        Brand("Norma", FOOD, "^norma (sagt|filiale|lebensmittel|\\d)"),
        Brand("Alnatura", FOOD, "^alnatura"),
        Brand("denns BioMarkt", FOOD, "^denns"),
        Brand("Picnic", FOOD, "^picnic( gmbh|$)"),
        Brand("McDonald's", EAT, "^mc ?donald"),
        Brand("Burger King", EAT, "^burger king"),
        Brand("KFC", EAT, "^kfc( |$)"),
        Brand("Subway", EAT, "^subway( |$)"),
        Brand("Domino's", EAT, "^dominos"),
        Brand("BackWerk", EAT, "^backwerk"),
        Brand("Kamps", EAT, "^kamps (baeckerei|gmbh|\\d)"),
        Brand("L'Osteria", EAT, "^l ?osteria"),
        Brand("Vapiano", EAT, "^vapiano"),
        Brand("Hans im Glück", EAT, "^hans im glueck"),
        Brand("Uber Eats", EAT, "^uber ?\\*? ?eats"),
        Brand("HEMA", SHOP, "^hema( |$)"),
        Brand("TEDi", SHOP, "^tedi( |$)"),
        Brand("Action", SHOP, "^action \\d"),
        Brand("LEGO", SHOP, "^lego( store| shop|$)"),
        Brand("Woolworth", SHOP, "^woolworth"),
        Brand("KiK", SHOP, "^kik( \\d| textil|$)"),
        Brand("C&A", SHOP, "^c ?& ?a( |$)"),
        Brand("Primark", SHOP, "^primark"),
        Brand("New Yorker", SHOP, "^new yorker"),
        Brand("ONLY", SHOP, "^only stores"),
        Brand("Bijou Brigitte", SHOP, "^bijou brigitte"),
        Brand("Nanu-Nana", SHOP, "^nanu[ -]?nana"),
        Brand("Decathlon", SHOP, "^decathlon"),
        Brand("Thalia", SHOP, "^thalia"),
        Brand("idee. Creativmarkt", SHOP, "^idee\\.? ?creativ"),
        Brand("OBI", SHOP, "^obi( \\d| sagt| bau| gmbh|$)"),
        Brand("Bauhaus", SHOP, "^bauhaus( \\d| gmbh| ag| fachcentr|$)"),
        Brand("Hornbach", SHOP, "^hornbach"),
        Brand("toom", SHOP, "^toom( |$)"),
        Brand("Hellweg", SHOP, "^hellweg (baum|die|\\d)"),
        Brand("Vinted", SHOP, "^(mgp ?\\*? ?)?vinted"),
        Brand("Temu", SHOP, "^temu(\\.com)?( |$)"),
        Brand("Shein", SHOP, "^shein"),
        Brand("Etsy", SHOP, "^etsy"),
        Brand("Rossmann", "Drogerie", "^(dirk )?rossmann( |$)"),
        Brand("Shell", MOBILITY, "^shell \\d"),
        Brand("JET", MOBILITY, "^jet( tankstelle| \\d|$)"),
        Brand("TotalEnergies", MOBILITY, "^(totalenergies|total (nb ?)?\\d|total nb|total (tankstelle|station|energies))"),
        Brand("Esso", MOBILITY, "^esso( |$)"),
        Brand("OIL!", MOBILITY, "^oil!?( \\d| tankstelle|$)"),
        Brand("AVIA", MOBILITY, "^avia( |$)"),
        Brand("HEM", MOBILITY, "^hem (tankstelle|\\d)"),
        Brand("star Tankstelle", MOBILITY, "^star (tankstelle|sankt |\\d)"),
        Brand("Deutsche Bahn", MOBILITY, "^(deutsche bahn|db (vertrieb|fernverkehr|regio))"),
        Brand("Avantpark", MOBILITY, "^avantpark"),
        Brand("nextbike", MOBILITY, "^nextbike"),
        Brand("FlixBus", MOBILITY, "^flix(bus|train|mobility)"),
        Brand("Steam", SUBSCRIPTION, "^(www\\.)?steam(powered|games| purchase|$)"),
        Brand("YouTube", SUBSCRIPTION, "^google ?\\*? ?youtube"),
        Brand("Google Play", SUBSCRIPTION, "^google ?\\*? ?play"),
        Brand("OpenAI", SUBSCRIPTION, "^openai"),
        Brand("Eventbrite", LEISURE, "^eventbrite"),
        Brand("Hermes", nil, "^hermes (germany|paket|logisti)"),
        Brand("DHL", nil, "^dhl( |$)"),
        Brand("DPD", nil, "^dpd( |$)"),
        Brand("Deutsche Post", nil, "^deutsche post"),
        Brand("Bargeldeinzahlung", nil, "^(bargeldeinzahlung|bareinzahlung)"),
        Brand("Bargeldauszahlung", nil, "^(bargeldauszahlung|geldautomat)"),
    ]

    private static let securityRegex = KRegex("(?i)\\b(acc|dist|etf|ucits|msci|s&p)\\b")
    private static let emptyBracketsRegex = KRegex("\\(\\s*\\)|\\[\\s*\\]")
    private static let whitespaceRegex = KRegex("\\s+")
    // Payment providers put their short code in front of the shop: "SumUp *Asia Wok", "EDK*EDEKA"
    private static let processorRegex = KRegex(
        "^(?:(?i:sumup|sum up|paypal|i?zettle|klarna|stripe|mollie|payone|nexi|square|viva wallet)\\s*[*_]|[A-Za-z]{2,4}\\*)\\s*")
    private static let wwwRegex = KRegex("(?i)^(https?://)?www\\.")
    private static let branchCodeRegex = KRegex("\\s+#?[A-Za-z]{0,2}\\d{3,}\\b.*$")
    private static let gluedNumberRegex = KRegex("(?<=\\p{L})\\d{4,}$")
    private static let branchWordRegex = KRegex("(?i)\\s+((fil|filiale|fl)\\.?(\\s*\\d+)?|(store|shop|markt)\\s+\\d+|\\d{2})$")
    private static let legalFormRegex = KRegex(
        "(?i)[\\s,]+(e\\.?\\s?k\\.?|e\\.\\s?v\\.?|gmbh.*|mbh|ohg|kg|ag|se|ug(\\s.*)?|uab|b\\.?v\\.?|ltd\\.?|inc\\.?|"
            + "s\\.\\s?a\\.?(\\s?r\\.?\\s?l\\.?)?.*|gemeinn\\.?|\\(ie\\))$")
    private static let countryRegex = KRegex("(?i)\\s+(germany|deutschland)$")
    private static let truncatedRestaurantRegex = KRegex("(?i)\\s+caf[eé]\\s*&\\s*restaur?a?\\w*$")
    private static let hyphenLowerRegex = KRegex("(?<=\\p{Lu}\\p{Ll}{1,25}-)(?!(?:und|am|im|in|de|la|of)\\b)\\p{Ll}(?=\\p{L}{2,})")
    private static let lastCommaFirstRegex = KRegex("^(\\p{L}[\\p{L}'-]+), (\\p{L}{3,}(?: \\p{L}{3,})+)$")
    private static let trailingWords: Set<String> = ["und", "&", "+", "am", "an", "im", "der", "die", "das", "von", "für", "fuer"]
    private static let acronyms: Set<String> = ["bkk", "aok", "dkb", "bmw", "kfz", "nrw", "adac", "huk", "lvm"]
    private static let umlautParts: [(String, String)] = [
        ("baeck", "bäck"), ("koeln", "köln"), ("k?ln", "köln"), ("muench", "münch"), ("duesseldorf", "düsseldorf"), ("aufloes", "auflös"),
        ("kueche", "küche"), ("doener", "döner"), ("maerkt", "märkt"), ("moebel", "möbel"), ("getraenk", "getränk"), ("gemuese", "gemüse"),
        ("buero", "büro"), ("gaertner", "gärtner"), ("wuerttemberg", "württemberg"), ("universitaet", "universität"),
        ("gaststaette", "gaststätte"), ("schluessel", "schlüssel"), ("fruehstueck", "frühstück"),
    ]
    private static let umlautWords: [String: String] = [
        "koln": "köln", "doner": "döner", "cafe": "café", "eiscafe": "eiscafé", "fuer": "für", "backerei": "bäckerei",
    ]

    private static func fold(_ text: String) -> String {
        var s = text.lowercased()
        for (a, b) in [("ä", "ae"), ("ö", "oe"), ("ü", "ue"), ("ß", "ss"), ("é", "e"), ("'", ""), ("’", "")] { s = s.replacing(a, b) }
        return whitespaceRegex.replace(s, " ").trimmed
    }
    private static func findBrand(_ name: String) -> Brand? {
        let folded = fold(name)
        return brands.first { $0.regex.containsMatch(folded) }
    }
    /// Category name of a known brand, or nil.
    static func brandCategory(_ name: String) -> String? { findBrand(name)?.category }

    /// `source` is the full counterparty text of the bank, used for "Nachname, Vorname Zweitname".
    static func refine(_ name: String, _ source: String = "") -> String {
        var r = whitespaceRegex.replace(emptyBracketsRegex.replace(name, " "), " ").trimmed
        if r.kLength < 2 || securityRegex.containsMatch(r) { return r.ifBlank(name) }
        let withoutProcessor = processorRegex.replace(r, "").trimmed
        if withoutProcessor.kLength >= 2 && withoutProcessor != r { r = withoutProcessor.titlecasedFirst }
        if let b = findBrand(r) { return b.display }
        if let p = lastCommaFirstRegex.matchEntire(source.trimmed), p.group(1).equalsIgnoreCase(r) {
            return titleCaseIfShouting("\(p.group(2)) \(p.group(1))")
        }
        r = wwwRegex.replace(r, "")
        for regex in [branchCodeRegex, gluedNumberRegex, branchWordRegex, legalFormRegex, legalFormRegex, countryRegex] {
            let changed = regex.replace(r, "").trimmed(of: " -,*")
            if changed.countOf(\.isLetter) >= 2 { r = changed }
        }
        r = stripTrailingWords(truncatedRestaurantRegex.replace(r, " Café").trimmed(of: " -.*/:,"))
        r = fixAcronyms(titleCaseIfShouting(r.splitBy(" ").map(fixUmlauts).joined(separator: " ")))
        for m in hyphenLowerRegex.findAll(r).reversed() { r.replaceSubrange(m.range, with: m.value.uppercased()) }
        if let b = findBrand(r) { return b.display }
        return r.ifBlank(name)
    }

    private static func stripTrailingWords(_ text: String) -> String {
        var tokens = text.splitBy(" ")
        while tokens.count >= 2 {
            let last = tokens.last!
            let fragment = tokens.count >= 3 && last.count == 1 && last.first!.isLetter
            if !trailingWords.contains(last.lowercased()) && !fragment { break }
            tokens.removeLast()
        }
        return tokens.joined(separator: " ")
    }
    private static func fixUmlauts(_ token: String) -> String {
        let lower = token.lowercased()
        var fixed = umlautWords[lower] ?? lower
        for (plain, umlaut) in umlautParts { fixed = fixed.replacing(plain, umlaut) }
        if fixed.hasSuffix("strasse") { fixed = String(fixed.dropLast(7)) + "straße" }
        if fixed == lower { return token }
        let upper = token.first?.isUppercase == true
        return fixed.splitBy("-").map { upper ? $0.titlecasedFirst : $0 }.joined(separator: "-")
    }
    private static func titleCaseIfShouting(_ text: String) -> String {
        let tokens = text.splitBy(" ")
        return tokens.map { token in
            let letters = token.filter(\.isLetter)
            let shouting = !letters.isEmpty && letters == letters.uppercased() && letters.count >= (tokens.count > 1 ? 4 : 6)
            if !shouting || acronyms.contains(token.lowercased()) { return token }
            return token.lowercased().splitBy("-").map(\.titlecasedFirst).joined(separator: "-")
        }.joined(separator: " ")
    }
    private static func fixAcronyms(_ text: String) -> String {
        let tokens = text.splitBy(" ")
        let isBkk = tokens[0].equalsIgnoreCase("bkk")
        return tokens.map { acronyms.contains($0.lowercased()) || (isBkk && $0.kLength <= 3) ? $0.uppercased() : $0 }.joined(separator: " ")
    }
}
