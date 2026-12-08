// Main tab navigation of the app: tab definitions, the top bar and the bottom bar / navigation rail.
// Used by FinanzKompassApp.kt.

package com.example.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.EventRepeat
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.PieChartOutline
import androidx.compose.material.icons.rounded.AccountBalanceWallet
import androidx.compose.material.icons.rounded.EventRepeat
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.PieChart
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.screens.TxTopBarActions

internal data class NavTab(
    val index: Int,
    val label: String,
    val title: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

internal val mainTabs = listOf(
    NavTab(0, "Übersicht", "FinTrack", Icons.Rounded.Home, Icons.Outlined.Home, "nav_overview"),
    NavTab(1, "Budgets", "Budgets", Icons.Rounded.PieChart, Icons.Outlined.PieChartOutline, "nav_budgets"),
    NavTab(2, "Fixkosten", "Fixkosten", Icons.Rounded.EventRepeat, Icons.Outlined.EventRepeat, "nav_fixed"),
    NavTab(3, "Buchungen", "Buchungen", Icons.AutoMirrored.Rounded.ReceiptLong, Icons.AutoMirrored.Outlined.ReceiptLong, "nav_transactions"),
    NavTab(4, "Prognose", "Vermögen & Prognose", Icons.Rounded.AccountBalanceWallet, Icons.Outlined.AccountBalanceWallet, "nav_forecast")
)

/**
 * Top bar of the main tabs: logo + title, the Buchungen filter/search shortcuts (while that tab's own header
 * row is scrolled away; [lastTxTopBarActions] keeps them rendered while they fade out), undo and settings.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppTopBar(
    title: String,
    selectedTab: Int,
    txTopBarActions: TxTopBarActions?,
    lastTxTopBarActions: TxTopBarActions?,
    canUndo: Boolean,
    onUndo: () -> Unit,
    onOpenSettings: () -> Unit
) {
    TopAppBar(
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (selectedTab == 0) {
                    Image(
                        painter = painterResource(R.drawable.ic_compass_logo),
                        contentDescription = null,
                        modifier = Modifier.size(26.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    text = title,
                    fontWeight = FontWeight.Bold
                )
            }
        },
        actions = {
            AnimatedVisibility(
                visible = selectedTab == 3 && txTopBarActions != null,
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                val txActions = txTopBarActions ?: lastTxTopBarActions
                if (txActions != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = txActions.onFilter,
                            modifier = Modifier.testTag("top_tx_filter_btn")
                        ) {
                            BadgedBox(
                                badge = {
                                    if (txActions.activeFilterCount > 0) {
                                        Badge { Text(txActions.activeFilterCount.toString()) }
                                    }
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.FilterList,
                                    contentDescription = "Nach Konto und Kategorie filtern",
                                    tint = if (txActions.activeFilterCount > 0) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        LocalContentColor.current
                                    }
                                )
                            }
                        }
                        IconButton(
                            onClick = txActions.onSearch,
                            modifier = Modifier.testTag("top_tx_search_btn")
                        ) {
                            Icon(Icons.Rounded.Search, contentDescription = "Suchen")
                        }
                    }
                }
            }
            if (canUndo) {
                IconButton(
                    onClick = onUndo,
                    modifier = Modifier.testTag("top_undo_btn")
                ) {
                    Icon(
                        Icons.AutoMirrored.Rounded.Undo,
                        contentDescription = "Rückgängig"
                    )
                }
            }
            IconButton(
                onClick = onOpenSettings,
                modifier = Modifier.testTag("top_settings_btn")
            ) {
                Icon(Icons.Rounded.Settings, contentDescription = "Einstellungen")
            }
        }
    )
}

/** Bottom navigation bar with the five main tabs (narrow screens). */
@Composable
internal fun AppNavigationBar(selectedTab: Int, onSelectTab: (Int) -> Unit) {
    NavigationBar {
        mainTabs.forEach { tab ->
            val isSelected = selectedTab == tab.index
            NavigationBarItem(
                selected = isSelected,
                onClick = { onSelectTab(tab.index) },
                icon = {
                    Icon(
                        imageVector = if (isSelected) tab.selectedIcon else tab.unselectedIcon,
                        contentDescription = tab.label
                    )
                },
                label = { Text(tab.label, maxLines = 1) },
                modifier = Modifier.testTag(tab.testTag)
            )
        }
    }
}

/** Navigation rail with the five main tabs (screens at least 700 dp wide). */
@Composable
internal fun AppNavigationRail(selectedTab: Int, onSelectTab: (Int) -> Unit) {
    NavigationRail {
        mainTabs.forEach { tab ->
            val isSelected = selectedTab == tab.index
            NavigationRailItem(
                selected = isSelected,
                onClick = { onSelectTab(tab.index) },
                icon = {
                    Icon(
                        imageVector = if (isSelected) tab.selectedIcon else tab.unselectedIcon,
                        contentDescription = tab.label
                    )
                },
                label = { Text(tab.label) },
                modifier = Modifier.testTag(tab.testTag)
            )
        }
    }
}
