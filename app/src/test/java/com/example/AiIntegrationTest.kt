package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.ai.AI_MODELS
import com.example.ai.AiErrorKind
import com.example.ai.FailedAiAttempt
import com.example.ai.FinanceAiService
import com.example.ai.GeminiHttpException
import com.example.ai.MERCHANT_LOOKUP_TIMEOUT_MS
import com.example.ai.MissingGeminiApiKeyException
import com.example.ai.classifyAiError
import com.example.ai.classifyServerMessage
import com.example.ai.compactServerMessage
import com.example.ai.describeFailedAttempts
import com.example.ai.perModelTimeoutMs
import com.example.ai.runWithModelFallback
import com.example.data.db.AppDatabase
import com.example.data.model.TariffAlertEntity
import com.example.data.repository.FinanceRepository
import com.example.ui.receiptFileProviderAuthority
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.ServerSocket
import java.net.SocketTimeoutException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AiIntegrationTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `overloaded models are retried instead of failing after one pass`() = runTest {
        val calls = mutableListOf<String>()
        val result = runWithModelFallback { model ->
            calls.add(model)
            if (calls.size <= AI_MODELS.size) throw GeminiHttpException(503, "overloaded")
            "ok"
        }
        assertEquals("ok", result)
        assertEquals(AI_MODELS + AI_MODELS.first(), calls)
    }

    @Test
    fun `fatal errors stop immediately and quota errors do not trigger useless retry rounds`() = runTest {
        var calls = 0
        try {
            runWithModelFallback<String> { calls++; throw GeminiHttpException(403, "forbidden") }
            fail("expected failure")
        } catch (e: GeminiHttpException) {
            assertEquals(403, e.httpCode)
        }
        assertEquals(1, calls)

        calls = 0
        try {
            runWithModelFallback<String> { calls++; throw GeminiHttpException(429, "quota") }
            fail("expected failure")
        } catch (e: GeminiHttpException) {
            assertEquals(429, e.httpCode)
        }
        assertEquals(AI_MODELS.size, calls)
    }

    @Test
    fun `hanging models are retried last and models without quota are dropped`() = runTest {
        val calls = mutableListOf<String>()
        val models = listOf("a", "b", "c")
        val (first, second, third) = models
        try {
            runWithModelFallback<String>(models = models, retryPausesMillis = listOf(10L)) { model ->
                calls.add(model)
                throw when (model) {
                    first -> GeminiHttpException(429, "quota")
                    second -> SocketTimeoutException("timeout")
                    else -> GeminiHttpException(503, "overloaded")
                }
            }
            fail("expected failure")
        } catch (_: Exception) {
            // expected
        }
        assertEquals(listOf(first, second, third, third, second), calls)
    }

    @Test
    fun `temporary error is reported rather than the 404 of the last fallback model`() = runTest {
        try {
            runWithModelFallback<String> { model ->
                throw GeminiHttpException(if (model == AI_MODELS.last()) 404 else 503, model)
            }
            fail("expected failure")
        } catch (e: GeminiHttpException) {
            assertEquals(503, e.httpCode)
        }
    }

    @Test
    fun `final error names the reason per model and the exceeded quota`() {
        val text = describeFailedAttempts(
            listOf(
                FailedAiAttempt("m1", GeminiHttpException(429, "quota")),
                FailedAiAttempt("m2", SocketTimeoutException("timeout")),
                FailedAiAttempt("m3", GeminiHttpException(503, "overloaded"))
            )
        )
        assertTrue(text, text.contains("m1: Kontingent erschöpft · m2: keine Antwort · m3: überlastet"))
        assertTrue(text, text.contains("9 Uhr"))

        assertEquals(
            "Quota exceeded for metric: requests, limit: 20, model: x | Please retry in 33.5s",
            compactServerMessage("You exceeded your current quota.\n* Quota exceeded for metric: requests, limit: 20, model: x\nPlease retry in 33.5s.")
                .removeSuffix(".")
        )
    }

    @Test
    fun `one hanging model leaves time for a fallback within the total limit`() {
        assertEquals(12_000L, perModelTimeoutMs(MERCHANT_LOOKUP_TIMEOUT_MS, hasFile = false, singleAttempt = false))
        assertEquals(10_000L, perModelTimeoutMs(10_000L, hasFile = false, singleAttempt = true))
        assertEquals(20_000L, perModelTimeoutMs(75_000L, hasFile = false, singleAttempt = false))
        assertEquals(30_000L, perModelTimeoutMs(90_000L, hasFile = true, singleAttempt = false))
    }

    @Test
    fun `error classification`() {
        assertEquals(AiErrorKind.FATAL, classifyServerMessage("Firebase App Check token is invalid."))
        assertEquals(
            AiErrorKind.RETRYABLE,
            classifyServerMessage("This model is currently experiencing high demand. Please try again later.")
        )
        assertEquals(
            AiErrorKind.NEXT_MODEL,
            classifyServerMessage("This model models/gemini-2.5-flash is no longer available to new users.")
        )
        assertEquals(AiErrorKind.RETRYABLE, classifyAiError(SocketTimeoutException("timeout")))
        assertEquals(AiErrorKind.RETRYABLE, classifyAiError(IOException("reset")))
        assertEquals(AiErrorKind.FATAL, classifyAiError(IllegalStateException("empty")))
    }

    @Test
    fun `time limit aborts a hanging server connection immediately`() {
        ServerSocket(0).use { server -> // accepts the connection (backlog) but never answers
            val start = System.nanoTime()
            try {
                runBlocking {
                    withTimeout(1_000) {
                        FinanceAiService().postJson(
                            "http://127.0.0.1:${server.localPort}/", "test", ByteArray(10), 20_000
                        )
                    }
                }
                fail("expected timeout")
            } catch (_: TimeoutCancellationException) {
                // expected
            }
            val elapsedMs = (System.nanoTime() - start) / 1_000_000
            assertTrue("took $elapsedMs ms", elapsedMs < 6_000)
        }
    }

    @Test
    fun `camera receipt uri uses the authority declared in the manifest`() {
        // FileProvider.getUriForFile() itself can't run on a Windows JVM (path separators), so check the lookup it does
        assertTrue(context.packageManager.resolveContentProvider(receiptFileProviderAuthority(context), 0) != null)
    }

    @Test
    fun `repeated tariff checks update the visible alert instead of adding duplicates`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val repo = FinanceRepository(db.dao())
            fun alert(summary: String, fixedId: Long? = 7L) =
                TariffAlertEntity(fixedItemId = fixedId, title = "Günstigerer Tarif: DSL", summary = summary)

            val first = repo.upsertActiveTariffAlert(alert("alt"))
            val second = repo.upsertActiveTariffAlert(alert("neu"))
            assertEquals(first, second)
            assertEquals(listOf("neu"), repo.getAllTariffAlertsOnce().map { it.summary })

            // A dismissed alert stays dismissed, a later finding creates a new one
            repo.dismissTariffAlert(first)
            repo.upsertActiveTariffAlert(alert("später"))
            assertEquals(2, repo.getAllTariffAlertsOnce().size)

            repo.upsertActiveTariffAlert(alert("ohne Fixposten", fixedId = null))
            repo.upsertActiveTariffAlert(alert("ohne Fixposten 2", fixedId = null))
            assertEquals(3, repo.getAllTariffAlertsOnce().size)
        } finally {
            db.close()
        }
    }

    @Test
    fun `public build without user api key refuses ai calls locally instead of hitting firebase`() = runTest {
        val unconfigured = FinanceAiService(
            apiKeyProvider = { "" },
            allowFirebaseFallback = { false }
        )
        assertFalse(unconfigured.isAiConfigured())

        val catRes = unconfigured.categorizeMerchant("REWE", "Kartenzahlung", listOf("Lebensmittel"))
        assertTrue(catRes.exceptionOrNull() is MissingGeminiApiKeyException)

        val budRes = unconfigured.generateBudgetSuggestions("Einkommen: 2000 EUR", listOf("Lebensmittel"))
        assertTrue(budRes.exceptionOrNull() is MissingGeminiApiKeyException)

        val configured = FinanceAiService(
            apiKeyProvider = { "AIzaTestUserKey" },
            allowFirebaseFallback = { false }
        )
        assertTrue(configured.isAiConfigured())
    }
}
