package com.apexai.formulamanager.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.apexai.simcore.model.TyreCompound

object ApexColors {
    val Background = Color(0xFF0B0E14)
    val Surface = Color(0xFF121722)
    val SurfaceElevated = Color(0xFF19202F)
    val SurfaceOverlay = Color(0xD90E131D)
    val Border = Color(0xFF283247)

    val Cyan = Color(0xFF00E5FF)
    val Amber = Color(0xFFFFB300)
    val Crimson = Color(0xFFFF3B5C)
    val NeonGreen = Color(0xFF00E676)
    val RainBlue = Color(0xFF29B6F6)
    val Purple = Color(0xFFBA68C8)

    val TextPrimary = Color(0xFFECF1FA)
    val TextSecondary = Color(0xFF97A4BC)
    val TextMuted = Color(0xFF63708A)

    fun tyreColor(compound: TyreCompound): Color = when (compound) {
        TyreCompound.SOFT -> Color(0xFFFF3B5C)
        TyreCompound.MEDIUM -> Color(0xFFFFD54F)
        TyreCompound.HARD -> Color(0xFFE8EDF5)
        TyreCompound.INTER -> Color(0xFF00E676)
        TyreCompound.WET -> Color(0xFF29B6F6)
    }

    fun parseHex(hex: String, fallback: Color = Cyan): Color {
        return runCatching {
            Color(android.graphics.Color.parseColor(hex.trim()))
        }.getOrElse { fallback }
    }
}

private val ApexDarkScheme = darkColorScheme(
    primary = ApexColors.Cyan,
    onPrimary = Color(0xFF041016),
    secondary = ApexColors.Amber,
    onSecondary = Color(0xFF1A1200),
    tertiary = ApexColors.NeonGreen,
    error = ApexColors.Crimson,
    background = ApexColors.Background,
    onBackground = ApexColors.TextPrimary,
    surface = ApexColors.Surface,
    onSurface = ApexColors.TextPrimary,
    surfaceVariant = ApexColors.SurfaceElevated,
    onSurfaceVariant = ApexColors.TextSecondary,
    outline = ApexColors.Border
)

@Composable
fun ApexTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = ApexDarkScheme,
        content = content
    )
}
