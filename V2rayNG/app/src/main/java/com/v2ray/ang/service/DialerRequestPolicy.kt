package com.v2ray.ang.service

import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Header and body policy for the HTTP tasks that [DialerNativeService] forwards on behalf of the
 * xray core: the `GET` streaming path and the unary path.
 *
 * The point of routing xray's HTTP traffic through okhttp is that the TLS and HTTP/2
 * characteristics on the wire become okhttp's (the platform stack) instead of golang/utls.
 * That only pays off if the headers tell the same story. A request whose TLS handshake and
 * HTTP/2 frames are okhttp's but whose headers are a browser's is *more* distinctive than
 * either one alone, because the mismatch itself is the signal.
 *
 * So the persona here is "an ordinary Android app built on okhttp", and every rule below
 * follows from that single decision:
 *
 *  - Browser-only headers are dropped ([isBlocked]). xray sends a browser-shaped set because
 *    upstream's browser dialer really does run inside a browser; here it would contradict the
 *    transport. Groups that grow with every Chromium release are matched by prefix, so the next
 *    `Sec-CH-UA-*` or `Sec-Fetch-*` member does not slip through a name-by-name list.
 *  - `User-Agent` is deliberately **not** set. okhttp fills in `okhttp/<version>` itself, which
 *    is both unremarkable (it is what most okhttp apps send) and always consistent with the
 *    library actually producing the connection. Hardcoding a version string here would drift
 *    on the next okhttp bump and reintroduce exactly the mismatch this policy exists to avoid.
 *  - `Accept-Encoding` is left to okhttp for the same reason, and also because okhttp only
 *    decompresses a response when *it* added the header. A forwarded `Accept-Encoding` would
 *    hand the core gzip bytes it expects plain.
 *  - `Referer` is parsed into `BrowserDialerTask.Extra` for contract compatibility and
 *    deliberately not forwarded: it is a browser header, and an okhttp User-Agent sending one
 *    is the kind of small contradiction that is cheap to detect.
 *  - `Cache-Control` is plain `no-cache`. The intent is to keep intermediaries from caching
 *    xhttp polling responses, which `no-cache` already achieves; the longer
 *    `no-cache, no-store, must-revalidate` triple is a rarer value and therefore a more
 *    distinctive constant to emit on every single request.
 *
 * Out of scope: the WebSocket handshake in `DialerNativeService.handleWsTask` builds its own
 * request, because okhttp owns the `Sec-WebSocket-*` headers that make the upgrade valid. It
 * forwards no task headers, so there is nothing for this policy to filter there.
 *
 * Changing any of this changes what the traffic looks like, so the rules are pinned by
 * `DialerRequestPolicyTest` rather than left to be rediscovered from the diff.
 */
internal object DialerRequestPolicy {

    /** Methods for which okhttp must not be handed a body. */
    private val METHODS_WITHOUT_BODY = setOf("GET", "HEAD")

    /** Value emitted for every forwarded request; see the class comment. */
    const val CACHE_CONTROL = "no-cache"

    /**
     * Headers from the core's task that are never forwarded, lowercased for O(1) lookup.
     *
     * Two groups: hop-by-hop and framing headers that okhttp owns and must compute itself, and
     * browser-only headers that would contradict the okhttp persona.
     */
    private val BLOCKED_EXACT = hashSetOf(
        // Framing and hop-by-hop: okhttp sets these from the actual request.
        "host",
        "content-length",
        "transfer-encoding",
        "content-encoding",
        "accept-encoding",
        "connection",
        "keep-alive",
        "te",
        "trailer",
        "upgrade",
        "proxy-authenticate",
        "proxy-authorization",
        // Identity and browser fingerprint surface.
        "user-agent",
        "set-cookie",
        "cookie",
        "origin",
        "referer",
        "timing-allow-origin",
        "dnt",
        "accept",
        "accept-language",
        "cache-control",
        "upgrade-insecure-requests",
        "priority",
        "pragma",
        "sec-gpc",
    )

    /**
     * Header families dropped by prefix.
     *
     * These are exactly the families that gain members between Chromium releases, or that only
     * ever appear as a response: an exact-name list would silently stop covering them.
     */
    private val BLOCKED_PREFIXES = arrayOf(
        // Client hints: Sec-CH-UA, Sec-CH-UA-Mobile, ...-Full-Version-List, -Arch, -Model.
        "sec-ch-ua",
        // Request context: Sec-Fetch-Site, -Mode, -User, -Dest, -Storage-Access.
        "sec-fetch-",
        // CORS headers, included as a request header they have no meaning.
        "access-control-",
        // Upgrade headers okhttp derives from the actual WebSocket request.
        "sec-websocket-",
    )

    /** True when [name] must not be forwarded to the upstream request. */
    fun isBlocked(name: String): Boolean {
        val normalized = name.trim().lowercase()
        return normalized in BLOCKED_EXACT || BLOCKED_PREFIXES.any { normalized.startsWith(it) }
    }

    /**
     * Builds the upstream request for one dialer task.
     *
     * @param method HTTP method as the core supplied it.
     * @param url absolute target URL from the task.
     * @param headers the task's headers; blocked entries are dropped.
     * @param payload request body, or null when the task carries none.
     */
    fun build(
        method: String,
        url: String,
        headers: Map<String, String>,
        payload: ByteArray?,
    ): Request {
        val builder = Request.Builder().url(url)
        builder.header("Cache-Control", CACHE_CONTROL)
        headers.forEach { (key, value) ->
            if (!isBlocked(key)) builder.header(key, value)
        }

        val normalizedMethod = method.uppercase()
        val body = if (normalizedMethod in METHODS_WITHOUT_BODY) {
            null
        } else {
            // okhttp requires a body for these methods, so an absent payload becomes an empty one.
            (payload?.takeIf { it.isNotEmpty() } ?: ByteArray(0)).toRequestBody(null)
        }
        builder.method(normalizedMethod, body)
        return builder.build()
    }
}
