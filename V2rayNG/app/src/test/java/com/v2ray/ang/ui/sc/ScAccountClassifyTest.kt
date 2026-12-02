package com.v2ray.ang.ui.sc

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Статусы аккаунта (ACTIVE/EXPIRED/LIMIT/BLOCKED/KEY_RESET) — логика разбора ответа сервера.
 * Проверяется ЧИСТАЯ функция классификации `ScAccount.classify` (через рефлексию, код приложения не менялся) и набор «плохих» состояний.
 * НЕ заменяет проверку на устройстве: как экран реагирует на состояние (ScActivity) здесь не проверяется.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ScAccountClassifyTest {
    private fun acc(): ScAccount {
        val p = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("t_classify", Context.MODE_PRIVATE)
        return ScAccount(p) { "test-device" }
    }

    private fun classify(code: Int, json: String?): String {
        val m = ScAccount::class.java.getDeclaredMethod("classify", Int::class.javaPrimitiveType, JSONObject::class.java)
        m.isAccessible = true
        return m.invoke(acc(), code, json?.let { JSONObject(it) }).toString()
    }

    @Test fun ok_2xx() { assertEquals("OK", classify(200, "{}")); assertEquals("OK", classify(204, null)) }

    @Test fun revoked_401_403_isExplicitRefusal_keyReset() {
        assertEquals("REVOKED", classify(401, null)); assertEquals("REVOKED", classify(403, "{}"))
    }

    @Test fun keyExpired_byCodeOrText_isRevoked_evenOnOtherHttpCodes() {
        assertEquals("REVOKED", classify(200, """{"code":"KEY_EXPIRED"}"""))
        assertEquals("REVOKED", classify(400, """{"error":"Key Expired"}"""))
        assertEquals("REVOKED", classify(503, """{"error":"key expired by admin"}"""))
    }

    @Test fun deviceLocked_winsOver401() {
        assertEquals("LOCKED", classify(409, """{"code":"DEVICE_LOCKED"}"""))
        assertEquals("LOCKED", classify(401, """{"code":"DEVICE_LOCKED"}"""))
        assertEquals("REBIND", classify(409, """{"code":"REBIND_AVAILABLE"}"""))
    }

    @Test fun transientErrors_neverWipeCredentials() {
        for (c in listOf(0, 404, 408, 429, 500, 502, 503, 504)) assertEquals("NETWORK for $c", "NETWORK", classify(c, null))
        assertEquals("NETWORK", classify(500, "{}"))
    }

    @Test fun badStates_areExactlyTheFourExpected_activeAndAuthAreNotBad() {
        assertEquals(setOf("expired", "blocked", "device_limit", "no_account"), ScAccount.BAD_STATES)
        assertFalse("active" in ScAccount.BAD_STATES); assertFalse("auth" in ScAccount.BAD_STATES)
        assertTrue("expired" in ScAccount.BAD_STATES)
    }
}
