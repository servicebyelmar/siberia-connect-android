package com.v2ray.ang.handler

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** SC-84177: core start failed with "failed to listen on 10808" — the start must move to a free port instead. */
class SocksPortChoiceTest {

    @Test
    fun configuredPortFree_keepsConfiguredPort_withoutAskingForCandidate() {
        var asked = 0
        val port = SettingsManager.chooseSocksPort(10808, isFree = { true }, nextCandidate = { asked++; 40000 })
        assertEquals(10808, port)
        assertEquals(0, asked)
    }

    @Test
    fun configuredPortTaken_usesFreeCandidate() {
        val port = SettingsManager.chooseSocksPort(10808, isFree = { it != 10808 }, nextCandidate = { 40000 })
        assertEquals(40000, port)
    }

    @Test
    fun skipsCandidatesThatAreTakenEqualToConfiguredOrOutOfRange() {
        val candidates = ArrayDeque(listOf(10808, 41000, 65535, 0, 42000))
        val port = SettingsManager.chooseSocksPort(
            10808,
            isFree = { it != 10808 && it != 41000 },
            nextCandidate = { candidates.removeFirst() },
        )
        assertEquals(42000, port)
    }

    @Test
    fun candidateLookupThrows_triesAgain() {
        var calls = 0
        val port = SettingsManager.chooseSocksPort(
            10808,
            isFree = { it != 10808 },
            nextCandidate = { if (calls++ == 0) throw java.io.IOException("no port") else 43000 },
        )
        assertEquals(43000, port)
    }

    @Test
    fun noFreeCandidate_fallsBackToConfiguredPort() {
        var calls = 0
        val port = SettingsManager.chooseSocksPort(10808, isFree = { false }, nextCandidate = { calls++; 44000 }, attempts = 3)
        assertEquals(10808, port)
        assertEquals(3, calls)
    }
}
