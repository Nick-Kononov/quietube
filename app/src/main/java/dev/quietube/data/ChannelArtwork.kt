package dev.quietube.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.quietube.account.*
import dev.quietube.links.VIDEO_ID
import dev.quietube.links.videoId
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okio.ByteString.Companion.encodeUtf8

private val Context.artworkIndex by preferencesDataStore("channel_artwork")
private val IMAGE = Regex("https://yt3\\.(?:ggpht|googleusercontent)\\.com/[A-Za-z0-9_./=-]{1,512}")
private const val DAY = 86_400_000L

internal fun ownerImage(json: JsonObject): String? {
    val rows = json.obj("contents")?.obj("twoColumnWatchNextResults")?.obj("results")?.obj("results")?.arr("contents") ?: return null
    val owner = rows.filterIsInstance<JsonObject>().firstNotNullOfOrNull { it.obj("videoSecondaryInfoRenderer")?.obj("owner")?.obj("videoOwnerRenderer") }
    // Collaborative uploads use a stack with the uploader first.
    val first = owner?.obj("avatarStack")?.obj("avatarStackViewModel")?.arr("avatars")?.firstOrNull() as? JsonObject
    val images = first?.obj("avatarViewModel")?.obj("image")?.arr("sources") ?: owner?.obj("thumbnail")?.arr("thumbnails")
    return images?.filterIsInstance<JsonObject>()?.mapNotNull { it.str("url")?.takeIf(IMAGE::matches) }?.lastOrNull()
}

/** Coil keeps the images. TV feeds omit their URLs, so keep a short-lived index across process restarts. */
internal class ArtworkIndex(private val store: DataStore<Preferences>, private val now: () -> Long = System::currentTimeMillis) {
    private fun key(id: String) = stringPreferencesKey(id.encodeUtf8().sha256().hex())
    suspend fun restore(videos: List<Video>): List<Video> {
        val prefs = store.data.first()
        return videos.map { video ->
            val image = if (video.channelAvatar == null) videoId(video.url)?.let { cached(it, prefs) } else null
            if (image != null) video.copy(channelAvatar = image) else video
        }
    }
    suspend fun get(id: String) = cached(id, store.data.first())
    private fun cached(id: String, prefs: Preferences): String? {
        val entry = prefs[key(id)] ?: return null
        val at = entry.substringBefore(' ').toLongOrNull() ?: return null
        return entry.substringAfter(' ').takeIf { now() - at in 0 until DAY && IMAGE.matches(it) }
    }
    suspend fun save(id: String, image: String, current: () -> Boolean) {
        if (!VIDEO_ID.matches(id) || !IMAGE.matches(image)) return
        val key = key(id)
        store.edit { prefs ->
            if (!current()) return@edit
            val time = now()
            prefs[key] = "$time $image"
            val entries = prefs.asMap()
            if (entries.size > 400) entries.minBy { it.value.toString().substringBefore(' ') }.key.let { prefs.remove(it) }
        }
    }
    suspend fun clear() { store.edit { it.clear() } }
}

@Singleton
class ChannelArtwork internal constructor(private val index: ArtworkIndex, http: OkHttpClient, private val revision: () -> Long,
    private val unmetered: () -> Boolean, private val endpoint: String) {
    @Inject constructor(@ApplicationContext context: Context, http: OkHttpClient, sessions: EncryptedSessionStore, network: NetworkStatus) :
        this(ArtworkIndex(context.artworkIndex), http, { sessions.status.value.revision }, network::onUnmeteredWifi, "https://www.youtube.com/youtubei/v1/next")
    private val client = http.newBuilder().cookieJar(CookieJar.NO_COOKIES).followRedirects(false).followSslRedirects(false)
        .callTimeout(4, TimeUnit.SECONDS).build()
    private val found = MutableStateFlow<Map<String, String>>(emptyMap())
    internal val images = found.asStateFlow()
    // When a prefetched card scrolls into view, share the lookup instead of sending another request.
    private val locks = Array(64) { Mutex() }
    private val slots = Semaphore(4)
    @Volatile private var pausedUntil = 0L

    internal fun canPrefetch() = unmetered()
    suspend fun restore(videos: List<Video>): List<Video> = try { index.restore(videos) } catch (_: IOException) { videos }

    internal suspend fun resolve(url: String, speculative: Boolean = false, session: Long = revision()) = withContext(Dispatchers.IO) {
        val id = videoId(url) ?: return@withContext
        try {
            locks[Math.floorMod(id.hashCode(), locks.size)].withLock {
                if (url in found.value) return@withLock
                val saved = index.get(id)
                val image = saved ?: slots.withPermit {
                    if (System.currentTimeMillis() < pausedUntil || session != revision() ||
                        (speculative && !unmetered())) null else lookup(id)
                } ?: return@withLock
                if (saved == null) index.save(id, image) { session == revision() }
                found.update { entries ->
                    if (session != revision()) entries
                    else (if (entries.size >= 80) entries - entries.keys.first() else entries) + (url to image)
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: IOException) { }
        catch (_: IllegalArgumentException) { }
    }

    // Ask for only the public owner thumbnail, without resolving streams or sending a watch ping.
    private suspend fun lookup(id: String): String? {
        val fields = "contents/twoColumnWatchNextResults/results/results/contents/videoSecondaryInfoRenderer/owner/videoOwnerRenderer(thumbnail,avatarStack)"
        // Match the pinned extractor’s WEB version without its startup version probe.
        val body = """{"context":{"client":{"clientName":"WEB","clientVersion":"2.20260805.01.00"}},"videoId":"$id"}"""
        val request = Request.Builder().url("$endpoint?prettyPrint=false&fields=$fields")
            .header("User-Agent", InnerTubeClient.USER_AGENT).post(body.toRequestBody("application/json".toMediaType())).build()
        return client.newCall(request).await().use { response ->
            if (response.code == 429) pausedUntil = System.currentTimeMillis() + PlaybackPrefetcher.RATE_LIMIT_PAUSE_MS
            if (!response.isSuccessful) return null
            val source = response.body.source()
            if (source.request(32 * 1024L + 1)) return null
            val json = accountJson.parseToJsonElement(source.readUtf8()).jsonObject
            ownerImage(json)
        }
    }

    suspend fun clear() { found.value = emptyMap(); index.clear() }
}
