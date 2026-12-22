package com.crushword.ui.study

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crushword.data.BrowseCategory
import com.crushword.data.Candidate
import com.crushword.data.ProgressRepository
import com.crushword.study.TtsHolder
import kotlinx.coroutines.launch

/**
 * 主动回忆测试（默写）：只给中文释义，用户输入英文单词，校验拼写。
 * 与"看词选熟悉度"的再认不同，回忆能更有效拉长记忆保持期。
 */
@Composable
fun RecallScreen() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val repo = remember { ProgressRepository.get(ctx) }

    var card by remember { mutableStateOf<Candidate?>(null) }
    var lastId by remember { mutableStateOf<String?>(null) }
    var input by remember { mutableStateOf("") }
    var verdict by remember { mutableStateOf("") }   // 答对/答错反馈
    var reveal by remember { mutableStateOf(false) }  // 是否显示答案
    var total by remember { mutableIntStateOf(0) }
    var correct by remember { mutableIntStateOf(0) }

    suspend fun nextWord() {
        val list = repo.browse(BrowseCategory.ALL, 500)
        val pool = if (list.size > 1) list.filter { it.wordId != lastId }.ifEmpty { list } else list
        val picked = pool.randomOrNull()
        lastId = picked?.wordId
        card = picked
        input = ""
        verdict = ""
        reveal = false
    }

    LaunchedEffect(Unit) { nextWord() }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
    ) {
        Text("✏️ 默写测试", style = MaterialTheme.typography.titleLarge)
        Text(
            "只看中文释义，写出英文单词。主动回忆比单纯看词更能记住。",
            style = MaterialTheme.typography.bodySmall, color = Color(0xFF9AA4B8),
        )
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("本次：${total} 题 · 答对 ${correct}", style = MaterialTheme.typography.bodySmall, color = Color(0xFF8FB0FF))
            Spacer(Modifier.weight(1f))
            OutlinedButton(onClick = { scope.launch { nextWord() } }) { Text("换一个词") }
        }
        Spacer(Modifier.height(16.dp))

        val current = card
        if (current == null) {
            Text("词库里还没有单词，请先到「词库」页下载一本。", color = Color.Gray)
        } else {
            Card(
                Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF2A2F3B)),
            ) {
                Column(Modifier.fillMaxWidth().padding(20.dp)) {
                    Text("根据释义写出单词：", style = MaterialTheme.typography.labelMedium, color = Color(0xFF9AA4B8))
                    Spacer(Modifier.height(8.dp))
                    Text(current.d.replace('\n', ' '), color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    if (current.ph.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(current.ph, color = Color(0xFF9AA4B8), fontSize = 13.sp)
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            OutlinedTextField(
                value = input,
                onValueChange = { input = it; verdict = "" },
                label = { Text("英文单词") },
                singleLine = true,
                enabled = verdict.isEmpty(),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        val ok = input.trim().equals(current.w.trim(), ignoreCase = true)
                        total++
                        if (ok) {
                            correct++
                            verdict = "✓ 正确！"
                            // 答对按熟悉 +1 记入进度（独立打分，不切刷词队列）
                            scope.launch { repo.rightWord(current.wordId) }
                        } else {
                            verdict = "✗ 正确答案：${current.w}"
                            reveal = true
                        }
                    },
                    enabled = input.isNotBlank() && verdict.isEmpty(),
                ) { Text("提交") }
                OutlinedButton(onClick = { reveal = !reveal }) {
                    Text(if (reveal) "隐藏答案" else "看答案")
                }
                OutlinedButton(onClick = { TtsHolder.speakAsync(ctx, current.w, current.wordId) }) {
                    Text("🔊")
                }
            }
            if (reveal) {
                Spacer(Modifier.height(10.dp))
                Text("答案：${current.w}", color = Color(0xFFFFD166), fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
            if (verdict.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(verdict, color = if (verdict.startsWith("✓")) Color(0xFF6EE7B7) else Color(0xFFF87171), fontSize = 16.sp)
                Spacer(Modifier.height(8.dp))
                Button(onClick = { scope.launch { nextWord() } }) { Text("下一题 →") }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}
