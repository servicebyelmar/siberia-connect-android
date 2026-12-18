package com.v2ray.ang.ui.sc

/**
 * Отчёт о сбое обновления в бот поддержки: компактный payload для `?start=` (лимит Telegram — 64 символа
 * `[A-Za-z0-9_-]`) и ссылка на @SibirHelpBot. Чистые функции — проверяются юнит-тестом без Android.
 *
 * Формат: `upd_<установлено>_<предлагалось>_<код><f?>[_a<SDK>][_<модель>]`, например
 * `upd_807_810_Vf_a29_Redmi_Note_8`. Коды: N — сеть, C — битый файл/сумма, V — проверка пакета,
 * I — установщик, U — причина неизвестна. `f` — обновление обязательное.
 */
internal object ScUpdateReport {
    const val BOT = "SibirHelpBot"
    const val MAX_START = 64

    private val NOT_ALNUM = Regex("[^A-Za-z0-9]+")

    /** Модель устройства в алфавите payload: «Redmi Note 8» → «Redmi_Note_8». */
    fun cleanModel(raw: String): String = NOT_ALNUM.replace(raw.trim(), "_").trim('_')

    fun payload(
        installed: Int,
        target: Int,
        error: UpdateError?,
        forced: Boolean,
        sdk: Int,
        model: String,
    ): String {
        val code = when (error) {
            UpdateError.Network -> "N"
            UpdateError.Corrupt -> "C"
            UpdateError.Rejected -> "V"
            UpdateError.InstallerMissing -> "I"
            null -> "U"
        }
        val out = StringBuilder("upd_")
        out.append(installed.coerceAtLeast(0)).append('_').append(target.coerceAtLeast(0)).append('_').append(code)
        if (forced) out.append('f')
        if (sdk > 0) out.append("_a").append(sdk)
        val m = cleanModel(model)
        if (m.isNotEmpty()) out.append('_').append(m)
        return out.toString().take(MAX_START).trimEnd('_')
    }

    fun url(payload: String): String = "https://t.me/$BOT?start=$payload"
}
