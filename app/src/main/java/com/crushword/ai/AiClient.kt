package com.crushword.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** 接口协议：OpenAI Chat Completions 兼容 / Anthropic Messages 兼容。 */
enum class AiProtocol(val key: String, val label: String, val defaultBaseUrl: String) {
    OPENAI("openai", "OpenAI 兼容", "https://api.deepseek.com"),
    ANTHROPIC("anthropic", "Anthropic 兼容", "https://api.deepseek.com/anthropic");

    companion object {
        fun from(s: String?) = entries.firstOrNull { it.key == s } ?: OPENAI
    }
}

/**
 * OpenAI / Anthropic 兼容协议客户端：可接 DeepSeek 等。
 * 只依赖 Android 自带的 org.json + HttpURLConnection，不引入第三方网络库。
 */
object AiClient {

    data class Config(
        val protocol: AiProtocol = AiProtocol.OPENAI,
        val baseUrl: String = "https://api.deepseek.com",
        val apiKey: String = "",
        val model: String = "deepseek-flash",
    )

    sealed class Result {
        data class Ok(val text: String) : Result()
        data class Err(val message: String) : Result()
    }

    /** API Key 脱敏展示：保留前 3 位与后 4 位，中间用圆点隐藏。 */
    fun maskKey(key: String): String {
        if (key.isBlank()) return ""
        if (key.length <= 8) return "••••"
        return "${key.take(3)}${"•".repeat(12)}${key.takeLast(4)}"
    }

    /** 根据协议拼接完整端点；用户填了完整路径时不重复追加。 */
    private fun endpoint(config: Config): String {
        val base = config.baseUrl.trim().trimEnd('/').ifBlank { config.protocol.defaultBaseUrl }
        return when (config.protocol) {
            AiProtocol.OPENAI ->
                if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
            AiProtocol.ANTHROPIC ->
                if (base.endsWith("/v1/messages") || base.endsWith("/messages")) {
                    base
                } else {
                    "$base/v1/messages"
                }
        }
    }

    /** 统一请求：两种协议的请求体、鉴权头与响应解析在此收口。 */
    private suspend fun chat(
        config: Config,
        system: String,
        user: String,
        maxTokens: Int,
    ): Result = withContext(Dispatchers.IO) {
        if (config.apiKey.isBlank()) {
            return@withContext Result.Err("还没有填写 API Key，请先点右上角「AI 设置」")
        }

        val model = config.model.trim().ifBlank { "deepseek-flash" }
        val body = when (config.protocol) {
            AiProtocol.OPENAI -> JSONObject().apply {
                put("model", model)
                put("messages", JSONArray().apply {
                    put(JSONObject().put("role", "system").put("content", system))
                    put(JSONObject().put("role", "user").put("content", user))
                })
                put("temperature", 0.3)
                put("max_tokens", maxTokens)
                put("thinking", JSONObject().put("type", "disabled"))
            }
            AiProtocol.ANTHROPIC -> JSONObject().apply {
                put("model", model)
                put("system", system)
                put("messages", JSONArray().apply {
                    put(JSONObject().put("role", "user").put("content", user))
                })
                put("max_tokens", maxTokens)
                put("thinking", JSONObject().put("type", "disabled"))
            }
        }.toString()

        var conn: HttpURLConnection? = null
        try {
            conn = URL(endpoint(config)).openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            if (config.protocol == AiProtocol.ANTHROPIC) {
                conn.setRequestProperty("x-api-key", config.apiKey.trim())
                conn.setRequestProperty("anthropic-version", "2023-06-01")
            } else {
                conn.setRequestProperty("Authorization", "Bearer ${config.apiKey.trim()}")
            }
            conn.connectTimeout = 15_000
            conn.readTimeout = 60_000
            conn.doOutput = true
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val raw = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.readText().orEmpty()
            if (code !in 200..299) {
                val msg = runCatching {
                    val obj = JSONObject(raw)
                    obj.optJSONObject("error")?.optString("message", "")
                        ?: obj.optString("message", "")
                }.getOrDefault("")
                return@withContext Result.Err("HTTP $code：${msg.ifBlank { raw.take(180) }}")
            }

            val obj = JSONObject(raw)
            val content = when (config.protocol) {
                AiProtocol.OPENAI -> obj.getJSONArray("choices").getJSONObject(0)
                    .getJSONObject("message").optString("content", "")
                AiProtocol.ANTHROPIC -> {
                    val arr = obj.optJSONArray("content") ?: JSONArray()
                    buildString {
                        for (i in 0 until arr.length()) {
                            val part = arr.optJSONObject(i) ?: continue
                            if (part.optString("type", "") == "text") {
                                append(part.optString("text", ""))
                            }
                        }
                    }
                }
            }
            if (content.isBlank()) Result.Err("AI 返回内容为空") else Result.Ok(content)
        } catch (t: Throwable) {
            Result.Err("${t.javaClass.simpleName}：${t.message ?: "网络请求失败"}")
        } finally {
            conn?.disconnect()
        }
    }

    /** 让 AI 诊断用户用给定单词造的句子。返回结果直接展示在造句页。 */
    suspend fun diagnose(
        config: Config,
        word: String,
        phonetic: String,
        definition: String,
        sentence: String,
    ): Result {
        if (sentence.isBlank()) return Result.Err("请先写一个句子")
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
        return chat(config, system, user, maxTokens = 1024)
    }

    /** 连通性探测：发一个极短请求，成功即说明地址 / Key / 模型三项都可用。 */
    suspend fun testConnection(config: Config): Result = chat(
        config,
        system = "你是连通性测试助手，只回复用户要求的内容。",
        user = "请只回复一个字：好。",
        maxTokens = 64,
    )
}
