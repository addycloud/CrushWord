package com.crushword.widget.browse

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.crushword.data.BrowseCategory
import kotlinx.coroutines.launch

/** 方案 E 的配置 Activity：按 widgetId 选分类。 */
class StackBrowseConfigActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED, intent) // 默认取消；点"完成"再改为 OK
        val widgetId = intent?.getIntExtra(
            AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID,
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) { finish(); return }

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                ConfigScreen(widgetId, onDone = { category ->
                    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
                        StackBrowseConfig.setCategory(this@StackBrowseConfigActivity, widgetId, category)
                        val manager = AppWidgetManager.getInstance(this@StackBrowseConfigActivity)
                        StackBrowseProvider.updateOne(this@StackBrowseConfigActivity, manager, widgetId)
                        val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
                        setResult(RESULT_OK, result)
                        finish()
                    }
                })
            }
        }
    }

    companion object {
        fun start(context: Context, widgetId: Int) {
            context.startActivity(Intent(context, StackBrowseConfigActivity::class.java).apply {
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            })
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConfigScreen(widgetId: Int, onDone: (BrowseCategory) -> Unit) {
    var selected by remember { mutableStateOf(BrowseCategory.UNFAMILIAR) }
    Scaffold(topBar = { TopAppBar(title = { Text("速览小组件 · 选择分类") }) }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).padding(16.dp)) {
            Text("小组件 #$widgetId · 上下甩卡翻页，滑动不改进度", color = LocalContentColor.current.copy(alpha = 0.7f))
            Spacer(Modifier.height(16.dp))
            BrowseCategory.entries.forEach { c ->
                Row(
                    Modifier.fillMaxWidth().clickable { selected = c }.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected == c, onClick = { selected = c })
                    Spacer(Modifier.width(8.dp))
                    Text("${c.label}  (${c.key})")
                }
            }
            Spacer(Modifier.height(24.dp))
            Button(onClick = { onDone(selected) }, modifier = Modifier.fillMaxWidth()) { Text("完成") }
        }
    }
}
