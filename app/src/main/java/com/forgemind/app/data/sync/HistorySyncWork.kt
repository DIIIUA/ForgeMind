package com.forgemind.app.data.sync

import android.content.Context
import androidx.work.*
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Work requests contain only identity/revision/generation tickets. No key material. */
class HistorySyncWork(context:Context,private val manager:()->HistorySyncManager) {
    private val work=WorkManager.getInstance(context)
    private suspend fun <T> awaited(future:ListenableFuture<T>):T=suspendCancellableCoroutine{continuation->
        future.addListener({
            try{val value=future.get();if(continuation.isActive)continuation.resume(value)}
            catch(error:Exception){if(continuation.isActive)continuation.resumeWithException(error)}
        },{action->action.run()})
    }
    private suspend fun completed(operation:Operation){awaited(operation.result)}
    fun cancelRequests(){work.cancelUniqueWork(MANUAL);work.cancelUniqueWork(PERIODIC)}
    suspend fun cancelAndAwait() {
        val operations=listOf(work.cancelUniqueWork(MANUAL),work.cancelUniqueWork(PERIODIC))
        operations.forEach{completed(it)}
    }
    private fun constraints(profile:HistorySyncJobProfile)=Constraints.Builder()
        .setRequiredNetworkType(if(profile.unmetered)NetworkType.UNMETERED else NetworkType.CONNECTED)
        .setRequiresStorageNotLow(true).build()
    private fun data(profile:HistorySyncJobProfile,manual:Boolean)=Data.Builder().putString(SLOT,profile.slot)
        .putLong(REVISION,profile.revision).putBoolean(IS_MANUAL,manual).putString(GENERATION,profile.generation)
        .apply{profile.clientEpoch?.let{putString(EPOCH,it)}}.build()
    suspend fun restoreSchedule(runOnStartup:Boolean=false) {
        val profile=manager().active()
        if(profile==null || !profile.enabled || !profile.background){completed(work.cancelUniqueWork(PERIODIC));return}
        profile.validate()
        val active=if(runOnStartup)(awaited(work.getWorkInfosForUniqueWork(MANUAL))+
            awaited(work.getWorkInfosForUniqueWork(PERIODIC))).any{it.state==WorkInfo.State.RUNNING}else false
        val request=PeriodicWorkRequestBuilder<HistorySyncWorker>(profile.intervalMinutes,TimeUnit.MINUTES)
            .setInitialDelay(profile.intervalMinutes,TimeUnit.MINUTES).setInputData(data(profile,false))
            .setConstraints(constraints(profile)).setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.SECONDS).build()
        completed(work.enqueueUniquePeriodicWork(PERIODIC,ExistingPeriodicWorkPolicy.UPDATE,request))
        if(runOnStartup && HistorySyncWorkPolicy.startup(profile,manager().hasPendingReview(profile),active))
            enqueue(profile,manual=false,decision=null,replace=false)
    }
    suspend fun enqueueNow() {
        val profile=checkNotNull(manager().active());check(profile.enabled);profile.validate()
        enqueue(profile,manual=true,decision=null,replace=false)
    }
    suspend fun enqueueDecision(profile:HistorySyncJobProfile,decision:HistorySyncDecisionRef) {
        decision.validate()
        if(manager().active()!=profile || !profile.enabled)throw HistorySyncOutdated()
        profile.validate()
        enqueue(profile,manual=true,decision=decision,replace=true)
    }
    private suspend fun enqueue(profile:HistorySyncJobProfile,manual:Boolean,decision:HistorySyncDecisionRef?,replace:Boolean) {
        val input=Data.Builder().putAll(data(profile,manual)).apply{decision?.let {
            putString(CHOICE_ID,it.id);putString(CHOICE_SHA,it.sha256)
        }}.build()
        val request=OneTimeWorkRequestBuilder<HistorySyncWorker>().setInputData(input)
            .setConstraints(constraints(profile)).setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.SECONDS).build()
        completed(work.enqueueUniqueWork(MANUAL,if(replace)ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,request))
    }
    companion object {
        const val PERIODIC="forgemind-history-sync-periodic"
        const val MANUAL="forgemind-history-sync-manual"
        const val SLOT="slot";const val REVISION="revision";const val IS_MANUAL="manual"
        const val GENERATION="generation";const val EPOCH="client_epoch"
        const val CHOICE_ID="choice_id";const val CHOICE_SHA="choice_sha"
    }
}
