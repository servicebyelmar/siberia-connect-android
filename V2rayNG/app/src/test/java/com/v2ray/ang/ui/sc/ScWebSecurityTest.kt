package com.v2ray.ang.ui.sc

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * WebView-мост и источники содержимого: враждебные адреса против политики + охранные проверки исходников и конфигурации.
 * Выполняется на JVM. НЕ заменяет проверку поведения настоящего WebView (редиректы, iframe) на эмуляторе/устройстве.
 */
class ScWebSecurityTest {
    private val OURS = listOf("sibirapp.duckdns.org", "sibir-cloud-api.ru:9443")
    private fun trusted(u: String?) = ScWebPolicy.isTrustedPage(u, OURS)

    // ── источники, которым мост доверяет ──
    @Test fun ourPages_areTrusted() {
        assertTrue(trusted("https://sibirapp.duckdns.org/app/?native=1"))
        assertTrue(trusted("https://sibirapp.duckdns.org/"))
        assertTrue(trusted("https://sibir-cloud-api.ru:9443/app/?native=1&dla=abc"))
        assertTrue(trusted("https://sibirapp.duckdns.org/app/#/key"))
    }

    @Test fun hostileAddresses_areNotTrusted() {
        val bad = listOf(
            "http://sibirapp.duckdns.org/app/",                           // без TLS
            "https://sibirapp.duckdns.org.evil.com/",                     // наш хост как префикс чужого
            "https://evil.com/sibirapp.duckdns.org/",                     // наш хост в пути
            "https://evil.com/?u=https://sibirapp.duckdns.org/",          // в параметре
            "https://sibirapp.duckdns.org@evil.com/",                     // userinfo-трюк
            "https://user:pw@sibirapp.duckdns.org/",                      // userinfo у нашего хоста — тоже не доверяем
            "https://evil.com\\@sibirapp.duckdns.org/",                   // обратная косая
            "https://evil.com#@sibirapp.duckdns.org/",
            "https://SIBIRAPP.duckdns.org/",                              // регистр: точное совпадение
            "https://sibirapp.duckdns.org./",                             // точка в конце
            "https://sibirapp.duckdns.org:8443/",                         // чужой порт
            "https://sibir-cloud-api.ru/",                                // нужен порт 9443
            "https://sibir-cloud-api.ru:9444/",
            "https://sibirapp.duckdns.org:443/",                          // явный порт ≠ записанная authority — отказ (строго)
            "https://sibirаpp.duckdns.org/",                              // кириллическая «а»
            "https://xn--sibirpp-9ya.duckdns.org/",
            "javascript:alert(1)", "data:text/html,<script>1</script>", "file:///data/data/x", "content://x/y", "blob:https://sibirapp.duckdns.org/uuid",
            "about:blank", "intent://x#Intent;end", "//sibirapp.duckdns.org/", "/app/", "sibirapp.duckdns.org", "",
            "https://sibirapp.duckdns.org\n@evil.com/", "https://sibirapp.duckdns.org\u0000.evil.com/", "https:///sibirapp.duckdns.org/",
            "ftp://sibirapp.duckdns.org/", "wss://sibirapp.duckdns.org/", "https://sibirapp.duckdns.org%2f@evil.com/",
            "https://" + "a".repeat(5000)
        )
        for (u in bad) assertFalse(trusted(u), "не должен быть доверенным: ${u.take(80)}")
        assertFalse(trusted(null)); assertFalse(trusted("   "))
    }

    // ── навигация и внешние ссылки ──
    @Test fun navigation_onlyTrusted_everythingElseGoesOut() {
        assertTrue(ScWebPolicy.isTrustedNavigation("https://sibirapp.duckdns.org/app/", OURS))
        assertFalse(ScWebPolicy.isTrustedNavigation("http://sibirapp.duckdns.org/app/", OURS))
        assertFalse(ScWebPolicy.isTrustedNavigation("https://t.me/bot", OURS))
    }
    @Test fun ownAssetHost_isOnlyHttpsServiceHost() {
        assertTrue(ScWebPolicy.isOwnAssetUrl("https://sc-assets.local/a.mp4"))
        assertFalse(ScWebPolicy.isOwnAssetUrl("http://sc-assets.local/a.mp4")); assertFalse(ScWebPolicy.isOwnAssetUrl("https://sc-assets.local.evil.com/a"))
        assertFalse(trusted("https://sc-assets.local/"))          // служебный хост НЕ получает мост
    }
    @Test fun externalOpen_blocksDangerousSchemes() {
        for (ok in listOf("https://t.me/x", "http://example.com", "tg://resolve?domain=x", "mailto:a@b.c", "market://details?id=x")) assertTrue(ScWebPolicy.isExternalAllowed(ok), ok)
        for (bad in listOf("file:///x", "content://x", "intent://x#Intent;end", "javascript:1", "data:text/html,1", "android-app://x", "sms:1", "tel:1", "", "x")) assertFalse(ScWebPolicy.isExternalAllowed(bad), bad)
    }

    // ── чужой iframe ──
    @Test fun foreignSubframeDocuments_areBlocked_ownAndResourcesAreNot() {
        fun blocked(url: String, main: Boolean, accept: String?, dest: String?) = ScWebPolicy.shouldBlockFrameRequest(url, main, accept, dest, OURS)
        val html = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
        assertTrue(blocked("https://evil.com/f.html", false, html, null))
        assertTrue(blocked("https://evil.com/f.html", false, null, "iframe"))
        assertTrue(blocked("http://sibirapp.duckdns.org/", false, html, null))                // наш хост по http — тоже нельзя
        assertFalse(blocked("https://sibirapp.duckdns.org/frame", false, html, "iframe"))      // свой фрейм
        assertFalse(blocked("https://sc-assets.local/x", false, html, "iframe"))
        assertFalse(blocked("https://evil.com/f.html", true, html, "document"))               // главная навигация решается в shouldOverrideUrlLoading
        assertFalse(blocked("https://sibir-cloud-api.site/api", false, "*/*", "empty"))        // обычный XHR/картинка — не трогаем
        assertFalse(blocked("https://evil.com/i.png", false, "image/avif,image/webp,*/*", "image"))
    }

    // ── охранные проверки исходников и конфигурации ──
    private fun file(vararg c: String): File = c.map { File(it) }.first { it.exists() }
    private fun main(rel: String) = file("src/main/$rel", "app/src/main/$rel").readText()
    private fun act() = main("java/com/v2ray/ang/ui/sc/ScActivity.kt")

    @Test fun everyBridgeMethod_checksTrustedPage_beforeDoingAnything() {
        val lines = act().substringAfter("inner class Bridge").lines(); var n = 0
        for ((i, l) in lines.withIndex()) if (l.trim() == "@JavascriptInterface") {
            n++; val window = lines.subList(i + 1, minOf(lines.size, i + 4)).joinToString("\n")
            assertTrue(window.contains("bridgeOk()"), "метод моста без проверки доверия: ${lines[i + 1].trim()}")
        }
        assertTrue(n >= 40, "найдено методов моста: $n")
    }
    @Test fun bridgeTrustState_isDerivedFromActualNavigation_notAssumed() {
        val a = act()
        assertTrue(Regex("private fun bridgeOk\\(\\): Boolean \\{[^}]*return pageTrusted\\s*\\}", RegexOption.DOT_MATCHES_ALL).containsMatchIn(a), "bridgeOk обязан возвращать pageTrusted")
        assertTrue(Regex("@Volatile private var pageTrusted = false").containsMatchIn(a), "по умолчанию страница НЕ доверена")
        for (fn in listOf("override fun onPageStarted", "override fun doUpdateVisitedHistory")) {
            val body = a.substringAfter(fn).substringBefore("override fun ", a.length.toString().let { "}\n\n" }).take(400)
            assertTrue(body.contains("pageTrusted = ScWebPolicy.isTrustedPage("), "$fn должен выставлять доверие по фактическому адресу")
        }
        assertTrue(a.substringAfter("override fun onReceivedSslError").take(200).contains("pageTrusted = false"))
    }
    @Test fun webViewClient_usesPolicy_neverProceedsOnSslError_andTracksActualUrl() {
        val a = act()
        assertTrue(a.contains("ScWebPolicy.isTrustedNavigation("), "навигация должна идти через политику")
        assertFalse(a.contains("handler.proceed()") || a.contains(".proceed()"), "ошибки TLS пропускать нельзя")
        assertTrue(a.contains("override fun onReceivedSslError") && a.contains("handler.cancel()"))
        assertTrue(a.contains("override fun onPageStarted") && a.contains("override fun doUpdateVisitedHistory"), "доверие обновляется по ФАКТИЧЕСКОМУ адресу навигации")
        assertTrue(a.contains("ScWebPolicy.shouldBlockFrameRequest("))
        assertFalse(Regex("uri\\.scheme\\s*==\\s*\"http\"").containsMatchIn(a), "http больше не доверяется в WebView")
        assertTrue(a.contains("allowFileAccess = false") && a.contains("MIXED_CONTENT_NEVER_ALLOW"))
        assertTrue(a.contains("if (!ScWebPolicy.isExternalAllowed(url))"))
    }
    @Test fun testHooks_areOffInReleaseBuilds() {
        assertTrue(act().contains("!BuildConfig.E2E_HOOKS"), "e2e_autoconnect должен быть за E2E_HOOKS")
        val nr = main("java/com/v2ray/ang/handler/ScNetRules.kt")
        assertTrue(nr.contains("BuildConfig.DEBUG || BuildConfig.E2E_HOOKS") && nr.contains("if (hooksOn) testLocal") && nr.contains("if (hooksOn) testBases"))
        val g = file("build.gradle.kts", "app/build.gradle.kts").readText()
        assertTrue(Regex("\"E2E_HOOKS\",[^\\n]*\"false\"").containsMatchIn(g), "по умолчанию E2E_HOOKS=false")
    }
    @Test fun networkConfig_ourHostsAreTlsOnly_andPinsAreUntouched() {
        val x = main("res/xml/network_security_config.xml")
        for (h in listOf("sibirapp.duckdns.org", "snezhnet.duckdns.org", "sibir-cloud-api.ru", "sibir-cloud-api.site")) {
            val cfg = Regex("<domain-config[^>]*>(?:(?!</domain-config>).)*>$h<(?:(?!</domain-config>).)*</domain-config>", RegexOption.DOT_MATCHES_ALL).find(x)
            assertTrue(cfg != null, "нет domain-config для $h"); assertTrue(cfg!!.value.contains("cleartextTrafficPermitted=\"false\""), "$h: cleartext должен быть запрещён")
        }
        // закрепление в этой версии НЕ менялось (по решению владельца — только после проверки на устройствах): ровно два прежних pin
        assertEquals(setOf("C5+lpZ7tcVwmwQIMcRtPbsQtWLABXhQzejna0wHFr8M=", "diGVwiVYbubAI3RW4hB9xU8e/CH2GnkuvVFZE8zmgzI="), Regex("<pin digest=\"SHA-256\">([^<]+)</pin>").findAll(x).map { it.groupValues[1] }.toSet())
    }
    @Test fun backup_secretsAreExcluded() {
        val m = main("AndroidManifest.xml")
        assertTrue(m.contains("android:dataExtractionRules=\"@xml/sc_data_extraction_rules\"") && m.contains("android:fullBackupContent=\"@xml/sc_backup_rules\""))
        for (f in listOf("res/xml/sc_backup_rules.xml", "res/xml/sc_data_extraction_rules.xml")) { val t = main(f); assertTrue(t.contains("sc_secure.xml") && t.contains("sc_cmd_auth.lock") && t.contains("path=\"app_webview\"") && t.contains("mmkv/SUB") && t.contains("mmkv/SERVER_RAW"), f) }   // полные проверки — ScBackupRulesTest
    }

    // ── мутация w4: отдельная проверка userinfo в ScWebPolicy.parse эквивалентна поведению без неё ──
    @Test fun userinfoIsPartOfRawAuthority_soExplicitUserinfoCheckIsRedundant() {
        val a = java.net.URI("https://sibirapp.duckdns.org@evil.com/"); val b = java.net.URI("https://user:pw@sibirapp.duckdns.org/")
        assertEquals("sibirapp.duckdns.org@evil.com", a.rawAuthority); assertEquals("evil.com", a.host)      // «наш» хост виден только как userinfo
        assertEquals("user:pw@sibirapp.duckdns.org", b.rawAuthority)                                           // userinfo входит в authority даже у нашего хоста
        assertFalse(a.rawAuthority in OURS); assertFalse(b.rawAuthority in OURS)
    }

    /** Реализация БЕЗ отдельной проверки userinfo (то, что получается при мутации w4). */
    private fun trustedWithoutUserinfoCheck(url: String?): Boolean {
        if (url.isNullOrBlank() || url.length > 4096) return false
        val u = try { java.net.URI(url) } catch (e: Exception) { return false }
        val scheme = u.scheme?.lowercase() ?: return false; val auth = u.rawAuthority ?: return false
        return scheme == "https" && auth in OURS
    }

    @Test fun mutantW4_isEquivalent_differentialOver20000GeneratedAddresses() {
        val rnd = java.util.Random(20261201L)
        val schemes = listOf("https", "http", "HTTPS", "ftp", "")
        val users = listOf("", "u@", "u:p@", "sibirapp.duckdns.org@", "%40", "a%40b@", ":@", "@", "sibirapp.duckdns.org:443@", "x\\@")
        val hosts = listOf("sibirapp.duckdns.org", "sibir-cloud-api.ru", "evil.com", "sibirapp.duckdns.org.evil.com", "SIBIRAPP.duckdns.org", "sibirapp.duckdns.org.", "[::1]", "127.0.0.1", "", "sibirаpp.duckdns.org")
        val ports = listOf("", ":443", ":9443", ":8443", ":", ":0", ":99999", ":abc")
        val paths = listOf("", "/", "/app/?native=1", "/a b", "/%2f", "?x=https://sibirapp.duckdns.org/", "#@evil.com", "/\\u0000")
        var trustedCount = 0; var differ = 0
        repeat(20000) {
            fun <T> pick(l: List<T>, bias: Boolean) = if (bias && rnd.nextInt(2) == 0) l[0] else l[rnd.nextInt(l.size)]     // первый элемент — «нормальный»; даём ему вес 50 %
            val url = pick(schemes, true) + (if (rnd.nextInt(12) == 0) ":" else "://") + pick(users, true) + pick(hosts, true) + pick(ports, true) + pick(paths, false)
            val real = trusted(url); val mutant = trustedWithoutUserinfoCheck(url)
            if (real) trustedCount++
            if (real != mutant) differ++
        }
        assertEquals(0, differ, "реализации различаются на $differ адресах")
        assertTrue(trustedCount > 100, "корпус должен содержать доверенные адреса, иначе сравнение пусто: $trustedCount")
    }
}
