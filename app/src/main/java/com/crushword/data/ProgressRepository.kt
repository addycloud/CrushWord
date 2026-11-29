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

    /** 当前间隔（V2 可配置策略）。重命名指标准间隔表，不改动 act() 的调用点。 */
    private suspend fun intervalFor(f: Int): Long {
        val base = Companion.intervalFor(f)
        return when (prefs.intervalMode.first()) {
            IntervalMode.RELAXED -> base * 2
            IntervalMode.INTENSIVE -> maxOf(60_000L, base / 2)
            else -> base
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

    /** 四向动作：LEFT -1 / RIGHT +1 / UP 掌握 / DOWN 陌生。 */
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
                val f = (progress.familiarity + 1).coerceAtMost(5)
                dao.upsertProgress(progress.copy(
                    familiarity = f,
                    status = "REVIEW",
                    dueAt = now + intervalFor(f),
                    updatedAt = now,
                ))
                dao.addLog(ReviewLog(0, currentId, "RIGHT", now, prefs.deckId.first()))
            }
            "up" -> {
                dao.markMastered(currentId, now)
                dao.addLog(ReviewLog(0, currentId, "UP", now, prefs.deckId.first()))
            }
            "down" -> {
                dao.upsertProgress(progress.copy(
                    familiarity = 0,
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
            "down" -> "已标记陌生"
            else -> ""
        }
        claimNext(widgetId, sessionStart, now, feedback)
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

    /** 展示/打分时刷新 lastSeenSessionAt，让 f=0 的错题在本会话内可被重新抽到。 */
    suspend fun touchSeen(wordId: String, now: Long = System.currentTimeMillis()) {
        dao.progress(wordId)?.let { dao.upsertProgress(it.copy(lastSeenSessionAt = now)) }
    }

    /** 方案 E：按分类取一叠只读卡片。 */
    suspend fun browse(category: BrowseCategory, limit: Int = 8): List<Candidate> =
        dao.browseCards(prefs.deckId.first(), category.key, System.currentTimeMillis(), limit)

    /** V2 统计概览。 */
    suspend fun stats(): Stats {
        val counts = dao.actionCounts().associate { it.action to it.n }
        return Stats(
            mastered = dao.countMastered(),
            learning = dao.countLearning(),
            unknown = dao.countUnknown(),
            left = counts["LEFT"] ?: 0,
            right = counts["RIGHT"] ?: 0,
            up = counts["UP"] ?: 0,
            down = counts["DOWN"] ?: 0,
            undo = counts["UNDO"] ?: 0,
            recentDays = dao.recentReviewTimes().groupingBy {
                java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString()
            }.eachCount(),
        )
    }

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
