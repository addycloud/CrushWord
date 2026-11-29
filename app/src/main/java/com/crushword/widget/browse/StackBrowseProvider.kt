package com.crushword.widget.browse

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.crushword.R
import com.crushword.study.StudyActivity

/** 方案 E：StackView 只读速览小组件（原生上下甩卡翻页，不写任何状态）。 */
class StackBrowseProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        appWidgetIds.forEach { updateOne(context, manager, it) }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        // 分类配置随 widgetId 留在 DataStore，删除后不会复活；无需清理。
    }

    companion object {
        fun updateOne(context: Context, manager: AppWidgetManager, widgetId: Int) {
            val rv = RemoteViews(context.packageName, R.layout.stack_browse_widget)

            // RemoteViewsService 适配器
            val serviceIntent = Intent(context, StackBrowseService::class.java).apply {
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
                // 不同 widgetId 的 Intent 必须 data 不同，否则系统复用同一个 adapter
                data = android.net.Uri.parse("crushword://stack/$widgetId")
            }
            rv.setRemoteAdapter(R.id.stack_view, serviceIntent)

            // 卡片点击模板：fillInIntent 注入 wordId，打开全屏页
            val template = Intent(context, StudyActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            rv.setPendingIntentTemplate(
                R.id.stack_view,
                PendingIntent.getActivity(context, widgetId, template, piFlags),
            )

            // 顶部标题点击 → 打开配置页
            val config = Intent(context, StackBrowseConfigActivity::class.java).apply {
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            rv.setOnClickPendingIntent(
                R.id.stack_title,
                PendingIntent.getActivity(context, widgetId + 100000, config,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE),
            )

            manager.updateAppWidget(widgetId, rv)
            manager.notifyAppWidgetViewDataChanged(widgetId, R.id.stack_view)
        }

        /** 数据变更后刷新所有 E 实例（A 打分 / 刷题 / 切词库后调用）。 */
        fun refreshAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(
                ComponentName(context, StackBrowseProvider::class.java),
            )
            ids.forEach { widgetId ->
                manager.notifyAppWidgetViewDataChanged(widgetId, R.id.stack_view)
            }
        }
    }
}
