package com.forgemind.app.ui.screens.settings

import com.forgemind.app.setup.BuiltInConnectionShortcuts
import org.junit.Assert.*
import org.junit.Test

class SettingsSearchCatalogTest {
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
