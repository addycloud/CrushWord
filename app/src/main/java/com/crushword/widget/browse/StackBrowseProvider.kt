package com.crushword.widget.browse

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import com.crushword.R
import com.crushword.widget.CrushWordWidgetReceiver
import com.crushword.data.BrowseCategory
import com.crushword.data.Candidate
import com.crushword.data.Preferences
import com.crushword.data.ProgressRepository
import com.crushword.data.WidgetClickAction
import com.crushword.data.WidgetTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * 只读速览小组件：经典 RemoteViews 单卡片 + 上一张/下一张按钮。
 * 不再使用 StackView/RemoteViewsService——那条链路在这台设备上会永远停在
 * "正在加载"，而打分组件同款纯 RemoteViews 路径一直稳定。
 */
class StackBrowseProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        appWidgetIds.forEach { updateOne(context, manager, it) }
    }

    companion object {
        private const val TAG = "StackBrowse"
        private const val FEEDBACK_MS = 1_800L

        /** 每个 widgetId 的浏览序号（进程内存态，重启后回到第 1 张）。 */
        private val indexes = ConcurrentHashMap<Int, Int>()

        /**
         * 整叠缓存：<categoryKey, 卡片列表>。快速翻页（▶/◀ 连点）直接走内存索引，
         * 不再每次点击都查库——此前每次点击要查分类+总数+单卡+⭐+主题共 5 次 IO，
         * 全部 runBlocking 同步阻塞，导致速览翻页极慢。
         * refreshAll（数据变更/换词库）时清空。
         */
        @Volatile
        private var deckCache: Pair<String, List<Candidate>>? = null

        /** ⭐ 状态缓存：wordId -> starred，避免快速翻页时逐卡查库。 */
        private val starCache = ConcurrentHashMap<String, Boolean>()

        /** ⭐ 等动作后的即时反馈文案（widget 内显示，后台 Toast 会被系统拦截）。 */
        private val feedbacks = ConcurrentHashMap<Int, Pair<String, Long>>()

        private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

        fun indexOf(widgetId: Int): Int = indexes[widgetId] ?: 0

        fun setIndex(widgetId: Int, index: Int) { indexes[widgetId] = index.coerceAtLeast(0) }

        /** 从整叠缓存取当前卡（发音/复制/⭐用）；缓存 miss 返回 null，由调用方回退查库。 */
        internal fun cachedCard(categoryKey: String, widgetId: Int): Candidate? =
            deckCache?.takeIf { it.first == categoryKey }?.second?.getOrNull(indexOf(widgetId))

        fun setFeedback(widgetId: Int, text: String) {
            feedbacks[widgetId] = text to System.currentTimeMillis()
        }

        private fun feedbackFor(widgetId: Int): String? {
            val f = feedbacks[widgetId] ?: return null
            return if (System.currentTimeMillis() - f.second < FEEDBACK_MS) f.first
            else { feedbacks.remove(widgetId); null }
        }

        // ---------- 数据读取（一次只取 1 条，任何异常都渲染成可读文本） ----------

        private data class BrowseData(val card: Candidate?, val category: BrowseCategory, val total: Int)

        private fun loadCard(context: Context, widgetId: Int): BrowseData {
            var card: Candidate? = null
            var category = BrowseCategory.ALL
            var total = 0
            runCatching {
                runBlocking {
                    category = StackBrowseConfig.categoryOf(context, widgetId).first()
                    if (category.key != deckCache?.first) {
                        // 缓存未命中才查库整叠；翻页永远走内存，速度与连点次数无关
                        deckCache = category.key to ProgressRepository.get(context).browse(category, 500)
                        starCache.clear()
                    }
                    val list = deckCache?.second ?: emptyList()
                    total = list.size
                    if (total > 0) {
                        val idx = indexOf(widgetId).mod(total)
                        card = list[idx]
                        setIndex(widgetId, idx)
                    }
                }
            }.onFailure { t ->
                Log.e(TAG, "速览读取失败 widget=$widgetId", t)
                card = Candidate(
                    "__error__", "读取失败", "", "", t.javaClass.simpleName + ": " + (t.message ?: ""),
                    0, "LEARNING", 0L,
                )
            }
            return BrowseData(card, category, total)
        }

        /** ⭐ 状态：先查缓存，miss 才查库并回填（用于渲染）。 */
        private fun starredOfCached(context: Context, wordId: String): Boolean {
            starCache[wordId]?.let { return it }
            val v = runCatching {
                runBlocking { ProgressRepository.get(context).isStarred(wordId) }
            }.getOrDefault(false)
            starCache[wordId] = v
            return v
        }

        fun buildRemoteViews(context: Context, widgetId: Int): RemoteViews {
            val rv = RemoteViews(context.packageName, R.layout.stack_browse_widget)
            val theme = runCatching {
                runBlocking { Preferences.get(context).widgetThemeFor("browse").first() }
            }.getOrDefault(WidgetTheme())

            val data = loadCard(context, widgetId)
            val card = data.card

            rv.setTextViewText(
                R.id.stack_title,
                "速览 · ${data.category.label} · ${indexOf(widgetId) + 1}/${data.total}",
            )

            if (card == null) {
                rv.setTextViewText(R.id.stack_word, "词库为空")
                rv.setTextViewText(
                    R.id.stack_def,
                    runCatching {
                        CrushWordWidgetReceiver.emptyDiagnosis(context, Preferences.get(context))
                    }.getOrDefault("请打开 App 导入词库"),
                )
                rv.setViewVisibility(R.id.stack_ph, View.GONE)
                rv.setViewVisibility(R.id.stack_meta, View.GONE)
                rv.setTextViewText(R.id.stack_star, "☆")
            } else if (card.wordId == "__error__") {
                rv.setTextViewText(R.id.stack_word, "读取失败")
                rv.setTextViewText(R.id.stack_def, card.d)
                rv.setViewVisibility(R.id.stack_ph, View.GONE)
                rv.setViewVisibility(R.id.stack_meta, View.GONE)
                rv.setTextViewText(R.id.stack_star, "☆")
            } else {
                rv.setTextViewText(R.id.stack_word, card.w)
                rv.setTextViewText(R.id.stack_ph, card.ph)
                rv.setViewVisibility(R.id.stack_ph, if (card.ph.isBlank()) View.GONE else View.VISIBLE)
                rv.setTextViewText(
                    R.id.stack_meta,
                    "●".repeat(card.familiarity.coerceIn(0, 5)) +
                        "○".repeat(5 - card.familiarity.coerceIn(0, 5)),
                )
                rv.setViewVisibility(R.id.stack_meta, View.VISIBLE)
                rv.setTextViewText(R.id.stack_def, card.d.replace('\n', ' '))
                val starred = starredOfCached(context, card.wordId)
                rv.setTextViewText(R.id.stack_star, if (starred) "★" else "☆")
            }

            val fb = feedbackFor(widgetId)
            if (fb != null) {
                rv.setTextViewText(R.id.stack_feedback, fb)
                rv.setViewVisibility(R.id.stack_feedback, View.VISIBLE)
            } else {
                rv.setViewVisibility(R.id.stack_feedback, View.GONE)
            }

            // 主题色
            rv.setInt(R.id.stack_widget_root, "setBackgroundColor", theme.background)
            // 整体透明度：作用于整个组件根 View（含文字按钮），一键全局生效
            rv.setFloat(R.id.stack_widget_root, "setAlpha", theme.opacity / 255f)
            rv.setInt(R.id.stack_title, "setTextColor", theme.phonetic)
            rv.setInt(R.id.stack_word, "setTextColor", theme.word)
            rv.setInt(R.id.stack_ph, "setTextColor", theme.phonetic)
            rv.setInt(R.id.stack_def, "setTextColor", theme.definition)
            rv.setInt(R.id.stack_meta, "setTextColor", theme.phonetic)
            rv.setInt(R.id.stack_feedback, "setTextColor", theme.meta)
            listOf(R.id.stack_prev, R.id.stack_next, R.id.stack_speak, R.id.stack_star).forEach {
                rv.setInt(it, "setBackgroundColor", theme.miniButton)
                rv.setInt(it, "setTextColor", theme.miniButtonText)
            }

            // 释义太长时缩小字号并截断，保证按钮区域不被挤占
            val defLen = card?.d?.length ?: 0
            if (defLen > 40) {
                rv.setFloat(R.id.stack_def, "setTextSize", if (defLen > 90) 10f else 11f)
                rv.setInt(R.id.stack_def, "setMaxLines", 2)
            }

            // 按高度自适应缩放：按钮永远可见，小尺寸只缩字号/隐藏释义，不隐藏按钮行。
            val options = runCatching {
                AppWidgetManager.getInstance(context).getAppWidgetOptions(widgetId)
            }.getOrNull()
            val minH = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 160) ?: 160
            val tiny = minH < 110
            val micro = minH < 90
            // 单词/词组：按长度自适应缩字（词组越长字号越小），并限 3 行
            val wordBase = if (tiny) 16f else if (minH < 150) 20f else 24f
            rv.setFloat(
                R.id.stack_word, "setTextSize",
                com.crushword.ui.WordFont.size(card?.w ?: "", wordBase, min = 11f),
            )
            rv.setInt(R.id.stack_word, "setMaxLines", 3)
            rv.setFloat(R.id.stack_ph, "setTextSize", if (tiny) 9f else 11f)
            rv.setFloat(R.id.stack_title, "setTextSize", if (tiny) 10f else 12f)
            if (micro) {
                rv.setViewVisibility(R.id.stack_def, View.GONE)
                rv.setViewVisibility(R.id.stack_meta, View.GONE)
            } else if (tiny) {
                rv.setViewVisibility(R.id.stack_def, View.VISIBLE)
                rv.setInt(R.id.stack_def, "setMaxLines", 1)
                rv.setViewVisibility(R.id.stack_meta, View.GONE)
            }
            listOf(R.id.stack_prev, R.id.stack_next, R.id.stack_speak, R.id.stack_star).forEach {
                rv.setFloat(it, "setTextSize", if (tiny) 10f else 12f)
            }

            // 卡片文字区点击 = 外观设置里的点击动作
            val clickAction = runCatching {
                runBlocking { Preferences.get(context).cardClickAction.first() }
            }.getOrDefault(WidgetClickAction.BROWSE)
            val wordId = card?.takeIf { it.wordId != "__error__" }?.wordId
            listOf(R.id.stack_word, R.id.stack_ph, R.id.stack_def, R.id.stack_meta).forEach { id ->
                cardPendingIntent(context, widgetId, id, clickAction, wordId, data.category)
                    ?.let { rv.setOnClickPendingIntent(id, it) }
            }
            // 标题点击 = 配置分类
            rv.setOnClickPendingIntent(R.id.stack_title, configPendingIntent(context, widgetId))
            // 四个按钮
            rv.setOnClickPendingIntent(R.id.stack_prev, actionPendingIntent(context, widgetId, R.id.stack_prev, "prev"))
            rv.setOnClickPendingIntent(R.id.stack_next, actionPendingIntent(context, widgetId, R.id.stack_next, "next"))
            rv.setOnClickPendingIntent(R.id.stack_speak, actionPendingIntent(context, widgetId, R.id.stack_speak, "speak"))
            rv.setOnClickPendingIntent(R.id.stack_star, actionPendingIntent(context, widgetId, R.id.stack_star, "star"))
            return rv
        }

        private fun cardPendingIntent(
            context: Context, widgetId: Int, viewId: Int,
            action: WidgetClickAction, wordId: String?, category: BrowseCategory,
        ): PendingIntent? = when (action) {
            WidgetClickAction.NONE -> null
            WidgetClickAction.SPEAK -> actionPendingIntent(context, widgetId, viewId, "speak")
            WidgetClickAction.COPY -> actionPendingIntent(context, widgetId, viewId, "copy")
            else -> {
                val i = Intent(context, com.crushword.MainActivity::class.java).apply {
                    putExtra(com.crushword.MainActivity.EXTRA_OPEN_BROWSE, true)
                    putExtra(com.crushword.MainActivity.EXTRA_BROWSE_WORD_ID, wordId)
                    putExtra(com.crushword.MainActivity.EXTRA_BROWSE_CATEGORY, category.key)
                    putExtra(com.crushword.MainActivity.EXTRA_TARGET, "browse")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                PendingIntent.getActivity(context, widgetId + viewId, i,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            }
        }

        private fun configPendingIntent(context: Context, widgetId: Int): PendingIntent {
            val i = Intent(context, StackBrowseConfigActivity::class.java).apply {
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            return PendingIntent.getActivity(context, widgetId + 100000, i,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }

        private fun actionPendingIntent(
            context: Context, widgetId: Int, requestCode: Int, action: String,
        ): PendingIntent {
            val intent = Intent(context, BrowseActionReceiver::class.java).apply {
                this.action = BrowseActionReceiver.ACTION_BROWSE
                putExtra(BrowseActionReceiver.EXTRA_WIDGET_ID, widgetId)
                putExtra(BrowseActionReceiver.EXTRA_ACTION, action)
            }
            return PendingIntent.getBroadcast(
                context, widgetId * 200 + requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        private fun updateOneInternal(context: Context, widgetId: Int) {
            try {
                manager(context).updateAppWidget(widgetId, buildRemoteViews(context, widgetId))
            } catch (t: Throwable) {
                Log.e(TAG, "更新速览 widget $widgetId 失败", t)
                val rv = RemoteViews(context.packageName, R.layout.stack_browse_widget)
                rv.setTextViewText(R.id.stack_word, "读取失败")
                rv.setTextViewText(R.id.stack_def, t.javaClass.simpleName + ": " + (t.message ?: ""))
                manager(context).updateAppWidget(widgetId, rv)
            }
        }

        fun updateOne(context: Context, manager: AppWidgetManager, widgetId: Int) = updateOneInternal(context, widgetId)

        /** 数据变更后刷新所有速览实例（并清空整叠缓存，强制重查）。 */
        fun refreshAll(context: Context) {
            deckCache = null
            starCache.clear()
            currentIds(context).forEach { updateOneInternal(context, it) }
        }

        /** 后台协程里刷新单个实例。 */
        suspend fun refreshOne(context: Context, widgetId: Int) = withContext(Dispatchers.IO) {
            runCatching { updateOneInternal(context, widgetId) }
        }

        fun currentIds(context: Context): IntArray =
            manager(context).getAppWidgetIds(ComponentName(context, StackBrowseProvider::class.java))

        private fun manager(context: Context) = AppWidgetManager.getInstance(context)

        /** 反馈文案显示短暂时间后自动恢复。 */
        fun scheduleFeedbackClear(context: Context, widgetId: Int) {
            Handler(Looper.getMainLooper()).postDelayed({
                scope.launch {
                    feedbacks.remove(widgetId)
                    refreshOne(context, widgetId)
                }
            }, FEEDBACK_MS)
        }
    }
}
