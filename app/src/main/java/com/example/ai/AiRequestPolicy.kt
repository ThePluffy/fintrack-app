package com.example.ai

import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.UnknownException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.net.SocketTimeoutException

/**
 * Primary model first, then the fallbacks that are tried when a model is overloaded, out of quota or retired.
 * Free-tier quotas apply per model, so every additional free model is an additional chance. All of them are free of
 * charge on the Gemini Developer API and accept text, images and PDFs.
 */
internal val AI_MODELS = listOf(
    "gemini-3.8-flash",
    "gemini-4-hydrogen",
    "gemini-3.5-flash-lite",
    "gemini-3.6-flash"
)

private val MINIMAL_THINKING_MODELS = setOf("gemini-3.5-flash-lite", "gemini-3.6-flash")

/** gemini-3.8-flash and the 4.x models reject MINIMAL with HTTP 400 and get LOW instead. */
internal fun supportsMinimalThinking(model: String): Boolean = model in MINIMAL_THINKING_MODELS

/** A single hanging model must not use up the whole time budget, otherwise the fallbacks never get a chance. */
internal const val PER_MODEL_TIMEOUT_TEXT_MS = 20_000L
internal const val PER_MODEL_TIMEOUT_FILE_MS = 30_000L

/** A whole contract is read thoroughly and answered with a long extract: that takes longer than a receipt. */
internal const val PER_MODEL_TIMEOUT_CONTRACT_MS = 60_000L

/** Total time for recognizing one merchant (web search and normal request together). */
const val MERCHANT_LOOKUP_TIMEOUT_MS = 20_000L

/** Time limit of one model within a request that may take [totalMs]; leaves room for at least one fallback. */
internal fun perModelTimeoutMs(
    totalMs: Long,
    hasFile: Boolean,
    singleAttempt: Boolean,
    fileCapMs: Long = PER_MODEL_TIMEOUT_FILE_MS
): Long {
    if (singleAttempt) return totalMs
    val cap = if (hasFile) fileCapMs else PER_MODEL_TIMEOUT_TEXT_MS
    return minOf(cap, totalMs * 6 / 10)
}

/** Non-2xx answer of the direct Gemini REST API. */
internal class GeminiHttpException(val httpCode: Int, message: String) : Exception(message)

internal enum class AiErrorKind {
    /** Same result with any model (wrong key, App Check, invalid request, …) – stop immediately. */
    FATAL,

    /** Only this model can't answer (quota used up, model retired) – try the next one, waiting doesn't help. */
    NEXT_MODEL,

    /** Temporary (overloaded, timeout, network blip) – try the next model and repeat after a short pause. */
    RETRYABLE
}

internal fun classifyAiError(error: Throwable): AiErrorKind = when (error) {
    is GeminiHttpException -> when (error.httpCode) {
        500, 502, 503, 504 -> AiErrorKind.RETRYABLE
        404, 429 -> AiErrorKind.NEXT_MODEL
        else -> AiErrorKind.FATAL
    }
    is QuotaExceededException -> AiErrorKind.NEXT_MODEL
    is RequestTimeoutException, is IOException -> AiErrorKind.RETRYABLE
    // Firebase AI only exposes the server message, not the HTTP status
    is ServerException -> classifyServerMessage(error.message.orEmpty())
    // Firebase AI wraps plain network failures
    is UnknownException -> if (error.cause is IOException) AiErrorKind.RETRYABLE else AiErrorKind.FATAL
    else -> AiErrorKind.FATAL
}

internal fun classifyServerMessage(message: String): AiErrorKind {
    fun has(vararg needles: String) = needles.any { message.contains(it, ignoreCase = true) }
    return when {
        has("App Check") -> AiErrorKind.FATAL
        has("no longer available", "is not found", "was not found") -> AiErrorKind.NEXT_MODEL
        has("resource has been exhausted", "rate limit") -> AiErrorKind.NEXT_MODEL
        has("high demand", "overloaded", "unavailable", "internal error", "deadline expired", "try again later") ->
            AiErrorKind.RETRYABLE
        else -> AiErrorKind.FATAL
    }
}

internal fun isTimeout(error: Throwable): Boolean =
    error is RequestTimeoutException || error is SocketTimeoutException || error.cause is SocketTimeoutException

internal fun isQuotaProblem(error: Throwable): Boolean =
    error is QuotaExceededException || (error is GeminiHttpException && error.httpCode == 429)

/** All models failed; [message] names the reason per model instead of a meaningless "Timeout". */
internal class AiUnavailableException(message: String, cause: Throwable? = null) : Exception(message, cause)

internal data class FailedAiAttempt(val model: String, val error: Exception)

/** e.g. "gemini-3.8-flash: Kontingent erschöpft · gemini-3.6-flash: keine Antwort" (latest reason per model). */
internal fun describeFailedAttempts(attempts: List<FailedAiAttempt>): String {
    val reasonByModel = linkedMapOf<String, String>()
    for (attempt in attempts) {
        reasonByModel[attempt.model] = when {
            isQuotaProblem(attempt.error) -> "Kontingent erschöpft"
            isTimeout(attempt.error) -> "keine Antwort"
            classifyAiError(attempt.error) == AiErrorKind.RETRYABLE -> "überlastet"
            else -> "nicht verfügbar"
        }
    }
    val quotaHint = if (reasonByModel.containsValue("Kontingent erschöpft")) {
        " Das Gratis-Kontingent gilt pro Minute und pro Tag – ein Tageslimit endet gegen 9 Uhr morgens."
    } else {
        ""
    }
    return "Gemini ist gerade nicht erreichbar (" +
        reasonByModel.entries.joinToString(" · ") { "${it.key}: ${it.value}" } +
        "). Bitte später erneut versuchen." + quotaHint
}

/** Keeps the informative part of a server message: which quota was hit instead of the generic help links. */
internal fun compactServerMessage(message: String): String {
    val quota = Regex("Quota exceeded for metric: [^\\n]{1,200}").findAll(message).map { it.value.trim() }.distinct().take(2)
        .joinToString(" | ")
    val retry = Regex("Please retry in [0-9.hms]+").find(message)?.value.orEmpty()
    return listOf(quota, retry).filter { it.isNotBlank() }.joinToString(" | ").ifBlank { message.replace('\n', ' ').take(220) }
}

/**
 * Runs [block] with each of [models] until one succeeds. Models with a temporary failure are tried again after each
 * pause in [retryPausesMillis] – Gemini "503 high demand" spikes usually pass within seconds. Models that answered
 * quickly with an error go first in the next round, models that hung until their timeout last; models that can't
 * answer at all (quota, retired) are dropped. The caller limits the total duration with withTimeout.
 */
internal suspend fun <T> runWithModelFallback(
    models: List<String> = AI_MODELS,
    retryPausesMillis: List<Long> = listOf(1_500L, 4_000L),
    onAttemptFailed: (model: String, error: Exception) -> Unit = { _, _ -> },
    block: suspend (model: String) -> T
): T {
    var lastError: Exception? = null
    var lastRetryableError: Exception? = null
    var candidates = models
    for (round in 0..retryPausesMillis.size) {
        if (round > 0) delay(retryPausesMillis[round - 1])
        val failedFast = mutableListOf<String>()
        val timedOut = mutableListOf<String>()
        for (model in candidates) {
            try {
                return block(model)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A blocking call aborted by cancellation surfaces as IOException: never continue in that case
                currentCoroutineContext().ensureActive()
                onAttemptFailed(model, e)
                lastError = e
                when (classifyAiError(e)) {
                    AiErrorKind.FATAL -> throw e
                    AiErrorKind.NEXT_MODEL -> Unit
                    AiErrorKind.RETRYABLE -> {
                        if (isTimeout(e)) timedOut.add(model) else failedFast.add(model)
                        lastRetryableError = e
                    }
                }
            }
        }
        candidates = failedFast + timedOut
        if (candidates.isEmpty()) break
    }
    // Prefer the temporary error: "overloaded, try again" is more useful than a 404 of the last fallback model
    throw lastRetryableError ?: lastError ?: IllegalStateException("Keine Antwort von Gemini erhalten.")
}
