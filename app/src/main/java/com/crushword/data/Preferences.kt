package com.crushword.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences as DsPrefs
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.crushword.ai.AiProtocol
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.crushWordDataStore: DataStore<DsPrefs> by preferencesDataStore(name = "crushword_prefs")

/** 供小组件 E 的配置等跨包访问同一份 DataStore。 */
object AppDataStore {
    fun get(context: Context): DataStore<DsPrefs> = context.applicationContext.crushWordDataStore
}

/** 镜像策略：auto / github / gitee / custom */
enum class MirrorMode(val key: String) {
    AUTO("auto"), GITHUB("github"), GITEE("gitee"), CUSTOM("custom");
    companion object { fun from(s: String?) = entries.firstOrNull { it.key == s } ?: AUTO }
}

/** 复习间隔策略：standard=文档默认 / relaxed=宽松（间隔翻倍）/ intensive=密集（间隔减半） */
enum class IntervalMode(val key: String, val label: String) {
    STANDARD("standard", "标准（10m/1d/3d/7d/15d/30d）"),
    RELAXED("relaxed", "宽松（间隔 ×2）"),
    INTENSIVE("intensive", "密集（间隔 ÷2）");
    companion object { fun from(s: String?) = entries.firstOrNull { it.key == s } ?: STANDARD }
}

/** 统计页导出用的熟悉度档位（可多选）。 */
enum class FamiliarityBand(val key: String, val label: String) {
    MISS("miss", "没记住"),
    UNKNOWN("unknown", "未学习"),
    WEAK("weak", "不熟"),
    FAMILIAR("familiar", "熟悉"),
    MASTERED("mastered", "已掌握");
}

/** 方案 E 速览小组件的分类 */
enum class BrowseCategory(val key: String, val label: String) {
    ALL("all", "全部词库"),
    UNFAMILIAR("unfamiliar", "不熟 0<f≤1"),
    UNKNOWN("unknown", "未学习 f=0"),
    DUE("due", "今日待复习"),
    MASTERED("mastered", "已掌握");
    companion object { fun from(s: String?) = entries.firstOrNull { it.key == s } ?: ALL }
}

class Preferences private constructor(private val context: Context) {

    private object Keys {
        val DECK_ID = stringPreferencesKey("deck_id")
        val MIRROR = stringPreferencesKey("mirror_mode")
        val CUSTOM_URL = stringPreferencesKey("custom_url")
        val COPY_TEMPLATE = stringPreferencesKey("copy_template")
        val SESSION_START = longPreferencesKey("session_start")
        val LAST_ACTIVE = longPreferencesKey("last_active")
        val RECENT_IDS = stringSetPreferencesKey("recent_ids")
        val MASTERED_RECHECK = booleanPreferencesKey("mastered_recheck")
        val MANIFEST_URL = stringPreferencesKey("manifest_url")
        val INTERVAL_MODE = stringPreferencesKey("interval_mode")
        val RECHECK_ENABLED = booleanPreferencesKey("recheck_enabled")
        val BROWSE_CATEGORY = stringPreferencesKey("browse_category")
        val WIDGET_THEME = stringPreferencesKey("widget_theme")
        val CARD_CLICK_ACTION = stringPreferencesKey("card_click_action")
        val AI_PROTOCOL = stringPreferencesKey("ai_protocol")
        val AI_BASE_URL = stringPreferencesKey("ai_base_url")
        val AI_KEY = stringPreferencesKey("ai_key")
        val AI_MODEL = stringPreferencesKey("ai_model")
        val WIDGET_AUTO_SPEAK = booleanPreferencesKey("widget_auto_speak")
        val DAILY_GOAL = intPreferencesKey("daily_goal")
        val ADAPTIVE_INTERVAL = booleanPreferencesKey("adaptive_interval")

        fun browseCategory(widgetId: Int) = stringPreferencesKey("browse_category_$widgetId")

        /** 按组件类型独立外观：score=打分组件 / browse=速览组件。 */
        fun widgetTheme(type: String) = stringPreferencesKey("widget_theme_$type")
    }

    val deckId: Flow<String> = AppDataStore.get(context).data.map { it[Keys.DECK_ID] ?: DEFAULT_DECK }
    val mirrorMode: Flow<MirrorMode> = AppDataStore.get(context).data.map { MirrorMode.from(it[Keys.MIRROR]) }
    val customUrl: Flow<String> = AppDataStore.get(context).data.map { it[Keys.CUSTOM_URL] ?: "" }
    val copyTemplate: Flow<String> = AppDataStore.get(context).data.map { it[Keys.COPY_TEMPLATE] ?: "{word}\n{ph}\n{def}" }
    val recentIds: Flow<Set<String>> = AppDataStore.get(context).data.map { it[Keys.RECENT_IDS] ?: emptySet() }
    val sessionStart: Flow<Long> = AppDataStore.get(context).data.map { it[Keys.SESSION_START] ?: 0L }
    val manifestUrl: Flow<String> = AppDataStore.get(context).data.map { it[Keys.MANIFEST_URL] ?: "" }
    val intervalMode: Flow<IntervalMode> = AppDataStore.get(context).data.map { IntervalMode.from(it[Keys.INTERVAL_MODE]) }
    val recheckEnabled: Flow<Boolean> = AppDataStore.get(context).data.map { it[Keys.RECHECK_ENABLED] ?: true }
    val browseCategory: Flow<BrowseCategory> = AppDataStore.get(context).data.map { BrowseCategory.from(it[Keys.BROWSE_CATEGORY]) }
    val widgetTheme: Flow<WidgetTheme> = AppDataStore.get(context).data.map { WidgetTheme.from(it[Keys.WIDGET_THEME]) }

    /**
     * 按组件类型读取外观：优先读类型专属 key；未写过则回退旧全局 key（老用户升级无缝继承）。
     */
    fun widgetThemeFor(type: String): Flow<WidgetTheme> = AppDataStore.get(context).data.map { p ->
        WidgetTheme.from(p[Keys.widgetTheme(type)] ?: p[Keys.WIDGET_THEME])
    }
    val cardClickAction: Flow<WidgetClickAction> = AppDataStore.get(context).data.map {
        WidgetClickAction.from(it[Keys.CARD_CLICK_ACTION])
    }
    /** 打分小组件切到新词后自动发音，默认关闭（避免桌面频繁出声）。 */
    val widgetAutoSpeak: Flow<Boolean> = AppDataStore.get(context).data.map {
        it[Keys.WIDGET_AUTO_SPEAK] ?: false
    }
    /** 每日复习目标（默认 20 词），首页打卡进度用。 */
    val dailyGoal: Flow<Int> = AppDataStore.get(context).data.map {
        (it[Keys.DAILY_GOAL] ?: 20).coerceIn(1, 500)
    }
    /** 自适应复习间隔：按熟悉度 / 负面点数动态调整，默认开启。 */
    val adaptiveInterval: Flow<Boolean> = AppDataStore.get(context).data.map {
        it[Keys.ADAPTIVE_INTERVAL] ?: true
    }

    /** AI 造句诊断：兼容 OpenAI / Anthropic 接口，默认 DeepSeek。 */
    val aiProtocol: Flow<AiProtocol> = AppDataStore.get(context).data.map {
        AiProtocol.from(it[Keys.AI_PROTOCOL])
    }
    val aiBaseUrl: Flow<String> = AppDataStore.get(context).data.map {
        it[Keys.AI_BASE_URL] ?: "https://api.deepseek.com"
    }
    val aiKey: Flow<String> = AppDataStore.get(context).data.map { it[Keys.AI_KEY] ?: "" }
    /** 老版本存的 deepseek-chat/reasoner 已废弃，升级后自动迁移到 deepseek-flash。 */
    val aiModel: Flow<String> = AppDataStore.get(context).data.map { p ->
        when (val stored = p[Keys.AI_MODEL]) {
            null, "", "deepseek-chat", "deepseek-reasoner", "deepseek-v4-flash",
            "deepseek-v4-flash-vision-exp" -> "deepseek-flash"
            else -> stored
        }
    }
    fun browseCategoryFor(widgetId: Int): Flow<BrowseCategory> = AppDataStore.get(context).data.map {
        BrowseCategory.from(it[Keys.browseCategory(widgetId)])
    }

    suspend fun setDeckId(id: String) = AppDataStore.get(context).edit { it[Keys.DECK_ID] = id }
    suspend fun setMirror(mode: MirrorMode) = AppDataStore.get(context).edit { it[Keys.MIRROR] = mode.key }
    suspend fun setCustomUrl(url: String) = AppDataStore.get(context).edit { it[Keys.CUSTOM_URL] = url }
    suspend fun setCopyTemplate(t: String) = AppDataStore.get(context).edit { it[Keys.COPY_TEMPLATE] = t }
    suspend fun setManifestUrl(url: String) = AppDataStore.get(context).edit { it[Keys.MANIFEST_URL] = url }
    suspend fun setIntervalMode(mode: IntervalMode) = AppDataStore.get(context).edit { it[Keys.INTERVAL_MODE] = mode.key }
    suspend fun setRecheckEnabled(on: Boolean) = AppDataStore.get(context).edit { it[Keys.RECHECK_ENABLED] = on }
    suspend fun setBrowseCategory(category: BrowseCategory) = AppDataStore.get(context).edit { it[Keys.BROWSE_CATEGORY] = category.key }
    suspend fun setWidgetTheme(theme: WidgetTheme) = AppDataStore.get(context).edit { it[Keys.WIDGET_THEME] = theme.toJson() }
    suspend fun setWidgetThemeFor(type: String, theme: WidgetTheme) =
        AppDataStore.get(context).edit { it[Keys.widgetTheme(type)] = theme.toJson() }
    suspend fun setCardClickAction(action: WidgetClickAction) =
        AppDataStore.get(context).edit { it[Keys.CARD_CLICK_ACTION] = action.key }
    suspend fun setWidgetAutoSpeak(on: Boolean) =
        AppDataStore.get(context).edit { it[Keys.WIDGET_AUTO_SPEAK] = on }
    suspend fun setDailyGoal(goal: Int) =
        AppDataStore.get(context).edit { it[Keys.DAILY_GOAL] = goal.coerceIn(1, 500) }
    suspend fun setAdaptiveInterval(on: Boolean) =
        AppDataStore.get(context).edit { it[Keys.ADAPTIVE_INTERVAL] = on }
    suspend fun setAiConfig(protocol: AiProtocol, baseUrl: String, key: String, model: String) =
        AppDataStore.get(context).edit { p ->
            p[Keys.AI_PROTOCOL] = protocol.key
            p[Keys.AI_BASE_URL] = baseUrl
            p[Keys.AI_KEY] = key
            p[Keys.AI_MODEL] = model
        }
    suspend fun setBrowseCategoryFor(widgetId: Int, category: BrowseCategory) =
        AppDataStore.get(context).edit { it[Keys.browseCategory(widgetId)] = category.key }

    /** 会话边界：30 分钟无点击或进程重启算新会话。 */
    suspend fun touchSession(now: Long): Long {
        var start = 0L
        AppDataStore.get(context).edit { p ->
            val last = p[Keys.LAST_ACTIVE] ?: 0L
            start = if (now - last > SESSION_GAP_MS || p[Keys.SESSION_START] == null) {
                now.also { p[Keys.SESSION_START] = it }
            } else {
                p[Keys.SESSION_START]!!
            }
            p[Keys.LAST_ACTIVE] = now
        }
        return start
    }

    /** 环形缓冲 N=4：实现"隔 3 张"的间隔提取效应。 */
    suspend fun pushRecent(wordId: String, n: Int = 4) {
        AppDataStore.get(context).edit { p ->
            val cur = (p[Keys.RECENT_IDS] ?: emptySet()).toMutableList()
            cur.remove(wordId)
            cur.add(wordId)
            while (cur.size > n) cur.removeAt(0)
            p[Keys.RECENT_IDS] = cur.toSet()
        }
    }

    suspend fun removeRecent(wordId: String) {
        AppDataStore.get(context).edit { p ->
            val cur = (p[Keys.RECENT_IDS] ?: emptySet()).toMutableSet()
            cur.remove(wordId)
            p[Keys.RECENT_IDS] = cur
        }
    }

    companion object {
        const val DEFAULT_DECK = "ecdict_gk_3677"
        const val SESSION_GAP_MS = 30L * 60 * 1000
        @Volatile
        private var INSTANCE: Preferences? = null
        fun get(context: Context): Preferences = INSTANCE ?: synchronized(this) {
            INSTANCE ?: Preferences(context.applicationContext).also { INSTANCE = it }
        }
    }
}
