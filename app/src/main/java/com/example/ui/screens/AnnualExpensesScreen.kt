// "Jahresausgaben": every booking that reduces the yearly free money, with and without an annual budget.
// Opened from the "Freies Geld" card of the Budgets tab.

package com.example.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.model.CategoryEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.domain.AnnualExpenseBooking
import com.example.domain.AnnualExpenseCategory
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.ui.components.CategoryIconBadge
import com.example.ui.components.FinanceCard
import com.example.ui.components.KeyboardAwareBackHandler
import com.example.ui.theme.LocalFinanceColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AnnualExpensesScreen(
    year: Int,
    expenses: List<AnnualExpenseCategory>,
    categories: List<CategoryEntity>,
    snackbarHostState: SnackbarHostState,
    onOpenBooking: (TransactionEntity) -> Unit,
    onBack: () -> Unit
) {
    KeyboardAwareBackHandler(onClose = onBack)
    val categoryById = remember(categories) { categories.associateBy { it.id } }
    val (savings, spent) = remember(expenses) { expenses.partition { it.isSavings } }
    val (withBudget, withoutBudget) = remember(spent) { spent.partition { it.hasAnnualBudget } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Jahresausgaben $year") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Zurück")
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .testTag("annual_expenses_screen"),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                FinanceCard {
                    Text("Insgesamt ausgegeben", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = CurrencyUtils.formatEuro(spent.sumOf { it.netExpenseCents }),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.testTag("annual_expenses_total")
                    )
                    Text(
                        text = if (spent.isEmpty()) {
                            "In diesem Jahr gibt es noch keine Ausgaben in Jahreskategorien (z. B. Urlaub)."
                        } else {
                            "Alle Ausgaben in Jahreskategorien. Sie gehen vom freien Geld des Jahres ab, nicht vom Monat."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            expenseGroup("Mit Jahresbudget", withBudget, categoryById, onOpenBooking)
            expenseGroup("Ohne Jahresbudget", withoutBudget, categoryById, onOpenBooking)
            expenseGroup("Angelegt, nicht ausgegeben", savings, categoryById, onOpenBooking)
        }
    }
}

private fun LazyListScope.expenseGroup(
    title: String,
    group: List<AnnualExpenseCategory>,
    categoryById: Map<Long, CategoryEntity>,
    onOpenBooking: (TransactionEntity) -> Unit
) {
    if (group.isEmpty()) return
    item(key = title) {
        AmountRow(title, group.sumOf { it.netExpenseCents })
    }
    items(group, key = { it.categoryId }) { expense ->
        val category = categoryById[expense.categoryId]
        FinanceCard(modifier = Modifier.testTag("annual_expenses_category_${expense.categoryId}")) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CategoryIconBadge(category?.iconKey ?: "category", category?.colorHex ?: "#857AF5", size = 34.dp, iconSize = 18.dp)
                Spacer(Modifier.width(10.dp))
                AmountRow(category?.name ?: "Ohne Kategorie", expense.netExpenseCents)
            }
            expense.bookings.forEach { booking ->
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
                BookingRow(booking, onOpenBooking)
            }
        }
    }
}

@Composable
private fun AmountRow(title: String, cents: Long) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = CurrencyUtils.formatEuro(cents),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )
    }
}

/** One booking with its share of the year; a tap opens it. */
@Composable
private fun BookingRow(booking: AnnualExpenseBooking, onOpenBooking: (TransactionEntity) -> Unit) {
    val ext = LocalFinanceColors.current
    val tx = booking.tx
    val isExpense = tx.type == TransactionType.EXPENSE
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onOpenBooking(tx) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = tx.merchantName,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = DateUtils.formatDateGerman(tx.dateKey) + when {
                    tx.type == TransactionType.REFUND -> " · Rückzahlung"
                    tx.type == TransactionType.INCOME -> " · Einnahme"
                    booking.amountCents != tx.amountCents -> " · dein Anteil von ${CurrencyUtils.formatEuro(tx.amountCents)}"
                    else -> ""
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            text = CurrencyUtils.formatEuro(if (isExpense) -booking.amountCents else booking.amountCents, showPlus = true),
            style = MaterialTheme.typography.labelLarge,
            color = if (isExpense) MaterialTheme.colorScheme.onSurface else ext.positive
        )
    }
}
