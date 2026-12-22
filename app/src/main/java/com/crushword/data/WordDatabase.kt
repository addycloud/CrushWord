package com.crushword.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        WordEntry::class,
        DeckWord::class,
        WordProgress::class,
        WidgetSession::class,
        ReviewLog::class,
        DeckMeta::class,
        UndoSnapshot::class,
        SentenceNote::class,
    ],
    version = 6,
    exportSchema = false,
)
abstract class WordDatabase : RoomDatabase() {
    abstract fun wordDao(): WordDao

    companion object {
        private val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE word_progress ADD COLUMN starred INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * v2→v3：修复 starred 列无 DEFAULT 导致原生 INSERT 静默丢行的致命 bug。
         * 重建 word_progress 使 DDL 与实体一致（starred INTEGER NOT NULL DEFAULT 0），
         * 并为所有已装词书补齐缺失的进度行（自愈，幂等）。
         */
        private val MIGRATION_2_3 = object : androidx.room.migration.Migration(2, 3) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS word_progress_new (
                        wordId TEXT NOT NULL,
                        familiarity INTEGER NOT NULL,
                        status TEXT NOT NULL,
                        dueAt INTEGER NOT NULL,
                        cooldownUntil INTEGER NOT NULL,
                        lastSeenSessionAt INTEGER NOT NULL,
                        updatedAt INTEGER NOT NULL,
                        starred INTEGER NOT NULL DEFAULT 0,
                        PRIMARY KEY(wordId)
                    )
                """.trimIndent())
                db.execSQL("""
                    INSERT OR IGNORE INTO word_progress_new
                        (wordId, familiarity, status, dueAt, cooldownUntil, lastSeenSessionAt, updatedAt, starred)
                    SELECT wordId, familiarity, status, dueAt, cooldownUntil, lastSeenSessionAt, updatedAt, starred
                    FROM word_progress
                """.trimIndent())
                db.execSQL("DROP TABLE word_progress")
                db.execSQL("ALTER TABLE word_progress_new RENAME TO word_progress")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_word_progress_status_dueAt ON word_progress(status, dueAt)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_word_progress_dueAt ON word_progress(dueAt)")
                // 自愈：v2 期间导入的词书进度可能全被静默丢弃，这里按 deck_word 全量补齐
                db.execSQL("""
                    INSERT OR IGNORE INTO word_progress
                        (wordId, familiarity, status, dueAt, cooldownUntil, lastSeenSessionAt, updatedAt, starred)
                    SELECT dw.wordId, 0, 'LEARNING', dw.dueAtOrder, 0, 0, 0, 0
                    FROM deck_word dw
                """.trimIndent())
            }
        }

        /**
         * v3→v4：修复 review_log 主键无自增 + REPLACE 导致"每条日志覆盖上一条、表里永远只有 1 行"
         * 的统计毁灭性 bug。旧表里仅剩的那行数据无保留价值，直接重建为 AUTOINCREMENT 主键表。
         */
        private val MIGRATION_3_4 = object : androidx.room.migration.Migration(3, 4) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("DROP TABLE IF EXISTS review_log")
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS review_log (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        wordId TEXT NOT NULL,
                        action TEXT NOT NULL,
                        at INTEGER NOT NULL,
                        deckId TEXT
                    )
                """.trimIndent())
                // 注意：不要在这里额外建索引——实体未声明 @Index，多出的索引会导致 Room
                // 迁移后 schema 校验失败（Migration didn't properly handle）直接崩溃。
            }
        }

        /**
         * v4→v5：新增 missCount（没记住累计次数，负面点数）。
         * 只加一列带 DEFAULT 0，绝不重建表——重建表曾导致 schema 校验失败闪退。
         */
        private val MIGRATION_4_5 = object : androidx.room.migration.Migration(4, 5) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE word_progress ADD COLUMN missCount INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * v5→v6：新增 sentence_note（造句佳句沉淀）。
         * 只 CREATE TABLE，绝不改动已有表——吸取 v4 重建表导致 schema 校验闪退的教训。
         */
        private val MIGRATION_5_6 = object : androidx.room.migration.Migration(5, 6) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS sentence_note (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        wordId TEXT NOT NULL,
                        word TEXT NOT NULL,
                        sentence TEXT NOT NULL,
                        feedback TEXT NOT NULL,
                        at INTEGER NOT NULL
                    )
                """.trimIndent())
            }
        }

        @Volatile
        private var INSTANCE: WordDatabase? = null

        fun get(context: Context): WordDatabase = INSTANCE ?: synchronized(this) {
            INSTANCE ?: Room.databaseBuilder(
                context.applicationContext,
                WordDatabase::class.java,
                "crushword.db",
            ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6).build().also { INSTANCE = it }
        }
    }
}
