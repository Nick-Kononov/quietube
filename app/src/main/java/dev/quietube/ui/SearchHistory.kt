package dev.quietube.ui

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.IOException
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*

private val Context.searchHistory by preferencesDataStore("search_history")
internal fun recentSearches(previous: List<String>, query: String): List<String> {
    val trimmed = query.trim().take(500)
    return (listOf(trimmed) + previous.map { it.trim().take(500) }).filter(String::isNotBlank).distinctBy { it.lowercase(Locale.ROOT) }.take(20)
}
internal fun decodeSearchHistory(value: String?): List<String> = try {
    (Json.parseToJsonElement(value ?: "[]") as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
        .map { it.trim().take(500) }.filter(String::isNotBlank).distinctBy { it.lowercase(Locale.ROOT) }.take(20)
} catch (_: IllegalArgumentException) { emptyList() }

interface RecentSearches {
    val queries: Flow<List<String>>
    suspend fun add(query: String)
    suspend fun clear()
    /** Whether typed text is sent to YouTube for autocomplete. */
    val suggestions: Flow<Boolean> get() = flowOf(true)
    suspend fun suggestions(enabled: Boolean) {}
}

@Module
@InstallIn(SingletonComponent::class)
abstract class SearchHistoryModule {
    @Binds abstract fun recentSearches(history: SearchHistory): RecentSearches
}

@Singleton
class SearchHistory @Inject constructor(@ApplicationContext private val context: Context) : RecentSearches {
    private val key = stringPreferencesKey("queries")
    private val suggestionsKey = booleanPreferencesKey("suggestions")
    private val data = context.searchHistory.data.catch { if (it is IOException) emit(emptyPreferences()) else throw it }
    override val queries = data.map { decodeSearchHistory(it[key]) }
    override val suggestions = data.map { it[suggestionsKey] ?: true }.distinctUntilChanged()
    override suspend fun suggestions(enabled: Boolean) { context.searchHistory.edit { it[suggestionsKey] = enabled } }
    override suspend fun add(query: String) { context.searchHistory.edit { it[key] = JsonArray(recentSearches(decodeSearchHistory(it[key]), query).map(::JsonPrimitive)).toString() } }
    override suspend fun clear() { context.searchHistory.edit { it.remove(key) } }
}
