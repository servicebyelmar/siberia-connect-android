package com.v2ray.ang.handler

import com.v2ray.ang.AppConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/**
 * Пять доказательств безопасности команд VPN (по запросу владельца). Каждое — отдельный тест(ы):
 * 1) без секрета — отклоняется; 2) с неправильным секретом — отклоняется; 3) секрет не достать из внешнего интерфейса;
 * 4) постороннее приложение не может остановить или запустить VPN; 5) штатные команды работают.
 * Выполняется на JVM: проверяет логику решений и состав манифеста; НЕ заменяет проверку на устройстве.
 */
class ScCommandSecurityProofTest {
    private class MemStore : SecretStore { private var v: String? = null; @Synchronized override fun getOrCreate(create: () -> String) = v ?: create().also { v = it } }
    private val SVC = AppConfig.BROADCAST_ACTION_SERVICE
    private val ALL_KEYS = listOf(AppConfig.MSG_REGISTER_CLIENT, AppConfig.MSG_UNREGISTER_CLIENT, AppConfig.MSG_STATE_START, AppConfig.MSG_STATE_STOP, AppConfig.MSG_STATE_RESTART, AppConfig.MSG_MEASURE_DELAY, 0, -1, 9999)
    private fun fx(): Triple<CommandAuth, ScStopMarks, () -> Long> { var t = 1_000_000_000L; val a = CommandAuth(MemStore()); return Triple(a, ScStopMarks(MemoryMarkStore(), { t }), { t }) }
    private fun cl(a: CommandAuth, m: ScStopMarks, action: String?, secret: String?, key: Int) = ScServiceCommands.classify(action, secret, key, a, m, SVC)

    // ── 1. без секрета ──
    @Test fun p1_everyCommandWithoutSecret_isRejected_andNeverExecutes() {
        val (a, m, _) = fx()
        for (k in ALL_KEYS) {
            val d = cl(a, m, SVC, null, k); assertEquals(ScServiceCommands.Decision.REJECT, d, "ключ $k без секрета")
            assertNull(ScServiceCommands.commandKey(d, k), "ключ $k не должен исполняться")
        }
        assertTrue(m.secSinceStop(true).isInfinite())        // и не подавил отчёт о сбое
    }

    // ── 2. неправильный секрет ──
    @Test fun p2_wrongSecrets_areRejected() {
        val (a, m, _) = fx(); val good = a.secret()!!
        val wrong = listOf("", " ", good.drop(1), good.dropLast(1), good + "0", good.uppercase().takeIf { it != good } ?: good.lowercase() + "x", " $good", "$good ", good.replace(good[0], if (good[0] == '0') '1' else '0'), "0".repeat(32), "f".repeat(32), "null", "undefined")
        for (w in wrong) for (k in listOf(AppConfig.MSG_STATE_STOP, AppConfig.MSG_STATE_START, AppConfig.MSG_STATE_RESTART))
            assertEquals(ScServiceCommands.Decision.REJECT, cl(a, m, SVC, w, k), "секрет «$w» ключ $k")
        val other = CommandAuth(MemStore()).secret()!!        // секрет другой установки
        assertEquals(ScServiceCommands.Decision.REJECT, cl(a, m, SVC, other, AppConfig.MSG_STATE_STOP))
        assertTrue(m.secSinceStop(true).isInfinite())
    }
    @Test fun p2b_secretIsNotGuessable_128bit_unique() {
        val s = (1..2000).map { CommandAuth(MemStore()).secret()!! }
        assertEquals(2000, s.toSet().size); assertTrue(s.all { it.length == 32 && it.all { c -> c in "0123456789abcdef" } })
    }

    // ── 3. секрет невозможно получить из внешнего интерфейса (статические гарантии по исходникам и манифесту) ──
    private fun file(vararg c: String): File = c.map { File(it) }.first { it.exists() }
    private val manifest get() = file("src/main/AndroidManifest.xml", "app/src/main/AndroidManifest.xml")
    private fun src(rel: String) = file("src/main/java/com/v2ray/ang/$rel", "app/src/main/java/com/v2ray/ang/$rel").readText()
    private fun components(): List<Element> {
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = false }.newDocumentBuilder().parse(manifest)
        val app = doc.getElementsByTagName("application").item(0) as Element; val out = mutableListOf<Element>()
        for (tag in listOf("activity", "service", "receiver", "provider")) { val n = app.getElementsByTagName(tag); for (i in 0 until n.length) out += n.item(i) as Element }
        return out
    }
    @Test fun p3_noProviderIsExported_andFileProvidersDoNotCoverPrivateData() {
        val providers = components().filter { it.tagName == "provider" }
        assertTrue(providers.isNotEmpty())
        for (p in providers) assertEquals("false", p.getAttribute("android:exported"), "провайдер ${p.getAttribute("android:name")} не должен быть экспортирован")
        for (x in listOf("src/main/res/xml/cache_paths.xml", "app/src/main/res/xml/cache_paths.xml", "src/main/res/xml/sc_update_paths.xml", "app/src/main/res/xml/sc_update_paths.xml")) {
            val f = File(x); if (f.exists()) { val t = f.readText(); assertFalse(Regex("<files-path|<external|<root-path").containsMatchIn(t), "$x раскрывает каталог данных") }   // секрет лежит в filesDir/mmkv — только cache-path разрешён
        }
    }
    @Test fun p3_noJavascriptBridgeMethodOrLogTouchesTheSecret() {
        val act = src("ui/sc/ScActivity.kt"); val bridge = act.substring(act.indexOf("inner class Bridge"))
        for (bad in listOf("ScCommandAuth", "CommandAuth", ".secret()", "sc_cmd_auth")) assertFalse(bridge.contains(bad), "мост JS обращается к «$bad»")
        for (f in listOf("handler/ScCommandAuth.kt")) { val t = src(f); assertFalse(Regex("(Log|LogUtil)\\.[a-z]\\([^\\n]*secret", RegexOption.IGNORE_CASE).containsMatchIn(t), "секрет попадает в журнал") }
    }
    @Test fun p3_secretIsOnlyEverAttachedToExplicitPackageIntents() {
        val t = src("helper/MessageHelper.kt"); val i = t.indexOf("private fun messageIntent"); val body = t.substring(i)      // messageIntent — последняя функция файла
        assertTrue(body.indexOf("`package` = AppConfig.ANG_PACKAGE") in 0 until body.indexOf("ScCommandAuth.stamp(this)"), "пакет должен быть задан ДО подписи")
        assertEquals(2, Regex("send(Ordered)?Broadcast\\(").findAll(t).count(), "в MessageHelper должно быть ровно две отправки, обе через messageIntent")
    }
    @Test fun p3_exportedComponentsAreExactlyTheAllowList() {
        val exported = components().filter { it.getAttribute("android:exported") == "true" }.map { it.getAttribute("android:name") }.sorted()
        assertEquals(listOf(".service.QSTileService", ".ui.sc.ScActivity").sorted(), exported.map { it.replace("com.v2ray.ang", "") }.sorted(), "список экспортируемых компонентов изменился — пересмотрите безопасность")
        val qs = components().first { it.getAttribute("android:name").endsWith("QSTileService") }
        assertEquals("android.permission.BIND_QUICK_SETTINGS_TILE", qs.getAttribute("android:permission"))      // только система
    }
    @Test fun p3_everyComponentWithIntentFilterDeclaresExportedExplicitly() {
        for (c in components()) if (c.getElementsByTagName("intent-filter").length > 0) assertTrue(c.hasAttribute("android:exported"), "${c.getAttribute("android:name")}: нет явного exported")
    }

    @Test fun p3c_serviceReceiverWiring_usesClassifierBeforeAnyCommandAndRejectsEarly() {
        val t = src("core/CoreServiceManager.kt"); val h = t.substring(t.indexOf("private class ReceiveMessageHandler"))
        val iClassify = h.indexOf("ScServiceCommands.classify("); val iReject = h.indexOf("Decision.REJECT"); val iWhen = h.indexOf("when (ScServiceCommands.commandKey(")
        assertTrue(iClassify in 0 until iReject && iReject in 0 until iWhen, "приёмник службы обязан: classify → отбросить REJECT → только затем исполнять ключ")
        val reject = h.substring(iReject, iWhen); assertTrue(reject.contains("return"), "REJECT должен завершать обработку")
        assertFalse(h.substring(0, iWhen).contains("getIntExtra(\"key\", 0)) {"), "ключ не должен исполняться в обход commandKey")
        assertTrue(h.contains("AppConfig.BROADCAST_ACTION_SERVICE"), "classify получает действие службы")
    }
    @Test fun p3c_otherReceiversVerifyAuthenticityFirst() {
        for ((f, marker) in listOf("ui/sc/ScActivity.kt" to "val stateReceiver", "service/QSTileService.kt" to "class ReceiveMessageHandler", "ui/main/MainRepository.kt" to "val serviceReceiver", "receiver/WidgetProvider.kt" to "BROADCAST_ACTION_ACTIVITY == intent.action")) {
            val t = src(f); val i = t.indexOf(marker); assertTrue(i >= 0, "$f: не найден $marker")
            val seg = t.substring(i, minOf(t.length, i + 700)); assertTrue(seg.contains("ScCommandAuth.isAuthentic("), "$f: приёмник не проверяет подлинность сразу")
        }
    }

    // ── 4. постороннее приложение не может остановить или запустить VPN ──
    @Test fun p4_foreignAppCannotStopOrStart_viaServiceBroadcast_orSmuggleKeyViaSystemAction() {
        val (a, m, _) = fx()
        for (k in listOf(AppConfig.MSG_STATE_STOP, AppConfig.MSG_STATE_START, AppConfig.MSG_STATE_RESTART)) {
            assertNull(ScServiceCommands.commandKey(cl(a, m, SVC, null, k), k))
            // протаскивание команды под видом системного события экрана: решение «системное», но ключ НЕ исполняется
            val sys = cl(a, m, "android.intent.action.SCREEN_OFF", null, k); assertEquals(ScServiceCommands.Decision.SYSTEM_EVENT, sys)
            assertNull(ScServiceCommands.commandKey(sys, k), "ключ $k не должен исполняться из системного события")
            // чужое действие
            assertEquals(ScServiceCommands.Decision.REJECT, cl(a, m, "evil.action", a.secret(), k)); assertEquals(ScServiceCommands.Decision.REJECT, cl(a, m, null, a.secret(), k))
        }
        assertTrue(m.secSinceStop(true).isInfinite())
    }
    @Test fun p4_startPaths_bootReceiverNotExported_noOtherExportedStarter() {
        val boot = components().first { it.getAttribute("android:name").endsWith("BootReceiver") }
        assertEquals("false", boot.getAttribute("android:exported"), "BootReceiver: экспортированный приёмник позволяет постороннему запустить VPN")
        for (n in listOf("WidgetProvider", "TaskerReceiver", "TaskerActivity", "ScStopActivity", "ScStartActivity", "ScSwitchActivity")) components().filter { it.getAttribute("android:name").endsWith(n) }.forEach { assertEquals("false", it.getAttribute("android:exported"), n) }
    }

    // ── 5. штатные команды продолжают работать ──
    @Test fun p5_genuineCommandsAreAccepted_andExecuted() {
        val (a, m, _) = fx(); val s = a.secret()
        for (k in listOf(AppConfig.MSG_REGISTER_CLIENT, AppConfig.MSG_STATE_START, AppConfig.MSG_STATE_STOP, AppConfig.MSG_STATE_RESTART, AppConfig.MSG_MEASURE_DELAY)) {
            val d = cl(a, m, SVC, s, k); assertEquals(ScServiceCommands.Decision.COMMAND, d); assertEquals(k, ScServiceCommands.commandKey(d, k))
        }
        assertTrue(m.secSinceStop(false) < 1.0)         // метка штатной остановки поставлена (SESSION_DROPPED-исправление работает)
    }
    @Test fun p5_screenEventsStillReachTheServiceHandler() {
        val (a, m, _) = fx()
        for (act in listOf("android.intent.action.SCREEN_ON", "android.intent.action.SCREEN_OFF", "android.intent.action.USER_PRESENT"))
            assertEquals(ScServiceCommands.Decision.SYSTEM_EVENT, cl(a, m, act, null, 0), act)       // регресс-страж: без секрета, но НЕ отбрасываются
    }
    @Test fun p5_brokenSecretStore_failsOpen_userCanAlwaysStopVpn() {
        val broken = CommandAuth(object : SecretStore { override fun getOrCreate(create: () -> String): String = throw IllegalStateException("x") }); val m = ScStopMarks(MemoryMarkStore(), { 1L })
        assertEquals(ScServiceCommands.Decision.COMMAND, ScServiceCommands.classify(SVC, null, AppConfig.MSG_STATE_STOP, broken, m, SVC))
    }
}
