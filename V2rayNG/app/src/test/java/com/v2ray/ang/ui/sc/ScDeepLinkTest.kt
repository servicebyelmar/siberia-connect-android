package com.v2ray.ang.ui.sc

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Ссылка входа приходит от любого приложения на телефоне, поэтому проверяем и схему/хост,
 * и формат токена — до сети и до смены аккаунта.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ScDeepLinkTest {

    @Test
    fun authLinkWithToken() {
        assertEquals("AbCdEfGhIjKlMnOpQrStUvWx", ScDeepLink.parse("siberiaconnect://auth?token=AbCdEfGhIjKlMnOpQrStUvWx"))
    }

    @Test
    fun loginLinkWithShortParameterName() {
        assertEquals("AbCdEfGhIjKlMnOpQrStUvWx", ScDeepLink.parse("siberiaconnect://login?c=AbCdEfGhIjKlMnOpQrStUvWx"))
    }

    @Test
    fun otherSchemeOrHostIsIgnored() {
        assertNull(ScDeepLink.parse("https://sibirapp.duckdns.org/app/?token=AbCdEfGhIjKlMnOpQrStUvWx"))
        assertNull(ScDeepLink.parse("siberiaconnect://other?token=AbCdEfGhIjKlMnOpQrStUvWx"))
        assertNull(ScDeepLink.parse("intent://auth?token=AbCdEfGhIjKlMnOpQrStUvWx"))
    }

    @Test
    fun malformedTokenIsIgnored() {
        assertNull(ScDeepLink.parse("siberiaconnect://auth?token=short"))
        assertNull(ScDeepLink.parse("siberiaconnect://auth?token=AbCdEfGhIjKlMnOpQrStUvW+="))
        assertNull(ScDeepLink.parse("siberiaconnect://auth?token=" + "a".repeat(101)))
        assertNull(ScDeepLink.parse("siberiaconnect://auth"))
        assertNull(ScDeepLink.parse(null))
        assertNull(ScDeepLink.parse(""))
    }
}
