package com.crushword.ui.settings

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crushword.data.Preferences
import com.crushword.data.WidgetClickAction
import com.crushword.data.WidgetTheme
import com.crushword.widget.CrushWordWidgetReceiver
import com.crushword.widget.browse.StackBrowseProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** 小组件外观设置：按组件类型（score=打分 / browse=速览）独立保存，从小组件列表各实例卡进入。 */
class WidgetAppearanceActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val type = intent?.getStringExtra(EXTRA_TYPE) ?: TYPE_SCORE
        val title = if (type == TYPE_BROWSE) "速览组件外观" else "打分组件外观"
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                AppearanceScreen(type = type, title = title, onDone = { finish() })
            }
        }
    }

    companion object {
        const val EXTRA_TYPE = "widget_type"
        const val TYPE_SCORE = "score"
        const val TYPE_BROWSE = "browse"

        /** 从小组件列表实例卡进入外观设置。 */
        fun start(context: android.content.Context, type: String) {
            context.startActivity(
                android.content.Intent(context, WidgetAppearanceActivity::class.java)
                    .putExtra(EXTRA_TYPE, type),
            )
        }
    }
}

private data class ThemeField(
    val key: String,
    val label: String,
    val get: (WidgetTheme) -> Int,
    val set: (WidgetTheme, Int) -> WidgetTheme,
)

private val FIELDS = listOf(
    ThemeField("background", "背景", { it.background }) { t, v -> t.copy(background = v) },
    ThemeField("word", "单词", { it.word }) { t, v -> t.copy(word = v) },
    ThemeField("phonetic", "音标 / 次要文字", { it.phonetic }) { t, v -> t.copy(phonetic = v) },
    ThemeField("definition", "释义", { it.definition }) { t, v -> t.copy(definition = v) },
    ThemeField("meta", "熟悉度 / 状态", { it.meta }) { t, v -> t.copy(meta = v) },
    ThemeField("miniButton", "复制 / 发音按钮", { it.miniButton }) { t, v -> t.copy(miniButton = v) },
    ThemeField("miniButtonText", "小按钮文字", { it.miniButtonText }) { t, v -> t.copy(miniButtonText = v) },
    ThemeField("btnDown", "陌生按钮", { it.btnDown }) { t, v -> t.copy(btnDown = v) },
    ThemeField("btnLeft", "生疏按钮", { it.btnLeft }) { t, v -> t.copy(btnLeft = v) },
    ThemeField("btnRight", "熟悉按钮", { it.btnRight }) { t, v -> t.copy(btnRight = v) },
    ThemeField("btnUp", "掌握按钮", { it.btnUp }) { t, v -> t.copy(btnUp = v) },
    ThemeField("actionButtonText", "打分按钮文字", { it.actionButtonText }) { t, v -> t.copy(actionButtonText = v) },
)

private val COLORS: List<Int> = listOf(
    0xFFFFFFFF.toInt(), 0xFF1E2433.toInt(), 0xFF9AA4B8.toInt(), 0xFFE6E9F0.toInt(),
    0xFF5B6DF5.toInt(), 0xFFB91C1C.toInt(), 0xFFB45309.toInt(), 0xFF15803D.toInt(),
    0xFF4338CA.toInt(), 0xFF0EA5E9.toInt(), 0xFFEC4899.toInt(), 0xFF14B8A6.toInt(),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppearanceScreen(type: String, title: String, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var theme by remember { mutableStateOf(WidgetTheme()) }
    var clickAction by remember { mutableStateOf(WidgetClickAction.STUDY) }
    var selectedKey by remember { mutableStateOf("background") }
    var alpha by remember { mutableIntStateOf(255) }
    var showWheel by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val prefs = Preferences.get(ctx)
        theme = prefs.widgetThemeFor(type).first()
        clickAction = prefs.cardClickAction.first()
        alpha = (theme.background ushr 24) and 0xFF
    }

    fun selectField(key: String) {
        selectedKey = key
        val field = FIELDS.first { it.key == key }
        alpha = (field.get(theme) ushr 24) and 0xFF
    }

    fun applyColor(rgb: Int) {
        val field = FIELDS.first { it.key == selectedKey }
        val argb = (alpha shl 24) or (rgb and 0x00FFFFFF)
        theme = field.set(theme, argb)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                actions = {
                    TextButton(onClick = {
                        scope.launch {
                            val prefs = Preferences.get(ctx)
                            prefs.setWidgetThemeFor(type, theme)
                            prefs.setCardClickAction(clickAction)
                            if (type == WidgetAppearanceActivity.TYPE_BROWSE) {
                                StackBrowseProvider.refreshAll(ctx)
                            } else {
                                CrushWordWidgetReceiver.refreshAll(ctx)
                            }
                            onDone()
                        }
                    }) { Text("保存") }
                },
            )
        },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).padding(16.dp).verticalScroll(rememberScrollState()),
        ) {
            // 整体透明度：最常用、最显眼，放在最顶部一键调整
            // 语义：透明度 0% = 完全不透明，100% = 完全透明（内部存 alpha = 255 - 透明度*255）
            Text("整体透明度", style = MaterialTheme.typography.titleMedium)
            Text(
                "0% 不透明 → 100% 完全透明；拖动后整个小组件（含文字按钮）统一变化，保存后立即生效",
                style = MaterialTheme.typography.bodySmall, color = Color.Gray,
            )
            val transparency = ((255 - theme.opacity) * 100 / 255).coerceIn(0, 100)
            Slider(
                value = transparency.toFloat(),
                onValueChange = { v ->
                    val t = v.toInt().coerceIn(0, 100)
                    theme = theme.copy(opacity = 255 - (t * 255 / 100))
                },
                valueRange = 0f..100f,
            )
            Text(
                "当前 $transparency%",
                style = MaterialTheme.typography.bodySmall, color = Color(0xFF8FB0FF),
            )
            Spacer(Modifier.height(12.dp))

            Text("预览", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Preview(theme, theme.opacity / 255f)
            Spacer(Modifier.height(20.dp))

            Text("选择要编辑的元素", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            FIELDS.chunked(2).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { field ->
                        val color = Color(field.get(theme))
                        Row(
                            Modifier
                                .weight(1f)
                                .clickable { selectField(field.key) }
                                .background(Color(0xFF2A2F3B), RoundedCornerShape(10.dp))
                                .padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier.size(22.dp).background(color, RoundedCornerShape(6.dp))
                                    .border(1.dp, Color(0xFF9AA4B8), RoundedCornerShape(6.dp)),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(field.label, fontSize = 12.sp, color = Color.White)
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
            }

            Spacer(Modifier.height(16.dp))
            Text("颜色 · ${FIELDS.first { it.key == selectedKey }.label}", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            LazyVerticalGrid(
                columns = GridCells.Fixed(6),
                modifier = Modifier.height(120.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(COLORS.size + 1) { pos ->
                    if (pos < COLORS.size) {
                        val c = COLORS[pos]
                        Box(
                            Modifier.size(38.dp).background(Color(c), RoundedCornerShape(8.dp))
                                .border(1.dp, Color(0xFF9AA4B8), RoundedCornerShape(8.dp))
                                .clickable { applyColor(c) },
                        )
                    } else {
                        // 最后一格：点击弹出色轮，确认后把颜色赋给当前元素
                        Box(
                            Modifier.size(38.dp).background(Color(0xFF2A2F3B), RoundedCornerShape(8.dp))
                                .border(1.dp, Color(0xFF8FB0FF), RoundedCornerShape(8.dp))
                                .clickable { showWheel = true },
                            contentAlignment = Alignment.Center,
                        ) { Text("🎨", fontSize = 18.sp) }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Text("透明度：${alpha * 100 / 255}%")
            Slider(
                value = alpha.toFloat(),
                onValueChange = { v ->
                    alpha = v.toInt().coerceIn(0, 255)
                    applyColor(FIELDS.first { it.key == selectedKey }.get(theme) and 0x00FFFFFF)
                },
                valueRange = 0f..255f,
            )

            Spacer(Modifier.height(20.dp))
            Text("点击卡片动作", style = MaterialTheme.typography.titleMedium)
            WidgetClickAction.entries.forEach { action ->
                Row(
                    Modifier.fillMaxWidth().clickable { clickAction = action }.padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(clickAction == action, onClick = { clickAction = action })
                    Spacer(Modifier.width(8.dp))
                    Text(action.label)
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    // 色轮选色弹窗：确认后把颜色（带当前元素已有的 alpha）赋给当前元素
    if (showWheel) {
        ColorWheelDialog(
            initial = FIELDS.first { it.key == selectedKey }.get(theme),
            onConfirm = { rgb -> applyColor(rgb); showWheel = false },
            onDismiss = { showWheel = false },
        )
    }
}

/**
 * 自绘 HSV 色轮：外环选色相（hue），内盘选饱和度（saturation），底部滑条选明度（brightness）。
 * 返回不带 alpha 的 RGB（透明度由整体/元素各自的透明度控制）。
 */
@Composable
private fun ColorWheelDialog(initial: Int, onConfirm: (Int) -> Unit, onDismiss: () -> Unit) {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(initial, hsv)
    var hue by remember { mutableFloatStateOf(hsv[0]) }
    var sat by remember { mutableFloatStateOf(hsv[1]) }
    var bright by remember { mutableFloatStateOf(hsv[2]) }

    val pure = androidx.compose.ui.graphics.Color.hsv(hue, 1f, 1f)
    val current = androidx.compose.ui.graphics.Color.hsv(hue, sat, bright)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("自定义颜色") },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                val ringW = 20.dp
                val diameter = 220.dp
                Canvas(
                    Modifier
                        .size(diameter)
                        // 拖动 / 点按：外环改色相，内盘改饱和度
                        .pointerInput(Unit) {
                            detectDragGestures { change, _ ->
                                val rel = change.position - Offset(size.width / 2f, size.height / 2f)
                                handleWheelTouch(rel, kotlin.math.min(size.width, size.height).toFloat(), 20.dp.toPx()) { h, s ->
                                    if (h != null) hue = h
                                    if (s != null) sat = s
                                }
                                change.consume()
                            }
                        }
                        .pointerInput(Unit) {
                            detectTapGestures { pos ->
                                val rel = pos - Offset(size.width / 2f, size.height / 2f)
                                handleWheelTouch(rel, kotlin.math.min(size.width, size.height).toFloat(), 20.dp.toPx()) { h, s ->
                                    if (h != null) hue = h
                                    if (s != null) sat = s
                                }
                            }
                        },
                ) {
                    val outer = size.minDimension / 2f
                    val inner = outer - ringW.toPx()
                    val c = center
                    // 外环：色相
                    val hueStops = (0..12).map {
                        androidx.compose.ui.graphics.Color.hsv(it * 30f, 1f, 1f)
                    }
                    drawCircle(
                        brush = Brush.sweepGradient(hueStops),
                        radius = outer,
                        style = Stroke(width = ringW.toPx()),
                    )
                    // 内盘：饱和度（中心白 → 边缘纯色相）
                    drawCircle(
                        brush = Brush.radialGradient(listOf(Color.White, pure), center = c, radius = inner),
                        radius = inner,
                    )
                    // 当前选中点标记
                    val markerColor = if (bright > 0.5f) Color.Black else Color.White
                    val hueRad = Math.toRadians(hue.toDouble())
                    val ringR = (inner + outer) / 2f
                    drawCircle(
                        color = markerColor, radius = 6.dp.toPx(),
                        center = c + Offset(
                            (ringR * kotlin.math.cos(hueRad)).toFloat(),
                            (ringR * kotlin.math.sin(hueRad)).toFloat(),
                        ),
                        style = Stroke(width = 2.dp.toPx()),
                    )
                    drawCircle(
                        color = markerColor, radius = 6.dp.toPx(),
                        center = c + Offset(
                            (inner * sat * kotlin.math.cos(hueRad)).toFloat(),
                            (inner * sat * kotlin.math.sin(hueRad)).toFloat(),
                        ),
                        style = Stroke(width = 2.dp.toPx()),
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text("明度", style = MaterialTheme.typography.bodySmall)
                Slider(
                    value = bright,
                    onValueChange = { bright = it.coerceIn(0f, 1f) },
                    valueRange = 0f..1f,
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(26.dp).background(current, RoundedCornerShape(6.dp))
                            .border(1.dp, Color(0xFF9AA4B8), RoundedCornerShape(6.dp)),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "#%06X".format(current.toArgb() and 0xFFFFFF),
                        style = MaterialTheme.typography.bodySmall, color = Color(0xFF9AA4B8),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val rgb = android.graphics.Color.HSVToColor(floatArrayOf(hue, sat, bright))
                onConfirm(rgb)
            }) { Text("确认") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/** 色轮触点换算：环上 → 色相；盘内 → 饱和度。 */
private inline fun handleWheelTouch(
    rel: Offset,
    outerR: Float,
    ringW: Float,
    apply: (hue: Float?, sat: Float?) -> Unit,
) {
    val dist = kotlin.math.sqrt(rel.x * rel.x + rel.y * rel.y)
    val hue = ((Math.toDegrees(
        kotlin.math.atan2(rel.y.toDouble(), rel.x.toDouble())
    ) + 360.0) % 360.0).toFloat()
    val innerR = outerR - ringW
    if (dist > innerR) {
        apply(hue, null)          // 外环 → 色相
    } else {
        apply(hue, (dist / innerR).coerceIn(0f, 1f))  // 内盘 → 饱和度
    }
}

private fun IntSize.toOffset(): Offset = Offset(width.toFloat(), height.toFloat())

@Composable
private fun Preview(t: WidgetTheme, alpha: Float = 1f) {
    Column(
        Modifier.fillMaxWidth().graphicsLayer { this.alpha = alpha }
            .background(Color(t.background), RoundedCornerShape(14.dp)).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("apple", color = Color(t.word), fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Text("/ˈæpəl/", color = Color(t.phonetic), fontSize = 12.sp)
        Spacer(Modifier.height(6.dp))
        Text("n. 苹果", color = Color(t.definition), fontSize = 14.sp)
        Text("●●○○○", color = Color(t.meta), fontSize = 12.sp)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(t.btnDown, t.btnLeft, t.btnRight, t.btnUp).forEach { c ->
                Text(
                    "打分", color = Color(t.actionButtonText), fontSize = 11.sp,
                    modifier = Modifier.background(Color(c), RoundedCornerShape(8.dp)).padding(8.dp),
                )
            }
        }
    }
}
