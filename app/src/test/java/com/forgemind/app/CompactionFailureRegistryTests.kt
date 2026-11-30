package com.forgemind.app

import com.forgemind.app.data.model.*
import com.forgemind.app.llm.*
import org.junit.Assert.*
import org.junit.Test

class CompactionFailureRegistryTests {
    private class Storage:CompactionFailurePersistence {
        var rows=emptyMap<String,String>();var writable=true
        override fun read()=rows.toMap()
        override fun write(failures:Map<String,String>):Boolean {
            if(!writable)return false
            rows=failures.toMap();return true
        }
    }
    @Test fun aFailureBlocksAllFollowingMessagesAndSurvivesARegistryRestart() {
        val storage=Storage();val first=CompactionFailureRegistry(storage)
        first.failed("chat-a","configuration")
        repeat(100) {assertTrue(first.isBlocked("chat-a","configuration"))}
        assertTrue(CompactionFailureRegistry(storage).isBlocked("chat-a","configuration"))
    }
    @Test fun failureInOneChatDoesNotBlockAnother() {
        val registry=CompactionFailureRegistry(Storage());registry.failed("a","same-model")
        assertFalse(registry.isBlocked("b","same-model"));assertTrue(registry.isBlocked("a","same-model"))
    }
    @Test fun anExplicitRetryClearsOnlyItsOwnChatAndAFailedRetryBlocksAgain() {
        val registry=CompactionFailureRegistry(Storage());registry.failed("a","model");registry.failed("b","model")
        registry.clear("a");assertFalse(registry.isBlocked("a","model"));assertTrue(registry.isBlocked("b","model"))
        registry.failed("a","model");assertTrue(registry.isBlocked("a","model"))
    }
    @Test fun aChangedCompressionConfigurationPermitsOneNewAttempt() {
        val storage=Storage();val registry=CompactionFailureRegistry(storage);registry.failed("a","old")
        assertFalse(registry.isBlocked("a","new"));assertTrue(storage.rows.isEmpty())
        registry.failed("a","new");assertTrue(registry.isBlocked("a","new"))
    }
    @Test fun failureToPersistStillPreventsAPaidAttemptOnEveryMessageInThisProcess() {
        val storage=Storage();storage.writable=false;val registry=CompactionFailureRegistry(storage)
        registry.failed("a","model");assertTrue(registry.storageError.value)
        repeat(10) {assertTrue(registry.isBlocked("a","model"))}
    }
    @Test fun unrelatedPermissionsAndCredentialsDoNotChangeTheCompressionIdentity() {
        val settings=AgentSettings();val model=ProviderConfig(ProviderType.OPENROUTER.id)
        val first=CompactionFailureIdentity.key(model,settings)
        assertEquals(first,CompactionFailureIdentity.key(model.copy(apiKeysRaw="synthetic-different-key"),settings.copy(autoApproveAll=!settings.autoApproveAll)))
        assertTrue(first.matches(Regex("[a-f0-9]{64}")))
    }
    @Test fun modelOutputContextAndPromptChangesInvalidateTheFailureIdentity() {
        val settings=AgentSettings();val model=ProviderConfig(ProviderType.OPENROUTER.id)
        val first=CompactionFailureIdentity.key(model,settings)
        for(changed in listOf(model.copy(modelId="another"),model.copy(maxTokens=model.maxTokens+1),model.copy(contextWindow=model.contextWindow+1)))
            assertNotEquals(first,CompactionFailureIdentity.key(changed,settings))
        assertNotEquals(first,CompactionFailureIdentity.key(model,settings.copy(compactCustomPrompt="New compaction instructions")))
    }
}
