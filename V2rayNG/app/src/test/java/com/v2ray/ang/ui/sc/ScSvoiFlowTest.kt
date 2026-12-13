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
        var intercept: ((String) -> Resp?)? = null
        var applyOk = true
        var reportFailures = 0
        var serverStatus = "applying"
        var serverOutcome: String? = null
        override fun call(op: String, body: JSONObject): Resp {
            calls.add(op to body)
            intercept?.invoke(op)?.let { return it }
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

    private fun activeStore() = MemStore().apply { put("req", "r1"); put("crid", "client-1") }

    private fun flow(api: FakeApi, dev: FakeDev, st: MemStore = activeStore()) = ScSvoiFlow(api, dev, st) { 0L }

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
        val api = FakeApi(); val dev = FakeDev(); val st = activeStore()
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
        val api = FakeApi().apply { reportFailures = 4 }; val dev = FakeDev(); val st = activeStore()
        val f = flow(api, dev, st)
        assertEquals("restored", f.apply("r1", "c1"))
        assertEquals(4, api.count("report"))
        assertTrue(st.get("pending_report").isNotEmpty())
        api.reportFailures = 0
        assertEquals("restored", f.recover())
        assertEquals(1, api.count("apply"))
    }

    @Test fun statusDoesNotLoseRequestsOnOutageMalformedOrMismatchedReply() {
        val api = FakeApi()
        val f = flow(api, FakeDev())
        for (resp in listOf(
            ScSvoiApi.Resp(503, JSONObject().put("ok", false)),
            ScSvoiApi.Resp(429, JSONObject().put("ok", false)),
            ScSvoiApi.Resp(200, JSONObject().put("ok", true)),
            ScSvoiApi.Resp(200, JSONObject().put("ok", true).put("request", JSONObject())),
            ScSvoiApi.Resp(200, JSONObject().put("ok", true).put("request", JSONObject().put("id", "older").put("status", "done")))
        )) {
            api.intercept = { resp }
            assertEquals(null, f.state())
            assertEquals("r1", f.activeRequestId())
        }
        api.intercept = { ScSvoiApi.Resp(200, JSONObject().put("ok", true).put("request", JSONObject.NULL)) }
        assertEquals(false, f.state()?.present)
        api.intercept = { ScSvoiApi.Resp(404, JSONObject().put("ok", false)) }
        assertEquals(false, f.state()?.present)
    }

    @Test fun lostDeclineOrCancelDoesNotClearActiveRequest() {
        for (resp in listOf(ScSvoiApi.Resp(0, null), ScSvoiApi.Resp(503, JSONObject()),
            ScSvoiApi.Resp(200, JSONObject().put("ok", false)))) {
            val api = FakeApi().apply { intercept = { resp } }
            val st = activeStore()
            val f = flow(api, FakeDev(), st)
            f.consent("r1", "p1", false)
            assertEquals("r1", f.activeRequestId())
            assertFalse(f.cancel("r1"))
            assertEquals("client-1", st.get("crid"))
            assertEquals("r1", f.activeRequestId())
            assertEquals(0, api.count("apply"))
            api.intercept = null
            assertTrue(f.cancel("r1"))
            assertTrue(st.m.isEmpty())
        }
    }

    @Test fun lateCancelOrReportCannotEraseNewerRequest() = runBlocking {
        for (op in listOf("cancel", "report")) {
            val api = FakeApi()
            val st = activeStore()
            val f = flow(api, FakeDev(), st)
            api.intercept = { call ->
                if (call == op) {
                    st.m.clear()
                    st.put("req", "r2"); st.put("crid", "client-2")
                    st.put("pending_report", "r2|c2|unknown")
                }
                null
            }
            if (op == "cancel") f.cancel("r1") else f.apply("r1", "c1")
            assertEquals("r2", f.activeRequestId())
            assertEquals("client-2", st.get("crid"))
            assertEquals("r2|c2|unknown", st.get("pending_report"))
        }
    }

    @Test fun lostApplyResponseDoesNotForgetOrRetryCommand() = runBlocking {
        val api = FakeApi().apply { intercept = { ScSvoiApi.Resp(503, JSONObject()) } }
        val dev = FakeDev()
        val f = flow(api, dev)
        f.apply("r1", "c1")
        assertEquals("r1", f.activeRequestId())
        assertEquals(null, f.recover())
        assertEquals(0, dev.restarts)
        assertEquals(1, api.count("apply"))
    }

    @Test fun offlineRecoveryDoesNotRestartVpnOrDropUnconfirmedRequest() = runBlocking {
        val api = FakeApi().apply { intercept = { ScSvoiApi.Resp(0, null) } }
        val dev = FakeDev().apply { selected = "Финляндия"; apiOk = false }
        val st = activeStore().apply {
            put("phase", "applying"); put("consent", "c1"); put("node", "Финляндия")
            put("prev_guid", "Нидерланды")
        }
        val f = flow(api, dev, st)
        assertEquals(null, f.recover())
        assertEquals(0, dev.restarts)
        assertEquals("Финляндия", dev.selected)
        assertEquals("r1", f.activeRequestId())
        api.intercept = null
        dev.apiOk = true
        assertEquals("restored", f.recover())
        assertEquals(0, api.count("apply"))
    }

    @Test fun reportIsPersistedBeforeFirstAttemptAndClearedOnlyWhenFinal() = runBlocking {
        val st = activeStore()
        val api = FakeApi().apply {
            intercept = { op ->
                if (op == "report") {
                    assertEquals("r1|c1|restored", st.get("pending_report"))
                    ScSvoiApi.Resp(200, JSONObject().put("ok", true).put("final", false))
                } else null
            }
        }
        val f = flow(api, FakeDev(), st)
        f.apply("r1", "c1")
        assertEquals("r1|c1|restored", st.get("pending_report"))
        api.intercept = null
        assertEquals("restored", f.recover())
        assertTrue(st.m.isEmpty())
        assertEquals(1, api.count("apply"))
    }

    @Test fun revokedDuringApplyStopsReportsWithoutReplayingSuccess() = runBlocking {
        val st = activeStore()
        val api = FakeApi().apply {
            intercept = { op ->
                if (op == "report") ScSvoiApi.Resp(200, JSONObject().put("ok", true)
                    .put("final", true).put("outcome", JSONObject.NULL)) else null
            }
        }
        val dev = FakeDev()
        val result = flow(api, dev, st).apply("r1", "c1")
        assertEquals("closed", result)
        assertEquals("Запрос закрыт. Итог не подтверждён.", ScSvoiNet.outcomeText(result))
        assertTrue(st.m.isEmpty())
        assertEquals(null, flow(api, dev, st).recover())
        assertEquals(1, api.count("report"))
        assertEquals(1, dev.restarts)
    }

    @Test fun incompleteOrUnconfirmedReportKeepsPendingResult() = runBlocking {
        for (reply in listOf(
            JSONObject().put("ok", true).put("final", true),
            JSONObject().put("ok", true).put("outcome", JSONObject.NULL),
            JSONObject().put("ok", true).put("outcome", JSONObject.NULL).put("final", false),
            JSONObject().put("ok", false).put("outcome", JSONObject.NULL).put("final", true),
        )) {
            val st = activeStore()
            val api = FakeApi().apply {
                intercept = { op -> if (op == "report") ScSvoiApi.Resp(200, reply) else null }
            }
            val dev = FakeDev()
            flow(api, dev, st).apply("r1", "c1")
            assertEquals("r1|c1|restored", st.get("pending_report"))
            api.intercept = null
            assertEquals("restored", flow(api, dev, st).recover())
            assertTrue(st.m.isEmpty())
            assertEquals(1, dev.restarts)
        }
    }

    @Test fun noSeatOrDisabledCommandsHideHelpButNetworkOutagePreservesIt() {
        val seat = JSONObject().put("org_name", "Антон")
        val status = JSONObject().put("svoi", seat)
        assertEquals("Антон", ScSvoiNet.organizer(status, ""))
        assertEquals("Антон", ScSvoiNet.organizer(null, "Антон"))
        seat.put("commands", false)
        assertEquals("", ScSvoiNet.organizer(status, "Антон"))
        assertEquals("", ScSvoiNet.organizer(JSONObject(), "Антон"))
        seat.put("commands", true).put("org_name", JSONObject.NULL)
        assertEquals("", ScSvoiNet.organizer(status, "Антон"))
    }

    @Test fun lateApprovalCannotApplyToNewRequest() {
        val st = activeStore()
        val api = FakeApi().apply {
            intercept = {
                st.put("req", "r2")
                ScSvoiApi.Resp(200, JSONObject().put("ok", true).put("consent_id", "c1"))
            }
        }
        val f = flow(api, FakeDev(), st)
        assertEquals("", f.consent("r1", "p1", true))
        assertFalse(f.finishIfCurrent("r1"))
        assertEquals("r2", f.activeRequestId())
        assertEquals(0, api.count("apply"))
    }

    @Test fun pendingReportFromOlderRequestIsNotSentForNewSeat() = runBlocking {
        val st = activeStore().apply { put("pending_report", "old|consent|restored") }
        val api = FakeApi()
        val f = flow(api, FakeDev(), st)
        assertEquals(null, f.recover())
        assertEquals(0, api.count("report"))
        assertEquals("r1", f.activeRequestId())
    }

    @Test fun outcomeTextsMatchSpec() {
        assertEquals("Соединение восстановлено", ScSvoiNet.outcomeText("restored"))
        assertEquals("Не удалось переключить, прежнее соединение работает", ScSvoiNet.outcomeText("kept_prev"))
        assertEquals("Связь подтвердить не удалось", ScSvoiNet.outcomeText(null))
    }

    @Test fun activeOfferNeedsExplicitRightsAndKeepsRequestOnMalformedReply() {
        val api = FakeApi()
        val f = flow(api, FakeDev())
        val q = JSONObject().put("id", "r1").put("status", "proposed")
        val response = JSONObject().put("ok", true).put("request", q)
        api.intercept = { ScSvoiApi.Resp(200, response) }
        assertEquals(null, f.state())
        response.put("enabled", "true").put("active", true)
        assertEquals(null, f.state())
        assertEquals("r1", f.activeRequestId())
        response.put("enabled", false)
        assertEquals(false, f.state()?.enabled)
        response.put("enabled", true).put("active", false)
        assertEquals(false, f.state()?.active)
        response.put("active", true)
        assertEquals(true, f.state()?.active)
    }

    @Test fun revokedOrExpiredDuringRecoveryCannotRestartTheDevice() = runBlocking {
        for ((enabled, active) in listOf(false to true, true to false)) {
            val api = FakeApi()
            val dev = FakeDev()
            val store = activeStore().apply {
                put("phase", "applying"); put("consent", "c1"); put("node", "Финляндия")
            }
            val f = flow(api, dev, store)
            api.intercept = {
                ScSvoiApi.Resp(200, JSONObject().put("ok", true).put("enabled", enabled).put("active", active)
                    .put("request", JSONObject().put("id", "r1").put("status", "applying").put("consent_id", "c1")))
            }
            assertTrue(f.needsRecovery())
            assertEquals("closed", f.recover())
            assertFalse(f.needsRecovery())
            assertEquals(0, dev.restarts)
            assertEquals(0, api.count("apply"))
            assertEquals(0, api.count("report"))
        }
    }

    @Test fun onlyAnUnconfirmedActionNeedsRecovery() = runBlocking {
        val api = FakeApi().apply { reportFailures = 4 }
        val dev = FakeDev()
        val f = flow(api, dev)
        assertFalse(f.needsRecovery())
        assertEquals("restored", f.apply("r1", "c1"))
        assertTrue(f.needsRecovery())
        assertTrue(f.reportPending())
        assertEquals("restored", f.recover())
        assertFalse(f.needsRecovery())
        assertFalse(f.reportPending())
        assertEquals(1, api.count("apply"))
        assertEquals(1, dev.restarts)
    }
}
