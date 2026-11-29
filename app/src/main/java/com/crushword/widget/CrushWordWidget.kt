package com.crushword.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.RowScope
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.crushword.R
import com.crushword.data.ProgressRepository
import com.crushword.study.StudyActivity
import androidx.glance.action.actionStartActivity

/**
 * 小组件 A（打分）。SizeMode.Exact 让 Glance 把每个尺寸的实际 dp 传给 LocalSize，
 * 我们据此做三档裁剪，而不是按格数硬编码。
 */
class CrushWordWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        // 首次绑定 / 无 currentWordId 时，先占位抽一张词；之后每次都实时读 Room（不走时间缓存）
        ensureWord(context, id)
        val state = getAppWidgetState(context, PreferencesGlanceStateDefinition, id)
        provideContent { GlanceTheme { WidgetContent(state) } }
    }

    private suspend fun ensureWord(context: Context, id: GlanceId) {
        val widgetId = (id as? androidx.glance.appwidget.AppWidgetId)?.appWidgetId ?: return
        val repo = ProgressRepository.get(context)
        if (repo.currentCard(widgetId) == null) return
        // 把当前卡镜像写进 state（供渲染读），Room 才是权威
        val card = repo.currentCard(widgetId) ?: return
        androidx.glance.appwidget.state.updateAppWidgetState(context, PreferencesGlanceStateDefinition, id) { p ->
            val m = p.toMutablePreferences()
            m[WidgetStateKeys.WORD] = card.w
            m[WidgetStateKeys.PHONETIC] = card.ph
            m[WidgetStateKeys.DEF] = card.d
            m[WidgetStateKeys.FAMILIARITY] = card.familiarity
            m
        }
    }
}

class CrushWordWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = CrushWordWidget()
}

@Composable
private fun WidgetContent(state: Preferences) {
    val ctx = LocalContext.current
    val wDp = LocalSize.current.width.value
    val hDp = LocalSize.current.height.value
    val tier = tierFor(wDp, hDp)

    val word = state[WidgetStateKeys.WORD] ?: "—"
    val ph = state[WidgetStateKeys.PHONETIC] ?: ""
    val def = state[WidgetStateKeys.DEF] ?: ""
    val fam = state[WidgetStateKeys.FAMILIARITY] ?: 0
    val feedback = state[WidgetStateKeys.FEEDBACK] ?: ""
    val canUndo = state[WidgetStateKeys.CAN_UNDO] == true
    val undoAt = state[WidgetStateKeys.UNDO_AT] ?: 0L
    val undoVisible = canUndo && System.currentTimeMillis() - undoAt <= 5_000L

    val wordSp = when (tier) {
        SizeTier.FULL -> 26.sp
        SizeTier.COMPACT -> 21.sp
        SizeTier.MINIMAL -> 17.sp
    }
    val defSp = when (tier) {
        SizeTier.FULL -> 14.sp
        else -> 12.sp
    }

    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(android.graphics.Color.parseColor("#1E2433"))
            .cornerRadius(16.dp)
            .padding(12.dp),
        verticalAlignment = Alignment.Vertical.CenterVertically,
    ) {
        // 主卡片：点进全屏刷题页（C）。左上角是单词，右上角复制/发音。
        Column(
            modifier = GlanceModifier
                .fillMaxWidth()
                .defaultWeight()
                .clickable(actionStartActivity<StudyActivity>())
                .padding(4.dp),
        ) {
            Text(word, style = TextStyle(
                color = ColorProvider(android.graphics.Color.WHITE),
                fontSize = wordSp,
                fontWeight = FontWeight.Bold,
            ))
            if (tier != SizeTier.MINIMAL && ph.isNotBlank()) {
                Text(ph, style = TextStyle(
                    color = ColorProvider(android.graphics.Color.parseColor("#9AA4B8")),
                    fontSize = 12.sp,
                ))
            }
            if (def.isNotBlank()) {
                Text(
                    text = def,
                    maxLines = if (tier == SizeTier.FULL) 3 else 2,
                    style = TextStyle(
                        color = ColorProvider(android.graphics.Color.parseColor("#E6E9F0")),
                        fontSize = defSp,
                    ),
                )
            }
            if (tier == SizeTier.FULL) {
                Text(familiarityDots(fam), style = TextStyle(
                    color = ColorProvider(android.graphics.Color.parseColor("#5B6DF5")),
                    fontSize = 14.sp,
                ))
            }
            if (feedback.isNotBlank()) {
                Text(feedback, style = TextStyle(
                    color = ColorProvider(android.graphics.Color.parseColor("#FFD166")),
                    fontSize = 11.sp,
                ))
            }
        }

        Spacer(GlanceModifier.height(8.dp))

        // 顶部小工具行：复制 / 发音 / 撤销（极简档只留复制+发音）
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.Vertical.CenterVertically,
        ) {
            MiniButton("复制", "copy", android.graphics.Color.parseColor("#4B5568"))
            Spacer(GlanceModifier.width(6.dp))
            MiniButton("🔊", "speak", android.graphics.Color.parseColor("#4B5568"))
            if (undoVisible) {
                Spacer(GlanceModifier.width(6.dp))
                MiniButton("撤销", "undo", android.graphics.Color.parseColor("#B45309"))
            }
        }

        // 底部四 Pill：极小档全部移出，点卡片进全屏页
        if (tier != SizeTier.MINIMAL) {
            Spacer(GlanceModifier.height(8.dp))
            Row(
                modifier = GlanceModifier.fillMaxWidth(),
                verticalAlignment = Alignment.Vertical.CenterVertically,
            ) {
                Pill(ctx.getString(R.string.act_unknown), "down", android.graphics.Color.parseColor("#B91C1C"))
                Spacer(GlanceModifier.width(6.dp))
                Pill(ctx.getString(R.string.act_hard), "left", android.graphics.Color.parseColor("#B45309"))
                Spacer(GlanceModifier.width(6.dp))
                Pill(ctx.getString(R.string.act_good), "right", android.graphics.Color.parseColor("#15803D"))
                if (tier == SizeTier.FULL) {
                    Spacer(GlanceModifier.width(6.dp))
                    Pill(ctx.getString(R.string.act_done), "up", android.graphics.Color.parseColor("#4338CA"))
                }
            }
        }
    }
}

@Composable
private fun RowScope.Pill(label: String, action: String, bg: Int) {
    Text(
        text = label,
        modifier = GlanceModifier
            .defaultWeight()
            .background(bg)
            .cornerRadius(20.dp)
            .padding(horizontal = 4.dp, vertical = 10.dp)
            .clickable(wordAction(action)),
        style = TextStyle(
            color = ColorProvider(android.graphics.Color.WHITE),
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
        ),
        maxLines = 1,
    )
}

@Composable
private fun MiniButton(label: String, action: String, bg: Int) {
    Text(
        text = label,
        modifier = GlanceModifier
            .background(bg)
            .cornerRadius(12.dp)
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .clickable(wordAction(action)),
        style = TextStyle(color = ColorProvider(android.graphics.Color.WHITE), fontSize = 11.sp),
        maxLines = 1,
    )
}

private fun familiarityDots(f: Int): String = "●".repeat(f) + "○".repeat(5 - f)
