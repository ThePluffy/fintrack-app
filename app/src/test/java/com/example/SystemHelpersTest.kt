package com.example

import android.app.job.JobScheduler
import android.content.Context
import android.hardware.biometrics.BiometricManager
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.BudgetEntity
import com.example.data.model.CategoryEntity
import com.example.domain.BudgetProgress
import com.example.system.BiometricLockHelper
import com.example.system.NotificationHelper
import com.example.system.TariffCheckJobService
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBiometricManager

@RunWith(RobolectricTestRunner::class)
class SystemHelpersTest {

    @Test
    @Config(sdk = [24])
    fun `tariff check job schedules safely on api 24 without api 26 battery flag crash`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        TariffCheckJobService.scheduleMonthlyCheck(context, enabled = true)
        val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
        assertTrue(scheduler.allPendingJobs.any { it.id == 4201 })

        TariffCheckJobService.scheduleMonthlyCheck(context, enabled = false)
        assertTrue(scheduler.allPendingJobs.none { it.id == 4201 })
    }

    @Test
    @Config(sdk = [36])
    fun `tariff check job schedules and cancels on api 36`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        TariffCheckJobService.scheduleMonthlyCheck(context, enabled = true)
        val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
        assertTrue(scheduler.allPendingJobs.any { it.id == 4201 })

        TariffCheckJobService.scheduleMonthlyCheck(context, enabled = false)
        assertTrue(scheduler.allPendingJobs.none { it.id == 4201 })
    }

    @Test
    @Config(sdk = [28])
    fun `biometric lock helper handles api 28 without compile-time fingerprint api`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // Default Robolectric environment has no enrolled fingerprints -> safely returns false
        assertFalse(BiometricLockHelper.isDeviceLockAvailable(context))
    }

    @Test
    @Config(sdk = [36])
    fun `biometric lock helper reflects BiometricManager availability on api 36`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val bm = context.getSystemService(Context.BIOMETRIC_SERVICE) as BiometricManager
        val shadowBm = Shadow.extract<ShadowBiometricManager>(bm)

        shadowBm.setCanAuthenticate(true)
        assertTrue(BiometricLockHelper.isDeviceLockAvailable(context))

        shadowBm.setCanAuthenticate(false)
        assertFalse(BiometricLockHelper.isDeviceLockAvailable(context))
    }

    @Test
    @Config(sdk = [36])
    fun `notification helper safely skips posting when permission is not granted on api 36`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertFalse(NotificationHelper.hasNotificationPermission(context))

        NotificationHelper.showTariffSavingsNotification(
            context = context,
            title = "Test",
            message = "Nachricht"
        )
        NotificationHelper.showBudgetAlert(
            context = context,
            progress = BudgetProgress(
                budget = BudgetEntity(id = 1L, name = "Lebensmittel", categoryId = 1L, limitCents = 10_000L),
                category = CategoryEntity(id = 1L, name = "Lebensmittel"),
                baseLimitCents = 10_000L,
                extraAllocatedCents = 0L,
                effectiveLimitCents = 10_000L,
                spentCents = 9_000L,
                refundedCents = 0L
            ),
            isOverdrawn = false
        )
    }
}
