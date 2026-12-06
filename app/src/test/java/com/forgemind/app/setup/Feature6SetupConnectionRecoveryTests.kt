package com.forgemind.app.setup

import com.forgemind.app.ui.screens.settings.SettingsSearchActionType
import com.forgemind.app.ui.screens.settings.SettingsSearchCatalog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class Feature6SetupConnectionRecoveryTests {
    @Test
    fun cancelledShortcutRevertsRunningTargetToPreviousSnapshot() = runTest {
        val enteredReconnect = CompletableDeferred<Unit>()
        val blockReconnect = CompletableDeferred<Unit>()
        val runner = ConnectionShortcutRunner(
            executor = object : ConnectionTargetExecutor {
                override suspend fun inspect(target: ConnectionTarget) =
                    ConnectionNodeDiagnostic(target, ConnectionNodeStatus.NEEDS_ATTENTION, "stopped")

                override suspend fun reconnect(target: ConnectionTarget): ConnectionNodeDiagnostic {
                    if (target == ConnectionTarget.TERMUX_HELPER) {
                        enteredReconnect.complete(Unit)
                        blockReconnect.await()
                    }
                    return ConnectionNodeDiagnostic(target, ConnectionNodeStatus.OK, "ok")
                }
            }
        )

        runner.inspectTargets(listOf(ConnectionTarget.TERMUX_HELPER))
        assertEquals(ConnectionNodeStatus.NEEDS_ATTENTION, runner.state.value.diagnostics[ConnectionTarget.TERMUX_HELPER]?.status)

        val job = launch {
            runner.runShortcut(BuiltInConnectionShortcuts.ALL.first { it.id == BuiltInConnectionShortcuts.ID_CODING_TERMUX })
        }
        enteredReconnect.await()
        assertEquals(ConnectionNodeStatus.RUNNING, runner.state.value.diagnostics[ConnectionTarget.TERMUX_HELPER]?.status)

        job.cancel()
        job.join()

        assertFalse("Runner must not remain running after cancellation", runner.state.value.isRunning)
        assertNull("Active target must be cleared after cancellation", runner.state.value.activeTarget)
        assertEquals(
            "Target must revert from RUNNING to pre-run diagnostic on cancel",
            ConnectionNodeStatus.NEEDS_ATTENTION,
            runner.state.value.diagnostics[ConnectionTarget.TERMUX_HELPER]?.status
        )
    }

    @Test
    fun reconnectSingleUsesLocalizedDisplayTitleInSummary() = runTest {
        val runner = ConnectionShortcutRunner(
            executor = object : ConnectionTargetExecutor {
                override suspend fun inspect(target: ConnectionTarget) =
                    ConnectionNodeDiagnostic(target, ConnectionNodeStatus.NEEDS_ATTENTION, "idle")

                override suspend fun reconnect(target: ConnectionTarget) =
                    ConnectionNodeDiagnostic(target, ConnectionNodeStatus.OK, "awake")
            }
        )

        runner.reconnectSingle(ConnectionTarget.TERMUX_HELPER, displayTitle = "Помощник Termux")
        assertTrue(
            "Summary should use localized display title, got: ${runner.state.value.lastSummary}",
            runner.state.value.lastSummary.startsWith("Помощник Termux:")
        )
    }

    @Test
    fun settingsSearchCoversAllBuiltInShortcutsVersionAndCustomShortcuts() {
        val screenHits = SettingsSearchCatalog.search("screen edge", isPlayStoreBuild = false)
        assertTrue(screenHits.any {
            it.actionType == SettingsSearchActionType.RUN_SHORTCUT &&
                it.target == BuiltInConnectionShortcuts.ID_SCREEN_EDGE
        })

        val rebootHits = SettingsSearchCatalog.search("перезагрузки", isPlayStoreBuild = false)
        assertTrue(rebootHits.any {
            it.actionType == SettingsSearchActionType.RUN_SHORTCUT &&
                it.target == BuiltInConnectionShortcuts.ID_AFTER_REBOOT
        })

        val helperEntry = SettingsSearchCatalog.entries.first { it.id == "termux_setup" }
        assertTrue(helperEntry.titleEn.contains(TermuxHelperSetup.VERSION))
        assertTrue(helperEntry.titleRu.contains(TermuxHelperSetup.VERSION))

        val custom = listOf(
            ConnectionShortcut(
                id = "custom_homelab99",
                title = "Lab GPU Box",
                targets = listOf(ConnectionTarget.SSH_PROFILES, ConnectionTarget.MCP_CLIENTS),
                builtIn = false,
                pinned = true
            )
        )
        val customHits = SettingsSearchCatalog.search("Lab GPU", isPlayStoreBuild = true, customShortcuts = custom)
        assertTrue(customHits.any {
            it.actionType == SettingsSearchActionType.RUN_SHORTCUT &&
                it.target == "custom_homelab99"
        })
    }

    @Test
    fun adbAutoRecoveryPolicyNeverAuthorizesUnseenGrantsEvenWhenToggleEnabled() {
        val state = PermissionAuthState(
            authorizedManually = setOf(SetupGrant.OVERLAY),
            accessibilityDisclosureAcceptedAtMs = null,
            autoRecoverViaAdbEnabled = true
        )
        val plan = PermissionAuthPolicy.buildRecoveryPlan(state, currentlyGranted = emptySet())
        assertEquals(listOf(SetupGrant.OVERLAY), plan.droppedBySystem)
        assertEquals(setOf(SetupGrant.OVERLAY), plan.eligibleForAdbRecovery)
        assertTrue(SetupGrant.ACCESSIBILITY in plan.neverAuthorized)
        assertFalse(SetupGrant.ACCESSIBILITY in plan.eligibleForAdbRecovery)
    }
}
