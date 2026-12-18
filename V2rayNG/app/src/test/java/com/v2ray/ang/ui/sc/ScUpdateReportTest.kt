package com.v2ray.ang.ui.sc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Код сбоя обновления для поддержки: чистые функции без Android.
 * Важно: payload попадает в Telegram `?start=`, поэтому только [A-Za-z0-9_-] и не длиннее 64 символов.
 */
class ScUpdateReportTest {
    @Test
    fun payload_encodesEveryErrorReasonAndForcedFlag() {
        assertEquals("upd_796_797_N", ScUpdateReport.payload(796, 797, UpdateError.Network, false, 0, ""))
        assertEquals("upd_796_797_C", ScUpdateReport.payload(796, 797, UpdateError.Corrupt, false, 0, ""))
        assertEquals("upd_796_797_V", ScUpdateReport.payload(796, 797, UpdateError.Rejected, false, 0, ""))
        assertEquals("upd_796_797_I", ScUpdateReport.payload(796, 797, UpdateError.InstallerMissing, false, 0, ""))
        assertEquals("upd_796_797_U", ScUpdateReport.payload(796, 797, null, false, 0, ""))
        assertEquals("upd_806_807_Cf_a34", ScUpdateReport.payload(806, 807, UpdateError.Corrupt, true, 34, ""))
    }

    @Test
    fun payload_containsSanitizedModelAndFitsTelegramStartLimit() {
        val p = ScUpdateReport.payload(796, 797, UpdateError.Network, true, 34, "Redmi Note 8 / Pro")
        assertTrue(p.endsWith("_Redmi_Note_8_Pro"))
        assertFalse(p.endsWith("_"))
        assertTrue(p.length <= ScUpdateReport.MAX_START)

        val long = ScUpdateReport.payload(123456, 654321, UpdateError.InstallerMissing, true, 37, "Very Long Device Model ".repeat(20))
        assertTrue(long.length <= ScUpdateReport.MAX_START)
        assertFalse(long.endsWith("_"))
        assertTrue(long.matches(Regex("[A-Za-z0-9_-]+")))
    }

    @Test
    fun url_pointsToSupportBotWithEncodedPayload() {
        val p = ScUpdateReport.payload(1, 2, UpdateError.Network, false, 0, "")
        assertEquals("https://t.me/SibirHelpBot?start=upd_1_2_N", ScUpdateReport.url(p))
    }
}
