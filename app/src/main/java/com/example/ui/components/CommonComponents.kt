package com.example.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.rounded.AccountBalance
import androidx.compose.material.icons.rounded.AccountBalanceWallet
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.CardGiftcard
import androidx.compose.material.icons.rounded.Category
import androidx.compose.material.icons.rounded.Checkroom
import androidx.compose.material.icons.rounded.ChildCare
import androidx.compose.material.icons.rounded.CreditCard
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Euro
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material.icons.rounded.Flight
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LocalBar
import androidx.compose.material.icons.rounded.LocalCafe
import androidx.compose.material.icons.rounded.LocalGasStation
import androidx.compose.material.icons.rounded.LocalHospital
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Payments
import androidx.compose.material.icons.rounded.PedalBike
import androidx.compose.material.icons.rounded.Pets
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PieChart
import androidx.compose.material.icons.rounded.Restaurant
import androidx.compose.material.icons.rounded.Savings
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.Sell
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.ShoppingBag
import androidx.compose.material.icons.rounded.ShoppingCart
import androidx.compose.material.icons.rounded.Spa
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.Subscriptions
import androidx.compose.material.icons.rounded.Tag
import androidx.compose.material.icons.rounded.Train
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.Work
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.domain.BarSegment
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.ui.theme.LocalFinanceColors
import com.example.ui.theme.parseHexColor
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Keyboard-first BackHandler:
 * - If the soft keyboard is currently open, the FIRST back press ONLY closes the keyboard & clears focus.
 * - A SECOND back press (or immediate press when keyboard is closed) triggers [onClose].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KeyboardAwareBackHandler(
    enabled: Boolean = true,
    onClose: () -> Unit
) {
    val isImeVisible = WindowInsets.isImeVisible
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current

    BackHandler(enabled = enabled) {
        if (isImeVisible) {
            keyboardController?.hide()
            focusManager.clearFocus()
        } else {
            onClose()
        }
    }
}

/**
 * Edge-to-edge safe dialog wrapper that strictly bounds the dialog inside [WindowInsets.safeDrawing]
 * (status bar, display cutout, navigation bar) and [imePadding] so tall dialogs never clip under
 * the status bar or push their bottom action bar off-screen.
 */
@Composable
fun SafeAppDialog(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    horizontalPadding: Dp = 12.dp,
    verticalPadding: Dp = 12.dp,
    content: @Composable () -> Unit
) {
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        KeyboardAwareBackHandler(onClose = onDismissRequest)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .imePadding()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismissRequest
                )
                .padding(horizontal = horizontalPadding, vertical = verticalPadding),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 2.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {}
                    )
                    .then(modifier)
            ) {
                content()
            }
        }
    }
}

fun iconForKey(key: String): ImageVector {
    return when (key) {
        "shopping_cart" -> Icons.Rounded.ShoppingCart
        "home" -> Icons.Rounded.Home
        "shopping_bag" -> Icons.Rounded.ShoppingBag
        "restaurant" -> Icons.Rounded.Restaurant
        "local_cafe" -> Icons.Rounded.LocalCafe
        "local_bar" -> Icons.Rounded.LocalBar
        "directions_car" -> Icons.Rounded.DirectionsCar
        "local_gas_station" -> Icons.Rounded.LocalGasStation
        "train" -> Icons.Rounded.Train
        "pedal_bike" -> Icons.Rounded.PedalBike
        "shield" -> Icons.Rounded.Shield
        "bolt" -> Icons.Rounded.Bolt
        "wifi" -> Icons.Rounded.Wifi
        "phone_android" -> Icons.Rounded.PhoneAndroid
        "subscriptions" -> Icons.Rounded.Subscriptions
        "devices" -> Icons.Rounded.Devices
        "flight" -> Icons.Rounded.Flight
        "fitness_center" -> Icons.Rounded.FitnessCenter
        "spa" -> Icons.Rounded.Spa
        "local_hospital" -> Icons.Rounded.LocalHospital
        "pets" -> Icons.Rounded.Pets
        "child_care" -> Icons.Rounded.ChildCare
        "checkroom" -> Icons.Rounded.Checkroom
        "card_giftcard" -> Icons.Rounded.CardGiftcard
        "sports_esports" -> Icons.Rounded.SportsEsports
        "music_note" -> Icons.Rounded.MusicNote
        "menu_book" -> Icons.AutoMirrored.Rounded.MenuBook
        "build" -> Icons.Rounded.Build
        "payments" -> Icons.Rounded.Payments
        "euro" -> Icons.Rounded.Euro
        "credit_card" -> Icons.Rounded.CreditCard
        "receipt_long" -> Icons.AutoMirrored.Rounded.ReceiptLong
        "sell" -> Icons.Rounded.Sell
        "tag" -> Icons.Rounded.Tag
        "school" -> Icons.Rounded.School
        "work" -> Icons.Rounded.Work
        "account_balance" -> Icons.Rounded.AccountBalance
        "trending_up" -> Icons.AutoMirrored.Rounded.TrendingUp
        "wallet" -> Icons.Rounded.AccountBalanceWallet
        "savings" -> Icons.Rounded.Savings
        "pie_chart" -> Icons.Rounded.PieChart
        else -> Icons.Rounded.Category
    }
}

val selectableIconKeys = listOf(
    "shopping_cart", "home", "shopping_bag", "restaurant",
    "local_cafe", "local_bar", "checkroom", "card_giftcard",
    "directions_car", "local_gas_station", "train", "pedal_bike",
    "bolt", "wifi", "phone_android", "subscriptions",
    "shield", "local_hospital", "fitness_center", "spa",
    "pets", "child_care", "school", "menu_book",
    "devices", "sports_esports", "music_note", "flight",
    "build", "work", "payments", "euro",
    "credit_card", "receipt_long", "savings", "account_balance",
    "trending_up", "wallet", "pie_chart", "category"
)

val selectableColorHexes = listOf(
    "#857AF5", "#00A89D", "#34D3C5", "#3B82F6",
    "#10B981", "#F59E0B", "#EC4899", "#EF4444",
    "#F97316", "#6366F1", "#14B8A6", "#0EA5E9"
)

@Composable
fun CategoryIconBadge(
    iconKey: String,
    colorHex: String,
    size: Dp = 40.dp,
    iconSize: Dp = 20.dp
) {
    val tint = parseHexColor(colorHex)
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(tint.copy(alpha = 0.16f)),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = iconForKey(iconKey),
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(iconSize)
        )
    }
}

@Composable
fun FinanceCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    highlighted: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    val ext = LocalFinanceColors.current
    val baseModifier = modifier.fillMaxWidth()
    Card(
        modifier = if (onClick != null) baseModifier.clickable(onClick = onClick) else baseModifier,
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = if (highlighted) {
            BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
        } else {
            BorderStroke(1.dp, ext.cardBorder.copy(alpha = 0.7f))
        },
        elevation = CardDefaults.cardElevation(defaultElevation = if (ext.isDark) 0.dp else 1.dp)
    ) {
        Column(modifier = Modifier.padding(contentPadding), content = content)
    }
}

@Composable
fun SectionHeaderRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onTitleClick: (() -> Unit)? = null,
    expanded: Boolean? = null,
    onToggleExpand: (() -> Unit)? = null,
    toggleTestTag: String? = null,
    onAddClick: (() -> Unit)? = null,
    addContentDescription: String = "Hinzufügen",
    addTestTag: String? = null,
    /** Further small action shown before the add button, e.g. an icon button. */
    extraAction: (@Composable () -> Unit)? = null
) {
    val ext = LocalFinanceColors.current
    val headerClick = onToggleExpand ?: onTitleClick
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .then(
                    if (headerClick != null) {
                        Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(onClick = headerClick)
                            .padding(vertical = 4.dp, horizontal = 2.dp)
                            .then(if (toggleTestTag != null) Modifier.testTag(toggleTestTag) else Modifier)
                    } else {
                        Modifier.padding(vertical = 4.dp)
                    }
                ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f, fill = false)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (expanded != null && onToggleExpand != null) {
                Spacer(Modifier.width(6.dp))
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = if (expanded) "Einklappen" else "Aufklappen",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp)
                )
            } else if (onTitleClick != null) {
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = "Öffnen",
                    tint = ext.accentText,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
        extraAction?.invoke()
        if (onAddClick != null) {
            IconButton(
                onClick = onAddClick,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .then(if (addTestTag != null) Modifier.testTag(addTestTag) else Modifier)
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(34.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = addContentDescription,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ExpandableSectionCard(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    initiallyExpanded: Boolean = false,
    badgeText: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    // Saveable: a list drops the state of a card that is scrolled out of view
    var expanded by rememberSaveable { mutableStateOf(initiallyExpanded) }
    val ext = LocalFinanceColors.current

    FinanceCard(
        modifier = modifier,
        contentPadding = PaddingValues(0.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!badgeText.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Text(
                            text = badgeText,
                            style = MaterialTheme.typography.labelSmall,
                            color = ext.accentText,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                }
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = if (expanded) "Einklappen" else "Aufklappen",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 16.dp)
            ) {
                content()
            }
        }
    }
}

/**
 * Compact Month Selector placed directly above Monatsbudgets (and optionally in Transactions filter).
 * - Arrows step strictly through months that contain data.
 * - Tapping the Month Year text opens the CalendarMonthPickerDialog (3x4 grid, only data months enabled).
 */
@Composable
fun MonthSelectorBar(
    selectedYearMonth: String,
    availableYearMonths: List<String>,
    onStepMonth: (Int) -> Unit,
    onSelectMonth: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var showCalendarDialog by remember { mutableStateOf(false) }
    val idx = availableYearMonths.indexOf(selectedYearMonth)
    val canGoPrev = idx > 0
    val canGoNext = idx in 0 until availableYearMonths.lastIndex
    val ext = LocalFinanceColors.current

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
        border = BorderStroke(1.dp, ext.cardBorder.copy(alpha = 0.6f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(
                onClick = { onStepMonth(-1) },
                enabled = canGoPrev,
                modifier = Modifier.testTag("month_prev_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                    contentDescription = "Vorheriger Monat mit Daten",
                    tint = if (canGoPrev) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                )
            }

            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { showCalendarDialog = true }
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .testTag("month_picker_trigger"),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.CalendarMonth,
                    contentDescription = "Kalenderauswahl öffnen",
                    tint = ext.accentText,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = DateUtils.formatMonthYearGerman(selectedYearMonth),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            IconButton(
                onClick = { onStepMonth(1) },
                enabled = canGoNext,
                modifier = Modifier.testTag("month_next_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = "Nächster Monat mit Daten",
                    tint = if (canGoNext) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                )
            }
        }
    }

    if (showCalendarDialog) {
        CalendarMonthPickerDialog(
            selectedYearMonth = selectedYearMonth,
            availableYearMonths = availableYearMonths,
            onSelect = { ym ->
                onSelectMonth(ym)
                showCalendarDialog = false
            },
            onDismiss = { showCalendarDialog = false }
        )
    }
}

@Composable
fun CalendarMonthPickerDialog(
    selectedYearMonth: String,
    availableYearMonths: List<String>,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val availableSet = remember(availableYearMonths) { availableYearMonths.toSet() }
    val availableYears = remember(availableYearMonths) {
        availableYearMonths.map { DateUtils.yearOf(it) }.distinct().sorted()
    }
    var displayYear by remember { mutableIntStateOf(DateUtils.yearOf(selectedYearMonth)) }
    val ext = LocalFinanceColors.current

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                val canPrevYear = availableYears.any { it < displayYear }
                val canNextYear = availableYears.any { it > displayYear }
                IconButton(
                    onClick = {
                        availableYears.lastOrNull { it < displayYear }?.let { displayYear = it }
                    },
                    enabled = canPrevYear
                ) {
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, contentDescription = "Vorheriges Jahr")
                }
                Text(
                    text = displayYear.toString(),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                IconButton(
                    onClick = {
                        availableYears.firstOrNull { it > displayYear }?.let { displayYear = it }
                    },
                    enabled = canNextYear
                ) {
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = "Nächstes Jahr")
                }
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Nur Monate mit vorhandenen Daten sind wählbar.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(4.dp))
                for (row in 0 until 4) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        for (col in 0 until 3) {
                            val monthNum = row * 3 + col + 1
                            val ymKey = DateUtils.formatYearMonthKey(displayYear, monthNum)
                            val isEnabled = ymKey in availableSet
                            val isSelected = ymKey == selectedYearMonth
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .then(
                                        if (isEnabled) Modifier.clickable { onSelect(ymKey) }
                                        else Modifier
                                    ),
                                shape = RoundedCornerShape(12.dp),
                                color = when {
                                    isSelected -> MaterialTheme.colorScheme.primary
                                    isEnabled -> MaterialTheme.colorScheme.surfaceVariant
                                    else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f)
                                },
                                border = if (isEnabled && !isSelected) BorderStroke(1.dp, ext.cardBorder) else null
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = DateUtils.formatShortMonthGerman(monthNum),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = when {
                                            isSelected -> MaterialTheme.colorScheme.onPrimary
                                            isEnabled -> MaterialTheme.colorScheme.onSurface
                                            else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                                        },
                                        textAlign = TextAlign.Center
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Schließen")
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SegmentedFinanceBar(
    segments: List<BarSegment>,
    onSegmentClick: ((BarSegment) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val total = segments.sumOf { it.amountCents.coerceAtLeast(0L) }
    val trackColor = MaterialTheme.colorScheme.surfaceVariant

    Column(modifier = modifier.fillMaxWidth()) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(14.dp)
                .clip(RoundedCornerShape(7.dp))
        ) {
            drawRoundRect(
                color = trackColor,
                size = size,
                cornerRadius = CornerRadius(size.height / 2f, size.height / 2f)
            )
            if (total > 0L) {
                val gapPx = 3.dp.toPx()
                val usableWidth = (size.width - gapPx * (segments.size - 1).coerceAtLeast(0)).coerceAtLeast(1f)
                var currentX = 0f
                segments.forEachIndexed { idx, seg ->
                    val fraction = seg.amountCents.coerceAtLeast(0L).toFloat() / total.toFloat()
                    val segWidth = (usableWidth * fraction).coerceAtLeast(4.dp.toPx())
                    // The 4 dp minimum for tiny segments can push the last ones past the end – never draw with a
                    // negative width there
                    val drawWidth = segWidth.coerceAtMost(size.width - currentX)
                    if (drawWidth > 0f) {
                        drawRoundRect(
                            color = parseHexColor(seg.colorHex),
                            topLeft = Offset(currentX, 0f),
                            size = Size(drawWidth, size.height),
                            cornerRadius = CornerRadius(size.height / 2f, size.height / 2f)
                        )
                    }
                    currentX += segWidth + if (idx < segments.lastIndex) gapPx else 0f
                }
            }
        }

        if (segments.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                segments.forEach { seg ->
                    val segColor = parseHexColor(seg.colorHex)
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = segColor.copy(alpha = 0.13f),
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .then(
                                if (onSegmentClick != null) Modifier.clickable { onSegmentClick(seg) }
                                else Modifier
                            )
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(segColor)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "${seg.label}: ${CurrencyUtils.formatEuroCompact(seg.amountCents)}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (onSegmentClick != null) {
                                Spacer(Modifier.width(2.dp))
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class DonutSliceSpec(
    val segment: BarSegment,
    val startDeg: Float,
    val sweepDeg: Float
)

/**
 * Interactive donut chart for the monthly distribution of variable expenses (excluding fixed costs).
 * Shows the total variable expenses in the center; tapping a colored slice highlights it and displays
 * that budget's exact amount.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MonthlyDistributionDonutChart(
    segments: List<BarSegment>,
    totalVariableCents: Long,
    onOpenSegmentTransactions: (BarSegment) -> Unit,
    onOpenAllVariableTransactions: () -> Unit,
    modifier: Modifier = Modifier
) {
    val ext = LocalFinanceColors.current
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val total = remember(segments) { segments.sumOf { it.amountCents.coerceAtLeast(0L) } }

    val sliceSpecs = remember(segments, total) {
        if (total <= 0L) {
            emptyList()
        } else {
            var currentAngle = 0f
            segments.mapNotNull { seg ->
                val amount = seg.amountCents.coerceAtLeast(0L)
                if (amount <= 0L) return@mapNotNull null
                val sweep = (amount.toFloat() / total.toFloat()) * 360f
                val spec = DonutSliceSpec(seg, currentAngle, sweep)
                currentAngle += sweep
                spec
            }
        }
    }

    var selectedSegmentId by remember(segments) { mutableStateOf<String?>(null) }
    val selectedSegment = remember(selectedSegmentId, segments) {
        segments.firstOrNull { it.id == selectedSegmentId }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(220.dp)
                .testTag("overview_distribution_donut"),
            contentAlignment = Alignment.Center
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(sliceSpecs, selectedSegmentId) {
                        detectTapGestures { tapOffset ->
                            val centerX = size.width / 2f
                            val centerY = size.height / 2f
                            val dx = tapOffset.x - centerX
                            val dy = tapOffset.y - centerY
                            val dist = hypot(dx, dy)
                            val ringRadius = (minOf(size.width, size.height) / 2f) - 24.dp.toPx()
                            val innerHit = (ringRadius - 26.dp.toPx()).coerceAtLeast(0f)
                            val outerHit = ringRadius + 24.dp.toPx()

                            if (dist in innerHit..outerHit && sliceSpecs.isNotEmpty()) {
                                val angleFromTop = ((Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat() + 90f) + 360f) % 360f
                                val hit = sliceSpecs.firstOrNull { spec ->
                                    angleFromTop >= spec.startDeg && angleFromTop < spec.startDeg + spec.sweepDeg
                                } ?: sliceSpecs.last()
                                selectedSegmentId = if (selectedSegmentId == hit.segment.id) null else hit.segment.id
                            } else if (dist < innerHit) {
                                if (selectedSegmentId != null) {
                                    selectedSegmentId = null
                                } else if (totalVariableCents > 0L) {
                                    onOpenAllVariableTransactions()
                                }
                            }
                        }
                    }
            ) {
                val diameter = minOf(size.width, size.height)
                val baseStrokePx = 28.dp.toPx()
                val selectedStrokePx = 34.dp.toPx()
                val ringRadius = (diameter / 2f) - 24.dp.toPx()
                val topLeft = Offset(center.x - ringRadius, center.y - ringRadius)
                val arcSize = Size(ringRadius * 2f, ringRadius * 2f)

                drawArc(
                    color = trackColor.copy(alpha = 0.55f),
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = baseStrokePx, cap = StrokeCap.Butt)
                )

                val gapDeg = if (sliceSpecs.size > 1) 2f else 0f
                sliceSpecs.forEach { spec ->
                    val isSelected = spec.segment.id == selectedSegmentId
                    val sliceColor = parseHexColor(spec.segment.colorHex)
                    val alpha = if (selectedSegmentId == null || isSelected) 1f else 0.38f
                    val drawSweep = (spec.sweepDeg - gapDeg).coerceAtLeast(1.5f)
                    drawArc(
                        color = sliceColor.copy(alpha = alpha),
                        startAngle = spec.startDeg - 90f + gapDeg / 2f,
                        sweepAngle = drawSweep,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(
                            width = if (isSelected) selectedStrokePx else baseStrokePx,
                            cap = StrokeCap.Butt
                        )
                    )
                }
            }

            // Center text: always shows the sum of variable expenses
            Column(
                modifier = Modifier
                    .widthIn(max = 124.dp)
                    .testTag("overview_variable_expenses"),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "Variable Ausgaben",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = CurrencyUtils.formatEuro(totalVariableCents),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        if (selectedSegment != null) {
            val segColor = parseHexColor(selectedSegment.colorHex)
            val sharePct = if (total > 0L) {
                ((selectedSegment.amountCents.toDouble() / total.toDouble()) * 100.0).roundToInt()
            } else 0
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = segColor.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, segColor.copy(alpha = 0.55f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onOpenSegmentTransactions(selectedSegment) }
                    .testTag("donut_selected_segment_info")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(12.dp)
                            .clip(CircleShape)
                            .background(segColor)
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = selectedSegment.label,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "$sharePct % der variablen Ausgaben · Buchungen anzeigen",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = CurrencyUtils.formatEuro(selectedSegment.amountCents),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = "Buchungen anzeigen",
                        tint = ext.accentText,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        } else {
            Text(
                text = "Tippe auf eine Farbe im Kreis, um den Betrag anzuzeigen.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }

        if (segments.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                segments.forEach { seg ->
                    val segColor = parseHexColor(seg.colorHex)
                    val isSelected = seg.id == selectedSegmentId
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (isSelected) segColor.copy(alpha = 0.22f) else segColor.copy(alpha = 0.10f),
                        border = if (isSelected) BorderStroke(1.dp, segColor) else null,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                selectedSegmentId = if (isSelected) null else seg.id
                            }
                            .testTag("donut_legend_${seg.id}")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(segColor)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = seg.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun IconAndColorPickerSection(
    selectedIconKey: String,
    onIconSelected: (String) -> Unit,
    selectedColorHex: String,
    onColorSelected: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Farbe", style = MaterialTheme.typography.labelLarge)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            selectableColorHexes.forEach { hex ->
                val color = parseHexColor(hex)
                val selected = hex.equals(selectedColorHex, ignoreCase = true)
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(color)
                        .clickable { onColorSelected(hex) },
                    contentAlignment = Alignment.Center
                ) {
                    if (selected) {
                        Box(
                            modifier = Modifier
                                .size(14.dp)
                                .clip(CircleShape)
                                .background(Color.White)
                        )
                    }
                }
            }
        }

        Text("Symbol", style = MaterialTheme.typography.labelLarge)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            selectableIconKeys.forEach { key ->
                val selected = key == selectedIconKey
                val tint = parseHexColor(selectedColorHex)
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (selected) tint.copy(alpha = 0.22f) else MaterialTheme.colorScheme.surfaceVariant,
                    border = if (selected) BorderStroke(1.5.dp, tint) else null,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onIconSelected(key) }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = iconForKey(key),
                            contentDescription = key,
                            tint = if (selected) tint else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }
}
