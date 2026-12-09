package com.example.viewmodel

import android.graphics.Bitmap
import com.example.ai.AiCategorySuggestion
import com.example.ai.MERCHANT_LOOKUP_TIMEOUT_MS
import com.example.data.model.CategoryEntity
import com.example.domain.CsvMerchantRuleMatching
import com.example.domain.MerchantNameExtractor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * AI help in the booking dialog of [FinanzKompassViewModel]: merchant categorization and receipt scan.
 */
class AiAssistActions(private val core: ViewModelCore) {

    private val repository = core.repository
    private val aiService = core.aiService

    /** Merchant lookup started from the booking dialog; cancelled when the dialog closes or a new lookup starts. */
    private var merchantAiJob: Job? = null

    fun resolveCategoryMatch(suggestedName: String, categories: List<CategoryEntity>): CategoryEntity? {
        val needle = suggestedName.trim().lowercase()
        if (needle.isEmpty()) return null
        // 1. Exact match
        categories.firstOrNull { it.name.trim().lowercase() == needle }?.let { return it }
        // 2. Contains either way
        categories.firstOrNull {
            val c = it.name.lowercase()
            c.contains(needle) || needle.contains(c)
        }?.let { return it }
        // 3. Word-token overlap (e.g. "Freizeit" -> "Freizeit & Sport", "Essen" -> "Essen & Trinken")
        val needleTokens = needle.split(Regex("[^a-zäöüß0-9]+")).filter { it.length >= 3 }
        if (needleTokens.isNotEmpty()) {
            categories.firstOrNull { cat ->
                val catLower = cat.name.lowercase()
                needleTokens.any { token -> catLower.contains(token) }
            }?.let { return it }
        }
        return null
    }

    fun categorizeMerchantWithAi(merchantInput: String, rawPurpose: String) {
        if (merchantInput.isBlank() && rawPurpose.isBlank()) return
        // Only one lookup at a time: a late answer for an earlier booking must not land in the dialog of the next one
        merchantAiJob?.cancel()
        merchantAiJob = core.scope.launch {
            core.aiState.value = core.aiState.value.copy(
                isCategorizingMerchant = true,
                merchantAiError = null,
                merchantAiSuggestion = null
            )
            val categories = withContext(Dispatchers.IO) { repository.getCategoriesOnce() }
            val rules = withContext(Dispatchers.IO) { repository.getMerchantRulesOnce() }

            // 1. Check learned merchant rules first
            // Same matching as CSV import / rule application (ignores blank or 1-char patterns that would match everything)
            val matchedRule = CsvMerchantRuleMatching.findMerchantRule(
                merchantInput, rawPurpose, CsvMerchantRuleMatching.compileMerchantRules(rules)
            )
            if (matchedRule != null) {
                val cat = categories.firstOrNull { it.id == matchedRule.categoryId }
                core.aiState.value = core.aiState.value.copy(
                    isCategorizingMerchant = false,
                    merchantAiSuggestion = AiCategorySuggestion(
                        cleanMerchantName = matchedRule.displayNameOverride.ifBlank { merchantInput },
                        suggestedCategoryName = cat?.name.orEmpty(),
                        confidence = 1.0,
                        needsManualInput = cat == null,
                        reason = "Aus deiner gespeicherten Händler-Regel erkannt.",
                        matchedCategoryId = cat?.id,
                        requestId = System.currentTimeMillis()
                    )
                )
                return@launch
            }

            // 2. Call Gemini 3.8 Flash with Google Search grounding via Firebase AI Logic
            val result = withContext(Dispatchers.IO) {
                aiService.categorizeMerchant(
                    merchantName = merchantInput,
                    rawPurpose = rawPurpose,
                    availableCategories = categories.map { it.name },
                    allowGoogleSearch = true,
                    timeoutMs = MERCHANT_LOOKUP_TIMEOUT_MS
                )
            }
            result.onSuccess { suggestion ->
                val matchedCat = resolveCategoryMatch(suggestion.suggestedCategoryName, categories)
                    ?: MerchantNameExtractor.guessCategoryName(merchantInput, rawPurpose)?.let { resolveCategoryMatch(it, categories) }
                core.aiState.value = core.aiState.value.copy(
                    isCategorizingMerchant = false,
                    merchantAiSuggestion = suggestion.copy(
                        suggestedCategoryName = matchedCat?.name ?: suggestion.suggestedCategoryName,
                        matchedCategoryId = matchedCat?.id,
                        needsManualInput = matchedCat == null && suggestion.needsManualInput,
                        requestId = System.currentTimeMillis()
                    )
                )
            }.onFailure { err ->
                // Local heuristic fallback while surfacing timeout/error transparently
                val localGuess = MerchantNameExtractor.guessCategoryName(merchantInput, rawPurpose)
                val matchedCat = localGuess?.let { resolveCategoryMatch(it, categories) }
                val friendlyErr = if (err is TimeoutCancellationException) {
                    "Web-Suche hat zu lange gedauert – übersprungen. Bitte Kategorie manuell wählen."
                } else {
                    err.localizedMessage ?: "KI-Erkennung fehlgeschlagen."
                }
                core.aiState.value = core.aiState.value.copy(
                    isCategorizingMerchant = false,
                    merchantAiError = friendlyErr,
                    merchantAiSuggestion = matchedCat?.let { cat ->
                        AiCategorySuggestion(
                            cleanMerchantName = MerchantNameExtractor.extractCleanName(rawPurpose, merchantInput),
                            suggestedCategoryName = cat.name,
                            confidence = 0.7,
                            needsManualInput = false,
                            reason = "Lokal erkannt.",
                            matchedCategoryId = cat.id,
                            requestId = System.currentTimeMillis()
                        )
                    }
                )
            }
        }
    }

    /** Stops a running merchant lookup without touching the dialog state (app reset). */
    fun cancelMerchantLookupJob() {
        merchantAiJob?.cancel()
    }

    fun clearMerchantAiSuggestion() {
        merchantAiJob?.cancel()
        merchantAiJob = null
        core.aiState.value = core.aiState.value.copy(
            merchantAiSuggestion = null, merchantAiError = null, isCategorizingMerchant = false
        )
    }

    fun scanReceiptBitmap(bitmap: Bitmap) {
        core.scope.launch {
            core.aiState.value = core.aiState.value.copy(
                isScanningReceipt = true,
                receiptError = null,
                scannedReceipt = null
            )
            val categories = withContext(Dispatchers.IO) { repository.getCategoriesOnce() }
            val result = withContext(Dispatchers.IO) {
                aiService.scanReceipt(bitmap, categories.map { it.name })
            }
            result.onSuccess { scanned ->
                core.aiState.value = core.aiState.value.copy(
                    isScanningReceipt = false,
                    scannedReceipt = scanned
                )
            }.onFailure { err ->
                core.aiState.value = core.aiState.value.copy(
                    isScanningReceipt = false,
                    receiptError = err.localizedMessage ?: "Beleg konnte nicht analysiert werden."
                )
            }
        }
    }

    fun clearScannedReceipt() {
        core.aiState.value = core.aiState.value.copy(scannedReceipt = null, receiptError = null)
    }
}
