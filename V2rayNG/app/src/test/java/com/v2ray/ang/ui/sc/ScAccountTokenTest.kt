package com.v2ray.ang.ui.sc

import android.app.Application
import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Вход из кабинета: токен приходит из localStorage (ScActivity.syncToken → ScAccount.adopt).
 * Проверяем, что принимается только токен формата сервера (URL-safe base64), а мусор не затирает вход.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ScAccountTokenTest {

    private fun prefs(): SharedPreferences =
        RuntimeEnvironment.getApplication().getSharedPreferences("sc_account_test", Application.MODE_PRIVATE)

    private fun account(p: SharedPreferences) = ScAccount(p) { "did-test" }

    @Test
    fun validTokenIsSaved() {
        val p = prefs()
        val acc = account(p)
        acc.adopt("AbCdEfGhIjKlMnOpQrStUvWx")
        assertEquals("AbCdEfGhIjKlMnOpQrStUvWx", acc.token)
        p.edit().clear().commit()
    }

    @Test
    fun garbageIsRejected() {
        val p = prefs()
        val acc = account(p)
        p.edit().putString("auth_token", "savedTok1234567890").commit()
        acc.adopt("не токен")
        assertEquals("savedTok1234567890", acc.token)
        acc.adopt("abc/def+ghi=")
        assertEquals("savedTok1234567890", acc.token)
        acc.adopt("short")
        assertEquals("savedTok1234567890", acc.token)
        p.edit().clear().commit()
    }

    @Test
    fun emptyTokenSignsOut() {
        val p = prefs()
        val acc = account(p)
        p.edit().putString("auth_token", "savedTok1234567890").commit()
        acc.adopt("   ")
        assertTrue(acc.token.isEmpty())
        assertTrue(p.getBoolean("auto_reg_done", false))
        assertFalse(p.getBoolean("acc_guest", true))
        p.edit().clear().commit()
    }
}
