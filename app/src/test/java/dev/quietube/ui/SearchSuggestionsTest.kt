package dev.quietube.ui

import androidx.lifecycle.SavedStateHandle
import dev.quietube.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SearchSuggestionsTest {
    private val dispatcher = StandardTestDispatcher()
    @Before fun setup() { Dispatchers.setMain(dispatcher) }
    @After fun teardown() { Dispatchers.resetMain() }
    private class Repo : VideoRepository {
        val asked = mutableListOf<String>()
        override suspend fun feed(feed: AccountFeed, continuation: Continuation?): Outcome<VideoPage> = error("Not used")
        override suspend fun playlist(id: String, continuation: Continuation?): Outcome<VideoPage> = error("Not used")
        override suspend fun playback(url: String): Outcome<PlaybackDetails> = error("Not used")
        override suspend fun search(query: String, continuation: Continuation?) = Outcome.Success(VideoPage(emptyList()))
        override suspend fun suggestions(query: String): List<String> { asked += query; return listOf("$query one", "$query two") }
    }

    @Test fun `blank draft lists every recent search`() {
        assertEquals(listOf(SearchEntry("a", true), SearchEntry("b", true)), searchEntries(" ", listOf("a", "b"), listOf("x")))
    }
    @Test fun `typed text comes first, then up to three matching recent searches, then new suggestions`() {
        val recent = listOf("lofi beats", "Lofi rain", "jazz", "lofi girl", "lofi cafe")
        val entries = searchEntries("lofi ", recent, listOf("LOFI BEATS", "lofi hip hop"))
        assertEquals(listOf(SearchEntry("lofi", false), SearchEntry("lofi beats", true), SearchEntry("Lofi rain", true),
            SearchEntry("lofi girl", true), SearchEntry("lofi hip hop", false)), entries)
    }
    @Test fun `at most ten rows are listed`() {
        val recent = (1..20).map { "lofi $it" }
        assertEquals(SEARCH_ENTRY_LIMIT, searchEntries("", recent, emptyList()).size)
        val typed = searchEntries("lofi", recent, (1..10).map { "lofi s$it" })
        assertEquals(SEARCH_ENTRY_LIMIT, typed.size); assertEquals(3, typed.count { it.recent }); assertEquals("lofi", typed.first().text)
    }
    @Test fun `typed text is not repeated when a suggestion matches it`() {
        assertEquals(listOf("lofi", "lofi hip hop"), searchEntries("Lofi", emptyList(), listOf("lofi", "lofi hip hop")).map { it.text })
    }
    @Test fun `suggestions are trimmed, deduplicated and capped`() {
        assertEquals(listOf("a", "b"), cleanSuggestions(listOf(" a ", "A", "", "b")))
        assertEquals(10, cleanSuggestions((1..20).map { "q$it" }).size)
        assertNull(suggestionQuery("   ")); assertEquals("a b", suggestionQuery("  a \n b "))
        assertEquals(100, suggestionQuery("x".repeat(300))!!.length)
    }
    @Test fun `typing is debounced and only the latest draft is sent`() = runTest(dispatcher) {
        val repo = Repo(); val vm = SearchViewModel(repo, SavedStateHandle(), FakeRecentSearches()); runCurrent()
        vm.edit("l"); advanceTimeBy(100); vm.edit("lo"); advanceTimeBy(100); vm.edit("lof"); advanceUntilIdle()
        assertEquals(listOf("lof"), repo.asked)
        assertEquals(listOf("lof one", "lof two"), vm.state.value.suggestions)
        vm.edit(""); advanceUntilIdle()
        assertTrue(vm.state.value.suggestions.isEmpty()); assertEquals(1, repo.asked.size)
    }
    @Test fun `the submitted query written back into the field is not sent for suggestions`() = runTest(dispatcher) {
        val repo = Repo(); val vm = SearchViewModel(repo, SavedStateHandle(), FakeRecentSearches()); runCurrent()
        vm.search("lofi"); vm.edit("lofi"); advanceUntilIdle()
        assertTrue(repo.asked.isEmpty())
        vm.reopen(); advanceUntilIdle()
        assertEquals(listOf("lofi"), repo.asked)
    }
    @Test fun `nothing is sent when suggestions are off`() = runTest(dispatcher) {
        val repo = Repo(); val history = FakeRecentSearches().apply { suggestions.value = false }
        val vm = SearchViewModel(repo, SavedStateHandle(), history); runCurrent()
        vm.edit("lofi"); advanceUntilIdle()
        assertTrue(repo.asked.isEmpty()); assertTrue(vm.state.value.suggestions.isEmpty())
        vm.suggestions(true); runCurrent(); vm.edit("lofi g"); advanceUntilIdle()
        assertEquals(listOf("lofi g"), repo.asked)
    }
}
