package com.crushword.widget

import android.content.Context
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.crushword.data.Preferences
import com.crushword.data.ProgressRepository
import com.crushword.data.WordDatabase
import kotlinx.coroutines.flow.first

/**
 * 每日一次兜底：清僵尸占位、保持性复测、刷新所有 widget。
 * 不做高频轮询——日常点按在 ActionCallback 里同步写库 + update，不依赖这里。
 */
class WidgetUpdateWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result = try {
        val dao = WordDatabase.get(applicationContext).wordDao()
        val now = System.currentTimeMillis()
        // TTL 24h 清理僵尸 widget 占位
        dao.purgeStaleSessions(now - 24L * 3600_000)
        // 掌握后 30 天保持性复测（V2 设置页可关）
        if (Preferences.get(applicationContext).recheckEnabled.first()) {
            ProgressRepository.get(applicationContext).recheckMastered(now)
        }

        val manager = GlanceAppWidgetManager(applicationContext)
        manager.getGlanceIds(CrushWordWidget::class.java).forEach { id ->
            CrushWordWidget().update(applicationContext, id)
        }
        Result.success()
    } catch (_: Exception) {
        Result.retry()
    }
}
