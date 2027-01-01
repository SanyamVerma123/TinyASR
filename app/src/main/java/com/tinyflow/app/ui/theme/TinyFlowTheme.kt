package com.tinyflow.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object ObsidianColors {
    val Background = Color(0xFF0A0D12)
    val Surface = Color(0xFF10151D)
    val SurfaceElevated = Color(0xFF161D28)
    val SurfaceHighest = Color(0xFF1E2634)
    val Border = Color(0xFF232E40)
    val BorderGlow = Color(0xFF28425B)

    val Cyan = Color(0xFF22D3EE)
    val CyanDim = Color(0xFF0E7490)
    val Indigo = Color(0xFF818CF8)
    val Violet = Color(0xFFA78BFA)
    val Emerald = Color(0xFF34D399)
    val Amber = Color(0xFFFBBF24)
    val Rose = Color(0xFFFB7185)

    val TextPrimary = Color(0xFFF1F5F9)
    val TextSecondary = Color(0xFF94A3B8)
    val TextMuted = Color(0xFF64748B)
}

private val ObsidianScheme = darkColorScheme(
    primary = ObsidianColors.Cyan,
    onPrimary = Color(0xFF041016),
    primaryContainer = Color(0xFF0D2834),
    onPrimaryContainer = ObsidianColors.Cyan,
    secondary = ObsidianColors.Indigo,
    onSecondary = Color(0xFF0B0E1A),
    secondaryContainer = Color(0xFF1B2040),
    onSecondaryContainer = ObsidianColors.Indigo,
    tertiary = ObsidianColors.Violet,
    background = ObsidianColors.Background,
    onBackground = ObsidianColors.TextPrimary,
    surface = ObsidianColors.Surface,
    onSurface = ObsidianColors.TextPrimary,
    surfaceVariant = ObsidianColors.SurfaceElevated,
    onSurfaceVariant = ObsidianColors.TextSecondary,
    outline = ObsidianColors.Border,
    error = ObsidianColors.Rose,
)

private val TinyFlowTypography = Typography(
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 23.sp,
        letterSpacing = (-0.4).sp,
        color = ObsidianColors.TextPrimary,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        letterSpacing = (-0.1).sp,
        color = ObsidianColors.TextPrimary,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        color = ObsidianColors.TextPrimary,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        color = ObsidianColors.TextSecondary,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
        letterSpacing = 0.2.sp,
        color = ObsidianColors.TextSecondary,
    ),
)

@Composable
fun TinyFlowTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = ObsidianScheme,
        typography = TinyFlowTypography,
        content = content,
    )
}
