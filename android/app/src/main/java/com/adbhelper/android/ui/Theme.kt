package com.adbhelper.android.ui

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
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

/// 与 iOS 端 AppTheme 保持一致的视觉语言：
/// 薄荷绿 + 蓝色渐变点缀、浅色分组画布、白色圆角卡片。
/// 在 Android 上叠加 iOS 26 风格「液态玻璃」：半透明玻璃面、镜面高光描边、柔光背景。
object AppColors {
    val Mint = Color(0xFF34D8BE)
    val Blue = Color(0xFF3AA7F2)
    val Ink = Color(0xFF0B1B2B)
    val Danger = Color(0xFFE5534B)
    val Success = Color(0xFF2FBF71)
    val Orange = Color(0xFFFF9F0A)
    val Purple = Color(0xFF8E7CF7)

    // 画布与表面
    val Canvas = Color(0xFFF3F6FA)
    val Background = Color(0xFFF2F2F7)
    val Surface = Color.White

    // 文字层级（浅色玻璃上保证可读性）
    val TextPrimary = Color(0xFF0B1B2B)
    val Muted = Color(0xFF5E6C7B)
    val Faint = Color(0xFF98A4B3)
    val Line = Color(0xFFE5E5EA)

    // 强调色柔和底（iOS 里 tint.opacity(0.12)）
    val MintSoft = Color(0xFF34D8BE).copy(alpha = 0.14f)
    val BlueSoft = Color(0xFF3AA7F2).copy(alpha = 0.14f)
    val DangerSoft = Color(0xFFE5534B).copy(alpha = 0.12f)
    val OrangeSoft = Color(0xFFFF9F0A).copy(alpha = 0.14f)

    // 浅色底上可读的 tint 文字色
    val MintDark = Color(0xFF119C82)
    val BlueDark = Color(0xFF1E8FE0)
    val DangerDark = Color(0xFFD8433B)
    val SuccessDark = Color(0xFF1FA65F)

    // 玻璃内嵌控件底色
    val FieldFill = Color(0xFFFFFFFF).copy(alpha = 0.62f)
    val TileFill = Color(0xFFF3F7FC).copy(alpha = 0.86f)
}

/** 可读的 tint 文字色（浅色玻璃上）。 */
fun readableTint(tint: Color): Color = when (tint) {
    AppColors.Mint -> AppColors.MintDark
    AppColors.Blue -> AppColors.BlueDark
    AppColors.Danger -> AppColors.DangerDark
    AppColors.Success -> AppColors.SuccessDark
    else -> tint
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
    MaterialTheme(colorScheme = LightColors, typography = AppTypography, content = content)
}

/** iOS accentGradient：mint → blue 斜向。 */
val AccentGradient = Brush.linearGradient(listOf(AppColors.Mint, AppColors.Blue))

/** iOS canvasGradient：顶部薄荷 → 蓝 → 透明，铺在分组画布上。 */
val CanvasGradient = Brush.verticalGradient(
    listOf(
        Color(0xFF34D8BE).copy(alpha = 0.14f),
        Color(0xFF3AA7F2).copy(alpha = 0.10f),
        Color.Transparent
    )
)

/** 玻璃表面的镜面描边：左上高光 → 中段收敛 → 右下反光。 */
val GlassBorderBrush = Brush.linearGradient(
    listOf(
        Color.White.copy(alpha = 0.98f),
        Color.White.copy(alpha = 0.34f),
        Color.White.copy(alpha = 0.74f)
    )
)

val CardShape = RoundedCornerShape(22.dp)
val CardShapeSmall = RoundedCornerShape(16.dp)
val ChipShape = RoundedCornerShape(20.dp)
val CapsuleShape = RoundedCornerShape(50)
val CircleShapeCompat: Shape = CircleShape

/** 通用排版。 */
object AppText {
    val LargeTitle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 32.sp,
        lineHeight = 38.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.6).sp,
        color = AppColors.TextPrimary
    )
    val Title3 = TextStyle(fontSize = 20.sp, lineHeight = 25.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp, color = AppColors.TextPrimary)
    val Headline = TextStyle(fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold, color = AppColors.TextPrimary)
    val Subhead = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = AppColors.TextPrimary)
    val Body = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, color = AppColors.TextPrimary)
    val Footnote = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium, color = AppColors.TextPrimary)
    val Caption = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, color = AppColors.Muted)
    val Caption2 = TextStyle(fontSize = 11.sp, lineHeight = 15.sp, color = AppColors.Muted)
    val Mono = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp, color = AppColors.TextPrimary)
    val MonoSmall = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp, color = AppColors.Muted)
}
