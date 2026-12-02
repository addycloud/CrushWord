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

        /**
         * 固定网格的 4 行 × 4 列格子 ID。预置在布局里，只改文字/可见性，
         * 不再用 addView —— 启动器复用视图时动态行会残留累加（翻页越翻越密）。
         */
        private val ROW_IDS = listOf(
            R.id.grid_row_0, R.id.grid_row_1, R.id.grid_row_2, R.id.grid_row_3,
        )
        private val CELL_IDS = listOf(
            listOf(R.id.cell_0_0, R.id.cell_0_1, R.id.cell_0_2, R.id.cell_0_3),
            listOf(R.id.cell_1_0, R.id.cell_1_1, R.id.cell_1_2, R.id.cell_1_3),
            listOf(R.id.cell_2_0, R.id.cell_2_1, R.id.cell_2_2, R.id.cell_2_3),
            listOf(R.id.cell_3_0, R.id.cell_3_1, R.id.cell_3_2, R.id.cell_3_3),
        )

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
            val list = deckCache?.takeIf { it.first == data.category.key }?.second ?: emptyList()
            val total = list.size

            val options = runCatching {
                AppWidgetManager.getInstance(context).getAppWidgetOptions(widgetId)
            }.getOrNull()
            val minW = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 240) ?: 240
            val minH = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 160) ?: 160
            val cols = gridCols(minW)
            val rows = gridRows(minH)
            val page = cols * rows

            // 页码标题：网格模式下索引按"页"推进
            val start = if (total > 0) indexOf(widgetId).mod(total) else 0
            val pages = if (total > 0) (total + page - 1) / page else 1
            val pageNo = if (total > 0) start / page + 1 else 1
            rv.setTextViewText(
                R.id.stack_title,
                "速览 · ${data.category.label} · ${total}词 · 第${pageNo}/${pages}页",
            )

            // 固定网格：先把所有行/格隐藏，再按当前尺寸显示 rows × cols 个。
            // 全程不 addView，翻页永远不会累加行。
            ROW_IDS.forEach { rv.setViewVisibility(it, View.GONE) }
            CELL_IDS.forEach { row -> row.forEach { rv.setViewVisibility(it, View.GONE) } }

            val diagnosis = if (total == 0) runCatching {
                CrushWordWidgetReceiver.emptyDiagnosis(context, Preferences.get(context))
            }.getOrDefault("请打开 App 导入词库") else ""

            if (total == 0) {
                rv.setViewVisibility(ROW_IDS[0], View.VISIBLE)
                rv.setViewVisibility(CELL_IDS[0][0], View.VISIBLE)
                rv.setTextViewText(CELL_IDS[0][0], "词库为空")
                rv.setTextViewTextSize(
                    CELL_IDS[0][0], android.util.TypedValue.COMPLEX_UNIT_SP, 12f,
                )
                rv.setTextColor(CELL_IDS[0][0], theme.word)
            } else {
                // 字号基准按行数定（行越多格子越矮，字必须越小），再按词长分档缩。
                val base = when (rows) { 2 -> 18f; 3 -> 14f; else -> 11f }
                for (r in 0 until rows) {
                    rv.setViewVisibility(ROW_IDS[r], View.VISIBLE)
                    for (c in 0 until cols) {
                        val id = CELL_IDS[r][c]
                        rv.setViewVisibility(id, View.VISIBLE)
                        val idx = (start + r * cols + c).mod(total)
                        val card = list[idx]
                        rv.setTextViewText(id, card.w)
                        rv.setTextViewTextSize(
                            id, android.util.TypedValue.COMPLEX_UNIT_SP,
                            com.crushword.ui.WordFont.size(card.w, base, min = 8f),
                        )
                        rv.setTextColor(id, theme.word)
                        cellPendingIntent(context, widgetId, data.category, card.wordId, r * cols + c)
                            ?.let { rv.setOnClickPendingIntent(id, it) }
                    }
                }
            }

            val fb = feedbackFor(widgetId)
            if (fb != null) {
                rv.setTextViewText(R.id.stack_feedback, fb)
                rv.setViewVisibility(R.id.stack_feedback, View.VISIBLE)
            } else if (total == 0) {
                rv.setTextViewText(R.id.stack_feedback, diagnosis)
                rv.setViewVisibility(R.id.stack_feedback, View.VISIBLE)
            } else {
                rv.setViewVisibility(R.id.stack_feedback, View.GONE)
            }

            // 主题色：根背景 + 格子文字色（格子底用统一卡片圆角图）
            rv.setInt(R.id.stack_widget_root, "setBackgroundColor", theme.background)
            rv.setFloat(R.id.stack_widget_root, "setAlpha", theme.opacity / 255f)
            rv.setInt(R.id.stack_title, "setTextColor", theme.phonetic)
            rv.setInt(R.id.stack_feedback, "setTextColor", theme.meta)
            rv.setFloat(R.id.stack_title, "setTextSize", if (minH < 110) 10f else 12f)
            listOf(R.id.stack_prev, R.id.stack_next).forEach {
                rv.setFloat(it, "setTextSize", if (minH < 110) 10f else 12f)
            }

            // 标题点击 = 配置分类；上一页/下一页
            rv.setOnClickPendingIntent(R.id.stack_title, configPendingIntent(context, widgetId))
            rv.setOnClickPendingIntent(R.id.stack_prev, actionPendingIntent(context, widgetId, R.id.stack_prev, "prev"))
            rv.setOnClickPendingIntent(R.id.stack_next, actionPendingIntent(context, widgetId, R.id.stack_next, "next"))
            return rv
        }

        /** 每格点击：跳 App 速览页并定位该词（按外观设置的点击动作分发）。 */
        private fun cellPendingIntent(
            context: Context, widgetId: Int, category: BrowseCategory, wordId: String, cellIndex: Int,
        ): PendingIntent? {
            val clickAction = runCatching {
                runBlocking { Preferences.get(context).cardClickAction.first() }
            }.getOrDefault(WidgetClickAction.BROWSE)
            return when (clickAction) {
                WidgetClickAction.NONE -> null
                else -> {
                    val i = Intent(context, com.crushword.MainActivity::class.java).apply {
                        putExtra(com.crushword.MainActivity.EXTRA_OPEN_BROWSE, true)
                        putExtra(com.crushword.MainActivity.EXTRA_BROWSE_WORD_ID, wordId)
                        putExtra(com.crushword.MainActivity.EXTRA_BROWSE_CATEGORY, category.key)
                        putExtra(com.crushword.MainActivity.EXTRA_TARGET, "browse")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    }
                    PendingIntent.getActivity(context, widgetId + cellIndex, i,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                }
            }
        }

        /** 按宽度定列数，按高度定行数：格数随小组件尺寸自适应。 */
        fun gridCols(minW: Int): Int = when {
            minW < 150 -> 2
            minW < 280 -> 3
            else -> 4
        }

        fun gridRows(minH: Int): Int = when {
            minH < 120 -> 2
            minH < 220 -> 3
            else -> 4
        }

        /** 单页格数（供翻页步长使用）。 */
        fun pageSize(context: Context, widgetId: Int): Int {
            val options = runCatching {
                AppWidgetManager.getInstance(context).getAppWidgetOptions(widgetId)
            }.getOrNull()
            val minW = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 240) ?: 240
            val minH = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 160) ?: 160
            return gridCols(minW) * gridRows(minH)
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
                rv.setTextViewText(R.id.stack_title, "速览 · 读取失败")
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
