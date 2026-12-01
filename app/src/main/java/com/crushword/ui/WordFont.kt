package com.crushword.ui

/**
 * 长词组自适应缩字：普通单词用基线字号，词组越长字号越小。
 * App 卡片与桌面小组件共用同一套档位，观感一致。
 */
object WordFont {
    /** 长度→缩放系数档位。 */
    fun factor(len: Int): Float = when {
        len <= 10 -> 1f        // 普通单词
        len <= 16 -> 0.72f     // 短词组 take down
        len <= 24 -> 0.52f     // 中词组 endorsement only
        len <= 36 -> 0.40f     // 长词组
        else -> 0.32f          // 超长（少见）
    }

    /** 计算最终字号：base 为普通单词的基线字号，不低于 min。 */
    fun size(text: String, base: Float, min: Float = 12f): Float =
        maxOf(min, base * factor(text.length))
}
