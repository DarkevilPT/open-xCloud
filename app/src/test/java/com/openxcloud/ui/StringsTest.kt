package com.openxcloud.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class StringsTest {

    @Test
    fun everyOfferedLanguageIsComplete() {
        assertEquals(AppLanguage.entries.size, Strings.tags().size)
        AppLanguage.entries.forEach { language ->
            assertEquals(emptyList<String>(), Strings.missing(language.tag))
        }
    }

    @Test
    fun stringsNeverFallBackToEnglishMidScreen() {
        val french = Strings.of(AppLanguage.FRENCH)
        assertEquals("Tous les jeux cloud", french("library.all"))
        assertEquals("Réglages", french("settings"))
        val japanese = Strings.of(AppLanguage.JAPANESE)
        assertEquals("すべてのクラウドゲーム", japanese("library.all"))
    }

    @Test
    fun theDeviceLocalePicksItsOwnLanguage() {
        assertEquals(AppLanguage.PORTUGUESE_BRAZIL, AppLanguage.fromLocale(Locale.forLanguageTag("pt-BR")))
        assertEquals(AppLanguage.PORTUGUESE_PORTUGAL, AppLanguage.fromLocale(Locale.forLanguageTag("pt-PT")))
        assertEquals(AppLanguage.SPANISH_MEXICO, AppLanguage.fromLocale(Locale.forLanguageTag("es-MX")))
        assertEquals(AppLanguage.SPANISH_SPAIN, AppLanguage.fromLocale(Locale.forLanguageTag("es-ES")))
        assertEquals(AppLanguage.CHINESE_TRADITIONAL, AppLanguage.fromLocale(Locale.forLanguageTag("zh-TW")))
        assertEquals(AppLanguage.CHINESE_SIMPLIFIED, AppLanguage.fromLocale(Locale.forLanguageTag("zh-CN")))
        assertEquals(AppLanguage.ENGLISH, AppLanguage.fromLocale(Locale.forLanguageTag("en-GB")))
    }
}
