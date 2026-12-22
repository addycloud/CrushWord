package com.crushword.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 词条表。wordId = word.lowercase()（仅大小写归一化，不做词缀还原），跨词书唯一。
 * 一个 word 可能出现在多本词书里，词书归属由 [DeckWord] 关联表表达。
 */
@Entity(tableName = "word_entry", primaryKeys = ["wordId"])
data class WordEntry(
    val wordId: String,
    val w: String,          // 展示用原始大小写
    val ph: String,         // 音标
    val pos: String,        // 词性
    val d: String,          // 中文释义（已清洗、最多 3 行）
    val tags: String,       // 逗号分隔：gk,cet6,...
    val f: Int,             // 词频排名（越小越常用）
    val ex: String? = null, // 变形词 JSON（可选）
)

/** 词书与词条的多对多关联。i = 按词频升序赋值的词书内索引，决定新词出场顺序。 */
@Entity(
    tableName = "deck_word",
    primaryKeys = ["deckId", "wordId"],
    indices = [Index("deckId"), Index(value = ["deckId", "dueAtOrder"])]
)
data class DeckWord(
    val deckId: String,
    val wordId: String,
    val i: Int,             // 词书内按词频升序的序号
    val dueAtOrder: Long = 0L, // 导入时预置的错峰 dueAt（= baseNow + i*stepMs）
)

/**
 * 全局复习进度。主键 wordId，与词书无关——从 CET4 切到 CET6 时重合的基础词不会退回 f=0。
 */
@Entity(
    tableName = "word_progress",
    primaryKeys = ["wordId"],
    indices = [Index("status", "dueAt"), Index("dueAt")]
)
data class WordProgress(
    val wordId: String,
    val familiarity: Int = 0,        // 0..5
    val status: String = "LEARNING", // LEARNING / REVIEW / MASTERED
    val dueAt: Long = 0L,
    val cooldownUntil: Long = 0L,
    val lastSeenSessionAt: Long = 0L,
    val updatedAt: Long = 0L,
    @ColumnInfo(defaultValue = "0")
    val starred: Int = 0,            // 1 = 重点词（⭐），跨词书共享
    @ColumnInfo(defaultValue = "0")
    val missCount: Int = 0,          // "没记住"累计次数（负面点数），>=3 进入陌生词列表
)

/** 每个桌面实例各自占用的当前词，防止多个 widget 撞到同一个词。 */
@Entity(tableName = "widget_session", primaryKeys = ["widgetId"])
data class WidgetSession(
    val widgetId: Int,
    val wordId: String,
    val updatedAt: Long,
)

/** 打分流水，掌握不是删除——review_log 永久保留，供"已掌握"列表恢复。 */
@Entity(tableName = "review_log")
data class ReviewLog(
    @androidx.room.PrimaryKey(autoGenerate = true) val id: Long = 0,
    val wordId: String,
    val action: String,   // LEFT / RIGHT / UP / DOWN / UNDO
    val at: Long,
    val deckId: String? = null,
)

/** 词书元数据（从 manifest 解析 + 内置 mini 写入）。 */
@Entity(tableName = "deck_meta", primaryKeys = ["deckId"])
data class DeckMeta(
    val deckId: String,
    val name: String,
    val words: Int,
    val variant: String,    // builtin-500 / full
    val generatedAt: String,
    val installedAt: Long,
)

/** 造句佳句：用户写的好句子 + AI 诊断建议，沉淀下来可回看（v6 新增）。 */
@Entity(tableName = "sentence_note")
data class SentenceNote(
    @androidx.room.PrimaryKey(autoGenerate = true) val id: Long = 0,
    val wordId: String,
    val word: String,
    val sentence: String,
    val feedback: String,
    val at: Long,
)

/** 撤销快照：每个 widget 独立，下一次动作覆盖；渲染时按 at 判断 5 秒过期。 */
@Entity(tableName = "undo_snapshot", primaryKeys = ["widgetId"])
data class UndoSnapshot(
    val widgetId: Int,
    val wordId: String,
    val prevFamiliarity: Int,
    val prevStatus: String,
    val prevDueAt: Long,
    val prevCooldownUntil: Long,
    val at: Long,
)
