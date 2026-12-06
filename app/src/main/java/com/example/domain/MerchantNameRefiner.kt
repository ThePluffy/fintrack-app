package com.example.domain

/**
 * Second step of the merchant recognition: turns the raw card/bank label ("SumUp *Eiscafe", "Hema EV1234 Musterstadt",
 * "BAeCKEREI BEISPIEL 12") into the name people know. [refine] is idempotent, so it can also be applied to names
 * that are already stored. Names of persons and securities stay as they are.
 */
object MerchantNameRefiner {

    /** The pattern is matched against the folded name (lowercase, ä -> ae, no apostrophes). */
    private class Brand(val display: String, val category: String?, pattern: String) {
        val regex = Regex(pattern)
    }

    private const val FOOD = "Lebensmittel"
    private const val EAT = "Essen & Trinken"
    private const val SHOP = "Shopping"
    private const val MOBILITY = "Mobilität"
    private const val LEISURE = "Freizeit & Sport"
    private const val SUBSCRIPTION = "Abos & Streaming"

    // Anchored on purpose: "Metro", "Star" or "Otto" can also be part of a person's name
    private val brands = listOf(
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
        Brand("Hermes", null, "^hermes (germany|paket|logisti)"),
        Brand("DHL", null, "^dhl( |$)"),
        Brand("DPD", null, "^dpd( |$)"),
        Brand("Deutsche Post", null, "^deutsche post"),
        Brand("Bargeldeinzahlung", null, "^(bargeldeinzahlung|bareinzahlung)"),
        Brand("Bargeldauszahlung", null, "^(bargeldauszahlung|geldautomat)")
    )

    private val securityRegex = Regex("(?i)\\b(acc|dist|etf|ucits|msci|s&p)\\b")
    private val emptyBracketsRegex = Regex("\\(\\s*\\)|\\[\\s*]")
    private val whitespaceRegex = Regex("\\s+")

    // Payment providers put their short code in front of the shop: "SumUp *Asia Wok", "LSP*LOsteria", "EDK*EDEKA"
    private val processorRegex = Regex(
        "^(?:(?i:sumup|sum up|paypal|i?zettle|klarna|stripe|mollie|payone|nexi|square|viva wallet)\\s*[*_]|[A-Za-z]{2,4}\\*)\\s*"
    )
    private val wwwRegex = Regex("(?i)^(https?://)?www\\.")
    private val branchCodeRegex = Regex("\\s+#?[A-Za-z]{0,2}\\d{3,}\\b.*$")
    private val gluedNumberRegex = Regex("(?<=\\p{L})\\d{4,}$")
    private val branchWordRegex = Regex("(?i)\\s+((fil|filiale|fl)\\.?(\\s*\\d+)?|(store|shop|markt)\\s+\\d+|\\d{2})$")
    private val legalFormRegex = Regex(
        "(?i)[\\s,]+(e\\.?\\s?k\\.?|e\\.\\s?v\\.?|gmbh.*|mbh|ohg|kg|ag|se|ug(\\s.*)?|uab|b\\.?v\\.?|ltd\\.?|inc\\.?|" +
            "s\\.\\s?a\\.?(\\s?r\\.?\\s?l\\.?)?.*|gemeinn\\.?|\\(ie\\))$"
    )
    private val countryRegex = Regex("(?i)\\s+(germany|deutschland)$")
    private val truncatedRestaurantRegex = Regex("(?i)\\s+caf[eé]\\s*&\\s*restaur?a?\\w*$")
    private val hyphenLowerRegex = Regex("(?<=\\p{Lu}\\p{Ll}{1,25}-)(?!(?:und|am|im|in|de|la|of)\\b)\\p{Ll}(?=\\p{L}{2,})")
    private val lastCommaFirstRegex = Regex("^(\\p{L}[\\p{L}'-]+), (\\p{L}{3,}(?: \\p{L}{3,})+)$")
    private val trailingWords = setOf("und", "&", "+", "am", "an", "im", "der", "die", "das", "von", "für", "fuer")
    private val acronyms = setOf("bkk", "aok", "dkb", "bmw", "kfz", "nrw", "adac", "huk", "lvm")
    private val umlautParts = listOf(
        "baeck" to "bäck", "koeln" to "köln", "k?ln" to "köln", "muench" to "münch", "duesseldorf" to "düsseldorf",
        "aufloes" to "auflös", "kueche" to "küche", "doener" to "döner", "maerkt" to "märkt", "moebel" to "möbel",
        "getraenk" to "getränk", "gemuese" to "gemüse", "buero" to "büro", "gaertner" to "gärtner",
        "wuerttemberg" to "württemberg", "universitaet" to "universität", "gaststaette" to "gaststätte",
        "schluessel" to "schlüssel", "fruehstueck" to "frühstück"
    )
    private val umlautWords = mapOf(
        "koln" to "köln", "doner" to "döner", "cafe" to "café", "eiscafe" to "eiscafé", "fuer" to "für",
        "backerei" to "bäckerei"
    )

    private fun fold(text: String): String = text.lowercase()
        .replace("ä", "ae").replace("ö", "oe").replace("ü", "ue").replace("ß", "ss").replace("é", "e")
        .replace("'", "").replace("’", "")
        .replace(whitespaceRegex, " ").trim()

    private fun findBrand(name: String): Brand? {
        val folded = fold(name)
        return brands.firstOrNull { it.regex.containsMatchIn(folded) }
    }

    /** Category name of a known brand, or null. */
    fun brandCategory(name: String): String? = findBrand(name)?.category

    /** [source] is the full counterparty text of the bank, used for "Nachname, Vorname Zweitname". */
    fun refine(name: String, source: String = ""): String {
        var result = name.replace(emptyBracketsRegex, " ").replace(whitespaceRegex, " ").trim()
        if (result.length < 2 || securityRegex.containsMatchIn(result)) return result.ifBlank { name }

        val withoutProcessor = result.replace(processorRegex, "").trim()
        if (withoutProcessor.length >= 2 && withoutProcessor != result) {
            result = withoutProcessor.replaceFirstChar { it.titlecase() }
        }
        findBrand(result)?.let { return it.display }

        val person = lastCommaFirstRegex.matchEntire(source.trim())
        if (person != null && person.groupValues[1].equals(result, ignoreCase = true)) {
            return titleCaseIfShouting("${person.groupValues[2]} ${person.groupValues[1]}")
        }

        result = result.replace(wwwRegex, "")
            .keepIfNotEmpty { it.replace(branchCodeRegex, "") }
            .keepIfNotEmpty { it.replace(gluedNumberRegex, "") }
            .keepIfNotEmpty { it.replace(branchWordRegex, "") }
            .keepIfNotEmpty { it.replace(legalFormRegex, "") }
            .keepIfNotEmpty { it.replace(legalFormRegex, "") }
            .keepIfNotEmpty { it.replace(countryRegex, "") }
            .replace(truncatedRestaurantRegex, " Café")
        result = stripTrailingWords(result.trim(' ', '-', '.', '*', '/', ':', ','))
        result = result.split(" ").joinToString(" ") { fixUmlauts(it) }
        result = fixAcronyms(titleCaseIfShouting(result))
        result = hyphenLowerRegex.replace(result) { it.value.uppercase() }
        findBrand(result)?.let { return it.display }
        return result.ifBlank { name }
    }

    private inline fun String.keepIfNotEmpty(transform: (String) -> String): String {
        val before = this
        val changed = transform(before).trim(' ', '-', ',', '*')
        return if (changed.count { it.isLetter() } >= 2) changed else before
    }

    private fun stripTrailingWords(text: String): String {
        val tokens = text.split(" ").toMutableList()
        while (tokens.size >= 2) {
            val last = tokens.last()
            val isFragment = tokens.size >= 3 && last.length == 1 && last[0].isLetter()
            if (last.lowercase() !in trailingWords && !isFragment) break
            tokens.removeAt(tokens.lastIndex)
        }
        return tokens.joinToString(" ")
    }

    private fun fixUmlauts(token: String): String {
        val lower = token.lowercase()
        var fixed = umlautWords[lower] ?: lower
        umlautParts.forEach { (plain, umlaut) -> fixed = fixed.replace(plain, umlaut) }
        if (fixed.endsWith("strasse")) fixed = fixed.removeSuffix("strasse") + "straße"
        if (fixed == lower) return token
        val startsUpper = token.firstOrNull()?.isUpperCase() == true
        return fixed.split("-").joinToString("-") { part -> if (startsUpper) part.replaceFirstChar { it.titlecase() } else part }
    }

    private fun titleCaseIfShouting(text: String): String {
        val tokens = text.split(" ")
        return tokens.joinToString(" ") { token ->
            val letters = token.filter { it.isLetter() }
            val shouting = letters.isNotEmpty() && letters == letters.uppercase() &&
                letters.length >= (if (tokens.size > 1) 4 else 6)
            if (!shouting || token.lowercase() in acronyms) {
                token
            } else {
                token.lowercase().split("-").joinToString("-") { part -> part.replaceFirstChar { it.titlecase() } }
            }
        }
    }

    private fun fixAcronyms(text: String): String {
        val tokens = text.split(" ")
        val isBkk = tokens.first().equals("bkk", ignoreCase = true)
        return tokens.joinToString(" ") { token ->
            if (token.lowercase() in acronyms || (isBkk && token.length <= 3)) token.uppercase() else token
        }
    }
}
