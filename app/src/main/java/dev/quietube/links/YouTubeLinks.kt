package dev.quietube.links

import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder

/** Shapes of YouTube's IDs; anything placed in a request is checked against them first. */
internal val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")
private val videoIdPattern = Regex("(?:[?&]v=|/shorts/|/live/|youtu\\.be/)([A-Za-z0-9_-]{11})")
internal fun videoId(url: String?): String? = url?.let { videoIdPattern.find(it)?.groupValues?.get(1) }
/** The plain watch link for sharing: no playlist, timestamp or tracking parameters. */
internal fun shareableLink(url: String): String? = videoId(url)?.let { "https://www.youtube.com/watch?v=$it" }
internal val CHANNEL_ID = Regex("UC[A-Za-z0-9_-]{22}")
private val channelPath = Regex("https://(?:www\\.|m\\.)?youtube\\.com/channel/(UC[A-Za-z0-9_-]{22})(?:[/?#].*)?")
/** The channel ID in an extractor uploader URL; handles and other shapes are not resolved here. */
internal fun channelIdFromUrl(url: String?): String? = url?.trim()?.let { channelPath.matchEntire(it)?.groupValues?.get(1) }
internal fun channelUrl(id: String): String = "https://www.youtube.com/channel/$id"
internal val PLAYLIST_ID = Regex("[A-Za-z0-9_-]{2,150}")
private val digits = Regex("[0-9]+")
private val httpsUrl = Regex("https://[^\\s<>\"\\u0000-\\u001f]+", RegexOption.IGNORE_CASE)
private val timestamp = Regex("(?:(\\d+)h)?(?:(\\d+)m)?(?:(\\d+)s)?")
private fun seconds(value: String): Long? {
    if (value.matches(digits)) return value.toLongOrNull()?.takeIf { it <= Long.MAX_VALUE / 1000 }
    val match = timestamp.matchEntire(value)?.takeIf { value.isNotEmpty() } ?: return null
    return try {
        match.groupValues.drop(1).zip(listOf(3600L, 60L, 1L)).fold(0L) { sum, (part, unit) ->
            Math.addExact(sum, Math.multiplyExact(if (part.isEmpty()) 0 else part.toLong(), unit))
        }.takeIf { it <= Long.MAX_VALUE / 1000 }
    } catch (_: ArithmeticException) { null } catch (_: NumberFormatException) { null }
}
fun parseYouTubeLink(value: String): String? = try {
    val uri = URI(value.trim())
    val host = uri.host?.lowercase()
    if (uri.scheme?.lowercase() != "https" || uri.rawUserInfo != null || uri.port != -1 ||
        host !in setOf("youtube.com", "www.youtube.com", "m.youtube.com", "youtu.be")) null
    else {
        val params = uri.rawQuery.orEmpty().split('&').filter(String::isNotEmpty).map {
            val pair = it.split('=', limit = 2)
            URLDecoder.decode(pair[0], "UTF-8") to URLDecoder.decode(pair.getOrElse(1) { "" }, "UTF-8")
        }
        val path = uri.rawPath.orEmpty()
        val id = when {
            host == "youtu.be" -> path.removePrefix("/")
            path == "/watch" -> params.singleOrNull { it.first == "v" }?.second
            path.startsWith("/shorts/") -> path.removePrefix("/shorts/")
            path.startsWith("/live/") -> path.removePrefix("/live/")
            else -> null
        }
        val times = params.filter { it.first in setOf("t", "start") }
        val rawTime = times.singleOrNull()?.second ?: uri.rawFragment?.takeIf { it.startsWith("t=") }?.removePrefix("t=")
        val time = rawTime?.let(::seconds)
        if (id == null || !VIDEO_ID.matches(id) || times.size > 1 || (rawTime != null && time == null)) null
        else "https://www.youtube.com/watch?v=$id" + (time?.let { "&t=$it" } ?: "")
    }
} catch (_: IllegalArgumentException) { null } catch (_: URISyntaxException) { null }

fun sharedYouTubeLink(text: String): String? = httpsUrl.findAll(text).mapNotNull { parseYouTubeLink(it.value.trimEnd('.', ',', ')', ']', '}', '!', ';')) }.firstOrNull()
internal fun linkStartMs(canonical: String): Long? = canonical.substringAfter("&t=", "").toLongOrNull()?.let { Math.multiplyExact(it, 1000) }
