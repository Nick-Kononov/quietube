package dev.quietube.playback

import dev.quietube.data.VideoError
import org.junit.Assert.*
import org.junit.Test

class PlaybackFailureTest {
    @Test fun missingStreamGetsFreshUrlsAndItsOwnMessage() {
        val failure = playbackFailure(404, 2004)
        assertTrue(failure.refreshable)
        assertEquals(VideoError.StreamMissing, failure)
    }

    @Test fun rejectedUrlsStillRefresh() {
        for (status in listOf(403, 410)) {
            val failure = playbackFailure(status, 2004)
            assertTrue(failure.refreshable)
            assertEquals(VideoError.StreamRejected, failure)
        }
    }

    @Test fun otherFailuresDoNotRefresh() {
        for ((expected, failure) in listOf(
            VideoError.RateLimited to playbackFailure(429, 2004),
            VideoError.Network to playbackFailure(null, 2001),
            VideoError.UnsupportedPlayback to playbackFailure(null, 4003),
        )) {
            assertEquals(expected, failure)
            assertFalse(failure.refreshable)
        }
    }
}
