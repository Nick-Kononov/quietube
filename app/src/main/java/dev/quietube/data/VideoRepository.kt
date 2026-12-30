package dev.quietube.data

/** Source-neutral models: UI code must not depend on extractor or InnerTube types. */
data class Video(
    val url: String,
    val title: String,
    val channel: String,
    val thumbnailUrl: String?,
    val durationSeconds: Long,
    val viewCount: Long,
    val published: String?,
    val isLive: Boolean = false,
    val resumePositionMs: Long? = null,
    val likeCount: Long? = null,
    val isShort: Boolean = false,
    val channelId: String? = null,
    val channelAvatar: String? = null,
)

interface Continuation

data class VideoPage(
    val videos: List<Video>,
    val continuation: Continuation? = null,
    val suggestion: String? = null,
    val skippedItems: Boolean = false,
    val playlists: List<PlaylistSummary> = emptyList(),
)

sealed interface VideoError {
    data object ContentUnavailable : VideoError
    data object AgeRestricted : VideoError
    data object AuthExpired : VideoError
    data object ExtractionBroken : VideoError
    data object Network : VideoError
    data object StreamMissing : VideoError
    data object StreamRejected : VideoError
    data object UnsupportedPlayback : VideoError
    data object RateLimited : VideoError
}

sealed interface Outcome<out T> {
    data class Success<T>(val value: T) : Outcome<T>
    data class Failure(val error: VideoError) : Outcome<Nothing>
}

data class Channel(val id: String, val name: String, val avatarUrl: String?, val subscriberCount: Long, val description: String?, val verified: Boolean = false)
/** [channel] comes with the first page only; later pages carry just videos. */
data class ChannelPage(val channel: Channel?, val videos: VideoPage)

data class PlaylistSummary(val id: String, val title: String, val thumbnailUrl: String?, val countText: String?)

interface VideoRepository : AccountActions {
    suspend fun comments(url: String, continuation: Continuation? = null): Outcome<CommentPage> = Outcome.Failure(VideoError.ContentUnavailable)
    suspend fun feed(feed: AccountFeed, continuation: Continuation? = null): Outcome<VideoPage>
    suspend fun playlist(id: String, continuation: Continuation? = null): Outcome<VideoPage>
    /** Always anonymous: browsing a channel is not account activity. */
    suspend fun channel(id: String, continuation: Continuation? = null): Outcome<ChannelPage> = Outcome.Failure(VideoError.ContentUnavailable)
    fun resumePosition(url: String): Long? = null
    /** Streams and basics, as soon as they are known; [playbackExtras] adds the rest. */
    suspend fun playback(url: String): Outcome<PlaybackDetails>
    suspend fun playbackExtras(details: PlaybackDetails): Outcome<PlaybackDetails> = Outcome.Success(details)
    /** The stream URLs were rejected: the next playback() re-extracts, as a new guest. */
    fun renewPlayback(url: String) {}
    /** Videos a list has settled on; the first few may be resolved ahead of a tap. */
    fun preload(urls: List<String>) {}
    /** Drops short-lived feed caches so an explicit refresh fetches from YouTube. */
    fun invalidateFeeds() {}
    suspend fun search(query: String, continuation: Continuation? = null): Outcome<VideoPage>
    /** Autocomplete for a partly typed query; empty when unavailable. */
    suspend fun suggestions(query: String): List<String> = emptyList()
}

interface AnonymousSource {
    suspend fun comments(url: String, continuation: Continuation? = null): Outcome<CommentPage> = Outcome.Failure(VideoError.ContentUnavailable)
    suspend fun playlist(id: String, continuation: Continuation? = null): Outcome<VideoPage>
    suspend fun channel(id: String, continuation: Continuation? = null): Outcome<ChannelPage> = Outcome.Failure(VideoError.ContentUnavailable)
    suspend fun playback(url: String): Outcome<PlaybackDetails>
    suspend fun extras(details: PlaybackDetails): Outcome<PlaybackDetails> = Outcome.Success(details)
    /** Drops the guest identity YouTube gave this app, e.g. on sign-out. */
    fun forgetGuest() {}
    suspend fun search(query: String, continuation: Continuation? = null): Outcome<VideoPage>
    suspend fun suggestions(query: String): List<String> = emptyList()
    /** The current player script's signature timestamp; null when it can't be read. */
    suspend fun signatureTimestamp(videoId: String): Int? = null
}

/** Credentials never enter AnonymousSource. */
interface AccountSource : AccountActions {
    fun invalidateFeeds() {}
    suspend fun playlist(id: String, continuation: Continuation? = null): Outcome<VideoPage>
    fun resumePosition(url: String): Long? = null
    suspend fun feed(feed: AccountFeed, continuation: Continuation? = null): Outcome<VideoPage>
}
enum class AccountFeed { Home, Subscriptions, History, WatchLater, Liked, Playlists }
