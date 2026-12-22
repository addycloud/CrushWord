package com.crushword.ui.study

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crushword.data.Candidate
import com.crushword.data.ProgressRepository
import com.crushword.widget.CrushWordWidgetReceiver
import com.crushword.widget.browse.StackBrowseProvider
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 刷题卡：APP 首页与桌面打分小组件共用同一套 ProgressRepository 语义与操作逻辑。
 * APP 内与小组件一致：点击三向按钮打分（没记住 / 熟悉+1 / 已掌握），卡片按动作方向飞出。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudyCardScreen(
    repo: ProgressRepository,
    widgetId: Int,
    title: String = "刷题",
    onFinish: (() -> Unit)? = null,
    onActionReady: ((String) -> Unit) -> Unit = {},
    focusWordId: String? = null,
    focusSeq: Long = 0L,
    todayReviews: Int = -1,
    dailyGoal: Int = 20,
) {
    val context = LocalContext.current
    var card by remember { mutableStateOf<Candidate?>(null) }
    var feedback by remember { mutableStateOf("") }
    var exchange by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var starred by remember { mutableStateOf(false) }
    var missCount by remember { mutableIntStateOf(0) }
    // 反馈提示显示一段时间后自动消失（小组件用 Handler，App 用 LaunchedEffect）
    var feedbackSeq by remember { mutableLongStateOf(0L) }
    var lastActAt by remember { mutableLongStateOf(0L) }
    // 最近一次动作方向，决定卡片飞出动画；默认 right 避免首次组合时无方向
    var swipeDir by remember { mutableStateOf("right") }
    val scope = rememberCoroutineScope()

    suspend fun showCard(c: Candidate?) {
        card = c
        exchange = c?.let { repo.exchangeOf(it.wordId) } ?: emptyMap()
        starred = c?.let { repo.isStarred(it.wordId) } ?: false
        missCount = c?.let { repo.missCountOf(it.wordId) } ?: 0
        c?.let { repo.touchSeen(it.wordId) }
    }

    fun speak() {
        card?.let { com.crushword.study.TtsHolder.speakAsync(context, it.w, it.wordId) }
    }

    fun toggleStar() {
        val c = card ?: return
        scope.launch {
            starred = repo.toggleStar(c.wordId)
        }
    }

    fun load() {
        scope.launch { showCard(repo.currentCard(widgetId)) }
    }

    LaunchedEffect(Unit) { load() }

    // 小组件点卡片进来：把该词设为首页当前卡并显示
    LaunchedEffect(focusSeq) {
        if (focusSeq > 0L && focusWordId != null) {
            val focused = repo.focusCard(widgetId, focusWordId)
            if (focused != null) showCard(focused)
        }
    }

    fun act(action: String) {
        val now = System.currentTimeMillis()
        if (now - lastActAt < 300L) return
        lastActAt = now
        swipeDir = action
        scope.launch {
            val r = repo.act(widgetId, action)
            feedback = r.feedback
            feedbackSeq += 1
            showCard(r.nextWord)
            CrushWordWidgetReceiver.refreshAll(context)
            StackBrowseProvider.refreshAll(context)
        }
    }

    // 打分/掌握提示约 1.8 秒后自动消失，不再一直挂在页面上
    LaunchedEffect(feedbackSeq) {
        if (feedbackSeq > 0L) {
            delay(1800)
            feedback = ""
        }
    }

    LaunchedEffect(Unit) { onActionReady { action -> act(action) } }

    val body: @Composable () -> Unit = {
        Box(Modifier.fillMaxSize().background(Color(0xFF12151C)), Alignment.Center) {
            StudyCardBody(
                card = card, exchange = exchange, feedback = feedback,
                swipeDir = swipeDir, onAct = { act(it) },
                starred = starred, missCount = missCount,
                onSpeak = { speak() }, onToggleStar = { toggleStar() },
            )
            // 今日打卡进度：叠在顶部，不参与卡片布局，避免显示/隐藏引起位移
            if (todayReviews >= 0) {
                Column(
                    Modifier.align(Alignment.TopCenter).fillMaxWidth(0.9f).padding(top = 8.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("今日 $todayReviews / $dailyGoal", color = Color(0xFF9AA4B8), fontSize = 12.sp)
                    }
                    LinearProgressIndicator(
                        progress = { (todayReviews.toFloat() / dailyGoal.coerceAtLeast(1)).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(4.dp),
                        color = Color(0xFF5B6DF5), trackColor = Color(0xFF3A4150),
                    )
                }
            }
        }
    }

    if (onFinish != null) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(title) },
                    actions = { TextButton(onClick = onFinish) { Text("关闭") } },
                )
            },
        ) { pad -> Box(Modifier.fillMaxSize().padding(pad)) { body() } }
    } else {
        body()
    }
}

@Composable
private fun StudyCardBody(
    card: Candidate?,
    exchange: Map<String, String>,
    feedback: String,
    swipeDir: String,
    onAct: (String) -> Unit,
    starred: Boolean = false,
    missCount: Int = 0,
    onSpeak: () -> Unit = {},
    onToggleStar: () -> Unit = {},
) {
    if (card == null) {
        Text("全部掌握或词库为空", color = Color.Gray, fontSize = 18.sp)
        return
    }
    // 反馈提示改为覆盖层：不参与 Column 排布，出现/消失时卡片和按钮位置完全不变。
    Box(Modifier.fillMaxWidth(0.96f)) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("没记住 · 熟悉+1 · 已掌握，与小组件操作一致", color = Color(0xFF9AA4B8), fontSize = 13.sp)
            Spacer(Modifier.height(8.dp))

            Box(Modifier.fillMaxWidth().height(390.dp), Alignment.Center) {
                AnimatedContent(
                    targetState = card,
                    transitionSpec = {
                        // 按手势方向飞出：右滑→右出、左滑→左出、上滑→上出、下滑→下出
                        val enter = when (swipeDir) {
                            "right" -> slideInHorizontally(tween(220)) { it }
                            "left" -> slideInHorizontally(tween(220)) { -it }
                            "up" -> slideInVertically(tween(220)) { it }
                            "down" -> slideInVertically(tween(220)) { -it }
                            else -> slideInHorizontally(tween(220)) { it }
                        }
                        val exit = when (swipeDir) {
                            "right" -> slideOutHorizontally(tween(220)) { -it }
                            "left" -> slideOutHorizontally(tween(220)) { it }
                            "up" -> slideOutVertically(tween(220)) { -it }
                            "down" -> slideOutVertically(tween(220)) { it }
                            else -> slideOutHorizontally(tween(220)) { -it }
                        }
                        (enter + fadeIn()) togetherWith (exit + fadeOut())
                    },
                    label = "study_card",
                ) { target ->
                    Card(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 60.dp, vertical = 34.dp),
                        shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF2A2F3B)),
                    ) {
                        Column(
                            Modifier.fillMaxSize().padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(target.w, color = Color.White,
                                fontSize = com.crushword.ui.WordFont.size(target.w, 34f, min = 15f).sp,
                                fontWeight = FontWeight.Bold, lineHeight = com.crushword.ui.WordFont.size(target.w, 40f, min = 19f).sp)
                            Spacer(Modifier.height(6.dp))
                            Text(target.ph, color = Color(0xFF9AA4B8), fontSize = 15.sp)
                            Spacer(Modifier.height(14.dp))
                            Text(
                                target.d, color = Color(0xFFE6E9F0), fontSize = 16.sp,
                                textAlign = TextAlign.Center, maxLines = 5,
                            )
                            Spacer(Modifier.height(12.dp))
                            val fam = target.familiarity.coerceIn(0, 5)
                            val famText = "●".repeat(fam) + "○".repeat(5 - fam) +
                                if (missCount > 0) "  -$missCount" else ""
                            Text(famText, color = Color(0xFF5B6DF5), fontSize = 16.sp)
                            Spacer(Modifier.height(12.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                OutlinedButton(onClick = onSpeak, enabled = true) { Text("🔊 发音") }
                                OutlinedButton(onClick = onToggleStar) {
                                    Text(if (starred) "★ 已标重点" else "☆ 标重点",
                                        color = if (starred) Color(0xFFFFD166) else Color.Unspecified)
                                }
                            }
                            if (exchange.isNotEmpty()) {
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    exchange.entries.joinToString("  ") { "${it.key}: ${it.value}" },
                                    color = Color(0xFF9AA4B8), fontSize = 12.sp, textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            // 三向打分按钮：与小组件完全同款（布局/文案/配色一一对应）
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val btns = listOf(
                    Triple("down", "没记住", Color(0xFFB91C1C)),
                    Triple("right", "熟悉+1", Color(0xFF15803D)),
                    Triple("up", "已掌握", Color(0xFF4338CA)),
                )
                btns.forEach { (action, label, color) ->
                    Button(
                        onClick = { onAct(action) },
                        modifier = Modifier.weight(1f).height(46.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = color, contentColor = Color.White),
                        contentPadding = PaddingValues(0.dp),
                    ) { Text(label, fontSize = 14.sp, fontWeight = FontWeight.Bold) }
                }
            }
        }
        // 浮层锚定在打分按钮上方 6dp，带半透明底避免与卡片文字混淆。
        if (feedback.isNotBlank()) {
            Text(
                feedback,
                color = Color(0xFFFFD166),
                fontSize = 14.sp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 52.dp)
                    .background(Color(0xCC12151C), RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }
    }
}
