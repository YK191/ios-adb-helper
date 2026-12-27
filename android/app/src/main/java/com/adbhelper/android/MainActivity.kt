package com.adbhelper.android

import android.app.Activity
import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.adbhelper.android.model.MainViewModel
import com.adbhelper.android.ui.*
import kotlinx.coroutines.delay
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 边到边：内容铺满到状态栏与导航栏下方，背景柔光画布延伸到屏幕边缘
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        window.statusBarColor = AndroidColor.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = AndroidColor.TRANSPARENT
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !AppColors.dark
            isAppearanceLightNavigationBars = !AppColors.dark
        }

        // 崩溃捕获：任何未捕获异常写入文件，下次启动弹窗展示，便于反馈问题
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            try {
                File(cacheDir, "crash-latest.txt").writeText(
                    "Thread: ${thread.name}\n${android.util.Log.getStackTraceString(e)}"
                )
            } catch (_: Exception) {}
            previousHandler?.uncaughtException(thread, e)
        }
        val vm = MainViewModel()
        vm.init(applicationContext)
        setContent {
            AppTheme {
                MainApp(vm)
            }
        }
    }
}

private data class TabSpec(val label: String, val icon: ImageVector)

@Composable
private fun MainApp(vm: MainViewModel) {
    val dark = isSystemInDarkTheme()
    val view = LocalView.current
    LaunchedEffect(dark) {
        val controller = WindowCompat.getInsetsController((view.context as Activity).window, view)
        controller.isAppearanceLightStatusBars = !dark
        controller.isAppearanceLightNavigationBars = !dark
    }
    var tab by rememberSaveable { mutableStateOf(0) }
    val tabs = remember {
        listOf(
            TabSpec("设备", Icons.Default.Link),
            TabSpec("终端", Icons.Default.Terminal),
            TabSpec("应用", Icons.Default.GridView),
            TabSpec("文件", Icons.Default.Folder),
            TabSpec("设置", Icons.Default.Settings)
        )
    }

    Box(Modifier.fillMaxSize()) {
        GlassBackground()

        // 各页自带大标题、状态栏内边距与底部留白
        Box(Modifier.fillMaxSize()) {
            when (tab) {
                0 -> ConnectionScreen(vm)
                1 -> ShellScreen(vm)
                2 -> AppsScreen(vm)
                3 -> FilesScreen(vm)
                4 -> SettingsScreen(vm)
            }
        }

        // 悬浮液态玻璃标签栏（iOS 26 TabView 风格）
        FloatingTabBar(
            tabs = tabs,
            selected = tab,
            onSelect = { tab = it },
            modifier = Modifier.align(Alignment.BottomCenter)
        )

        // 玻璃胶囊提示，替代系统 Toast
        val toast by vm.toast.collectAsState()
        var shownToast by remember { mutableStateOf("") }
        LaunchedEffect(toast) {
            if (toast.isNotBlank()) {
                shownToast = toast
                delay(2600)
                vm.clearToast()
            }
        }
        AnimatedVisibility(
            visible = toast.isNotBlank(),
            enter = fadeIn(tween(180)) + slideInVertically(tween(220)) { it / 2 },
            exit = fadeOut(tween(160)) + slideOutVertically(tween(180)) { it / 2 },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(start = 24.dp, end = 24.dp, bottom = 100.dp)
        ) {
            GlassToast(shownToast)
        }
    }

    // 上次崩溃信息弹窗（便于用户截图反馈）
    val context = LocalContext.current
    val crashText = remember {
        val f = File(context.cacheDir, "crash-latest.txt")
        if (f.exists() && f.length() > 0) f.readText() else null
    }
    crashText?.let { text ->
        GlassDialog(
            onDismissRequest = { File(context.cacheDir, "crash-latest.txt").delete() },
            title = "上次运行崩溃了",
            content = {
                Text("把下面的报错发给开发者即可修复：", fontSize = 12.sp, color = AppColors.Muted)
                Text(
                    text.take(1200),
                    fontSize = 10.sp,
                    lineHeight = 14.sp,
                    color = AppColors.Danger,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 220.dp)
                        .verticalScroll(rememberScrollState())
                )
            },
            buttons = {
                DialogTextButton("忽略", Modifier.weight(1f), primary = false) {
                    File(context.cacheDir, "crash-latest.txt").delete()
                }
                DialogTextButton("复制", Modifier.weight(1f)) {
                    val cb = context.getSystemService(android.content.ClipboardManager::class.java)
                    cb.setPrimaryClip(android.content.ClipData.newPlainText("crash", text))
                    android.widget.Toast.makeText(context, "已复制崩溃信息", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        )
    }
}

@Composable
private fun FloatingTabBar(
    tabs: List<TabSpec>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .height(66.dp)
            .liquidGlass(cornerRadius = 33.dp, alpha = 0.5f, shadow = 18.dp, borderWidth = 1.2.dp)
            .padding(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        tabs.forEachIndexed { index, item ->
            val active = index == selected
            val fg by animateColorAsState(
                targetValue = if (active) AppColors.MintDark else Color(0xFF7A8898),
                label = "tabFg"
            )
            val pillAlpha by animateFloatAsState(
                targetValue = if (active) 1f else 0f,
                label = "tabPill"
            )
            val interaction = remember { MutableInteractionSource() }
            val pressed by interaction.collectIsPressedAsState()
            val scale by animateFloatAsState(if (pressed) 0.94f else 1f, label = "tabScale")
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                    }
                    .clip(RoundedCornerShape(27.dp))
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                AppColors.Mint.copy(alpha = 0.24f * pillAlpha),
                                AppColors.Blue.copy(alpha = 0.14f * pillAlpha)
                            )
                        )
                    )
                    .then(
                        if (active) Modifier.border(
                            1.dp,
                            Brush.verticalGradient(
                                listOf(
                                    Color.White.copy(alpha = 0.95f),
                                    AppColors.Mint.copy(alpha = 0.38f),
                                    Color.White.copy(alpha = 0.55f)
                                )
                            ),
                            RoundedCornerShape(27.dp)
                        ) else Modifier
                    )
                    .clickable(
                        interactionSource = interaction,
                        indication = null,
                        role = Role.Tab
                    ) { onSelect(index) },
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Icon(item.icon, item.label, Modifier.size(21.dp), tint = fg)
                    Text(
                        item.label,
                        fontSize = 10.sp,
                        lineHeight = 12.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        color = fg,
                        maxLines = 1,
                        overflow = TextOverflow.Clip
                    )
                }
            }
        }
    }
}
