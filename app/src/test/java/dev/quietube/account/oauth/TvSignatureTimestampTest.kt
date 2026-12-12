package dev.quietube.account.oauth

import org.junit.Assert.assertEquals
import org.junit.Test

class TvSignatureTimestampTest {
    @Test fun `the TV variant suffix is added to a five-digit timestamp and replaces any other suffix`() {
        assertEquals(20795001L, tvSignatureTimestamp(20795))
        assertEquals(20795001L, tvSignatureTimestamp(20795123))
    }
}
