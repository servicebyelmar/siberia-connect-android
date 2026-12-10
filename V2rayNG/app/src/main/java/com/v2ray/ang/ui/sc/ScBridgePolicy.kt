package com.v2ray.ang.ui.sc

/**
 * Правила доступа к JS-мосту `SCNative`.
 *
 * Мост привязан к WebView целиком, поэтому url верхнего уровня — единственное, что приложение
 * может проверить без правки страниц кабинета. Правила вынесены из Activity ради тестов.
 */
object ScBridgePolicy {
    /** Сколько миллисекунд после касания экрана разрешено читать буфер обмена. */
    const val PASTE_TOUCH_WINDOW_MS = 10_000L

    /** Страница верхнего уровня — наш кабинет? */
    fun isTrustedPage(url: String?, allowedAuthorities: Collection<String>): Boolean =
        !url.isNullOrBlank() && allowedAuthorities.any { url.startsWith("https://$it/") }

    /** Буфер обмена читаем только сразу после касания — не по таймеру страницы. */
    fun pasteAllowed(lastTouchAt: Long, now: Long): Boolean =
        lastTouchAt > 0 && now >= lastTouchAt && now - lastTouchAt <= PASTE_TOUCH_WINDOW_MS
}
