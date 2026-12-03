package com.forgemind.app.setup

import org.junit.Assert.*
import org.junit.Test

class PermissionAuthorizationPolicyTest {
    @Test
    fun freshInstallHasNoAuthorizedOrDroppedPermissions() {
        val state = PermissionAuthState()
        val plan = PermissionAuthPolicy.buildRecoveryPlan(state, emptySet())
        assertTrue(plan.droppedBySystem.isEmpty())
        assertTrue(plan.eligibleForAdbRecovery.isEmpty())
        assertEquals(PermissionAuthPolicy.USER_FACING_GRANTS, plan.neverAuthorized)
        assertNull(plan.nextGuidedGrant)
    }

    @Test
    fun manuallyGrantedThenRevokedByOemBecomesDropped() {
        val initial = PermissionAuthPolicy.observeGranted(
            PermissionAuthState(),
            setOf(SetupGrant.OVERLAY, SetupGrant.BATTERY, SetupGrant.ACCESSIBILITY),
            nowMs = 1_700_000_000_000L
        )
        assertTrue(initial.hasManuallyAuthorized(SetupGrant.OVERLAY))
        assertTrue(initial.hasManuallyAuthorized(SetupGrant.ACCESSIBILITY))
        assertTrue(initial.hasAccessibilityDisclosure)

        // Simulate HyperOS dropping Accessibility and Battery while keeping Overlay
        val afterDrop = PermissionAuthPolicy.buildRecoveryPlan(
            initial,
            currentlyGranted = setOf(SetupGrant.OVERLAY)
        )
        assertEquals(listOf(SetupGrant.BATTERY, SetupGrant.ACCESSIBILITY), afterDrop.droppedBySystem)
        assertEquals(SetupGrant.BATTERY, afterDrop.nextGuidedGrant)
        assertEquals(setOf(SetupGrant.BATTERY, SetupGrant.ACCESSIBILITY), afterDrop.eligibleForAdbRecovery)
        assertEquals(
            PermissionVisualStatus.DROPPED_BY_SYSTEM,
            PermissionAuthPolicy.statusOf(SetupGrant.ACCESSIBILITY, initial, setOf(SetupGrant.OVERLAY))
        )
        assertEquals(
            PermissionVisualStatus.NOT_YET_AUTHORIZED,
            PermissionAuthPolicy.statusOf(SetupGrant.MICROPHONE, initial, setOf(SetupGrant.OVERLAY))
        )
    }

    @Test
    fun adbRecoveryBlocksNeverAuthorizedGrantsAndAccessibilityWithoutDisclosure() {
        val stateWithoutDisclosure = PermissionAuthState(
            authorizedManually = setOf(SetupGrant.OVERLAY, SetupGrant.ACCESSIBILITY),
            accessibilityDisclosureAcceptedAtMs = null
        )
        val eligible = PermissionAuthPolicy.eligibleForAdbRecovery(
            requested = setOf(SetupGrant.OVERLAY, SetupGrant.ACCESSIBILITY, SetupGrant.STORAGE, SetupGrant.SECURE_SETTINGS),
            state = stateWithoutDisclosure
        )
        assertEquals(setOf(SetupGrant.OVERLAY), eligible)

        val stateWithDisclosure = stateWithoutDisclosure.copy(accessibilityDisclosureAcceptedAtMs = 12345L)
        val eligibleWithDisclosure = PermissionAuthPolicy.eligibleForAdbRecovery(
            requested = setOf(SetupGrant.OVERLAY, SetupGrant.ACCESSIBILITY, SetupGrant.STORAGE, SetupGrant.SECURE_SETTINGS),
            state = stateWithDisclosure
        )
        assertEquals(
            setOf(SetupGrant.OVERLAY, SetupGrant.ACCESSIBILITY, SetupGrant.SECURE_SETTINGS),
            eligibleWithDisclosure
        )
    }

    @Test
    fun setupProfilesProduceOrderedCompactTracksWithoutBreakingSetupStepEntries() {
        assertEquals(
            listOf(SetupStep.WELCOME, SetupStep.MODELS, SetupStep.PERMISSIONS, SetupStep.REVIEW),
            SetupProfile.CHAT_ONLY.wizardSteps()
        )
        assertTrue(SetupStep.ENVIRONMENT in SetupProfile.CHAT_ONLY.optionalAddOnSteps())
        assertTrue(SetupStep.MCP in SetupProfile.CHAT_ONLY.optionalAddOnSteps())
        assertEquals(SetupStep.entries, SetupProfile.FULL.wizardSteps())
        assertTrue(SetupProfile.FULL.optionalAddOnSteps().isEmpty())
    }

    @Test
    fun coldStartAccessibilityListedInSecureSettingsIsNotTreatedAsOemDrop() {
        assertTrue(
            PermissionAuthorizationStore.isAccessibilityAuthorizedBySystem(
                isServiceConnected = false,
                isListedInSecureSettings = true
            )
        )
        assertTrue(
            PermissionAuthorizationStore.isAccessibilityAuthorizedBySystem(
                isServiceConnected = true,
                isListedInSecureSettings = false
            )
        )
        assertFalse(
            PermissionAuthorizationStore.isAccessibilityAuthorizedBySystem(
                isServiceConnected = false,
                isListedInSecureSettings = false
            )
        )
    }
}
