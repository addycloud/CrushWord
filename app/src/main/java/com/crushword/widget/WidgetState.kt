package com.crushword.widget

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey

/**
 * Glance state 的几个 key。注意：这里只存"渲染镜像"，权威进度在 Room。
 * currentWordId / 撤销快照的权威在 Room，state 里只是给渲染读的镜像。
 */
object WidgetStateKeys {
    val WORD = stringPreferencesKey("w_word")
    val PHONETIC = stringPreferencesKey("w_ph")
    val DEF = stringPreferencesKey("w_def")
    val FAMILIARITY = intPreferencesKey("w_fam")
    val FEEDBACK = stringPreferencesKey("w_feedback")
    val CAN_UNDO = booleanPreferencesKey("w_can_undo")
    val UNDO_AT = longPreferencesKey("w_undo_at")
    val ROLE = stringPreferencesKey("w_role")  // score / browse
}

/** 显示模式：根据 LocalSize 裁剪内容。阈值需真机标定，先给经验值。 */
enum class SizeTier { FULL, COMPACT, MINIMAL }

fun tierFor(widthDp: Float, heightDp: Float): SizeTier = when {
    widthDp >= 300f && heightDp >= 180f -> SizeTier.FULL
    widthDp >= 220f && heightDp >= 120f -> SizeTier.COMPACT
    else -> SizeTier.MINIMAL
}
