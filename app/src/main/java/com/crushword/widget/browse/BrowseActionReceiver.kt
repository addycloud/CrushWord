package com.crushword.widget.browse

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.crushword.MainActivity
import com.crushword.data.Preferences
import com.crushword.data.ProgressRepository
import com.crushword.data.WidgetClickAction
import com.crushword.study.CopyBridgeActivity
import com.crushword.study.TtsHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** 速览组件点击分发：翻页/发音/标重点/复制/打开 App 定位。 */
class BrowseActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_BROWSE) return
        val widgetId = intent.getIntExtra(EXTRA_WIDGET_ID, -1)
        if (widgetId < 0) return
        val action = intent.getStringExtra(EXTRA_ACTION) ?: "open"
        val pending = goAsync()
        scope.launch {
            try {
                val app = context.applicationContext
                val repo = ProgressRepository.get(app)
                val category = StackBrowseConfig.categoryOf(app, widgetId).first()

                when (action) {
                    "prev", "next" -> {
                        // 不查库：只按"页"推进索引（格数随组件尺寸自适应），越界/取卡由渲染时的整叠缓存归一处理（快速连点零 IO）
                        val step = StackBrowseProvider.pageSize(app, widgetId)
                        val cur = StackBrowseProvider.indexOf(widgetId)
                        StackBrowseProvider.setIndex(widgetId, if (action == "next") cur + step else cur - step)
                        StackBrowseProvider.refreshOne(app, widgetId)
                    }
                    "speak" -> {
                        currentCard(app, category, widgetId)?.let { TtsHolder.speakAsync(app, it.w, it.wordId) }
                    }
                    "star" -> {
                        val card = currentCard(app, category, widgetId)
                        if (card != null) {
                            val nowStarred = repo.toggleStar(card.wordId)
                            StackBrowseProvider.setFeedback(
                                widgetId, if (nowStarred) "已标为重点 ★" else "已取消重点",
                            )
                            StackBrowseProvider.scheduleFeedbackClear(app, widgetId)
                        }
                        StackBrowseProvider.refreshOne(app, widgetId)
                    }
                    "copy" -> {
                        currentCard(app, category, widgetId)?.let { CopyBridgeActivity.start(context, it.w, it.ph, it.d) }
                    }
                    else -> {
                        // "open"：按外观设置里的点击动作分发
                        val wordId = intent.getStringExtra(EXTRA_WORD_ID)
                        when (Preferences.get(app).cardClickAction.first()) {
                            WidgetClickAction.SPEAK -> wordId?.let { id ->
                                repo.cardById(id)?.let { TtsHolder.speakAsync(app, it.w, it.wordId) }
                            }
                            WidgetClickAction.COPY -> wordId?.let { id ->
                                repo.cardById(id)?.let { CopyBridgeActivity.start(context, it.w, it.ph, it.d) }
                            }
                            WidgetClickAction.NONE -> Unit
                            WidgetClickAction.BROWSE, WidgetClickAction.STUDY -> {
                                val i = Intent(context, MainActivity::class.java).apply {
                                    putExtra(MainActivity.EXTRA_OPEN_BROWSE, true)
                                    putExtra(MainActivity.EXTRA_BROWSE_WORD_ID, wordId)
                                    putExtra(MainActivity.EXTRA_BROWSE_CATEGORY,
                                        intent.getStringExtra(EXTRA_CATEGORY))
                                    putExtra(MainActivity.EXTRA_TARGET, "browse")
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
                                        Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                }
                                context.startActivity(i)
                            }
                        }
                    }
                }
            } catch (t: Throwable) {
                Log.e(TAG, "速览点击处理失败", t)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val TAG = "BrowseWidget"
        const val ACTION_BROWSE = "com.crushword.action.BROWSE"
        const val EXTRA_WIDGET_ID = "widgetId"
        const val EXTRA_ACTION = "action"
        const val EXTRA_WORD_ID = "wordId"
        const val EXTRA_CATEGORY = "category"
        private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

        /** 当前卡：先走整叠缓存，miss 才回退查库单条。 */
        private suspend fun currentCard(
            app: android.content.Context, category: com.crushword.data.BrowseCategory, widgetId: Int,
        ): com.crushword.data.Candidate? =
            StackBrowseProvider.cachedCard(category.key, widgetId)
                ?: ProgressRepository.get(app).browseCardAt(category, StackBrowseProvider.indexOf(widgetId))
    }
}
