package com.forgemind.app

import com.forgemind.app.agent.*
import com.forgemind.app.data.model.*
import com.forgemind.app.data.sync.ConfigurationSyncPolicy
import com.forgemind.app.llm.*
import com.forgemind.app.ui.screens.settings.SettingsSearchCatalog
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LocalOnlyIsolationTests {

    @Test fun `strict locality classification accepts LAN and rejects cloud, spoofs, public IPv6 and external proxies`() {
        // Private/local endpoints
        assertTrue(ProviderLocalityPolicy.isStrictlyLocalHost("http://127.0.0.1:11434"))
        assertTrue(ProviderLocalityPolicy.isStrictlyLocalHost("http://localhost:11434/v1"))
        assertTrue(ProviderLocalityPolicy.isStrictlyLocalHost("http://ollama.localhost:11434"))
        assertTrue(ProviderLocalityPolicy.isStrictlyLocalHost("http://192.168.1.100:1234/v1"))
        assertTrue(ProviderLocalityPolicy.isStrictlyLocalHost("http://10.0.0.5:8080/v1"))
        assertTrue(ProviderLocalityPolicy.isStrictlyLocalHost("http://172.16.0.1:8000/v1"))
        assertTrue(ProviderLocalityPolicy.isStrictlyLocalHost("http://172.31.255.254:8000/v1"))
        assertTrue(ProviderLocalityPolicy.isStrictlyLocalHost("http://100.64.0.12:11434")) // Tailscale CGNAT
        assertTrue(ProviderLocalityPolicy.isStrictlyLocalHost("http://169.254.1.2:8080"))
        assertTrue(ProviderLocalityPolicy.isStrictlyLocalHost("http://[::1]:11434"))
        assertTrue(ProviderLocalityPolicy.isStrictlyLocalHost("http://[fd00::1]:11434"))
        assertTrue(ProviderLocalityPolicy.isStrictlyLocalHost("http://[fe80::1]:11434"))
        assertTrue(ProviderLocalityPolicy.isStrictlyLocalHost("http://[::ffff:192.168.1.50]:11434"))
        assertTrue(ProviderLocalityPolicy.isStrictlyLocalHost("http://my-rig.local:11434"))
        assertTrue(ProviderLocalityPolicy.isStrictlyLocalHost("http://desktop-pc:11434"))

        // Cloud, public IP, public IPv6, and lookalike spoof hostnames MUST be rejected
        assertFalse(ProviderLocalityPolicy.isStrictlyLocalHost("https://api.openai.com/v1"))
        assertFalse(ProviderLocalityPolicy.isStrictlyLocalHost("https://api.anthropic.com"))
        assertFalse(ProviderLocalityPolicy.isStrictlyLocalHost("https://generativelanguage.googleapis.com"))
        assertFalse(ProviderLocalityPolicy.isStrictlyLocalHost("https://openrouter.ai/api/v1"))
        assertFalse(ProviderLocalityPolicy.isStrictlyLocalHost("http://172.15.0.1:8000/v1"))
        assertFalse(ProviderLocalityPolicy.isStrictlyLocalHost("http://172.32.0.1:8000/v1"))
        assertFalse(ProviderLocalityPolicy.isStrictlyLocalHost("http://100.128.0.1:11434"))
        assertFalse(ProviderLocalityPolicy.isStrictlyLocalHost("http://8.8.8.8:8080/v1"))
        assertFalse(ProviderLocalityPolicy.isStrictlyLocalHost("http://127.evil.com:11434"))
        assertFalse(ProviderLocalityPolicy.isStrictlyLocalHost("http://10.attacker.org/v1"))
        assertFalse(ProviderLocalityPolicy.isStrictlyLocalHost("http://192.168.evil.net/v1"))
        assertFalse(ProviderLocalityPolicy.isStrictlyLocalHost("http://[2606:4700:4700::1111]:443/v1"))
        assertFalse(ProviderLocalityPolicy.isStrictlyLocalHost("http://[::ffff:8.8.8.8]:8080/v1"))
        assertFalse(ProviderLocalityPolicy.isStrictlyLocalHost("2606:4700:4700::1111"))
        assertTrue(ProviderLocalityPolicy.isStrictlyLocalHost("::1"))
        assertTrue(ProviderLocalityPolicy.isStrictlyLocalHost("fd00::1"))
        assertFalse(ProviderLocalityPolicy.isStrictlyLocalHost("http://134744072/v1")) // decimal IP trick (8.8.8.8)

        // Local URL routed through an external HTTP/SOCKS5 proxy (hostname or bare public IPv6) is NOT local
        val lanWithExternalProxy = ProviderConfig(
            providerId = "ollama",
            baseUrl = "http://192.168.1.10:11434",
            proxy = ProviderProxyConfig(mode = ProviderProxyMode.HTTP, host = "proxy.example.com", port = 8080)
        )
        assertFalse(ProviderLocalityPolicy.isLocalOrPrivate(lanWithExternalProxy))
        assertFalse(
            ProviderLocalityPolicy.isLocalOrPrivate(
                lanWithExternalProxy.copy(
                    proxy = ProviderProxyConfig(mode = ProviderProxyMode.SOCKS5, host = "2606:4700:4700::1111", port = 1080)
                )
            )
        )

        val lanWithLocalProxy = lanWithExternalProxy.copy(
            proxy = ProviderProxyConfig(mode = ProviderProxyMode.SOCKS5, host = "127.0.0.1", port = 1080)
        )
        assertTrue(ProviderLocalityPolicy.isLocalOrPrivate(lanWithLocalProxy))

        // LAN provider pointed at a public domain is NOT local
        val lanPointingToPublicDomain = ProviderConfig(
            providerId = "ollama",
            baseUrl = "https://ollama.my-public-server.example.com"
        )
        assertFalse(ProviderLocalityPolicy.isLocalOrPrivate(lanPointingToPublicDomain))
    }

    @Test fun `local-to-cloud fallback NEVER happens silently even when askBeforeModelFallback is false`() {
        val lan1 = ProviderConfig(providerId = "ollama", baseUrl = "http://127.0.0.1:11434", modelId = "qwen2.5:7b")
        val lan2 = ProviderConfig(providerId = "lm_studio", baseUrl = "http://192.168.1.20:1234/v1", modelId = "llama-local")
        val cloud = ProviderConfig(providerId = "openai", apiKeysRaw = "sk-test-fake", baseUrl = "https://api.openai.com/v1", modelId = "gpt-5.4")
        val configs = mapOf(lan1.providerId to lan1, lan2.providerId to lan2, cloud.providerId to cloud)

        val favorites = FallbackModel.fromFavorites(
            tokens = listOf("lm_studio::llama-local", "openai::gpt-5.4"),
            configs = configs,
            localOnlyMode = false
        )
        val seq = ModelFallbackSequence(
            initial = FallbackModel("ollama", "qwen2.5:7b", isLocal = true),
            favorites = favorites,
            localOnlyMode = false
        )

        // Step 1: LAN -> LAN is allowed automatically when askBeforeSwitch == false
        val step1 = seq.afterFailure(askBeforeSwitch = false)!!
        assertEquals("lm_studio", step1.to.providerId)
        assertFalse(step1.crossesToExternal)
        assertFalse(step1.requiresConfirmation)
        seq.accept(step1)

        // Step 2: LAN -> Cloud MUST force mandatory confirmation even though askBeforeSwitch == false
        val step2 = seq.afterFailure(askBeforeSwitch = false)!!
        assertEquals("openai", step2.to.providerId)
        assertTrue("Crossing local -> cloud must set crossesToExternal", step2.crossesToExternal)
        assertTrue("Crossing local -> cloud must set mandatoryGuard", step2.mandatoryGuard)
        assertTrue("Crossing local -> cloud must require explicit confirmation", step2.requiresConfirmation)
    }

    @Test fun `localOnlyMode strips cloud favorites completely and blocks live fallback guard`() {
        val lan = ProviderConfig(providerId = "ollama", baseUrl = "http://127.0.0.1:11434", modelId = "qwen2.5:7b")
        val cloud = ProviderConfig(providerId = "openai", apiKeysRaw = "sk-test-fake", baseUrl = "https://api.openai.com/v1", modelId = "gpt-5.4")
        val configs = mapOf(lan.providerId to lan, cloud.providerId to cloud)

        val favorites = FallbackModel.fromFavorites(
            tokens = listOf("openai::gpt-5.4"),
            configs = configs,
            localOnlyMode = true
        )
        assertTrue("Cloud favorites must be filtered out in localOnlyMode", favorites.isEmpty())

        val seq = ModelFallbackSequence(
            initial = FallbackModel("ollama", "qwen2.5:7b", isLocal = true),
            favorites = listOf(FallbackModel("openai", "gpt-5.4", isLocal = false)),
            localOnlyMode = true
        )
        assertNull("ModelFallbackSequence must return null when only cloud backups exist in localOnlyMode", seq.afterFailure(false))

        // Even if a raw step somehow existed before localOnlyMode was toggled on mid-run, guardFallbackStep blocks it
        val syntheticStep = FallbackStep(
            from = FallbackModel("ollama", "qwen2.5:7b", isLocal = true),
            to = FallbackModel("openai", "gpt-5.4", isLocal = false),
            requiresConfirmation = false,
            mandatoryGuard = false,
            attempt = 1,
            failedSwitches = 0
        )
        assertNull(ProviderLocalityPolicy.guardFallbackStep(lan, cloud, syntheticStep, localOnlyMode = true))

        // Outside localOnlyMode, guardFallbackStep upgrades local -> cloud to mandatory confirmation
        val guarded = ProviderLocalityPolicy.guardFallbackStep(lan, cloud, syntheticStep, localOnlyMode = false)!!
        assertTrue(guarded.crossesToExternal)
        assertTrue(guarded.mandatoryGuard)
        assertTrue(guarded.requiresConfirmation)
    }

    @Test fun `compaction never leaks a local chat to a global cloud compactProviderId`() {
        val lan = ProviderConfig(providerId = "ollama", baseUrl = "http://127.0.0.1:11434", modelId = "qwen2.5:7b")
        val cloud = ProviderConfig(providerId = "openai", apiKeysRaw = "sk-test-fake", baseUrl = "https://api.openai.com/v1", modelId = "gpt-5.4")
        val configs = mapOf(lan.providerId to lan, cloud.providerId to cloud)

        val settingsWithCloudCompactor = AgentSettings(
            compactProviderId = "openai",
            compactModelId = "gpt-5.4",
            localOnlyMode = false
        )
        // Active chat is on LAN -> must keep compaction on LAN even when localOnlyMode is false
        val (p1, m1) = ProviderLocalityPolicy.resolveCompactionTarget(lan, settingsWithCloudCompactor, configs)
        assertEquals("ollama", p1)
        assertEquals("qwen2.5:7b", m1)

        // Active chat is on cloud with localOnlyMode=false -> allowed to use cloud compactProviderId
        val (p2, m2) = ProviderLocalityPolicy.resolveCompactionTarget(cloud, settingsWithCloudCompactor, configs)
        assertEquals("openai", p2)
        assertEquals("gpt-5.4", m2)

        // Active chat on LAN with another LAN compactProviderId -> allowed to stay within LAN
        val lan2 = ProviderConfig(providerId = "lm_studio", baseUrl = "http://192.168.1.5:1234/v1", modelId = "small-summarizer")
        val (p3, m3) = ProviderLocalityPolicy.resolveCompactionTarget(
            lan,
            AgentSettings(compactProviderId = "lm_studio", compactModelId = "small-summarizer", localOnlyMode = true),
            configs + (lan2.providerId to lan2)
        )
        assertEquals("lm_studio", p3)
        assertEquals("small-summarizer", m3)
    }

    @Test fun `simulated LAN failure in localOnlyMode sends ZERO requests to cloud provider`() = runTest {
        val lanServer = MockWebServer()
        val cloudServer = MockWebServer()
        lanServer.start()
        cloudServer.start()
        try {
            // Simulate LAN model outage: HTTP 500 followed by socket disconnect
            lanServer.enqueue(MockResponse().setResponseCode(500).setBody("""{"error":"LAN model crashed"}"""))
            lanServer.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
            cloudServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"choices":[{"message":{"content":"SHOULD NEVER RUN"}}]}"""))

            val lanCfg = ProviderConfig(
                providerId = "lm_studio",
                baseUrl = lanServer.url("/v1").toString(),
                modelId = "local-work-model",
                wireProtocolOverride = WireProtocol.OPENAI_COMPAT,
                readTimeoutSec = 5
            )
            // Cloud provider config (external host OR external proxy)
            val cloudCfgViaExternalProxy = ProviderConfig(
                providerId = "openai",
                apiKeysRaw = "sk-synthetic-not-real",
                baseUrl = cloudServer.url("/v1").toString(),
                modelId = "gpt-5.4",
                wireProtocolOverride = WireProtocol.OPENAI_COMPAT,
                proxy = ProviderProxyConfig(mode = ProviderProxyMode.HTTP, host = "cloud-gateway.invalid", port = 8080)
            )
            val cloudCfgPublicUrl = ProviderConfig(
                providerId = "openai",
                apiKeysRaw = "sk-synthetic-not-real",
                baseUrl = "https://api.openai.com/v1",
                modelId = "gpt-5.4"
            )

            assertTrue(ProviderLocalityPolicy.isLocalOrPrivate(lanCfg))
            assertFalse(ProviderLocalityPolicy.isLocalOrPrivate(cloudCfgViaExternalProxy))
            assertFalse(ProviderLocalityPolicy.isLocalOrPrivate(cloudCfgPublicUrl))

            val router = LlmRouter(isLocalOnlyMode = { true })
            val messages = listOf(LlmWireMessage(role = LlmRole.USER, content = "Analyze local working file output"))

            // 1. Attempt LAN model -> fails against lanServer (HTTP 500 + retry disconnect)
            val lanEvents = router.streamChat(lanCfg, messages, emptyList()).toList()
            assertTrue("LAN failure must emit an error event", lanEvents.any { it is LlmStreamEvent.Error })
            assertTrue("LAN server should receive the request (got ${lanServer.requestCount})", lanServer.requestCount >= 1)

            // 2. Fallback ring in localOnlyMode with askBeforeModelFallback=false returns NO cloud candidate
            val configs = mapOf("lm_studio" to lanCfg, "openai" to cloudCfgViaExternalProxy)
            val fallbacks = ModelFallbackSequence(
                initial = FallbackModel("lm_studio", "local-work-model", isLocal = true),
                favorites = FallbackModel.fromFavorites(listOf("openai::gpt-5.4"), configs, localOnlyMode = true),
                localOnlyMode = true
            )
            assertNull("No fallback to cloud in local-only mode", fallbacks.afterFailure(askBeforeSwitch = false))

            // 3. Even a direct call to LlmRouter (e.g. from delegation/compaction/testConnection) for any cloud provider is blocked BEFORE network I/O
            val blockedStream = router.streamChat(cloudCfgViaExternalProxy, messages, emptyList()).toList()
            val blockedErr = blockedStream.filterIsInstance<LlmStreamEvent.Error>().single()
            assertFalse("Blocked local-only error must not be retryable", blockedErr.retryable)
            assertTrue(blockedErr.message.contains("Local-only mode"))

            val blockedComplete = router.completeOnce(cloudCfgPublicUrl, "sys", "secret work content")
            assertTrue(blockedComplete.isFailure)

            val blockedTest = router.testConnection(cloudCfgViaExternalProxy)
            assertFalse(blockedTest.success)

            // Final invariant: ZERO requests ever reached the cloud server
            assertEquals("Cloud server must receive 0 requests", 0, cloudServer.requestCount)
        } finally {
            lanServer.shutdown()
            cloudServer.shutdown()
        }
    }

    @Test fun `simulated LAN failure with localOnlyMode=false and askBeforeModelFallback=false still pauses before cloud`() = runTest {
        val lanCfg = ProviderConfig(providerId = "ollama", baseUrl = "http://127.0.0.1:11434", modelId = "qwen2.5:7b")
        val cloudCfg = ProviderConfig(providerId = "openai", apiKeysRaw = "sk-synthetic", baseUrl = "https://api.openai.com/v1", modelId = "gpt-5.4")
        val configs = mapOf("ollama" to lanCfg, "openai" to cloudCfg)

        val fallbacks = ModelFallbackSequence(
            initial = FallbackModel("ollama", "qwen2.5:7b", isLocal = true),
            favorites = FallbackModel.fromFavorites(listOf("openai::gpt-5.4"), configs, localOnlyMode = false),
            localOnlyMode = false
        )
        val rawStep = fallbacks.afterFailure(askBeforeSwitch = false)!!
        val step = ProviderLocalityPolicy.guardFallbackStep(lanCfg, cloudCfg, rawStep, localOnlyMode = false)!!
        assertTrue(step.requiresConfirmation)
        assertTrue(step.crossesToExternal)

        // Verify approval gate blocks cloud dispatch until explicit owner consent
        val gate = ModelFallbackApproval()
        var cloudCalled = false
        val job = async {
            val allowed = gate.await(PendingModelFallback("req-1", "s1", step))
            if (allowed) cloudCalled = true
        }
        runCurrent()
        assertFalse("Cloud must NOT be called before explicit consent", cloudCalled)
        assertTrue(gate.pending.value!!.step.crossesToExternal)
        gate.resolve("req-1", false)
        job.await()
        assertFalse("Cloud must NOT be called when owner declines", cloudCalled)
    }

    @Test fun `localOnlyMode persists in AgentSettings, is whitelisted in ConfigurationSyncPolicy, and is searchable`() {
        val legacy = LlmHttpFactory.json.decodeFromString<AgentSettings>("{}")
        assertFalse(legacy.localOnlyMode)
        val encoded = LlmHttpFactory.json.encodeToString(legacy.copy(localOnlyMode = true))
        assertTrue(LlmHttpFactory.json.decodeFromString<AgentSettings>(encoded).localOnlyMode)
        assertTrue("localOnlyMode" in ConfigurationSyncPolicy.agentFields)
        assertTrue(SettingsSearchCatalog.entries.any { it.id == "agent_local_only" })
    }
}
