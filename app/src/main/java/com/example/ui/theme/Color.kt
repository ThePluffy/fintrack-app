package com.example.ui.theme

import androidx.compose.ui.graphics.Color

// Dark Mode Palette (anchored on user's preferred #857AF5 with contrast-checked readability)
val DarkPrimary = Color(0xFF857AF5)            // Primary accent (buttons, active pills, badges)
val DarkPrimaryReadable = Color(0xFFABA2FF)    // High-contrast (>7:1) accent for text/icons on dark cards
val DarkOnPrimary = Color(0xFF0E0B24)
val DarkPrimaryContainer = Color(0xFF282452)
val DarkOnPrimaryContainer = Color(0xFFE4E1FF)

val DarkSecondary = Color(0xFF34D3C5)          // Harmonizing Mint Turquoise for "Free" & Income
val DarkOnSecondary = Color(0xFF042220)
val DarkSecondaryContainer = Color(0xFF103635)
val DarkOnSecondaryContainer = Color(0xFFA7F3EB)

val DarkTertiary = Color(0xFF60A5FA)
val DarkBackground = Color(0xFF0D111A)         // Deep slate canvas
val DarkSurface = Color(0xFF161B28)            // Elevated card surface
val DarkSurfaceVariant = Color(0xFF1F2638)     // Nested chips / inputs
val DarkOutline = Color(0xFF2E3852)
val DarkOnBackground = Color(0xFFF1F4FA)
val DarkOnSurface = Color(0xFFEDF1F8)
val DarkOnSurfaceVariant = Color(0xFFA1ACC5)

// Light Mode Palette (Finanzguru-inspired Fresh Teal & Deep Navy, harmonized with Indigo)
val LightPrimary = Color(0xFF00A89D)           // Fresh Finanzguru Teal
val LightPrimaryReadable = Color(0xFF007D75)
val LightOnPrimary = Color(0xFFFFFFFF)
val LightPrimaryContainer = Color(0xFFD5F5F2)
val LightOnPrimaryContainer = Color(0xFF003733)

val LightSecondary = Color(0xFF102A43)         // Deep Navy
val LightOnSecondary = Color(0xFFFFFFFF)
val LightSecondaryContainer = Color(0xFFDCE6F2)
val LightOnSecondaryContainer = Color(0xFF102A43)

val LightTertiary = Color(0xFF6B5CE7)          // Harmonious Indigo for Fixed Costs / Charts
val LightOnTertiary = Color(0xFFFFFFFF)
val LightTertiaryContainer = Color(0xFFEAE7FF)
val LightOnTertiaryContainer = Color(0xFF231775)

val LightBackground = Color(0xFFF5F7FB)        // Clean ice-white canvas
val LightSurface = Color(0xFFFFFFFF)           // Crisp white cards
val LightSurfaceVariant = Color(0xFFEAEEF5)
val LightOutline = Color(0xFFD5DCE8)
val LightOnBackground = Color(0xFF102A43)
val LightOnSurface = Color(0xFF102A43)
val LightOnSurfaceVariant = Color(0xFF54667A)

// Semantic Finance Status Colors
val SemanticPositiveLight = Color(0xFF059669)
val SemanticPositiveDark = Color(0xFF34D399)
val SemanticWarningLight = Color(0xFFD97706)
val SemanticWarningDark = Color(0xFFFBBF24)
val SemanticNegativeLight = Color(0xFFDC2626)
val SemanticNegativeDark = Color(0xFFFB7185)

val SegmentColors = listOf(
    Color(0xFF857AF5),
    Color(0xFF00A89D),
    Color(0xFF3B82F6),
    Color(0xFFF59E0B),
    Color(0xFFEC4899),
    Color(0xFF10B981),
    Color(0xFFF97316),
    Color(0xFF06B6D4)
)

fun budgetProgressColor(ratio: Float, isDark: Boolean): Color {
    return when {
        ratio >= 0.95f -> if (isDark) SemanticNegativeDark else SemanticNegativeLight
        ratio >= 0.70f -> if (isDark) SemanticWarningDark else SemanticWarningLight
        else -> if (isDark) SemanticPositiveDark else SemanticPositiveLight
    }
}

fun parseHexColor(hex: String, fallback: Color = DarkPrimary): Color {
    return try {
        val cleaned = hex.removePrefix("#")
        val parsed = cleaned.toLong(16)
        if (cleaned.length == 6) Color(0xFF000000L or parsed) else Color(parsed)
    } catch (_: Exception) {
        fallback
    }
}

// Booking types in the booking dialog (filled chip + amount). Light: >= 5:1 against white text and white cards;
// dark: >= 7:1 against BookingOnChipDark and >= 6:1 as text on dark cards.
val BookingExpenseLight = Color(0xFFB91C1C)
val BookingIncomeLight = Color(0xFF15803D)
val BookingTransferLight = Color(0xFF2563EB)
val BookingRefundLight = Color(0xFF0F766E)
val BookingExpenseDark = Color(0xFFFB7185)
val BookingIncomeDark = Color(0xFF4ADE80)
val BookingTransferDark = Color(0xFF60A5FA)
val BookingRefundDark = Color(0xFF2DD4BF)
val BookingOnChipLight = Color(0xFFFFFFFF)
val BookingOnChipDark = Color(0xFF0E0B24)
