package com.crushword.study

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import com.crushword.data.ProgressRepository
import com.crushword.ui.study.StudyCardScreen

/** 全屏刷题页：复用首页同一套四向滑动卡片。 */
class StudyActivity : ComponentActivity() {
    private val widgetId = 1000000 // 全屏页用固定虚拟 widgetId，与桌面实例隔离
    private var lastActAt = 0L
    private var actionHandler: ((String) -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val repo = ProgressRepository.get(this)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                StudyCardScreen(
                    repo = repo,
                    widgetId = widgetId,
                    onFinish = { finish() },
                    onActionReady = { handler -> actionHandler = handler },
                )
            }
        }
    }

    /** 键盘方向键 + 无障碍按键，与手势共用同一入口，保证当前卡同步推进。 */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(event)
        val now = System.currentTimeMillis()
        if (now - lastActAt < 250L) return true
        val action = when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> "left"
            KeyEvent.KEYCODE_DPAD_RIGHT -> "right"
            KeyEvent.KEYCODE_DPAD_UP -> "up"
            KeyEvent.KEYCODE_DPAD_DOWN -> "down"
            else -> return super.dispatchKeyEvent(event)
        }
        lastActAt = now
        actionHandler?.invoke(action)
        return true
    }
}
