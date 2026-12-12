package dev.quietube.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(state: SearchState, recent: List<String>, edit: (String) -> Unit, search: (String) -> Unit, more: () -> Unit,
    clearHistory: () -> Unit, play: (String) -> Unit, back: () -> Unit, expandedChange: (Boolean) -> Unit, prefetch: (List<String>) -> Unit = {}, thumbnailPrefetch: (List<ThumbnailRequest>) -> Unit = {}, reopen: () -> Unit = {}) {
    // Opening Search starts with the field, as before; earlier results stay behind it.
    var editing by rememberSaveable { mutableStateOf(true) }
    val text = rememberTextFieldState(state.draft)
    val list = rememberLazyListState()
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    // The bar only hides over results; while editing it must not swallow the suggestion list's scrolling.
    val scroll = TopAppBarDefaults.enterAlwaysScrollBehavior(canScroll = { !editing })
    if (!editing) {
        PrefetchVisibleVideos(list, prefetch)
        PrefetchVisibleThumbnails(list, state.videos, thumbnailPrefetch)
    }
    LaunchedEffect(text) { snapshotFlow { text.text.toString() }.collect(edit) }
    SideEffect { expandedChange(editing) }
    DisposableEffect(Unit) { onDispose { expandedChange(false) } }
    LaunchedEffect(editing) { scroll.state.heightOffset = 0f; if (editing) { focus.requestFocus(); keyboard?.show(); if (state.searched) reopen() } else focusManager.clearFocus() }
    val submit: (String) -> Unit = { value -> if (value.isNotBlank()) { text.setTextAndPlaceCursorAtEnd(value.trim()); editing = false; keyboard?.hide(); search(value) } }
    // Leaving the field returns to the results it was opened from, or leaves Search when there are none.
    val leave: () -> Unit = { if (state.searched) { editing = false; text.setTextAndPlaceCursorAtEnd(state.query) } else back() }
    BackHandler(enabled = editing && state.searched, onBack = leave)
    Scaffold(Modifier.nestedScroll(scroll.nestedScrollConnection), topBar = {
        TopAppBar(title = { SearchField(text, focus, submit) { if (it) editing = true } }, scrollBehavior = scroll,
            navigationIcon = { IconButton(onClick = { if (editing) leave() else back() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } },
            actions = { if (text.text.isNotEmpty()) IconButton(onClick = { text.setTextAndPlaceCursorAtEnd(""); editing = true }) { Icon(Icons.Rounded.Close, "Clear search") } })
    }) { insets ->
        if (editing) LazyColumn(Modifier.fillMaxSize().padding(insets).imePadding()) {
            val entries = searchEntries(state.draft, recent, state.suggestions)
            if (state.draft.isBlank() && recent.isNotEmpty()) item(key = "recent") {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Recent searches", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                    TextButton(onClick = clearHistory) { Text("Clear") }
                }
            }
            items(entries, key = { (if (it.recent) "recent:" else "query:") + it.text }) { entry ->
                ListItem(content = { Text(entry.text, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    leadingContent = { Icon(if (entry.recent) Icons.Rounded.History else Icons.Rounded.Search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                    trailingContent = { IconButton(onClick = { text.setTextAndPlaceCursorAtEnd(entry.text + " ") }) { Icon(Icons.Rounded.NorthWest, "Edit ${entry.text}") } },
                    modifier = Modifier.clickable(role = Role.Button) { submit(entry.text) })
            }
            if (entries.isEmpty()) item { StatusMessage(Icons.Rounded.Search, "Find your next deep dive", "Search YouTube for videos.") }
        } else LazyColumn(Modifier.fillMaxSize().padding(insets), state = list,
            contentPadding = PaddingValues(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            if (state.loading) items(3) { VideoCardPlaceholder() }
            state.suggestion?.let { suggestion -> item {
                TextButton(onClick = { submit(suggestion) }, modifier = Modifier.padding(horizontal = 12.dp)) { Text("Try searching: $suggestion") }
            } }
            items(state.videos, key = { it.url }, contentType = { "video" }) { video -> VideoCard(video) { play(video.url) } }
            if (!state.loading && state.error != null) item {
                StatusMessage(Icons.Rounded.CloudOff, "Search unavailable", state.error.message(), "Try again") {
                    if (state.videos.isEmpty()) submit(state.query) else more()
                }
            }
            if (!state.loading && state.error == null && state.videos.isEmpty()) item {
                StatusMessage(Icons.Rounded.Search, "No videos found", "Try a different search.")
            }
            if (state.partial) item { Text("Some results could not be read and were skipped.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 20.dp)) }
            if (state.hasMore && state.error == null) item {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    if (state.loadingMore) AppLoadingIndicator(Modifier.size(28.dp)) else OutlinedButton(onClick = more) { Text("Load more videos") }
                }
            }
        }
    }
}

@Composable
private fun SearchField(text: TextFieldState, focus: FocusRequester, submit: (String) -> Unit, focused: (Boolean) -> Unit) {
    val style = MaterialTheme.typography.titleLarge.copy(color = MaterialTheme.colorScheme.onSurface)
    BasicTextField(text, Modifier.fillMaxWidth().focusRequester(focus).onFocusChanged { focused(it.isFocused) }
        // Hardware keyboards and some IMEs send Enter as a key event rather than the Search action.
        .onPreviewKeyEvent { event -> if (event.key != Key.Enter) false else { if (event.type == KeyEventType.KeyUp) submit(text.text.toString()); true } },
        textStyle = style, lineLimits = TextFieldLineLimits.SingleLine, cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), onKeyboardAction = { submit(text.text.toString()) },
        decorator = { field ->
            Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
                if (text.text.isEmpty()) Text("Search YouTube", style = style, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                field()
            }
        })
}
