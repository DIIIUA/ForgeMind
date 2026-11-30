package com.forgemind.app

import com.forgemind.app.data.sync.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import java.util.UUID
import java.nio.ByteBuffer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Real file/crypto protocol with a synthetic key-provider; no Android Keystore claims. */
class HistorySyncJobStoreTests {
    @get:Rule val temp=TemporaryFolder()
    private class Keys:HistorySyncJobCipher {
        val keys=mutableMapOf<String,ByteArray>()
        override fun create(generation:String){check(generation !in keys);keys[generation]=ByteArray(32).also{SecureRandom().nextBytes(it)}}
        override fun encrypt(generation:String,plain:ByteArray,aad:ByteArray):ByteArray {
            val cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,SecretKeySpec(keys.getValue(generation),"AES"));cipher.updateAAD(aad)
            return cipher.iv+cipher.doFinal(plain)
        }
        override fun decrypt(generation:String,encrypted:ByteArray,aad:ByteArray):ByteArray {
            val material=keys[generation]?:throw IOException("Synthetic key unavailable")
            val cipher=Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE,SecretKeySpec(material,"AES"),GCMParameterSpec(128,encrypted.copyOfRange(0,12)));cipher.updateAAD(aad)
            return cipher.doFinal(encrypted,12,encrypted.size-12)
        }
    }
    private inner class Fixture {
        val root=temp.newFolder();val route=File(temp.newFolder(),"route.json");val keys=Keys()
        val remote=HistorySyncRemoteConfig("https://sync.example.test/history","owner",UUID.randomUUID().toString())
        var failRoot=false;var failRoute=false
        fun store()=HistorySyncJobStore(root,route,keys,{if(it==root && failRoot || it==route.parentFile && failRoute)throw IOException("Synthetic uncertain directory")})
        fun key()=HistorySyncKey.fromMaterial(ByteArray(32){it.toByte()})
        fun configure()=key().use{store().configure(remote,it,"HTTP_PASSWORD_TAIL",null)}
    }
    private val json=Json{encodeDefaults=true}
    /** Simulate a regular metadata editor who can recompute the unkeyed checksum, not AES-GCM. */
    private fun rewrite(f:Fixture,profile:HistorySyncJobProfile,legacyWire:Boolean=false) {
        val envelope=json.parseToJsonElement(f.route.readText()).jsonObject
        val route=json.parseToJsonElement(envelope.getValue("payload").jsonPrimitive.content).jsonObject
        val encoded=json.encodeToJsonElement(profile).jsonObject.let{if(legacyWire)JsonObject(it-"configurationScopes")else it}
        val rows=route.getValue("profiles").jsonArray.map{if(it.jsonObject.getValue("slot").jsonPrimitive.content==profile.slot)encoded else it}
        val payload=JsonObject(route+("profiles" to JsonArray(rows))).toString()
        f.route.writeText(buildJsonObject{put("payload",payload);put("sha256",HistorySyncHashes.bytes(payload.toByteArray(Charsets.UTF_8)))}.toString())
    }
    private fun legacy(f:Fixture):HistorySyncJobProfile {
        val current=f.configure();val text="HTTP_PASSWORD_TAIL".toByteArray(Charsets.UTF_8)
        val material=f.key().use{it.copyMaterial()}
        val plain=try{ByteBuffer.allocate(40+text.size).putInt(1).put(material).putInt(text.size).put(text).array()}
            finally{material.fill(0);text.fill(0)}
        val aad=("ForgeMind/history-sync/job-key/v1\n"+current.remote.workspace+"\n"+current.slot+"\n"+current.generation).toByteArray(Charsets.UTF_8)
        val bytes=try{f.keys.encrypt(current.generation,plain,aad)}finally{plain.fill(0)}
        File(f.root,current.generation+".job").writeBytes(bytes)
        return current.copy(ciphertextSha256=HistorySyncHashes.bytes(bytes)).also{rewrite(f,it,legacyWire=true)}
    }
    @Test fun coldOpenUsesTheSamePortableKeyAndDoesNotExposeSecretsInMetadata() {
        val f=Fixture();val profile=f.configure()
        f.store().credentials(profile).use{lease->
            assertEquals("HTTP_PASSWORD_TAIL",lease.transportPassword)
            val original=File(temp.newFolder(),"plain").apply{writeText("HISTORY_END")}
            val encrypted=java.io.ByteArrayOutputStream()
            f.key().use{key->original.inputStream().use{HistorySyncCipher.encrypt(it,encrypted,key,"synthetic")}}
            val output=java.io.ByteArrayOutputStream()
            HistorySyncCipher.decrypt(encrypted.toByteArray().inputStream(),output,lease.key,"synthetic")
            assertEquals("HISTORY_END",output.toString(Charsets.UTF_8))
            assertFalse(lease.toString().contains("PASSWORD"))
        }
        assertFalse(f.route.readText().contains("HTTP_PASSWORD_TAIL"))
        f.root.listFiles()!!.filter{it.extension=="job"}.forEach{assertFalse(it.readBytes().toString(Charsets.ISO_8859_1).contains("HTTP_PASSWORD_TAIL"))}
    }
    @Test fun anIncorrectOwnerKeyCannotReplaceRetainedCredentialsOrAdvanceTheRoute() {
        val f=Fixture();val profile=f.configure();val route=f.route.readBytes()
        HistorySyncKey.fromMaterial(ByteArray(32){99}).use{wrong->
            try{f.store().configure(f.remote,wrong,"changed",profile.revision);fail()}catch(_:IllegalStateException){}
        }
        assertArrayEquals(route,f.route.readBytes());assertEquals(1,f.root.listFiles()!!.count{it.extension=="job"})
        f.store().credentials(profile).use{assertEquals("HTTP_PASSWORD_TAIL",it.transportPassword)}
    }
    @Test fun missingAndroidKeyCanBeRewrappedWithVerifiedOwnerKeyWithoutDeletingTheOldGeneration() {
        val f=Fixture();val profile=f.configure();val previous=File(f.root,profile.generation+".job").readBytes()
        f.keys.keys.clear()
        try{f.store().credentials(profile);fail()}catch(_:HistorySyncJobUnavailable){}
        val recovered=f.key().use{f.store().configure(f.remote,it,"REENTERED",profile.revision)}
        assertEquals(profile.writer,recovered.writer);assertNotEquals(profile.generation,recovered.generation)
        assertArrayEquals(previous,File(f.root,profile.generation+".job").readBytes())
        f.store().credentials(recovered).use{assertEquals("REENTERED",it.transportPassword)}
    }
    @Test fun missingSelectedCiphertextAfterAppRestoreNeverFallsBackToANewEmptyProfile() {
        val f=Fixture();val profile=f.configure();check(File(f.root,profile.generation+".job").delete())
        assertEquals(profile,f.store().active())
        try{f.store().credentials(profile);fail()}catch(_:HistorySyncJobUnavailable){}
        val recovered=f.key().use{f.store().configure(f.remote,it,"REENTERED",profile.revision)}
        f.store().credentials(recovered).use{assertEquals("REENTERED",it.transportPassword)}
    }
    @Test fun lostRouteOrCorruptCiphertextCannotBecomeAnEmptyConfiguration() {
        val f=Fixture();val profile=f.configure()
        File(f.root,profile.generation+".job").appendText("corrupt")
        try{f.store().credentials(profile);fail()}catch(_:HistorySyncJobUnavailable){}
        check(f.route.delete())
        try{f.store().active();fail()}catch(_:IllegalStateException){}
        f.key().use{try{f.store().configure(f.remote,it,"new",null);fail()}catch(_:IllegalStateException){}}
    }
    @Test fun staleSchedulingOrCredentialLeaseCannotOverwriteANewerConfiguration() {
        val f=Fixture();val profile=f.configure()
        val next=f.store().scheduling(profile,false,true,false,30)
        assertNotEquals(profile.generation,next.generation);assertTrue(next.revision>profile.revision)
        try{f.store().scheduling(profile,true,false,true,60);fail()}catch(_:IllegalStateException){}
        try{f.store().credentials(profile);fail()}catch(_:IllegalStateException){}
        f.store().credentials(next).use{assertEquals("HTTP_PASSWORD_TAIL",it.transportPassword)}
    }
    @Test fun ownerCanDisableBackgroundWorkEvenWhenTheWrappingKeyIsUnavailable() {
        val f=Fixture();val profile=f.configure();f.keys.keys.clear()
        val next=f.store().scheduling(profile,false,false,true,60)
        assertFalse(next.enabled);assertFalse(next.background);assertEquals(next,f.store().active())
    }
    @Test fun uncertainRoutePublicationKeepsTheOldCipherAndThePublishedNewGeneration() {
        val f=Fixture();val first=f.configure();val old=File(f.root,first.generation+".job").readBytes();f.failRoute=true
        f.key().use{try{f.store().configure(f.remote,it,"NEXT",first.revision);fail()}catch(_:IOException){}}
        f.failRoute=false;val actual=f.store().active()!!
        assertNotEquals(first.generation,actual.generation)
        assertArrayEquals(old,File(f.root,first.generation+".job").readBytes())
        f.store().credentials(actual).use{assertEquals("NEXT",it.transportPassword)}
    }
    @Test fun failedStagingCannotSwitchAwayFromThePreviousDurableGeneration() {
        val f=Fixture();val first=f.configure();f.failRoot=true
        f.key().use{try{f.store().configure(f.remote,it,"NEXT",first.revision);fail()}catch(_:IOException){}}
        f.failRoot=false;assertEquals(first,f.store().active())
        f.store().credentials(first).use{assertEquals("HTTP_PASSWORD_TAIL",it.transportPassword)}
        assertEquals(2,f.root.listFiles()!!.count{it.extension=="job"})
    }
    @Test fun workspaceEndpointAndUsernameAreAllPartOfTheSlotIdentity() {
        val f=Fixture();val a=HistorySyncJobStore.slot(f.remote)
        assertEquals(a,HistorySyncJobStore.slot(f.remote.copy(directoryUrl=f.remote.directoryUrl+"/")))
        assertNotEquals(a,HistorySyncJobStore.slot(f.remote.copy(directoryUrl="https://different.example.test/history")))
        assertNotEquals(a,HistorySyncJobStore.slot(f.remote.copy(username="other")))
        assertNotEquals(a,HistorySyncJobStore.slot(f.remote.copy(workspace=UUID.randomUUID().toString())))
        f.key().use{key->val profile=f.store().configure(f.remote,key,"secret",null)
            val second=f.store().configure(f.remote.copy(username="other"),key,"different",null)
            assertEquals(2,f.store().profiles().size);assertEquals(second,f.store().active())
            f.store().credentials(profile).use{assertEquals("secret",it.transportPassword)}
        }
    }
    @Test fun recoveringAnInactiveProfileCannotSwitchTheActiveSynchronizationTarget() {
        val f=Fixture();val first=f.configure()
        val second=f.key().use{f.store().configure(f.remote.copy(username="other"),it,"SECOND",null)}
        f.keys.keys.remove(first.generation)
        val restored=f.key().use{f.store().configure(f.remote,it,"RECOVERED",first.revision,select=false)}
        assertEquals(second,f.store().active());assertEquals(first.writer,restored.writer)
        f.store().credentials(restored).use{assertEquals("RECOVERED",it.transportPassword)}
    }
    @Test fun oversizedFirstSetupCannotLeaveAnOrphanWrappedGeneration() {
        val f=Fixture();val remote=f.remote.copy(directoryUrl="https://synthetic.invalid/"+"a".repeat(1100000))
        f.key().use{try{f.store().configure(remote,it,"synthetic",null);fail()}catch(_:IllegalArgumentException){}}
        assertTrue(f.keys.keys.isEmpty());assertTrue(f.root.listFiles()!!.none{it.extension=="job"});assertNull(f.store().active())
    }
    @Test fun selectingASavedProfilePinsANewRevisionWithoutRewritingOrDecryptingItsKey() {
        val f=Fixture();val first=f.configure();val retained=File(f.root,first.generation+".job").readBytes()
        f.key().use{f.store().configure(f.remote.copy(username="other"),it,"SECOND",null)}
        f.keys.keys.remove(first.generation)
        val selected=f.store().select(first)
        assertEquals(selected,f.store().active());assertTrue(selected.revision>first.revision)
        assertEquals(first.generation,selected.generation);assertArrayEquals(retained,File(f.root,first.generation+".job").readBytes())
        try{f.store().select(first);fail()}catch(_:IllegalStateException){}
    }
    @Test fun explicitScopesSurviveColdOpenInsideTheAuthenticatedGeneration() {
        val f=Fixture();val scopes=setOf(ConfigurationSyncScope.SETTINGS,ConfigurationSyncScope.SECRETS)
        val profile=f.key().use{f.store().configure(f.remote,it,"HTTP_PASSWORD_TAIL",null,configurationScopes=scopes)}
        f.store().credentials(profile).use{assertEquals(scopes,it.profile.configurationScopes);assertEquals("HTTP_PASSWORD_TAIL",it.transportPassword)}
        assertFalse(f.route.readText().contains("HTTP_PASSWORD_TAIL"))
    }
    @Test fun aRecomputedMetadataChecksumCannotAddOrRemoveConfigurationConsent() {
        val f=Fixture();val first=f.key().use{f.store().configure(f.remote,it,"PASSWORD",null,
            configurationScopes=setOf(ConfigurationSyncScope.SETTINGS))}
        for(scopes in listOf(emptySet(),setOf(ConfigurationSyncScope.SECRETS),ConfigurationSyncScope.entries.toSet())) {
            val forged=first.copy(configurationScopes=scopes);rewrite(f,forged)
            assertEquals(forged,f.store().active()) // Syntax/checksum is deliberately not claimed as authentication.
            try{f.store().credentials(forged);fail()}catch(_:HistorySyncJobUnavailable){}
        }
        rewrite(f,first);f.store().credentials(first).close()
    }
    @Test fun authenticatedControlsRejectForgedBackgroundNetworkTimingWriterAndEndpoint() {
        val f=Fixture();val first=f.configure()
        for(forged in listOf(first.copy(background=true),first.copy(unmetered=false),first.copy(intervalMinutes=15),
            first.copy(writer=UUID.randomUUID().toString()),first.copy(remote=f.remote.copy(directoryUrl=f.remote.directoryUrl+"/")))) {
            rewrite(f,forged);try{f.store().credentials(forged);fail()}catch(_:HistorySyncJobUnavailable){}
        }
        rewrite(f,first);f.store().credentials(first).close()
    }
    @Test fun scopesUseFreshGenerationsRetainOldCiphertextsAndInvalidatePreviousWork() {
        val f=Fixture();val first=f.configure();val bytes=File(f.root,first.generation+".job").readBytes()
        val ticket=HistorySyncWorkTicket(first.slot,first.revision,true,first.generation)
        val next=f.store().scopeSelection(first,setOf(ConfigurationSyncScope.PROVIDERS,ConfigurationSyncScope.SECRETS))
        assertTrue(next.revision>first.revision);assertNotEquals(first.generation,next.generation)
        assertEquals(HistorySyncWorkDecision.OBSOLETE,HistorySyncWorkPolicy.decide(ticket,next))
        assertArrayEquals(bytes,File(f.root,first.generation+".job").readBytes())
        f.store().credentials(next).use{assertEquals(next.configurationScopes,it.profile.configurationScopes)}
        val optedOut=f.store().scopeSelection(next,emptySet())
        assertNotEquals(next.generation,optedOut.generation);assertTrue(optedOut.configurationScopes.isEmpty())
        assertEquals(3,f.root.listFiles()!!.count{it.extension=="job"})
    }
    @Test fun selectingScopesForAnInactiveProfileDoesNotSwitchTheActiveTarget() {
        val f=Fixture();val first=f.configure()
        val second=f.key().use{f.store().configure(f.remote.copy(username="second"),it,"SECOND",null)}
        val next=f.store().scopeSelection(first,setOf(ConfigurationSyncScope.SETTINGS))
        assertEquals(second,f.store().active());f.store().credentials(next).close()
    }
    @Test fun missingWrappingKeyCannotEnableBackgroundWorkOrAuthorizeAdditionalScopes() {
        val f=Fixture();val first=f.configure();val bytes=f.route.readBytes();val aliases=f.keys.keys.toMap();f.keys.keys.clear()
        try{f.store().scopeSelection(first,setOf(ConfigurationSyncScope.SECRETS));fail()}catch(_:HistorySyncJobUnavailable){}
        try{f.store().scheduling(first,true,true,true,60);fail()}catch(_:HistorySyncJobUnavailable){}
        assertArrayEquals(bytes,f.route.readBytes());assertEquals(1,f.root.listFiles()!!.count{it.extension=="job"})
        val stopped=f.store().scheduling(first,false,false,true,60)
        f.keys.keys.putAll(aliases);f.store().credentials(stopped).close()
        val resumed=f.store().scheduling(stopped,true,true,true,60)
        assertNotEquals(first.generation,resumed.generation);f.store().credentials(resumed).close()
    }
    @Test fun ownerKeyRecoveryCannotSilentlyInheritForgedSecretConsent() {
        val f=Fixture();val first=f.configure();val forged=first.copy(configurationScopes=setOf(ConfigurationSyncScope.SECRETS));rewrite(f,forged)
        val bytes=f.route.readBytes()
        f.key().use{try{f.store().configure(f.remote,it,"REENTERED",forged.revision);fail()}catch(_:HistorySyncJobUnavailable){}}
        assertArrayEquals(bytes,f.route.readBytes());assertEquals(1,f.root.listFiles()!!.count{it.extension=="job"})
        // A deliberate history-only recovery is still possible, without accepting the forged consent.
        val recovered=f.key().use{f.store().configure(f.remote,it,"REENTERED",forged.revision,configurationScopes=emptySet())}
        assertTrue(recovered.configurationScopes.isEmpty());f.store().credentials(recovered).close()
    }
    @Test fun originalFormatOneRemainsHistoryOnlyAndCanBeExplicitlyUpgraded() {
        val f=Fixture();val first=legacy(f);val bytes=File(f.root,first.generation+".job").readBytes()
        f.store().credentials(first).use{assertTrue(it.profile.configurationScopes.isEmpty());assertEquals("HTTP_PASSWORD_TAIL",it.transportPassword)}
        val next=f.store().scopeSelection(first,setOf(ConfigurationSyncScope.CONNECTIONS))
        assertNotEquals(first.generation,next.generation);assertArrayEquals(bytes,File(f.root,first.generation+".job").readBytes())
        f.store().credentials(next).use{assertEquals(setOf(ConfigurationSyncScope.CONNECTIONS),it.profile.configurationScopes)}
    }
    @Test fun legacyCiphertextCannotAuthorizeConfigurationByEditingItsRoute() {
        val f=Fixture();val first=legacy(f)
        val forged=first.copy(configurationScopes=setOf(ConfigurationSyncScope.SECRETS));rewrite(f,forged)
        try{f.store().credentials(forged);fail()}catch(_:HistorySyncJobUnavailable){}
    }
    @Test fun scopeAndScheduleChangesPublishOneAuthenticatedGenerationAndOneRouteRevision() {
        val f=Fixture();val first=f.configure();val old=File(f.root,first.generation+".job").readBytes()
        val next=f.store().scheduling(first,true,true,false,30,setOf(ConfigurationSyncScope.SETTINGS,ConfigurationSyncScope.SECRETS))
        assertEquals(first.revision+1,next.revision);assertNotEquals(first.generation,next.generation)
        assertTrue(next.background);assertFalse(next.unmetered);assertEquals(30L,next.intervalMinutes)
        assertEquals(2,f.root.listFiles()!!.count{it.extension=="job"})
        assertArrayEquals(old,File(f.root,first.generation+".job").readBytes())
        f.store().credentials(next).use{assertEquals(setOf(ConfigurationSyncScope.SETTINGS,ConfigurationSyncScope.SECRETS),it.profile.configurationScopes)}
        assertEquals(next,f.store().active())
    }
    @Test fun anOutdatedCombinedFormCannotOverwriteNewerSettingsOrConsent() {
        val f=Fixture();val first=f.configure();val next=f.store().scopeSelection(first,setOf(ConfigurationSyncScope.PROVIDERS))
        val bytes=f.route.readBytes()
        try{f.store().scheduling(first,true,true,false,30,setOf(ConfigurationSyncScope.SECRETS));fail()}catch(_:IllegalStateException){}
        assertArrayEquals(bytes,f.route.readBytes());assertEquals(next,f.store().active())
        assertEquals(2,f.root.listFiles()!!.count{it.extension=="job"})
    }
    @Test fun aKeyOutageCannotHideAScopeChangeInsideARestrictiveScheduleEdit() {
        val f=Fixture();val first=f.configure();val bytes=f.route.readBytes();f.keys.keys.clear()
        try{f.store().scheduling(first,false,false,true,60,setOf(ConfigurationSyncScope.SECRETS));fail()}catch(_:HistorySyncJobUnavailable){}
        assertArrayEquals(bytes,f.route.readBytes());assertEquals(first,f.store().active())
        assertFalse(f.store().scheduling(first,false,false,true,60).enabled)
    }
    @Test fun combinedEditingAnInactiveProfileKeepsTheSelectedServerAndPreservesOldCredentials() {
        val f=Fixture();val first=f.configure()
        val active=f.key().use{f.store().configure(f.remote.copy(username="another"),it,"OTHER",null)}
        val next=f.store().scheduling(first,true,true,true,60,setOf(ConfigurationSyncScope.CONNECTIONS))
        assertEquals(active,f.store().active());assertEquals(first.revision+2,next.revision)
        f.store().credentials(next).use{assertEquals("HTTP_PASSWORD_TAIL",it.transportPassword)}
    }
    @Test fun enablingBackgroundCreatesAuthenticatedConsentWithoutDiscardingTheOldGeneration() {
        val f=Fixture();val first=f.configure();val bytes=File(f.root,first.generation+".job").readBytes()
        val next=f.store().scheduling(first,true,true,false,30)
        assertNotEquals(first.generation,next.generation);assertTrue(next.background);assertFalse(next.unmetered)
        assertArrayEquals(bytes,File(f.root,first.generation+".job").readBytes());f.store().credentials(next).close()
        val forged=next.copy(intervalMinutes=15);rewrite(f,forged)
        try{f.store().credentials(forged);fail()}catch(_:HistorySyncJobUnavailable){}
    }
}
