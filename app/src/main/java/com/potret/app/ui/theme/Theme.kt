package com.potret.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object PotretColors {
    val Obsidian = Color(0xFF0A0A0B)
    val SurfaceDark = Color(0xFF141417)
    val PillBg = Color(0xB818181C)
    val PillBorder = Color(0x28FFFFFF)
    val LeicaRed = Color(0xFFE20613)
    val WarmWhite = Color(0xFFF5F3EF)
    val MutedText = Color(0xFFA09E99)
    val FocusGold = Color(0xFFF3C65F)
}

private val PotretDarkScheme = darkColorScheme(
    primary = PotretColors.LeicaRed,
    onPrimary = PotretColors.WarmWhite,
    background = PotretColors.Obsidian,
    onBackground = PotretColors.WarmWhite,
    surface = PotretColors.SurfaceDark,
    onSurface = PotretColors.WarmWhite,
    secondary = PotretColors.FocusGold,
    onSecondary = PotretColors.Obsidian
)

@Composable
fun PotretTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = PotretDarkScheme,
        content = content
    )
}
