package com.forgemind.app

import com.forgemind.app.data.sync.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ConfigurationSyncMergeTests {
    private val prefs=ConfigurationSyncScope.SETTINGS
    private val secrets=ConfigurationSyncScope.SECRETS
    private val dark=ConfigurationSyncKey(ConfigurationSyncKind.PREFERENCE,"dark_mode")
    private val key=ConfigurationSyncKey(ConfigurationSyncKind.SECRET,"api_key_probe")
    private fun state(scopes:Set<ConfigurationSyncScope>,vararg values:Pair<ConfigurationSyncKey,String>)=
        ConfigurationSyncState(scopes=scopes,rows=values.map{ConfigurationSyncRow(it.first,JsonPrimitive(it.second))})
    private fun one(value:String)=state(setOf(prefs),dark to value)
    private fun values(plan:ConfigurationSyncMergePlan)=plan.requireResolved()?.rows?.associate{it.key to it.value.jsonPrimitive.content}.orEmpty()
    private fun rejected(action:()->Unit){try{action();fail("Expected rejection")}catch(_:Exception){}}

    @Test fun firstSyncUnionsIndependentSettingsAndSecretsWithoutTreatingUnobservedScopeAsDeletion() {
        val local=one("dark");val remote=state(setOf(secrets),key to "synthetic")
        val plan=ConfigurationSyncMerge.plan(null,local,remote)
        assertEquals(mapOf(dark to "dark",key to "synthetic"),values(plan))
        assertEquals(setOf(prefs,secrets),plan.state!!.scopes)
    }
    @Test fun simultaneousDifferentValuesOnFirstSyncRequireExplicitConflictReview() {
        val plan=ConfigurationSyncMerge.plan(null,one("dark"),one("light"))
        assertEquals(listOf(dark),plan.conflicts.map{it.key});rejected{plan.requireResolved()}
        val resolved=ConfigurationSyncMerge.plan(null,one("dark"),one("light"),
            ConfigurationSyncResolution(plan.previewToken,mapOf(dark to HistorySyncSide.REMOTE)))
        assertEquals(mapOf(dark to "light"),values(resolved))
    }
    @Test fun oneSidedEditAndIndependentRemoteDeletionAreAppliedRelativeToExactBase() {
        assertEquals(mapOf(dark to "light"),values(ConfigurationSyncMerge.plan(one("dark"),one("dark"),one("light"))))
        assertEquals(emptyMap<ConfigurationSyncKey,String>(),values(ConfigurationSyncMerge.plan(one("dark"),one("dark"),state(setOf(prefs)))))
    }
    @Test fun localDeletionVersusRemoteEditIsAConflictAndEitherFullVersionCanBeChosen() {
        val base=one("dark");val local=state(setOf(prefs));val remote=one("light")
        val plan=ConfigurationSyncMerge.plan(base,local,remote);assertEquals(1,plan.conflicts.size)
        assertTrue(values(ConfigurationSyncMerge.plan(base,local,remote,ConfigurationSyncResolution(plan.previewToken,mapOf(dark to HistorySyncSide.LOCAL)))).isEmpty())
        assertEquals(mapOf(dark to "light"),values(ConfigurationSyncMerge.plan(base,local,remote,ConfigurationSyncResolution(plan.previewToken,mapOf(dark to HistorySyncSide.REMOTE)))))
    }
    @Test fun optingOutOfSecretsPreservesRemoteValuesAndDoesNotUploadStaleBase() {
        val base=state(setOf(prefs,secrets),dark to "dark",key to "before")
        val local=one("dark");val remote=state(setOf(prefs,secrets),dark to "dark",key to "changed")
        val plan=ConfigurationSyncMerge.plan(base,local,remote)
        assertEquals("changed",values(plan)[key]);assertTrue(plan.conflicts.isEmpty())
    }
    @Test fun optingOutOnBothSidesRetainsLastObservedSecretsRatherThanPublishingTheirDeletion() {
        val base=state(setOf(prefs,secrets),dark to "dark",key to "retained")
        val plan=ConfigurationSyncMerge.plan(base,one("dark"),one("dark"))
        assertEquals("retained",values(plan)[key]);assertEquals(setOf(prefs,secrets),plan.state!!.scopes)
    }
    @Test fun observedEmptySecretsCanDeleteWhileAbsentSecretsCannot() {
        val base=state(setOf(secrets),key to "retained")
        assertTrue(values(ConfigurationSyncMerge.plan(base,base,state(setOf(secrets)))).isEmpty())
        assertEquals(mapOf(key to "retained"),values(ConfigurationSyncMerge.plan(base,base,null)))
    }
    @Test fun resolutionsCannotApplyToDifferentValuesScopesOrUnconflictedKeys() {
        val base=one("base");val a=one("a");val b=one("b");val plan=ConfigurationSyncMerge.plan(base,a,b)
        val resolution=ConfigurationSyncResolution(plan.previewToken,mapOf(dark to HistorySyncSide.REMOTE))
        rejected{ConfigurationSyncMerge.plan(base,a,one("changed"),resolution)}
        rejected{ConfigurationSyncMerge.plan(base,state(setOf(prefs,secrets),dark to "a"),b,resolution)}
        val noConflict=ConfigurationSyncMerge.plan(base,base,b)
        rejected{ConfigurationSyncMerge.plan(base,base,b,ConfigurationSyncResolution(noConflict.previewToken,mapOf(dark to HistorySyncSide.LOCAL)))}
    }
    @Test fun unknownResolutionKeyAndUnobservedScopeAreNeverAcceptedAsDeleteAuthorization() {
        val base=state(setOf(secrets),key to "secret");val a=one("a");val b=one("b")
        val plan=ConfigurationSyncMerge.plan(base,a,b)
        rejected{ConfigurationSyncMerge.plan(base,a,b,ConfigurationSyncResolution(plan.previewToken,mapOf(key to HistorySyncSide.REMOTE)))}
    }
    @Test fun canonicalOrderingAndInputRowOrderDoNotInvalidateTheSameReview() {
        val base=state(setOf(prefs,secrets),dark to "base",key to "secret")
        val a=state(setOf(prefs,secrets),dark to "a",key to "secret");val b=state(setOf(secrets,prefs),key to "secret",dark to "b")
        val first=ConfigurationSyncMerge.plan(base,a,b)
        val resolved=ConfigurationSyncMerge.plan(base.copy(rows=base.rows.reversed()),a.copy(rows=a.rows.reversed()),b.copy(rows=b.rows.reversed()),
            ConfigurationSyncResolution(first.previewToken,mapOf(dark to HistorySyncSide.REMOTE)))
        assertEquals("b",values(resolved)[dark]);assertEquals("secret",values(resolved)[key])
    }
    @Test fun duplicateInvalidAndUnsupportedStateCannotReachMerge() {
        val state=one("dark")
        rejected{ConfigurationSyncMerge.plan(null,state.copy(rows=state.rows+state.rows),state)}
        rejected{ConfigurationSyncMerge.plan(null,state.copy(version=99),state)}
    }
    @Test fun entirelyUnobservedConfigurationRemainsDistinctFromObservedEmptyScope() {
        assertNull(ConfigurationSyncMerge.plan(null,null,null).requireResolved())
        val empty=state(setOf(prefs));assertEquals(empty,ConfigurationSyncMerge.plan(null,empty,null).requireResolved())
    }
}
