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
    ],
    version = 1,
    exportSchema = false,
)
abstract class WordDatabase : RoomDatabase() {
    abstract fun wordDao(): WordDao

    companion object {
        @Volatile
        private var INSTANCE: WordDatabase? = null

        fun get(context: Context): WordDatabase = INSTANCE ?: synchronized(this) {
            INSTANCE ?: Room.databaseBuilder(
                context.applicationContext,
                WordDatabase::class.java,
                "crushword.db",
            ).build().also { INSTANCE = it }
        }
    }
}
