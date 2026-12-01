package com.v2ray.ang.handler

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
}
