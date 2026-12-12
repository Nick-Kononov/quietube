package dev.quietube.ui

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.quietube.data.Continuation
import dev.quietube.data.Outcome
import dev.quietube.data.Video
import dev.quietube.data.VideoError
import dev.quietube.data.VideoRepository
import dev.quietube.data.suggestionQuery
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SearchState(
    val draft: String = "",
    val query: String = "",
    val videos: List<Video> = emptyList(),
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val searched: Boolean = false,
    val error: VideoError? = null,
    val suggestion: String? = null,
    val partial: Boolean = false,
    val hasMore: Boolean = false,
    val suggestions: List<String> = emptyList(),
)

/** A row under the search field: a past search, or a query to run (YouTube's suggestion or the typed text). */
internal data class SearchEntry(val text: String, val recent: Boolean)
/** Ten rows fit above the keyboard on most phones; the rest of the history is still matched while typing. */
internal const val SEARCH_ENTRY_LIMIT = 10
internal fun searchEntries(draft: String, recent: List<String>, suggestions: List<String>): List<SearchEntry> {
    val typed = draft.trim()
    if (typed.isEmpty()) return recent.take(SEARCH_ENTRY_LIMIT).map { SearchEntry(it, true) }
    val seen = HashSet<String>()
    val past = recent.filter { it.contains(typed, ignoreCase = true) }.take(3).filter { seen.add(it.lowercase(Locale.ROOT)) }.map { SearchEntry(it, true) }
    val remote = suggestions.filter { seen.add(it.lowercase(Locale.ROOT)) }.map { SearchEntry(it, false) }
    return ((if (typed.lowercase(Locale.ROOT) in seen) emptyList() else listOf(SearchEntry(typed, false))) + past + remote).take(SEARCH_ENTRY_LIMIT)
}

@HiltViewModel
class SearchViewModel @Inject constructor(
    private val repository: VideoRepository,
    private val savedState: SavedStateHandle,
    private val history: RecentSearches,
) : ViewModel() {
    private val mutableState = MutableStateFlow(SearchState(draft = savedState["draft"] ?: savedState["query"] ?: ""))
    val state = mutableState.asStateFlow()
    val recent = history.queries.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    private val channelState = MutableStateFlow(ChannelState())
    internal val channel = channelState.asStateFlow()
    private suspend fun channelPage(key: String, current: ChannelState): Outcome<dev.quietube.data.ChannelPage> {
        // TV tiles often omit the uploader. Reuse anonymous extraction without starting playback.
        val id = current.channel?.id ?: if (dev.quietube.links.VIDEO_ID.matches(key)) {
            when (val details = repository.playback("https://www.youtube.com/watch?v=$key")) {
                is Outcome.Failure -> return details
                is Outcome.Success -> details.value.video.channelId
            }
        } else key
        if (id == null || !dev.quietube.links.CHANNEL_ID.matches(id)) return Outcome.Failure(VideoError.ContentUnavailable)
        return repository.channel(id, current.next)
    }
    internal fun loadChannel(key: String) {
        val current = channelState.value
        if (current.loading || (current.channel != null && current.next == null)) return
        channelState.value = current.copy(loading = true, error = null)
        viewModelScope.launch {
            channelState.value = when (val result = channelPage(key, current)) {
                is Outcome.Failure -> current.copy(error = result.error)
                is Outcome.Success -> {
                    val page = result.value.videos
                    val profile = result.value.channel ?: current.channel
                    val uploads = page.videos.map { it.copy(channelAvatar = it.channelAvatar ?: profile?.avatarUrl) }
                    val videos = (current.videos + uploads).distinctBy { it.url }
                    ChannelState(profile, videos, page.continuation.takeIf { videos.size > current.videos.size })
                }
            }
        }
    }
    fun clearHistory() { viewModelScope.launch { history.clear() } }
    // Null until DataStore answers, so nothing is sent before a saved "off" is known.
    private val suggestionsSetting = history.suggestions.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val suggestionsEnabled = history.suggestions.stateIn(viewModelScope, SharingStarted.Eagerly, true)
    fun suggestions(enabled: Boolean) { viewModelScope.launch { history.suggestions(enabled) } }
    private var cursor: Continuation? = null
    private var request: Job? = null
    private var suggest: Job? = null
    init {
        val draft = mutableState.value.draft
        savedState.get<String>("query")?.takeIf(String::isNotBlank)?.let { performSearch(it, record = false); edit(draft) }
    }

    fun edit(value: String) = edit(value, reopened = false)
    /** Editing a searched query again: YouTube already has that text, so suggest for it too. */
    fun reopen() = edit(mutableState.value.draft, reopened = true)
    private fun edit(value: String, reopened: Boolean) {
        val draft = value.take(500); savedState["draft"] = draft
        suggest?.cancel()
        val query = suggestionQuery(draft)
        val current = mutableState.value
        // The text a submitted search writes back into the field is not a new draft; skip it unless editing starts again.
        if (query == null || suggestionsSetting.value != true || (!reopened && current.searched && draft.trim() == current.query)) {
            mutableState.update { it.copy(draft = draft, suggestions = emptyList()) }; return
        }
        mutableState.update { it.copy(draft = draft) }
        suggest = viewModelScope.launch {
            delay(250)
            val values = repository.suggestions(query)
            mutableState.update { if (suggestionQuery(it.draft) == query) it.copy(suggestions = values) else it }
        }
    }
    fun search(value: String = mutableState.value.draft) = performSearch(value, record = true)
    private fun performSearch(value: String, record: Boolean) {
        val query = value.trim().take(500)
        if (query.isEmpty()) return
        request?.cancel(); suggest?.cancel()
        cursor = null
        savedState["query"] = query
        savedState["draft"] = query
        mutableState.value = SearchState(draft = query, query = query, loading = true, searched = true)
        request = viewModelScope.launch {
            if (record) history.add(query)
            when (val result = repository.search(query)) {
                is Outcome.Success -> {
                    cursor = result.value.continuation
                    mutableState.update { it.copy(videos = result.value.videos.distinctBy(Video::url), loading = false,
                        suggestion = result.value.suggestion, partial = result.value.skippedItems, hasMore = cursor != null) }
                }
                is Outcome.Failure -> mutableState.update { it.copy(loading = false, error = result.error) }
            }
        }
    }
    fun more() {
        val current = mutableState.value
        val next = cursor ?: return
        if (current.loading || current.loadingMore) return
        mutableState.update { it.copy(loadingMore = true, error = null) }
        request = viewModelScope.launch {
            when (val result = repository.search(current.query, next)) {
                is Outcome.Success -> {
                    cursor = result.value.continuation
                    mutableState.update { it.copy(videos = (it.videos + result.value.videos).distinctBy(Video::url),
                        loadingMore = false, hasMore = cursor != null, partial = it.partial || result.value.skippedItems) }
                }
                is Outcome.Failure -> mutableState.update { it.copy(loadingMore = false, error = result.error) }
            }
        }
    }
}
