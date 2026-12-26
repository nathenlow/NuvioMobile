package com.nuvio.app.features.settings

import kotlin.test.Test
import kotlin.test.assertEquals

class AppLanguageSystemTagTest {
    @Test
    fun systemTagsMapToTheAppsLanguages() {
        assertEquals(AppLanguage.DEVICE, AppLanguage.fromSystemTag(null))
        assertEquals(AppLanguage.DEVICE, AppLanguage.fromSystemTag(""))
        assertEquals(AppLanguage.PORTUGUESE_BRAZIL, AppLanguage.fromSystemTag("pt-BR"))
        assertEquals(AppLanguage.CHINESE_TRADITIONAL, AppLanguage.fromSystemTag("zh-Hant-HK"))
        assertEquals(AppLanguage.CHINESE_TRADITIONAL, AppLanguage.fromSystemTag("zh_TW"))
        assertEquals(AppLanguage.HEBREW, AppLanguage.fromSystemTag("iw"))
        assertEquals(AppLanguage.NORWEGIAN, AppLanguage.fromSystemTag("nn-NO"))
    }
}
