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

/** 调系统 requestPinAppWidget 直接把小组件钉到桌面；启动器不支持时返回 false。 */
private fun pinToHome(context: Context, provider: Class<*>, label: String) {
    val manager = AppWidgetManager.getInstance(context)
    val ok = runCatching {
        manager.requestPinAppWidget(ComponentName(context, provider), null, null)
    }.getOrDefault(false)
    android.widget.Toast.makeText(
        context,
        if (ok) "$label 已请求添加到桌面，请在桌面确认" else "当前桌面启动器不支持一键添加，请长按桌面空白处手动添加",
        android.widget.Toast.LENGTH_LONG,
    ).show()
}

/** 小组件管理：一键添加到桌面 + 列出两类已添加实例，支持外观（E）/配置/刷新。 */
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
    // 桌面确认添加/删除实例后回到本页时自动刷新列表
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) refresh()
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text("添加小组件到桌面：", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { pinToHome(context, com.crushword.widget.CrushWordWidgetReceiver::class.java, "打分小组件") },
                modifier = Modifier.weight(1f),
            ) { Text("＋ 打分组件") }
            Button(
                onClick = { pinToHome(context, StackBrowseProvider::class.java, "速览小组件") },
                modifier = Modifier.weight(1f),
            ) { Text("＋ 速览组件") }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            "部分桌面（如 Microsoft Launcher）可能弹出确认框，点桌面上的确认即可；若启动器不支持一键添加，可长按桌面空白处 → 小组件手动添加。已添加实例可单独设置外观（颜色 / 透明度）：",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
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
