package dev.quietube.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.quietube.data.*

internal val LocalArtwork = staticCompositionLocalOf<ChannelArtwork?> { null }
internal val LocalChannelAvatars = staticCompositionLocalOf<State<Map<String, String>>?> { null }
internal val LocalOpenChannel = compositionLocalOf<((String) -> Unit)?> { null }
internal fun Video.channelKey() = channelId?.takeIf(dev.quietube.links.CHANNEL_ID::matches) ?: dev.quietube.links.videoId(url)

@Composable
internal fun ChannelButton(video: Video) {
    val open = LocalOpenChannel.current ?: return
    val key = video.channelKey() ?: return
    val artwork = LocalArtwork.current
    val image = video.channelAvatar ?: LocalChannelAvatars.current?.value?.get(video.url)
    LaunchedEffect(video.url, image) { if (image == null) artwork?.resolve(video.url) }
    val name = video.channel.trim()
    val colors = MaterialTheme.colorScheme
    val (background, foreground) = when (Math.floorMod(name.hashCode(), 3)) {
        0 -> colors.primary to colors.onPrimary
        1 -> colors.secondary to colors.onSecondary
        else -> colors.tertiary to colors.onTertiary
    }
    FilledIconButton(onClick = { open(key) }, colors = IconButtonDefaults.filledIconButtonColors(containerColor = background, contentColor = foreground),
        modifier = Modifier.size(48.dp).semantics { contentDescription = if (name.isEmpty()) "Open channel" else "Open channel for $name" }) {
        Box(Modifier.fillMaxSize().clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
            Text(if (name.isEmpty()) "?" else name.substring(0, name.offsetByCodePoints(0, 1)).uppercase(), style = MaterialTheme.typography.titleLarge, maxLines = 1)
            if (image != null) Avatar(image, null, 48.dp)
        }
    }
}

internal data class ChannelState(val channel: Channel? = null, val videos: List<Video> = emptyList(), val next: Continuation? = null,
    val loading: Boolean = false, val error: VideoError? = null)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChannelScreen(state: ChannelState, back: () -> Unit, load: () -> Unit, play: (String) -> Unit,
    prefetch: (List<String>) -> Unit, thumbnails: (List<ThumbnailRequest>) -> Unit) {
    val list = rememberLazyListState()
    PrefetchVisibleVideos(list, state.videos, prefetch, thumbnails)
    // Both destinations draw during navigation, including a cancelled back gesture.
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        TopAppBar(title = { Text("Channel") }, navigationIcon = {
            IconButton(onClick = back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
        })
        LazyColumn(Modifier.fillMaxSize(), state = list, verticalArrangement = Arrangement.spacedBy(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally, contentPadding = PaddingValues(vertical = 16.dp)) {
            state.channel?.let { channel -> item("profile") { ChannelHeader(channel) } }
            items(state.videos, key = { it.url }) { video -> VideoCard(video) { play(video.url) } }
            item(if (state.channel == null) "initial" else "footer") {
                when {
                    state.error != null -> Column(Modifier.padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(state.error.message())
                        TextButton(onClick = load) { Text("Retry") }
                    }
                    state.loading -> AppLoadingIndicator()
                    state.next != null -> LaunchedEffect(state.next) { load() }
                    state.channel != null && state.videos.isEmpty() -> Text("No videos on this channel.")
                }
            }
        }
    }
}

@Composable
private fun ChannelHeader(channel: Channel) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            channel.avatarUrl?.let { AsyncImage(it, null, Modifier.size(72.dp).clip(CircleShape)) }
            Column {
                Text(channel.name, style = MaterialTheme.typography.headlineSmall)
                val details = listOfNotNull("Verified".takeIf { channel.verified }, formatLikeCount(channel.subscriberCount)?.let { "$it subscribers" })
                if (details.isNotEmpty()) Text(details.joinToString(" · "), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        channel.description?.takeIf(String::isNotBlank)?.let { description ->
            var expanded by rememberSaveable { mutableStateOf(false) }
            var overflow by remember { mutableStateOf(false) }
            Text(description, maxLines = if (expanded) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium, onTextLayout = { overflow = it.hasVisualOverflow })
            if (expanded || overflow) TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Show less" else "Show more") }
        }
        HorizontalDivider()
        Text("Videos", style = MaterialTheme.typography.titleLarge)
    }
}
