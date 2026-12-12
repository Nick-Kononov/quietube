package dev.quietube.account

import dev.quietube.data.*
import org.junit.Assert.*
import org.junit.Test

class VideoFeedPageTest {
    private val video = Video("https://www.youtube.com/watch?v=abcdefghijk", "Video", "Channel", null, 100, 1, null)
    private val short = video.copy(url = "https://www.youtube.com/watch?v=bcdefghijkl", isShort = true)
    private val page = VideoPage(listOf(video, short), playlists = listOf(PlaylistSummary("RDabcdefghijk", "Mix", null, "No videos")))
    @Test fun homeKeepsOnlyRegularVideos() {
        val kept = videoFeedPage(page, hideShorts = true)
        assertEquals(listOf(video), kept.videos); assertTrue(kept.playlists.isEmpty())
    }
    @Test fun otherFeedsDropPlaylistsButKeepShorts() {
        val kept = videoFeedPage(page, hideShorts = false)
        assertEquals(listOf(video, short), kept.videos); assertTrue(kept.playlists.isEmpty())
    }
}
