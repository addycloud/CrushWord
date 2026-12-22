package com.crushword.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crushword.data.FamiliarityBand
import com.crushword.data.Stats

/**
 * 统计页：学习概览 + 今日打卡 + 动作累计 + 近 7 天复习 + 按熟悉度导出。
 * 内容较多，整页可上下滚动；导出文件由 Activity 侧用 SAF 写入。
 */
@Composable
fun StatsScreen(
    stats: Stats?,
    dailyGoal: Int = 20,
    exportCount: Int = 0,
    onExport: (Set<FamiliarityBand>) -> Unit = {},
) {
    if (stats == null) {
        Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
        return
    }
    var selected by remember { mutableStateOf<Set<FamiliarityBand>>(emptySet()) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text("学习概览", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatCard("已掌握", stats.mastered, Color(0xFF4338CA), Modifier.weight(1f))
            StatCard("学习中", stats.learning, Color(0xFF15803D), Modifier.weight(1f))
            StatCard("未学习", stats.unknown, Color(0xFF6B7280), Modifier.weight(1f))
        }
        Spacer(Modifier.height(16.dp))
        // 今日打卡进度
        val progress = (stats.todayReviews.coerceAtLeast(0).toFloat() / dailyGoal).coerceIn(0f, 1f)
        Card(
            Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF2A2F3B)),
        ) {
            Column(Modifier.fillMaxWidth().padding(14.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("今日打卡", style = MaterialTheme.typography.titleSmall, color = Color.White)
                    Spacer(Modifier.weight(1f))
                    Text("${stats.todayReviews} / $dailyGoal", style = MaterialTheme.typography.bodyMedium, color = Color(0xFF8FB0FF))
                }
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth().height(8.dp),
                    color = Color(0xFF5B6DF5),
                    trackColor = Color(0xFF3A4150),
                )
                Spacer(Modifier.height(8.dp))
                Text("连续打卡 ${stats.streakDays} 天 · 目标可在设置页调整",
                    style = MaterialTheme.typography.bodySmall, color = Color(0xFF9AA4B8))
            }
        }
        Spacer(Modifier.height(24.dp))
        Text("动作累计", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(12.dp))
        BarChart(
            bars = listOf(
                Bar("熟悉+1", stats.right, Color(0xFF15803D)),
                Bar("已掌握", stats.up, Color(0xFF4338CA)),
                Bar("没记住", stats.down, Color(0xFFB91C1C)),
                Bar("撤销", stats.undo, Color(0xFF6B7280)),
            ),
            modifier = Modifier.fillMaxWidth().height(180.dp),
        )
        Spacer(Modifier.height(24.dp))
        Text("近 7 天复习", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        val days = stats.recentDays.entries.sortedByDescending { it.key }.take(7).reversed()
        if (days.isEmpty()) {
            Text("暂无记录", color = Color.Gray)
        } else {
            BarChart(days.map { Bar(it.key.takeLast(5), it.value, Color(0xFF5B6DF5)) },
                modifier = Modifier.fillMaxWidth().height(140.dp))
        }

        Spacer(Modifier.height(28.dp))
        Text("导出单词", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        Text("选择熟悉程度，导出为 txt（一行一个单词，不含释义）",
            style = MaterialTheme.typography.bodySmall, color = Color(0xFF9AA4B8))
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FamiliarityBand.entries.forEach { band ->
                FilterChip(
                    selected = selected.contains(band),
                    onClick = {
                        selected = if (selected.contains(band)) selected - band else selected + band
                    },
                    label = { Text(band.label) },
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = { onExport(selected) },
            enabled = selected.isNotEmpty(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (selected.isEmpty()) "请先选择熟悉程度" else "导出所选（${selected.size} 档）")
        }
        if (exportCount > 0) {
            Spacer(Modifier.height(6.dp))
            Text("上次已导出 $exportCount 个单词", style = MaterialTheme.typography.bodySmall, color = Color(0xFF6EE7B7))
        }
        Spacer(Modifier.height(24.dp))
    }
}

private data class Bar(val label: String, val value: Int, val color: Color)

@Composable
private fun StatCard(label: String, value: Int, color: Color, modifier: Modifier = Modifier) {
    Card(modifier = modifier, colors = CardDefaults.cardColors(containerColor = color.copy(alpha = 0.18f))) {
        Column(Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(value.toString(), fontSize = 28.sp, fontWeight = FontWeight.Bold, color = color)
            Text(label, style = MaterialTheme.typography.bodySmall, color = Color.Gray)
        }
    }
}

@Composable
private fun BarChart(bars: List<Bar>, modifier: Modifier = Modifier) {
    val max = (bars.maxOfOrNull { it.value } ?: 0).coerceAtLeast(1)
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
        bars.forEach { bar ->
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(bar.value.toString(), style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(((bar.value.toFloat() / max) * 110f).dp.coerceAtLeast(2.dp))
                        .background(bar.color, androidx.compose.foundation.shape.RoundedCornerShape(4.dp)),
                )
                Text(bar.label, style = MaterialTheme.typography.labelSmall, color = Color.Gray, maxLines = 1)
            }
        }
    }
}
