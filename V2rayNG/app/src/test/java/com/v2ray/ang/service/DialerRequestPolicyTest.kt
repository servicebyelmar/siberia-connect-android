package com.v2ray.ang.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Pins the wire-visible side of [DialerRequestPolicy].
 *
 * These are not refactoring guards: every assertion here corresponds to something an observer
 * on the path can see. The dialer exists so that forwarded traffic looks like an ordinary
 * okhttp-based Android app, and a header that contradicts that is cheaper to spot than any
 * TLS or HTTP/2 detail. If one of these fails, the traffic's story changed.
 */
class DialerRequestPolicyTest {

    private val targetUrl = "https://example.com/path"

    @Test
    fun userAgentIsLeftToOkhttp() {
        // okhttp fills in okhttp/<version> at call time, which always matches the library that
        // actually produces the connection. Setting one here would drift on the next bump.
        val request = DialerRequestPolicy.build("GET", targetUrl, emptyMap(), null)
        assertNull(request.header("User-Agent"))
    }

    @Test
    fun coreSuppliedUserAgentIsNotForwarded() {
        val chromeUa = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/126.0.6478.122 Mobile Safari/537.36"
        val request = DialerRequestPolicy.build(
            "GET",
            targetUrl,
            mapOf("User-Agent" to chromeUa),
            null,
        )
        assertNull(request.header("User-Agent"))
    }

    @Test
    fun browserOnlyHeadersAreDropped() {
        val request = DialerRequestPolicy.build(
            "GET",
            targetUrl,
            mapOf(
                "Referer" to "https://example.com/",
                "Origin" to "https://example.com",
                "Sec-CH-UA" to "\"Chromium\";v=\"126\"",
                "Sec-Fetch-Mode" to "cors",
                "Accept-Language" to "ru-RU,ru;q=0.9",
                "Accept" to "*/*",
                "Priority" to "u=1, i",
                "Pragma" to "no-cache",
                "Upgrade-Insecure-Requests" to "1",
                "DNT" to "1",
                "Cookie" to "sid=1",
            ),
            null,
        )
        listOf(
            "Referer",
            "Origin",
            "Sec-CH-UA",
            "Sec-Fetch-Mode",
            "Accept-Language",
            "Accept",
            "Priority",
            "Pragma",
            "Upgrade-Insecure-Requests",
            "DNT",
            "Cookie",
        ).forEach { name ->
            assertNull(request.header(name), "$name must not reach the wire")
        }
    }

    @Test
    fun framingHeadersAreLeftToOkhttp() {
        val request = DialerRequestPolicy.build(
            "POST",
            targetUrl,
            mapOf(
                // A task-supplied Host would retarget the request without changing the URL.
                "Host" to "spoofed.example.org",
                "Content-Length" to "999",
                "Transfer-Encoding" to "chunked",
                "Connection" to "close",
                "Keep-Alive" to "timeout=5",
                "TE" to "trailers",
                "Content-Encoding" to "gzip",
                "Proxy-Authorization" to "Basic eA==",
            ),
            "payload".toByteArray(),
        )
        listOf(
            "Host",
            "Content-Length",
            "Transfer-Encoding",
            "Connection",
            "Keep-Alive",
            "TE",
            "Content-Encoding",
            "Proxy-Authorization",
        ).forEach { name ->
            assertNull(request.header(name), "$name must be okhttp's to compute")
        }
    }

    @Test
    fun headerFamiliesAreDroppedByPrefix() {
        // These families gain members between Chromium releases. Matching by exact name would
        // silently start forwarding the newest one, so a family member that is not on any list
        // is the case that matters here.
        val request = DialerRequestPolicy.build(
            "GET",
            targetUrl,
            mapOf(
                "Sec-CH-UA-Full-Version-List" to "\"126.0.6478.122\"",
                "Sec-CH-UA-Platform" to "\"Android\"",
                "Sec-Fetch-Storage-Access" to "active",
                "Access-Control-Allow-Origin" to "*",
                "Sec-WebSocket-Protocol" to "chat",
            ),
            null,
        )
        listOf(
            "Sec-CH-UA-Full-Version-List",
            "Sec-CH-UA-Platform",
            "Sec-Fetch-Storage-Access",
            "Access-Control-Allow-Origin",
            "Sec-WebSocket-Protocol",
        ).forEach { name ->
            assertNull(request.header(name), "$name is a family member and must not reach the wire")
        }
    }

    @Test
    fun prefixesDoNotCatchUnrelatedHeaderNames() {
        // The families are matched from the start of the name, so an application header that
        // merely contains one of them must still pass through.
        val request = DialerRequestPolicy.build(
            "POST",
            targetUrl,
            mapOf("X-Sec-Fetch-Trace" to "1", "X-Access-Control-Id" to "2"),
            ByteArray(0),
        )
        assertEquals("1", request.header("X-Sec-Fetch-Trace"))
        assertEquals("2", request.header("X-Access-Control-Id"))
    }

    @Test
    fun acceptEncodingIsLeftToOkhttp() {
        // okhttp only decompresses a response when it added Accept-Encoding itself; forwarding
        // the core's value would hand it compressed bytes it expects plain.
        val request = DialerRequestPolicy.build(
            "GET",
            targetUrl,
            mapOf("Accept-Encoding" to "gzip, br"),
            null,
        )
        assertNull(request.header("Accept-Encoding"))
    }

    @Test
    fun blacklistMatchingIgnoresCaseAndSurroundingSpace() {
        val request = DialerRequestPolicy.build(
            "GET",
            targetUrl,
            mapOf(
                "USER-AGENT" to "x",
                "referer" to "https://example.com/",
                "  Accept-Language  " to "ru",
            ),
            null,
        )
        assertNull(request.header("User-Agent"))
        assertNull(request.header("Referer"))
        assertNull(request.header("Accept-Language"))
    }

    @Test
    fun cacheControlIsPlainNoCache() {
        // Keeps intermediaries from caching xhttp polling responses without emitting a rare
        // constant on every request.
        val request = DialerRequestPolicy.build("GET", targetUrl, emptyMap(), null)
        assertEquals("no-cache", request.header("Cache-Control"))
    }

    @Test
    fun taskCannotOverrideCacheControl() {
        val request = DialerRequestPolicy.build(
            "GET",
            targetUrl,
            mapOf("Cache-Control" to "max-age=600"),
            null,
        )
        assertEquals("no-cache", request.header("Cache-Control"))
    }

    @Test
    fun transportHeadersFromTheCorePassThrough() {
        // Anything the core needs that is not browser-shaped must survive, otherwise the
        // transport itself breaks.
        val request = DialerRequestPolicy.build(
            "POST",
            targetUrl,
            mapOf("X-Session-Id" to "abc123", "X-Padding" to "0000"),
            ByteArray(0),
        )
        assertEquals("abc123", request.header("X-Session-Id"))
        assertEquals("0000", request.header("X-Padding"))
    }

    @Test
    fun methodIsNormalizedToUppercase() {
        val request = DialerRequestPolicy.build("post", targetUrl, emptyMap(), "x".toByteArray())
        assertEquals("POST", request.method)
    }

    @Test
    fun getAndHeadAreBuiltWithoutABody() {
        // okhttp rejects a body on GET/HEAD at build time, so reaching this point proves the
        // policy passed none.
        listOf("GET", "HEAD").forEach { method ->
            val request = DialerRequestPolicy.build(method, targetUrl, emptyMap(), null)
            assertEquals(method, request.method)
        }
    }

    @Test
    fun aPayloadOnGetIsDiscardedRatherThanRejected() {
        // The core pairs the method and the payload; a stray body must not fail the request.
        val request = DialerRequestPolicy.build("GET", targetUrl, emptyMap(), "x".toByteArray())
        assertEquals("GET", request.method)
    }

    @Test
    fun postPayloadIsForwardedWholeAndUnencoded() {
        val payload = ByteArray(1024) { (it % 251).toByte() }
        val request = DialerRequestPolicy.build("POST", targetUrl, emptyMap(), payload)
        val body = requireNotNull(request.body) { "POST must carry a body" }
        assertEquals(payload.size.toLong(), body.contentLength())
        // No Content-Type is claimed: the core's bytes are opaque, and a declared type would be
        // one more thing to keep consistent with the persona.
        assertNull(body.contentType())
    }

    @Test
    fun postWithoutPayloadStillCarriesAnEmptyBody() {
        val request = DialerRequestPolicy.build("POST", targetUrl, emptyMap(), null)
        val body = requireNotNull(request.body) { "POST must carry a body" }
        assertEquals(0L, body.contentLength())
    }

    @Test
    fun blockedNamesAreReportedConsistentlyWithTheBuiltRequest() {
        assertTrue(DialerRequestPolicy.isBlocked("user-agent"))
        assertTrue(DialerRequestPolicy.isBlocked("Referer"))
        assertTrue(DialerRequestPolicy.isBlocked("CACHE-CONTROL"))
        assertTrue(DialerRequestPolicy.isBlocked("Sec-CH-UA-Model"))
        assertTrue(DialerRequestPolicy.isBlocked("sec-fetch-site"))
        assertFalse(DialerRequestPolicy.isBlocked("X-Session-Id"))
        assertFalse(DialerRequestPolicy.isBlocked("X-Sec-Fetch-Trace"))
    }
}
