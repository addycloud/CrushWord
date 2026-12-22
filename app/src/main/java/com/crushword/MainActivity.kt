package com.crushword

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import com.crushword.data.*
import com.crushword.ui.settings.StatsScreen
import com.crushword.ui.settings.WidgetManageScreen
import com.crushword.ui.study.StudyCardScreen
import com.crushword.widget.CrushWordWidgetReceiver
import com.crushword.widget.browse.StackBrowseProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {

    private var importResult by mutableStateOf("")
    private var browseWordId by mutableStateOf<String?>(null)
    private var browseCategory by mutableStateOf<String?>(null)
    private var studyWordId by mutableStateOf<String?>(null)
    private var targetTab by mutableIntStateOf(1)
    private var browseRequestSeq by mutableLongStateOf(0L)
    private var exportCount by mutableIntStateOf(0)

    // SAF 导出：先让用户选保存位置，再把单词写入 txt（一行一个，无释义）
    private var pendingExport by mutableStateOf<List<String>>(emptyList())
    private val createExport = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri != null) {
            val text = pendingExport.joinToString("\n")
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                    withContext(Dispatchers.Main) { exportCount = pendingExport.size }
                } catch (_: Exception) {
                    withContext(Dispatchers.Main) { exportCount = -1 }
                }
            }
        }
    }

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
        consumeBrowseIntent(intent)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                MainScreen(
                    onImport = { deck, onProgress -> importDeck(deck, onProgress) },
                    onPickJsonl = { pickJsonl.launch("*/*") },
                    importResult = importResult,
                    browseWordId = browseWordId,
                    browseCategory = browseCategory,
                    studyWordId = studyWordId,
                    targetTab = targetTab,
                    browseRequestSeq = browseRequestSeq,
                    exportCount = exportCount,
                    onExport = { bands ->
                        lifecycleScope.launch {
                            val words = ProgressRepository.get(this@MainActivity).exportWords(bands)
                            pendingExport = words
                            val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmm", Locale.getDefault()).format(Date())
                            createExport.launch("crushword-words-$stamp.txt")
                        }
                    },
                )
            }
        }
    }

    /** singleTop：已在栈顶时小组件点击走 onNewIntent，必须在这里也接收跳转参数。 */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        consumeBrowseIntent(intent)
    }

    private fun consumeBrowseIntent(incoming: Intent?) {
        if (incoming?.getBooleanExtra(EXTRA_OPEN_BROWSE, false) != true) return
        browseWordId = incoming.getStringExtra(EXTRA_BROWSE_WORD_ID)
        browseCategory = incoming.getStringExtra(EXTRA_BROWSE_CATEGORY)
        targetTab = if (incoming.getStringExtra(EXTRA_TARGET) == "study") 0 else 1
        // 刷词页也需要定位词：小组件点进来时把该词设为首页当前卡。
        studyWordId = if (targetTab == 0) incoming.getStringExtra(EXTRA_BROWSE_WORD_ID) else null
        browseRequestSeq += 1
        // 消费掉，避免旋转屏幕后再次误触发跳转
        incoming.removeExtra(EXTRA_OPEN_BROWSE)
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
                    // 导入 0 词说明词书数据有问题，绝不能切过去导致全空
                    if (count > 0) prefs.setDeckId(deck.id)
                    refreshWidgets()
                    onProgress(if (count > 0) "已导入 $count 词" else "导入失败：词书解析为 0 词")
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
            CrushWordWidgetReceiver.refreshAll(this@MainActivity)
            StackBrowseProvider.refreshAll(this@MainActivity)
        }
    }

    companion object {
        /** 首页刷题用的虚拟 widgetId，与桌面实例和全屏 StudyActivity 隔离。 */
        const val APP_STUDY_WIDGET_ID = 2_000_000
        const val EXTRA_OPEN_BROWSE = "open_browse"
        const val EXTRA_BROWSE_WORD_ID = "browse_word_id"
        const val EXTRA_BROWSE_CATEGORY = "browse_category"
        const val EXTRA_TARGET = "browse_target"   // study=刷词页, browse=速览页
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainScreen(
    onImport: (DeckDownloader.DeckFile, (String) -> Unit) -> Unit,
    onPickJsonl: () -> Unit,
    importResult: String,
    browseWordId: String?,
    browseCategory: String?,
    studyWordId: String?,
    targetTab: Int,
    browseRequestSeq: Long,
    exportCount: Int = 0,
    onExport: (Set<FamiliarityBand>) -> Unit = {},
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf("") }
    var decks by remember { mutableStateOf<List<DeckDownloader.DeckFile>>(emptyList()) }
    var installed by remember { mutableStateOf<List<DeckMeta>>(emptyList()) }
    var mastered by remember { mutableStateOf<List<Candidate>>(emptyList()) }
    var starredWords by remember { mutableStateOf<List<Candidate>>(emptyList()) }
    var unfamiliarWords by remember { mutableStateOf<List<Candidate>>(emptyList()) }
    var mirror by remember { mutableStateOf(MirrorMode.AUTO) }
    var interval by remember { mutableStateOf(IntervalMode.STANDARD) }
    var recheck by remember { mutableStateOf(true) }
    var autoSpeak by remember { mutableStateOf(false) }
    var dailyGoal by remember { mutableIntStateOf(20) }
    var adaptiveInterval by remember { mutableStateOf(true) }
    var deckMastered by remember { mutableIntStateOf(0) }
    var stats by remember { mutableStateOf<Stats?>(null) }
    var currentDeck by remember { mutableStateOf("") }
    var downloadingDeck by remember { mutableStateOf<String?>(null) }
    // 速览页状态提升到主页面：切 Tab 离开再回来时保留滚动位置/分类/模式。
    val browseUi = remember { BrowseUiState() }
    var browseRefreshSeq by remember { mutableIntStateOf(0) }
    // 速览点词 → 刷词页定位：用递增 seq 保证重复点同一词也能重新聚焦。
    var studyJump by remember { mutableStateOf<Pair<String, Long>?>(null) }
    var jumpSeq by remember { mutableLongStateOf(0L) }

    fun refreshMeta() {
        scope.launch {
            val dao = WordDatabase.get(ctx).wordDao()
            installed = dao.allDeckMeta()
            mastered = DeckRepository.get(ctx).masteredWords()
            starredWords = ProgressRepository.get(ctx).starredWords()
            unfamiliarWords = ProgressRepository.get(ctx).unfamiliarWords()
            currentDeck = Preferences.get(ctx).deckId.first()
            mirror = Preferences.get(ctx).mirrorMode.first()
            interval = Preferences.get(ctx).intervalMode.first()
            recheck = Preferences.get(ctx).recheckEnabled.first()
            autoSpeak = Preferences.get(ctx).widgetAutoSpeak.first()
            dailyGoal = Preferences.get(ctx).dailyGoal.first()
            adaptiveInterval = Preferences.get(ctx).adaptiveInterval.first()
            deckMastered = ProgressRepository.get(ctx).masteredInDeck(currentDeck)
            stats = ProgressRepository.get(ctx).stats()
        }
    }
    LaunchedEffect(Unit) { refreshMeta() }

    // 小组件卡片点击：seq 递增保证重复点同一词也能重新定位并切到目标页
    LaunchedEffect(browseRequestSeq) {
        if (browseRequestSeq > 0L) tab = targetTab
    }

    val tabs = listOf("刷词", "速览", "造句", "词库", "已掌握", "重点", "陌生", "默写", "小组件", "统计", "设置")
    // 底部只放 4 个高频页面；次级页面收进右上角「更多」，无需横向滑动。
    val primaryTabs = listOf(0, 1, 2, 3)
    val primaryIcons = listOf("🏠", "📖", "✍️", "📚")
    var moreExpanded by remember { mutableStateOf(false) }

    fun goTo(i: Int) {
        tab = i
        if (i == 1) browseRefreshSeq++ else if (i == 0) studyJump = null
        refreshMeta()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("CrushWord") },
                actions = {
                    TextButton(onClick = { moreExpanded = true }) { Text("更多 ▾") }
                    DropdownMenu(
                        expanded = moreExpanded,
                        onDismissRequest = { moreExpanded = false },
                    ) {
                        (4..10).forEach { i ->
                            DropdownMenuItem(
                                text = { Text(tabs[i]) },
                                onClick = { moreExpanded = false; goTo(i) },
                            )
                        }
                    }
                },
            )
        },
        bottomBar = {
            NavigationBar {
                primaryTabs.forEachIndexed { idx, i ->
                    NavigationBarItem(
                        selected = tab == i,
                        onClick = { goTo(i) },
                        icon = { Text(primaryIcons[idx], fontSize = 19.sp) },
                        label = { Text(tabs[i]) },
                    )
                }
            }
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            when (tab) {
                0 -> HomeStudyTab(
                    focusWordId = studyJump?.first ?: studyWordId,
                    focusSeq = studyJump?.second ?: browseRequestSeq,
                    todayReviews = stats?.todayReviews ?: -1,
                    dailyGoal = dailyGoal,
                )
                1 -> BrowseTab(
                    ui = browseUi,
                    targetWordId = browseWordId,
                    targetCategoryKey = browseCategory,
                    requestSeq = browseRequestSeq,
                    refreshSeq = browseRefreshSeq,
                    onOpenInStudy = { wordId ->
                        jumpSeq += 1
                        studyJump = wordId to jumpSeq
                        tab = 0
                    },
                    onMasteredChanged = { refreshMeta() },
                )
                2 -> com.crushword.ui.sentence.SentenceScreen()
                3 -> DeckTab(
                    decks, installed, currentDeck, deckMastered, status, importResult, downloadingDeck,
                    onFetch = {
                        scope.launch {
                            status = "获取词库列表…"
                            when (val r = DeckDownloader.get(ctx).fetchManifest(DeckDownloader.DEFAULT_MANIFEST_GITHUB)) {
                                is DeckDownloader.Result.Ok -> { decks = r.value; status = "共 ${r.value.size} 本" }
                                is DeckDownloader.Result.Err -> status = "获取失败：${r.msg}"
                            }
                        }
                    },
                    onDownload = { deck ->
                        downloadingDeck = deck.id
                        onImport(deck) { s ->
                            status = s
                            if (s.startsWith("已导入") || s.contains("失败") || s.contains("登录页")) {
                                downloadingDeck = null
                                refreshMeta()
                            }
                        }
                    },
                    onUse = { id ->
                        scope.launch {
                            // 只允许切到数据完好的词书（deck_word 里有词），防止切到空壳
                            val n = WordDatabase.get(ctx).wordDao().deckWordCount(id)
                            if (n > 0) {
                                Preferences.get(ctx).setDeckId(id)
                                status = ""
                            } else {
                                status = "该词书数据缺失，请删除后重新下载"
                            }
                            refreshMeta()
                            CrushWordWidgetReceiver.refreshAll(ctx)
                            StackBrowseProvider.refreshAll(ctx)
                        }
                    },
                    onDelete = { id ->
                        scope.launch {
                            DeckRepository.get(ctx).deleteDeck(id)
                            // 删的是当前词书：回退到另一本已装词书，一本不剩就重导内置
                            if (Preferences.get(ctx).deckId.first() == id) {
                                val next = WordDatabase.get(ctx).wordDao().allDeckMeta().firstOrNull()?.deckId
                                if (next != null) {
                                    Preferences.get(ctx).setDeckId(next)
                                } else {
                                    DeckRepository.get(ctx).importBuiltinIfNeeded()
                                }
                            }
                            refreshMeta()
                            CrushWordWidgetReceiver.refreshAll(ctx)
                            StackBrowseProvider.refreshAll(ctx)
                        }
                    },
                    onPickJsonl = onPickJsonl,
                )
                4 -> MasteredTab(mastered, onRestore = { id ->
                    scope.launch { DeckRepository.get(ctx).restore(id); refreshMeta() }
                })
                5 -> StarredTab(
                    words = starredWords,
                    onUnstar = { id ->
                        scope.launch {
                            ProgressRepository.get(ctx).toggleStar(id)
                            refreshMeta()
                            CrushWordWidgetReceiver.refreshAll(ctx)
                        }
                    },
                )
                6 -> UnfamiliarTab(
                    words = unfamiliarWords,
                    onReset = { id ->
                        scope.launch {
                            ProgressRepository.get(ctx).resetMiss(id)
                            refreshMeta()
                            CrushWordWidgetReceiver.refreshAll(ctx)
                        }
                    },
                )
                7 -> com.crushword.ui.study.RecallScreen()
                8 -> WidgetManageScreen()
                9 -> StatsScreen(stats, dailyGoal, exportCount, onExport)
                10 -> SettingsTab(
                    mirror, interval, recheck, autoSpeak, status,
                    dailyGoal, adaptiveInterval,
                    onMirror = { m -> scope.launch { Preferences.get(ctx).setMirror(m); mirror = m } },
                    onInterval = { v -> scope.launch { Preferences.get(ctx).setIntervalMode(v); interval = v } },
                    onRecheck = { on -> scope.launch { Preferences.get(ctx).setRecheckEnabled(on); recheck = on } },
                    onAutoSpeak = { on -> scope.launch { Preferences.get(ctx).setWidgetAutoSpeak(on); autoSpeak = on } },
                    onDailyGoal = { g -> scope.launch { Preferences.get(ctx).setDailyGoal(g); dailyGoal = g } },
                    onAdaptiveInterval = { on -> scope.launch { Preferences.get(ctx).setAdaptiveInterval(on); adaptiveInterval = on } },
                    onTemplate = { t -> scope.launch { Preferences.get(ctx).setCopyTemplate(t) } },
                )
            }
        }
    }
}

/** 首页：与桌面打分小组件同语义的四向滑动刷词。 */
@Composable
private fun HomeStudyTab(focusWordId: String?, focusSeq: Long, todayReviews: Int, dailyGoal: Int) {
    val ctx = LocalContext.current
    val repo = remember { ProgressRepository.get(ctx) }
    StudyCardScreen(
        repo = repo, widgetId = MainActivity.APP_STUDY_WIDGET_ID, title = "刷词",
        focusWordId = focusWordId, focusSeq = focusSeq,
        todayReviews = todayReviews, dailyGoal = dailyGoal,
    )
}

/** 速览页状态：由主页面持有，切 Tab 不丢失滚动位置与分类/模式。 */
private class BrowseUiState {
    var category by mutableStateOf(BrowseCategory.ALL)
    var cards by mutableStateOf<List<Candidate>>(emptyList())
    var index by mutableIntStateOf(0)
    var listMode by mutableStateOf(true)      // true=滚动列表，false=单卡
    var loading by mutableStateOf(true)
    val listState = LazyListState()
}

/** 次页：与速览小组件一致的只读浏览，支持滚动/卡片双模式，点击词进入刷词页。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BrowseTab(
    ui: BrowseUiState,
    targetWordId: String?,
    targetCategoryKey: String?,
    requestSeq: Long,
    refreshSeq: Int,
    onOpenInStudy: (String) -> Unit,
    onMasteredChanged: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var direction by remember { mutableIntStateOf(1) }
    var lastSwipe by remember { mutableLongStateOf(0L) }

    // 单一加载入口：target 为空时普通加载；keepPosition 时按"当前可见词"回填位置（不丢滚动）。
    fun load(target: String?, keepPosition: Boolean = false) {
        scope.launch {
            val anchorId = if (keepPosition) {
                (ui.cards.getOrNull(ui.listState.firstVisibleItemIndex)
                    ?: ui.cards.getOrNull(ui.index))?.wordId
            } else null
            val firstIdx = ui.listState.firstVisibleItemIndex
            val firstOffset = ui.listState.firstVisibleItemScrollOffset
            ui.loading = true
            val repo = ProgressRepository.get(ctx)
            var list = repo.browse(ui.category)
            var found = if (target == null) 0 else list.indexOfFirst { it.wordId == target }
            if (target != null && found < 0) {
                val all = repo.browse(BrowseCategory.ALL)
                val allFound = all.indexOfFirst { it.wordId == target }
                if (allFound >= 0) { ui.category = BrowseCategory.ALL; list = all; found = allFound }
            }
            if (target != null && found < 0) {
                // 目标词已不在当前词库：单独取出来置顶展示，保证一定能看到那张卡
                val single = repo.cardById(target)
                if (single != null) { list = listOf(single); found = 0 }
            }
            ui.cards = list
            ui.index = if (found >= 0) found else 0
            ui.loading = false
            if (keepPosition) {
                // 在刷词页改过熟悉度后切回来：数据已重查，位置按词 ID 还原
                val pos = if (anchorId != null) list.indexOfFirst { it.wordId == anchorId } else -1
                if (pos >= 0) {
                    if (ui.listMode) ui.listState.scrollToItem(pos, 0) else ui.index = pos
                } else if (ui.listMode && list.isNotEmpty()) {
                    ui.listState.scrollToItem(firstIdx.coerceAtMost(list.lastIndex), firstOffset)
                }
            } else if (found >= 0 && ui.listMode) {
                ui.listState.scrollToItem(found, 0)
            }
        }
    }
    // 普通进入才走默认加载；带跳转参数时交给下面的 requestSeq 分支，避免两次加载竞态覆盖定位。
    LaunchedEffect(Unit) { if (requestSeq <= 0L && refreshSeq == 0) load(null) }

    // 小组件点击进来：先切到卡片所属分类，再按 wordId 精确定位。
    LaunchedEffect(requestSeq) {
        if (requestSeq <= 0L || targetWordId == null) return@LaunchedEffect
        ui.category = BrowseCategory.from(targetCategoryKey)
        load(targetWordId)
    }

    // 从刷词页切回来：静默重查数据（熟悉度变化立即体现），但保留原位置。
    LaunchedEffect(refreshSeq) {
        if (refreshSeq > 0) load(null, keepPosition = true)
    }

    fun step(delta: Int) {
        if (ui.cards.isEmpty()) return
        lastSwipe = System.currentTimeMillis()
        ui.index = ((ui.index + delta) % ui.cards.size + ui.cards.size) % ui.cards.size
    }

    /** 快速勾选已掌握：直接标记该词，列表原位刷新（保留滚动位置），并同步统计与桌面组件。 */
    fun master(wordId: String) {
        scope.launch {
            // 卡片模式：勾选后该词会移出当前分类，先记住它的下一张作为锚点，
            // 否则 keepPosition 会用 listState 的默认 0 定位，导致跳回第一张。
            val anchorId = if (!ui.listMode) {
                ui.cards.getOrNull(ui.index + 1)?.wordId
                    ?: ui.cards.getOrNull(ui.index - 1)?.wordId
            } else null
            val ok = ProgressRepository.get(ctx).masterWord(wordId)
            if (ok) {
                CrushWordWidgetReceiver.refreshAll(ctx)
                StackBrowseProvider.refreshAll(ctx)
                if (anchorId != null) {
                    // 卡片模式带锚点刷新：直接定位到相邻那张，避免回退到第一张
                    load(anchorId)
                } else {
                    load(null, keepPosition = true)
                }
                onMasteredChanged()
            }
        }
    }

    val currentCard = ui.cards.getOrNull(ui.index)
    var starred by remember(ui.index, currentCard?.wordId) {
        mutableStateOf(false)
    }
    // 切卡或换列表后重查星标状态
    LaunchedEffect(ui.index, currentCard?.wordId) {
        starred = currentCard?.let { ProgressRepository.get(ctx).isStarred(it.wordId) } ?: false
    }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text("速览 · 勾选 ✓ 快速标记已掌握；点击单词进入刷词页", style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            BrowseCategory.entries.forEach { c ->
                FilterChip(
                    selected = c == ui.category,
                    onClick = { ui.category = c; load(null) },
                    label = { Text(c.label) },
                )
                Spacer(Modifier.width(8.dp))
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            FilterChip(
                selected = ui.listMode,
                onClick = { ui.listMode = true },
                label = { Text("📋 滚动") },
            )
            Spacer(Modifier.width(8.dp))
            FilterChip(
                selected = !ui.listMode,
                onClick = { ui.listMode = false },
                label = { Text("🃏 卡片") },
            )
            Spacer(Modifier.width(16.dp))
            Text("${if (ui.cards.isEmpty()) 0 else ui.index + 1} / ${ui.cards.size}", style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
            when {
                ui.loading -> CircularProgressIndicator()
                ui.cards.isEmpty() -> Text("该分类暂无单词", color = Color.Gray)
                ui.listMode -> LazyColumn(
                    Modifier.fillMaxSize(),
                    state = ui.listState,
                ) {
                    items(ui.cards.size) { pos ->
                        BrowseListRow(
                            card = ui.cards[pos],
                            onClick = { onOpenInStudy(ui.cards[pos].wordId) },
                            onMastered = { master(ui.cards[pos].wordId) },
                        )
                        HorizontalDivider(color = Color(0xFF2A2F3B), thickness = 1.dp)
                    }
                }
                else -> {
                    // 快速连翻（距上次翻页 <300ms）跳过动画，保证连点/连甩不卡顿
                    val fast = System.currentTimeMillis() - lastSwipe < 300L
                    AnimatedContent(
                        targetState = ui.index,
                        transitionSpec = {
                            val slide = if (fast) snap<IntOffset>() else tween<IntOffset>(150)
                            val fade = if (fast) snap<Float>() else tween<Float>(150)
                            if (direction > 0) {
                                (slideInVertically(slide) { it / 3 } + fadeIn(fade)) togetherWith
                                    (slideOutVertically(slide) { -it / 3 } + fadeOut(fade))
                            } else {
                                (slideInVertically(slide) { -it / 3 } + fadeIn(fade)) togetherWith
                                    (slideOutVertically(slide) { it / 3 } + fadeOut(fade))
                            }
                        },
                        label = "browse_card",
                    ) { pos ->
                        val card = ui.cards.getOrNull(pos)
                        if (card != null) {
                            BrowseCard(
                                card = card,
                                modifier = Modifier
                                    // 点击单词卡 → 跳到刷词页定位该词（翻页用下方按钮或上下甩卡）
                                    .pointerInput(card.wordId) {
                                        detectTapGestures { onOpenInStudy(card.wordId) }
                                    }
                                    .pointerInput(Unit) {
                                        detectDragGestures { change, drag ->
                                            change.consume()
                                            val (dx, dy) = drag
                                            if (kotlin.math.abs(dy) >= kotlin.math.abs(dx) && kotlin.math.abs(dy) > 10) {
                                                val now = System.currentTimeMillis()
                                                if (now - lastSwipe < 150L) return@detectDragGestures
                                                lastSwipe = now
                                                direction = if (dy > 0) -1 else 1 // 上滑下一张，下滑上一张
                                                step(if (dy > 0) 1 else -1)
                                            }
                                        }
                                    },
                            )
                        }
                    }
                }
            }
        }
        if (!ui.listMode) {
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { direction = -1; step(-1) }) { Text("上一张") }
                Spacer(Modifier.width(12.dp))
                OutlinedButton(onClick = { direction = 1; step(1) }) { Text("下一张") }
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = {
                    currentCard?.let { com.crushword.study.TtsHolder.speakAsync(ctx, it.w, it.wordId) }
                }) { Text("🔊 发音") }
                Spacer(Modifier.width(12.dp))
                OutlinedButton(onClick = {
                    currentCard?.let { c ->
                        scope.launch {
                            starred = ProgressRepository.get(ctx).toggleStar(c.wordId)
                        }
                    }
                }) {
                    Text(if (starred) "★ 已标重点" else "☆ 标重点",
                        color = if (starred) Color(0xFFFFD166) else Color.Unspecified)
                }
                Spacer(Modifier.width(12.dp))
                OutlinedButton(onClick = { currentCard?.let { master(it.wordId) } }) {
                    Text("✓ 已掌握", color = Color(0xFF8FB0FF))
                }
            }
        }
    }
}

/** 速览列表模式的一行：勾选框 + 词 + 音标 + 释义；勾选 ✓ 即快速标记已掌握。 */
@Composable
private fun BrowseListRow(card: Candidate, onClick: () -> Unit, onMastered: () -> Unit) {
    val mastered = card.status == "MASTERED"
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)
            .clickable { onClick() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 勾选框是单向操作：勾上即已掌握；撤销请到「已掌握」Tab 恢复。
        Checkbox(
            checked = mastered,
            onCheckedChange = { checked -> if (checked && !mastered) onMastered() },
            modifier = Modifier.size(34.dp),
            colors = CheckboxDefaults.colors(checkedColor = Color(0xFF4338CA)),
        )
        Spacer(Modifier.width(4.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(card.w, color = Color.White,
                    fontSize = com.crushword.ui.WordFont.size(card.w, 20f, min = 14f).sp,
                    fontWeight = FontWeight.SemiBold)
                if (card.ph.isNotBlank()) {
                    Spacer(Modifier.width(8.dp))
                    Text(card.ph, color = Color(0xFF9AA4B8), fontSize = 12.sp)
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(
                card.d.replace('\n', ' '),
                color = Color(0xFFB9C2D0), fontSize = 13.sp, maxLines = 2,
            )
        }
        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            if (mastered) {
                Text("✓ 已掌握", color = Color(0xFF8FB0FF), fontSize = 11.sp)
            } else {
                Text(
                    "●".repeat(card.familiarity.coerceIn(0, 5)) + "○".repeat(5 - card.familiarity.coerceIn(0, 5)),
                    color = Color(0xFF8FB0FF), fontSize = 10.sp,
                )
            }
        }
    }
}

@Composable
private fun BrowseCard(card: Candidate, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier.fillMaxWidth(0.9f).height(300.dp),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF2A2F3B)),
    ) {
        Column(
            Modifier.fillMaxSize().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(card.w, color = Color.White,
                fontSize = com.crushword.ui.WordFont.size(card.w, 36f, min = 16f).sp,
                fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Text(card.ph, color = Color(0xFF9AA4B8), fontSize = 15.sp)
            Spacer(Modifier.height(16.dp))
            Text(card.d, color = Color(0xFFE6E9F0), fontSize = 17.sp, textAlign = TextAlign.Center, maxLines = 5)
            Spacer(Modifier.height(16.dp))
            Text(
                "浏览模式 · 不计入进度  " +
                    "●".repeat(card.familiarity.coerceIn(0, 5)) +
                    "○".repeat(5 - card.familiarity.coerceIn(0, 5)),
                color = Color(0xFF9AA4B8), fontSize = 12.sp,
            )
        }
    }
}

/** 词库页：当前使用 + 已安装 + 在线词库（自动加载、搜索过滤、下载进度、删除）。 */
@Composable
private fun DeckTab(
    decks: List<DeckDownloader.DeckFile>,
    installed: List<DeckMeta>,
    currentDeck: String,
    deckMastered: Int,
    status: String,
    importResult: String,
    downloadingDeck: String?,
    onFetch: () -> Unit,
    onDownload: (DeckDownloader.DeckFile) -> Unit,
    onUse: (String) -> Unit,
    onDelete: (String) -> Unit,
    onPickJsonl: () -> Unit,
) {
    // 进入页面自动拉取在线列表（只拉一次）
    LaunchedEffect(Unit) { if (decks.isEmpty()) onFetch() }

    var query by remember { mutableStateOf("") }
    var langFilter by remember { mutableStateOf("all") }
    var langMenuExpanded by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<DeckMeta?>(null) }
    val installedIds = remember(installed) { installed.map { it.deckId }.toSet() }
    // 语言下拉选项：全部 + 词库里实际存在的语种（避免横向滑动）
    val availableLangs = remember(decks) { listOf("all") + decks.map { it.lang }.distinct().sorted() }
    val filtered = remember(decks, query, langFilter) {
        decks.filter { d ->
            (langFilter == "all" || d.lang == langFilter) &&
                (query.isBlank() || d.name.contains(query, true) || d.id.contains(query, true))
        }
    }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        // 当前使用
        installed.firstOrNull { it.deckId == currentDeck }?.let { cur ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF24304A)),
            ) {
                Column(Modifier.padding(12.dp)) {
                    Text("当前使用", style = MaterialTheme.typography.labelSmall, color = Color(0xFF8FB0FF))
                    Spacer(Modifier.height(2.dp))
                    Text(cur.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    val pct = if (cur.words > 0) (deckMastered * 100 / cur.words) else 0
                    Text("已掌握 $deckMastered / ${cur.words} 词（$pct%）",
                        style = MaterialTheme.typography.bodySmall, color = Color(0xFF8FB0FF))
                    LinearProgressIndicator(
                        progress = { if (cur.words > 0) deckMastered.toFloat() / cur.words else 0f },
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp).height(6.dp),
                        color = Color(0xFF5B6DF5), trackColor = Color(0xFF3A4150),
                    )
                    Text("安装于 ${java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(cur.installedAt))}",
                        style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        // 搜索 + 自定义导入
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("搜索在线词库") },
                singleLine = true,
            )
            Spacer(Modifier.width(8.dp))
            OutlinedButton(onClick = onPickJsonl) { Text("导入文件") }
        }
        if (importResult.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(importResult, style = MaterialTheme.typography.bodySmall, color = Color(0xFF8BC48B))
        }
        if (status.isNotBlank()) {
            Text(status, style = MaterialTheme.typography.bodySmall, color = Color.Gray)
        }
        Spacer(Modifier.height(8.dp))

        // 语言筛选下拉：不横向滑动，一次点击切换语种
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("语言：", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
            Spacer(Modifier.width(4.dp))
            Box {
                OutlinedButton(onClick = { langMenuExpanded = true }) {
                    Text(if (langFilter == "all") "全部" else langFilter.uppercase())
                }
                DropdownMenu(expanded = langMenuExpanded, onDismissRequest = { langMenuExpanded = false }) {
                    availableLangs.forEach { code ->
                        DropdownMenuItem(
                            text = { Text(if (code == "all") "全部语言" else code.uppercase()) },
                            onClick = { langFilter = code; langMenuExpanded = false },
                        )
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            Text("${filtered.size} 本", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
        }
        Spacer(Modifier.height(8.dp))

        LazyColumn(Modifier.weight(1f)) {
            // 已安装
            if (installed.isNotEmpty()) {
                item {
                    Text("已安装（${installed.size}）", style = MaterialTheme.typography.titleSmall,
                        color = Color.Gray, modifier = Modifier.padding(vertical = 4.dp))
                }
                items(installed, key = { "inst_" + it.deckId }) { m ->
                    val isCurrent = m.deckId == currentDeck
                    ListItem(
                        headlineContent = {
                            Text(m.name + if (isCurrent) "  ✓ 使用中" else "",
                                color = if (isCurrent) Color(0xFF8FB0FF) else Color.Unspecified)
                        },
                        supportingContent = { Text("${m.words} 词") },
                        trailingContent = {
                            Row {
                                if (!isCurrent) TextButton(onClick = { onUse(m.deckId) }) { Text("使用") }
                                if (!isCurrent) TextButton(onClick = { confirmDelete = m }) {
                                    Text("删除", color = Color(0xFFE57373))
                                }
                            }
                        },
                    )
                }
            }
            // 在线词库
            item {
                Row(verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(top = 12.dp, bottom = 4.dp)) {
                    Text("在线词库", style = MaterialTheme.typography.titleSmall, color = Color.Gray)
                    Spacer(Modifier.width(8.dp))
                    TextButton(onClick = onFetch) { Text("刷新", style = MaterialTheme.typography.labelSmall) }
                }
            }
            if (decks.isEmpty()) {
                item {
                    Box(Modifier.fillMaxWidth().padding(24.dp), Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(24.dp))
                    }
                }
            } else if (filtered.isEmpty()) {
                item { Text("没有匹配的词库", color = Color.Gray, modifier = Modifier.padding(16.dp)) }
            }
            items(filtered, key = { "online_" + it.id }) { d ->
                val isInstalled = d.id in installedIds
                val isDownloading = downloadingDeck == d.id
                ListItem(
                    headlineContent = { Text(d.name) },
                    supportingContent = {
                        Text(buildString {
                            append("${d.words} 词")
                            if (d.source.isNotBlank()) append(" · ${d.source}")
                            if (d.license.isNotBlank()) append(" · ${d.license}")
                            if (isInstalled) append(" · 已安装")
                        })
                    },
                    trailingContent = {
                        when {
                            isDownloading -> Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(6.dp))
                                Text("下载中", style = MaterialTheme.typography.labelSmall)
                            }
                            isInstalled -> Text("✓", color = Color(0xFF8BC48B))
                            else -> TextButton(onClick = { onDownload(d) }) { Text("下载") }
                        }
                    },
                )
            }
        }
    }

    // 删除确认
    confirmDelete?.let { m ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("删除词书？") },
            text = { Text("将从设备移除「${m.name}」（${m.words} 词）。\n学习进度不会丢失（进度跨词书共享）。") },
            confirmButton = {
                TextButton(onClick = { onDelete(m.deckId); confirmDelete = null }) {
                    Text("删除", color = Color(0xFFE57373))
                }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun MasteredTab(words: List<Candidate>, onRestore: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(words, query) {
        if (query.isBlank()) words
        else words.filter { it.w.contains(query, true) || it.d.contains(query, true) }
    }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("搜索单词或释义") },
            singleLine = true,
            trailingIcon = {
                if (query.isNotEmpty()) TextButton(onClick = { query = "" }) { Text("清空") }
            },
        )
        Spacer(Modifier.height(4.dp))
        Text("共 ${filtered.size} 词", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
        if (filtered.isEmpty()) {
            Box(Modifier.fillMaxSize(), Alignment.Center) {
                Text(if (words.isEmpty()) "还没有已掌握的词" else "没有匹配的词", color = Color.Gray)
            }
            return@Column
        }
        LazyColumn {
            items(filtered) { w ->
                ListItem(
                    headlineContent = { Text(w.w) },
                    supportingContent = { Text(w.d, maxLines = 2) },
                    trailingContent = { TextButton(onClick = { onRestore(w.wordId) }) { Text("恢复复习") } },
                )
            }
        }
    }
}

/** 陌生词 Tab：累计没记住>=3 的词，列表 + 搜索 + 发音 + 移出（清零负面点数）。 */
@Composable
private fun UnfamiliarTab(words: List<Candidate>, onReset: (String) -> Unit) {
    val ctx = LocalContext.current
    var query by remember { mutableStateOf("") }
    val filtered = remember(words, query) {
        if (query.isBlank()) words
        else words.filter { it.w.contains(query, true) || it.d.contains(query, true) }
    }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("搜索单词或释义") },
            singleLine = true,
            trailingIcon = {
                if (query.isNotEmpty()) TextButton(onClick = { query = "" }) { Text("清空") }
            },
        )
        Spacer(Modifier.height(4.dp))
        Text("累计点 3 次「没记住」自动进入；共 ${filtered.size} 词",
            style = MaterialTheme.typography.bodySmall, color = Color.Gray)
        if (filtered.isEmpty()) {
            Box(Modifier.fillMaxSize(), Alignment.Center) {
                Text(
                    if (words.isEmpty()) "还没有陌生词：连续点 3 次「没记住」的词会出现在这里"
                    else "没有匹配的词",
                    color = Color.Gray,
                )
            }
            return@Column
        }
        LazyColumn {
            items(filtered) { w ->
                ListItem(
                    headlineContent = { Text(w.w) },
                    supportingContent = { Text(w.d, maxLines = 2) },
                    trailingContent = {
                        Row {
                            TextButton(onClick = {
                                com.crushword.study.TtsHolder.speakAsync(ctx, w.w, w.wordId)
                            }) { Text("🔊") }
                            TextButton(onClick = { onReset(w.wordId) }) { Text("移出") }
                        }
                    },
                )
            }
        }
    }
}

/** 重点词（⭐）Tab：列表 + 搜索 + 取消重点 + 发音。 */
@Composable
private fun StarredTab(words: List<Candidate>, onUnstar: (String) -> Unit) {
    val ctx = LocalContext.current
    var query by remember { mutableStateOf("") }
    val filtered = remember(words, query) {
        if (query.isBlank()) words
        else words.filter { it.w.contains(query, true) || it.d.contains(query, true) }
    }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("搜索单词或释义") },
            singleLine = true,
            trailingIcon = {
                if (query.isNotEmpty()) TextButton(onClick = { query = "" }) { Text("清空") }
            },
        )
        Spacer(Modifier.height(4.dp))
        Text("共 ${filtered.size} 词", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
        if (filtered.isEmpty()) {
            Box(Modifier.fillMaxSize(), Alignment.Center) {
                Text(
                    if (words.isEmpty()) "还没有重点词：刷词卡片或小组件里点 ⭐ 标记"
                    else "没有匹配的词",
                    color = Color.Gray,
                )
            }
            return@Column
        }
        LazyColumn {
            items(filtered) { w ->
                ListItem(
                    headlineContent = { Text(w.w) },
                    supportingContent = { Text(w.d, maxLines = 2) },
                    trailingContent = {
                        Row {
                            TextButton(onClick = {
                                com.crushword.study.TtsHolder.speakAsync(ctx, w.w, w.wordId)
                            }) { Text("🔊") }
                            TextButton(onClick = { onUnstar(w.wordId) }) { Text("取消") }
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun SettingsTab(
    mirror: MirrorMode, interval: IntervalMode, recheck: Boolean, autoSpeak: Boolean, status: String,
    dailyGoal: Int, adaptiveInterval: Boolean,
    onMirror: (MirrorMode) -> Unit, onInterval: (IntervalMode) -> Unit,
    onRecheck: (Boolean) -> Unit, onAutoSpeak: (Boolean) -> Unit,
    onDailyGoal: (Int) -> Unit, onAdaptiveInterval: (Boolean) -> Unit, onTemplate: (String) -> Unit,
) {
    var template by remember { mutableStateOf("{word}\n{ph}\n{def}") }
    // 设置项较多，必须可上下滚动，否则「复制模板」以下内容显示不全
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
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
        Text("每日目标", style = MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("$dailyGoal 词/天", style = MaterialTheme.typography.bodyMedium, color = Color(0xFF8FB0FF))
            Spacer(Modifier.weight(1f))
            OutlinedButton(onClick = { onDailyGoal((dailyGoal - 5).coerceAtLeast(5)) }) { Text("−5") }
            Spacer(Modifier.width(6.dp))
            OutlinedButton(onClick = { onDailyGoal((dailyGoal + 5).coerceAtMost(500)) }) { Text("+5") }
        }
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(adaptiveInterval, onCheckedChange = onAdaptiveInterval)
            Spacer(Modifier.width(8.dp))
            Column {
                Text("自适应复习间隔")
                Text("没记住的次数越多，间隔越短，让错题更快回来",
                    style = MaterialTheme.typography.bodySmall, color = Color.Gray)
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(recheck, onCheckedChange = onRecheck)
            Spacer(Modifier.width(8.dp))
            Text("掌握后 30 天保持性复测")
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(autoSpeak, onCheckedChange = onAutoSpeak)
            Spacer(Modifier.width(8.dp))
            Column {
                Text("打分小组件切词后自动发音")
                Text("打分换新词时自动朗读，默认关闭以避免打扰",
                    style = MaterialTheme.typography.bodySmall, color = Color.Gray)
            }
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
