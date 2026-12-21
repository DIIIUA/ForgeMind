package com.forgemind.app.data.model

import com.forgemind.app.data.db.ChatSessionEntity
data class ChatModelChoice(val providerId: String, val modelId: String)

/** Shared resolution for ordinary UI chats, application-tool children and existing team workers. */
object NewChatModelPolicy {
    fun resolve(configs: Map<String,ProviderConfig>, activeProvider: String, settings: AgentSettings,
        parent: ChatSessionEntity? = null, providerId: String? = null, modelId: String? = null): ChatModelChoice {
        val explicitProvider=providerId?.trim()?.takeIf {it.isNotEmpty()}
        val explicitModel=modelId?.trim()?.takeIf {it.isNotEmpty()}
        val ordinary=parent?.takeUnless {it.isSparkDialogue()}
        val selectedProvider=explicitProvider ?: settings.newChatProviderId.takeIf {it.isNotBlank()}
            ?: ordinary?.providerId?.takeIf {it in configs} ?: activeProvider
        val configured=configs[selectedProvider] ?: error("Choose a configured text AI provider for the new chat. A Spark realtime connection cannot be inherited by an ordinary agent chat.")
        require(!settings.localOnlyMode || com.forgemind.app.llm.ProviderLocalityPolicy.isLocalOrPrivate(configured)) {
            "Local-only mode requires a local or private AI provider"
        }
        val selectedModel=explicitModel
            ?: settings.newChatModelId.takeIf {it.isNotBlank() && settings.newChatProviderId==selectedProvider}
            ?: ordinary?.modelId?.takeIf {it.isNotBlank() && ordinary?.providerId==selectedProvider}
            ?: configured.modelId
        require(selectedModel.isNotBlank()) {"Choose a text model for the new agent chat"}
        return ChatModelChoice(selectedProvider,selectedModel)
    }

    fun ordinary(template: ChatSessionEntity, choice: ChatModelChoice) = template.copy(
        providerId=choice.providerId,modelId=choice.modelId,chatMode=ChatDialogueMode.CHAT.id,sparkConfigJson="{}")
}
