package com.adbhelper.android.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/// 与 iOS 端 AppTheme 保持一致的视觉语言：薄荷绿 + 蓝色渐变点缀。
/// 支持跟随系统深色模式；玻璃表面降低模糊感，保持清晰通透。
object AppColors {
    /** 由 AppTheme 在组合期跟随系统设置更新。 */
    @Volatile
    var dark: Boolean = false

    // 品牌色（明暗通用）
    val Mint = Color(0xFF34D8BE)
    val Blue = Color(0xFF3AA7F2)
    val Danger = Color(0xFFE5534B)
    val Success = Color(0xFF2FBF71)
    val Orange = Color(0xFFFF9F0A)
    val Purple = Color(0xFF8E7CF7)

    // 画布与玻璃底
    val Ink: Color get() = if (dark) Color(0xFF050B12) else Color(0xFF0B1B2B)
    val Canvas: Color get() = if (dark) Color(0xFF0B111A) else Color(0xFFF3F6FA)
    val Background: Color get() = if (dark) Color(0xFF0D131C) else Color(0xFFF2F2F7)
    val Surface: Color get() = if (dark) Color(0xFF17202C) else Color.White
    /** 玻璃表面 tint：浅色偏白、深色偏深蓝灰 */
    val GlassTint: Color get() = if (dark) Color(0xFF1D2836) else Color.White

    // 文字层级
    val TextPrimary: Color get() = if (dark) Color(0xFFEDF3FA) else Color(0xFF0B1B2B)
    val Muted: Color get() = if (dark) Color(0xFF9BAAB9) else Color(0xFF5E6C7B)
    val Faint: Color get() = if (dark) Color(0xFF66788A) else Color(0xFF98A4B3)
    val Line: Color get() = if (dark) Color(0xFF2A3848) else Color(0xFFE5E5EA)

    // 强调色柔和底
    val MintSoft: Color get() = Mint.copy(alpha = if (dark) 0.18f else 0.14f)
    val BlueSoft: Color get() = Blue.copy(alpha = if (dark) 0.18f else 0.14f)
    val DangerSoft: Color get() = Danger.copy(alpha = if (dark) 0.16f else 0.12f)
    val OrangeSoft: Color get() = Orange.copy(alpha = if (dark) 0.18f else 0.14f)

    // 深色底/浅色底上各自可读的 tint 文字色
    val MintDark: Color get() = if (dark) Color(0xFF5DE8D0) else Color(0xFF119C82)
    val BlueDark: Color get() = if (dark) Color(0xFF6CC4FF) else Color(0xFF1E8FE0)
    val DangerDark: Color get() = if (dark) Color(0xFFFF8078) else Color(0xFFD8433B)
    val SuccessDark: Color get() = if (dark) Color(0xFF5CE0A0) else Color(0xFF1FA65F)

    // 玻璃内嵌控件底色
    val FieldFill: Color get() = if (dark) Color(0xFF131C27).copy(alpha = 0.85f) else Color.White.copy(alpha = 0.78f)
    val TileFill: Color get() = if (dark) Color(0xFF1A2532).copy(alpha = 0.92f) else Color(0xFFF3F7FC).copy(alpha = 0.92f)
}

/** 可读的 tint 文字色（随明暗主题）。 */
fun readableTint(tint: Color): Color = when (tint) {
    AppColors.Mint -> AppColors.MintDark
    AppColors.Blue -> AppColors.BlueDark
    AppColors.Danger -> AppColors.DangerDark
    AppColors.Success -> AppColors.SuccessDark
    else -> tint
}

private fun lightColors() = lightColorScheme(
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
    onBackground = AppColors.TextPrimary,
    surface = AppColors.Surface,
    onSurface = AppColors.TextPrimary,
    onSurfaceVariant = AppColors.Muted,
    outline = AppColors.Line,
)

private fun darkColors() = darkColorScheme(
    primary = AppColors.MintDark,
    onPrimary = Color(0xFF04231E),
    primaryContainer = AppColors.MintSoft,
    onPrimaryContainer = AppColors.MintDark,
    secondary = AppColors.BlueDark,
    secondaryContainer = AppColors.BlueSoft,
    onSecondaryContainer = AppColors.BlueDark,
    error = AppColors.DangerDark,
    errorContainer = AppColors.DangerSoft,
    background = AppColors.Background,
    onBackground = AppColors.TextPrimary,
    surface = AppColors.Surface,
    onSurface = AppColors.TextPrimary,
    onSurfaceVariant = AppColors.Muted,
    outline = AppColors.Line,
)

private val AppTypography = Typography(
    headlineLarge = TextStyle(fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.6).sp),
    headlineSmall = TextStyle(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
    titleMedium = TextStyle(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 21.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontSize = 13.sp, lineHeight = 18.sp),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium),
)

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    AppColors.dark = dark
    MaterialTheme(
        colorScheme = if (dark) darkColors() else lightColors(),
        typography = AppTypography,
        content = content
    )
}

/** iOS accentGradient：mint → blue 斜向。 */
val AccentGradient = Brush.linearGradient(listOf(AppColors.Mint, AppColors.Blue))

/** 玻璃表面的镜面描边：左上高光 → 中段收敛 → 右下反光。 */
fun glassBorderBrush(): Brush = Brush.linearGradient(
    listOf(
        Color.White.copy(alpha = if (AppColors.dark) 0.22f else 0.98f),
        Color.White.copy(alpha = if (AppColors.dark) 0.08f else 0.34f),
        Color.White.copy(alpha = if (AppColors.dark) 0.16f else 0.74f)
    )
)

val CardShape = RoundedCornerShape(22.dp)
val CardShapeSmall = RoundedCornerShape(16.dp)
val ChipShape = RoundedCornerShape(20.dp)
val CapsuleShape = RoundedCornerShape(50)
val CircleShapeCompat: Shape = CircleShape

/** 通用排版。 */
object AppText {
    val LargeTitle get() = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 32.sp,
        lineHeight = 38.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.6).sp,
        color = AppColors.TextPrimary
    )
    val Title3 get() = TextStyle(fontSize = 20.sp, lineHeight = 25.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp, color = AppColors.TextPrimary)
    val Headline get() = TextStyle(fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold, color = AppColors.TextPrimary)
    val Subhead get() = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = AppColors.TextPrimary)
    val Body get() = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, color = AppColors.TextPrimary)
    val Footnote get() = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium, color = AppColors.TextPrimary)
    val Caption get() = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, color = AppColors.Muted)
    val Caption2 get() = TextStyle(fontSize = 11.sp, lineHeight = 15.sp, color = AppColors.Muted)
    val Mono get() = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp, color = AppColors.TextPrimary)
    val MonoSmall get() = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp, color = AppColors.Muted)
}
