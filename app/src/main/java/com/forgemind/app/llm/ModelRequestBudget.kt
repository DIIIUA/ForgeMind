package com.forgemind.app.llm

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** A logical model stream, including auxiliary compaction, reserves budget before starting upstream. */
class ModelRequestBudgetContext(private val claim: () -> Boolean,private val exceeded: () -> Throwable): AbstractCoroutineContextElement(Key) {
    companion object Key: CoroutineContext.Key<ModelRequestBudgetContext>
    fun reserve() { if(!claim()) throw exceeded() }
}

fun <T> budgetedModelRequest(start: () -> Flow<T>): Flow<T> = flow {
    currentCoroutineContext().ensureActive()
    currentCoroutineContext()[ModelRequestBudgetContext]?.reserve()
    emitAll(start())
}
