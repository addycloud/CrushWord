package com.crushword.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crushword.data.Stats

/** V2 统计页：无第三方图表库，用 Compose Box 画柱状图。 */
@Composable
fun StatsScreen(stats: Stats?) {
    if (stats == null) {
        Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
        return
    }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text("学习概览", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatCard("已掌握", stats.mastered, Color(0xFF4338CA), Modifier.weight(1f))
            StatCard("学习中", stats.learning, Color(0xFF15803D), Modifier.weight(1f))
            StatCard("陌生", stats.unknown, Color(0xFFB91C1C), Modifier.weight(1f))
        }
        Spacer(Modifier.height(24.dp))
        Text("动作累计", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(12.dp))
        BarChart(
            bars = listOf(
                Bar("← 生疏", stats.left, Color(0xFFB45309)),
                Bar("→ 熟悉", stats.right, Color(0xFF15803D)),
                Bar("↑ 掌握", stats.up, Color(0xFF4338CA)),
                Bar("↓ 陌生", stats.down, Color(0xFFB91C1C)),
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
