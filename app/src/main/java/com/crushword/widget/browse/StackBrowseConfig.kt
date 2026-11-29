package com.crushword.widget.browse

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.crushword.data.BrowseCategory
import com.crushword.data.AppDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** 方案 E 每个 widgetId 的分类配置（独立于全局 browse_category）。 */
object StackBrowseConfig {
    private const val PREFIX = "stack_browse_cat_"
    private fun key(widgetId: Int) = stringPreferencesKey("$PREFIX$widgetId")

    fun categoryOf(context: Context, widgetId: Int): Flow<BrowseCategory> =
        AppDataStore.get(context).data.map { BrowseCategory.from(it[key(widgetId)]) }

    suspend fun setCategory(context: Context, widgetId: Int, category: BrowseCategory) {
        AppDataStore.get(context).edit { it[key(widgetId)] = category.key }
    }
}
