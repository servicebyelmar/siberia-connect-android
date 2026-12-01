package com.v2ray.ang.handler

import android.content.Intent
import com.tencent.mmkv.MMKV
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Подлинность внутренних команд (SECURITY: управление VPN посторонними приложениями).
 *
 * ПРОБЛЕМА 1.2.4…1.5.2: приёмник команд службы (`<пакет>.action.service`) и приёмник состояния UI (`<пакет>.action.activity`) регистрируются как
 * RECEIVER_EXPORTED на Android 13+ (Utils.receiverFlags), а отправитель и содержимое не проверялись. Любое установленное приложение могло послать
 * команду остановки/перезапуска VPN или поддельное состояние. Отдельно были открыты TaskerReceiver и WidgetProvider (экспорт без разрешений).
 *
 * РЕШЕНИЕ: у каждой установки есть секрет (128 бит, SecureRandom), лежащий в приватном хранилище приложения (MMKV, общий для процессов).
 * Все внутренние отправители ставят его в команду (`messageIntent()`, кнопки уведомления); все приёмники отбрасывают команды без верного секрета.
 * Работает одинаково на Android 13–16 и не зависит от флагов экспорта, поэтому штатная доставка ярлыков, плитки, виджета и уведомлений не меняется.
 * Секрет не уходит наружу: все отправители указывают `package` (адресная рассылка только внутри приложения).
 *
 * ОТКАЗОУСТОЙЧИВОСТЬ: если секрет прочитать/создать невозможно (хранилище сломано), команда ПРИНИМАЕТСЯ (как в 1.5.2) — иначе пользователь не смог бы
 * выключить VPN. Это сознательный компромисс: безопасность при сбое хранилища не хуже прежней, управляемость не теряется.
 */
interface SecretStore {
    /** Общий секрет; если его нет — создаёт через [create] атомарно между процессами. Бросает исключение при сбое хранилища. */
    fun getOrCreate(create: () -> String): String
}

/**
 * Секрет в MMKV (общий для процессов UI и :daemon). Создание — под блокировкой файла ОС ([lockFile], работает между процессами) и с принудительной
 * проверкой изменений MMKV внутри блокировки. ПОЧЕМУ НЕ ТОЛЬКО kv.lock(): на ядре MMKV 1.3.17 при настоящей параллельности (16 процессов на 2 ядрах)
 * одного kv.lock() не хватило — в 2 запусках из 60 появились два разных секрета; с блокировкой файла ОС — 0 из 60 (mmkv_native_proof/).
 */
class MmkvSecretStore(private val lockFile: java.io.File) : SecretStore {
    private val kv by lazy { MMKV.mmkvWithID("sc_cmd_auth", MMKV.MULTI_PROCESS_MODE) }
    private val inProcess = Any()

    private fun readValid(): String? = kv.decodeString(KEY)?.takeIf { it.length == SECRET_LEN }

    override fun getOrCreate(create: () -> String): String {
        readValid()?.let { return it }                                  // быстрый путь: секрет уже есть
        synchronized(inProcess) {                                       // Java-блокировка файла не защищает потоки одного процесса
            java.io.RandomAccessFile(lockFile, "rw").use { raf ->
                raf.channel.lock().use {                                // эксклюзивная блокировка файла ОС между процессами
                    kv.checkContentChangedByOuterProcess()              // увидеть запись, сделанную другим процессом, пока мы ждали
                    readValid()?.let { return it }
                    val s = create()
                    kv.encode(KEY, s)
                    return s
                }
            }
        }
    }

    companion object { const val KEY = "secret"; const val SECRET_LEN = 32 }
}

/** Пока процесс не инициализирован (до Application.onCreate): хранилище недоступно → отказоустойчивый режим (команды принимаются). */
private object UninitializedStore : SecretStore {
    override fun getOrCreate(create: () -> String): String = throw IllegalStateException("ScCommandAuth не инициализирован")
}

class CommandAuth(private val store: SecretStore, private val generate: () -> String = ::randomSecret) {
    companion object {
        const val EXTRA = "sc_auth"
        const val SECRET_LEN = 32      // 32 шестнадцатеричных символа = 128 бит
        fun randomSecret(): String {
            val b = ByteArray(SECRET_LEN / 2)
            SecureRandom().nextBytes(b)
            return b.joinToString("") { "%02x".format(it) }
        }
    }

    /** Секрет установки или null, если хранилище недоступно. Не кэшируется: все процессы всегда видят актуальное значение. */
    fun secret(): String? = runCatching { store.getOrCreate(generate) }.getOrNull()

    /** Верна ли команда. Сравнение за постоянное время; отсутствие/пустота/неверная длина/чужое значение — отказ. */
    fun verify(candidate: String?): Boolean {
        val expected = secret() ?: return true          // отказоустойчивость: хранилище мертво → команда принимается (см. описание)
        if (candidate.isNullOrEmpty()) return false
        return MessageDigest.isEqual(expected.toByteArray(Charsets.UTF_8), candidate.toByteArray(Charsets.UTF_8))
    }

    fun stamp(intent: Intent): Intent {
        secret()?.let { intent.putExtra(EXTRA, it) }
        return intent
    }

    fun isAuthentic(intent: Intent?): Boolean = verify(intent?.getStringExtra(EXTRA))
}

/**
 * Что делает приёмник команд службы: сначала подлинность, и ТОЛЬКО потом метка остановки/перезапуска (чтобы посторонний не мог ни остановить VPN,
 * ни подавить отчёт о сбое). Вынесено в чистую функцию, чтобы тест проверял тот же код, что исполняется в службе.
 * Возвращает true, если команду надо обработать дальше.
 */
object ScServiceCommands {
    /** Что делать с входящим сообщением приёмника службы. */
    enum class Decision { REJECT, COMMAND, SYSTEM_EVENT }

    /** Защищённые системные рассылки (их не может отправить приложение), на которые приёмник службы тоже подписан: экран включён/выключен/разблокирован. */
    private val SYSTEM_ACTIONS = setOf("android.intent.action.SCREEN_ON", "android.intent.action.SCREEN_OFF", "android.intent.action.USER_PRESENT")

    /**
     * Единое решение для приёмника службы: команда приложения (действие [serviceAction]) принимается ТОЛЬКО с верным секретом;
     * системные события экрана секрета не несут и проходят как раньше; всё прочее отбрасывается.
     */
    fun classify(action: String?, candidate: String?, key: Int?, auth: CommandAuth, marks: ScStopMarks, serviceAction: String): Decision = when {
        action == serviceAction -> if (accept(candidate, key, auth, marks)) Decision.COMMAND else Decision.REJECT
        action in SYSTEM_ACTIONS -> Decision.SYSTEM_EVENT
        else -> Decision.REJECT
    }

    /** Ключ команды, который разрешено исполнять: только у принятой команды приложения; у системных событий и отклонённых — никакого. */
    fun commandKey(decision: Decision, key: Int?): Int? = if (decision == Decision.COMMAND) key else null

    fun accept(candidate: String?, key: Int?, auth: CommandAuth, marks: ScStopMarks): Boolean {
        if (!auth.verify(candidate)) return false
        key?.let { marks.onServiceCommand(it) }
        return true
    }
}

/** Единый экземпляр приложения (хранилище общее для процессов UI и :daemon). */
object ScCommandAuth {
    @Volatile internal var auth: CommandAuth = CommandAuth(UninitializedStore)      // подмена — только в тестах

    /** Вызывать при старте КАЖДОГО процесса (AngApplication.onCreate, после MMKV): подключает хранилище и создаёт секрет до первой команды. */
    fun init(context: android.content.Context) {
        auth = CommandAuth(MmkvSecretStore(java.io.File(context.filesDir, "sc_cmd_auth.lock")))
        auth.secret()
    }
    fun ensure() { auth.secret() }
    fun stamp(intent: Intent): Intent = auth.stamp(intent)
    fun isAuthentic(intent: Intent?): Boolean = auth.isAuthentic(intent)
}
