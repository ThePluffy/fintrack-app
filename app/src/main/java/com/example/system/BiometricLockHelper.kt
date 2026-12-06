package com.example.system

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import androidx.core.content.ContextCompat

object BiometricLockHelper {

    /**
     * Error codes meaning "this device can't enforce the lock at all" (no hardware / nothing enrolled /
     * no screen lock). In that case the gate must not lock the user out of their own data.
     */
    @SuppressLint("InlinedApi")
    private val UNAVAILABLE_ERROR_CODES = setOf(
        BiometricPrompt.BIOMETRIC_ERROR_HW_UNAVAILABLE,
        BiometricPrompt.BIOMETRIC_ERROR_HW_NOT_PRESENT,
        BiometricPrompt.BIOMETRIC_ERROR_NO_BIOMETRICS,
        14 // BIOMETRIC_ERROR_NO_DEVICE_CREDENTIAL (API 29+)
    )

    fun isDeviceLockAvailable(context: Context): Boolean {
        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                val bm = context.getSystemService(Context.BIOMETRIC_SERVICE) as? BiometricManager
                val res = bm?.canAuthenticate(
                    BiometricManager.Authenticators.BIOMETRIC_WEAK or
                        BiometricManager.Authenticators.DEVICE_CREDENTIAL
                )
                res == BiometricManager.BIOMETRIC_SUCCESS
            }
            // Android 10: biometrics OR device PIN/pattern via setDeviceCredentialAllowed
            Build.VERSION.SDK_INT == Build.VERSION_CODES.Q -> {
                val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
                km?.isDeviceSecure == true
            }
            // Android 9: BiometricPrompt supports biometrics only (no PIN fallback).
            // FingerprintManager was removed from the compile SDK in API 37, so query it
            // reflectively on API 28 devices where it is still present at runtime.
            Build.VERSION.SDK_INT == Build.VERSION_CODES.P -> {
                runCatching {
                    @Suppress("WrongConstant")
                    val fm = context.getSystemService("fingerprint") ?: return@runCatching false
                    val isHardwareDetected = fm.javaClass
                        .getMethod("isHardwareDetected")
                        .invoke(fm) as? Boolean ?: false
                    val hasEnrolled = fm.javaClass
                        .getMethod("hasEnrolledFingerprints")
                        .invoke(fm) as? Boolean ?: false
                    isHardwareDetected && hasEnrolled
                }.getOrDefault(false)
            }
            // Android 7/8: no BiometricPrompt available -> lock cannot be enforced
            else -> false
        }
    }

    /**
     * @param onError message + `lockUnavailable` = true if the device cannot authenticate at all
     *                (then the caller should not keep the user locked out).
     */
    fun authenticate(
        context: Context,
        onSuccess: () -> Unit,
        onError: (message: String, lockUnavailable: Boolean) -> Unit
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            onError("Geräte-Biometrie erfordert Android 9 oder neuer.", true)
            return
        }
        try {
            val executor = ContextCompat.getMainExecutor(context)
            val builder = BiometricPrompt.Builder(context)
                .setTitle("FinTrack entsperren")
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                    builder.setSubtitle("Bestätige deine Identität mit Biometrie oder Geräte-PIN")
                    builder.setAllowedAuthenticators(
                        BiometricManager.Authenticators.BIOMETRIC_WEAK or
                            BiometricManager.Authenticators.DEVICE_CREDENTIAL
                    )
                }
                Build.VERSION.SDK_INT == Build.VERSION_CODES.Q -> {
                    builder.setSubtitle("Bestätige deine Identität mit Biometrie oder Geräte-PIN")
                    @Suppress("DEPRECATION")
                    builder.setDeviceCredentialAllowed(true)
                }
                else -> {
                    builder.setSubtitle("Fingerabdruck oder Biometrie bestätigen")
                    builder.setNegativeButton("Abbrechen", executor) { _, _ ->
                        onError("Entsperrung abgebrochen", false)
                    }
                }
            }
            builder.build().authenticate(
                CancellationSignal(),
                executor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                        onSuccess()
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                        onError(
                            errString?.toString() ?: "Authentifizierung abgebrochen",
                            errorCode in UNAVAILABLE_ERROR_CODES
                        )
                    }
                }
            )
        } catch (e: Exception) {
            onError(e.localizedMessage ?: "Biometrie nicht verfügbar", true)
        }
    }
}
