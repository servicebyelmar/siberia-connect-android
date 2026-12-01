package com.v2ray.ang.handler

import com.v2ray.ang.AppConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

/**
 * Подлинность команд (ScCommandAuth): посторонние приложения не могут ни управлять VPN, ни подделывать состояние.
 * «Два процесса» = два экземпляра CommandAuth над ОДНИМ общим хранилищем (как MMKV).
 */
class ScCommandAuthTest {
    private class SharedStore : SecretStore {
        @Volatile var value: String? = null
        val creations = AtomicInteger()
        @Synchronized override fun getOrCreate(create: () -> String): String {      // атомарно, как под блокировкой MMKV
            value?.let { return it }
            creations.incrementAndGet(); return create().also { value = it }
        }
    }
    private class BrokenStore : SecretStore { override fun getOrCreate(create: () -> String): String = throw IllegalStateException("MMKV недоступен") }
    private class FlakyStore(val real: SecretStore) : SecretStore {
        @Volatile var broken = true
        override fun getOrCreate(create: () -> String) = if (broken) throw IllegalStateException("временный сбой") else real.getOrCreate(create)
    }

    private fun auth(store: SecretStore = SharedStore()) = CommandAuth(store)

    // ─────────── подлинность ───────────
    @Test
    fun correctSecret_isAccepted() { val a = auth(); assertTrue(a.verify(a.secret())) }

    @Test
    fun missingOrEmptyOrWrong_areRejected() {
        val a = auth(); val s = a.secret()!!
        for (bad in listOf(null, "", " ", s.dropLast(1), s + "0", s.uppercase(), " $s", "$s ", s.reversed(), "0".repeat(32), "f".repeat(32), "x".repeat(10_000)))
            assertFalse(a.verify(bad), "должна отклоняться: ${bad?.take(12)}")
    }

    @Test
    fun attackerGuesses_areRejected() {
        val a = auth()
        for (guess in listOf(CommandAuth.EXTRA, AppConfig.ANG_PACKAGE, AppConfig.TASKER_DEFAULT_GUID, "key", "4", "true", "admin", "0123456789abcdef0123456789abcdef"))
            assertFalse(a.verify(guess), "угадывание: $guess")
    }

    @Test
    fun secretFromAnotherInstall_isRejected() {
        val mine = auth(); val other = auth()          // у каждой установки свой секрет
        assertNotEquals(mine.secret(), other.secret())
        assertFalse(mine.verify(other.secret()))
    }

    @Test
    fun secrets_are128bitHex_andUnique() {
        val seen = HashSet<String>(); repeat(10_000) { seen.add(CommandAuth.randomSecret()) }
        assertEquals(10_000, seen.size)
        assertTrue(seen.all { it.length == 32 && it.all { c -> c in "0123456789abcdef" } })
        assertTrue(seen.map { it.first() }.toSet().size > 8)       // не вырожденное распределение
    }

    // ─────────── два процесса ───────────
    @Test
    fun stampFromOneProcess_isVerifiedInTheOther() {
        val store = SharedStore(); val ui = auth(store); val daemon = auth(store)
        assertEquals(ui.secret(), daemon.secret())
        assertTrue(daemon.verify(ui.secret()))
    }

    @Test
    fun concurrentFirstStart_createsExactlyOneSecret() {
        val store = SharedStore(); val start = CountDownLatch(1); val got = ConcurrentHashMap<Int, String>()
        val ts = (1..16).map { i -> Thread { start.await(); got[i] = auth(store).secret()!! } }
        ts.forEach { it.start() }; start.countDown(); ts.forEach { it.join() }
        assertEquals(1, store.creations.get())
        assertEquals(1, got.values.toSet().size)
    }

    // ─────────── сбой хранилища ───────────
    @Test
    fun brokenStore_failsOpen_soTheUserCanAlwaysStopTheVpn_andNeverThrows() {
        val a = auth(BrokenStore())
        assertNull(a.secret())
        assertTrue(a.verify(null)); assertTrue(a.verify("что угодно"))      // осознанный компромисс (см. описание ScCommandAuth)
    }

    @Test
    fun afterStoreRecovers_enforcementReturns() {
        val flaky = FlakyStore(SharedStore()); val a = auth(flaky)
        assertTrue(a.verify("x"))                      // пока хранилище сломано — принимаем
        flaky.broken = false
        val s = a.secret()!!
        assertFalse(a.verify("x")); assertTrue(a.verify(s))
    }

    // ─────────── то, что реально исполняется в службе ───────────
    private fun fixture(): Triple<CommandAuth, ScStopMarks, Long> {
        var now = 1_000_000_000L; return Triple(auth(), ScStopMarks(MemoryMarkStore(), { now }), now)
    }

    @Test
    fun unauthenticatedStop_isRejected_andSetsNoMark() {
        val (a, marks, _) = fixture()
        for (cmd in listOf(AppConfig.MSG_STATE_STOP, AppConfig.MSG_STATE_RESTART, AppConfig.MSG_STATE_START, AppConfig.MSG_REGISTER_CLIENT)) {
            assertFalse(ScServiceCommands.accept(null, cmd, a, marks), "команда $cmd без секрета")
            assertFalse(ScServiceCommands.accept("чужой", cmd, a, marks), "команда $cmd с чужим секретом")
        }
        assertEquals(Double.POSITIVE_INFINITY, marks.secSinceStop(true))        // посторонний не смог подавить отчёт о сбое
    }

    @Test
    fun authenticatedStopAndRestart_areAccepted_andMarked() {
        val (a, marks, _) = fixture()
        assertTrue(ScServiceCommands.accept(a.secret(), AppConfig.MSG_STATE_STOP, a, marks))
        assertTrue(marks.secSinceStop(false) < 1.0)
        val (a2, marks2, _) = fixture()
        assertTrue(ScServiceCommands.accept(a2.secret(), AppConfig.MSG_STATE_RESTART, a2, marks2))
        assertTrue(marks2.secSinceStop(true) < 1.0 && marks2.secSinceStop(false).isInfinite())
    }

    @Test
    fun authenticatedNonStopCommands_areAccepted_butMarkNothing() {
        val (a, marks, _) = fixture()
        for (cmd in listOf(AppConfig.MSG_REGISTER_CLIENT, AppConfig.MSG_STATE_START, AppConfig.MSG_MEASURE_DELAY)) assertTrue(ScServiceCommands.accept(a.secret(), cmd, a, marks))
        assertTrue(marks.secSinceStop(true).isInfinite())
    }
}
