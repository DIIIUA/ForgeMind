package com.forgemind.app

import com.forgemind.app.data.credentials.*
import com.forgemind.app.agent.*
import com.forgemind.app.data.model.AgentSettings
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CredentialVaultTests {
    private class Memory(var raw: String?=null): CredentialBackend {
        var fail=false
        override fun read()=raw
        override fun write(value: String) { if(fail) error("synthetic secret write failure");raw=value }
    }
    private fun record(id: String="one")=CredentialRecord(id,"Owner login",mapOf("username" to "SYNTHETIC_USER","password" to "SYNTHETIC_SECRET"),setOf("org.example.client"),setOf("https://example.org"))
    private fun vault(backend: Memory)=CredentialVault(backend)
    private fun saved()=Memory(Json.encodeToString(listOf(record())))
    private fun rejected(block: ()->Unit): Throwable {
        try { block() } catch(t: Throwable) { return t }
        error("Expected rejection")
    }
    @Test fun metadataNeverContainsValues() = runBlocking {
        val storage=saved();val vault=vault(storage);vault.refresh()
        val output=Json.encodeToString(vault.metadata.value)
        assertFalse(output.contains("SYNTHETIC_SECRET"));assertFalse(output.contains("SYNTHETIC_USER"))
        assertTrue(output.contains("password"));assertTrue(output.contains("https://example.org"))
        assertFalse(record().toString().contains("SYNTHETIC_SECRET"))
    }
    @Test fun exactWebOriginDoesNotAuthorizeSubdomainsPortsOrProtocols() {
        val r=record()
        assertTrue(CredentialPolicy.allows(r,CredentialTarget.Web("https://example.org:443/")))
        for(origin in listOf("https://evil.example.org","http://example.org","https://example.org:444","https://example.org.evil.test"))
            assertFalse(origin,CredentialPolicy.allows(r,CredentialTarget.Web(origin)))
    }
    @Test fun ambiguousOriginsAreRejected() {
        for(origin in listOf("https://user@example.org","https://example.org/path","https://example.org?x=1","https://example.org#x","file:///x","https://*.example.org","https://example.org:0"))
            rejected { CredentialPolicy.origin(origin) }
    }
    @Test fun normalizationAndPageOriginPreserveExactAuthority() {
        assertEquals("https://example.org",CredentialPolicy.origin(" HTTPS://EXAMPLE.ORG:443/ "))
        assertEquals("http://example.org:8080",CredentialPolicy.pageOrigin("http://example.org:8080/path?q=a#f"))
        assertEquals("https://[::1]",CredentialPolicy.pageOrigin("https://[::1]/path"))
    }
    @Test fun appScopeIsExact() {
        assertTrue(CredentialPolicy.allows(record(),CredentialTarget.App("org.example.client")))
        assertFalse(CredentialPolicy.allows(record(),CredentialTarget.App("org.example.client.evil")))
    }
    @Test fun secretUseIsScopedAndRevisionCheckedBeforeDispatch() = runBlocking {
        val v=vault(saved());var calls=0
        assertEquals("filled",v.use("one","password",CredentialTarget.Web("https://example.org"),1) { value ->
            calls++;assertEquals("SYNTHETIC_SECRET",value);"filled"
        })
        rejected { runBlocking { v.use("one","password",CredentialTarget.Web("https://evil.test")) { calls++ } } }
        rejected { runBlocking { v.use("one","password",CredentialTarget.App("org.example.client"),2) { calls++ } } }
        rejected { runBlocking { v.use("one","missing",CredentialTarget.App("org.example.client")) { calls++ } } }
        assertEquals(1,calls)
    }
    @Test fun editorPreservesHiddenFieldsAndWhitespaceExactly() = runBlocking {
        val m=saved();val v=vault(m)
        v.save("one","Updated",mapOf("username" to "  login \n"),emptySet(),setOf("org.example.client"),emptySet(),1)
        v.use("one","username",CredentialTarget.App("org.example.client"),2) { assertEquals("  login \n",it) }
        v.use("one","password",CredentialTarget.App("org.example.client"),2) { assertEquals("SYNTHETIC_SECRET",it) }
    }
    @Test fun staleEditorAndDeleteCannotOverwriteNewerRecord() = runBlocking {
        val m=saved();val v=vault(m)
        v.save("one","Newer",emptyMap(),emptySet(),record().apps,record().origins,1)
        val newer=m.raw
        rejected { runBlocking { v.save("one","Stale",mapOf("password" to "bad"),emptySet(),record().apps,record().origins,1) } }
        rejected { runBlocking { v.delete("one",1) } }
        assertEquals(newer,m.raw)
    }
    @Test fun explicitFieldRemovalAndDelete() = runBlocking {
        val v=vault(saved())
        v.save("one","Login",emptyMap(),setOf("username"),record().apps,emptySet(),1)
        assertEquals(listOf("password"),v.metadata.value.single().fields)
        v.delete("one",2);assertTrue(v.metadata.value.isEmpty())
    }
    @Test fun creatingNewRecordDoesNotNeedOrReuseAnotherIdentity() = runBlocking {
        val v=vault(saved())
        val id=v.save(null,"Second",mapOf("token" to "SYNTHETIC_TOKEN"),emptySet(),emptySet(),setOf("https://SECOND.example.org:443/"),null)
        assertNotEquals("one",id);assertEquals(2,v.metadata.value.size)
        assertEquals(setOf("https://second.example.org"),v.metadata.value.single { it.id==id }.origins)
    }
    @Test fun additiveImportCannotOverwriteAndInvalidBatchIsAllOrNothing() = runBlocking {
        val m=saved();val v=vault(m);val before=m.raw
        rejected { runBlocking { v.ownerImport(listOf(record())) } };assertEquals(before,m.raw)
        rejected { runBlocking { v.ownerImport(listOf(record("two"),record("bad").copy(origins=setOf("*")))) } };assertEquals(before,m.raw)
        v.ownerImport(listOf(record("two")));assertEquals(2,v.metadata.value.size)
    }
    @Test fun invalidRecordsAndOversizedVaultAreRejected() {
        for(r in listOf(record().copy(fields=emptyMap()),record().copy(fields=mapOf("password" to "")),record().copy(apps=emptySet(),origins=emptySet()),record().copy(apps=setOf("org.example;command")),record().copy(revision=0)))
            rejected { CredentialPolicy.validate(r) }
        rejected { CredentialPolicy.validateAll(listOf(record(),record())) }
        rejected { CredentialPolicy.validateAll((1..65).map { record("id$it").copy(fields=mapOf("password" to "a".repeat(65536))) }) }
    }
    @Test fun corruptStorageCannotBeOverwrittenAndErrorsDoNotEchoItsBytes() = runBlocking {
        val m=Memory("CORRUPTED_SYNTHETIC_SECRET");val v=vault(m)
        val failure=rejected { runBlocking { v.refresh() } }
        assertFalse(failure.toString().contains("CORRUPTED_SYNTHETIC_SECRET"));assertNotNull(v.error.value)
        rejected { runBlocking { v.save(null,"New",mapOf("password" to "a"),emptySet(),record().apps,emptySet(),null) } }
        assertEquals("CORRUPTED_SYNTHETIC_SECRET",m.raw)
    }
    @Test fun writeFailureKeepsMetadataAndOldRecords() = runBlocking {
        val m=saved();val v=vault(m);v.refresh();val old=v.metadata.value;val raw=m.raw;m.fail=true
        val failure=rejected { runBlocking { v.save("one","New",mapOf("password" to "replacement"),emptySet(),record().apps,record().origins,1) } }
        assertEquals(old,v.metadata.value);assertEquals(raw,m.raw)
        assertFalse(failure.toString().contains("synthetic secret"))
    }
    @Test fun ownerBoundaryRoundTripPreservesFullVault() = runBlocking {
        val v=vault(saved());val exported=v.ownerExport();val target=vault(Memory())
        target.ownerRestore(exported)
        target.use("one","password",CredentialTarget.Web("https://example.org")) { assertEquals("SYNTHETIC_SECRET",it) }
    }
    @Test fun permissionGroupTracksScreenAndBrowserWithoutExtraRecoveryGate() {
        assertEquals(setOf(ToolPermissionGroup.BROWSER),ToolPermissionPolicy.groups("credential_manager"))
        assertTrue(ToolPermissionPolicy.allowsByGroup(AgentSettings(autoApproveBrowser=true),"credential_manager"))
        assertFalse(ToolPermissionPolicy.allowsByGroup(AgentSettings(autoApproveBrowser=false),"credential_manager"))
        assertTrue("credential_manager" in AgentToolRegistry.SHELL_AND_WRITE_HOST_TOOLS)
        assertTrue("credential_manager" in AgentToolRegistry.COMPACT_CORE_TOOL_NAMES)
        assertEquals("screen",AgentToolRegistry.toolArea("credential_manager"))
    }
    @Test fun observationsRedactValuesAndEncodingsWhilePreservingNumericTags() {
        val scope=CredentialPrivacy.web("https://privacy-test.example")
        val value="SYNTHETIC/secret+value";CredentialPrivacy.protect(scope,value)
        val json=CredentialPrivacy.observation(scope,"""{"tag":12,"label":"$value","nested":["${java.net.URLEncoder.encode(value,"UTF-8")}"]}""")
        val parsed=Json.parseToJsonElement(json).jsonObject
        assertEquals(12,parsed.getValue("tag").jsonPrimitive.int)
        assertEquals("[credential]",parsed.getValue("label").jsonPrimitive.content)
        assertFalse(json.contains("SYNTHETIC"))
        assertEquals("[credential]",CredentialPrivacy.redact(scope,java.util.Base64.getEncoder().encodeToString(value.toByteArray())))
    }
    @Test fun redirectObservationAndPersistedUrlsDoNotEchoKnownValues() {
        val value="SYNTHETIC_QUERY_SECRET";CredentialPrivacy.protect(CredentialPrivacy.web("https://first.example"),value)
        assertFalse(CredentialPrivacy.observationEverywhere("https://second.example?token=$value").contains(value))
        assertEquals("https://second.example",CredentialPrivacy.persistedUrl("https://second.example?token=$value"))
    }
}
