package com.v2ray.ang.handler

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.v2ray.ang.AppConfig
import com.v2ray.ang.helper.MessageHelper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Команды с реальными Intent и реальным MessageHelper: секрет ставится, адрес закрыт пакетом, чужие и подделанные Intent отклоняются. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ScCommandAuthIntentTest {
    private class MemStore : SecretStore {
        private var v: String? = null
        @Synchronized override fun getOrCreate(create: () -> String): String = v ?: create().also { v = it }
    }
    private lateinit var ctx: Context
    private lateinit var saved: CommandAuth

    @Before fun setUp() { ctx = ApplicationProvider.getApplicationContext(); saved = ScCommandAuth.auth; ScCommandAuth.auth = CommandAuth(MemStore()) }
    @After fun tearDown() { ScCommandAuth.auth = saved }

    private fun sent(): List<Intent> = shadowOf(ctx as Application).broadcastIntents

    @Test
    fun internalSender_stampsPackageActionKeyAndSecret() {
        MessageHelper.sendMsg2Service(ctx, AppConfig.MSG_STATE_STOP, "")
        val i = sent().single()
        assertEquals(AppConfig.BROADCAST_ACTION_SERVICE, i.action)
        assertEquals(AppConfig.ANG_PACKAGE, i.`package`)                 // адресная рассылка: секрет не уйдёт посторонним приёмникам
        assertEquals(AppConfig.MSG_STATE_STOP, i.getIntExtra("key", -1))
        assertEquals(ScCommandAuth.auth.secret(), i.getStringExtra(CommandAuth.EXTRA))
        assertTrue(ScCommandAuth.isAuthentic(i))
    }

    @Test
    fun stateMessagesToUi_areStampedToo() {
        MessageHelper.sendMsg2UI(ctx, AppConfig.MSG_STATE_RUNNING, "")
        val i = sent().single(); assertEquals(AppConfig.BROADCAST_ACTION_ACTIVITY, i.action); assertTrue(ScCommandAuth.isAuthentic(i)); assertEquals(AppConfig.ANG_PACKAGE, i.`package`)
    }

    @Test
    fun foreignIntents_areRejected() {
        val fake = Intent(AppConfig.BROADCAST_ACTION_SERVICE).apply { putExtra("key", AppConfig.MSG_STATE_STOP) }              // как у стороннего приложения
        assertFalse(ScCommandAuth.isAuthentic(fake))
        assertFalse(ScCommandAuth.isAuthentic(null))
        assertFalse(ScCommandAuth.isAuthentic(Intent(fake).putExtra(CommandAuth.EXTRA, 123)))                               // не строка
        assertFalse(ScCommandAuth.isAuthentic(Intent(fake).putExtra(CommandAuth.EXTRA, "00")))
        assertFalse(ScCommandAuth.isAuthentic(Intent(fake).putExtra(CommandAuth.EXTRA, arrayOf("a", "b"))))
        assertTrue(ScCommandAuth.isAuthentic(Intent(fake).putExtra(CommandAuth.EXTRA, ScCommandAuth.auth.secret())))          // с настоящим секретом — принимается
    }

    @Test
    fun secretIsNeverPutInTheIntentWhenTheStoreIsBroken() {
        ScCommandAuth.auth = CommandAuth(object : SecretStore { override fun getOrCreate(create: () -> String): String = throw IllegalStateException("x") })
        MessageHelper.sendMsg2Service(ctx, AppConfig.MSG_STATE_STOP, "")
        val i = sent().last(); assertNull(i.getStringExtra(CommandAuth.EXTRA)); assertNotNull(i.action)            // без секрета, но команда уходит; приёмник примет по отказоустойчивости
        assertTrue(ScCommandAuth.isAuthentic(i))
    }
}
