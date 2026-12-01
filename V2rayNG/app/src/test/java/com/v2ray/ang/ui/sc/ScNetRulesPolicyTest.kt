package com.v2ray.ang.ui.sc

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ScNetRulesPolicyTest {

    private fun rules(d: Int, n: Int, overlap: Boolean = false): ScNetRulesPolicy.Rules {
        val direct = (1..d).map { "ru.app$it" }.toSet()
        val need = (1..n).map { "com.vpn$it" }.toSet() + if (overlap) setOf("ru.app1") else emptySet()
        return ScNetRulesPolicy.Rules(listOf("vk.com"), direct, need)
    }

    @Test
    fun featureNeedsLocalFlagAndNotKilledByServer() {
        assertTrue(ScNetRulesPolicy.on(true, null))      // сервер не ответил — работаем, как включено в сборке
        assertTrue(ScNetRulesPolicy.on(true, true))
        assertFalse(ScNetRulesPolicy.on(true, false))    // аварийный рубильник
        assertFalse(ScNetRulesPolicy.on(false, true))    // в обычной сборке функция выключена всегда
        assertFalse(ScNetRulesPolicy.on(false, null))
    }

    @Test
    fun cleaningDropsGarbage() {
        assertEquals(listOf("vk.com", "ok.ru"), ScNetRulesPolicy.cleanDomains(listOf(" VK.com ", ".ok.ru", "bad domain", "a;b.ru", "vk.com", "")))
        assertEquals(setOf("ru.sber.app"), ScNetRulesPolicy.cleanPackages(listOf("ru.sber.app", "no-dots", "bad pkg.x", "1abc.def", "ru.sber.app")))
        assertTrue(ScNetRulesPolicy.cleanDomains(listOf("x".repeat(200) + ".ru")).isEmpty())
    }

    @Test
    fun acceptsOnlyReasonableRules() {
        assertTrue(ScNetRulesPolicy.accept(rules(86, 61), 86, 61))
        assertTrue(ScNetRulesPolicy.accept(rules(100, 70), 86, 61))
        assertTrue(ScNetRulesPolicy.accept(rules(40, 30), 86, 61))        // допустимо сократить, но не более чем до 40%
        assertFalse(ScNetRulesPolicy.accept(rules(10, 61), 86, 61))       // случайно стёрли почти весь список
        assertFalse(ScNetRulesPolicy.accept(rules(86, 5), 86, 61))
        assertFalse(ScNetRulesPolicy.accept(rules(0, 61), 86, 61))
        assertFalse(ScNetRulesPolicy.accept(rules(86, 0), 86, 61))
        assertFalse(ScNetRulesPolicy.accept(rules(86, 61, overlap = true), 86, 61))   // приложение сразу в двух списках
    }

    @Test
    fun fallsBackToBuiltinLists() {
        val builtin = setOf("a.b")
        assertEquals(builtin, ScNetRulesPolicy.effective(builtin, null))
        assertEquals(setOf("c.d"), ScNetRulesPolicy.effective(builtin, setOf("c.d")))
    }

    @Test
    fun domainRuleIsAppendedToJsonArray() {
        val base = "[\n {\"remarks\":\"A\",\"outboundTag\":\"direct\",\"ip\":[\"geoip:ru\"]}\n]"
        assertEquals(base, ScNetRulesPolicy.withDomainRule(base, emptyList()))
        val out = ScNetRulesPolicy.withDomainRule(base, listOf("vk.com", "ok.ru"))
        assertTrue(out.startsWith("[") && out.trimEnd().endsWith("]"))
        assertTrue(out.contains("\"domain:vk.com\",\"domain:ok.ru\""))
        assertTrue(out.contains("},\n{\"remarks\":\"Remote RU domains\""))
        // странный вход не ломаем
        assertEquals("not json", ScNetRulesPolicy.withDomainRule("not json", listOf("vk.com")))
        assertEquals("[]", ScNetRulesPolicy.withDomainRule("[]", listOf("vk.com")))
    }

    @Test
    fun domainMarkChangesWithContent() {
        assertEquals("", ScNetRulesPolicy.domainsMark(emptyList()))
        assertEquals(ScNetRulesPolicy.domainsMark(listOf("a.ru", "b.ru")), ScNetRulesPolicy.domainsMark(listOf("b.ru", "a.ru")))
        assertFalse(ScNetRulesPolicy.domainsMark(listOf("a.ru")) == ScNetRulesPolicy.domainsMark(listOf("a.ru", "b.ru")))
    }

    @Test
    fun adviceNeverChangesOrderWithoutAdvice() {
        val a = ScNetRulesPolicy.Advice(best = setOf("n1:443"), avoid = setOf("n2:8443"))
        assertEquals(0, ScNetRulesPolicy.adviceRank("n1:443", a))
        assertEquals(2, ScNetRulesPolicy.adviceRank("n2:8443", a))
        assertEquals(1, ScNetRulesPolicy.adviceRank("n3:443", a))
        assertEquals(1, ScNetRulesPolicy.adviceRank("n1:443", null))      // нет совета — все равны
        assertEquals(1, ScNetRulesPolicy.adviceRank(null, a))
    }

    @Test
    fun wifiWinsOverCellularWhenBothAreUp() {
        assertTrue(ScNetRulesPolicy.isMobile(hasCellular = true, hasWifiOrEthernet = false))
        assertFalse(ScNetRulesPolicy.isMobile(hasCellular = true, hasWifiOrEthernet = true))     // телефон на Wi-Fi с включённой мобильной передачей
        assertFalse(ScNetRulesPolicy.isMobile(hasCellular = false, hasWifiOrEthernet = true))
        assertFalse(ScNetRulesPolicy.isMobile(hasCellular = false, hasWifiOrEthernet = false))
    }

    @Test
    fun hostPortIsNormalized() {
        assertEquals("a.example:443", ScNetRulesPolicy.hostPort(" A.Example ", "443"))
        assertNull(ScNetRulesPolicy.hostPort("", "443"))
        assertNull(ScNetRulesPolicy.hostPort("a", "x"))
        assertNull(ScNetRulesPolicy.hostPort("a", "70000"))
        assertNull(ScNetRulesPolicy.hostPort(null, null))
    }

    @Test
    fun unfinishedMeasurementsAreNotReported() {
        val probes = ScNetRulesPolicy.buildProbes(listOf(
            Triple("A.example", "443", 250L),
            Triple("a.example", "8443", -1L),     // ответа нет — сбой
            Triple("a.example", "2443", null),    // не успели измерить — молчим
            Triple(null, "1", 5L),
            Triple("b.example", "bad", 5L),
        ))
        assertEquals(2, probes.size)
        assertEquals(ScNetRulesPolicy.Probe("a.example", 443, true, 250L), probes[0])
        assertEquals(ScNetRulesPolicy.Probe("a.example", 8443, false, 0L), probes[1])
        assertEquals(8, ScNetRulesPolicy.buildProbes((1..20).map { Triple("h$it.x", "443", 100L) }).size)
        assertEquals(30_000L, ScNetRulesPolicy.buildProbes(listOf(Triple("h.x", "1", 99_999L)))[0].ms)
    }

    @Test
    fun sendingIsThrottled() {
        val t = 1_000_000L
        assertTrue(ScNetRulesPolicy.shouldSend(0, t))
        assertFalse(ScNetRulesPolicy.shouldSend(t - 60_000, t))
        assertTrue(ScNetRulesPolicy.shouldSend(t - 11 * 60_000, t))
        assertTrue(ScNetRulesPolicy.shouldSend(t + 5000, t))          // часы ушли назад — не блокируемся навсегда
        assertTrue(ScNetRulesPolicy.fresh(t - 1000, t))
        assertFalse(ScNetRulesPolicy.fresh(t - 16 * 60_000, t))
        assertFalse(ScNetRulesPolicy.fresh(0, t))
    }
}
