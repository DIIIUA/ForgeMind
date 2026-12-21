package com.forgemind.app

import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.data.model.*
import com.forgemind.app.agent.FallbackModel
import com.forgemind.app.agent.ModelFallbackSequence
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class NewChatModelPolicyTests {
    private val configs=mapOf("text-a" to ProviderConfig("text-a",modelId="agent-a"),
        "text-b" to ProviderConfig("text-b",modelId="agent-b"))
    private val spark=ChatSessionEntity("spark","Voice",providerId="speech_live",modelId="gemini-live",
        chatMode="spark",sparkConfigJson="{\"speechConnectionId\":\"voice\"}")
    private fun choose(parent:ChatSessionEntity?=spark, settings:AgentSettings=AgentSettings(),
        provider:String?=null,model:String?=null)=NewChatModelPolicy.resolve(configs,"text-a",settings,parent,provider,model)

    @Test fun sparkChildUsesAnOrdinaryConfiguredAiModelInsteadOfVoiceConnection() {
        assertEquals(ChatModelChoice("text-a","agent-a"),choose())
        assertEquals("gemini-live",spark.modelId);assertEquals("spark",spark.chatMode)
    }
    @Test fun linkedAiCredentialsStillDoNotMakeAParentsLiveModelAValidDefaultForItsChild() {
        val linked=spark.copy(providerId="text-a")
        assertEquals(ChatModelChoice("text-a","agent-a"),choose(linked))
    }
    @Test fun ordinaryParentModelIsPreservedWithoutANewFixedDefault() {
        val parent=ChatSessionEntity("parent","Text",providerId="text-b",modelId="preset-b")
        assertEquals(ChatModelChoice("text-b","preset-b"),choose(parent))
    }
    @Test fun fixedNewChatDefaultsApplyToUiSparkAndOrdinaryChildren() {
        val settings=AgentSettings(newChatProviderId="text-b",newChatModelId="pinned-b")
        for(parent in listOf(null,spark,ChatSessionEntity("p","P",providerId="text-a",modelId="other")))
            assertEquals(ChatModelChoice("text-b","pinned-b"),choose(parent,settings))
    }
    @Test fun modelOrProviderOverridesAreExplicitAndDoNotModifyExistingConnections() {
        val settings=AgentSettings(newChatProviderId="text-b",newChatModelId="pinned-b")
        assertEquals(ChatModelChoice("text-a","explicit-a"),choose(settings=settings,provider="text-a",model="explicit-a"))
        assertEquals(ChatModelChoice("text-a","agent-a"),choose(settings=settings,provider="text-a"))
        assertEquals(ChatModelChoice("text-b","explicit-b"),choose(settings=settings,model="explicit-b"))
        assertEquals("agent-a",configs.getValue("text-a").modelId)
    }
    @Test fun removedOrUnknownProviderFailsInsteadOfCreatingANonworkingOrUnexpectedChat() {
        assertThrows(IllegalStateException::class.java) {choose(provider="speech_live")}
        assertThrows(IllegalStateException::class.java) {choose(settings=AgentSettings(newChatProviderId="deleted"))}
        assertThrows(IllegalStateException::class.java) {NewChatModelPolicy.resolve(emptyMap(),"absent",AgentSettings(),spark)}
    }
    @Test fun blankPinnedModelUsesThatExistingConnectionsSelectedModel() {
        assertEquals(ChatModelChoice("text-b","agent-b"),choose(settings=AgentSettings(newChatProviderId="text-b")))
    }
    @Test fun newSessionAlwaysHasOrdinaryModeAndNoCopiedVoiceConfiguration() {
        val result=NewChatModelPolicy.ordinary(spark.copy(id="new"),choose())
        assertEquals("chat",result.chatMode);assertEquals("{}",result.sparkConfigJson)
        assertFalse(result.isSparkDialogue());assertEquals("text-a",result.providerId)
        assertEquals("spark",spark.chatMode)
    }
    @Test fun localOnlyPolicyIsSharedWithExistingExecutionRules() {
        val local=ProviderConfig("local",baseUrl="http://127.0.0.1:8000/v1",modelId="local-model",isUserCreated=true)
        val cloud=ProviderConfig("cloud",baseUrl="https://example.com/v1",modelId="remote",isUserCreated=true)
        assertEquals("local",NewChatModelPolicy.resolve(mapOf("local" to local),"local",AgentSettings(localOnlyMode=true),spark).providerId)
        assertThrows(IllegalArgumentException::class.java) {NewChatModelPolicy.resolve(mapOf("cloud" to cloud),"cloud",AgentSettings(localOnlyMode=true),spark)}
    }
    @Test fun oldSettingsRemainCompatibleAndNewDefaultsContainOnlyReferences() {
        val old=Json.decodeFromString<AgentSettings>("{}")
        assertEquals("",old.newChatProviderId);assertEquals("",old.newChatModelId)
        val settings=old.copy(newChatProviderId="text-a",newChatModelId="alias")
        val text=Json.encodeToString(AgentSettings.serializer(),settings)
        assertEquals(settings,Json.decodeFromString<AgentSettings>(text))
        assertFalse(text.contains("apiKeysRaw"));assertFalse(text.contains("speechConnectionId"))
    }
    @Test fun existingFavoritesFallbackWorksForTheSelectedNewChatWithoutAnotherRotationEngine() {
        val selected=choose()
        val favorites=FallbackModel.fromFavorites(listOf("text-b::backup-b"),configs)
        val existing=ModelFallbackSequence(FallbackModel(selected.providerId,selected.modelId),favorites)
        assertEquals("backup-b",existing.afterFailure(false)!!.to.modelId)
    }
    @Test fun defaultsUseExistingSettingsSyncAndQuickControlsWithoutCopyingPermissionGrants() {
        val settings=AgentSettings(newChatProviderId="text-a",newChatModelId="model-a",autoApproveAll=true)
        val element=Json.encodeToJsonElement(AgentSettings.serializer(),settings)
        val public=com.forgemind.app.data.sync.ConfigurationSyncPolicy.preference("agent_settings_json",element).jsonObject
        assertEquals("text-a",public["newChatProviderId"]!!.jsonPrimitive.content)
        assertEquals("model-a",public["newChatModelId"]!!.jsonPrimitive.content)
        assertFalse(public.containsKey("autoApproveAll"))
        val paths=com.forgemind.app.quickcontrols.QuickSettingSchema.fields.filter {
            it.family==com.forgemind.app.quickcontrols.QuickSettingFamily.AGENT}.map {it.path}
        assertTrue(paths.containsAll(listOf("newChatProviderId","newChatModelId")))
    }
}
