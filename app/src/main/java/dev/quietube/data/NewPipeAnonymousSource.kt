package dev.quietube.data

import dev.quietube.links.*
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabs
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler
import java.io.IOException
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.ListExtractor.InfoItemsPage
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.comments.CommentsInfo
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.search.SearchExtractor.NothingFoundException
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.YoutubeJavaScriptPlayerManager
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.Stream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType

private class ChannelCursor(val id: String, val tab: ListLinkHandler, val page: Page) : Continuation
private class CommentCursor(val url: String, val page: Page) : Continuation
private class PlaylistCursor(val id: String, val page: Page) : Continuation
/** Holds signed stream URLs: memory only, and deliberately not a data class so it can't be printed. */
private class PlayerCursor(val player: Response) : Continuation

private data class SearchContinuation(val query: String, val page: Page) : Continuation
private val DIGITS = Regex("[0-9]+")

private fun StreamType.isLive() = this == StreamType.LIVE_STREAM || this == StreamType.AUDIO_LIVE_STREAM
private fun StreamInfoItem.toVideo() = Video(url, name, uploaderName.orEmpty(), thumbnails.maxByOrNull { it.height }?.url,
    duration, viewCount, textualUploadDate, streamType.isLive(), isShort = isShortFormContent, channelId = channelIdFromUrl(uploaderUrl),
    channelAvatar = uploaderAvatars.orEmpty().maxByOrNull { it.height }?.url)

@Singleton
class NewPipeAnonymousSource @Inject constructor(private val downloader: ExtractorDownloader, private val limit: RateLimitPause) : AnonymousSource {
    // All use, including lazy initialization of extractor global state, happens on IO.
    private val service by lazy {
        NewPipe.init(downloader, Localization("en", "US"), ContentCountry("US"))
        ServiceList.YouTube
    }
    private fun failure(e: Exception) = Outcome.Failure(mapExtractorError(e).also { if (it == VideoError.RateLimited) limit.trip() })
    override fun forgetGuest() = downloader.forgetGuest()

    override suspend fun comments(url: String, continuation: Continuation?): Outcome<CommentPage> = withContext(Dispatchers.IO) {
        try {
            val cursor = continuation as? CommentCursor
            if (continuation != null && (cursor == null || cursor.url != url))
                return@withContext Outcome.Failure(VideoError.ExtractionBroken)
            val info = if (cursor == null) CommentsInfo.getInfo(service, url) else null
            if (cursor == null && info == null) return@withContext Outcome.Failure(VideoError.ContentUnavailable)
            if (info?.isCommentsDisabled == true) return@withContext Outcome.Success(CommentPage(emptyList(), disabled = true))
            val page = if (cursor == null) InfoItemsPage(info!!.relatedItems, info.nextPage, info.errors)
                else CommentsInfo.getMoreItems(service, url, cursor.page)
            var skipped = page.errors.isNotEmpty()
            val comments = page.items.mapNotNull { item ->
                try { CommentMapper.map(item) } catch (_: Exception) { skipped = true; null }
            }.distinctBy { it.id }
            if (comments.isEmpty() && skipped) return@withContext Outcome.Failure(VideoError.ExtractionBroken)
            Outcome.Success(CommentPage(comments, page.nextPage?.takeIf { Page.isValid(it) }?.let { CommentCursor(url, it) },
                total = info?.commentsCount?.takeIf { it >= 0 }, skippedItems = skipped))
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { failure(e) }
    }

    override suspend fun channel(id: String, continuation: Continuation?): Outcome<ChannelPage> = withContext(Dispatchers.IO) {
        try {
            if (!CHANNEL_ID.matches(id)) return@withContext Outcome.Failure(VideoError.ContentUnavailable)
            val cursor = continuation as? ChannelCursor
            if (continuation != null && cursor?.id != id) return@withContext Outcome.Failure(VideoError.ExtractionBroken)
            val info = if (cursor == null) ChannelInfo.getInfo(service, channelUrl(id)) else null
            val channel = info?.let { Channel(id, it.name, it.avatars.maxByOrNull { image -> image.height }?.url,
                it.subscriberCount, it.description, it.isVerified) }
            val tab = cursor?.tab ?: info?.tabs?.firstOrNull { ChannelTabs.VIDEOS in it.contentFilters }
                ?: return@withContext if (info?.errors?.isNotEmpty() == true) Outcome.Failure(VideoError.ExtractionBroken)
                    else Outcome.Success(ChannelPage(channel, VideoPage(emptyList())))
            val page = if (cursor == null) {
                val uploads = ChannelTabInfo.getInfo(service, tab)
                InfoItemsPage(uploads.relatedItems, uploads.nextPage, uploads.errors)
            } else ChannelTabInfo.getMoreItems(service, tab, cursor.page)
            val videos = page.items.filterIsInstance<StreamInfoItem>().mapNotNull { item ->
                try { item.toVideo().copy(channelId = id) } catch (_: Exception) { null }
            }
            if (videos.isEmpty() && (page.items.isNotEmpty() || page.errors.isNotEmpty())) Outcome.Failure(VideoError.ExtractionBroken)
            else Outcome.Success(ChannelPage(channel, VideoPage(videos, page.nextPage?.takeIf { Page.isValid(it) }?.let { ChannelCursor(id, tab, it) })))
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { failure(e) }
    }

    override suspend fun playlist(id: String, continuation: Continuation?): Outcome<VideoPage> = withContext(Dispatchers.IO) {
        try {
            if (!PLAYLIST_ID.matches(id)) return@withContext Outcome.Failure(VideoError.ContentUnavailable)
            val url = "https://www.youtube.com/playlist?list=$id"
            val cursor = continuation as? PlaylistCursor
            if (continuation != null && (cursor == null || cursor.id != id)) return@withContext Outcome.Failure(VideoError.ExtractionBroken)
            val page = if (cursor == null) {
                val info = PlaylistInfo.getInfo(service, url)
                InfoItemsPage(info.relatedItems, info.nextPage, info.errors)
            } else PlaylistInfo.getMoreItems(service, url, cursor.page)
            val videos = page.items.mapNotNull { item -> try { item.toVideo() } catch (_: Exception) { null } }
            if (videos.isEmpty() && page.errors.isNotEmpty()) Outcome.Failure(VideoError.ExtractionBroken)
            else Outcome.Success(VideoPage(videos, page.nextPage?.takeIf { Page.isValid(it) }?.let { PlaylistCursor(id, it) },
                skippedItems = page.errors.isNotEmpty()))
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { failure(e) }
    }

    override suspend fun playback(url: String): Outcome<PlaybackDetails> = withContext(Dispatchers.IO) {
        try {
            val youtube = service
            val call = PlaybackCall()
            val details = playbackDetails(downloader.during(call) { StreamInfo.getInfo(youtube, url) })
            if (StreamSelector.select(details, 1080) == null) Outcome.Failure(VideoError.ContentUnavailable)
            else Outcome.Success(details.copy(pending = call.player?.let(::PlayerCursor)))
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            failure(e).also {
                // The guest identity may be what YouTube objects to; the next attempt starts with a new one.
                if (e is HttpFailure || it.error == VideoError.RateLimited || it.error == VideoError.ExtractionBroken) downloader.forgetGuest()
            }
        }
    }

    override suspend fun extras(details: PlaybackDetails): Outcome<PlaybackDetails> = withContext(Dispatchers.IO) {
        try {
            val cursor = details.pending as? PlayerCursor ?: return@withContext Outcome.Success(details)
            val youtube = service
            val full = playbackDetails(downloader.during(PlaybackCall(cursor.player)) { StreamInfo.getInfo(youtube, details.video.url) })
            // Keep the streams that are already playing.
            Outcome.Success(full.copy(videoStreams = details.videoStreams, audioStreams = details.audioStreams, hlsUrl = details.hlsUrl, dashUrl = details.dashUrl))
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { failure(e) }
    }

    private fun playbackDetails(info: StreamInfo): PlaybackDetails {
        val video = Video(info.url, info.name, info.uploaderName.orEmpty(),
            info.thumbnails.maxByOrNull { it.height }?.url, info.duration,
            info.viewCount, info.textualUploadDate, info.streamType.isLive(), channelId = channelIdFromUrl(info.uploaderUrl),
            channelAvatar = info.uploaderAvatars.orEmpty().maxByOrNull { it.height }?.url, likeCount = info.likeCount.takeIf { it >= 0 })
        fun delivery(stream: Stream): Delivery = when (stream.deliveryMethod) {
            DeliveryMethod.DASH -> Delivery.Dash
            DeliveryMethod.HLS -> Delivery.Hls
            else -> Delivery.Progressive
        }
        val videos = (info.videoOnlyStreams + info.videoStreams).mapNotNull { stream ->
            try {
                if (!stream.isUrl || stream.content.isBlank()) null
                else StreamVariant(stream.content, stream.format?.mimeType,
                    stream.height.takeIf { it > 0 } ?: DIGITS.find(stream.getResolution())?.value?.toIntOrNull() ?: 0,
                    stream.bitrate, stream.isVideoOnly(), stream.codec.orEmpty(), delivery(stream))
            } catch (_: Exception) { null }
        }
        val audio = info.audioStreams.mapNotNull { stream ->
            try {
                if (!stream.isUrl || stream.content.isBlank()) null
                else StreamVariant(stream.content, stream.format?.mimeType, bitrate = stream.averageBitrate,
                    delivery = delivery(stream), audioRole = when (stream.audioTrackType) {
                        AudioTrackType.ORIGINAL -> AudioRole.Original
                        AudioTrackType.DUBBED -> AudioRole.Dubbed
                        AudioTrackType.DESCRIPTIVE -> AudioRole.Descriptive
                        AudioTrackType.SECONDARY -> AudioRole.Secondary
                        else -> AudioRole.Unknown
                    }, audioLanguage = stream.audioLocale?.toLanguageTag())
            } catch (_: Exception) { null }
        }
        val related = info.relatedItems.filterIsInstance<StreamInfoItem>()
            .mapNotNull { item -> try { item.toVideo() } catch (_: Exception) { null } }.distinctBy { it.url }
        val durationMs = info.duration * 1000
        // Chapters and previews are extras: a parser change there must not cost playback.
        val chapters = try {
            normalizeChapters(info.streamSegments.orEmpty().mapNotNull { s -> s.title?.let { Chapter(it, s.startTimeSeconds * 1000L) } }, durationMs)
        } catch (_: Exception) { emptyList() }
        val storyboard = try {
            chooseStoryboard(info.previewFrames.orEmpty().map { f ->
                Storyboard(f.urls.orEmpty(), f.frameWidth, f.frameHeight, f.totalCount,
                    f.durationPerFrame.toLong().takeIf { it > 0 } ?: (durationMs / f.totalCount.coerceAtLeast(1)), f.framesPerPageX, f.framesPerPageY)
            })
        } catch (_: Exception) { null }
        return PlaybackDetails(video, videos, audio, info.hlsUrl?.takeIf { it.isNotBlank() },
            info.dashMpdUrl?.takeIf { it.isNotBlank() }, related, videoDescription(info.description),
            chapters.takeUnless { video.isLive }.orEmpty(), storyboard.takeUnless { video.isLive })
    }

    private val suggestionCache = object : LinkedHashMap<String, List<String>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<String>>?) = size > 50
    }
    // Anonymous, like search: the cookie-less extractor client sends only the typed text.
    override suspend fun suggestions(query: String): List<String> = withContext(Dispatchers.IO) {
        val key = suggestionQuery(query) ?: return@withContext emptyList()
        synchronized(suggestionCache) { suggestionCache[key] }?.let { return@withContext it }
        try {
            cleanSuggestions(service.suggestionExtractor.suggestionList(key)).also { synchronized(suggestionCache) { suggestionCache[key] = it } }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { emptyList() }
    }

    // Reads YouTube's public player script without cookies; NewPipe caches it, so this is usually free.
    override suspend fun signatureTimestamp(videoId: String): Int? = withContext(Dispatchers.IO) {
        try { service; YoutubeJavaScriptPlayerManager.getSignatureTimestamp(videoId) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
    }

    override suspend fun search(query: String, continuation: Continuation?): Outcome<VideoPage> = withContext(Dispatchers.IO) {
        try {
            if (query.isBlank()) return@withContext Outcome.Success(VideoPage(emptyList()))
            val handler = service.searchQHFactory.fromQuery(query, listOf("videos"), "")
            val items: List<InfoItem>
            val next: Page?
            val suggestion: String?
            val partial: Boolean
            if (continuation != null) {
                val cursor = continuation as? SearchContinuation
                    ?: return@withContext Outcome.Failure(VideoError.ExtractionBroken)
                if (cursor.query != query) return@withContext Outcome.Failure(VideoError.ExtractionBroken)
                val page = SearchInfo.getMoreItems(service, handler, cursor.page)
                items = page.items
                next = page.nextPage
                suggestion = null
                partial = searchPageError(page.errors) != null
                if (items.isEmpty()) searchPageError(page.errors)?.let { return@withContext Outcome.Failure(it) }
            } else {
                val info = SearchInfo.getInfo(service, handler)
                items = info.relatedItems
                next = info.nextPage
                suggestion = info.searchSuggestion?.takeIf { it.isNotBlank() }
                partial = searchPageError(info.errors) != null
                if (items.isEmpty()) searchPageError(info.errors)?.let { return@withContext Outcome.Failure(it) }
            }
            var skipped = partial
            val videos = items.filterIsInstance<StreamInfoItem>().mapNotNull { item ->
                try {
                    if (item.url.isBlank() || item.name.isBlank()) { skipped = true; null }
                    else item.toVideo()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    skipped = true
                    null
                }
            }
            if (videos.isEmpty() && skipped) return@withContext Outcome.Failure(VideoError.ExtractionBroken)
            Outcome.Success(VideoPage(videos,
                next?.takeIf { Page.isValid(it) }?.let { SearchContinuation(query, it) }, suggestion, skipped))
        } catch (e: NothingFoundException) {
            Outcome.Success(VideoPage(emptyList()))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure(e)
        }
    }
}

internal fun suggestionQuery(query: String): String? = query.trim().replace(WHITESPACE, " ").take(100).takeIf(String::isNotEmpty)
internal fun cleanSuggestions(values: List<String>): List<String> =
    values.map { it.trim().take(200) }.filter(String::isNotBlank).distinctBy { it.lowercase(Locale.ROOT) }.take(10)
private val WHITESPACE = Regex("\\s+")

internal fun mapExtractorError(error: Exception): VideoError = when (error) {
    is AgeRestrictedContentException -> VideoError.AgeRestricted
    // YouTube words an exhausted guest session like a missing video: "This content isn't available, try again later."
    is ContentNotAvailableException -> if (error.message?.contains("try again later", ignoreCase = true) == true) VideoError.RateLimited else VideoError.ContentUnavailable
    // The bot check is a ParsingException, but waiting fixes it and an extractor update does not.
    is ReCaptchaException, is SignInConfirmNotBotException -> VideoError.RateLimited
    is HttpFailure -> if (error.status == 429) VideoError.RateLimited else VideoError.Network
    is IOException -> VideoError.Network
    else -> VideoError.ExtractionBroken
}

/** NewPipe wraps legitimate empty-search results in an error; distinguish that from parse failure. */
internal fun searchPageError(errors: List<Throwable>): VideoError? = errors
    .firstOrNull { it !is NothingFoundException }
    ?.let { if (it is Exception) mapExtractorError(it) else VideoError.ExtractionBroken }
