package dev.quietube.account

import org.junit.Assert.*
import org.junit.Test

class SessionCookiesTest {
    @Test fun `stored format written by earlier versions is read and rewritten unchanged`() {
        val stored = """{"cookies":[{"name":"SAPISID","value":"fake-primary","expires":99999999999999},{"name":"LOGIN_INFO","value":"fake-login"}]}"""
        val cookies = SessionCookies.decoded(stored)
        assertEquals("fake-primary", cookies.value("SAPISID")); assertEquals("fake-login", cookies.value("LOGIN_INFO"))
        assertEquals(stored, cookies.encoded())
    }
    @Test fun `a damaged stored session fails without quoting its contents`() {
        val error = assertThrows(IllegalArgumentException::class.java) { SessionCookies.decoded("""{"cookies":[{"name":"SAPISID","value":{"secret":"FAKE_SECRET"}}]}""") }
        assertFalse(error.message.orEmpty().contains("FAKE_SECRET")); assertNull(error.cause)
    }
    @Test fun `third party cookie can replace absent SAPISID`() {
        val cookies = SessionCookies.fromHeader("LOGIN_INFO=fake; __Secure-3PAPISID=third=value")
        assertEquals("third=value", cookies.value("__Secure-3PAPISID")); assertFalse(cookies.toString().contains("third=value"))
    }
    @Test(expected = IllegalArgumentException::class) fun `missing login marker is rejected`() { SessionCookies.fromHeader("SAPISID=fake") }
    @Test(expected = IllegalArgumentException::class) fun `header injection is rejected`() { SessionCookies.fromHeader("SAPISID=fake\r\nX-Injected: value; LOGIN_INFO=fake") }
}
