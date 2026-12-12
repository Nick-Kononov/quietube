package dev.quietube.ui

import androidx.compose.runtime.*
import dev.quietube.data.OriginalTitles
import dev.quietube.links.videoId

@Stable
internal class VideoTitles(val originals: OriginalTitles, val replacements: () -> Map<String, String>, val enabled: () -> Boolean, val request: (String) -> Unit)

internal val LocalVideoTitles = staticCompositionLocalOf<VideoTitles?> { null }

@Composable
internal fun uploaderTitle(url: String?, fallback: String): String {
    val source = LocalVideoTitles.current?.originals ?: return fallback
    val id = videoId(url) ?: return fallback
    var title by remember(source, id) { mutableStateOf(source.cached(id)) }
    LaunchedEffect(source, id) { title = source.get(id) }
    return title ?: fallback
}

// A translated community title shouldn't undo a restored original in another writing system.
internal fun preferredTitle(original: String, replacement: String?): String {
    if (replacement == null) return original
    fun script(title: String) = title.filter(Char::isLetter).groupingBy { Character.UnicodeScript.of(it.code) }.eachCount().maxByOrNull { it.value }?.key
    return replacement.takeIf { script(original) == script(it) } ?: original
}

@Composable
internal fun displayTitle(url: String?, fallback: String): String {
    val titles = LocalVideoTitles.current ?: return fallback
    val id = videoId(url) ?: return fallback
    val original = uploaderTitle(url, fallback)
    val on = titles.enabled()
    LaunchedEffect(id, on) { if (on) titles.request(id) }
    val replacement = if (on) titles.replacements()[id] else null
    return remember(original, replacement) { preferredTitle(original, replacement) }
}
