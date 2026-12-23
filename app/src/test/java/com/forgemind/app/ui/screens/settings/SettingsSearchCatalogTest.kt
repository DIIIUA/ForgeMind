package com.forgemind.app.ui.screens.settings

import com.forgemind.app.setup.BuiltInConnectionShortcuts
import org.junit.Assert.*
import org.junit.Test

class SettingsSearchCatalogTest {
    @Test
    fun findsExistingSpeechOptionsByTheirVisibleNamesAndTechnicalFormats() {
        val queries = mapOf(
            "поток звука" to "voice_audio_stream", "pcm16" to "voice_audio_stream",
            "частота моно" to "voice_audio_stream", "base64" to "voice_audio_stream",
            "метки слов" to "voice_word_timings", "word timestamps" to "voice_word_timings",
            "cloudflare" to "voice_connections", "каталог голоса" to "voice_connections",
            "без рук" to "voice_hands_free", "live context" to "voice_hands_free"
        )
        for (play in listOf(false, true)) for ((query, id) in queries) {
            val match = SettingsSearchCatalog.search(query, isPlayStoreBuild = play).firstOrNull { it.id == id }
            assertNotNull(query, match)
            assertEquals(SettingsSearchActionType.OPEN_TAB, match!!.actionType)
            assertEquals("VOICE", match.target)
        }
    }

    @Test
    fun findsDeepParametersInRussianAndEnglish() {
        val proxyHits = SettingsSearchCatalog.search("прокси", isPlayStoreBuild = false)
        assertTrue(proxyHits.any { it.id == "provider_proxy" })

        val portHits = SettingsSearchCatalog.search("8765", isPlayStoreBuild = false)
        assertTrue(portHits.any { it.id == "mcp_host" })

        val hyperOsHits = SettingsSearchCatalog.search("hyperos", isPlayStoreBuild = true)
        assertTrue(hyperOsHits.any { it.id == "permissions_recovery" })

        val shortcutHits = SettingsSearchCatalog.search("переподключить стек", isPlayStoreBuild = true)
        assertTrue(shortcutHits.any {
            it.actionType == SettingsSearchActionType.RUN_SHORTCUT &&
                it.target == BuiltInConnectionShortcuts.ID_ALL_STACK
        })
    }

    @Test
    fun hidesDirectLicenseEntryInPlayStoreBuild() {
        val directHits = SettingsSearchCatalog.search("sf1", isPlayStoreBuild = false)
        assertTrue(directHits.any { it.id == "license_sf1" })

        val playHits = SettingsSearchCatalog.search("sf1", isPlayStoreBuild = true)
        assertTrue(playHits.none { it.id == "license_sf1" })
    }
}
