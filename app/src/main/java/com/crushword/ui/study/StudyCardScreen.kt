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
import kotlinx.coroutines.launch

/**
 * 刷题卡：APP 首页与桌面打分小组件共用同一套 ProgressRepository 语义。
 * APP 内只用四向滑动，不带打分按钮；卡片四周直接标出方向含义。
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
) {
    val context = LocalContext.current
    var card by remember { mutableStateOf<Candidate?>(null) }
    var feedback by remember { mutableStateOf("") }
    var exchange by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var starred by remember { mutableStateOf(false) }
    var lastActAt by remember { mutableLongStateOf(0L) }
    // 最近一次动作方向，决定卡片飞出动画；默认 right 避免首次组合时无方向
    var swipeDir by remember { mutableStateOf("right") }
    val scope = rememberCoroutineScope()

    suspend fun showCard(c: Candidate?) {
        card = c
        exchange = c?.let { repo.exchangeOf(it.wordId) } ?: emptyMap()
        starred = c?.let { repo.isStarred(it.wordId) } ?: false
        c?.let { repo.touchSeen(it.wordId) }
    }

    fun speak() {
        card?.let { com.crushword.study.TtsHolder.speakAsync(context, it.w) }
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
            showCard(r.nextWord)
            CrushWordWidgetReceiver.refreshAll(context)
            StackBrowseProvider.refreshAll(context)
        }
    }

    LaunchedEffect(Unit) { onActionReady { action -> act(action) } }

    val body: @Composable () -> Unit = {
        Box(Modifier.fillMaxSize().background(Color(0xFF12151C)), Alignment.Center) {
            StudyCardBody(
                card = card, exchange = exchange, feedback = feedback,
                swipeDir = swipeDir, onAct = { act(it) },
                starred = starred,
                onSpeak = { speak() }, onToggleStar = { toggleStar() },
            )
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
    onSpeak: () -> Unit = {},
    onToggleStar: () -> Unit = {},
) {
    if (card == null) {
        Text("全部掌握或词库为空", color = Color.Gray, fontSize = 18.sp)
        return
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text("在卡片上四向滑动，方向即打分", color = Color(0xFF9AA4B8), fontSize = 13.sp)
        Spacer(Modifier.height(8.dp))

        Box(Modifier.fillMaxWidth(0.96f).height(390.dp), Alignment.Center) {
            Text(
                "↑ 上滑 · 掌握",
                modifier = Modifier.align(Alignment.TopCenter),
                color = Color(0xFF818CF8), fontSize = 15.sp, fontWeight = FontWeight.Bold,
            )
            Text(
                "↓ 下滑 · 陌生",
                modifier = Modifier.align(Alignment.BottomCenter),
                color = Color(0xFFF87171), fontSize = 15.sp, fontWeight = FontWeight.Bold,
            )
            Text(
                "←\n左滑\n生疏",
                modifier = Modifier.align(Alignment.CenterStart).width(56.dp),
                color = Color(0xFFFBBF24), fontSize = 13.sp, fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            )
            Text(
                "→\n右滑\n熟悉",
                modifier = Modifier.align(Alignment.CenterEnd).width(56.dp),
                color = Color(0xFF4ADE80), fontSize = 13.sp, fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            )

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
                        .padding(horizontal = 60.dp, vertical = 34.dp)
                        .pointerInput(Unit) {
                            detectDragGestures { change, drag ->
                                change.consume()
                                val (dx, dy) = drag
                                if (kotlin.math.abs(dx) > kotlin.math.abs(dy)) {
                                    if (dx > 0) onAct("right") else onAct("left")
                                } else {
                                    if (dy > 0) onAct("down") else onAct("up")
                                }
                            }
                        },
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
                        Text(
                            "●".repeat(target.familiarity) + "○".repeat(5 - target.familiarity),
                            color = Color(0xFF5B6DF5), fontSize = 16.sp,
                        )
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

        if (feedback.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(feedback, color = Color(0xFFFFD166), fontSize = 14.sp)
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            Text("← 生疏", color = Color(0xFFFBBF24), fontSize = 13.sp)
            Text("→ 熟悉", color = Color(0xFF4ADE80), fontSize = 13.sp)
            Text("↑ 掌握", color = Color(0xFF818CF8), fontSize = 13.sp)
            Text("↓ 陌生", color = Color(0xFFF87171), fontSize = 13.sp)
        }
    }
}
