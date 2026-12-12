package dev.quietube.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ResumePositionTest {
    @Test fun `unfinished video resumes but completed video restarts`() {
        assertEquals(30_000L, resumablePosition(30_000, 120_000))
        assertEquals(0L, resumablePosition(118_000, 120_000))
        assertEquals(0L, resumablePosition(-1, 120_000))
        assertEquals(30_000L, resumablePosition(30_000, -1))
    }
    @Test fun `a finished video is saved at its end and still restarts`() {
        assertEquals(120_000L, savedPosition(120_400, 120_000)); assertEquals(0L, savedPosition(-5, 120_000)); assertEquals(30_000L, savedPosition(30_000, -1))
        assertEquals(0L, playbackStart(null, savedPosition(119_000, 120_000), 120, live = false))
        assertEquals(60_000L, playbackStart(null, savedPosition(60_000, 120_000), 120, live = false))
    }
    @Test fun `sync messages explain the problem in words`() {
        assertEquals("This video won't appear in your YouTube history (couldn't reach YouTube). Playback continues.", watchSyncMessage(dev.quietube.data.VideoError.Network, started = false))
        assertFalse(watchSyncMessage(dev.quietube.data.VideoError.ExtractionBroken, started = true).contains("ExtractionBroken"))
    }
}
