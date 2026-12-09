package com.v2ray.ang.ui.sc

import com.v2ray.ang.BuildConfig

/**
 * Адреса сервиса. В релизных сборках [BuildConfig.SVOI_TEST_BASE] пуст и всё идёт на боевые адреса, как раньше.
 * Тестовая сборка «Свои» (-PsvoiTestBase=http://host:port) целиком работает с изолированным сервером и не обращается к боевому.
 */
object ScEndpoints {
    /** Тестовый контур: условный контрольный адрес, который тестовые узлы перенаправляют на тестовый сервер (публичный адрес: у документационных диапазонов правила маршрутизации ядра отправляют трафик напрямую). */
    const val TEST_TUNNEL_HOST = "9.9.9.9:8099"

    val testBase: String get() = BuildConfig.SVOI_TEST_BASE.trim().trimEnd('/')
    val isTest: Boolean get() = testBase.isNotEmpty()

    fun apiV1(): String = if (isTest) "$testBase/app/api/v1/" else "https://${ScActivity.PRIMARY_HOST}/app/api/v1/"

    fun svoiTv(): String = apiV1() + "svoi/tv/"

    /** Контрольные адреса для проверки «в обход туннеля». */
    fun directCtl(): List<String> =
        if (isTest) listOf(apiV1() + "svoi/ctl")
        else listOf(ScActivity.PRIMARY_HOST, ScActivity.FALLBACK_HOST).filter { it.isNotBlank() }.map { "https://$it/app/api/v1/svoi/ctl" }

    /** Контрольные адреса для проверки через локальный SOCKS ядра. */
    fun tunnelCtl(): List<String> =
        if (isTest) listOf("http://$TEST_TUNNEL_HOST/app/api/v1/svoi/ctl") else directCtl()

    /** Тестовая подписка принимается замком только в тестовой сборке и только с адреса тестового сервера. */
    fun isTestSubUrl(url: String?): Boolean = isTest && !url.isNullOrBlank() && url.trim().startsWith("$testBase/") && !url.contains('@')
}
