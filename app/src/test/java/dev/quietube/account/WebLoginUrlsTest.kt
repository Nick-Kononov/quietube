package dev.quietube.account

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import okhttp3.HttpUrl.Companion.toHttpUrl

class WebLoginUrlsTest {
    @Test fun startsAtGoogleAndReturnsThroughYouTubeSignIn() {
        val start = WebLoginUrls.START.toHttpUrl()
        assertTrue(WebLoginUrls.allowed(start.scheme, start.host))
        val next = start.queryParameter("continue")!!.toHttpUrl()
        assertEquals("www.youtube.com", next.host); assertEquals("/signin", next.encodedPath)
        assertEquals("true", next.queryParameter("action_handle_signin")); assertEquals("/", next.queryParameter("next"))
    }
    @Test fun allowsOnlyGoogleAndYouTubeSignInHosts() {
        listOf("accounts.google.com", "gds.google.com", "accounts.youtube.com", "m.youtube.com", "youtube.com", "accounts.google.co.uk", "accounts.google.com.au", "accounts.google.de")
            .forEach { assertTrue(it, WebLoginUrls.allowed("https", it)) }
        listOf("evilgoogle.com", "google.com.evil.com", "accounts.google.evil.com", "accounts.google.co.uk.evil.com", "www.google.de", "example.com", "", null)
            .forEach { assertFalse(it.toString(), WebLoginUrls.allowed("https", it)) }
        assertFalse(WebLoginUrls.allowed("http", "accounts.google.com")); assertFalse(WebLoginUrls.allowed("intent", "m.youtube.com")); assertFalse(WebLoginUrls.allowed(null, "youtube.com"))
    }
}
