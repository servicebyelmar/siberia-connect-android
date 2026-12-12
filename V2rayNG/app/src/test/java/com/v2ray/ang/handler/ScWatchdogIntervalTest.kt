package com.v2ray.ang.handler

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ScWatchdogIntervalTest {

    @Test
    fun `wifi without power save keeps the minute tick and five minute bulk check`() {
        assertEquals(60_000L, ScWatchdog.tickEvery(cheapNet = true, powerSave = false))
        assertEquals(300_000L, ScWatchdog.bulkEvery(cheapNet = true, powerSave = false))
    }

    @Test
    fun `mobile network ticks less often than wifi`() {
        assertEquals(180_000L, ScWatchdog.tickEvery(cheapNet = false, powerSave = false))
        assertEquals(900_000L, ScWatchdog.bulkEvery(cheapNet = false, powerSave = false))
    }

    @Test
    fun `power save stretches both checks on every network`() {
        assertEquals(120_000L, ScWatchdog.tickEvery(cheapNet = true, powerSave = true))
        assertEquals(300_000L, ScWatchdog.tickEvery(cheapNet = false, powerSave = true))
        assertEquals(1_800_000L, ScWatchdog.bulkEvery(cheapNet = true, powerSave = true))
        assertEquals(1_800_000L, ScWatchdog.bulkEvery(cheapNet = false, powerSave = true))
    }

    @Test
    fun `bulk check never runs more often than the tick itself`() {
        for (cheapNet in listOf(true, false)) {
            for (powerSave in listOf(true, false)) {
                assertTrue(
                    ScWatchdog.bulkEvery(cheapNet, powerSave) >= ScWatchdog.tickEvery(cheapNet, powerSave),
                    "bulk cheaper than tick for cheapNet=$cheapNet powerSave=$powerSave",
                )
            }
        }
    }
}
