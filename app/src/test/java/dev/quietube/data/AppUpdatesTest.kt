package dev.quietube.data

import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

private class FakeUpdateStore(initial: SavedUpdates = SavedUpdates()) : UpdateStore {
    override val saved = MutableStateFlow(initial)
    var full = false
    override suspend fun automatic(enabled: Boolean) { saved.update { it.copy(automatic = enabled) } }
    override suspend fun checked(at: Long, latest: String) { if (full) throw IOException("full"); saved.update { it.copy(checkedAt = at, latest = latest) } }
    override suspend fun announced(version: String) { if (full) throw IOException("full"); saved.update { it.copy(announced = version) } }
}

class AppUpdatesTest {
    private val day = 24 * 60 * 60 * 1000L
    private var now = 100 * day
    private fun release(tag: String, extra: String = "") = MockResponse().setBody("""{"tag_name":"$tag","html_url":"https://example.com/","draft":false,"prerelease":false,"assets":[]$extra}""")
    private fun MockWebServer.updates(store: UpdateStore, installed: String = "0.8.2") = AppUpdates(store, installed, url("/")) { now }

    @Test fun versionsCompareByNumber() {
        assertTrue(isNewer("0.5.10", "0.5.9"))
        assertTrue(isNewer("1.0", "0.9.9"))
        assertTrue(isNewer("0.9.0.1", "0.9.0"))
        assertFalse(isNewer("0.9", "0.9.0"))
        assertFalse(isNewer("0.8.2", "0.8.2"))
        assertFalse(isNewer("0.8.1", "0.8.2"))
        assertFalse("Unknown versions never prompt", isNewer("0.9.0", ""))
        assertFalse(isNewer("latest", "0.8.2"))
    }
    @Test fun betasGiveWayToTheirFinalRelease() {
        assertTrue(isNewer("0.8.3", "0.8.3-beta.1"))
        assertFalse(isNewer("0.8.2", "0.8.3-beta.1"))
        assertFalse("Betas are never offered", isNewer("0.8.4-beta.1", "0.8.2"))
    }
    @Test fun onlyPublishedStableReleasesCount() {
        assertEquals("0.9.0", parseRelease("""{"tag_name":"v0.9.0","body":"Notes"}"""))
        assertNull(parseRelease("""{"tag_name":"v0.9.0","draft":true}"""))
        assertNull(parseRelease("""{"tag_name":"v0.9.0","prerelease":true}"""))
        assertNull(parseRelease("""{"tag_name":"v0.9.0-beta.1"}"""))
        assertNull(parseRelease("""{"tag_name":"v0.9.0 <b>"}"""))
        assertNull(parseRelease("""{"tag_name":"v99999999999.0"}"""))
        assertNull(parseRelease("{}"))
    }
    @Test fun aManualCheckWorksWhileAutomaticChecksAreOff() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(release("v0.9.0"))
            val updates = server.updates(FakeUpdateStore())
            assertEquals(UpdateState(), updates.state.first())
            updates.check()
            assertEquals(UpdateState(false, "0.9.0", UpdateStatus.UpToDate), updates.state.first())
            val request = server.takeRequest()
            assertEquals("/repos/Nick-Kononov/quietube/releases/latest", request.path)
            assertNull(request.getHeader("Cookie"))
            assertNull(request.getHeader("Authorization"))
            assertFalse("The installed version isn't sent", request.headers.toString().contains("0.8.2"))
        }
    }
    @Test fun failuresKeepTheKnownUpdateAndStayDue() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(403))
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", server.url("/elsewhere")))
            server.enqueue(MockResponse().setBody("not json"))
            val store = FakeUpdateStore(SavedUpdates(latest = "0.9.0"))
            val updates = server.updates(store)
            repeat(4) { updates.check(); assertEquals(UpdateState(false, "0.9.0", UpdateStatus.Failed), updates.state.first()) }
            assertEquals("Redirects aren't followed", 4, server.requestCount)
            assertEquals(0L, store.saved.value.checkedAt)
        }
    }
    @Test fun aFullDiskFailsTheCheckInsteadOfCrashing() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(release("v0.9.0"))
            val updates = server.updates(FakeUpdateStore(SavedUpdates(automatic = true)).apply { full = true })
            assertNull(updates.checkDaily())
            assertEquals(UpdateStatus.Failed, updates.state.first().status)
        }
    }
    @Test fun automaticChecksAreOffByDefault() = runBlocking {
        MockWebServer().use { server ->
            assertNull(server.updates(FakeUpdateStore()).checkDaily())
            assertEquals(0, server.requestCount)
        }
    }
    @Test fun automaticChecksRunOnceADayAndAnnounceEachVersionOnce() = runBlocking {
        MockWebServer().use { server ->
            repeat(2) { server.enqueue(release("v0.9.0")) }
            server.enqueue(release("v0.9.1"))
            val updates = server.updates(FakeUpdateStore(SavedUpdates(automatic = true)))
            assertEquals("0.9.0", updates.checkDaily())
            now += day - 1
            assertNull(updates.checkDaily())
            assertEquals(1, server.requestCount)
            now += 1
            assertNull("Already announced", updates.checkDaily())
            assertEquals(2, server.requestCount)
            now += day
            assertEquals("0.9.1", updates.checkDaily())
            now -= 10 * day
            server.enqueue(release("v0.9.1"))
            assertNull(updates.checkDaily())
            assertEquals("A clock set back doesn't block checks", 4, server.requestCount)
        }
    }
    @Test fun anInstalledUpdateIsNoLongerOffered() = runBlocking {
        MockWebServer().use { server ->
            val store = FakeUpdateStore(SavedUpdates(latest = "0.9.0"))
            assertEquals("0.9.0", server.updates(store).state.first().available)
            assertNull(server.updates(store, "0.9.0").state.first().available)
        }
    }
}
