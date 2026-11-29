package com.v2ray.ang.handler

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Ключ сети для памяти «Автовыбора»: разные сети — разные ключи, неопознанная сеть — без ключа (общей записи нет). */
class ScNodeMemoryTest {

    @Test
    fun sameWifi_sameKey_differentWifi_differentKey() {
        val a = ScNodeMemory.keyOf("wifi", "192.168.1.1", "192.168.1.0/24", null)
        assertEquals(a, ScNodeMemory.keyOf("wifi", "192.168.1.1", "192.168.1.0/24", null))
        assertNotEquals(a, ScNodeMemory.keyOf("wifi", "192.168.0.1", "192.168.0.0/24", null))
        assertNotEquals(a, ScNodeMemory.keyOf("wifi", "192.168.1.1", "192.168.1.0/24".replace("24", "16"), null))
    }

    @Test
    fun transportIsPartOfKey() {
        assertNotEquals(
            ScNodeMemory.keyOf("wifi", "10.0.0.1", "10.0.0.0/24", null),
            ScNodeMemory.keyOf("eth", "10.0.0.1", "10.0.0.0/24", null),
        )
    }

    @Test
    fun cellularIsKeyedByOperator() {
        val a = ScNodeMemory.keyOf("cell", null, null, "25001")
        assertNotNull(a)
        assertNotEquals(a, ScNodeMemory.keyOf("cell", null, null, "25099"))
    }

    @Test
    fun unknownNetworkHasNoKey() {
        assertNull(ScNodeMemory.keyOf("wifi", null, "192.168.1.0/24", null))
        assertNull(ScNodeMemory.keyOf("wifi", "192.168.1.1", null, null))
        assertNull(ScNodeMemory.keyOf("wifi", "", "", null))
        assertNull(ScNodeMemory.keyOf("cell", null, null, null))
        assertNull(ScNodeMemory.keyOf("bluetooth", "1.1.1.1", "1.1.1.0/24", "25001"))
    }

    @Test
    fun keyDoesNotLeakAddresses() {
        val k = ScNodeMemory.keyOf("wifi", "192.168.1.1", "192.168.1.0/24", null)!!
        org.junit.jupiter.api.Assertions.assertFalse(k.contains("192.168"))
    }

    private val names = mapOf("a1" to "Буран", "b2" to "Ледокол", "c3" to "Тайга")

    @Test
    fun resolve_findsSavedServerByGuid() {
        val saved = ScNodeMemory.Saved("b2", "Ледокол")
        assertEquals("b2", ScNodeMemory.resolve(saved, listOf("a1", "b2", "c3")) { names[it] })
    }

    @Test
    fun resolve_findsByNameWhenGuidChangedAfterSubscriptionUpdate() {
        // v2rayNG создаёт новые GUID при каждом обновлении подписки; название остаётся
        val saved = ScNodeMemory.Saved("old-guid", "Ледокол")
        assertEquals("b2", ScNodeMemory.resolve(saved, listOf("a1", "b2", "c3")) { names[it] })
    }

    @Test
    fun resolve_returnsNullWhenServerIsGone() {
        assertNull(ScNodeMemory.resolve(ScNodeMemory.Saved("x", "Нет такого"), listOf("a1", "b2")) { names[it] })
        assertNull(ScNodeMemory.resolve(ScNodeMemory.Saved("x", ""), listOf("a1")) { names[it] })
        assertNull(ScNodeMemory.resolve(null, listOf("a1")) { names[it] })
    }

    @Test
    fun resolve_namesakes_withChangedGuid_fallBackToNormalAutoselect() {
        val twin = mapOf("a1" to "Буран", "b2" to "Буран", "c3" to "Тайга")
        assertNull(ScNodeMemory.resolve(ScNodeMemory.Saved("old-guid", "Буран"), listOf("a1", "b2", "c3")) { twin[it] })
        // прежний GUID на месте — берём именно его, даже если есть одноимённый
        assertEquals("b2", ScNodeMemory.resolve(ScNodeMemory.Saved("b2", "Буран"), listOf("a1", "b2", "c3")) { twin[it] })
    }
}
