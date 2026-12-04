package com.crushword.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import com.crushword.MainActivity
import com.crushword.R
import com.crushword.data.Preferences
import com.crushword.data.ProgressRepository
import com.crushword.data.WidgetClickAction
import com.crushword.data.WidgetTheme
import com.crushword.study.CopyBridgeActivity
import com.crushword.study.TtsHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * 打分小组件：经典 RemoteViews（与速览组件同一渲染路径）。
 * 保留原组件名 CrushWordWidgetReceiver，桌面上已添加的实例不会丢失。
 * 点击打分立即换词；撤销/倒计时已按需求移除，需要撤销去 App 内操作。
 */
class CrushWordWidgetReceiver : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        runBlocking { refreshAll(context, manager, appWidgetIds) }
    }

    companion object {
        private const val TAG = "ScoreWidget"
        private const val FEEDBACK_MS = 1_800L

        private val ACTION_LABELS = mapOf(
            "down" to "没记住", "right" to "熟悉+1", "up" to "已掌握",
        )
        private val ACTION_VIEWS = mapOf(
            "down" to R.id.score_down,
            "right" to R.id.score_right, "up" to R.id.score_up,
        )

        /** ⭐ 等动作后的即时反馈文案（widget 内显示，后台 Toast 会被系统拦截）。 */
        private val feedbacks = ConcurrentHashMap<Int, Pair<String, Long>>()
        private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

        fun setFeedback(widgetId: Int, text: String) {
            feedbacks[widgetId] = text to System.currentTimeMillis()
        }

        private fun feedbackFor(widgetId: Int): String? {
            val f = feedbacks[widgetId] ?: return null
            return if (System.currentTimeMillis() - f.second < FEEDBACK_MS) f.first
            else { feedbacks.remove(widgetId); null }
        }

        /** 反馈显示短暂时间后自动恢复。 */
        fun scheduleFeedbackClear(context: Context, widgetId: Int) {
            Handler(Looper.getMainLooper()).postDelayed({
                scope.launch {
                    feedbacks.remove(widgetId)
                    runCatching { refreshAll(context) }
                }
            }, FEEDBACK_MS)
        }

        suspend fun refreshAll(context: Context) = withContext(Dispatchers.IO) {
            refreshAll(context, AppWidgetManager.getInstance(context), currentIds(context))
        }

        private suspend fun refreshAll(context: Context, manager: AppWidgetManager, ids: IntArray) {
            ids.forEach { widgetId ->
                try {
                    manager.updateAppWidget(widgetId, buildRemoteViews(context, widgetId))
                } catch (t: Throwable) {
                    Log.e(TAG, "刷新 widget $widgetId 失败", t)
                    manager.updateAppWidget(widgetId, errorViews(context, t))
                }
            }
        }

        private fun currentIds(context: Context): IntArray =
            AppWidgetManager.getInstance(context)
                .getAppWidgetIds(ComponentName(context, CrushWordWidgetReceiver::class.java))

        /** 任何异常都渲染成可读文本，绝不把空白 View 交给桌面。 */
        private suspend fun buildRemoteViews(context: Context, widgetId: Int): RemoteViews {
            val rv = RemoteViews(context.packageName, R.layout.score_widget)
            val prefs = Preferences.get(context)
            val theme: WidgetTheme = prefs.widgetThemeFor("score").first()
            val clickAction = prefs.cardClickAction.first()

            var error: String? = null
            val card = try {
                ProgressRepository.get(context).currentCard(widgetId)
            } catch (t: Throwable) {
                Log.e(TAG, "读取当前词失败", t)
                error = t.javaClass.simpleName + ": " + (t.message ?: "")
                null
            }

            if (card == null) {
                rv.setTextViewText(R.id.score_word, if (error == null) "词库为空" else "诊断")
                rv.setTextViewText(R.id.score_def, error ?: emptyDiagnosis(context, prefs))
                rv.setViewVisibility(R.id.score_ph, View.GONE)
                rv.setViewVisibility(R.id.score_fam, View.GONE)
                rv.setTextViewText(R.id.score_star, "☆")
            } else {
                rv.setTextViewText(R.id.score_word, card.w)
                rv.setTextViewText(R.id.score_ph, card.ph)
                rv.setViewVisibility(R.id.score_ph, if (card.ph.isBlank()) View.GONE else View.VISIBLE)
                rv.setTextViewText(R.id.score_def, card.d.replace('\n', ' '))
                val miss = runCatching {
                    ProgressRepository.get(context).missCountOf(card.wordId)
                }.getOrDefault(0)
                rv.setTextViewText(R.id.score_fam, dots(card.familiarity, miss))
                rv.setViewVisibility(R.id.score_fam, View.VISIBLE)
                val starred = runCatching {
                    ProgressRepository.get(context).isStarred(card.wordId)
                }.getOrDefault(false)
                rv.setTextViewText(R.id.score_star, if (starred) "★" else "☆")
            }

            val fb = feedbackFor(widgetId)
            if (fb != null) {
                rv.setTextViewText(R.id.score_feedback, fb)
                rv.setViewVisibility(R.id.score_feedback, View.VISIBLE)
            } else {
                rv.setViewVisibility(R.id.score_feedback, View.GONE)
            }

            applyTheme(rv, theme)
            applySize(rv, context, widgetId, card?.w)

            // 释义太长时缩小字号并截断，保证按钮区域不被挤占（须在 applySize 之后，避免被覆盖）
            val defLen = card?.d?.length ?: 0
            if (defLen > 40) {
                rv.setFloat(R.id.score_def, "setTextSize", if (defLen > 80) 10f else 11f)
            }

            // 打分按钮：点击立即换词，无撤销/倒计时。
            ACTION_VIEWS.forEach { (action, viewId) ->
                rv.setTextViewText(viewId, ACTION_LABELS[action] ?: action)
                rv.setOnClickPendingIntent(viewId, actionPendingIntent(context, widgetId, viewId, action))
            }

            // 卡片文字区动作可配置；按钮始终保留自己的动作广播。
            listOf(R.id.score_word, R.id.score_ph, R.id.score_def, R.id.score_fam).forEach { id ->
                cardPendingIntent(context, widgetId, id, clickAction, card?.wordId)
                    ?.let { rv.setOnClickPendingIntent(id, it) }
            }
            rv.setOnClickPendingIntent(
                R.id.score_copy, actionPendingIntent(context, widgetId, R.id.score_copy, "copy"),
            )
            rv.setOnClickPendingIntent(
                R.id.score_speak, actionPendingIntent(context, widgetId, R.id.score_speak, "speak"),
            )
            rv.setOnClickPendingIntent(
                R.id.score_star, actionPendingIntent(context, widgetId, R.id.score_star, "star"),
            )
            return rv
        }

        /**
         * 空态自诊断：显示当前词书 ID、其中词数、已装词书数。
         * 用于远程定位"已选择词库但组件/App 全空"类问题（例如切到了数据缺失的词书）。
         */
        internal fun emptyDiagnosis(context: Context, prefs: Preferences): String = runCatching {
            val dao = com.crushword.data.WordDatabase.get(context).wordDao()
            val deckId = runBlocking { prefs.deckId.first() }
            val n = runBlocking { dao.deckWordCount(deckId) }
            val installed = runBlocking { dao.allDeckMeta().size }
            "词书 $deckId：$n 词 · 已装 $installed 本\n请在 App 词库页重新下载或点「使用」"
        }.getOrDefault("请打开 App 导入词库")

        private fun applyTheme(rv: RemoteViews, t: WidgetTheme) {
            rv.setInt(R.id.score_root, "setBackgroundColor", t.background)
            // 整体透明度：作用于整个组件根 View（含文字按钮），一键全局生效
            rv.setFloat(R.id.score_root, "setAlpha", t.opacity / 255f)
            rv.setInt(R.id.score_word, "setTextColor", t.word)
            rv.setInt(R.id.score_ph, "setTextColor", t.phonetic)
            rv.setInt(R.id.score_def, "setTextColor", t.definition)
            rv.setInt(R.id.score_fam, "setTextColor", t.meta)
            rv.setInt(R.id.score_feedback, "setTextColor", t.meta)
            listOf(R.id.score_copy, R.id.score_speak, R.id.score_star).forEach {
                rv.setInt(it, "setBackgroundColor", t.miniButton)
                rv.setInt(it, "setTextColor", t.miniButtonText)
            }
            // 每次渲染都显式设置四个按钮的背景色。
            val actionBg = mapOf(
                "down" to t.btnDown,
                "right" to t.btnRight, "up" to t.btnUp,
            )
            ACTION_VIEWS.forEach { (action, viewId) ->
                rv.setInt(viewId, "setBackgroundColor", actionBg[action] ?: t.btnUp)
                rv.setInt(viewId, "setTextColor", t.actionButtonText)
            }
        }

        private fun applySize(rv: RemoteViews, context: Context, widgetId: Int, word: String?) {
            val options = runCatching {
                AppWidgetManager.getInstance(context).getAppWidgetOptions(widgetId)
            }.getOrNull()
            val minW = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 240) ?: 240
            val minH = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 168) ?: 168
            val compact = minW < 220 || minH < 140
            val tiny = minH < 110
            val micro = minH < 90
            // 单词/词组：按长度自适应缩字（词组越长字号越小），并限 3 行
            rv.setFloat(
                R.id.score_word, "setTextSize",
                com.crushword.ui.WordFont.size(word ?: "", if (tiny) 15f else if (compact) 18f else 22f, min = 11f),
            )
            rv.setInt(R.id.score_word, "setMaxLines", 3)
            rv.setFloat(R.id.score_ph, "setTextSize", if (compact) 10f else 11f)
            rv.setFloat(R.id.score_def, "setTextSize", if (tiny) 10f else if (compact) 11f else 13f)
            rv.setFloat(R.id.score_fam, "setTextSize", if (compact) 10f else 11f)
            rv.setInt(R.id.score_def, "setMaxLines", if (compact || tiny) 1 else 2)
            ACTION_VIEWS.values.forEach { rv.setFloat(it, "setTextSize", if (compact) 10f else 11f) }
            listOf(R.id.score_copy, R.id.score_speak, R.id.score_star).forEach {
                rv.setFloat(it, "setTextSize", if (compact) 10f else 12f)
            }
            // 发音/复制/音标永远可见：小尺寸只缩字号、隐藏次要信息（熟悉度圆点/释义），不隐藏按钮行。
            rv.setViewVisibility(R.id.score_mini_row, View.VISIBLE)
            rv.setViewVisibility(R.id.score_ph, View.VISIBLE)
            if (tiny) {
                rv.setViewVisibility(R.id.score_fam, View.GONE)
                if (micro) rv.setViewVisibility(R.id.score_def, View.GONE)
                else rv.setViewVisibility(R.id.score_def, View.VISIBLE)
            } else {
                rv.setViewVisibility(R.id.score_fam, View.VISIBLE)
                rv.setViewVisibility(R.id.score_def, View.VISIBLE)
            }
        }

        private fun cardPendingIntent(
            context: Context, widgetId: Int, viewId: Int, action: WidgetClickAction, wordId: String?,
        ): PendingIntent? = when (action) {
            WidgetClickAction.NONE -> null
            WidgetClickAction.SPEAK -> actionPendingIntent(context, widgetId, viewId, "speak")
            WidgetClickAction.COPY -> actionPendingIntent(context, widgetId, viewId, "copy")
            WidgetClickAction.BROWSE, WidgetClickAction.STUDY -> {
                // 进 App 对应 Tab 并定位到当前词，不新开弹窗式独立页面。
                val target = if (action == WidgetClickAction.BROWSE) "browse" else "study"
                val i = Intent(context, MainActivity::class.java).apply {
                    putExtra(MainActivity.EXTRA_OPEN_BROWSE, true)
                    putExtra(MainActivity.EXTRA_BROWSE_WORD_ID, wordId)
                    putExtra(MainActivity.EXTRA_TARGET, target)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                PendingIntent.getActivity(context, widgetId + 300000, i,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            }
        }

        private fun errorViews(context: Context, t: Throwable): RemoteViews =
            RemoteViews(context.packageName, R.layout.score_widget).apply {
                setTextViewText(R.id.score_word, "诊断")
                setTextViewText(R.id.score_def, t.javaClass.simpleName + ": " + (t.message ?: ""))
                setViewVisibility(R.id.score_ph, View.GONE)
                setViewVisibility(R.id.score_fam, View.GONE)
            }

        private fun actionPendingIntent(
            context: Context, widgetId: Int, requestCode: Int, action: String,
        ): PendingIntent {
            val intent = Intent(context, ScoreActionReceiver::class.java).apply {
                this.action = ScoreActionReceiver.ACTION_SCORE
                putExtra(ScoreActionReceiver.EXTRA_WIDGET_ID, widgetId)
                putExtra(ScoreActionReceiver.EXTRA_ACTION, action)
            }
            return PendingIntent.getBroadcast(
                context, widgetId * 100 + requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        /** 熟悉度圆点 + 负面点数（没记住次数）；负分用实心点显示，累计次数以「-N」标注。 */
        private fun dots(f: Int, miss: Int = 0): String {
            val v = f.coerceIn(0, 5)
            val base = "●".repeat(v) + "○".repeat(5 - v)
            return if (miss > 0) "$base  -$miss" else base
        }
    }
}

/** 打分按钮的广播接收器：动作立即换词；⭐ 切换并在组件内显示反馈。 */
class ScoreActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_SCORE) return
        val widgetId = intent.getIntExtra(EXTRA_WIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return
        val action = intent.getStringExtra(EXTRA_ACTION) ?: return
        val pending = goAsync()
        scope.launch {
            try {
                val appContext = context.applicationContext
                val repo = ProgressRepository.get(appContext)
                when (action) {
                    "copy" -> {
                        repo.currentCard(widgetId)?.let {
                            CopyBridgeActivity.start(context, it.w, it.ph, it.d)
                        }
                    }
                    "speak" -> {
                        // 直接后台朗读，不启动 Activity，不会把 App 拉到前台。
                        repo.currentCard(widgetId)?.let { TtsHolder.speakAsync(appContext, it.w, it.wordId) }
                    }
                    "star" -> {
                        repo.currentCard(widgetId)?.let {
                            val nowStarred = repo.toggleStar(it.wordId)
                            CrushWordWidgetReceiver.setFeedback(
                                widgetId, if (nowStarred) "已标为重点 ★" else "已取消重点",
                            )
                            CrushWordWidgetReceiver.scheduleFeedbackClear(appContext, widgetId)
                        }
                    }
                    else -> {
                        // 打分切词：拿到新卡后，若开启「切词自动发音」则后台朗读新词。
                        // 只在这里触发（copy/speak/star 不算切词），避免重复朗读。
                        val result = repo.act(widgetId, action)
                        val autoSpeak = runCatching {
                            Preferences.get(appContext).widgetAutoSpeak.first()
                        }.getOrDefault(false)
                        if (autoSpeak) {
                            result.nextWord?.let { next ->
                                TtsHolder.speakAsync(appContext, next.w, next.wordId)
                            }
                        }
                    }
                }
                CrushWordWidgetReceiver.refreshAll(appContext)
            } catch (t: Throwable) {
                Log.e(TAG, "处理 $action 失败", t)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val TAG = "ScoreWidget"
        const val ACTION_SCORE = "com.crushword.action.SCORE"
        const val EXTRA_WIDGET_ID = "widgetId"
        const val EXTRA_ACTION = "action"
        private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    }
}
