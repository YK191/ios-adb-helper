package com.adbhelper.android.ui

import android.graphics.drawable.ColorDrawable
import android.view.ViewGroup
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Divider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import kotlin.math.max

// ---------------------------------------------------------------------------
// 液态玻璃（Liquid Glass）基础
// ---------------------------------------------------------------------------

/**
 * iOS 26 风格液态玻璃表面：
 * 半透明白色渐变底 + 顶部镜面高光 + 底部内阴影 + 高光渐变描边 + 柔和投影。
 * 背景的彩色光斑会透过玻璃隐约可见。
 */
@Composable
fun Modifier.liquidGlass(
    cornerRadius: Dp = 22.dp,
    alpha: Float = 0.72f,
    tint: Color = AppColors.GlassTint,
    borderWidth: Dp = 1.dp,
    shadow: Dp = 10.dp,
    sheen: Boolean = true
): Modifier {
    val shape = RoundedCornerShape(cornerRadius)
    val border = glassBorderBrush()
    return this
        .shadow(
            elevation = shadow,
            shape = shape,
            clip = false,
            ambientColor = Color(0x140B1B2B),
            spotColor = Color(0x220B1B2B)
        )
        .clip(shape)
        .background(
            Brush.verticalGradient(
                colors = listOf(
                    tint.copy(alpha = (alpha + 0.10f).coerceAtMost(0.96f)),
                    tint.copy(alpha = alpha)
                )
            )
        )
        .then(
            if (sheen) Modifier.drawBehind {
                val w = size.width
                val h = size.height
                val radius = CornerRadius(cornerRadius.toPx(), cornerRadius.toPx())
                // 顶部镜面高光（收敛，避免把图标和文字洗白/发糊）
                drawRoundRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color.White.copy(alpha = if (AppColors.dark) 0.08f else 0.24f),
                            Color.Transparent
                        ),
                        center = Offset(w * 0.2f, 0f),
                        radius = max(w, h) * 0.95f
                    ),
                    size = size,
                    cornerRadius = radius
                )
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(Color.Transparent, Color(0xFF0B1B2B).copy(alpha = 0.05f)),
                        startY = h * 0.6f,
                        endY = h
                    ),
                    size = size,
                    cornerRadius = radius
                )
            } else Modifier
        )
        .border(borderWidth, border, shape)
}

/** 全屏柔光画布：跟随系统明暗，径向渐变本身已足够柔和，不再叠加高半径 blur，画面更清晰。 */
@Composable
fun GlassBackground() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    if (AppColors.dark) {
                        listOf(Color(0xFF0A121C), Color(0xFF0D1520), Color(0xFF101622))
                    } else {
                        listOf(Color(0xFFF8FAFD), Color(0xFFF0F5FA), Color(0xFFF5F2FB))
                    }
                )
            )
    ) {
        BlurBlob(
            Modifier.align(Alignment.TopStart).offset(x = (-90).dp, y = (-110).dp).size(320.dp),
            AppColors.Mint.copy(alpha = if (AppColors.dark) 0.16f else 0.28f)
        )
        BlurBlob(
            Modifier.align(Alignment.TopEnd).offset(x = 90.dp, y = (-60).dp).size(280.dp),
            AppColors.Blue.copy(alpha = if (AppColors.dark) 0.14f else 0.22f)
        )
        BlurBlob(
            Modifier.align(Alignment.BottomStart).offset(x = (-100).dp, y = 60.dp).size(300.dp),
            AppColors.Purple.copy(alpha = if (AppColors.dark) 0.10f else 0.14f)
        )
    }
}

@Composable
private fun BlurBlob(modifier: Modifier, color: Color) {
    Box(
        modifier.background(
            Brush.radialGradient(
                listOf(color, color.copy(alpha = color.alpha * 0.35f), Color.Transparent)
            ),
            CircleShape
        )
    )
}

// ---------------------------------------------------------------------------
// 卡片 / 标题 / 状态
// ---------------------------------------------------------------------------

/** iOS AppCard 的玻璃版：圆角 22、内边距 16、半透明玻璃面。 */
@Composable
fun AppCard(
    modifier: Modifier = Modifier,
    padding: Dp = 16.dp,
    spacing: Dp = 12.dp,
    radius: Dp = 22.dp,
    alpha: Float = 0.72f,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .liquidGlass(cornerRadius = radius, alpha = alpha)
            .padding(padding),
        verticalArrangement = Arrangement.spacedBy(spacing),
        content = content
    )
}

/** iOS SectionHeader：30pt 圆角渐变底图标 + 标题 + 副标题。 */
@Composable
fun SectionHeader(
    title: String,
    icon: ImageVector,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    tint: Color = AppColors.Mint
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(
                    Brush.linearGradient(
                        listOf(tint, tint.copy(alpha = 0.72f))
                    )
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(title, fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = AppColors.TextPrimary)
            if (subtitle != null) {
                Text(subtitle, fontSize = 12.sp, lineHeight = 15.sp, color = AppColors.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** iOS StatusPill：圆点 + 文字胶囊。 */
@Composable
fun StatusPill(connected: Boolean, text: String, modifier: Modifier = Modifier) {
    val color = if (connected) AppColors.SuccessDark else AppColors.Muted
    Row(
        modifier = modifier
            .clip(CapsuleShape)
            .background(color.copy(alpha = 0.13f))
            .padding(horizontal = 11.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(if (connected) AppColors.Success else AppColors.Faint)
        )
        Text(
            text,
            fontSize = 12.sp,
            lineHeight = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = color,
            maxLines = 1
        )
    }
}

/** 大标题行（iOS large navigation title），可带右侧操作按钮。 */
@Composable
fun ScreenTitle(
    title: String,
    modifier: Modifier = Modifier,
    trailing: @Composable RowScope.() -> Unit = {}
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            title,
            style = AppText.LargeTitle,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        trailing()
    }
}

// ---------------------------------------------------------------------------
// 按钮
// ---------------------------------------------------------------------------

/** iOS GradientButtonStyle 的胶囊版：mint→blue 渐变、白字、按压缩放。 */
@Composable
fun GradientButton(
    text: String,
    icon: ImageVector? = null,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.96f else 1f, label = "gradientBtnScale")
    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                alpha = if (enabled) 1f else 0.42f
            }
            .shadow(
                elevation = if (enabled) 8.dp else 0.dp,
                shape = CapsuleShape,
                clip = false,
                ambientColor = AppColors.Mint.copy(alpha = 0.45f),
                spotColor = AppColors.Blue.copy(alpha = 0.45f)
            )
            .clip(CapsuleShape)
            .background(AccentGradient)
            .background(
                Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = 0.22f), Color.Transparent, Color(0xFF0B1B2B).copy(alpha = 0.06f))
                )
            )
            .border(0.8.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.6f), Color.Transparent)), CapsuleShape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick
            )
            .padding(horizontal = 18.dp, vertical = 11.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (icon != null) Icon(icon, null, Modifier.size(15.dp), tint = Color.White)
            Text(
                text,
                color = Color.White,
                fontSize = 14.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }
    }
}

/** iOS SoftButtonStyle：tint 12% 胶囊底 + tint 文字。 */
@Composable
fun SoftButton(
    text: String = "",
    icon: ImageVector? = null,
    modifier: Modifier = Modifier,
    tint: Color = AppColors.Mint,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val fg = readableTint(tint)
    val scale by animateFloatAsState(if (pressed) 0.96f else 1f, label = "softBtnScale")
    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                alpha = if (enabled) 1f else 0.42f
            }
            .clip(CapsuleShape)
            .background(tint.copy(alpha = if (pressed) 0.24f else 0.14f))
            .border(0.8.dp, Color.White.copy(alpha = 0.55f), CapsuleShape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick
            )
            .padding(horizontal = if (text.isEmpty()) 10.dp else 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (icon != null) Icon(icon, null, Modifier.size(16.dp), tint = fg)
            if (text.isNotEmpty()) {
                Text(text, color = fg, fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
        }
    }
}

/** 工具栏玻璃圆形按钮（刷新 / 安装 / 帮助 / 上传 / 返回）。 */
@Composable
fun GlassIconButton(
    icon: ImageVector,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = AppColors.TextPrimary,
    enabled: Boolean = true,
    size: Dp = 38.dp,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.92f else 1f, label = "iconBtnScale")
    Box(
        modifier = modifier
            .size(size)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                alpha = if (enabled) 1f else 0.38f
            }
            .liquidGlass(cornerRadius = size / 2, alpha = 0.58f, shadow = 5.dp, borderWidth = 1.dp)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription, Modifier.size(size * 0.48f), tint = tint)
    }
}

// ---------------------------------------------------------------------------
// 输入
// ---------------------------------------------------------------------------

/** iOS 内嵌输入框：圆角 12 浅底 + 图标 + 无边框输入。 */
@Composable
fun InsetField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    iconTint: Color = AppColors.MintDark,
    mono: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Done,
    onDone: (() -> Unit)? = null
) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(AppColors.FieldFill)
            .border(
                1.dp,
                glassBorderBrush(),
                shape
            )
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(17.dp), tint = iconTint)
        Box(Modifier.weight(1f)) {
            val textStyle = if (mono) {
                AppText.Mono.copy(fontSize = 14.sp, lineHeight = 19.sp, color = AppColors.TextPrimary)
            } else {
                AppText.Body.copy(lineHeight = 19.sp)
            }
            if (value.isEmpty()) {
                Text(placeholder, style = textStyle.copy(color = AppColors.Faint, fontWeight = FontWeight.Normal), maxLines = 1)
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = textStyle,
                cursorBrush = SolidColor(AppColors.MintDark),
                keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = imeAction),
                keyboardActions = KeyboardActions(
                    onDone = { onDone?.invoke() },
                    onGo = { onDone?.invoke() },
                    onSend = { onDone?.invoke() }
                ),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

/** 搜索框（iOS .searchable 风格玻璃胶囊）。 */
@Composable
fun SearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(AppColors.FieldFill)
            .border(
                1.dp,
                glassBorderBrush(),
                shape
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(Icons.Default.Search, null, Modifier.size(18.dp), tint = AppColors.Faint)
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) Text(placeholder, fontSize = 14.sp, color = AppColors.Faint)
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = AppText.Body,
                cursorBrush = SolidColor(AppColors.MintDark),
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (value.isNotEmpty()) {
            Icon(
                Icons.Default.Cancel,
                contentDescription = "清除",
                modifier = Modifier
                    .size(18.dp)
                    .clip(CircleShape)
                    .clickable { onValueChange("") },
                tint = AppColors.Faint
            )
        }
    }
}

/** iOS 分段选择器（用户应用 / 系统应用）。 */
@Composable
fun SegmentedPicker(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(11.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(36.dp)
            .clip(shape)
            .background(AppColors.FieldFill)
            .border(1.dp, Color.White.copy(alpha = if (AppColors.dark) 0.12f else 0.85f), shape)
            .padding(2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        options.forEachIndexed { index, label ->
            val selected = index == selectedIndex
            val bg by animateColorAsState(
                targetValue = if (selected) AppColors.Surface else Color.Transparent,
                label = "segBg"
            )
            val fg by animateColorAsState(
                targetValue = if (selected) AppColors.TextPrimary else AppColors.Muted,
                label = "segFg"
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .then(
                        if (selected) Modifier.shadow(
                            2.dp,
                            RoundedCornerShape(9.dp),
                            clip = false,
                            ambientColor = Color(0x260B1B2B),
                            spotColor = Color(0x260B1B2B)
                        ) else Modifier
                    )
                    .clip(RoundedCornerShape(9.dp))
                    .background(bg)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { onSelect(index) },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    label,
                    fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = fg
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 空状态 / 磁贴 / 提示
// ---------------------------------------------------------------------------

/** iOS EmptyStateView。 */
@Composable
fun EmptyStateView(
    icon: ImageVector,
    title: String,
    message: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 34.dp, horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(icon, null, Modifier.size(36.dp), tint = AppColors.Mint.copy(alpha = 0.72f))
        Text(title, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = AppColors.TextPrimary, textAlign = TextAlign.Center)
        Text(message, fontSize = 12.sp, lineHeight = 17.sp, color = AppColors.Muted, textAlign = TextAlign.Center)
    }
}

/** iOS controlTile：圆形 tint 底图标 + 文案，内嵌浅色圆角磁贴。 */
@Composable
fun ControlTile(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    tint: Color = AppColors.Mint,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(14.dp)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.95f else 1f, label = "tileScale")
    Column(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                alpha = if (enabled) 1f else 0.5f
            }
            .clip(shape)
            .background(AppColors.TileFill)
            .border(1.dp, Color.White.copy(alpha = 0.85f), shape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick
            )
            .padding(vertical = 10.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(tint.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, null, Modifier.size(18.dp), tint = tint)
        }
        Text(
            label,
            fontSize = 12.sp,
            lineHeight = 15.sp,
            fontWeight = FontWeight.Medium,
            color = if (tint == AppColors.Mint) AppColors.TextPrimary else tint,
            maxLines = 1
        )
    }
}

/** iOS 设备信息网格磁贴。 */
@Composable
fun InfoTile(
    title: String,
    value: String,
    icon: ImageVector,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = modifier
            .heightIn(min = 62.dp)
            .clip(shape)
            .background(AppColors.TileFill)
            .border(1.dp, Color.White.copy(alpha = 0.82f), shape)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(icon, null, Modifier.size(11.dp), tint = AppColors.Faint)
            Text(title, fontSize = 11.sp, lineHeight = 14.sp, color = AppColors.Muted, maxLines = 1)
        }
        Text(
            value.ifBlank { "—" },
            fontSize = 13.sp,
            lineHeight = 17.sp,
            fontWeight = FontWeight.SemiBold,
            color = AppColors.TextPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** 悬浮玻璃胶囊提示（替代系统 Toast，位置在标签栏上方）。 */
@Composable
fun GlassToast(text: String, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .liquidGlass(cornerRadius = 24.dp, alpha = 0.74f, shadow = 16.dp, borderWidth = 1.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(Icons.Default.Info, null, Modifier.size(17.dp), tint = AppColors.MintDark)
        Text(
            text,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.Medium,
            color = AppColors.TextPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

// ---------------------------------------------------------------------------
// 弹层：操作表 / 玻璃对话框 / 全屏玻璃 Sheet
// ---------------------------------------------------------------------------

data class SheetAction(
    val label: String,
    val icon: ImageVector? = null,
    val destructive: Boolean = false,
    val enabled: Boolean = true,
    val onClick: () -> Unit
)

/** 把 Dialog 窗口调成透明全屏，并自定义遮罩深浅。 */
@Composable
private fun DimWindow(dim: Float = 0.24f) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
            window.setDimAmount(dim)
            window.setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
    }
}

/** iOS confirmationDialog 风格底部操作表。 */
@Composable
fun ActionSheet(
    visible: Boolean,
    title: String? = null,
    message: String? = null,
    actions: List<SheetAction>,
    onDismiss: () -> Unit
) {
    if (!visible) return
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        DimWindow(0.22f)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss
                ),
            contentAlignment = Alignment.BottomCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .navigationBarsPadding()
                    .padding(bottom = 10.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {},
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .liquidGlass(cornerRadius = 26.dp, alpha = 0.78f, shadow = 22.dp)
                        .padding(vertical = 6.dp)
                ) {
                    if (title != null) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                title,
                                fontSize = 13.sp,
                                lineHeight = 18.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = AppColors.TextPrimary,
                                textAlign = TextAlign.Center
                            )
                            if (message != null) {
                                Text(
                                    message,
                                    fontSize = 12.sp,
                                    lineHeight = 17.sp,
                                    color = AppColors.Muted,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.padding(top = 4.dp)
                                )
                            }
                        }
                        Divider(color = AppColors.Ink.copy(alpha = 0.06f))
                    }
                    actions.forEachIndexed { index, action ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = action.enabled) { action.onClick() }
                                .padding(horizontal = 20.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            if (action.icon != null) {
                                Icon(
                                    action.icon,
                                    null,
                                    Modifier.size(18.dp),
                                    tint = if (action.destructive) AppColors.Danger else AppColors.MintDark
                                )
                            }
                            Text(
                                action.label,
                                fontSize = 16.sp,
                                lineHeight = 21.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (action.destructive) AppColors.Danger else AppColors.TextPrimary,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        if (index != actions.lastIndex) {
                            Divider(
                                color = AppColors.Ink.copy(alpha = 0.06f),
                                modifier = Modifier.padding(start = 50.dp)
                            )
                        }
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .liquidGlass(cornerRadius = 24.dp, alpha = 0.78f, shadow = 14.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onDismiss
                        )
                        .padding(vertical = 15.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        "取消",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = AppColors.TextPrimary
                    )
                }
            }
        }
    }
}

/** 玻璃对话框（替代 Material AlertDialog）。 */
@Composable
fun GlassDialog(
    onDismissRequest: () -> Unit,
    title: String? = null,
    content: @Composable ColumnScope.() -> Unit = {},
    buttons: @Composable RowScope.() -> Unit
) {
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        DimWindow(0.28f)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 26.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .liquidGlass(cornerRadius = 28.dp, alpha = 0.88f, shadow = 24.dp)
                    .padding(horizontal = 20.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (title != null) {
                    Text(
                        title,
                        fontSize = 17.sp,
                        lineHeight = 22.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = AppColors.TextPrimary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                content()
                Divider(color = AppColors.Ink.copy(alpha = 0.07f))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    content = buttons
                )
            }
        }
    }
}

/** 对话框文字按钮。 */
@Composable
fun DialogTextButton(
    text: String,
    modifier: Modifier = Modifier,
    destructive: Boolean = false,
    primary: Boolean = true,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val color = when {
        !enabled -> AppColors.Faint
        destructive -> AppColors.Danger
        primary -> AppColors.MintDark
        else -> AppColors.Muted
    }
    Box(
        modifier = modifier
            .clip(CapsuleShape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = color, maxLines = 1)
    }
}

/** iOS sheet 风格的全屏玻璃页（连接说明 / 快捷命令）。 */
@Composable
fun FullScreenSheet(
    title: String,
    onClose: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        DimWindow(0.2f)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        if (AppColors.dark) {
                            listOf(Color(0xFF0A121C), Color(0xFF0D1520), Color(0xFF101622))
                        } else {
                            listOf(Color(0xFFF8FAFD), Color(0xFFF0F5FA), Color(0xFFF5F2FB))
                        }
                    )
                )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        title,
                        style = AppText.Title3,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    SoftButton(text = "完成", onClick = onClose)
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp)
                        .padding(top = 8.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    content = content
                )
            }
        }
    }
}

/** 简化 clickable 调用。 */
inline fun Modifier.androidClickable(noinline onClick: () -> Unit): Modifier =
    this.clickable(onClick = onClick, role = Role.Button)
