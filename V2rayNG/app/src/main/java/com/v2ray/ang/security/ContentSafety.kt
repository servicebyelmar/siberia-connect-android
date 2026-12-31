package com.v2ray.ang.security

import android.net.Uri
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

object ContentSafety {
    fun textOrNull(bytes: ByteArray, maxBytes: Int = 2 * 1024 * 1024): String? {
        if (bytes.size > maxBytes || bytes.size >= 16 && bytes.copyOfRange(0, 16).contentEquals("SQLite format 3\u0000".toByteArray())) return null
        return try {
            val decoder = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(bytes)).toString().takeIf { text -> text.none { it == '\u0000' } }
        } catch (_: Exception) { null }
    }
    fun isForbiddenLocalUri(uri: Uri?): Boolean {
        if (uri?.scheme?.lowercase() != "file") return false
        val path = uri.path.orEmpty()
        return path.startsWith("/data/") || path.startsWith("/proc/") || path.startsWith("/system/")
    }
}
