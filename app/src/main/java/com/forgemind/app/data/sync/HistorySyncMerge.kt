package com.forgemind.app.data.sync

import kotlinx.serialization.Serializable

@Serializable
data class HistorySyncRecordKey(val kind:String,val id:String) {
    fun validate(){require(kind in KINDS && id.isNotBlank() && id.length<=4096 && '\u0000' !in id)}
    companion object {val KINDS=setOf("folders","sessions","messages","compactionCheckpoints","assistants",
        "memoryNotes","memoryProposals","schedules","snapshots","knowledgeDocuments","usageAttempts")}
}
@Serializable enum class HistorySyncSide { LOCAL, REMOTE }
data class HistorySyncPick(val side:HistorySyncSide,val hash:String)
@Serializable enum class HistorySyncConflictReason { ROW,DEPENDENCY,HIERARCHY,CAPACITY }
@Serializable data class HistorySyncConflict(val key:HistorySyncRecordKey,val base:String?,val local:String?,val remote:String?,
    val reason:HistorySyncConflictReason=HistorySyncConflictReason.ROW,val related:List<HistorySyncRecordKey> = emptyList())
data class HistorySyncDependency(val child:HistorySyncRecordKey,val parent:HistorySyncRecordKey)
data class HistorySyncMergePlan(val rows:Map<HistorySyncRecordKey,HistorySyncPick>,
    val deleted:Set<HistorySyncRecordKey>,val conflicts:List<HistorySyncConflict>) {
    fun requireResolved(){check(conflicts.isEmpty()){"History synchronization has unresolved conflicts"}}
    /** Row-level reconciliation is insufficient when a concurrent edit still references a deleted parent. */
    fun missingParents(references:Sequence<HistorySyncDependency>):List<HistorySyncDependency> {
        requireResolved();return references.filter{it.child in rows && it.parent !in rows}.distinct().toList()
    }
}

/** Three-way comparison of exact normalized records. Absence is a deletion relative to the retained base. */
object HistorySyncMerge {
    internal fun hash(value:String)=value.matches(Regex("[a-f0-9]{64}"))
    fun plan(base:Map<HistorySyncRecordKey,String>,local:Map<HistorySyncRecordKey,String>,
        remote:Map<HistorySyncRecordKey,String>,resolutions:Map<HistorySyncRecordKey,HistorySyncSide> = emptyMap()):HistorySyncMergePlan {
        for(index in listOf(base,local,remote))index.forEach{(key,value)->key.validate();require(hash(value))}
        val keys=(base.keys+local.keys+remote.keys).sortedWith(compareBy<HistorySyncRecordKey>{it.kind}.thenBy{it.id})
        require(resolutions.keys.all{it in keys}){"Resolution belongs to another synchronization preview"}
        val rows=linkedMapOf<HistorySyncRecordKey,HistorySyncPick>();val deleted=linkedSetOf<HistorySyncRecordKey>()
        val conflicts=mutableListOf<HistorySyncConflict>()
        for(key in keys) {
            val b=base[key];val l=local[key];val r=remote[key]
            val side=when {l==r->HistorySyncSide.LOCAL;l==b->HistorySyncSide.REMOTE;r==b->HistorySyncSide.LOCAL
                else->resolutions[key]?:run{conflicts+=HistorySyncConflict(key,b,l,r);null}}
            if(side!=null) {
                val selected=if(side==HistorySyncSide.LOCAL)l else r
                if(selected==null)deleted+=key else rows[key]=HistorySyncPick(side,selected)
            }
        }
        require(resolutions.keys.all{key->base[key]!=local[key] && base[key]!=remote[key] && local[key]!=remote[key]}) {
            "Resolution is stale or does not describe a conflict"
        }
        return HistorySyncMergePlan(rows,deleted,conflicts)
    }
}
