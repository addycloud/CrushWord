package com.crushword.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * OpenAI 兼容协议客户端：可接 DeepSeek、OpenAI、通义、Moonshot 等。
 * 只依赖 Android 自带的 org.json + HttpURLConnection，不引入第三方网络库。
 */
object AiClient {

    data class Config(
        val baseUrl: String = "https://api.deepseek.com/v1",
        val apiKey: String = "",
        val model: String = "deepseek-chat",
    )

    sealed class Result {
        data class Ok(val text: String) : Result()
        data class Err(val message: String) : Result()
    }

    /** 让 AI 诊断用户用给定单词造的句子。返回结果直接展示在造句页。 */
    suspend fun diagnose(
        config: Config,
        word: String,
        phonetic: String,
        definition: String,
        sentence: String,
    ): Result = withContext(Dispatchers.IO) {
        if (config.apiKey.isBlank()) {
            return@withContext Result.Err("还没有填写 API Key，请先点右上角「AI 设置」")
        }
        if (sentence.isBlank()) {
            return@withContext Result.Err("请先写一个句子")
        }

        val base = config.baseUrl.trim().trimEnd('/')
        val endpoint = if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
        val system = """
            你是一位耐心的英语写作教练。用户会用一个给定的单词造句。
            请用中文回答，分三部分：
            1. 结论：这个句子是否正确、单词用得是否恰当（对/基本正确/不正确）；
            2. 诊断：指出语法、搭配、语体上的具体问题，若没有问题就说明好在哪里；
            3. 建议：给出 1-2 个更自然、更地道的改写例句，并附中文意思。
            回答控制在 180 字以内，不要复述题目，不要输出 Markdown 标题符号。
        """.trimIndent()
        val user = buildString {
            append("单词：$word\n")
            if (phonetic.isNotBlank()) append("音标：$phonetic\n")
            if (definition.isNotBlank()) append("参考释义：$definition\n")
            append("用户造句：$sentence\n")
            append("请按结论 / 诊断 / 建议三段作答。")
        }

        val body = JSONObject().apply {
            put("model", config.model.ifBlank { "deepseek-chat" })
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", system))
                put(JSONObject().put("role", "user").put("content", user))
            })
            put("temperature", 0.3)
        }.toString()

        var conn: HttpURLConnection? = null
        try {
            conn = URL(endpoint).openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.setRequestProperty("Authorization", "Bearer ${config.apiKey}")
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.connectTimeout = 15_000
            conn.readTimeout = 60_000
            conn.doOutput = true
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val raw = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.readText().orEmpty()
            if (code !in 200..299) {
                val msg = runCatching {
                    JSONObject(raw).getJSONObject("error").optString("message", "")
                }.getOrDefault("")
                return@withContext Result.Err("HTTP $code：${msg.ifBlank { raw.take(180) }}")
            }
            val content = JSONObject(raw)
                .getJSONArray("choices").getJSONObject(0)
                .getJSONObject("message").optString("content", "")
            if (content.isBlank()) Result.Err("AI 返回内容为空") else Result.Ok(content)
        } catch (t: Throwable) {
            Result.Err("${t.javaClass.simpleName}：${t.message ?: "网络请求失败"}")
        } finally {
            conn?.disconnect()
        }
    }
}
