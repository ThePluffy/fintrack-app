package com.example.system

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.widget.RemoteViews
import com.example.MainActivity
import com.example.R
import com.example.data.db.AppDatabase
import com.example.data.prefs.UserPreferencesRepository
import com.example.data.repository.FinanceRepository
import com.example.domain.BookingImpactCalculations
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.domain.OverviewCalculations
import com.example.domain.PayPalTransferMatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class FinanzKompassWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val pendingResult = goAsync()
        val appCtx = context.applicationContext
        widgetScope.launch {
            try {
                renderWidgets(appCtx, appWidgetManager, appWidgetIds)
            } catch (e: Exception) {
                AppErrorLogger.logError("Widget", "Homescreen-Widget konnte nicht aktualisiert werden", e)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_QUICK_ADD_TX = "com.example.action.QUICK_ADD_TX"
        const val ACTION_QUICK_SCAN_RECEIPT = "com.example.action.QUICK_SCAN_RECEIPT"
        const val ACTION_QUICK_IMPORT_CSV = "com.example.action.QUICK_IMPORT_CSV"

        private val widgetScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /** Wait before drawing, so a burst of changes (the app's state, a bank sync) draws the widget once. */
        internal const val UPDATE_DELAY_MS = 1_000L

        /** Pending update requests: conflated, a request during the wait or the drawing is one more drawing. */
        private val updateRequests = Channel<Context>(Channel.CONFLATED)

        private val updateWorker by lazy {
            widgetScope.launch {
                for (requested in updateRequests) {
                    delay(UPDATE_DELAY_MS)
                    // What came in during the wait is covered by this drawing: it reads the database afterwards
                    val appCtx = updateRequests.tryReceive().getOrNull() ?: requested
                    runCatching { renderAll(appCtx) }
                }
            }
        }

        /** Draws all widgets anew, at most once per [UPDATE_DELAY_MS] however often it is called. */
        fun updateAllWidgets(context: Context) {
            updateWorker.start()
            updateRequests.trySend(context.applicationContext)
        }

        private suspend fun renderAll(appCtx: Context) {
            val manager = AppWidgetManager.getInstance(appCtx) ?: return
            val ids = runCatching {
                manager.getAppWidgetIds(ComponentName(appCtx, FinanzKompassWidgetProvider::class.java))
            }.getOrNull() ?: return
            if (ids.isEmpty()) return
            renderWidgets(appCtx, manager, ids)
        }

        internal suspend fun renderWidgets(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetIds: IntArray
        ) {
            if (appWidgetIds.isEmpty()) return
            val repo = FinanceRepository(AppDatabase.getInstance(context).dao())
            val prefs = UserPreferencesRepository(context)
            val settings = prefs.getSettingsOnce()
            val currentYm = DateUtils.currentYearMonth()
            val todayKey = DateUtils.currentDateKey()

            val hideAmounts = settings.appLockEnabled && settings.hideWidgetAmountsWhenLocked
            val transactions = repo.getAllTransactionsOnce()
            val iouShares = repo.getIouSharesOnce()
            // Same as in the app: the minus of the months before is taken over
            val overview = OverviewCalculations.computeOverviewWithCarry(
                selectedYearMonth = currentYm,
                currentYearMonth = currentYm,
                firstYearMonth = BookingImpactCalculations.computeAvailableYearMonths(
                    transactions.filter { !it.isHidden },
                    iouShares
                ).firstOrNull(),
                carryOffMonths = OverviewCalculations.carryOffMonths(repo.getMonthSettingsOnce()),
                financialMonthStartDay = settings.financialMonthStartDay,
                fixedItems = repo.getFixedItemsOnce(),
                budgets = repo.getBudgetsOnce(),
                categories = repo.getCategoriesOnce(),
                // Same as in the app: undecided PayPal debits are no spending yet
                transactions = PayPalTransferMatcher.withUndecidedDebitsNeutral(repo.getAccountsOnce(), transactions),
                allocations = repo.getBudgetAllocationsOnce(),
                todayDateKey = todayKey,
                iouShares = iouShares
            ).overview

            val monthTitle = "FinTrack · ${DateUtils.formatMonthYearGerman(currentYm)}"
            val heroAmountText = if (hideAmounts) {
                "••• € verfügbar"
            } else {
                "${CurrencyUtils.formatEuro(overview.availableCents)} verfügbar"
            }
            val heroAmountColor = when {
                hideAmounts -> Color.WHITE
                overview.availableCents < 0L -> Color.parseColor("#FFFF8FA3")
                else -> Color.WHITE
            }
            val daysPart = when (overview.remainingDays) {
                0 -> "letzter Tag"
                1 -> "noch 1 Tag"
                else -> "noch ${overview.remainingDays} Tage"
            }
            val subtitleText = when {
                hideAmounts -> "App-Sperre aktiv · $daysPart"
                overview.availableCents > 0L -> "≈ ${CurrencyUtils.formatEuro(overview.dailyAvailableCents)} / Tag frei · $daysPart"
                else -> "Über dem verfügbaren Rahmen · $daysPart"
            }

            val openAppPending = buildLaunchPendingIntent(context, null, 7001)
            val addTxPending = buildLaunchPendingIntent(context, ACTION_QUICK_ADD_TX, 7002)
            val scanPending = buildLaunchPendingIntent(context, ACTION_QUICK_SCAN_RECEIPT, 7003)

            for (widgetId in appWidgetIds) {
                val views = RemoteViews(context.packageName, R.layout.widget_finanzkompass).apply {
                    setTextViewText(R.id.widget_month_title, monthTitle)
                    setTextViewText(R.id.widget_available_amount, heroAmountText)
                    setTextColor(R.id.widget_available_amount, heroAmountColor)
                    setTextViewText(R.id.widget_daily_subtitle, subtitleText)
                    setOnClickPendingIntent(R.id.widget_root, openAppPending)
                    setOnClickPendingIntent(R.id.widget_btn_add_tx, addTxPending)
                    setOnClickPendingIntent(R.id.widget_btn_scan, scanPending)
                }
                appWidgetManager.updateAppWidget(widgetId, views)
            }
        }

        private fun buildLaunchPendingIntent(context: Context, action: String?, requestCode: Int): PendingIntent {
            val intent = Intent(context, MainActivity::class.java).apply {
                if (action != null) {
                    this.action = action
                }
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            return PendingIntent.getActivity(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }
}
