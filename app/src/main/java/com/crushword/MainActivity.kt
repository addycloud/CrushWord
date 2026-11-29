package com.crushword

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.crushword.data.*
import com.crushword.ui.settings.StatsScreen
import com.crushword.ui.settings.WidgetManageScreen
import com.crushword.widget.CrushWordWidget
import com.crushword.widget.browse.StackBrowseProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private var importResult by mutableStateOf("")

    private val pickJsonl = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            lifecycleScope.launch {
                val count = DeckRepository.get(this@MainActivity).importFromUri(
                    uri, "custom_jsonl", "自定义词库", "custom",
                )
                importResult = if (count > 0) "已导入 $count 词" else "导入失败：文件格式不正确"
                refreshWidgets()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                MainScreen(
                    onImport = { deck, onProgress -> importDeck(deck, onProgress) },
                    onPickJsonl = { pickJsonl.launch("*/*") },
                    importResult = importResult,
                )
            }
        }
    }

    private fun importDeck(deck: DeckDownloader.DeckFile, onProgress: (String) -> Unit) {
        lifecycleScope.launch {
            val downloader = DeckDownloader.get(this@MainActivity)
            val prefs = Preferences.get(this@MainActivity)
            val mode = prefs.mirrorMode.first()
            val custom = prefs.customUrl.first()
            onProgress("探测镜像…")
            val order = downloader.mirrorOrder(mode, custom, DeckDownloader.DEFAULT_MANIFEST_GITHUB, DeckDownloader.DEFAULT_MANIFEST_GITEE)
            onProgress("下载词库…")
            when (val r = downloader.download(deck, order) { p -> onProgress("下载 $p%") }) {
                is DeckDownloader.Result.Ok -> {
                    onProgress("导入中…")
                    val count = DeckRepository.get(this@MainActivity).importFromGzip(
                        r.value.inputStream(), deck.id, deck.name, deck.variant, deck.words, deck.generatedAt,
                    )
                    prefs.setDeckId(deck.id)
                    refreshWidgets()
                    onProgress("已导入 $count 词")
                }
                is DeckDownloader.Result.Err -> onProgress(
                    if (r.kind == DeckDownloader.Result.Kind.LOGIN_PAGE) "镜像返回了登录页"
                    else "下载失败：${r.msg}"
                )
            }
        }
    }

    private fun refreshWidgets() {
        lifecycleScope.launch {
            val ids = androidx.glance.appwidget.GlanceAppWidgetManager(this@MainActivity)
                .getGlanceIds(CrushWordWidget::class.java)
            ids.forEach { CrushWordWidget().update(this@MainActivity, it) }
            StackBrowseProvider.refreshAll(this@MainActivity)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainScreen(
    onImport: (DeckDownloader.DeckFile, (String) -> Unit) -> Unit,
    onPickJsonl: () -> Unit,
    importResult: String,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf("") }
    var decks by remember { mutableStateOf<List<DeckDownloader.DeckFile>>(emptyList()) }
    var installed by remember { mutableStateOf<List<DeckMeta>>(emptyList()) }
    var mastered by remember { mutableStateOf<List<Candidate>>(emptyList()) }
    var mirror by remember { mutableStateOf(MirrorMode.AUTO) }
    var interval by remember { mutableStateOf(IntervalMode.STANDARD) }
    var recheck by remember { mutableStateOf(true) }
    var stats by remember { mutableStateOf<Stats?>(null) }

    fun refreshMeta() {
        scope.launch {
            val dao = WordDatabase.get(ctx).wordDao()
            installed = dao.allDeckMeta()
            mastered = DeckRepository.get(ctx).masteredWords()
            mirror = Preferences.get(ctx).mirrorMode.first()
            interval = Preferences.get(ctx).intervalMode.first()
            recheck = Preferences.get(ctx).recheckEnabled.first()
            stats = ProgressRepository.get(ctx).stats()
        }
    }
    LaunchedEffect(Unit) { refreshMeta() }

    Scaffold(topBar = { TopAppBar(title = { Text("CrushWord") }) }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            ScrollableTabRow(selectedTabIndex = tab) {
                listOf("词库", "已掌握", "小组件", "统计", "设置").forEachIndexed { i, label ->
                    Tab(selected = tab == i, onClick = { tab = i; refreshMeta() }) { Text(label) }
                }
            }
            when (tab) {
                0 -> DeckTab(decks, installed, status, importResult,
                    onFetch = {
                        scope.launch {
                            status = "获取词库列表…"
                            when (val r = DeckDownloader.get(ctx).fetchManifest(DeckDownloader.DEFAULT_MANIFEST_GITHUB)) {
                                is DeckDownloader.Result.Ok -> { decks = r.value; status = "共 ${r.value.size} 本" }
                                is DeckDownloader.Result.Err -> status = "获取失败：${r.msg}"
                            }
                        }
                    },
                    onDownload = { onImport(it) { s -> status = s } },
                    onUse = { id -> scope.launch { Preferences.get(ctx).setDeckId(id); refreshMeta() } },
                    onPickJsonl = onPickJsonl,
                )
                1 -> MasteredTab(mastered, onRestore = { id ->
                    scope.launch { DeckRepository.get(ctx).restore(id); refreshMeta() }
                })
                2 -> WidgetManageScreen()
                3 -> StatsScreen(stats)
                4 -> SettingsTab(mirror, interval, recheck, status,
                    onMirror = { m -> scope.launch { Preferences.get(ctx).setMirror(m); mirror = m } },
                    onInterval = { v -> scope.launch { Preferences.get(ctx).setIntervalMode(v); interval = v } },
                    onRecheck = { on -> scope.launch { Preferences.get(ctx).setRecheckEnabled(on); recheck = on } },
                    onTemplate = { t -> scope.launch { Preferences.get(ctx).setCopyTemplate(t) } },
                )
            }
        }
    }
}

@Composable
private fun DeckTab(
    decks: List<DeckDownloader.DeckFile>, installed: List<DeckMeta>, status: String, importResult: String,
    onFetch: () -> Unit, onDownload: (DeckDownloader.DeckFile) -> Unit, onUse: (String) -> Unit,
    onPickJsonl: () -> Unit,
) {
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Button(onClick = onFetch, modifier = Modifier.fillMaxWidth()) { Text("刷新在线词库") }
        Text(status, style = MaterialTheme.typography.bodySmall, color = Color.Gray)
        if (importResult.isNotBlank()) Text(importResult, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(8.dp))
        Button(onClick = onPickJsonl, modifier = Modifier.fillMaxWidth()) { Text("导入自定义 JSONL/GZ 词库") }
        Spacer(Modifier.height(12.dp))
        Text("已安装", style = MaterialTheme.typography.titleMedium)
        LazyColumn(Modifier.weight(1f)) {
            items(installed) { m ->
                ListItem(
                    headlineContent = { Text(m.name) },
                    supportingContent = { Text("${m.words} 词 · ${m.variant}") },
                    trailingContent = { TextButton(onClick = { onUse(m.deckId) }) { Text("使用") } },
                )
            }
        }
        Text("在线词库", style = MaterialTheme.typography.titleMedium)
        LazyColumn(Modifier.weight(1f)) {
            items(decks) { d ->
                ListItem(
                    headlineContent = { Text(d.name) },
                    supportingContent = { Text("${d.words} 词 · ${d.variant}") },
                    trailingContent = { TextButton(onClick = { onDownload(d) }) { Text("下载") } },
                )
            }
        }
    }
}

@Composable
private fun MasteredTab(words: List<Candidate>, onRestore: (String) -> Unit) {
    if (words.isEmpty()) {
        Box(Modifier.fillMaxSize(), Alignment.Center) { Text("还没有已掌握的词", color = Color.Gray) }
        return
    }
    LazyColumn(Modifier.fillMaxSize().padding(16.dp)) {
        items(words) { w ->
            ListItem(
                headlineContent = { Text(w.w) },
                supportingContent = { Text(w.d) },
                trailingContent = { TextButton(onClick = { onRestore(w.wordId) }) { Text("恢复复习") } },
            )
        }
    }
}

@Composable
private fun SettingsTab(
    mirror: MirrorMode, interval: IntervalMode, recheck: Boolean, status: String,
    onMirror: (MirrorMode) -> Unit, onInterval: (IntervalMode) -> Unit,
    onRecheck: (Boolean) -> Unit, onTemplate: (String) -> Unit,
) {
    var template by remember { mutableStateOf("{word}\n{ph}\n{def}") }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text("词库镜像", style = MaterialTheme.typography.titleMedium)
        MirrorMode.entries.forEach { m ->
            Row(Modifier.fillMaxWidth().clickable { onMirror(m) }.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(m == mirror, onClick = { onMirror(m) })
                Text(m.name)
            }
        }
        Spacer(Modifier.height(16.dp))
        Text("复习间隔", style = MaterialTheme.typography.titleMedium)
        IntervalMode.entries.forEach { m ->
            Row(Modifier.fillMaxWidth().clickable { onInterval(m) }.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(m == interval, onClick = { onInterval(m) })
                Text(m.label)
            }
        }
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(recheck, onCheckedChange = onRecheck)
            Spacer(Modifier.width(8.dp))
            Text("掌握后 30 天保持性复测")
        }
        Spacer(Modifier.height(16.dp))
        Text("复制模板", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(
            value = template, onValueChange = { template = it; onTemplate(it) },
            modifier = Modifier.fillMaxWidth(), minLines = 3,
        )
        Text("可用占位符：{word} {ph} {def}")
        Spacer(Modifier.height(16.dp))
        Text("词库来源：ECDICT (MIT) · skywind3000/ECDICT", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
        Text(status, style = MaterialTheme.typography.bodySmall, color = Color.Gray)
    }
}
