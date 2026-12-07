package com.example.system

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.domain.BudgetProgress
import com.example.domain.CurrencyUtils

object NotificationHelper {
    const val CHANNEL_BUDGET_ALERTS = "budget_alerts"
    const val CHANNEL_TARIFF_CHECKS = "tariff_checks"
    const val CHANNEL_CONTRACT_DEADLINES = "contract_deadlines"

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val budgetChannel = NotificationChannel(
                CHANNEL_BUDGET_ALERTS,
                "Budget-Warnungen",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Benachrichtigt dich, wenn ein Budget fast aufgebraucht oder überzogen ist."
            }
            val tariffChannel = NotificationChannel(
                CHANNEL_TARIFF_CHECKS,
                "Vertrags- & Tarif-Check",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Monatliche Hinweise zu günstigeren Tarifen und Versicherungen."
            }
            val deadlineChannel = NotificationChannel(
                CHANNEL_CONTRACT_DEADLINES,
                "Kündigungswecker",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Erinnert rechtzeitig vor Ablauf einer Vertrags-Kündigungsfrist."
            }
            nm.createNotificationChannel(budgetChannel)
            nm.createNotificationChannel(tariffChannel)
            nm.createNotificationChannel(deadlineChannel)
        }
    }

    fun hasNotificationPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    /**
     * Whether a notification would actually be shown: the runtime permission (API 33+) and the app's notification
     * switch in the system settings. Below API 33 only the switch can turn them off.
     */
    fun canPost(context: Context): Boolean =
        hasNotificationPermission(context) && NotificationManagerCompat.from(context).areNotificationsEnabled()

    /**
     * Texts of a budget warning. With [hideAmounts] (app lock on) they name only the budget: the text is readable on
     * the lock screen when Android shows notification contents there.
     */
    internal fun budgetAlertTexts(progress: BudgetProgress, isOverdrawn: Boolean, hideAmounts: Boolean): Pair<String, String> {
        if (hideAmounts) {
            val title = if (isOverdrawn) "Budget „${progress.budget.name}“ überzogen"
            else "Budget „${progress.budget.name}“ fast aufgebraucht"
            return title to "Details siehst du in FinTrack."
        }
        val title = if (isOverdrawn) {
            "Budget „${progress.budget.name}“ überzogen"
        } else {
            "Budget „${progress.budget.name}“ fast aufgebraucht (${progress.percentInt} %)"
        }
        val body = if (isOverdrawn) {
            "Überzogen um ${CurrencyUtils.formatEuro(progress.overdrawnCents)} (Limit: ${CurrencyUtils.formatEuro(progress.effectiveLimitCents)})."
        } else {
            "Noch ${CurrencyUtils.formatEuro(progress.remainingCents.coerceAtLeast(0L))} von ${CurrencyUtils.formatEuro(progress.effectiveLimitCents)} übrig."
        }
        return title to body
    }

    /** Shown instead of the notification on a lock screen that hides sensitive contents. */
    private fun neutralPublicVersion(context: Context, channelId: String): Notification =
        NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_stat_notify)
            .setContentTitle("FinTrack")
            .setContentText("Neue Meldung – zum Ansehen entsperren")
            .build()

    fun showBudgetAlert(
        context: Context,
        progress: BudgetProgress,
        isOverdrawn: Boolean,
        hideAmounts: Boolean = false
    ) {
        if (!hasNotificationPermission(context)) return
        ensureChannels(context)

        val (title, body) = budgetAlertTexts(progress, isOverdrawn, hideAmounts)

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            context,
            progress.budget.id.toInt(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_BUDGET_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_notify)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(neutralPublicVersion(context, CHANNEL_BUDGET_ALERTS))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()

        notifySafely(
            context,
            (10_000 + progress.budget.id * 10 + if (isOverdrawn) 1 else 0).toInt(),
            notification
        )
    }

    fun showTariffSavingsNotification(
        context: Context,
        title: String,
        message: String,
        notificationId: Int = 20_001
    ) {
        if (!hasNotificationPermission(context)) return
        ensureChannels(context)

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            context,
            notificationId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_TARIFF_CHECKS)
            .setSmallIcon(R.drawable.ic_stat_notify)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(neutralPublicVersion(context, CHANNEL_TARIFF_CHECKS))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()

        notifySafely(context, notificationId, notification)
    }

    fun showContractDeadlineNotification(
        context: Context,
        title: String,
        message: String,
        notificationId: Int
    ) {
        if (!hasNotificationPermission(context)) return
        ensureChannels(context)

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            context,
            notificationId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_CONTRACT_DEADLINES)
            .setSmallIcon(R.drawable.ic_stat_notify)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(neutralPublicVersion(context, CHANNEL_CONTRACT_DEADLINES))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()

        notifySafely(context, notificationId, notification)
    }

    private fun notifySafely(context: Context, notificationId: Int, notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        try {
            NotificationManagerCompat.from(context).notify(notificationId, notification)
        } catch (_: SecurityException) {
            // Permission may be revoked concurrently by the user
        }
    }
}
