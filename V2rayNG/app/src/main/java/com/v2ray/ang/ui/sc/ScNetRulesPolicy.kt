package com.v2ray.ang.ui.sc

/**
 * «Живые правила» и «карта сети» — чистая логика (без Android, покрыта юнит-тестами).
 * Сетевая часть и хранение — handler/ScNetRules.kt. Всё это работает только за флагом BuildConfig.NETRULES.
 *
 * Принцип: сервер лишь уточняет то, что приложение умеет само. Любая ошибка, недоступность сервера или подозрительный ответ
 * приводят к одному — приложение остаётся на зашитых списках и прежних алгоритмах.
 */
object ScNetRulesPolicy {
    private val DOMAIN = Regex("^[a-z0-9](?:[a-z0-9-]{0,62}\\.)*[a-z0-9-]{1,63}$")
    private val PACKAGE = Regex("^[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)+$")
    private const val MAX_ITEMS = 2000
    private const val MAX_LEN = 120

    /** Свежие правила не должны быть заметно короче зашитых: это защита от ошибки при редактировании на сервере. */
    private const val MIN_PERCENT_OF_BUILTIN = 40

    data class Rules(val domains: List<String>, val directApps: Set<String>, val needVpn: Set<String>)

    /** Удалённые выключатели функций (рубильник «выключить у всех»). */
    data class Flags(val rules: Boolean = true, val probe: Boolean = true, val advice: Boolean = true)

    /** Совет сервера по текущему оператору: «хост:порт» узлов. */
    data class Advice(val best: Set<String>, val avoid: Set<String>)

    data class Probe(val host: String, val port: Int, val ok: Boolean, val ms: Long)

    /** Функция работает, только если включена в сборке и сервер её не выключил (нет данных от сервера — считаем включённой). */
    fun on(local: Boolean, remote: Boolean?): Boolean = local && remote != false

    fun cleanDomains(raw: List<String>): List<String> =
        raw.asSequence().map { it.trim().lowercase().trimStart('.') }
            .filter { it.length <= MAX_LEN && DOMAIN.matches(it) }.distinct().take(MAX_ITEMS).toList()

    fun cleanPackages(raw: List<String>): Set<String> =
        raw.asSequence().map { it.trim() }.filter { it.length <= MAX_LEN && PACKAGE.matches(it) }
            .distinct().take(MAX_ITEMS).toCollection(LinkedHashSet())

    /** Принимать ли полученные правила. Пустые, противоречивые или слишком короткие — нет. */
    fun accept(rules: Rules, builtinDirect: Int, builtinNeedVpn: Int): Boolean {
        if (rules.directApps.isEmpty() || rules.needVpn.isEmpty()) return false
        if (rules.directApps.any { it in rules.needVpn }) return false
        return rules.directApps.size * 100 >= builtinDirect * MIN_PERCENT_OF_BUILTIN &&
            rules.needVpn.size * 100 >= builtinNeedVpn * MIN_PERCENT_OF_BUILTIN
    }

    /** Итоговый список: серверный, если он принят, иначе зашитый. */
    fun effective(builtin: Set<String>, remote: Set<String>?): Set<String> = remote ?: builtin

    /** Правило движка «эти домены напрямую» (xray: domain:example.ru = сам домен и поддомены). null — добавлять нечего. */
    fun domainRule(domains: List<String>): String? {
        if (domains.isEmpty()) return null
        val list = domains.joinToString(",") { "\"domain:$it\"" }
        return """{"remarks":"Remote RU domains","outboundTag":"direct","domain":[$list]}"""
    }

    /** Добавляет правило доменов в конец JSON-массива правил; при любой странности возвращает исходный JSON без изменений. */
    fun withDomainRule(baseJson: String, domains: List<String>): String {
        val rule = domainRule(domains) ?: return baseJson
        val end = baseJson.lastIndexOf(']')
        if (end < 0 || baseJson.indexOf('[') < 0 || baseJson.indexOf('[') > end) return baseJson
        val head = baseJson.substring(0, end).trimEnd()
        if (!head.endsWith("}")) return baseJson
        return head + ",\n" + rule + "\n]"
    }

    /** Короткая отметка набора доменов — чтобы понять, что правила движка надо переписать. Пустой набор → "". */
    fun domainsMark(domains: List<String>): String =
        if (domains.isEmpty()) "" else Integer.toHexString(domains.sorted().joinToString("|").hashCode()) + "." + domains.size

    /**
     * Мобильная ли сеть. Если есть и Wi-Fi/Ethernet, и мобильная передача (телефон подключён к обоим), система по умолчанию ведёт
     * трафик по Wi-Fi/Ethernet, поэтому и замеры, и совет относятся к ней, а не к мобильной сети.
     */
    fun isMobile(hasCellular: Boolean, hasWifiOrEthernet: Boolean): Boolean = hasCellular && !hasWifiOrEthernet

    fun hostPort(host: String?, port: String?): String? {
        val h = host?.trim()?.lowercase().orEmpty()
        val p = port?.trim()?.toIntOrNull()
        return if (h.isEmpty() || p == null || p !in 1..65535) null else "$h:$p"
    }

    /** Порядок при выборе узла: 0 — советуют, 1 — нет мнения (и всегда, если советов нет), 2 — не советуют. */
    fun adviceRank(hp: String?, advice: Advice?): Int = when {
        advice == null || hp == null -> 1
        hp in advice.avoid -> 2
        hp in advice.best -> 0
        else -> 1
    }

    /**
     * Замеры для отправки. Берём только завершённые измерения: null — замер не успел завершиться (не считаем ни успехом, ни сбоем),
     * иначе была бы ложная «авария». Результат > 0 — узел ответил (мс), ≤ 0 — не ответил. Не больше 8 записей (лимит сервера).
     */
    fun buildProbes(items: List<Triple<String?, String?, Long?>>): List<Probe> =
        items.mapNotNull { (host, port, ms) ->
            val hp = hostPort(host, port) ?: return@mapNotNull null
            if (ms == null) return@mapNotNull null
            val i = hp.lastIndexOf(':')
            Probe(hp.substring(0, i), hp.substring(i + 1).toInt(), ms > 0, if (ms > 0) ms.coerceAtMost(30_000L) else 0L)
        }.take(8)

    /** Не чаще раза в [minGapMs] (по умолчанию 10 минут): ни нагрузки на сервер, ни расхода батареи. */
    fun shouldSend(lastAt: Long, now: Long, minGapMs: Long = 10 * 60_000L): Boolean = now < lastAt || now - lastAt >= minGapMs

    fun fresh(at: Long, now: Long, ttlMs: Long = 15 * 60_000L): Boolean = at > 0 && now >= at && now - at < ttlMs
}
