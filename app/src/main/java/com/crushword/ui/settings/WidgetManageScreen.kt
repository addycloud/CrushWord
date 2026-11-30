package com.crushword.ui.settings

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.crushword.widget.CrushWordWidgetReceiver
import com.crushword.widget.browse.StackBrowseConfigActivity
import com.crushword.widget.browse.StackBrowseProvider
import kotlinx.coroutines.launch

data class WidgetInstance(val id: Int, val type: String)

/** 小组件管理：列出两类已添加实例，支持配置（E）/刷新。 */
@Composable
fun WidgetManageScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var instances by remember { mutableStateOf<List<WidgetInstance>>(emptyList()) }

    fun refresh() {
        val manager = AppWidgetManager.getInstance(context)
        val score = manager.getAppWidgetIds(ComponentName(context, com.crushword.widget.CrushWordWidgetReceiver::class.java))
        val browse = manager.getAppWidgetIds(ComponentName(context, StackBrowseProvider::class.java))
        instances = score.map { WidgetInstance(it, "score") } + browse.map { WidgetInstance(it, "browse") }
    }
    LaunchedEffect(Unit) { refresh() }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text("在桌面长按空白处添加小组件。每个实例可单独设置外观（颜色 / 透明度）：", style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(16.dp))
        if (instances.isEmpty()) {
            Text("本机暂无已添加的小组件", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        instances.forEach { inst ->
            Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(if (inst.type == "score") "打分 · 四向点按" else "速览 · 只读浏览")
                        Text("ID: ${inst.id}", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = {
                            WidgetAppearanceActivity.start(context, inst.type)
                        }) { Text("外观") }
                        if (inst.type == "browse") {
                            TextButton(onClick = { StackBrowseConfigActivity.start(context, inst.id) }) { Text("配置") }
                        }
                        TextButton(onClick = {
                            scope.launch {
                                if (inst.type == "score") {
                                    CrushWordWidgetReceiver.refreshAll(context)
                                } else {
                                    val manager = AppWidgetManager.getInstance(context)
                                    StackBrowseProvider.updateOne(context, manager, inst.id)
                                }
                            }
                        }) { Text("刷新") }
                    }
                }
            }
        }
    }
}
