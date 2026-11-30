package com.forgemind.app

import com.forgemind.app.data.archive.*
import com.forgemind.app.data.config.*
import com.forgemind.app.data.credentials.*
import com.forgemind.app.data.skills.*
import org.junit.Assert.*
import org.junit.Test

internal fun configuration(label:String="before")=ConfigurationDocument(settings=PortableSettings(
    strings=mapOf("synthetic" to label),secrets=mapOf("api_key_a" to "$label-PRIVATE_END"),proxySecrets=emptyMap()),
    mcpServers=emptyList(),sshProfiles=emptyList(),language="en",credentials=emptyList(),skills=emptyList())
class ConfigurationDocumentsTests {
    @Test fun allTypedSettingsAndLongUnicodeRoundTripWithoutTruncation() {
        val text="世界🙂".repeat(30000)+"TEXT_END"
        val value=configuration().copy(settings=PortableSettings(strings=mapOf("long" to text),booleans=mapOf("b" to true),
            ints=mapOf("i" to Int.MAX_VALUE),longs=mapOf("l" to Long.MAX_VALUE),floats=mapOf("f" to 1.5f),doubles=mapOf("d" to 1.25),stringSets=mapOf("s" to setOf("a","世界"))))
        assertEquals(value,ConfigurationDocuments.decode(ConfigurationDocuments.encode(value)))
    }
    @Test fun legacyFilesKeepLibrariesWhenThoseSectionsWereNotExported() {
        for(version in 1..4){val before=configuration();val imported=configuration("after").copy(version=version,credentials=null,skills=null)
            val after=ConfigurationDocuments.desired(imported,before);assertEquals(before.credentials,after.credentials);assertEquals(before.skills,after.skills)}
    }
    @Test fun desiredImportedSkillsLoseTrustExactlyOnce() {
        val bundle=SkillBundle(name="Synthetic",instructions="Read a local note")
        val skill=SkillRecord("one",bundle,SkillPolicy.digest(bundle),"test",revision=3,approvedDigest=SkillPolicy.digest(bundle),enabled=true)
        val after=ConfigurationDocuments.desired(configuration("after").copy(skills=listOf(skill)),configuration())
        assertEquals(4L,after.skills!!.single().revision);assertFalse(after.skills.single().enabled);assertNull(after.skills.single().approvedDigest)
        assertEquals(after,ConfigurationDocuments.decode(ConfigurationDocuments.encode(after)))
    }
    @Test fun unavailableFileGrantsAreDroppedButOtherSettingsRemain() {
        val imported=configuration().copy(language="RU",settings=PortableSettings(strings=mapOf("active_session_id" to "old","saf_tree_uri" to "content://old","editor_theme" to "test")))
        val after=ConfigurationDocuments.desired(imported,configuration());assertEquals(mapOf("editor_theme" to "test"),after.settings.strings);assertEquals("ru",after.language)
    }
    @Test fun skillRevisionOverflowIsRejectedInsteadOfWrapping() {
        val bundle=SkillBundle(name="Synthetic",instructions="read")
        val skill=SkillRecord("one",bundle,SkillPolicy.digest(bundle),"test",revision=Long.MAX_VALUE)
        assertThrows(ArithmeticException::class.java){ConfigurationDocuments.desired(configuration().copy(skills=listOf(skill)),configuration())}
    }
    @Test fun previewIsNotAppliedAndClosingItInvalidatesThePayload() {
        val source=configuration("new");val password="synthetic-password-123".toCharArray()
        val encrypted=SettingsBackupCipher.encrypt(ConfigurationDocuments.encode(source),password)
        val preview=ConfigurationDocuments.preview(encrypted,password){}
        assertEquals(0,preview.review.mcp);assertFalse(preview.toString().contains("PRIVATE_END"));preview.close()
        assertThrows(IllegalStateException::class.java){preview.value()}
    }
    @Test fun malformedUnicodeAndUnsupportedVersionAreRejectedWithoutLeakingInput() {
        assertThrows(IllegalArgumentException::class.java){ConfigurationDocuments.decode(byteArrayOf(0xc3.toByte(),0x28))}
        val failure=assertThrows(IllegalArgumentException::class.java){ConfigurationDocuments.decode(ConfigurationDocuments.encode(configuration("PRIVATE_END").copy(version=900)))}
        assertFalse(failure.toString().contains("PRIVATE_END"))
    }
    @Test fun plannedProtectedReplacementRetainsConflictAndAllDisplacedValues() {
        val store=ProtectedSecrets(TestSecretBackend(mapOf("api_key_a" to "old")),TestLegacySecrets())
        val before=store.all;val planned=store.plannedReplacement(mapOf("api_key_a" to "new"),mapOf("api_key_a" to "inline-old","voice_stt_key" to "voice"))
        assertEquals(before,store.all);assertEquals("voice",planned["voice_stt_key"])
        store.edit().clear().apply{planned.forEach{(k,v)->putString(k,v)}}.commit()
        assertTrue(store.recoveryMatches(planned,store.all));assertTrue(store.inspect().versions.count{it.key=="api_key_a"}>=3)
        store.edit().clear().apply{before.forEach{(k,v)->putString(k,v)}}.commit()
        assertTrue(store.recoveryMatches(before,store.all));assertEquals("old",store.getString("api_key_a"))
    }
}
