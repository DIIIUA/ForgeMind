package com.forgemind.app.data.sync

import com.forgemind.app.agent.AgentMaintenanceBusy
import java.io.IOException

data class HistorySyncWorkTicket(val slot:String,val revision:Long,val manual:Boolean,val generation:String?=null,val clientEpoch:String?=null) {
    fun validate(){require(HistorySyncMerge.hash(slot) && revision>0)
        generation?.let{require(java.util.UUID.fromString(it).toString()==it)}
        clientEpoch?.let{require(java.util.UUID.fromString(it).toString()==it && generation!=null)}}
}
enum class HistorySyncWorkDecision { RUN,OBSOLETE,DISABLED,NEEDS_REVIEW }
object HistorySyncWorkPolicy {
    fun decide(ticket:HistorySyncWorkTicket,profile:HistorySyncJobProfile?,reviewPending:Boolean=false):HistorySyncWorkDecision {
        ticket.validate()
        // Legacy history-only tickets cannot authorize a newly selected configuration scope.
        if(profile?.configurationScopes?.isNotEmpty()==true && ticket.generation==null)return HistorySyncWorkDecision.OBSOLETE
        if(profile==null || profile.slot!=ticket.slot || profile.revision!=ticket.revision || profile.clientEpoch!=ticket.clientEpoch ||
            ticket.generation?.let{it!=profile.generation}==true)return HistorySyncWorkDecision.OBSOLETE
        profile.validate()
        if(!profile.enabled || !ticket.manual && !profile.background)return HistorySyncWorkDecision.DISABLED
        if(!ticket.manual && reviewPending)return HistorySyncWorkDecision.NEEDS_REVIEW
        return HistorySyncWorkDecision.RUN
    }
    fun startup(profile:HistorySyncJobProfile?,reviewPending:Boolean,alreadyRunning:Boolean):Boolean=
        profile?.let{it.validate();it.enabled && it.background && !reviewPending && !alreadyRunning}?:false
    fun retry(error:Throwable,attempt:Int):Boolean {
        require(attempt>=0)
        if(attempt>=2)return false
        return when(error) {
            is HistorySyncHttpFailure->error.code==429 || error.code in 500..599
            is HistorySyncBusy,is AgentMaintenanceBusy,is HistorySyncHeadChanged->true
            is IOException->true
            else->false
        }
    }
}
