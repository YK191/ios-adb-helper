package com.adbhelper.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

object AppColors {
    val Mint = Color(0xFF007F68)
    val MintDark = Color(0xFF006953)
    val MintSoft = Color(0xFFE8F5F0)
    val Blue = Color(0xFF2C7BB6)
    val BlueSoft = Color(0xFFE8F2FA)
    val Danger = Color(0xFFB83A35)
    val DangerSoft = Color(0xFFFFF0EE)
    val Background = Color(0xFFF5F7F8)
    val Surface = Color.White
    val Ink = Color(0xFF172C32)
    val Muted = Color(0xFF52666C)
    val Faint = Color(0xFF718187)
    val Line = Color(0xFFE3E9EB)
}

private val LightColors = lightColorScheme(
    primary = AppColors.Mint,
    onPrimary = Color.White,
    primaryContainer = AppColors.MintSoft,
    onPrimaryContainer = AppColors.MintDark,
    secondary = AppColors.Blue,
    secondaryContainer = AppColors.BlueSoft,
    error = AppColors.Danger,
    errorContainer = AppColors.DangerSoft,
    background = AppColors.Background,
    onBackground = AppColors.Ink,
    surface = AppColors.Surface,
    onSurface = AppColors.Ink,
    onSurfaceVariant = AppColors.Muted,
    outline = AppColors.Line,
)

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = LightColors, content = content)
}

val MintGradient = Brush.horizontalGradient(listOf(AppColors.Mint, AppColors.MintDark))
val CardShape = RoundedCornerShape(16.dp)
