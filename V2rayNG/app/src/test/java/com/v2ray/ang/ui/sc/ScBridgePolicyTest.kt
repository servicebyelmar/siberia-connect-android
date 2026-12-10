package com.v2ray.ang.ui.sc

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Доступ к JS-мосту: только наш кабинет и только недавнее касание для буфера обмена. */
class ScBridgePolicyTest {

    private val hosts = setOf("sibirapp.duckdns.org", "sibir-cloud-api.ru:9443")

    @Test
    fun ourPagesAreTrusted() {
        assertTrue(ScBridgePolicy.isTrustedPage("https://sibirapp.duckdns.org/app/?native=1", hosts))
        assertTrue(ScBridgePolicy.isTrustedPage("https://sibir-cloud-api.ru:9443/app/?native=1", hosts))
        assertTrue(ScBridgePolicy.isTrustedPage("https://sibirapp.duckdns.org/sc-ice/", hosts))
    }

    @Test
    fun foreignPagesAreRejected() {
        assertFalse(ScBridgePolicy.isTrustedPage("https://sibirapp.duckdns.org.evil.com/app/", hosts))
        assertFalse(ScBridgePolicy.isTrustedPage("https://evil.com/?https://sibirapp.duckdns.org/", hosts))
        assertFalse(ScBridgePolicy.isTrustedPage("http://sibirapp.duckdns.org/app/", hosts))
        assertFalse(ScBridgePolicy.isTrustedPage(null, hosts))
        assertFalse(ScBridgePolicy.isTrustedPage("", hosts))
        assertFalse(ScBridgePolicy.isTrustedPage("about:blank", hosts))
    }

    @Test
    fun pasteNeedsRecentTouch() {
        assertFalse(ScBridgePolicy.pasteAllowed(0, 10_000))
        assertTrue(ScBridgePolicy.pasteAllowed(1_000, 1_000))
        assertTrue(ScBridgePolicy.pasteAllowed(1_000, 1_000 + ScBridgePolicy.PASTE_TOUCH_WINDOW_MS))
        assertFalse(ScBridgePolicy.pasteAllowed(1_000, 1_001 + ScBridgePolicy.PASTE_TOUCH_WINDOW_MS))
        assertFalse(ScBridgePolicy.pasteAllowed(2_000, 1_900))
    }
}
