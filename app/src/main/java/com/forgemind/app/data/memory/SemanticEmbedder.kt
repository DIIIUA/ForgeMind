package com.forgemind.app.data.memory

/** On-device embeddings; implementations never receive permission to send source text elsewhere. */
interface SemanticEmbedder {
    val embeddingModelId:String
    val embeddingsReady:Boolean
    suspend fun embed(text:String):List<FloatArray>
}
