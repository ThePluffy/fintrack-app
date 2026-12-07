package com.example

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.bank.SecretBox
import com.example.data.prefs.UserPreferencesRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SettingsPrivacyTest {

    /** Stand-in for the Android Keystore, which Robolectric doesn't have. */
    private object XorBox : SecretBox {
        override fun encrypt(plain: ByteArray) = plain.map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
        override fun decrypt(encrypted: ByteArray) = encrypt(encrypted)
    }

    /** Like a phone after a device-to-device transfer: the Keystore key stayed on the old device. */
    private object ForeignDeviceBox : SecretBox {
        override fun encrypt(plain: ByteArray) = XorBox.encrypt(plain)
        override fun decrypt(encrypted: ByteArray): ByteArray = throw javax.crypto.AEADBadTagException()
    }

    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `the gemini key is stored encrypted and read back`() = runBlocking {
        val prefs = UserPreferencesRepository(context, XorBox)
        prefs.clearAll()
        prefs.setGeminiApiKey("  AIzaSecretTestKey123  ")

        assertEquals("AIzaSecretTestKey123", prefs.getSettingsOnce().geminiApiKey)
        // No plain copy is left: without the right Keystore key nothing can be read
        assertEquals("", UserPreferencesRepository(context, ForeignDeviceBox).getSettingsOnce().geminiApiKey)

        prefs.setGeminiApiKey("")
        assertEquals("", prefs.getSettingsOnce().geminiApiKey)
    }

    @Test
    fun `a key this device can't decrypt counts as missing and is removed at start`() = runBlocking {
        UserPreferencesRepository(context, XorBox).apply {
            clearAll()
            setGeminiApiKey("AIzaFromOldPhone")
        }
        val onNewPhone = UserPreferencesRepository(context, ForeignDeviceBox)
        assertEquals("", onNewPhone.getSettingsOnce().geminiApiKey)

        onNewPhone.prepareGeminiApiKey()
        // Removed, so even the original box finds nothing any more
        assertEquals("", UserPreferencesRepository(context, XorBox).getSettingsOnce().geminiApiKey)
    }

    @Test
    fun `automatic merchant lookup is off by default and can be switched on`() = runBlocking {
        val prefs = UserPreferencesRepository(context, XorBox)
        prefs.clearAll()
        assertFalse(prefs.getSettingsOnce().autoMerchantLookupEnabled)

        prefs.setAutoMerchantLookupEnabled(true)
        assertEquals(true, prefs.getSettingsOnce().autoMerchantLookupEnabled)
    }

    @Test
    fun `clearing all settings also removes the gemini key`() = runBlocking {
        val prefs = UserPreferencesRepository(context, XorBox)
        prefs.setGeminiApiKey("AIzaToBeWiped")
        prefs.setAutoMerchantLookupEnabled(true)
        prefs.setOnboardingDone(true)

        prefs.clearAll()

        val settings = prefs.getSettingsOnce()
        assertEquals("", settings.geminiApiKey)
        assertFalse(settings.autoMerchantLookupEnabled)
        assertFalse(settings.onboardingDone)
    }
}
