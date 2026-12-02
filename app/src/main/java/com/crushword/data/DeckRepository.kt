package com.crushword.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.zip.GZIPInputStream

/** 词书导入：解析 JSONL.GZ → Room，upsert 保进度，按词频错峰预置 dueAt。 */
class DeckRepository private constructor(private val context: Context) {

    private val dao = WordDatabase.get(context).wordDao()

    /**
     * 从 gzip 流导入词书。mini 与 full 用同一 deckId，增量 INSERT OR IGNORE 补齐剩余词。
     * @param isFull true=完整词书（按 i*step 错峰），false=内置 mini（仅补 500 词仍错峰）
     */
    suspend fun importFromGzip(
        input: java.io.InputStream,
        deckId: String,
        name: String,
        variant: String,
        totalWords: Int,
        generatedAt: String,
    ): Int = withContext(Dispatchers.IO) {
        val entries = mutableListOf<WordEntry>()
        val deckWords = mutableListOf<DeckWord>()
        val baseNow = System.currentTimeMillis()
        // stepMs = min(100ms, 30分钟/词数)；几十万词也不会拖成一天
        val stepMs = minOf(100L, (30L * 60 * 1000) / maxOf(1, totalWords))
        var maxIndex = 0

        BufferedReader(InputStreamReader(GZIPInputStream(input), Charsets.UTF_8)).use { reader ->
            reader.lineSequence().forEach { line ->
                if (line.isBlank()) return@forEach
                try {
                    val o = JSONObject(line)
                    val w = o.optString("w")
                    if (w.isBlank()) return@forEach
                    val d = o.optString("d")
                    if (d.isBlank()) return@forEach   // 有词无释义的空卡直接跳过
                    // 多语种词库自带语言前缀 id（如 es:no），避免与英语词共用主键串台；
                    // 老词库无 id 字段时回退 lowercase()，行为完全不变。
                    val explicitId = o.optString("id")
                    val wordId = explicitId.ifBlank { w.lowercase() }
                    val i = o.optInt("i", maxIndex)
                    maxIndex = maxOf(maxIndex, i)
                    entries += WordEntry(
                        wordId = wordId,
                        w = w,
                        ph = o.optString("ph"),
                        pos = o.optString("pos"),
                        d = d,
                        tags = o.optJSONArray("tags")?.let { arr ->
                            (0 until arr.length()).joinToString(",") { arr.optString(it) }
                        } ?: "",
                        f = o.optInt("f", Int.MAX_VALUE / 2),
                        ex = o.optJSONObject("ex")?.toString(),
                    )
                    deckWords += DeckWord(
                        deckId = deckId,
                        wordId = wordId,
                        i = i,
                        dueAtOrder = baseNow + i * stepMs,
                    )
                } catch (_: Exception) {
                    // 单行损坏跳过，不破坏整本词书
                }
            }
        }

        dao.upsertEntries(entries)
        dao.upsertDeckWords(deckWords)
        dao.presetProgressForDeck(deckId, baseNow)
        dao.upsertDeckMeta(DeckMeta(deckId, name, entries.size, variant, generatedAt, baseNow))
        entries.size
    }

    /** V2：从用户选择的 Uri 导入自定义 JSONL / JSONL.GZ 词库。 */
    suspend fun importFromUri(uri: android.net.Uri, deckId: String, name: String, variant: String): Int =
        withContext(Dispatchers.IO) {
            val input = context.contentResolver.openInputStream(uri) ?: return@withContext 0
            // 按前两字节魔数判断是否 gzip
            val buffered = java.io.BufferedInputStream(input).apply { mark(2) }
            val isGzip = (0 until 2).map { buffered.read() }.let { it[0] == 0x1f && it[1] == 0x8b }
            buffered.reset()
            val source = if (isGzip) GZIPInputStream(buffered) else buffered
            importFromGzip(source, deckId, name, variant, 0, "custom")
        }

    /** 从 assets 导入内置 mini 500 词（首次启动，无网络兜底）。 */
    suspend fun importBuiltinIfNeeded(): Int = withContext(Dispatchers.IO) {
        val existing = dao.deckMeta(Preferences.DEFAULT_DECK)
        if (existing != null) return@withContext 0
        // 注意：不能用 .gz 后缀——aapt2 打包 assets 时会自动解压并去掉 .gz，
        // 导致运行时 assets.open("...gz") 找不到文件。用 .deck 后缀保留原始 gzip 字节。
        val asset = context.assets.open("decks/mini.deck")
        importFromGzip(asset, Preferences.DEFAULT_DECK, "高考核心（内置）", "builtin-500", 500, "builtin")
    }

    suspend fun currentDeckId() = Preferences.get(context).deckId

    /** 删除已安装词书（学习进度 word_progress/日志保留，跨词书共享不受影响）。 */
    suspend fun deleteDeck(deckId: String) = withContext(Dispatchers.IO) {
        dao.clearDeckWords(deckId)
        dao.purgeOrphanEntries()
        dao.deleteDeckMeta(deckId)
    }

    suspend fun masteredWords() = dao.masteredWords()

    suspend fun restore(wordId: String) = dao.restoreFromMastered(wordId, System.currentTimeMillis())

    companion object {
        @Volatile
        private var INSTANCE: DeckRepository? = null
        fun get(context: Context): DeckRepository = INSTANCE ?: synchronized(this) {
            INSTANCE ?: DeckRepository(context.applicationContext).also { INSTANCE = it }
        }
    }
}
