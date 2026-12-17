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

/// 与 iOS 端 AppTheme 完全一致的视觉语言：
/// 薄荷绿 + 蓝色渐变点缀、浅色分组画布、白色圆角卡片。
object AppColors {
    val Mint = Color(0xFF34D8BE)
    val Blue = Color(0xFF3AA7F2)
    val Ink = Color(0xFF0B1B2B)
    val Danger = Color(0xFFE5534B)
    val Success = Color(0xFF2FBF71)

    // iOS systemGroupedBackground / secondarySystemGroupedBackground（浅色）
    val Background = Color(0xFFF2F2F7)
    val Surface = Color.White

    // iOS label 的辅助色
    val Muted = Color(0xFF6C6C70)
    val Faint = Color(0xFFAEAEB2)
    val Line = Color(0xFFE5E5EA)

    // 强调色的柔和底（iOS 里 tint.opacity(0.12)）
    val MintSoft = Color(0xFF34D8BE).copy(alpha = 0.12f)
    val BlueSoft = Color(0xFF3AA7F2).copy(alpha = 0.12f)
    val DangerSoft = Color(0xFFE5534B).copy(alpha = 0.10f)

    // 深色薄荷（浅色底上可读的 tint 文字色）
    val MintDark = Color(0xFF149B82)
}

private val LightColors = lightColorScheme(
    primary = AppColors.MintDark,
    onPrimary = Color.White,
    primaryContainer = AppColors.MintSoft,
    onPrimaryContainer = AppColors.MintDark,
    secondary = AppColors.Blue,
    secondaryContainer = AppColors.BlueSoft,
    onSecondaryContainer = AppColors.Blue,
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

/// iOS accentGradient：mint → blue 斜向
val AccentGradient = Brush.linearGradient(listOf(AppColors.Mint, AppColors.Blue))

/// iOS canvasGradient：顶部薄荷 13% → 蓝 10% → 透明，铺在分组画布上
val CanvasGradient = Brush.verticalGradient(
    listOf(
        Color(0xFF34D8BE).copy(alpha = 0.13f),
        Color(0xFF3AA7F2).copy(alpha = 0.10f),
        Color.Transparent
    )
)

val CardShape = RoundedCornerShape(16.dp)
val ChipShape = RoundedCornerShape(20.dp)
