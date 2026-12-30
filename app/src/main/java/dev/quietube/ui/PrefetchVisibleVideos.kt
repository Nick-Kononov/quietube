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
import dev.quietube.links.videoId
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged

private const val WATCH_URL = "https://www.youtube.com/watch?v="

private const val REST_MS = 500L
private fun LazyListState.visibleVideos() = layoutInfo.visibleItemsInfo.mapNotNull { (it.key as? String)?.takeIf { key -> key.startsWith(WATCH_URL) } }

private data class Viewport(val moving: Boolean, val visible: List<String>, val images: List<ThumbnailRequest>, val lookups: List<String>)

/** All lookups use the same viewport. For titles and images only moving lists wait, so a fling skips intermediate cards; [preload] gets a video's streams and waits until the list rests. */
@OptIn(FlowPreview::class)
@Composable
internal fun PrefetchVisibleVideos(state: LazyListState, videos: List<Video>, preload: (List<String>) -> Unit, thumbnails: (List<ThumbnailRequest>) -> Unit) {
    val playback by rememberUpdatedState(preload)
    val images by rememberUpdatedState(thumbnails)
    val items by rememberUpdatedState(videos)
    val padding = with(LocalDensity.current) { 40.dp.roundToPx() }
    val avatarSize = with(LocalDensity.current) { 48.dp.roundToPx() }
    val avatars = LocalChannelAvatars.current
    val artwork = LocalArtwork.current
    val titles = LocalVideoTitles.current?.originals
    LaunchedEffect(state, padding, avatarSize, avatars, artwork, titles) {
        val titleLookups = mutableMapOf<String, Job>()
        val lookups = mutableMapOf<String, Job>()
        snapshotFlow {
            val layout = state.layoutInfo
            val visible = state.visibleVideos()
            val requests = thumbnailLookAhead(items, visible, layout.viewportSize.width - padding, avatarSize, avatars?.value.orEmpty())
            Viewport(state.isScrollInProgress, visible, requests, artworkLookAhead(items, visible, avatars?.value.orEmpty()))
        }.debounce { if (it.moving) 150L else 0L }.collect { (_, urls, requests, upcoming) ->
            images(requests)
            if (artwork != null) {
                lookups.keys.filter { it !in upcoming && it !in urls }.forEach { lookups.remove(it)?.cancel() }
                upcoming.forEach { url -> lookups.getOrPut(url) { launch { artwork.resolve(url, speculative = true) } } }
            }
            if (titles != null) {
                val nearby = nearbyVideos(items, urls).map { it.url }
                titleLookups.keys.filter { it !in nearby && it !in urls }.forEach { titleLookups.remove(it)?.cancel() }
                nearby.forEach { url -> videoId(url)?.let { id -> titleLookups.getOrPut(url) { launch { titles.get(id, speculative = true) } } } }
            }
        }
    }
    LaunchedEffect(state) {
        snapshotFlow { if (state.isScrollInProgress) emptyList() else state.visibleVideos() }.distinctUntilChanged().collectLatest { urls ->
            // Whatever hasn't started yet is dropped as soon as the list moves on.
            playback(emptyList())
            if (urls.isNotEmpty()) { delay(REST_MS); playback(urls) }
        }
    }
    DisposableEffect(state) { onDispose { images(emptyList()); playback(emptyList()) } }
}
