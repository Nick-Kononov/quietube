package dev.quietube.data

import dev.quietube.account.await
import dev.quietube.links.VIDEO_ID
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl

internal fun embedTitle(body: String): String? {
    val value = (Json.parseToJsonElement(body) as? JsonObject)?.get("title") as? JsonPrimitive ?: return null
    return value.content.trim().takeIf { value.isString && it.length in 1..512 && it.none(Char::isISOControl) }
}

/** YouTube's public embed metadata usually keeps the uploader's title even when browse returns a translation. */
@Singleton
class OriginalTitles internal constructor(http: OkHttpClient, private val endpoint: HttpUrl, private val unmetered: () -> Boolean) {
    @Inject constructor(http: OkHttpClient, network: NetworkStatus) :
        this(http, "https://www.youtube.com/oembed".toHttpUrl(), network::onUnmeteredWifi)

    private val client = http.newBuilder().cookieJar(CookieJar.NO_COOKIES).followRedirects(false).followSslRedirects(false)
        .callTimeout(4, TimeUnit.SECONDS).build()
    private val locks = Array(64) { Mutex() }
    private val slots = Semaphore(3)
    @Volatile private var pausedUntil = 0L
    @Volatile private var answers = AnswerCache<String?>(3_600_000L)
    fun cached(id: String) = answers.get(id)?.value
    // Outstanding lookups can only write to the old cache after sign-out.
    fun clear() { answers = AnswerCache(3_600_000L) }

    suspend fun get(id: String, speculative: Boolean = false): String? {
        if (!VIDEO_ID.matches(id)) return null
        val cache = answers
        cache.get(id)?.let { return it.value }
        return withContext(Dispatchers.IO) {
            locks[Math.floorMod(id.hashCode(), locks.size)].withLock {
                cache.get(id)?.let { return@withLock it.value }
                slots.withPermit {
                    if (cache !== answers || System.currentTimeMillis() < pausedUntil || (speculative && !unmetered())) return@withPermit null
                    try {
                        val url = endpoint.newBuilder().addQueryParameter("url", "https://www.youtube.com/watch?v=$id")
                            .addQueryParameter("format", "json").build()
                        client.newCall(Request.Builder().url(url).build()).await().use { response ->
                            if (response.code == 429) pausedUntil = System.currentTimeMillis() + PlaybackPrefetcher.RATE_LIMIT_PAUSE_MS
                            if (response.code == 404 || response.code == 401) cache.put(id, null)
                            if (!response.isSuccessful || cache !== answers) return@use null
                            val source = response.body.source()
                            if (source.request(16 * 1024L + 1)) return@use null
                            embedTitle(source.readUtf8())?.also { cache.put(id, it) }
                        }
                    } catch (_: IOException) { null }
                    catch (_: IllegalArgumentException) { null }
                }
            }
        }
    }
}
