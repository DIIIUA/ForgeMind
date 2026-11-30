package com.forgemind.app

import com.forgemind.app.data.credentials.CredentialBackend
import com.forgemind.app.data.prefs.*
import com.forgemind.app.data.model.*
import com.forgemind.app.data.archive.*
import com.forgemind.app.llm.*
import com.forgemind.app.agent.team.AgentTeamPolicy
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class ProviderProxySecretsTests {
    private class Memory(var raw: String?=null): CredentialBackend {
        var reads=0;var fail=false
        override fun read():String? { reads++;return raw }
        override fun write(value: String) { if(fail) error("SYNTHETIC_PRIVATE_WRITE_ERROR");raw=value }
    }
    private fun rejected(block: ()->Unit): Exception { try {block()} catch(e: Exception){return e};error("Expected failure") }
    private fun proxy()=ProviderProxyConfig(ProviderProxyMode.HTTP,"proxy.example",8080,true,"SYNTHETIC_USER","SYNTHETIC_PASSWORD")
    @Test fun legacyProviderJsonDefaultsToSystemNetworking() {
        val cfg=Json.decodeFromString<ProviderConfig>("""{"providerId":"custom_test"}""")
        assertEquals(ProviderProxyConfig(),cfg.proxy)
        assertNull(Json.decodeFromString<PortableSettings>("{}").proxySecrets)
    }
    @Test fun plainProviderSettingsExcludeBothCredentialsAndTransientFailureState() {
        val saved=ProviderConfig("custom_test",proxy=proxy().copy(credentialsAvailable=false))
        val raw=Json.encodeToString(saved.copy(apiKeysRaw="",proxy=saved.proxy.withoutSecrets()))
        assertFalse(raw.contains("SYNTHETIC_USER"));assertFalse(raw.contains("SYNTHETIC_PASSWORD"));assertFalse(raw.contains("credentialsAvailable"))
        assertTrue(raw.contains("proxy.example"));assertTrue(raw.contains("authEnabled"))
    }
    @Test fun authFailureCannotSilentlyBecomeAnUnauthenticatedOrDirectRoute() {
        val store=ProviderProxySecrets(Memory())
        val hydrated=store.hydrate("one",proxy().withoutSecrets())
        assertEquals(ProviderProxyMode.HTTP,hydrated.mode);assertTrue(hydrated.authEnabled);assertFalse(hydrated.credentialsAvailable)
        rejected { LlmHttpFactory.clientForConfig(ProviderConfig("custom_test",proxy=hydrated)) }
    }
    @Test fun corruptSecretsCannotBeOverwrittenAndRawDataNeverAppearsInTheError() {
        val memory=Memory("CORRUPT_SYNTHETIC_SECRET");val store=ProviderProxySecrets(memory)
        val error=rejected { store.put("one",ProviderProxyCredential("user","secret")) }
        assertEquals("CORRUPT_SYNTHETIC_SECRET",memory.raw);assertFalse(error.toString().contains("CORRUPT_SYNTHETIC_SECRET"))
    }
    @Test fun writeFailureRetainsPriorSecretAndReportsNoBackendText() {
        val memory=Memory();val store=ProviderProxySecrets(memory);store.put("one",ProviderProxyCredential("u","first"));val old=memory.raw;memory.fail=true
        val error=rejected {store.put("one",ProviderProxyCredential("u","second"))}
        assertEquals(old,memory.raw);assertFalse(error.toString().contains("SYNTHETIC_PRIVATE_WRITE_ERROR"))
    }
    @Test fun bulkHydrationUsesOneReadAndNeverLeaksSecretsBetweenProviders() {
        val memory=Memory();val store=ProviderProxySecrets(memory)
        store.put("one",ProviderProxyCredential("first-user","first-password"));store.put("two",ProviderProxyCredential("second-user","second-password"));memory.reads=0
        val result=store.hydrateAll(listOf("one","two","three").associateWith { ProviderConfig(it,proxy=proxy().withoutSecrets()) })
        assertEquals(1,memory.reads);assertEquals("first-password",result.getValue("one").proxy.password);assertEquals("second-password",result.getValue("two").proxy.password)
        assertFalse(result.getValue("three").proxy.credentialsAvailable)
    }
    @Test fun ordinaryProvidersDoNotRequireProxyKeystoreAccess() {
        val memory=Memory("CORRUPT");val result=ProviderProxySecrets(memory).hydrateAll(mapOf("direct" to ProviderConfig("direct")))
        assertEquals(0,memory.reads);assertEquals(ProviderProxyMode.SYSTEM,result.getValue("direct").proxy.mode)
    }
    @Test fun removingOneCredentialDoesNotTouchOtherProviders() {
        val store=ProviderProxySecrets(Memory());store.put("one",ProviderProxyCredential("u1","p1"));store.put("two",ProviderProxyCredential("u2","p2"))
        store.put("one",null);assertEquals(setOf("two"),store.snapshot().keys)
        store.remove(setOf("two"));assertTrue(store.snapshot().isEmpty())
    }
    @Test fun ownerEncryptedBackupRoundTripPreservesProxySecretsSeparatelyFromMetadata() {
        val store=ProviderProxySecrets(Memory());store.put("one",ProviderProxyCredential("SYNTHETIC_USER","SYNTHETIC_PASSWORD"))
        val metadata=Json.encodeToString(mapOf("one" to ProviderConfig("one",proxy=proxy().withoutSecrets())))
        val portable=PortableSettings(strings=mapOf("provider_configs_json" to metadata),proxySecrets=store.snapshot())
        val plain=Json.encodeToString(portable).toByteArray();val password="synthetic-export-password".toCharArray()
        val encrypted=SettingsBackupCipher.encrypt(plain,password)
        assertFalse(encrypted.toString(Charsets.ISO_8859_1).contains("SYNTHETIC_PASSWORD"))
        val decoded=Json.decodeFromString<PortableSettings>(SettingsBackupCipher.decrypt(encrypted,password).toString(Charsets.UTF_8))
        assertFalse(decoded.strings.getValue("provider_configs_json").contains("SYNTHETIC_PASSWORD"))
        assertEquals("SYNTHETIC_PASSWORD",decoded.proxySecrets!!.getValue("one").password)
    }
    @Test fun diagnosticAndWorkerErrorsRedactRawBasicAndEncodedCredentials() {
        val config=ProviderConfig("provider",proxy=proxy())
        val forms=ProviderProxyPolicy.sensitiveValues(config.proxy)
        val message=forms.joinToString(" | ")
        val cleaned=ProviderProxyPolicy.redact(config.proxy,message)
        for(value in forms) {assertFalse(value,cleaned.contains(value));assertFalse(value,AgentTeamPolicy.errorDetail(message,config).contains(value))}
        assertFalse(RequestLabels(config).clean(message).contains("SYNTHETIC_PASSWORD"))
        assertFalse(config.proxy.toString().contains("SYNTHETIC_PASSWORD"));assertFalse(ProviderProxyCredential("u","secret").toString().contains("secret"))
    }
    @Test fun hostAndCredentialValidationRejectsUrlsInjectionAndInvalidPorts() {
        for(host in listOf("https://proxy.example","proxy.example:8080","u:p@proxy.example","bad host","../proxy","proxy.example/path")) rejected {ProviderProxyConfig.normalizeHost(host)}
        assertEquals("xn--e1afmkfd.xn--p1ai",ProviderProxyConfig.normalizeHost("пример.рф"))
        assertEquals("::1",ProviderProxyConfig.normalizeHost("[::1]"))
        for(port in listOf(-1,0,65536)) rejected {proxy().copy(port=port).validate()}
        rejected {proxy().copy(username="user:other").validate()};rejected {proxy().copy(password="p\r\nheader").validate()}
        rejected {proxy().copy(mode=ProviderProxyMode.SOCKS5).validate()}
    }
    @Test fun cacheIdentitySeparatesOwnerRouteCredentialsAndAvailabilityWithoutExposingThem() {
        val base=ProviderConfig("one",proxy=proxy());val key=ProviderProxyPolicy.cacheIdentity(base)
        assertEquals(key,ProviderProxyPolicy.cacheIdentity(base));assertFalse(key.contains("SYNTHETIC"))
        for(cfg in listOf(base.copy(providerId="two"),base.copy(proxy=base.proxy.copy(password="new")),base.copy(proxy=base.proxy.copy(port=8081)),base.copy(proxy=base.proxy.copy(credentialsAvailable=false))))
            assertNotEquals(key,ProviderProxyPolicy.cacheIdentity(cfg))
    }
}
