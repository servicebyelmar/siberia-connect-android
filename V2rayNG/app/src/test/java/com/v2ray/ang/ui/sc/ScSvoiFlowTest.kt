package com.v2ray.ang.ui.sc

import android.app.Application
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** «Свои»: исходы переключения, ложного успеха нет; старая команда не запускается повторно; три аварийные ситуации различаются. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ScSvoiFlowTest {

    private class MemStore : ScSvoiStore {
        val m = HashMap<String, String>()
        override fun get(k: String) = m[k].orEmpty()
        override fun put(k: String, v: String) { m[k] = v }
        override fun remove(vararg k: String) { k.forEach { m.remove(it) } }
    }

    private class FakeApi : ScSvoiApi({ "tok" }, "http://invalid/") {
        val calls = ArrayList<Pair<String, JSONObject>>()
        var applyOk = true
        var reportFailures = 0
        var serverStatus = "applying"
        var serverOutcome: String? = null
        override fun call(op: String, body: JSONObject): Resp {
            calls.add(op to body)
            return when (op) {
                "apply" -> if (applyOk) Resp(200, JSONObject().put("ok", true).put("node", "Финляндия")) else Resp(200, JSONObject().put("ok", false))
                "report" -> if (reportFailures > 0) { reportFailures--; Resp(0, null) }
                            else Resp(200, JSONObject().put("ok", true).put("outcome", body.optString("outcome")))
                "help" -> Resp(200, JSONObject().put("ok", true).put("id", "r1"))
                "state" -> Resp(200, JSONObject().put("ok", true).put("active", true).put("enabled", true)
                    .put("request", JSONObject().put("status", serverStatus).apply { serverOutcome?.let { put("outcome", it) } }))
                else -> Resp(200, JSONObject().put("ok", true))
            }
        }
        fun count(op: String) = calls.count { it.first == op }
        fun last(op: String) = calls.last { it.first == op }.second
    }

    private class FakeDev : ScSvoiDevice {
        var wifi = true
        var apiOk = true
        var vpn = true
        var selected = "Нидерланды"
        var auto = false
        var directIp: String? = "5.5.5.5"
        /** какой узел сейчас даёт рабочий туннель */
        var workingNodes = setOf("Финляндия")
        var restartOk = true
        var restoreRestartOk = true
        var restarts = 0
        var selectCalls = 0
        var tunnelBrokenAlways = false
        override fun wifiUp() = wifi
        override fun running() = vpn
        override suspend fun probe() = ScSvoiProbeResult(ScSvoiEntry("Нидерланды", false, 0, "timeout"), listOf(ScSvoiEntry("Финляндия", true, 90)))
        override fun selection() = selected to auto
        override fun selectByName(name: String): Boolean { selectCalls++; selected = name; auto = false; return true }
        override fun restoreSelection(guid: String?, auto: Boolean) { selected = guid.orEmpty(); this.auto = auto }
        override fun selectedName() = selected
        override suspend fun restartVpn(): Boolean { restarts++; return if (restarts == 1) restartOk else restoreRestartOk }
        override suspend fun directEgress() = if (apiOk) directIp else null
        override suspend fun tunnelEgress(): String? = when {
            tunnelBrokenAlways -> directIp          // трафик идёт мимо туннеля
            !vpn -> null
            selected in workingNodes -> "9.9.9.9"
            else -> null
        }
    }

    private fun flow(api: FakeApi, dev: FakeDev, st: MemStore = MemStore()) = ScSvoiFlow(api, dev, st) { 0L }

    @Test fun threeEmergencyCasesAreDistinguished() {
        assertEquals(ScSvoiNet.Diag.TUNNEL_BROKEN, ScSvoiNet.diagnose(true, true, true, ScSvoiNet.verifyTunnel("5.5.5.5", "5.5.5.5")))
        assertEquals(ScSvoiNet.Diag.API_DOWN, ScSvoiNet.diagnose(true, false, true, false))
        assertEquals(ScSvoiNet.Diag.NO_NETWORK, ScSvoiNet.diagnose(false, false, true, false))
        assertEquals(ScSvoiNet.Diag.TUNNEL_OK, ScSvoiNet.diagnose(true, true, true, ScSvoiNet.verifyTunnel("5.5.5.5", "9.9.9.9")))
        assertFalse("локальное «подключено» без адреса через туннель — не успех", ScSvoiNet.verifyTunnel("5.5.5.5", null))
        assertFalse("нет прямого адреса — подтвердить нельзя", ScSvoiNet.verifyTunnel(null, "9.9.9.9"))
    }

    @Test fun createWithoutWifiDoesNotCallApi() = runBlocking {
        val api = FakeApi(); val dev = FakeDev().apply { wifi = false }
        assertTrue(flow(api, dev).create() is ScSvoiFlow.Create.NoNetwork)
        assertEquals(0, api.calls.size)
    }

    @Test fun createWhenApiUnreachableShowsFailureNotSuccess() = runBlocking {
        val api = FakeApi(); val dev = FakeDev().apply { apiOk = false }
        assertTrue(flow(api, dev).create() is ScSvoiFlow.Create.ApiDown)
        assertEquals(0, api.count("help"))
    }

    @Test fun createWithBrokenTunnelReportsTunnelBroken() = runBlocking {
        val api = FakeApi(); val dev = FakeDev().apply { tunnelBrokenAlways = true }
        assertTrue(flow(api, dev).create() is ScSvoiFlow.Create.Sent)
        assertEquals("tunnel_broken", api.last("help").getString("net_state"))
        assertEquals("no_traffic", api.last("help").getString("vpn_state"))
    }

    @Test fun successfulSwitchIsConfirmedByTunnelTraffic() = runBlocking {
        val api = FakeApi(); val dev = FakeDev(); val st = MemStore()
        assertEquals("restored", flow(api, dev, st).apply("r1", "c1"))
        assertEquals("restored", api.last("report").getString("outcome"))
        assertEquals("Финляндия", dev.selected)
        assertTrue(st.m.isEmpty())
    }

    @Test fun failedSwitchWithWorkingPreviousIsKeptPrev() = runBlocking {
        val api = FakeApi(); val dev = FakeDev().apply { workingNodes = setOf("Нидерланды") }
        assertEquals("kept_prev", flow(api, dev).apply("r1", "c1"))
        assertEquals("Нидерланды", dev.selected)
    }

    @Test fun failedSwitchAndFailedRollbackIsUnknown() = runBlocking {
        val api = FakeApi(); val dev = FakeDev().apply { workingNodes = emptySet() }
        assertEquals("unknown", flow(api, dev).apply("r1", "c1"))
        val api2 = FakeApi(); val dev2 = FakeDev().apply { workingNodes = setOf("Нидерланды"); restoreRestartOk = false }
        assertEquals("unknown", flow(api2, dev2).apply("r1", "c1"))
    }

    @Test fun staleConsentNeverTouchesTheDevice() = runBlocking {
        val api = FakeApi().apply { applyOk = false }; val dev = FakeDev()
        assertEquals("stale", flow(api, dev).apply("r1", "c1"))
        assertEquals(0, dev.selectCalls)
        assertEquals(0, dev.restarts)
    }

    @Test fun restartMidSwitchNeverReissuesTheCommand() = runBlocking {
        val api = FakeApi(); val dev = FakeDev().apply { selected = "Финляндия" }
        val st = MemStore().apply { put("phase", "applying"); put("req", "r1"); put("consent", "c1"); put("node", "Финляндия"); put("prev_guid", "Нидерланды") }
        assertEquals("restored", flow(api, dev, st).recover())
        assertEquals(0, api.count("apply"))
        assertEquals(0, dev.selectCalls)
    }

    @Test fun lostReportIsRetriedLaterAndNeverRerunsApply() = runBlocking {
        val api = FakeApi().apply { reportFailures = 4 }; val dev = FakeDev(); val st = MemStore()
        val f = flow(api, dev, st)
        assertEquals("restored", f.apply("r1", "c1"))
        assertEquals(4, api.count("report"))
        assertTrue(st.get("pending_report").isNotEmpty())
        api.reportFailures = 0
        assertEquals("restored", f.recover())
        assertEquals(1, api.count("apply"))
    }

    @Test fun outcomeTextsMatchSpec() {
        assertEquals("Соединение восстановлено", ScSvoiNet.outcomeText("restored"))
        assertEquals("Не удалось переключить, прежнее соединение работает", ScSvoiNet.outcomeText("kept_prev"))
        assertEquals("Связь подтвердить не удалось", ScSvoiNet.outcomeText(null))
    }
}
