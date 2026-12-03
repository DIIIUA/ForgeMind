package com.forgemind.app.setup

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ConnectionShortcutOrchestratorTest {
    @Test
    fun compositeShortcutRunsAllTargetsInOrderEvenWhenOneFails() = runTest {
        val calls = mutableListOf<ConnectionTarget>()
        val runner = ConnectionShortcutRunner(
            executor = object : ConnectionTargetExecutor {
                override suspend fun inspect(target: ConnectionTarget) =
                    ConnectionNodeDiagnostic(target, ConnectionNodeStatus.UNCONFIGURED, "idle")

                override suspend fun reconnect(target: ConnectionTarget): ConnectionNodeDiagnostic {
                    calls += target
                    return when (target) {
                        ConnectionTarget.TERMUX_HELPER -> ConnectionNodeDiagnostic(target, ConnectionNodeStatus.OK, "helper awake")
                        ConnectionTarget.MCP_CLIENTS -> error("timeout 8780")
                        ConnectionTarget.MCP_HOST -> ConnectionNodeDiagnostic(target, ConnectionNodeStatus.OK, "8765 ok")
                        else -> ConnectionNodeDiagnostic(target, ConnectionNodeStatus.NEEDS_ATTENTION, "check")
                    }
                }
            },
            clockMs = { 1000L }
        )

        val shortcut = BuiltInConnectionShortcuts.ALL.first { it.id == BuiltInConnectionShortcuts.ID_CODING_TERMUX }
        val result = runner.runShortcut(shortcut)

        assertEquals(
            listOf(
                ConnectionTarget.TERMUX_HELPER,
                ConnectionTarget.SSH_PROFILES,
                ConnectionTarget.MCP_HOST,
                ConnectionTarget.MCP_CLIENTS,
                ConnectionTarget.SAF_STORAGE
            ),
            calls
        )
        assertFalse(result.isRunning)
        assertEquals(ConnectionNodeStatus.OK, result.diagnostics[ConnectionTarget.TERMUX_HELPER]?.status)
        assertEquals(ConnectionNodeStatus.OK, result.diagnostics[ConnectionTarget.MCP_HOST]?.status)
        assertEquals(ConnectionNodeStatus.ERROR, result.diagnostics[ConnectionTarget.MCP_CLIENTS]?.status)
        assertEquals("timeout 8780", result.diagnostics[ConnectionTarget.MCP_CLIENTS]?.detail)
        assertEquals(2, result.okCount)
        assertEquals(3, result.problemCount)
    }

    @Test
    fun singleTargetReconnectUpdatesOnlySelectedNode() = runTest {
        val runner = ConnectionShortcutRunner(
            executor = object : ConnectionTargetExecutor {
                override suspend fun inspect(target: ConnectionTarget) =
                    ConnectionNodeDiagnostic(target, ConnectionNodeStatus.NEEDS_ATTENTION, "stopped")

                override suspend fun reconnect(target: ConnectionTarget) =
                    ConnectionNodeDiagnostic(target, ConnectionNodeStatus.OK, "reconnected ${target.name}")
            }
        )

        runner.inspectTargets(listOf(ConnectionTarget.TERMUX_HELPER, ConnectionTarget.SSH_PROFILES))
        val diag = runner.reconnectSingle(ConnectionTarget.TERMUX_HELPER)

        assertEquals(ConnectionNodeStatus.OK, diag.status)
        assertEquals(ConnectionNodeStatus.OK, runner.state.value.diagnostics[ConnectionTarget.TERMUX_HELPER]?.status)
        assertEquals(ConnectionNodeStatus.NEEDS_ATTENTION, runner.state.value.diagnostics[ConnectionTarget.SSH_PROFILES]?.status)
    }

    @Test
    fun defaultTermuxPlaceholderExcludedWhenTermuxHelperIsUsedOrUsernameIsBlank() {
        val defaultPlaceholder = com.forgemind.app.data.db.SshProfileEntity(
            id = "default_termux",
            name = "Termux",
            host = "127.0.0.1",
            port = 2222,
            username = "",
            enabled = true,
            isDefault = true
        )
        val remoteServer = com.forgemind.app.data.db.SshProfileEntity(
            id = "homelab_1",
            name = "Homelab",
            host = "192.168.1.10",
            port = 22,
            username = "admin",
            enabled = true
        )

        val onlyDefaultWithHelper = AndroidConnectionTargetExecutor.filterEffectiveSshProfiles(
            profiles = listOf(defaultPlaceholder),
            helperActiveOrConfigured = true
        )
        assertTrue(onlyDefaultWithHelper.isEmpty())

        val onlyDefaultNoUser = AndroidConnectionTargetExecutor.filterEffectiveSshProfiles(
            profiles = listOf(defaultPlaceholder),
            helperActiveOrConfigured = false
        )
        assertTrue(onlyDefaultNoUser.isEmpty())

        val withRemote = AndroidConnectionTargetExecutor.filterEffectiveSshProfiles(
            profiles = listOf(defaultPlaceholder, remoteServer),
            helperActiveOrConfigured = true
        )
        assertEquals(listOf("homelab_1"), withRemote.map { it.id })

        val configuredLocalTermux = defaultPlaceholder.copy(username = "u0_a321")
        val passiveCheck = AndroidConnectionTargetExecutor.filterEffectiveSshProfiles(
            profiles = listOf(configuredLocalTermux),
            helperActiveOrConfigured = true,
            includeConfiguredLocalTermux = false
        )
        assertTrue(passiveCheck.isEmpty())

        val explicitSshProbe = AndroidConnectionTargetExecutor.filterEffectiveSshProfiles(
            profiles = listOf(configuredLocalTermux, remoteServer),
            helperActiveOrConfigured = true,
            includeConfiguredLocalTermux = true
        )
        assertEquals(listOf("default_termux", "homelab_1"), explicitSshProbe.map { it.id })
    }

    @Test
    fun termuxHelperVersionFormatStringsAcceptSemverAcrossAll13Locales() {
        val resRoot = java.io.File("src/main/res")
        assertTrue("Expected res root at ${resRoot.absolutePath}", resRoot.isDirectory)
        val xmlFiles = resRoot.listFiles { f -> f.isDirectory && f.name.startsWith("values") }
            .orEmpty()
            .map { java.io.File(it, "strings.xml") }
            .filter { it.isFile }
        assertTrue("Expected at least 13 locale strings.xml files, got ${xmlFiles.size}", xmlFiles.size >= 13)
        val keys = listOf("conn_diag_termux_helper_ready_fmt", "conn_diag_termux_helper_awake_fmt")
        for (xml in xmlFiles) {
            val content = xml.readText()
            for (key in keys) {
                val regex = Regex("""<string\s+name="$key">([^<]+)</string>""")
                val match = regex.find(content)
                val localeDir = xml.parentFile?.name.orEmpty()
                assertNotNull("Missing $key in $localeDir/strings.xml", match)
                val template = match!!.groupValues[1]
                val formatted = String.format(java.util.Locale.US, template, TermuxHelperSetup.VERSION)
                assertTrue(
                    "Formatted $key in $localeDir must contain ${TermuxHelperSetup.VERSION}, got: $formatted",
                    formatted.contains(TermuxHelperSetup.VERSION)
                )
            }
        }
    }

    @Test
    fun customShortcutSerializationRoundTripsCleanly() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val input = listOf(
            ConnectionShortcut(
                id = "custom_1234",
                title = "Night Stack",
                targets = listOf(
                    ConnectionTarget.TERMUX_HELPER,
                    ConnectionTarget.SSH_PROFILES,
                    ConnectionTarget.MCP_CLIENTS
                ),
                builtIn = false,
                pinned = true
            )
        )
        val encoded = json.encodeToString(kotlinx.serialization.builtins.ListSerializer(ConnectionShortcut.serializer()), input)
        val decoded = json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(ConnectionShortcut.serializer()), encoded)
        assertEquals(input, decoded)
    }
}
