package com.crushword.ui.sentence

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crushword.ai.AiClient
import com.crushword.data.BrowseCategory
import com.crushword.data.Candidate
import com.crushword.data.Preferences
import com.crushword.data.ProgressRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 用词造句：系统出一个词，用户写句子，交给 OpenAI 兼容接口做诊断与建议。
 * AI 配置（地址 / Key / 模型）只存本机 DataStore，不上传、不进代码仓库。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SentenceScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { Preferences.get(ctx) }
    val repo = remember { ProgressRepository.get(ctx) }

    var card by remember { mutableStateOf<Candidate?>(null) }
    var sentence by remember { mutableStateOf("") }
    var result by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    var config by remember { mutableStateOf(AiClient.Config()) }
    var showConfig by remember { mutableStateOf(false) }
    var draftUrl by remember { mutableStateOf("") }
    var draftKey by remember { mutableStateOf("") }
    var draftModel by remember { mutableStateOf("") }

    suspend fun nextWord() {
        val list = repo.browse(BrowseCategory.ALL, 500)
        card = list.randomOrNull()
        sentence = ""
        result = ""
        error = ""
    }

    LaunchedEffect(Unit) {
        config = AiClient.Config(
            prefs.aiBaseUrl.first(), prefs.aiKey.first(), prefs.aiModel.first(),
        )
        nextWord()
    }

    Column(
        Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("✍️ 用词造句", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = {
                draftUrl = config.baseUrl
                draftKey = config.apiKey
                draftModel = config.model
                showConfig = true
            }) { Text("⚙ AI 设置") }
        }
        Text(
            "系统给出一个词，用它写一句英文。AI 会诊断语法、搭配是否地道，并给出改写建议。",
            style = MaterialTheme.typography.bodySmall, color = Color(0xFF9AA4B8),
        )
        Spacer(Modifier.height(12.dp))

        val current = card
        if (current == null) {
            Text("词库里还没有单词，请先到「词库」页下载一本。", color = Color.Gray)
        } else {
            Card(
                Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF2A2F3B)),
            ) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text(
                        current.w,
                        color = Color.White,
                        fontSize = com.crushword.ui.WordFont.size(current.w, 28f, min = 15f).sp,
                        fontWeight = FontWeight.Bold,
                    )
                    if (current.ph.isNotBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(current.ph, color = Color(0xFF9AA4B8), fontSize = 13.sp)
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        current.d.replace('\n', ' '),
                        color = Color(0xFFE6E9F0), fontSize = 14.sp, maxLines = 3,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = { scope.launch { nextWord() } }) { Text("🔄 换一个词") }
        }

        Spacer(Modifier.height(16.dp))
        OutlinedTextField(
            value = sentence,
            onValueChange = { sentence = it; error = "" },
            label = { Text("用这个词写一个英文句子") },
            modifier = Modifier.fillMaxWidth().heightIn(min = 110.dp),
            enabled = !busy,
        )
        Spacer(Modifier.height(10.dp))
        Button(
            onClick = {
                val c = card ?: return@Button
                scope.launch {
                    busy = true
                    result = ""
                    error = ""
                    when (val r = AiClient.diagnose(config, c.w, c.ph, c.d, sentence)) {
                        is AiClient.Result.Ok -> result = r.text
                        is AiClient.Result.Err -> error = r.message
                    }
                    busy = false
                }
            },
            enabled = !busy && sentence.isNotBlank() && card != null,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (busy) "AI 正在诊断…" else "提交诊断")
        }
        if (busy) {
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        if (error.isNotBlank()) {
            Spacer(Modifier.height(12.dp))
            Text(error, color = Color(0xFFF87171), fontSize = 13.sp)
        }
        if (result.isNotBlank()) {
            Spacer(Modifier.height(12.dp))
            Card(
                Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF2A2F3B)),
            ) {
                Text(
                    result,
                    Modifier.fillMaxWidth().padding(16.dp),
                    color = Color(0xFFE6E9F0), fontSize = 15.sp, lineHeight = 23.sp,
                )
            }
        }
        Spacer(Modifier.height(24.dp))
    }

    if (showConfig) {
        AlertDialog(
            onDismissRequest = { showConfig = false },
            title = { Text("AI 接口设置") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "支持 OpenAI 兼容接口。DeepSeek 填：https://api.deepseek.com/v1 ，模型 deepseek-chat。",
                        style = MaterialTheme.typography.bodySmall, color = Color(0xFF9AA4B8),
                    )
                    OutlinedTextField(
                        draftUrl, { draftUrl = it },
                        label = { Text("接口地址 Base URL") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        draftKey, { draftKey = it },
                        label = { Text("API Key") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        draftModel, { draftModel = it },
                        label = { Text("模型名") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val url = draftUrl.trim().ifBlank { "https://api.deepseek.com/v1" }
                    val model = draftModel.trim().ifBlank { "deepseek-chat" }
                    config = AiClient.Config(url, draftKey.trim(), model)
                    scope.launch { prefs.setAiConfig(url, config.apiKey, model) }
                    showConfig = false
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showConfig = false }) { Text("取消") }
            },
        )
    }
}
