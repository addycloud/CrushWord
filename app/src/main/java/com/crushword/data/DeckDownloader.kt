package com.crushword.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** 镜像探测：并发 HEAD，取可达且更快的一个；失败自动回退。沿用 garpulse AppUpdateChecker 思路。 */
class DeckDownloader private constructor(private val context: Context) {

    sealed class Result<out T> {
        data class Ok<T>(val value: T) : Result<T>()
        data class Err(val kind: Kind, val msg: String) : Result<Nothing>()
        enum class Kind { LOGIN_PAGE, BAD_FILE, NETWORK, UNKNOWN }
    }

    data class DeckFile(
        val id: String, val name: String, val words: Int, val sha256: String,
        val size: Long, val variant: String, val generatedAt: String,
        val github: String, val gitee: String,
        val lang: String = "en",   // 语言代码，老 manifest 无此字段时默认英语
        val source: String = "",   // 数据来源，词库页展示供用户知情
        val license: String = "",
    )

    private val cacheDir get() = File(context.cacheDir, "decks").apply { mkdirs() }

    /** 并发探测两个 manifest 地址。 */
    suspend fun probe(githubUrl: String, giteeUrl: String): Pair<Long, Long> = withContext(Dispatchers.IO) {
        coroutineScope {
            val g = async { measure(githubUrl) }
            val s = async { measure(giteeUrl) }
            g.await() to s.await()
        }
    }

    private fun measure(url: String): Long = try {
        val t = System.currentTimeMillis()
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = "HEAD"
        c.connectTimeout = 4000
        c.readTimeout = 4000
        c.responseCode
        System.currentTimeMillis() - t
    } catch (_: Exception) { -1L }

    /** 拉取 manifest：先做响应合法性预检（防 Gitee 登录页 200 返回 HTML）。 */
    suspend fun fetchManifest(url: String): Result<List<DeckFile>> = withContext(Dispatchers.IO) {
        try {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 6000
            c.readTimeout = 6000
            c.setRequestProperty("User-Agent", "CrushWord")
            val body = c.inputStream.use { it.readBytes() }
            // manifest 首个非空白字符必须是 {
            val first = body.map { it.toChar() }.firstOrNull { !it.isWhitespace() }
            if (first != '{') return@withContext Result.Err(Result.Kind.LOGIN_PAGE, "manifest 非 JSON")
            val root = JSONObject(body.toString(Charsets.UTF_8))
            val arr = root.optJSONArray("decks") ?: return@withContext Result.Err(Result.Kind.BAD_FILE, "无 decks 字段")
            val decks = (0 until arr.length()).mapNotNull { idx ->
                val o = arr.optJSONObject(idx) ?: return@mapNotNull null
                val files = o.optJSONObject("files") ?: return@mapNotNull null
                DeckFile(
                    id = o.optString("id"),
                    name = o.optString("name"),
                    words = o.optInt("words"),
                    sha256 = o.optString("sha256"),
                    size = o.optLong("size"),
                    variant = o.optString("variant", "full"),
                    generatedAt = o.optString("generatedAt", root.optString("generatedAt")),
                    lang = o.optString("lang", "en").ifBlank { "en" },
                    source = o.optString("source"),
                    license = o.optString("license"),
                    github = files.optString("github"),
                    gitee = files.optString("gitee"),
                ).takeIf { it.id.isNotBlank() && it.sha256.isNotBlank() }
            }
            Result.Ok(decks)
        } catch (e: Exception) {
            Result.Err(Result.Kind.NETWORK, e.message ?: "网络错误")
        }
    }

    /**
     * 下载一个词书文件，按镜像顺序逐个尝试。三查预检 → sha256 → 原子落盘。
     */
    suspend fun download(
        deck: DeckFile,
        mirrorOrder: List<String>,
        onProgress: (Int) -> Unit = {},
    ): Result<File> = withContext(Dispatchers.IO) {
        val part = File(cacheDir, "${deck.id}.part")
        for (mirror in mirrorOrder) {
            val url = if (mirror == "gitee") deck.gitee else deck.github
            if (url.isBlank()) continue
            try {
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 8000
                c.readTimeout = 15000
                c.setRequestProperty("User-Agent", "CrushWord")
                if (c.responseCode != 200) { part.delete(); continue }

                // 跟随重定向后检查最终地址：Gitee 未登录会跳登录页却返回 200/HTML
                val finalUrl = c.url.toString()
                if (finalUrl.contains("passport.gitee.com") || finalUrl.contains("/login")) {
                    part.delete()
                    continue // 换下一个镜像，UI 会区分"登录页"与"文件损坏"
                }
                val ctype = c.contentType.orEmpty()
                if (ctype.startsWith("text/")) { part.delete(); continue }

                val bis = BufferedInputStream(c.inputStream)
                bis.mark(2)
                val b0 = bis.read(); val b1 = bis.read()
                bis.reset()
                if (b0 != 0x1F || b1 != 0x8B) { part.delete(); continue } // gzip 魔数

                val total = c.contentLength
                var read = 0L
                val out = part.outputStream().use { os ->
                    val buf = ByteArray(8192)
                    var n: Int
                    while (bis.read(buf).also { n = it } > 0) {
                        os.write(buf, 0, n)
                        read += n
                        if (total > 0) onProgress((read * 100 / total).toInt())
                    }
                    os
                }
                bis.close()

                if (!sha256Matches(part, deck.sha256)) { part.delete(); continue }
                val final = File(cacheDir, "${deck.id}.jsonl.gz")
                if (final.exists()) final.delete()
                if (!part.renameTo(final)) { part.delete(); continue }
                return@withContext Result.Ok(final)
            } catch (_: Exception) {
                part.delete()
            }
        }
        Result.Err(Result.Kind.BAD_FILE, "所有镜像均失败")
    }

    private fun sha256Matches(file: File, expected: String): Boolean {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(8192)
            var n: Int
            while (input.read(buf).also { n = it } > 0) md.update(buf, 0, n)
        }
        return md.digest().joinToString("") { "%02x".format(it) }.equals(expected, ignoreCase = true)
    }

    /** 镜像顺序：按策略 + 探测延迟。 */
    suspend fun mirrorOrder(mode: MirrorMode, customUrl: String, githubUrl: String, giteeUrl: String): List<String> {
        if (mode == MirrorMode.CUSTOM && customUrl.isNotBlank()) return listOf("custom") // manifest 已替换，下载仍走文件里的双地址
        if (mode == MirrorMode.GITHUB) return listOf("github", "gitee")
        if (mode == MirrorMode.GITEE) return listOf("gitee", "github")
        val (gh, gt) = probe(githubUrl, giteeUrl)
        return when {
            gh < 0 && gt < 0 -> listOf("github", "gitee")
            gt < 0 -> listOf("github")
            gh < 0 -> listOf("gitee")
            gt <= gh -> listOf("gitee", "github")
            else -> listOf("github", "gitee")
        }
    }

    companion object {
        // 固定 tag：Gitee 不支持 releases/latest/download 别名，必须写明确 tag。
        const val DECK_TAG = "decks-20261202"
        const val DEFAULT_MANIFEST_GITHUB =
            "https://github.com/addycloud/CrushWord-Decks/releases/download/$DECK_TAG/manifest.json"
        const val DEFAULT_MANIFEST_GITEE =
            "https://gitee.com/addycloud/CrushWord-Decks/releases/download/$DECK_TAG/manifest.json"

        @Volatile
        private var INSTANCE: DeckDownloader? = null
        fun get(context: Context): DeckDownloader = INSTANCE ?: synchronized(this) {
            INSTANCE ?: DeckDownloader(context.applicationContext).also { INSTANCE = it }
        }
    }
}
