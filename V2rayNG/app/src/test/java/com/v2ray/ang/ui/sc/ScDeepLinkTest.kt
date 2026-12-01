package com.v2ray.ang.ui.sc

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.io.File

class ScDeepLinkTest {
    private val OK = "Abc123_-xyz"
    @Test fun validLinks_giveCode() {
        assertEquals(OK, ScDeepLink.parseCode("siberiaconnect://auth?token=$OK"))
        assertEquals(OK, ScDeepLink.parseCode("siberiaconnect://login?c=$OK"))
        assertEquals(OK, ScDeepLink.parseCode("SIBERIACONNECT://AUTH?token=$OK"))
        assertEquals(OK, ScDeepLink.parseCode("siberiaconnect://auth?x=1&token=$OK&y=2"))
        assertEquals("a".repeat(64), ScDeepLink.parseCode("siberiaconnect://auth?token=" + "a".repeat(64)))
    }
    @Test fun tokenParameterWinsOverC() { assertEquals("TOKEN12345", ScDeepLink.parseCode("siberiaconnect://auth?c=CCCCCCCCCC&token=TOKEN12345")) }
    @Test fun hostileOrMalformedLinks_areRejected() {
        val bad = listOf(
            null, "", " ", "https://sibirapp.duckdns.org/?token=$OK", "siberiaconnect://evil?token=$OK", "siberiaconnect://auth", "siberiaconnect://auth?", "siberiaconnect://auth?token=",
            "siberiaconnect://auth?token=short", "siberiaconnect://auth?token=" + "a".repeat(65), "siberiaconnect://auth?token=ab cdefgh1", "siberiaconnect://auth?token=ab%20cdefgh1",
            "siberiaconnect://auth?token=abc'def12345", "siberiaconnect://auth?token=abc\"def12345", "siberiaconnect://auth?token=<script>12345", "siberiaconnect://auth?token=../../etc/pass",
            "siberiaconnect://auth?token=abc\ndef12345", "siberiaconnect://user@auth?token=$OK", "siberiaconnect://auth.evil.com?token=$OK", "siberiaconnect:auth?token=$OK",
            "siberiaconnect://auth#token=$OK", "javascript:alert(1)", "x".repeat(600), "siberiaconnect://auth?token=" + "%41".repeat(20), "siberiaconnect://auth?token=$OK\u0000"
        )
        for (b in bad) assertNull(ScDeepLink.parseCode(b), "должна быть отклонена: ${b?.take(60)}")
    }
    @Test fun loginAlwaysAsksConfirmation_noSilentLogin() {
        val u = ScDeepLink.homeUrl("https://sibirapp.duckdns.org/app/?native=1", OK)
        assertEquals("https://sibirapp.duckdns.org/app/?native=1&dl=$OK", u); assertFalse(u.contains("dla="))
    }
    @Test fun activity_usesDeepLinkPolicy_andNeverDla() {
        fun f(vararg c: String) = c.map { File(it) }.first { it.exists() }.readText()
        val a = f("src/main/java/com/v2ray/ang/ui/sc/ScActivity.kt", "app/src/main/java/com/v2ray/ang/ui/sc/ScActivity.kt")
        assertFalse(Regex("&dla=").containsMatchIn(a), "ScActivity больше не должна формировать &dla=")
        assertEquals(true, a.contains("ScDeepLink.parseCode(") && a.contains("ScDeepLink.homeUrl("))
    }
}
