package com.example.domain

import com.example.data.model.MerchantRuleEntity

/**
 * Learned merchant rules: whole-word pattern matching, compiled rules in priority order and the rule display name.
 * Used by the import, "Regeln anwenden" and the rule dialog. Layer 3 of [CsvBankImporter].
 */
sealed class CsvMerchantRuleMatching : CsvAmountParsing() {

    private val technicalPurposeTokensRegex = Regex(
        "(?i)(?<![\\p{L}\\p{N}])(" +
            "card[\\s_]+(transaction|payment|purchase|refund|payout)|" +
            "transfer[\\s_]+(instant[\\s_]+)?(inbound|outbound)|" +
            "sepa[\\s_]+(instant[\\s_]+)?(inbound|outbound)|" +
            "interest[\\s_]+(payout|payment|credit)|" +
            "instant[\\s_]+transfer|incoming[\\s_]+transfer|outgoing[\\s_]+transfer|" +
            "bank[\\s_]+transfer|wallet[\\s_]+top[\\s_]+up|" +
            "kartentransaktion|kartenzahlung|transaction" +
            ")(?![\\p{L}\\p{N}])"
    )

    internal fun containsWholeWordPattern(text: String, pattern: String): Boolean {
        val p = pattern.trim()
        if (p.length < 2 || text.isBlank()) return false
        val regex = Regex(
            "(?<![\\p{L}\\p{N}])${Regex.escape(p)}(?![\\p{L}\\p{N}])",
            RegexOption.IGNORE_CASE
        )
        return regex.containsMatchIn(text)
    }

    /** Shorter patterns are never applied (see [compileMerchantRules]), so the rule dialog must not save them. */
    fun isValidRulePattern(pattern: String): Boolean = pattern.trim().length >= 2

    /**
     * Display name of a rule saved in the rule dialog. Editing keeps a display name that differs from the pattern
     * (learned at import or by the AI, e.g. pattern "spotify ab" shown as "Spotify") as long as it still belongs to the
     * pattern; otherwise "Regeln anwenden" renamed every booking to the raw pattern.
     */
    fun ruleDisplayNameOnSave(existing: MerchantRuleEntity?, pattern: String): String {
        val trimmed = pattern.trim()
        val previous = existing?.displayNameOverride?.trim().orEmpty()
        if (existing == null || previous.isBlank() || previous == existing.pattern.trim()) return trimmed
        val stillRelated = trimmed.equals(existing.pattern.trim(), ignoreCase = true) ||
            previous.contains(trimmed, ignoreCase = true) ||
            trimmed.contains(previous, ignoreCase = true)
        return if (stillRelated) previous else trimmed
    }

    /** Rules with precompiled whole-word regexes, the most specific (longest) pattern first. */
    fun compileMerchantRules(rules: List<MerchantRuleEntity>): List<Pair<MerchantRuleEntity, Regex>> = rules
        .filter { isValidRulePattern(it.pattern) }
        .sortedByDescending { it.pattern.trim().length }
        .map { rule ->
            rule to Regex(
                "(?<![\\p{L}\\p{N}])${Regex.escape(rule.pattern.trim())}(?![\\p{L}\\p{N}])",
                RegexOption.IGNORE_CASE
            )
        }

    protected fun findRuleInMerchant(
        compiledRules: List<Pair<MerchantRuleEntity, Regex>>,
        merchantName: String
    ): MerchantRuleEntity? =
        compiledRules.firstOrNull { (_, regex) -> regex.containsMatchIn(merchantName) }?.first

    protected fun findRuleInPurpose(
        compiledRules: List<Pair<MerchantRuleEntity, Regex>>,
        rawPurpose: String
    ): MerchantRuleEntity? {
        val sanitizedPurpose = rawPurpose.replace(technicalPurposeTokensRegex, " ")
        return compiledRules.firstOrNull { (_, regex) -> regex.containsMatchIn(sanitizedPurpose) }?.first
    }

    /**
     * The rule that applies to a booking, with the same priority everywhere (import, "Regeln anwenden", AI suggestion):
     * a match in the merchant name beats one in the purpose, a longer pattern beats a shorter one. Taking the first rule
     * in alphabetical order turned e.g. "Max Beispiel" into "Beispiel" and "Vinted" into "Mangopay".
     */
    fun findMerchantRule(
        merchantName: String,
        rawPurpose: String,
        compiledRules: List<Pair<MerchantRuleEntity, Regex>>
    ): MerchantRuleEntity? =
        findRuleInMerchant(compiledRules, merchantName) ?: findRuleInPurpose(compiledRules, rawPurpose)

    fun matchesMerchantRule(
        merchantName: String,
        rawPurpose: String,
        rule: MerchantRuleEntity
    ): Boolean {
        val p = rule.pattern.trim()
        if (p.length < 2) return false
        if (containsWholeWordPattern(merchantName, p)) return true
        val sanitizedPurpose = rawPurpose.replace(technicalPurposeTokensRegex, " ")
        return containsWholeWordPattern(sanitizedPurpose, p)
    }
}
