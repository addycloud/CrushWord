package com.crushword.ui.sentence

import android.content.Intent
import android.net.Uri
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crushword.ai.AiClient
import com.crushword.ai.AiProtocol
import com.crushword.data.BrowseCategory
import com.crushword.data.Candidate
import com.crushword.data.Preferences
import com.crushword.data.ProgressRepository
import com.crushword.data.SentenceNote
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 用词造句：系统出一个词，用户写句子，交给兼容接口做诊断与建议。
 * AI 配置（协议 / 地址 / Key / 模型）只存本机 DataStore，不上传、不进代码仓库。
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
    var draftProtocol by remember { mutableStateOf(AiProtocol.OPENAI) }
    var draftUrl by remember { mutableStateOf("") }
    var draftKey by remember { mutableStateOf("") }
    var draftModel by remember { mutableStateOf("") }
    var showKey by remember { mutableStateOf(false) }
    var testState by remember { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }
    // P2 佳句沉淀：换词去重 + 佳句本
    var lastWordId by remember { mutableStateOf<String?>(null) }
    var notes by remember { mutableStateOf<List<SentenceNote>>(emptyList()) }
    var showNotes by remember { mutableStateOf(false) }

    suspend fun refreshNotes() { notes = repo.notes() }

    /** 输入框里是脱敏串且已有旧 Key 时，表示用户没改，保留原值。 */
    fun resolvedKey(): String {
        val typed = draftKey.trim()
        return if (config.apiKey.isNotBlank() && typed == AiClient.maskKey(config.apiKey)) {
            config.apiKey
        } else {
            typed
        }
    }

    suspend fun nextWord() {
        val list = repo.browse(BrowseCategory.ALL, 500)
        // 换词去重：优先排除上一张，避免连抽同一个词
        val pool = if (list.size > 1) list.filter { it.wordId != lastWordId }.ifEmpty { list } else list
        val picked = pool.randomOrNull()
        lastWordId = picked?.wordId
        card = picked
        sentence = ""
        result = ""
        error = ""
    }

    LaunchedEffect(Unit) {
        config = AiClient.Config(
            protocol = prefs.aiProtocol.first(),
            baseUrl = prefs.aiBaseUrl.first(),
            apiKey = prefs.aiKey.first(),
            model = prefs.aiModel.first(),
        )
        nextWord()
        refreshNotes()
    }

    Column(
        Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("✍️ 用词造句", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { showNotes = true }) { Text("佳句本") }
            TextButton(onClick = {
                draftProtocol = config.protocol
                draftUrl = config.baseUrl
                draftKey = AiClient.maskKey(config.apiKey)
                draftModel = config.model
                showKey = false
                testState = ""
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
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text(
                        result,
                        color = Color(0xFFE6E9F0), fontSize = 15.sp, lineHeight = 23.sp,
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedButton(onClick = {
                        scope.launch {
                            repo.saveNote(card?.w ?: "", sentence, result, card?.wordId ?: "")
                            refreshNotes()
                        }
                    }) { Text("☆ 收藏佳句") }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }

    // 佳句本：查看 / 删除沉淀的好句子
    if (showNotes) {
        AlertDialog(
            onDismissRequest = { showNotes = false },
            title = { Text("佳句本（${notes.size}）") },
            text = {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                    if (notes.isEmpty()) {
                        Text("还没有收藏的句子，提交诊断后可点「收藏佳句」。", color = Color.Gray)
                    } else {
                        notes.forEach { n ->
                            Card(
                                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                colors = CardDefaults.cardColors(containerColor = Color(0xFF2A2F3B)),
                            ) {
                                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                                    Text("${n.word} · ${java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(n.at))}",
                                        color = Color(0xFF8FB0FF), fontSize = 12.sp)
                                    Spacer(Modifier.height(4.dp))
                                    Text(n.sentence, color = Color.White, fontSize = 14.sp)
                                    Spacer(Modifier.height(4.dp))
                                    Text(n.feedback, color = Color(0xFF9AA4B8), fontSize = 12.sp, maxLines = 4)
                                    Spacer(Modifier.height(4.dp))
                                    TextButton(onClick = {
                                        scope.launch { repo.deleteNote(n.id); refreshNotes() }
                                    }) { Text("删除", color = Color(0xFFF87171)) }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showNotes = false }) { Text("关闭") } },
        )
    }

    if (showConfig) {
        AlertDialog(
            onDismissRequest = { showConfig = false },
            title = { Text("AI 接口设置") },
            text = {
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "默认 DeepSeek：OpenAI 地址 https://api.deepseek.com；Anthropic 地址 https://api.deepseek.com/anthropic。",
                        style = MaterialTheme.typography.bodySmall, color = Color(0xFF9AA4B8),
                    )

                    Text("接口协议", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AiProtocol.entries.forEach { p ->
                            FilterChip(
                                selected = draftProtocol == p,
                                onClick = {
                                    val typed = draftUrl.trim()
                                    val oldDefault = draftProtocol.defaultBaseUrl
                                    draftProtocol = p
                                    if (typed.isBlank() || typed == oldDefault) {
                                        draftUrl = p.defaultBaseUrl
                                    }
                                    testState = ""
                                },
                                label = { Text(p.label) },
                            )
                        }
                    }

                    OutlinedTextField(
                        draftUrl, { draftUrl = it; testState = "" },
                        label = { Text("接口地址 Base URL") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    OutlinedTextField(
                        draftKey, { draftKey = it; testState = "" },
                        label = { Text("API Key（保存后自动隐藏）") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        visualTransformation = if (showKey) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        trailingIcon = {
                            TextButton(onClick = { showKey = !showKey }) {
                                Text(if (showKey) "隐藏" else "显示")
                            }
                        },
                    )
                    TextButton(onClick = {
                        runCatching {
                            ctx.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse("https://platform.deepseek.com/api_keys"))
                            )
                        }
                    }) { Text("🔑 申请 API Key（platform.deepseek.com）↗") }

                    Text("模型", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("deepseek-flash", "deepseek-v4-pro").forEach { m ->
                            FilterChip(
                                selected = draftModel.trim() == m,
                                onClick = { draftModel = m; testState = "" },
                                label = { Text(m) },
                            )
                        }
                    }
                    OutlinedTextField(
                        draftModel, { draftModel = it; testState = "" },
                        label = { Text("模型名（可自定义）") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Button(
                        onClick = {
                            val testConfig = AiClient.Config(
                                protocol = draftProtocol,
                                baseUrl = draftUrl.trim().ifBlank { draftProtocol.defaultBaseUrl },
                                apiKey = resolvedKey(),
                                model = draftModel.trim().ifBlank { "deepseek-flash" },
                            )
                            testing = true
                            testState = "正在测试连通性…"
                            scope.launch {
                                when (val r = AiClient.testConnection(testConfig)) {
                                    is AiClient.Result.Ok -> testState = "✅ 连接成功，模型响应：${r.text.take(30)}"
                                    is AiClient.Result.Err -> testState = "❌ ${r.message}"
                                }
                                testing = false
                            }
                        },
                        enabled = !testing,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(if (testing) "测试中…" else "🔌 测试连通性") }

                    if (testState.isNotBlank()) {
                        Text(
                            testState,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (testState.startsWith("✅")) Color(0xFF6EE7B7) else Color(0xFFF87171),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val protocol = draftProtocol
                    val url = draftUrl.trim().ifBlank { protocol.defaultBaseUrl }
                    val model = draftModel.trim().ifBlank { "deepseek-flash" }
                    val key = resolvedKey()
                    config = AiClient.Config(protocol, url, key, model)
                    scope.launch { prefs.setAiConfig(protocol, url, key, model) }
                    showConfig = false
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showConfig = false }) { Text("取消") }
            },
        )
    }
}
