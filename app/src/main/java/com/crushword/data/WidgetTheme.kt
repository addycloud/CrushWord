package com.crushword.data

import org.json.JSONObject

/**
 * 两套小组件共用的外观配置。颜色均为 ARGB，alpha 字节即透明度。
 * 每次编辑后写入 DataStore，并刷新所有已放置的小组件。
 */
data class WidgetTheme(
    val background: Int = 0xFF1E2433.toInt(),
    val word: Int = 0xFFFFFFFF.toInt(),
    val phonetic: Int = 0xFF9AA4B8.toInt(),
    val definition: Int = 0xFFE6E9F0.toInt(),
    val meta: Int = 0xFF5B6DF5.toInt(),
    val miniButton: Int = 0xFF4B5568.toInt(),
    val miniButtonText: Int = 0xFFFFFFFF.toInt(),
    val btnDown: Int = 0xFFB91C1C.toInt(),
    val btnLeft: Int = 0xFFB45309.toInt(),
    val btnRight: Int = 0xFF15803D.toInt(),
    val btnUp: Int = 0xFF4338CA.toInt(),
    val actionButtonText: Int = 0xFFFFFFFF.toInt(),
    val undoButton: Int = 0xFFB45309.toInt(),
    /** 整体透明度 0-255（255=不透明）。对组件根 View setAlpha，一键全局生效。 */
    val opacity: Int = 255,
) {
    fun toJson(): String = JSONObject().apply {
        put("background", background)
        put("word", word)
        put("phonetic", phonetic)
        put("definition", definition)
        put("meta", meta)
        put("miniButton", miniButton)
        put("miniButtonText", miniButtonText)
        put("btnDown", btnDown)
        put("btnLeft", btnLeft)
        put("btnRight", btnRight)
        put("btnUp", btnUp)
        put("actionButtonText", actionButtonText)
        put("undoButton", undoButton)
        put("opacity", opacity)
    }.toString()

    companion object {
        fun from(json: String?): WidgetTheme {
            if (json.isNullOrBlank()) return WidgetTheme()
            return runCatching {
                val o = JSONObject(json)
                WidgetTheme(
                    background = o.optInt("background", WidgetTheme().background),
                    word = o.optInt("word", WidgetTheme().word),
                    phonetic = o.optInt("phonetic", WidgetTheme().phonetic),
                    definition = o.optInt("definition", WidgetTheme().definition),
                    meta = o.optInt("meta", WidgetTheme().meta),
                    miniButton = o.optInt("miniButton", WidgetTheme().miniButton),
                    miniButtonText = o.optInt("miniButtonText", WidgetTheme().miniButtonText),
                    btnDown = o.optInt("btnDown", WidgetTheme().btnDown),
                    btnLeft = o.optInt("btnLeft", WidgetTheme().btnLeft),
                    btnRight = o.optInt("btnRight", WidgetTheme().btnRight),
                    btnUp = o.optInt("btnUp", WidgetTheme().btnUp),
                    actionButtonText = o.optInt("actionButtonText", WidgetTheme().actionButtonText),
                    undoButton = o.optInt("undoButton", WidgetTheme().undoButton),
                    opacity = o.optInt("opacity", 255).coerceIn(0, 255),
                )
            }.getOrDefault(WidgetTheme())
        }
    }
}

/** 点击卡片（文字区域）的动作，可在外观设置里改。 */
enum class WidgetClickAction(val key: String, val label: String) {
    STUDY("study", "打开刷题页"),
    BROWSE("browse", "打开只读速览"),
    SPEAK("speak", "朗读当前词"),
    COPY("copy", "复制当前词"),
    NONE("none", "不动作");

    companion object {
        fun from(s: String?) = entries.firstOrNull { it.key == s } ?: STUDY
    }
}
