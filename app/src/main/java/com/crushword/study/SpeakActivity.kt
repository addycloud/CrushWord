package com.crushword.study

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import java.util.Locale

/**
 * 前台透明页：系统 TTS 朗读当前词，播完即 finish。
 * 三个关键边界：① 单例预热（否则首播卡 300-800ms）② 超时从 onInit(SUCCESS) 起算 ③ 连点防抖。
 */
class SpeakActivity : ComponentActivity() {

    private var tts: TextToSpeech? = null
    private val handler = Handler(Looper.getMainLooper())
    private var timeout: Runnable? = null
    private var finished = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cancelTransition()
        // 透明页不拦截用户后续点击
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)

        val word = intent.getStringExtra(EXTRA_WORD).orEmpty()
        val wordId = intent.getStringExtra(EXTRA_WORD_ID)
        if (word.isBlank()) { finishSelf(); return }

        // 媒体音量 0 时给用户提示（TTS 仍会正常回调）
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (am.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) {
            Toast.makeText(this, "媒体音量为 0，可能听不到发音", Toast.LENGTH_SHORT).show()
        }

        val engine = TtsHolder.get(this)
        if (engine == null) {
            Toast.makeText(this, "TTS 不可用", Toast.LENGTH_SHORT).show()
            finishSelf()
            return
        }
        tts = engine
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { runOnUiThread { finishSelf() } }
            @Deprecated("legacy")
            override fun onError(id: String?) { runOnUiThread { finishSelf() } }
            override fun onError(id: String?, errorCode: Int) { runOnUiThread { finishSelf() } }
        })
        // 重入时先停掉上一段
        engine.stop()
        TtsHolder.applyLanguage(engine, wordId)
        engine.speak(word, TextToSpeech.QUEUE_FLUSH, null, "crushword_$word")
        // 超时从现在起算（预热已在 Application 阶段完成，这里引擎已就绪）
        armTimeout()
    }

    /** 3.5 秒保底 finish：TTS 引擎卡死/回调丢失时页面也能销毁。 */
    private fun armTimeout() {
        timeout = Runnable { finishSelf() }.also { handler.postDelayed(it, 3500L) }
    }

    private fun finishSelf() {
        if (finished) return
        finished = true
        timeout?.let { handler.removeCallbacks(it) }
        finish()
    }

    private fun cancelTransition() {
        if (Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    override fun onDestroy() {
        timeout?.let { handler.removeCallbacks(it) }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_WORD = "word"
        const val EXTRA_WORD_ID = "wordId"
        fun start(context: Context, word: String, wordId: String? = null) {
            val i = Intent(context, SpeakActivity::class.java)
                .putExtra(EXTRA_WORD, word).putExtra(EXTRA_WORD_ID, wordId)
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(i)
        }
    }
}

/** 应用级 TTS 单例，在 Application 启动后后台预热，避免首播明显卡顿。 */
object TtsHolder {
    @Volatile
    private var instance: TextToSpeech? = null
    private var languageReady = false

    /**
     * 从 wordId 的语言前缀推断朗读 Locale。多语种词库写的是 es:xxx / ja:xxx，
     * 老词库无前缀 → 英语。不支持的语种由 setLanguage 返回值兜底回退 US。
     */
    fun localeOf(wordId: String?): Locale {
        val code = wordId?.substringBefore(':')?.takeIf { it != wordId } ?: return Locale.US
        return when (code.lowercase()) {
            "en" -> Locale.US
            "zh" -> Locale.CHINESE
            else -> Locale.forLanguageTag(code)
        }
    }

    internal fun applyLanguage(tts: TextToSpeech, wordId: String?) {
        val target = localeOf(wordId)
        if (tts.setLanguage(target) != TextToSpeech.LANG_AVAILABLE &&
            tts.setLanguage(target) != TextToSpeech.LANG_COUNTRY_AVAILABLE) {
            tts.setLanguage(Locale.US)
        }
    }

    /** 后台预热。用 applicationContext，避免持有 Activity。 */
    fun warmup(context: Context) {
        if (instance != null) return
        try {
            instance = TextToSpeech(context.applicationContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    val tts = instance
                    languageReady = tts?.setLanguage(Locale.US) == TextToSpeech.LANG_AVAILABLE
                }
            }
        } catch (_: Exception) {
            instance = null
        }
    }

    fun get(context: Context): TextToSpeech? {
        val tts = instance
        if (tts == null) { warmup(context); return null } // 预热失败时下次点击重建一次
        return tts
    }

    /**
     * 后台直接朗读，不启动任何 Activity（小组件按钮点击不会把 App 拉到前台）。
     * 引擎未就绪时先预热，就绪回调里补播；onDone 由超时兜底。
     */
    fun speakAsync(context: Context, word: String, wordId: String? = null, onDone: () -> Unit = {}) {
        val app = context.applicationContext
        val existing = instance
        if (existing != null) {
            existing.stop()
            applyLanguage(existing, wordId)
            existing.speak(word, TextToSpeech.QUEUE_FLUSH, null, "crushword_bg_$word")
            onDone()
            return
        }
        // 未预热：创建引擎，回调线程里播。引擎实例挂在单例上，供下次复用。
        try {
            TextToSpeech(app) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    val tts = instance
                    if (tts != null) {
                        applyLanguage(tts, wordId)
                        tts.speak(word, TextToSpeech.QUEUE_FLUSH, null, "crushword_bg_$word")
                    }
                }
                onDone()
            }.also { instance = it }
        } catch (_: Exception) {
            instance = null
            onDone()
        }
    }
}
