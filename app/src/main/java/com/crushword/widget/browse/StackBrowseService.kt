package com.crushword.widget.browse

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import com.crushword.R
import com.crushword.data.BrowseCategory
import com.crushword.data.Candidate
import com.crushword.data.ProgressRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/** 方案 E：按 widgetId 的配置分类提供只读卡片。getViewAt 必须极快，不做网络/大计算。 */
class StackBrowseService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
        StackFactory(applicationContext, intent)

    class StackFactory(
        private val context: Context,
        intent: Intent,
    ) : RemoteViewsFactory {
        private val widgetId = intent.getIntExtra(
            AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID,
        )
        private var cards: List<Candidate> = emptyList()

        override fun onCreate() = Unit
        override fun onDataSetChanged() {
            cards = runBlocking {
                val category = StackBrowseConfig.categoryOf(context, widgetId).first()
                ProgressRepository.get(context).browse(category, BROWSE_LIMIT)
            }
        }
        override fun onDestroy() { cards = emptyList() }
        override fun getCount(): Int = cards.size
        override fun getViewAt(position: Int): RemoteViews? {
            val card = cards.getOrNull(position) ?: return null
            val rv = RemoteViews(context.packageName, R.layout.stack_browse_item)
            rv.setTextViewText(R.id.stack_word, card.w)
            rv.setTextViewText(R.id.stack_def, card.d.replace('\n', ' '))

            // 浏览模式角标 + 熟悉度：用一条文本呈现，避免额外 View。
            val dots = "●".repeat(card.familiarity) + "○".repeat(5 - card.familiarity)
            rv.setTextViewText(R.id.stack_meta, "浏览模式 · 不计入进度  $dots")

            // 点卡片 → 打开全屏刷题页（只读浏览，不改状态）
            val fillIn = Intent().putExtra(EXTRA_WORD_ID, card.wordId)
            rv.setOnClickFillInIntent(R.id.stack_root, fillIn)
            return rv
        }
        override fun getLoadingView(): RemoteViews? = null
        override fun getViewTypeCount(): Int = 1
        override fun getItemId(position: Int): Long = cards.getOrNull(position)?.wordId?.hashCode()?.toLong() ?: position.toLong()
        override fun hasStableIds(): Boolean = true

        companion object {
            const val BROWSE_LIMIT = 8
            const val EXTRA_WORD_ID = "wordId"
        }
    }
}
