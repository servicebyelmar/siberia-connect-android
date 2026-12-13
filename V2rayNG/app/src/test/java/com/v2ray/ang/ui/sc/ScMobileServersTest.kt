package com.v2ray.ang.ui.sc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScMobileServersTest {
    private val catalog = mapOf(
        "nl" to ScMobileServers.Node("nl.example", "Буран"),
        "kz" to ScMobileServers.Node("kz.example", "🇰🇿 Ирбис · Южный"),
        "kz2" to ScMobileServers.Node("backup.example", "🇰🇿 Ирбис · Резерв"),
        "denied" to ScMobileServers.Node("127.0.0.1", "служебная запись"),
        "refused" to ScMobileServers.Node("unused.example", "🔒 Ключ не принят")
    )

    private fun read(vararg ids: String) = ScMobileServers.read(ids.toList(), catalog::get)

    @Test fun keepsAllNodesInOrderIncludingAlternatives() {
        assertEquals(listOf("nl", "kz", "kz2"), read("nl", "kz", "kz2", "kz").ids)
    }

    @Test fun oneValidNodeIsNotADenial() {
        val one = read("kz")
        assertFalse(one.denied)
        assertEquals(listOf("kz"), one.ids)
    }

    @Test fun absenceOfDataIsNotADenial() {
        assertFalse(read().denied)
        assertFalse(read("missing").denied)
    }

    @Test fun recognizesHostAndLabelEvenWhenStorageHasDanglingIds() {
        for (id in listOf("denied", "refused")) {
            val result = read(id, "missing")
            assertTrue(result.denied)
            assertTrue(result.ids.isEmpty())
        }
    }

    @Test fun neverOffersPlaceholderAmongRealNodes() {
        val result = read("missing", "denied", "kz", "refused")
        assertFalse(result.denied)
        assertEquals(listOf("kz"), result.ids)
    }

    @Test fun onlyConfirmedAccessClearsAnExplicitRestriction() {
        for (blocked in listOf("expired", "blocked", "device_limit", "no_account", "relogin", "device_locked", "rebind_available")) {
            assertEquals(blocked, ScMobileServers.accessAfter("", blocked))
            for (temporary in listOf(null, "", "error", "unknown")) {
                assertEquals(blocked, ScMobileServers.accessAfter(blocked, temporary))
                assertEquals("", ScMobileServers.accessAfter("", temporary))
                assertEquals("active", ScMobileServers.accessAfter("active", temporary))
            }
            assertEquals("active", ScMobileServers.accessAfter(blocked, "active"))
        }
        assertEquals("relogin", ScMobileServers.accessAfter("expired", "relogin"))
    }

    @Test fun delayedAutoSelectionRequiresSameGenerationCurrentModeAndFreshMembership() {
        val result = read("nl", "kz")
        assertTrue(result.canAutoSelect("kz", true, 5, 5))
        assertFalse(result.canAutoSelect("kz", true, 5, 6))
        assertFalse(result.canAutoSelect("kz", false, 5, 5))
        assertFalse(result.canAutoSelect("expired-guid", true, 5, 5))
        assertFalse(read("denied").canAutoSelect("denied", true, 5, 5))
    }
}
