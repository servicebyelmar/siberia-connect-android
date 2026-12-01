package com.v2ray.ang.handler

import com.v2ray.ang.AppConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.ConcurrentHashMap

/**
 * Метки остановки между процессами (SESSION_DROPPED). Два «процесса» — два экземпляра ScStopMarks со СВОЕЙ памятью;
 * «общее хранилище» — одна карта, к которой подключены оба (как MMKV в режиме нескольких процессов).
 * ON  = исправление: метки в общем хранилище. OFF = как в 1.5.2: метки только в памяти своего процесса.
 */
class ScStopMarksTest {
    private class Clock(var now: Long = 1_000_000_000L) { fun read() = now }
    private class Shared : MarkStore {
        val m = ConcurrentHashMap<String, Long>()
        override fun get(key: String) = m[key] ?: 0L
        override fun put(key: String, value: Long) { m[key] = value }
    }
    private class Broken : MarkStore {
        override fun get(key: String): Long = throw IllegalStateException("MMKV не инициализирован")
        override fun put(key: String, value: Long) = throw IllegalStateException("MMKV не инициализирован")
    }

    private val reason = ScTelemetryGate.SESSION_DROPPED
    private fun decide(m: ScStopMarks, base: Boolean = true) =
        ScTelemetryGate.decide(reason, base, m.secSinceWake(), m.secSinceStop(true), Double.POSITIVE_INFINITY)

    private fun twoProcesses(clock: Clock, shared: Boolean): Pair<ScStopMarks, ScStopMarks> {
        val common = Shared()
        fun proc() = ScStopMarks(if (shared) CombinedMarkStore(MemoryMarkStore(), common) else MemoryMarkStore(), clock::read)
        return proc() to proc()       // (UI-процесс, :daemon)
    }

    // ─────────── ON: исправление ───────────

    @Test
    fun on_stopInDaemon_isSeenByUi_andSuppressesFalseIncident() {
        val c = Clock(); val (ui, daemon) = twoProcesses(c, shared = true)
        daemon.noteUserStop(); c.now += 7_000            // «Стоп» в уведомлении/ярлыке, отчёт через 7 с
        assertEquals("user_disconnect", decide(ui))
    }

    @Test
    fun on_realDrop_withoutAnyStop_isStillReported() {
        val c = Clock(); val (ui, _) = twoProcesses(c, shared = true)
        assertNull(decide(ui))                           // настоящий обрыв: меток нет → отчёт уходит
    }

    @Test
    fun on_oldStop_doesNotHideLaterRealDrop() {
        val c = Clock(); val (ui, daemon) = twoProcesses(c, shared = true)
        daemon.noteUserStop(); c.now += 31_000           // тишина 30 с прошла
        assertNull(decide(ui))
        c.now -= 3_000; assertEquals("user_disconnect", decide(ui))      // граница: в пределах 30 с глушит
    }

    @Test
    fun on_restartInDaemon_suppressesOnlySessionDrop() {
        val c = Clock(); val (ui, daemon) = twoProcesses(c, shared = true)
        daemon.noteAppRestart(); c.now += 5_000
        assertEquals("user_disconnect", decide(ui))      // «обрыв сессии» после перезапуска ядра — не сбой
        // другая причина (все серверы молчат после перезапуска) перезапуском не глушится — как в 1.5.2
        assertNull(ScTelemetryGate.decide(ScTelemetryGate.TUNNEL_TIMEOUT, true, ui.secSinceWake(), ui.secSinceStop(false), Double.POSITIVE_INFINITY))
    }

    @Test
    fun on_markSurvivesProcessRestart() {
        val c = Clock(); val common = Shared()
        ScStopMarks(CombinedMarkStore(MemoryMarkStore(), common), c::read).noteUserStop()
        c.now += 4_000
        val reborn = ScStopMarks(CombinedMarkStore(MemoryMarkStore(), common), c::read)        // процесс UI умер и поднялся заново
        assertEquals("user_disconnect", decide(reborn))
    }

    @Test
    fun on_clockSetBack_doesNotSilenceForever() {
        val c = Clock(); val (ui, daemon) = twoProcesses(c, shared = true)
        daemon.noteUserStop(); c.now -= 3_600_000        // часы переведены на час назад: метка «из будущего»
        assertNull(decide(ui))
        c.now += 3_600_000 - 1_000                       // метка опережает на секунду — допуск между процессами
        assertEquals("user_disconnect", decide(ui))
    }

    @Test
    fun on_brokenSharedStore_failsOpen_andNeverThrows() {
        val c = Clock()
        val m = ScStopMarks(CombinedMarkStore(MemoryMarkStore(), Broken()), c::read)
        m.noteUserStop(); c.now += 2_000
        assertEquals("user_disconnect", decide(m))       // в своём процессе память всё равно работает — не хуже 1.5.2
        val alone = ScStopMarks(Broken(), c::read)
        alone.noteUserStop(); alone.noteWake(); alone.noteAppRestart()               // не бросает
        assertNull(decide(alone))                        // хранилище мертво → «метки нет» → отчёт о сбое уходит
    }

    @Test
    fun on_wakeMarkStillSilencesNetworkNoise() {
        val c = Clock(); val (ui, daemon) = twoProcesses(c, shared = true)
        ui.noteWake(); c.now += 3_000
        assertEquals("after_sleep", decide(daemon))      // метка пробуждения тоже общая; порог 10 с как раньше
        c.now += 8_000
        assertNull(decide(ui))
    }

    // ─────────── OFF: как в 1.5.2 (регрессия и воспроизведение ошибки) ───────────

    @Test
    fun off_legacy_bug_isReproduced_stopInDaemonIsInvisibleToUi() {
        val c = Clock(); val (ui, daemon) = twoProcesses(c, shared = false)
        daemon.noteUserStop(); c.now += 7_000
        assertNull(decide(ui))        // ложный SESSION_DROPPED уходит — именно это наблюдалось в 12 инцидентах CI
    }

    @Test
    fun off_legacy_sameProcessStillWorks() {
        val c = Clock(); val (ui, _) = twoProcesses(c, shared = false)
        ui.noteUserStop(); c.now += 7_000
        assertEquals("user_disconnect", decide(ui))      // кнопка в приложении работала и в 1.5.2
    }

    // ─────────── общее: пороги шлюза не менялись ───────────

    @Test
    fun gateThresholdsAreUnchanged() {
        assertEquals(30.0, ScTelemetryGate.USER_STOP_QUIET_SECONDS)
        assertEquals(10.0, ScTelemetryGate.AFTER_SLEEP_SECONDS)
        assertEquals(600.0, ScTelemetryGate.DEDUP_SECONDS)
        assertFalse(ScTelemetryGate.decide(reason, true, Double.POSITIVE_INFINITY, 29.9, Double.POSITIVE_INFINITY) == null)
        assertTrue(ScTelemetryGate.decide(reason, true, Double.POSITIVE_INFINITY, 30.0, Double.POSITIVE_INFINITY) == null)
    }

    // ─────────── пути отключения: каждый приходит в службу одной и той же командой ───────────
    // Все эти компоненты в боевом коде шлют MSG_STATE_STOP (LauncherManager.stopService → MessageHelper.sendMsg2Service либо PendingIntent уведомления)
    // в единый приёмник CoreServiceManager.onReceive, который вызывает onServiceCommand в процессе :daemon.
    private enum class StopPath(val label: String, val inDaemon: Boolean) {
        IN_APP_BUTTON("кнопка в приложении (UI)", false),
        SHORTCUT_STOP("ярлык «Стоп» ScStopActivity", true),
        SHORTCUT_SWITCH("ярлык «Переключить» ScSwitchActivity", true),
        QS_TILE("плитка быстрых настроек QSTileService", true),
        WIDGET("виджет WidgetProvider", true),
        TASKER("Tasker TaskerReceiver", true),
        NOTIFICATION_STOP("кнопка «Стоп» в уведомлении", true),
    }

    /** Что делает легаси-код 1.5.2: метка ставится только в памяти того процесса, где вызван noteUserStop (кроме уведомления — там не ставится нигде). */
    private fun stopLegacy(path: StopPath, ui: ScStopMarks, daemon: ScStopMarks) {
        when (path) {
            StopPath.NOTIFICATION_STOP -> Unit
            StopPath.IN_APP_BUTTON -> ui.noteUserStop()
            else -> daemon.noteUserStop()
        }
    }

    private fun stopFixed(path: StopPath, ui: ScStopMarks, daemon: ScStopMarks) {
        if (path == StopPath.IN_APP_BUTTON) ui.noteUserStop()      // как и раньше в UI-процессе
        daemon.onServiceCommand(AppConfig.MSG_STATE_STOP)           // единая точка: приёмник службы
    }

    @Test
    fun on_everyStopPath_isSuppressedInUi() {
        for (path in StopPath.values()) {
            val c = Clock(); val (ui, daemon) = twoProcesses(c, shared = true)
            stopFixed(path, ui, daemon); c.now += 7_000
            assertEquals("user_disconnect", decide(ui), "путь: ${path.label}")
        }
    }

    @Test
    fun off_legacy_everyDaemonPathCreatesFalseIncident_onlyInAppButtonWorked() {
        for (path in StopPath.values()) {
            val c = Clock(); val (ui, daemon) = twoProcesses(c, shared = false)
            stopLegacy(path, ui, daemon); c.now += 7_000
            val expected = if (path == StopPath.IN_APP_BUTTON) "user_disconnect" else null      // null = ложный инцидент уходит
            assertEquals(expected, decide(ui), "путь (1.5.2): ${path.label}")
        }
    }

    @Test
    fun on_restartFromNotification_suppressesSessionDropOnly() {
        val c = Clock(); val (ui, daemon) = twoProcesses(c, shared = true)
        daemon.onServiceCommand(AppConfig.MSG_STATE_RESTART); c.now += 3_000
        assertEquals("user_disconnect", decide(ui))
        assertNull(ScTelemetryGate.decide(ScTelemetryGate.NO_TRAFFIC, true, ui.secSinceWake(), ui.secSinceStop(false), Double.POSITIVE_INFINITY))
    }

    // ─────────── настоящие аварии НЕ должны подавляться ───────────

    @Test
    fun on_serviceDiedWithoutCommand_isReported() {
        val c = Clock(); val (ui, _) = twoProcesses(c, shared = true)
        // служба убита системой/упала/отозвано разрешение VPN: команды STOP не было, меток нет
        assertNull(decide(ui))
    }

    @Test
    fun on_unrelatedServiceCommands_neverMarkAStop() {
        val others = listOf(AppConfig.MSG_REGISTER_CLIENT, AppConfig.MSG_UNREGISTER_CLIENT, AppConfig.MSG_STATE_START, AppConfig.MSG_STATE_RUNNING,
            AppConfig.MSG_STATE_NOT_RUNNING, AppConfig.MSG_STATE_START_SUCCESS, AppConfig.MSG_STATE_START_FAILURE, AppConfig.MSG_STATE_STOP_SUCCESS,
            AppConfig.MSG_MEASURE_DELAY, AppConfig.MSG_SUB_UPDATE_START, 0, -1, 9999)
        for (cmd in others) {
            val c = Clock(); val (ui, daemon) = twoProcesses(c, shared = true)
            daemon.onServiceCommand(cmd); c.now += 3_000
            assertNull(decide(ui), "команда $cmd не должна глушить отчёт")
        }
    }

    @Test
    fun on_crashAfterQuietWindow_isReported_evenIfUserStoppedEarlier() {
        val c = Clock(); val (ui, daemon) = twoProcesses(c, shared = true)
        daemon.onServiceCommand(AppConfig.MSG_STATE_STOP); c.now += 40_000      // пользователь остановил, снова включил, через 40 с настоящий обрыв
        assertNull(decide(ui))
    }

    @Test
    fun on_documentedTradeoff_dropWithin30sOfAStopIsHidden_sameAs152() {
        val c = Clock(); val (ui, daemon) = twoProcesses(c, shared = true)
        daemon.onServiceCommand(AppConfig.MSG_STATE_STOP); c.now += 10_000      // обрыв ровно в 10 с после остановки: неотличим от остановки — как и в 1.5.2
        assertEquals("user_disconnect", decide(ui))
    }

    @Test
    fun on_realDropIsNotHiddenByAnOtherUsersStopFromTheOtherReasonFamily() {
        val c = Clock(); val (ui, daemon) = twoProcesses(c, shared = true)
        daemon.onServiceCommand(AppConfig.MSG_STATE_RESTART); c.now += 3_000
        // перезапуск глушит «обрыв сессии», но отказ подключения (NO_TRAFFIC/TUNNEL_TIMEOUT) после перезапуска остаётся видимым
        for (r in listOf(ScTelemetryGate.NO_TRAFFIC, ScTelemetryGate.TUNNEL_TIMEOUT)) {
            assertNull(ScTelemetryGate.decide(r, true, ui.secSinceWake(), ui.secSinceStop(false), Double.POSITIVE_INFINITY), r)
        }
    }

    @Test
    fun on_concurrentWritersAndReader_neverThrow_andEndWithTheLatestMark() {
        val common = Shared(); val c = Clock()
        val a = ScStopMarks(CombinedMarkStore(MemoryMarkStore(), common), c::read)
        val b = ScStopMarks(CombinedMarkStore(MemoryMarkStore(), common), c::read)
        val errors = java.util.concurrent.atomic.AtomicInteger()
        val threads = (1..8).map { i -> Thread { repeat(500) { runCatching { if (i % 2 == 0) a.onServiceCommand(AppConfig.MSG_STATE_STOP) else b.secSinceStop(true) }.onFailure { errors.incrementAndGet() } } } }
        threads.forEach { it.start() }; threads.forEach { it.join() }
        assertEquals(0, errors.get())
        assertEquals(0.0, b.secSinceStop(false))
    }
}
