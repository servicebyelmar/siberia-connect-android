package com.v2ray.ang.handler

import com.tencent.mmkv.MMKV
import com.v2ray.ang.AppConfig
import java.util.concurrent.ConcurrentHashMap

/**
 * Метки времени для телеметрии «обрыв сессии» (SESSION_DROPPED): «пользователь/приложение остановило VPN», «приложение перезапускает ядро»,
 * «устройство проснулось». Нужны, чтобы штатное отключение не считалось сбоем.
 *
 * ПРОБЛЕМА 1.5.2: отчёт формирует UI-процесс, а отключают VPN и из процесса `:daemon` (ярлык «Стоп», «Переключить», плитка, виджет, Tasker) и
 * кнопкой «Стоп» в уведомлении (она шлёт команду прямо в службу). Метка хранилась в памяти ТОЛЬКО того процесса, где её поставили, поэтому UI
 * её не видел → ложный инцидент SESSION_DROPPED.
 * ИСПРАВЛЕНИЕ: метки лежат в хранилище, общем для процессов (MMKV, режим MULTI_PROCESS — им уже пользуется всё приложение), и ставятся в службе
 * в единственном месте, через которое проходят ВСЕ остановки (приём команды MSG_STATE_STOP / MSG_STATE_RESTART).
 *
 * Принципы безопасности:
 *  - любая ошибка хранилища = «метки нет» (отчёт о сбое уйдёт, как в 1.5.2): настоящий сбой не скрывается;
 *  - метка «из будущего» (часы переведены назад) не глушит отчёты вечно;
 *  - чтение берёт максимум из памяти процесса и общего хранилища: внутри одного процесса поведение не хуже прежнего.
 */
interface MarkStore {
    /** Время метки, мс от эпохи; 0 — метки не было. */
    fun get(key: String): Long
    fun put(key: String, value: Long)
}

/** Память одного процесса (как было в 1.5.2). */
class MemoryMarkStore : MarkStore {
    private val m = ConcurrentHashMap<String, Long>()
    override fun get(key: String): Long = m[key] ?: 0L
    override fun put(key: String, value: Long) { m[key] = value }
}

/** Общее для процессов хранилище (MMKV, MULTI_PROCESS_MODE). Любая ошибка (например, MMKV не инициализирован) — «метки нет». */
class MmkvMarkStore : MarkStore {
    private val kv by lazy { MMKV.mmkvWithID("sc_stop_marks", MMKV.MULTI_PROCESS_MODE) }
    override fun get(key: String): Long = runCatching { kv.decodeLong(key, 0L) }.getOrDefault(0L)
    override fun put(key: String, value: Long) { runCatching { kv.encode(key, value) } }
}

/** Пишет и в память, и в общее хранилище; читает максимум. */
class CombinedMarkStore(private val local: MarkStore, private val shared: MarkStore) : MarkStore {
    override fun get(key: String): Long = maxOf(runCatching { local.get(key) }.getOrDefault(0L), runCatching { shared.get(key) }.getOrDefault(0L))
    override fun put(key: String, value: Long) { runCatching { local.put(key, value) }; runCatching { shared.put(key, value) } }
}

class ScStopMarks(private val store: MarkStore, private val clock: () -> Long = { System.currentTimeMillis() }) {
    companion object {
        const val K_WAKE = "wake"
        const val K_USER_STOP = "user_stop"
        const val K_RESTART = "restart"
        /** Метка может опережать наши часы на миллисекунды между процессами; больше — не доверяем. */
        const val FUTURE_TOLERANCE_MS = 2_000L
    }

    /**
     * Команда, пришедшая в службу (процесс :daemon). Намеренными считаются только остановка и перезапуск; остальные команды и все «не по команде»
     * остановки (падение службы, убийство процесса системой, отзыв разрешения VPN) метку НЕ ставят — такие обрывы по-прежнему попадут в отчёт.
     */
    fun onServiceCommand(command: Int) {
        when (command) {
            AppConfig.MSG_STATE_STOP -> noteUserStop()
            AppConfig.MSG_STATE_RESTART -> noteAppRestart()
        }
    }

    fun noteWake() = put(K_WAKE)
    fun noteUserStop() = put(K_USER_STOP)
    fun noteAppRestart() = put(K_RESTART)

    private fun put(key: String) { runCatching { store.put(key, clock()) } }

    /** Секунд с метки; +∞ — метки не было, она недостоверна (из будущего) или хранилище не ответило. */
    fun secSince(key: String): Double {
        val t = runCatching { store.get(key) }.getOrDefault(0L)
        val now = clock()
        return when {
            t <= 0L -> Double.POSITIVE_INFINITY
            t > now + FUTURE_TOLERANCE_MS -> Double.POSITIVE_INFINITY
            else -> maxOf(0L, now - t) / 1000.0
        }
    }

    fun secSinceWake(): Double = secSince(K_WAKE)

    /**
     * Сколько секунд «тишины» после остановки: для отчёта «обрыв сессии» — после остановки пользователем ИЛИ перезапуска ядра приложением
     * (меньшее из двух); для остальных причин — только после остановки пользователем. Как в 1.5.2.
     */
    fun secSinceStop(forSessionDrop: Boolean): Double =
        if (forSessionDrop) minOf(secSince(K_USER_STOP), secSince(K_RESTART)) else secSince(K_USER_STOP)
}

/** Единые метки приложения: в каждом процессе свой экземпляр, но данные общие через MMKV. */
object ScStopMarksHolder {
    val marks: ScStopMarks by lazy { ScStopMarks(CombinedMarkStore(MemoryMarkStore(), MmkvMarkStore())) }
}
