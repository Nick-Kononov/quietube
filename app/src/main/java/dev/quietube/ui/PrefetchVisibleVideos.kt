package dev.quietube.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalDensity
import dev.quietube.data.Video
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.debounce

private const val WATCH_URL = "https://www.youtube.com/watch?v="

private data class Viewport(val moving: Boolean, val visible: List<String>, val images: List<ThumbnailRequest>, val lookups: List<String>)

/** Both queues use the same viewport. Only moving lists wait, so a fling skips intermediate cards. */
@OptIn(FlowPreview::class)
@Composable
internal fun PrefetchVisibleVideos(state: LazyListState, videos: List<Video>, prefetch: (List<String>) -> Unit,
    thumbnails: (List<ThumbnailRequest>) -> Unit) {
    val playback by rememberUpdatedState(prefetch)
    val images by rememberUpdatedState(thumbnails)
    val items by rememberUpdatedState(videos)
    val padding = with(LocalDensity.current) { 40.dp.roundToPx() }
    val avatarSize = with(LocalDensity.current) { 48.dp.roundToPx() }
    val avatars = LocalChannelAvatars.current
    val artwork = LocalArtwork.current
    LaunchedEffect(state, padding, avatarSize, avatars, artwork) {
        val lookups = mutableMapOf<String, Job>()
        var previous: List<String>? = null
        snapshotFlow {
            val layout = state.layoutInfo
            val visible = layout.visibleItemsInfo.mapNotNull { (it.key as? String)?.takeIf { key -> key.startsWith(WATCH_URL) } }
            val requests = thumbnailLookAhead(items, visible, layout.viewportSize.width - padding, avatarSize, avatars?.value.orEmpty())
            Viewport(state.isScrollInProgress, visible, requests, artworkLookAhead(items, visible, avatars?.value.orEmpty()))
        }.debounce { if (it.moving) 150L else 0L }.collect { (_, urls, requests, upcoming) ->
            images(requests)
            if (artwork != null) {
                lookups.keys.filter { it !in upcoming && it !in urls }.forEach { lookups.remove(it)?.cancel() }
                upcoming.forEach { url -> lookups.getOrPut(url) { launch { artwork.resolve(url, speculative = true) } } }
            }
            if (previous != urls) {
                playback(urls)
                previous = urls
            }
        }
    }
    DisposableEffect(state) { onDispose { images(emptyList()) } }
}
