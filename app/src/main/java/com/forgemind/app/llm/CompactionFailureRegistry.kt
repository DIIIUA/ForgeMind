package com.forgemind.app.llm

import com.forgemind.app.data.model.AgentSettings
import com.forgemind.app.data.model.ProviderConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.MessageDigest

interface CompactionFailurePersistence {
    fun read():Map<String,String>
    fun write(failures:Map<String,String>):Boolean
}

/** A model failure belongs to a chat/configuration, never to the short-lived agent-turn coroutine. */
class CompactionFailureRegistry(private val persistence:CompactionFailurePersistence) {
    private val mutableStorageError=MutableStateFlow(false)
    val storageError=mutableStorageError.asStateFlow()
    private val mutableFailures=MutableStateFlow(runCatching {persistence.read().toMap()}.getOrElse {
        mutableStorageError.value=true;emptyMap()
    })
    val failures=mutableFailures.asStateFlow()
    @Synchronized fun isBlocked(sessionId:String,key:String):Boolean {
        val old=mutableFailures.value[sessionId] ?: return false
        if(old==key) return true
        publish(mutableFailures.value-sessionId)
        return false
    }
    @Synchronized fun failed(sessionId:String,key:String) {
        require(sessionId.isNotBlank() && key.isNotBlank())
        publish(mutableFailures.value+(sessionId to key))
    }
    @Synchronized fun clear(sessionId:String) {
        if(sessionId in mutableFailures.value) publish(mutableFailures.value-sessionId)
    }
    private fun publish(next:Map<String,String>) {
        // Even a full disk must not cause another paid attempt on every incoming message.
        mutableFailures.value=next.toMap()
        if(!runCatching {persistence.write(next)}.getOrDefault(false)) mutableStorageError.value=true
    }
}

object CompactionFailureIdentity {
    fun key(config:ProviderConfig?,settings:AgentSettings):String {
        // Deliberately excludes transcript length, current turn, unrelated tool permissions and API keys.
        val fields=listOf("compaction-policy-v2",config?.providerId,config?.baseUrl,config?.modelId,
            config?.contextWindow?.toString(),config?.maxTokens?.toString(),config?.enableThinking?.toString(),
            config?.thinkingBudget?.toString(),config?.extraBodyJson,config?.readTimeoutSec?.toString(),
            settings.autoCompactContext.toString(),settings.compactProviderId,settings.compactModelId,
            settings.compactCustomPrompt,settings.compactThresholdPercent.toString(),settings.compactKeepMessages.toString())
        val digest=MessageDigest.getInstance("SHA-256")
        fields.forEach {field ->val bytes=field.orEmpty().toByteArray(Charsets.UTF_8)
            digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array());digest.update(bytes)}
        return digest.digest().joinToString("") {"%02x".format(it)}
    }
}
