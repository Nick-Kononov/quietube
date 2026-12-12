package dev.quietube.ui

import android.content.Context
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.size.Scale
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.quietube.data.NetworkStatus
import dev.quietube.data.Video
import javax.inject.Inject
import javax.inject.Singleton

data class ThumbnailRequest(val url: String, val width: Int, val height: Int, val avatar: Boolean = false)

@Singleton
class ThumbnailPrefetcher @Inject constructor(@ApplicationContext context: Context, network: NetworkStatus) {
    private val queue = ThumbnailQueue(network::onUnmeteredWifi) { request ->
        val disposable = SingletonImageLoader.get(context).enqueue(ImageRequest.Builder(context).data(request.url)
            .size(request.width, request.height).scale(Scale.FILL).build())
        val cancel: () -> Unit = { disposable.dispose() }
        cancel
    }
    fun submit(requests: List<ThumbnailRequest>) = queue.submit(requests)
}

internal class ThumbnailQueue(private val allowed: () -> Boolean, private val enqueue: (ThumbnailRequest) -> (() -> Unit)) {
    private val pending = mutableMapOf<ThumbnailRequest, () -> Unit>()
    fun submit(requests: List<ThumbnailRequest>) {
        val wanted = if (requests.isEmpty() || !allowed()) emptySet() else requests.distinct().let { all ->
            // Large covers must not occupy the slots for their corresponding channel icons.
            val (icons, covers) = all.partition { it.avatar }
            (icons.take(3) + covers.take(3)).toSet()
        }
        pending.keys.filter { it !in wanted }.forEach { pending.remove(it)?.invoke() }
        wanted.filter { it !in pending }.forEach { pending[it] = enqueue(it) }
    }
}

internal fun nearbyVideos(videos: List<Video>, visibleUrls: List<String>): List<Video> {
    val visible = visibleUrls.toSet()
    val first = videos.indexOfFirst { it.url in visible }
    if (first < 0) return emptyList()
    val last = videos.indexOfLast { it.url in visible }
    return listOfNotNull(videos.getOrNull(last + 1), videos.getOrNull(last + 2), videos.getOrNull(first - 1))
}

/** A missing icon needs a round trip before Coil can start. Give it a head start over the two-cover window. */
internal fun artworkLookAhead(videos: List<Video>, visibleUrls: List<String>, avatars: Map<String, String>): List<String> {
    val last = videos.indexOfLast { it.url in visibleUrls }
    if (last < 0) return emptyList()
    return videos.subList(last + 1, minOf(last + 6, videos.size))
        .filter { it.channelAvatar == null && it.url !in avatars }.map { it.url }
}

internal fun thumbnailLookAhead(videos: List<Video>, visibleUrls: List<String>, width: Int, avatarSize: Int = 0,
    avatars: Map<String, String> = emptyMap()): List<ThumbnailRequest> {
    if (width <= 0) return emptyList()
    return nearbyVideos(videos, visibleUrls).flatMap { video ->
        val cover = highResThumbnail(video.url) ?: video.thumbnailUrl
        val avatar = video.channelAvatar ?: avatars[video.url]
        listOfNotNull(cover?.let { ThumbnailRequest(it, width, (width*9/16).coerceAtLeast(1)) },
            avatar?.takeIf { avatarSize > 0 }?.let { ThumbnailRequest(it, avatarSize, avatarSize, avatar = true) })
    }.distinct()
}
