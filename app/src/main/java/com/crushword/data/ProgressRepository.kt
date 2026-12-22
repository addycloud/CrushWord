package com.crushword.data

import android.content.Context
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/** 一次打分动作的结果，供 widget 显示反馈文字。 */
data class ActionResult(
    val nextWord: Candidate?,
    val feedback: String,
    val canUndo: Boolean,
)

/** V2 统计概览。 */
data class Stats(
    val mastered: Int,
    val learning: Int,
    val unknown: Int,
    val left: Int,
    val right: Int,
    val up: Int,
    val down: Int,
    val undo: Int,
    val recentDays: Map<String, Int>,
    val todayReviews: Int = 0,
    val streakDays: Int = 0,
)

/**
 * 复习队列与四向动作的唯一入口。所有状态变更都在这里的事务 + 进程内互斥锁里完成。
 *
 * 锁粒度铁律：严格按"加锁 → 查库算新词 → 更新 widget_session → 释放锁 → 触发刷新"执行。
 * 绝不在 withLock 内调用 widget.update()（那是跨进程 Binder IPC，耗时不可控会卡住点击）。
 */
class ProgressRepository private constructor(private val context: Context) {

    private val dao = WordDatabase.get(context).wordDao()
    private val prefs = Preferences.get(context)
    private val mutex = Mutex()

    /**
     * 当前间隔（V2 可配置策略 + P2 自适应）。
     * 自适应开启时：没记住累计次数越多，间隔越短（最低压到 1/4），
     * 让反复出错的词更快回来复习；关闭时保持标准间隔表。
     */
    private suspend fun intervalFor(f: Int, missCount: Int = 0): Long {
        val base = Companion.intervalFor(f)
        val adaptive = if (prefs.adaptiveInterval.first() && missCount > 0) {
            val factor = (1f / (1f + missCount * 0.4f)).coerceAtLeast(0.25f)
            (base * factor).toLong().coerceAtLeast(60_000L)
        } else base
        return when (prefs.intervalMode.first()) {
            IntervalMode.RELAXED -> adaptive * 2
            IntervalMode.INTENSIVE -> maxOf(60_000L, adaptive / 2)
            else -> adaptive
        }
    }

    /** 变形词 JSON（V2 全屏页展示），形如 {p:was,d:been,i:being,3:is}。 */
    suspend fun exchangeOf(wordId: String): Map<String, String> {
        val raw = dao.exchanges(setOf(wordId)).firstOrNull()?.ex ?: return emptyMap()
        return try {
            val o = JSONObject(raw)
            o.keys().asSequence().associate { it to o.optString(it) }
        } catch (_: Exception) { emptyMap() }
    }

    private data class Snapshot(val f: Int, val status: String, val dueAt: Long, val cooldown: Long)

    /**
     * 打分动作（三按钮 + 一个兼容旧 PendingIntent 的动作）：
     * down=没记住（熟悉度 -1，允许负分，累计负面点数）/ right=熟悉 +1 / up=已掌握。
     * left 为旧版"生疏"按钮的兼容入口，保留原 -1 语义（界面已不再提供该按钮）。
     */
    suspend fun act(widgetId: Int, action: String): ActionResult = mutex.withLock {
        val now = System.currentTimeMillis()
        val sessionStart = prefs.touchSession(now)
        // 当前卡以 widget_session 的权威占位为准，不把单词写死进 PendingIntent
        val currentId = dao.session(widgetId)?.wordId
        if (currentId == null) return@withLock claimNext(widgetId, sessionStart, now, "已就绪")

        val progress = dao.progress(currentId) ?: return@withLock claimNext(widgetId, sessionStart, now, "已就绪")
        val before = Snapshot(progress.familiarity, progress.status, progress.dueAt, progress.cooldownUntil)

        when (action) {
            "left" -> {
                val f = (progress.familiarity - 1).coerceAtLeast(0)
                dao.upsertProgress(progress.copy(
                    familiarity = f,
                    status = if (f == 0) "LEARNING" else "REVIEW",
                    dueAt = now + intervalFor(f),
                    updatedAt = now,
                ))
                dao.addLog(ReviewLog(0, currentId, "LEFT", now, prefs.deckId.first()))
            }
            "right" -> {
                // 熟悉 +1：从负数恢复时也走 +1，上限 5；自适应间隔按未清的负面点数缩短
                val f = (progress.familiarity + 1).coerceAtMost(5)
                dao.upsertProgress(progress.copy(
                    familiarity = f,
                    status = "REVIEW",
                    dueAt = now + intervalFor(f, progress.missCount),
                    updatedAt = now,
                ))
                dao.addLog(ReviewLog(0, currentId, "RIGHT", now, prefs.deckId.first()))
            }
            "up" -> {
                dao.markMastered(currentId, now)
                // 已掌握：清零累计负面点数，自动移出陌生词列表
                dao.progress(currentId)?.let { dao.upsertProgress(it.copy(missCount = 0)) }
                dao.addLog(ReviewLog(0, currentId, "UP", now, prefs.deckId.first()))
            }
            "down" -> {
                // 没记住：熟悉度 -1（允许负分，下限 -5）+ 累计负面点数；>=3 进陌生词列表
                val f = (progress.familiarity - 1).coerceAtLeast(-5)
                dao.upsertProgress(progress.copy(
                    familiarity = f,
                    missCount = progress.missCount + 1,
                    status = "LEARNING",
                    dueAt = now + TEN_MIN,
                    cooldownUntil = now + THREE_MIN,
                    updatedAt = now,
                ))
                dao.addLog(ReviewLog(0, currentId, "DOWN", now, prefs.deckId.first()))
            }
            "copy", "speak" -> {
                // 不改状态，由桥接 Activity 处理
                return@withLock ActionResult(null, "", false)
            }
            else -> return@withLock claimNext(widgetId, sessionStart, now, "")
        }

        // 写撤销快照（±1 / 陌生 / 掌握统一写，成本很低）
        dao.putUndo(UndoSnapshot(
            widgetId, currentId, before.f, before.status, before.dueAt, before.cooldown, now,
        ))
        val feedback = when (action) {
            "left" -> "熟悉度 -1"
            "right" -> "熟悉度 +1"
            "up" -> "已掌握"
            "down" -> "没记住 · 熟悉度 -1"
            else -> ""
        }
        claimNext(widgetId, sessionStart, now, feedback)
    }

    /**
     * 速览页「快速勾选已掌握」：按 wordId 直接标记，不碰 widget_session、不推进刷词队列。
     * 语义与 act(widgetId, "up") 一致（清负面点数 + 记 UP 流水），只是不切词。
     */
    suspend fun masterWord(wordId: String): Boolean = mutex.withLock {
        val now = System.currentTimeMillis()
        if (dao.progress(wordId) == null) return@withLock false
        dao.markMastered(wordId, now)
        // 已掌握：清零累计负面点数，自动移出陌生词列表
        dao.progress(wordId)?.let { dao.upsertProgress(it.copy(missCount = 0)) }
        dao.addLog(ReviewLog(0, wordId, "UP", now, prefs.deckId.first()))
        true
    }

    /** 撤销：恢复进度 + currentWordId 回指 + 清 recentIds，全在同一把锁里。 */
    suspend fun undo(widgetId: Int): ActionResult = mutex.withLock {
        val now = System.currentTimeMillis()
        val snap = dao.undo(widgetId)
        if (snap == null || now - snap.at > UNDO_WINDOW_MS) {
            return@withLock ActionResult(currentCard(widgetId), "撤销已过期", false)
        }
        dao.upsertProgress(WordProgress(
            wordId = snap.wordId,
            familiarity = snap.prevFamiliarity,
            status = snap.prevStatus,
            dueAt = snap.prevDueAt,
            cooldownUntil = snap.prevCooldownUntil,
            updatedAt = now,
            // 快照不含 starred/missCount；保留现有重点标记与负面点数不被撤销清掉
            starred = dao.progress(snap.wordId)?.starred ?: 0,
            missCount = dao.progress(snap.wordId)?.missCount ?: 0,
        ))
        dao.upsertSession(WidgetSession(widgetId, snap.wordId, now))
        prefs.removeRecent(snap.wordId)
        dao.clearUndo(widgetId)
        dao.addLog(ReviewLog(0, snap.wordId, "UNDO", now, prefs.deckId.first()))
        ActionResult(currentCard(widgetId), "已撤销", false)
    }

    /** 在锁内"先占位再返回"：排除集合 = recentIds ∪ 所有活跃 widget 的 currentWordId。 */
    private suspend fun claimNext(widgetId: Int, sessionStart: Long, now: Long, feedback: String): ActionResult {
        val recent = prefs.recentIds.first()
        val occupied = dao.allSessions().map { it.wordId }.toSet()
        val exclude = recent + occupied
        val deckId = prefs.deckId.first()

        val candidates = dao.queryCandidates(deckId, now, sessionStart, exclude, BATCH)
            // 兜底 1：放宽冷却/排除/会话
            .ifEmpty { dao.queryFallback(deckId, BATCH) }
        if (candidates.isEmpty()) {
            return ActionResult(null, "全部掌握或词库为空", false)
        }

        // 优先 f=0 且本会话出现过的错题，但每批最多 2 条，避免挤掉全部新词
        val wrong = candidates.filter { it.familiarity == 0 && it.status == "LEARNING" }.take(2)
        val pool = if (wrong.isNotEmpty()) wrong + candidates.filterNot { it.wordId in wrong.map { w -> w.wordId } }
                   else candidates
        // 优先随机取一条而非总取队首，避免同一批里反复拿第一张
        val next = pool.first()

        dao.upsertSession(WidgetSession(widgetId, next.wordId, now))
        prefs.pushRecent(next.wordId)
        return ActionResult(next, feedback, true)
    }

    /** 当前展示卡（不推进队列）：从 widget_session 读，回退到队首。 */
    suspend fun currentCard(widgetId: Int): Candidate? {
        val now = System.currentTimeMillis()
        val sessionStart = prefs.touchSession(now)
        val currentId = dao.session(widgetId)?.wordId
        if (currentId != null) {
            dao.queryCandidates(
                prefs.deckId.first(), now, sessionStart, setOf(currentId), BATCH,
            ).firstOrNull { it.wordId == currentId }?.let { return it }
            // 直接按 wordId 取（跨词书切换后可能不在当前 deck）
            return byWordId(currentId)
        }
        return claimNextQuiet(widgetId, sessionStart, now)
    }

    private suspend fun claimNextQuiet(widgetId: Int, sessionStart: Long, now: Long): Candidate? {
        val recent = prefs.recentIds.first()
        val occupied = dao.allSessions().map { it.wordId }.toSet()
        val deckId = prefs.deckId.first()
        val candidates = dao.queryCandidates(deckId, now, sessionStart, recent + occupied, BATCH)
            .ifEmpty { dao.queryFallback(deckId, BATCH) }
        val next = candidates.firstOrNull() ?: return null
        dao.upsertSession(WidgetSession(widgetId, next.wordId, now))
        prefs.pushRecent(next.wordId)
        return next
    }

    private suspend fun byWordId(wordId: String): Candidate? = dao.candidateById(wordId)

    /** 按 wordId 取卡，供速览组件的发音/复制动作使用（不写任何状态）。 */
    suspend fun cardById(wordId: String): Candidate? = dao.candidateById(wordId)

    // ---------- 重点词（⭐） ----------

    /** 切换重点标记，返回切换后的状态（true = 已标）。 */
    suspend fun toggleStar(wordId: String): Boolean {
        val cur = dao.starredOf(wordId) ?: 0
        val next = if (cur == 1) 0 else 1
        dao.setStarred(wordId, next, System.currentTimeMillis())
        return next == 1
    }

    suspend fun isStarred(wordId: String): Boolean = dao.starredOf(wordId) == 1

    suspend fun starredWords(): List<Candidate> = dao.starredWords()

    // ---------- 陌生词（累计"没记住">=3） ----------

    /** 陌生词列表（按负面点数降序）。 */
    suspend fun unfamiliarWords(): List<Candidate> = dao.unfamiliarWords(UNFAMILIAR_THRESHOLD)

    /** 某词的"没记住"累计次数，供卡片显示负面点数。 */
    suspend fun missCountOf(wordId: String): Int = dao.missCountOf(wordId) ?: 0

    /** 从陌生词列表移出：清零负面点数、熟悉度不再为负。 */
    suspend fun resetMiss(wordId: String) {
        dao.resetMiss(wordId, System.currentTimeMillis())
    }

    /** 默写测试答对：对指定词熟悉 +1（不推进刷词队列、不写撤销快照）。 */
    suspend fun rightWord(wordId: String) = mutex.withLock {
        val p = dao.progress(wordId) ?: return@withLock
        val now = System.currentTimeMillis()
        val f = (p.familiarity + 1).coerceAtMost(5)
        dao.upsertProgress(p.copy(
            familiarity = f,
            status = "REVIEW",
            dueAt = now + intervalFor(f, p.missCount),
            updatedAt = now,
        ))
        dao.addLog(ReviewLog(0, wordId, "RIGHT", now, prefs.deckId.first()))
    }

    /** 把指定词设为某 widget 的当前卡（小组件点进来时定位到那张词卡）。 */
    suspend fun focusCard(widgetId: Int, wordId: String): Candidate? {
        val card = dao.candidateById(wordId) ?: return null
        dao.upsertSession(WidgetSession(widgetId, wordId, System.currentTimeMillis()))
        return card
    }

    /** 展示/打分时刷新 lastSeenSessionAt，让 f=0 的错题在本会话内可被重新抽到。 */
    suspend fun touchSeen(wordId: String, now: Long = System.currentTimeMillis()) {
        dao.progress(wordId)?.let { dao.upsertProgress(it.copy(lastSeenSessionAt = now)) }
    }

    /** 方案 E：按分类取一叠只读卡片。ALL = 整本词书，避免只有几张卡反复循环。 */
    suspend fun browse(category: BrowseCategory, limit: Int = BROWSE_LIMIT): List<Candidate> {
        val deckId = prefs.deckId.first()
        return if (category == BrowseCategory.ALL) {
            dao.browseAllCards(deckId, limit)
        } else {
            dao.browseCards(deckId, category.key, System.currentTimeMillis(), limit)
        }
    }

    /** 按序号取单张浏览卡（速览小组件用，每次只查 1 条）。 */
    suspend fun browseCardAt(category: BrowseCategory, index: Int): Candidate? {
        val deckId = prefs.deckId.first()
        return dao.browseCardAt(deckId, category.key, System.currentTimeMillis(), index)
    }

    /** 浏览集合总数。 */
    suspend fun browseCount(category: BrowseCategory): Int {
        val deckId = prefs.deckId.first()
        return dao.browseCount(deckId, category.key, System.currentTimeMillis())
    }

    /** V2 统计概览（含今日打卡 / 连续天数）。 */
    suspend fun stats(): Stats {
        val counts = dao.actionCounts().associate { it.action to it.n }
        val zone = java.time.ZoneId.systemDefault()
        val today = java.time.LocalDate.now(zone)
        val todayStart = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val times = dao.reviewTimesSince(
            today.minusDays(60).atStartOfDay(zone).toInstant().toEpochMilli(),
        )
        val byDay = times.map {
            java.time.Instant.ofEpochMilli(it).atZone(zone).toLocalDate()
        }.toSet()
        // 连续天数：从今天往前数，今天没打分则从昨天算起（今天还没开始不算断签）
        var cursor = if (byDay.contains(today)) today else today.minusDays(1)
        var streak = 0
        while (byDay.contains(cursor) && streak < 365) {
            streak++
            cursor = cursor.minusDays(1)
        }
        return Stats(
            mastered = dao.countMastered(),
            learning = dao.countLearning(),
            unknown = dao.countUnknown(),
            left = counts["LEFT"] ?: 0,
            right = counts["RIGHT"] ?: 0,
            up = counts["UP"] ?: 0,
            down = counts["DOWN"] ?: 0,
            undo = counts["UNDO"] ?: 0,
            recentDays = times.filter { it >= today.minusDays(6).atStartOfDay(zone).toInstant().toEpochMilli() }
                .groupingBy {
                    java.time.Instant.ofEpochMilli(it).atZone(zone).toLocalDate().toString()
                }.eachCount(),
            todayReviews = times.count { it >= todayStart },
            streakDays = streak,
        )
    }

    /** 当前词书已掌握数（词库进度条）。 */
    suspend fun masteredInDeck(deckId: String): Int = dao.masteredInDeck(deckId)

    /** 按选中的熟悉度档位导出单词（一行一个，纯单词无释义）。 */
    suspend fun exportWords(bands: Set<FamiliarityBand>): List<String> {
        if (bands.isEmpty()) return emptyList()
        fun on(b: FamiliarityBand) = if (bands.contains(b)) 1 else 0
        return dao.exportWordsByFamiliarity(
            miss = on(FamiliarityBand.MISS),
            unknown = on(FamiliarityBand.UNKNOWN),
            weak = on(FamiliarityBand.WEAK),
            familiar = on(FamiliarityBand.FAMILIAR),
            mastered = on(FamiliarityBand.MASTERED),
        )
    }

    // ---------- 造句佳句沉淀 ----------

    suspend fun saveNote(word: String, sentence: String, feedback: String, wordId: String = "") {
        dao.addNote(SentenceNote(
            wordId = wordId, word = word, sentence = sentence,
            feedback = feedback, at = System.currentTimeMillis(),
        ))
    }

    suspend fun notes(): List<SentenceNote> = dao.notes()

    suspend fun deleteNote(id: Long) = dao.deleteNote(id)

    /** 掌握后 30 天保持性复测：把到期已掌握词恢复为 REVIEW（V2 可关）。 */
    suspend fun recheckMastered(now: Long): Int {
        var n = 0
        dao.masteredWords(1000).forEach {
            val p = dao.progress(it.wordId) ?: return@forEach
            if (now - p.updatedAt > MASTERED_RECHECK_MS) {
                dao.restoreFromMastered(it.wordId, now)
                n++
            }
        }
        return n
    }

    companion object {
        private const val TEN_MIN = 10L * 60 * 1000
        private const val THREE_MIN = 3L * 60 * 1000
        private const val UNDO_WINDOW_MS = 5_000L
        private const val MASTERED_RECHECK_MS = 30L * 24 * 60 * 60 * 1000
        private const val BATCH = 10
        /** 累计"没记住"达到该次数即进入陌生词列表。 */
        const val UNFAMILIAR_THRESHOLD = 3
        /** 速览上限：StackView 的 RemoteViewsService 一次装载过多会卡在"正在加载"，
         *  取一个流畅上限（高频词优先，dw.i 升序）。App 内速览页同样受此约束。 */
        const val BROWSE_LIMIT = 2_000
        private val INTERVALS = longArrayOf(
            TEN_MIN,                 // 0 → 10 分钟
            1L * 24 * 3600_000,      // 1 → 1 天
            3L * 24 * 3600_000,      // 2 → 3 天
            7L * 24 * 3600_000,      // 3 → 7 天
            15L * 24 * 3600_000,     // 4 → 15 天
            30L * 24 * 3600_000,     // 5 → 30 天
        )
        fun intervalFor(f: Int) = INTERVALS[f.coerceIn(0, 5)]

        @Volatile
        private var INSTANCE: ProgressRepository? = null
        fun get(context: Context): ProgressRepository = INSTANCE ?: synchronized(this) {
            INSTANCE ?: ProgressRepository(context.applicationContext).also { INSTANCE = it }
        }
    }
}
