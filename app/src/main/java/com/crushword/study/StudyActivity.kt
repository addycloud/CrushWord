package com.crushword.study

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import com.crushword.data.Candidate
import com.crushword.data.ProgressRepository
import kotlinx.coroutines.launch

/** 全屏真滑动刷题页（方案 C）。手势与按钮共用同一套 ProgressRepo 语义。 */
class StudyActivity : ComponentActivity() {
    private val widgetId = 1000000 // 全屏页用固定虚拟 widgetId，与桌面实例隔离

    private var lastActAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val repo = ProgressRepository.get(this)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                StudyScreen(repo = repo, widgetId = widgetId, onFinish = { finish() })
            }
        }
    }

    /** V2：键盘方向键 + 无障碍按键，与手势共用同一套语义。 */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(event)
        val now = System.currentTimeMillis()
        if (now - lastActAt < 250L) return true // 防抖
        val action = when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> "left"
            KeyEvent.KEYCODE_DPAD_RIGHT -> "right"
            KeyEvent.KEYCODE_DPAD_UP -> "up"
            KeyEvent.KEYCODE_DPAD_DOWN -> "down"
            else -> return super.dispatchKeyEvent(event)
        }
        lastActAt = now
        performAction(this, widgetId, action)
        return true
    }

    companion object {
        /** 供 Activity 层按键调用（Compose 内部的 act 不可直接访问）。 */
        fun performAction(context: android.content.Context, widgetId: Int, action: String) {
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
                ProgressRepository.get(context).act(widgetId, action)
                com.crushword.widget.browse.StackBrowseProvider.refreshAll(context)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StudyScreen(repo: ProgressRepository, widgetId: Int, onFinish: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var card by remember { mutableStateOf<Candidate?>(null) }
    var feedback by remember { mutableStateOf("") }
    var exchange by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    val scope = rememberCoroutineScope()

    suspend fun showCard(c: Candidate?) {
        card = c
        exchange = c?.let { repo.exchangeOf(it.wordId) } ?: emptyMap()
        c?.let { repo.touchSeen(it.wordId) }
    }

    fun load() {
        scope.launch { showCard(repo.currentCard(widgetId)) }
    }
    LaunchedEffect(Unit) { load() }

    fun act(action: String) {
        scope.launch {
            val r = repo.act(widgetId, action)
            feedback = r.feedback
            showCard(r.nextWord)
            com.crushword.widget.browse.StackBrowseProvider.refreshAll(context)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("刷题") },
                actions = { TextButton(onClick = onFinish) { Text("关闭") } },
            )
        },
    ) { pad ->
        Box(Modifier.fillMaxSize().padding(pad).background(Color(0xFF12151C)), Alignment.Center) {
            if (card == null) {
                Text("全部掌握或词库为空", color = Color.Gray, fontSize = 18.sp)
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    AnimatedContent(
                        targetState = card!!.wordId,
                        transitionSpec = {
                            (slideInHorizontally(tween(220)) { it / 3 } + fadeIn()) togetherWith
                                (slideOutHorizontally(tween(220)) { -it / 3 } + fadeOut())
                        },
                        label = "card",
                    ) {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth(0.86f)
                                .height(320.dp)
                                .pointerInput(Unit) {
                                    detectDragGestures { change, drag ->
                                        change.consume()
                                        val (dx, dy) = drag
                                        if (kotlin.math.abs(dx) > kotlin.math.abs(dy)) {
                                            if (dx > 0) act("right") else act("left")
                                        } else {
                                            if (dy > 0) act("down") else act("up")
                                        }
                                    }
                                },
                            shape = RoundedCornerShape(20.dp),
                            colors = CardDefaults.cardColors(containerColor = Color(0xFF2A2F3B)),
                        ) {
                            Column(
                                Modifier.fillMaxSize().padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Text(card!!.w, color = Color.White, fontSize = 40.sp, fontWeight = FontWeight.Bold)
                                Spacer(Modifier.height(8.dp))
                                Text(card!!.ph, color = Color(0xFF9AA4B8), fontSize = 16.sp)
                                Spacer(Modifier.height(20.dp))
                                Text(
                                    card!!.d, color = Color(0xFFE6E9F0), fontSize = 18.sp,
                                    textAlign = TextAlign.Center,
                                )
                                Spacer(Modifier.height(16.dp))
                                Text("●".repeat(card!!.familiarity) + "○".repeat(5 - card!!.familiarity),
                                    color = Color(0xFF5B6DF5), fontSize = 18.sp)
                                if (exchange.isNotEmpty()) {
                                    Spacer(Modifier.height(12.dp))
                                    Text(
                                        exchange.entries.joinToString("  ") { "${it.key}: ${it.value}" },
                                        color = Color(0xFF9AA4B8), fontSize = 13.sp, textAlign = TextAlign.Center,
                                    )
                                }
                            }
                        }
                    }
                    if (feedback.isNotBlank()) {
                        Spacer(Modifier.height(16.dp))
                        Text(feedback, color = Color(0xFFFFD166), fontSize = 14.sp)
                    }
                    Spacer(Modifier.height(32.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        ActionBtn("陌生", Color(0xFFB91C1C)) { act("down") }
                        ActionBtn("生疏", Color(0xFFB45309)) { act("left") }
                        ActionBtn("熟悉", Color(0xFF15803D)) { act("right") }
                        ActionBtn("掌握", Color(0xFF4338CA)) { act("up") }
                    }
                    Spacer(Modifier.height(16.dp))
                    Text("左滑生疏 · 右滑熟悉 · 上滑掌握 · 下滑陌生", color = Color.Gray, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun ActionBtn(label: String, color: Color, onClick: () -> Unit) {
    Button(onClick = onClick, colors = ButtonDefaults.buttonColors(containerColor = color)) {
        Text(label)
    }
}
