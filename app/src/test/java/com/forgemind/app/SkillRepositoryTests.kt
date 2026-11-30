package com.forgemind.app

import com.forgemind.app.data.skills.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SkillRepositoryTests {
    private class Memory(var raw: String?=null): SkillBackend {
        var fail=false
        override fun read()=raw
        override fun write(value: String) { if(fail) error("failed");raw=value }
    }
    private fun rejected(block: ()->Unit) { try { block() } catch(_: Exception) { return };error("Expected rejection") }
    private fun bundle()=SkillBundle(name="Review",instructions="Literal instructions \n",script="return await tools.file_read(input);",capabilities=listOf(SkillCapability("file_read")))
    private fun zip(vararg entries: Pair<String,String>): ByteArray {
        val out=ByteArrayOutputStream();ZipOutputStream(out).use { zip -> entries.forEach { (name,body) ->
            zip.putNextEntry(ZipEntry(name));zip.write(body.toByteArray());zip.closeEntry()
        } };return out.toByteArray()
    }
    @Test fun importIsDisabledAndCannotSelfGrant()=runBlocking {
        val repo=SkillRepository(Memory());val record=repo.stage(bundle(),"https://source.example/skill.json")
        assertFalse(record.approved);assertFalse(record.enabled);assertNull(record.approvedDigest);assertTrue(record.granted.isEmpty())
        assertEquals(SkillPolicy.digest(bundle()),record.digest)
    }
    @Test fun exactDigestAndRevisionMustBeReviewed()=runBlocking {
        val repo=SkillRepository(Memory());val record=repo.stage(bundle(),"owner")
        rejected { runBlocking { repo.approve(record.id,record.revision,"wrong",record.bundle.capabilities,setOf("file_read")) } }
        rejected { runBlocking { repo.approve(record.id,record.revision+1,record.digest,record.bundle.capabilities,setOf("file_read")) } }
        repo.approve(record.id,record.revision,record.digest,record.bundle.capabilities,setOf("file_read"))
        assertTrue(repo.read(record.id).approved)
    }
    @Test fun updatesAlwaysLosePriorApprovalEvenForIdenticalContent()=runBlocking {
        val repo=SkillRepository(Memory());val old=repo.stage(bundle(),"owner")
        repo.approve(old.id,old.revision,old.digest,old.bundle.capabilities,setOf("file_read"));val approved=repo.read(old.id)
        val updated=repo.stage(bundle(),"owner-update",approved.id,approved.revision)
        assertFalse(updated.approved);assertTrue(updated.granted.isEmpty());assertEquals(approved.revision+1,updated.revision)
        rejected { runBlocking { repo.requireCurrent(approved) } }
    }
    @Test fun staleUpdateDeleteAndDisableDoNotOverwriteNewerData()=runBlocking {
        val memory=Memory();val repo=SkillRepository(memory);val old=repo.stage(bundle(),"owner")
        repo.approve(old.id,old.revision,old.digest,emptyList(),setOf("file_read"));val current=memory.raw
        rejected { runBlocking { repo.stage(bundle(),"old",old.id,old.revision) } }
        rejected { runBlocking { repo.delete(old.id,old.revision) } }
        rejected { runBlocking { repo.disable(old.id,old.revision) } }
        assertEquals(current,memory.raw)
    }
    @Test fun declaredCapabilitiesAreAnUpperBoundNotAnAutomaticGrant()=runBlocking {
        val repo=SkillRepository(Memory());val r=repo.stage(bundle(),"owner")
        rejected { runBlocking { repo.approve(r.id,r.revision,r.digest,listOf(SkillCapability("file_write")),setOf("file_read","file_write")) } }
        rejected { runBlocking { repo.approve(r.id,r.revision,r.digest,r.bundle.capabilities,emptySet()) } }
        repo.approve(r.id,r.revision,r.digest,emptyList(),setOf("file_read"));assertTrue(repo.read(r.id).granted.isEmpty())
    }
    @Test fun tamperedSnapshotOrGrantCannotLoad()=runBlocking {
        val repo=SkillRepository(Memory());val r=repo.stage(bundle(),"owner")
        val invalid=r.copy(bundle=r.bundle.copy(script="return 'changed';"))
        rejected { SkillPolicy.validateRecord(invalid) }
        rejected { SkillPolicy.validateRecord(r.copy(granted=listOf(SkillCapability("file_write")))) }
        rejected { SkillPolicy.validateRecord(r.copy(enabled=true)) }
    }
    @Test fun restorePreservesContentButClearsImportedTrust()=runBlocking {
        val repo=SkillRepository(Memory());val r=repo.stage(bundle(),"owner")
        repo.approve(r.id,r.revision,r.digest,r.bundle.capabilities,setOf("file_read"));val exported=repo.ownerExport()
        val target=SkillRepository(Memory());target.ownerRestore(exported)
        val restored=target.read(r.id);assertFalse(restored.approved);assertTrue(restored.granted.isEmpty());assertEquals(r.bundle,restored.bundle)
        target.ownerRestore(exported,restoreTrust=true);assertTrue(target.read(r.id).approved)
    }
    @Test fun corruptLibraryNeverBecomesAnEmptyOverwrite()=runBlocking {
        val m=Memory("CORRUPT");val repo=SkillRepository(m)
        rejected { runBlocking { repo.refresh() } };assertTrue(repo.error.value)
        rejected { runBlocking { repo.stage(bundle(),"owner") } };assertEquals("CORRUPT",m.raw)
    }
    @Test fun failedSaveKeepsPreviousLibraryAndMetadata()=runBlocking {
        val m=Memory();val repo=SkillRepository(m);repo.stage(bundle(),"owner");val raw=m.raw;val records=repo.records.value;m.fail=true
        rejected { runBlocking { repo.stage(bundle().copy(name="Another"),"owner") } }
        assertEquals(raw,m.raw);assertEquals(records,repo.records.value)
    }
    @Test fun disableAndDeleteInvalidateRunningSnapshot()=runBlocking {
        val repo=SkillRepository(Memory());val r=repo.stage(bundle(),"owner");repo.approve(r.id,r.revision,r.digest,emptyList(),setOf("file_read"))
        val current=repo.read(r.id);repo.disable(current.id,current.revision)
        rejected { runBlocking { repo.requireCurrent(current) } }
        val disabled=repo.read(r.id);repo.delete(disabled.id,disabled.revision);assertTrue(repo.records.value.isEmpty())
    }
    @Test fun digestIsCanonicalForMapAndCapabilityOrderButPinsEveryContentByte() {
        val first=bundle().copy(resources=linkedMapOf("b.md" to "B","a.md" to "A"),capabilities=listOf(SkillCapability("file_read"),SkillCapability("file_info")))
        val reordered=first.copy(resources=linkedMapOf("a.md" to "A","b.md" to "B"),capabilities=first.capabilities.reversed())
        assertEquals(SkillPolicy.digest(first),SkillPolicy.digest(reordered))
        assertNotEquals(SkillPolicy.digest(first),SkillPolicy.digest(first.copy(instructions=first.instructions+" ")))
    }
    @Test fun markdownFrontmatterIsNotExecutableConfiguration() {
        val original="---\nname: Test skill\ndescription: A test\ntools: [run_command]\n---\n# Body\nDo this.\n"
        val b=SkillPackageReader.parse(original.toByteArray(),"SKILL.md")
        assertEquals("Test skill",b.name);assertEquals(original,b.instructions);assertTrue(b.capabilities.isEmpty());assertEquals("",b.script)
    }
    @Test fun jsonPackageHasAnExplicitExecutableContract() {
        val original=bundle();assertEquals(original,SkillPackageReader.parse(SkillPolicy.json.encodeToString(original).toByteArray(),"x.json"))
        rejected { SkillPackageReader.parse("""{"name":"Bad","instructions":"x","unknown":true}""".toByteArray(),"x.json") }
    }
    @Test fun zipKeepsResourcesButNeverAutoRunsBundledScripts() {
        val b=SkillPackageReader.parse(zip("sample/SKILL.md" to "# Test\nInstructions", "sample/scripts/main.js" to "return 'not autorun';"),"skill.zip")
        assertEquals("",b.script);assertEquals("return 'not autorun';",b.resources["scripts/main.js"])
    }
    @Test fun zipManifestPreservesDeclaredWorkflowAndTextResources() {
        val b=bundle();val parsed=SkillPackageReader.parse(zip("pack/forgemind-skill.json" to SkillPolicy.json.encodeToString(b),"pack/reference.md" to "Reference"),"skill.zip")
        assertEquals(b.script,parsed.script);assertEquals(b.capabilities,parsed.capabilities);assertEquals("Reference",parsed.resources["reference.md"])
    }
    @Test fun zipTraversalMultipleSkillsAndOversizeAreRejected() {
        for(path in listOf("../SKILL.md","/SKILL.md","C:/SKILL.md","a/../SKILL.md","a\\SKILL.md")) rejected { SkillPackageReader.parse(zip(path to "x"),"x.zip") }
        rejected { SkillPackageReader.parse(zip("a/SKILL.md" to "x","b/SKILL.md" to "y"),"x.zip") }
        rejected { SkillPackageReader.parse(zip("SKILL.md" to "x".repeat(SkillPolicy.MAX_PACKAGE_BYTES+1)),"x.zip") }
        rejected { SkillPackageReader.parse(byteArrayOf(0xc3.toByte(),0x28),"x.md") }
    }
    @Test fun packageCannotDeclareNestedRunnersOrWildcardMcpTargets() {
        for(tool in SkillPolicy.deniedTools) rejected { SkillPolicy.validate(bundle().copy(capabilities=listOf(SkillCapability(tool)))) }
        rejected { SkillPolicy.validate(bundle().copy(capabilities=listOf(SkillCapability("mcp_call_tool")))) }
        rejected { SkillPolicy.validate(bundle().copy(capabilities=listOf(SkillCapability("file_read"),SkillCapability("file_read")))) }
    }
    @Test fun githubRootUsesManifestThenMarkdownSnapshotWithoutAutoDependencies()=runBlocking {
        val requested=mutableListOf<String>()
        val (bundle,source)=SkillPackageReader.download("https://github.com/owner/repo.git") { url ->
            requested+=url
            if(url.endsWith("forgemind-skill.json")) SkillPackageReader.SourceResponse(404)
            else SkillPackageReader.SourceResponse(200,"# Root skill\nPinned text".toByteArray())
        }
        assertEquals(2,requested.size);assertEquals("Root skill",bundle.name)
        assertEquals("https://raw.githubusercontent.com/owner/repo/HEAD/SKILL.md",source)
        assertTrue(bundle.script.isEmpty());assertTrue(bundle.capabilities.isEmpty())
    }
    @Test fun sourceRedirectCannotDowngradeHttpsOrFollowUnboundedChain()=runBlocking {
        rejected { runBlocking { SkillPackageReader.download("https://example.org/skill.json") {
            SkillPackageReader.SourceResponse(302,location="http://example.org/skill.json")
        } } }
        var requests=0
        rejected { runBlocking { SkillPackageReader.download("https://example.org/skill.json") {
            requests++;SkillPackageReader.SourceResponse(302,location="https://example.org/skill.json")
        } } }
        assertEquals(4,requests)
    }
    @Test fun repositoryUrlResolvesPinnedFileWithoutRunningRemoteCode() {
        assertEquals("https://raw.githubusercontent.com/owner/repo/HEAD/SKILL.md",SkillPackageReader.normalizedSource("https://github.com/owner/repo"))
        assertEquals("https://raw.githubusercontent.com/owner/repo/main/sub/SKILL.md",SkillPackageReader.normalizedSource("https://github.com/owner/repo/blob/main/sub/SKILL.md"))
        for(url in listOf("http://example.org/x","https://secret@example.org/x","https://github.com/owner/repo/tree/main/sub","file:///x","https://example.org/file?token=secret")) rejected { SkillPackageReader.normalizedSource(url) }
    }
}
