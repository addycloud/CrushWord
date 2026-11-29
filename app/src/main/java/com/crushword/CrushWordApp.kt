package com.crushword

import android.app.Application
import android.util.Log
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.crushword.data.DeckRepository
import com.crushword.data.Preferences
import com.crushword.data.WordDatabase
import com.crushword.study.TtsHolder
import com.crushword.widget.CrushWordWidget
import com.crushword.widget.WidgetUpdateWorker
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

class CrushWordApp : Application() {

    companion object {
        private const val TAG = "CrushWordBoot"
    }

    /**
     * 主线程作用域：TextToSpeech 构造需要 Looper、Glance.update 也必须主线程。
     * CoroutineExceptionHandler 兜底：后台任务失败只记日志，绝不能升级成进程闪退。
     */
    private val appScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, t ->
            Log.e(TAG, "后台任务异常", t)
        }
    )

    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)

        // 提前初始化单例，避免 widget 冷启动时重复建库
        runCatching {
            WordDatabase.get(this)
            Preferences.get(this)
        }.onFailure { Log.e(TAG, "初始化单例失败", it) }

        // 后台预热 TTS 单例（必须在主线程，TextToSpeech 内部要 Looper）
        appScope.launch {
            runCatching { TtsHolder.warmup(this@CrushWordApp) }
                .onFailure { Log.e(TAG, "TTS 预热失败", it) }
        }

        // 首次启动导入内置 mini 词库（无网络兜底）
        appScope.launch {
            runCatching {
                DeckRepository.get(this@CrushWordApp).importBuiltinIfNeeded()
                val ids = GlanceAppWidgetManager(this@CrushWordApp)
                    .getGlanceIds(CrushWordWidget::class.java)
                ids.forEach { CrushWordWidget().update(this@CrushWordApp, it) }
            }.onFailure { Log.e(TAG, "导入内置词库/刷新小组件失败", it) }
        }

        // 每日一次兜底：清理僵尸 widget 占位 + 跨天队列重排 + 保持性复测
        runCatching {
            val req = PeriodicWorkRequestBuilder<WidgetUpdateWorker>(1, TimeUnit.DAYS)
                .setConstraints(Constraints.Builder().build())
                .build()
            WorkManager.getInstance(this).enqueueUniquePeriodicWork(
                "crushword_daily", ExistingPeriodicWorkPolicy.KEEP, req,
            )
        }.onFailure { Log.e(TAG, "注册每日任务失败", it) }
    }
}
