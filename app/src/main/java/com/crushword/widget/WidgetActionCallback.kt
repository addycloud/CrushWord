package com.crushword.widget

import android.content.Context
import androidx.glance.GlanceId
import androidx.glance.appwidget.AppWidgetId
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.state.PreferencesGlanceStateDefinition
import com.crushword.data.ProgressRepository
import com.crushword.study.CopyBridgeActivity
import com.crushword.study.SpeakActivity

/**
 * 四向动作 + 复制 + 发音 + 撤销的唯一回调入口。
 * 关键：动作参数只传字符串，不把当前单词写死进 PendingIntent；当前卡从 Room 读。
 */
object WidgetActionCallback : ActionCallback {

    val KEY_ACTION = androidx.glance.action.ActionParameters.Key<String>("action")

    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: androidx.glance.action.ActionParameters) {
        val widgetId = (glanceId as? AppWidgetId)?.appWidgetId ?: return
        val repo = ProgressRepository.get(context)
        val action = parameters[KEY_ACTION] ?: return

        // 复制/发音不改进度，直接拉起前台透明页（小组件 PendingIntent 允许启动 Activity）
        if (action == "copy" || action == "speak") {
            val card = repo.currentCard(widgetId) ?: return
            if (action == "copy") CopyBridgeActivity.start(context, card.w, card.ph, card.d)
            else SpeakActivity.start(context, card.w, card.wordId)
            return
        }

        // 打分 / 撤销：在 Repository 的锁 + 事务里完成，这里只负责写渲染镜像 + 触发刷新
        val result = if (action == "undo") repo.undo(widgetId) else repo.act(widgetId, action)

        result.nextWord?.let { card ->
            updateAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId) { p ->
                val m = p.toMutablePreferences()
                m[WidgetStateKeys.WORD] = card.w
                m[WidgetStateKeys.PHONETIC] = card.ph
                m[WidgetStateKeys.DEF] = card.d
                m[WidgetStateKeys.FAMILIARITY] = card.familiarity
                m[WidgetStateKeys.FEEDBACK] = result.feedback
                m[WidgetStateKeys.CAN_UNDO] = result.canUndo
                m[WidgetStateKeys.UNDO_AT] = System.currentTimeMillis()
                m
            }
        } ?: run {
            // 无下一张（全部掌握/空词库）：仍要写反馈文字，否则看不到任何变化
            updateAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId) { p ->
                val m = p.toMutablePreferences()
                m[WidgetStateKeys.FEEDBACK] = result.feedback
                m[WidgetStateKeys.CAN_UNDO] = false
                m
            }
        }

        // 刷新所有已放置实例，让桌面各处显示同步
        val manager = GlanceAppWidgetManager(context)
        CrushWordWidget().update(context, glanceId)
        manager.getGlanceIds(CrushWordWidget::class.java).forEach { id ->
            if (id != glanceId) CrushWordWidget().update(context, id)
        }
    }
}

/** 供 Glance 合成的 action（点击时带动作参数）。 */
fun wordAction(action: String) = actionRunCallback<WidgetActionCallback>(
    androidx.glance.action.actionParametersOf(WidgetActionCallback.KEY_ACTION to action),
)
