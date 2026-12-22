package com.crushword.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction

/** 动作统计：某动作累计次数。 */
data class ActionCount(val action: String, val n: Int)

/** 变形词查询结果。 */
data class ExchangeRow(val wordId: String, val ex: String?)

/** 抽取结果：词条 + 进度，JOIN 出来一次拿全。 */
data class Candidate(
    val wordId: String,
    val w: String,
    val ph: String,
    val pos: String,
    val d: String,
    val familiarity: Int,
    val status: String,
    val dueAt: Long,
)

@Dao
interface WordDao {

    // ---------- 词库导入 ----------

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertEntries(entries: List<WordEntry>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDeckWords(words: List<DeckWord>)

    /**
     * 新词预置进度：INSERT OR IGNORE，已有进度不动。
     * 这样抽取时可用 INNER JOIN，不必 LEFT JOIN，也不会出现有词无进度的空卡。
     */
    @Query("""
        INSERT OR IGNORE INTO word_progress(wordId, familiarity, status, dueAt, cooldownUntil, lastSeenSessionAt, updatedAt, starred)
        SELECT dw.wordId, 0, 'LEARNING', dw.dueAtOrder, 0, 0, :now, 0
        FROM deck_word dw WHERE dw.deckId = :deckId
    """)
    suspend fun presetProgressForDeck(deckId: String, now: Long)

    /** 自愈：为所有已装词书补齐缺失的进度行（v3 迁移用，幂等）。 */
    @Query("""
        INSERT OR IGNORE INTO word_progress(wordId, familiarity, status, dueAt, cooldownUntil, lastSeenSessionAt, updatedAt, starred)
        SELECT dw.wordId, 0, 'LEARNING', dw.dueAtOrder, 0, 0, :now, 0
        FROM deck_word dw
    """)
    suspend fun presetProgressForAllDecks(now: Long)

    @Query("DELETE FROM deck_word WHERE deckId = :deckId")
    suspend fun clearDeckWords(deckId: String)

    @Query("DELETE FROM word_entry WHERE wordId NOT IN (SELECT wordId FROM deck_word)")
    suspend fun purgeOrphanEntries()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDeckMeta(meta: DeckMeta)

    @Query("SELECT * FROM deck_meta ORDER BY installedAt DESC")
    suspend fun allDeckMeta(): List<DeckMeta>

    @Query("SELECT * FROM deck_meta WHERE deckId = :deckId")
    suspend fun deckMeta(deckId: String): DeckMeta?

    @Query("DELETE FROM deck_meta WHERE deckId = :deckId")
    suspend fun deleteDeckMeta(deckId: String)

    @Query("SELECT COUNT(*) FROM deck_word WHERE deckId = :deckId")
    suspend fun deckWordCount(deckId: String): Int

    // ---------- 抽取查询（文档第 2 节：单条统一查询 + 两级兜底） ----------

    /**
     * 主查询：同时承担"当次错题优先"与"新词按 dueAt 出场"。
     * 关键点：ORDER BY CASE 之前必须先在 WHERE 里放宽 dueAt（f=0 且本会话出现过），
     * 否则未到期错题进不了结果集。recentIds 由调用方合并所有活跃 widget 的 currentWordId。
     */
    @Query("""
        SELECT e.wordId, e.w, e.ph, e.pos, e.d,
               p.familiarity, p.status, p.dueAt
        FROM deck_word dw
        JOIN word_entry e ON e.wordId = dw.wordId
        JOIN word_progress p ON p.wordId = dw.wordId
        WHERE dw.deckId = :deckId
          AND p.status != 'MASTERED'
          AND p.cooldownUntil <= :now
          AND p.wordId NOT IN (:excludeIds)
          AND (p.dueAt <= :now OR (p.familiarity = 0 AND p.lastSeenSessionAt >= :sessionStart))
        ORDER BY CASE
                   WHEN p.familiarity = 0 AND p.lastSeenSessionAt >= :sessionStart THEN 0
                   ELSE 1
                 END ASC,
                 p.dueAt ASC
        LIMIT :limit
    """)
    suspend fun queryCandidates(
        deckId: String,
        now: Long,
        sessionStart: Long,
        excludeIds: Set<String>,
        limit: Int,
    ): List<Candidate>

    /** 兜底 1：去掉冷却/排除/会话条件，只保留非掌握，按 dueAt 最小取。 */
    @Query("""
        SELECT e.wordId, e.w, e.ph, e.pos, e.d,
               p.familiarity, p.status, p.dueAt
        FROM deck_word dw
        JOIN word_entry e ON e.wordId = dw.wordId
        JOIN word_progress p ON p.wordId = dw.wordId
        WHERE dw.deckId = :deckId AND p.status != 'MASTERED'
        ORDER BY p.dueAt ASC LIMIT :limit
    """)
    suspend fun queryFallback(deckId: String, limit: Int): List<Candidate>

    // ---------- 进度读写 ----------

    @Query("SELECT * FROM word_progress WHERE wordId = :wordId")
    suspend fun progress(wordId: String): WordProgress?

    /** 按 wordId 直接取当前卡（跨词书切换后仍能显示）。 */
    @Query("""
        SELECT e.wordId, e.w, e.ph, e.pos, e.d,
               p.familiarity, p.status, p.dueAt
        FROM word_entry e JOIN word_progress p ON p.wordId = e.wordId
        WHERE e.wordId = :wordId
    """)
    suspend fun candidateById(wordId: String): Candidate?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProgress(progress: WordProgress)

    @Query("""
        UPDATE word_progress
        SET status = 'MASTERED', updatedAt = :now
        WHERE wordId = :wordId
    """)
    suspend fun markMastered(wordId: String, now: Long)

    /** 从"已掌握"恢复：状态回 REVIEW，dueAt 立刻到期。 */
    @Query("""
        UPDATE word_progress
        SET status = 'REVIEW', familiarity = 1, dueAt = :now, updatedAt = :now
        WHERE wordId = :wordId AND status = 'MASTERED'
    """)
    suspend fun restoreFromMastered(wordId: String, now: Long)

    @Query("""
        SELECT e.wordId, e.w, e.ph, e.pos, e.d,
               p.familiarity, p.status, p.dueAt
        FROM word_progress p JOIN word_entry e ON e.wordId = p.wordId
        WHERE p.status = 'MASTERED' ORDER BY p.updatedAt DESC LIMIT :limit
    """)
    suspend fun masteredWords(limit: Int = 500): List<Candidate>

    // ---------- 重点词（⭐） ----------

    @Query("UPDATE word_progress SET starred = :starred, updatedAt = :now WHERE wordId = :wordId")
    suspend fun setStarred(wordId: String, starred: Int, now: Long)

    @Query("""
        SELECT e.wordId, e.w, e.ph, e.pos, e.d,
               p.familiarity, p.status, p.dueAt
        FROM word_progress p JOIN word_entry e ON e.wordId = p.wordId
        WHERE p.starred = 1 ORDER BY p.updatedAt DESC LIMIT :limit
    """)
    suspend fun starredWords(limit: Int = 2000): List<Candidate>

    @Query("SELECT starred FROM word_progress WHERE wordId = :wordId")
    suspend fun starredOf(wordId: String): Int?

    @Query("SELECT missCount FROM word_progress WHERE wordId = :wordId")
    suspend fun missCountOf(wordId: String): Int?

    /** 陌生词：累计"没记住">=3 次的词，供独立 Tab 查看（与重点词同款列表）。 */
    @Query("""
        SELECT e.wordId, e.w, e.ph, e.pos, e.d,
               p.familiarity, p.status, p.dueAt
        FROM word_progress p JOIN word_entry e ON e.wordId = p.wordId
        WHERE p.missCount >= :threshold ORDER BY p.missCount DESC, p.updatedAt DESC LIMIT :limit
    """)
    suspend fun unfamiliarWords(threshold: Int, limit: Int = 2000): List<Candidate>

    /** 从陌生词列表移出：清零累计负面点数，并把熟悉度恢复到 0（不再为负）。 */
    @Query("""
        UPDATE word_progress
        SET missCount = 0,
            familiarity = CASE WHEN familiarity < 0 THEN 0 ELSE familiarity END,
            updatedAt = :now
        WHERE wordId = :wordId
    """)
    suspend fun resetMiss(wordId: String, now: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun addLog(log: ReviewLog)

    // ---------- widget 会话占位 ----------

    @Query("SELECT * FROM widget_session")
    suspend fun allSessions(): List<WidgetSession>

    @Query("SELECT * FROM widget_session WHERE widgetId = :widgetId")
    suspend fun session(widgetId: Int): WidgetSession?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSession(session: WidgetSession)

    @Query("DELETE FROM widget_session WHERE widgetId = :widgetId")
    suspend fun deleteSession(widgetId: Int)

    /** 清理超过 TTL 的僵尸占位，否则残留 widgetId 会永久屏蔽某些词。 */
    @Query("DELETE FROM widget_session WHERE updatedAt < :cutoff")
    suspend fun purgeStaleSessions(cutoff: Long)

    // ---------- 方案 E：分类浏览（只读，不写状态） ----------

    /** 按熟悉度/状态分类取一叠卡片，只取 5-10 行，走 (deckId,status,familiarity,dueAt) 索引。 */
    @Query("""
        SELECT e.wordId, e.w, e.ph, e.pos, e.d,
               p.familiarity, p.status, p.dueAt
        FROM deck_word dw
        JOIN word_entry e ON e.wordId = dw.wordId
        JOIN word_progress p ON p.wordId = dw.wordId
        WHERE dw.deckId = :deckId
          AND (
            (:category = 'unfamiliar' AND p.familiarity != 0 AND p.familiarity <= 1 AND p.status != 'MASTERED') OR
            (:category = 'unknown'    AND p.familiarity = 0  AND p.status != 'MASTERED') OR
            (:category = 'due'        AND p.dueAt <= :now    AND p.status != 'MASTERED') OR
            (:category = 'mastered'   AND p.status = 'MASTERED')
          )
        ORDER BY p.familiarity ASC, p.dueAt ASC LIMIT :limit
    """)
    suspend fun browseCards(deckId: String, category: String, now: Long, limit: Int): List<Candidate>

    /**
     * 全部词库：按词书内词频顺序返回，尽量覆盖整本词书。
     * load 一次后 StackView/速览页本地翻卡，不再反复查库。
     */
    @Query("""
        SELECT e.wordId, e.w, e.ph, e.pos, e.d,
               p.familiarity, p.status, p.dueAt
        FROM deck_word dw
        JOIN word_entry e ON e.wordId = dw.wordId
        JOIN word_progress p ON p.wordId = dw.wordId
        WHERE dw.deckId = :deckId
        ORDER BY dw.i ASC LIMIT :limit
    """)
    suspend fun browseAllCards(deckId: String, limit: Int): List<Candidate>

    /** 按序号取浏览卡（速览小组件经典渲染路径用，一次只取 1 条，不再整叠装载）。 */
    @Query("""
        SELECT e.wordId, e.w, e.ph, e.pos, e.d,
               p.familiarity, p.status, p.dueAt
        FROM deck_word dw
        JOIN word_entry e ON e.wordId = dw.wordId
        JOIN word_progress p ON p.wordId = dw.wordId
        WHERE dw.deckId = :deckId AND (
          (:category = 'all') OR
          (:category = 'unfamiliar' AND p.familiarity <= 1 AND p.status != 'MASTERED') OR
          (:category = 'unknown'    AND p.familiarity = 0  AND p.status != 'MASTERED') OR
          (:category = 'due'        AND p.dueAt <= :now    AND p.status != 'MASTERED') OR
          (:category = 'mastered'   AND p.status = 'MASTERED')
        )
        ORDER BY CASE WHEN :category = 'all' THEN dw.i ELSE p.familiarity END ASC, p.dueAt ASC
        LIMIT 1 OFFSET :index
    """)
    suspend fun browseCardAt(deckId: String, category: String, now: Long, index: Int): Candidate?

    /** 浏览集合总数（速览小组件显示 i/n 与边界判断）。 */
    @Query("""
        SELECT COUNT(*) FROM deck_word dw
        JOIN word_progress p ON p.wordId = dw.wordId
        WHERE dw.deckId = :deckId AND (
          (:category = 'all') OR
          (:category = 'unfamiliar' AND p.familiarity <= 1 AND p.status != 'MASTERED') OR
          (:category = 'unknown'    AND p.familiarity = 0  AND p.status != 'MASTERED') OR
          (:category = 'due'        AND p.dueAt <= :now    AND p.status != 'MASTERED') OR
          (:category = 'mastered'   AND p.status = 'MASTERED')
        )
    """)
    suspend fun browseCount(deckId: String, category: String, now: Long): Int

    // ---------- 统计 ----------

    @Query("SELECT COUNT(*) FROM word_progress WHERE status = 'MASTERED'")
    suspend fun countMastered(): Int

    /** 学习中 = 非掌握且已学习过（familiarity != 0，含负分），与"未学习"互斥。 */
    @Query("SELECT COUNT(*) FROM word_progress WHERE status != 'MASTERED' AND familiarity != 0")
    suspend fun countLearning(): Int

    /** 未学习 = 从未打分过（familiarity = 0）且非掌握，不代表"陌生"。 */
    @Query("SELECT COUNT(*) FROM word_progress WHERE familiarity = 0 AND status != 'MASTERED'")
    suspend fun countUnknown(): Int

    @Query("SELECT action, COUNT(*) AS n FROM review_log GROUP BY action")
    suspend fun actionCounts(): List<ActionCount>

    @Query("SELECT at FROM review_log WHERE at >= :since ORDER BY at ASC")
    suspend fun reviewTimesSince(since: Long): List<Long>

    @Query("SELECT w.wordId, w.ex FROM word_entry w WHERE w.wordId IN (:ids)")
    suspend fun exchanges(ids: Set<String>): List<ExchangeRow>

    /** 今日打分次数（打卡进度）：统计 review_log 中今天零点之后的动作条数。 */
    @Query("SELECT COUNT(*) FROM review_log WHERE at >= :since")
    suspend fun reviewCountSince(since: Long): Int

    /** 当前词书的已掌握数（词库进度条展示）。 */
    @Query("""
        SELECT COUNT(*) FROM deck_word dw
        JOIN word_progress p ON p.wordId = dw.wordId
        WHERE dw.deckId = :deckId AND p.status = 'MASTERED'
    """)
    suspend fun masteredInDeck(deckId: String): Int

    /**
     * 按熟悉度档位导出单词。档位用 familiarity 数值区间表达，已掌握单独按 status 判定。
     * 每个区间参数独立开关：传入 0/1 控制该档是否纳入结果。
     */
    @Query("""
        SELECT e.w FROM word_progress p JOIN word_entry e ON e.wordId = p.wordId
        WHERE (
            (:miss = 1 AND p.familiarity < 0) OR
            (:unknown = 1 AND p.familiarity = 0 AND p.status != 'MASTERED') OR
            (:weak = 1 AND p.familiarity > 0 AND p.familiarity <= 1 AND p.status != 'MASTERED') OR
            (:familiar = 1 AND p.familiarity >= 2 AND p.status != 'MASTERED') OR
            (:mastered = 1 AND p.status = 'MASTERED')
        )
        ORDER BY e.w COLLATE NOCASE ASC
    """)
    suspend fun exportWordsByFamiliarity(
        miss: Int, unknown: Int, weak: Int, familiar: Int, mastered: Int,
    ): List<String>

    // ---------- 造句佳句 ----------

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun addNote(note: SentenceNote)

    @Query("SELECT * FROM sentence_note ORDER BY at DESC LIMIT :limit")
    suspend fun notes(limit: Int = 200): List<SentenceNote>

    @Query("DELETE FROM sentence_note WHERE id = :id")
    suspend fun deleteNote(id: Long)

    // ---------- 撤销快照 ----------

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putUndo(snapshot: UndoSnapshot)

    @Query("SELECT * FROM undo_snapshot WHERE widgetId = :widgetId")
    suspend fun undo(widgetId: Int): UndoSnapshot?

    @Query("DELETE FROM undo_snapshot WHERE widgetId = :widgetId")
    suspend fun clearUndo(widgetId: Int)
}
