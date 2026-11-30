package com.forgemind.app.data.sync

/** Expands review only for actual possible constraint failures, never for an entire chat just
 * because one message changed. Choices always select a whole original row or its original absence.
 */
class HistorySyncGraphMerge private constructor(private val base:Map<HistorySyncRecordKey,String>,
    private val local:Map<HistorySyncRecordKey,String>,private val remote:Map<HistorySyncRecordKey,String>,
    private val left:HistorySyncGraph,private val right:HistorySyncGraph,private val automatic:HistorySyncMergePlan,
    val conflicts:List<HistorySyncConflict>) {
    private val allowed=conflicts.associateBy{it.key}
    fun plan(choices:Map<HistorySyncRecordKey,HistorySyncSide> = emptyMap()):HistorySyncMergePlan {
        require(choices.keys.all{it in allowed}){"Choice is outside the current conflict review"}
        val rows=automatic.rows.toMutableMap();val deleted=automatic.deleted.toMutableSet()
        for(key in allowed.keys) {
            rows.remove(key);deleted.remove(key)
            choices[key]?.let{side->val hash=(if(side==HistorySyncSide.LOCAL)local else remote)[key]
                if(hash==null)deleted+=key else rows[key]=HistorySyncPick(side,hash)}
        }
        return HistorySyncMergePlan(rows,deleted,conflicts.filter{it.key !in choices})
    }
    fun requireValid(plan:HistorySyncMergePlan,cancelled:()->Unit={}) {
        plan.requireResolved()
        val nodes=plan.rows.mapValues{(key,pick)->listOf(checkNotNull((if(pick.side==HistorySyncSide.LOCAL)left else right).nodes[key]))}
        if(HistorySyncGraphConstraints.issues(nodes,cancelled).isNotEmpty())throw HistorySyncGraphInvalid()
    }
    companion object {
        fun prepare(base:Map<HistorySyncRecordKey,String>,local:HistorySyncSnapshot,remote:HistorySyncSnapshot,
            cancelled:()->Unit={}):HistorySyncGraphMerge {
            require(local.workspace==remote.workspace)
            val l=local.index();val r=remote.index();val automatic=HistorySyncMerge.plan(base,l,r)
            val left=HistorySyncGraph.capture(local,cancelled);val right=HistorySyncGraph.capture(remote,cancelled)
            val review=automatic.conflicts.associateByTo(linkedMapOf()){it.key}
            val keys=base.keys+l.keys+r.keys
            while(true) {
                cancelled()
                val variants=keys.associateWith{key->
                    if(key in review)listOf(left.nodes[key],right.nodes[key]).distinct()
                    else listOf(automatic.rows[key]?.let{pick->(if(pick.side==HistorySyncSide.LOCAL)left else right).nodes[key]})
                }
                val issues=HistorySyncGraphConstraints.issues(variants,cancelled)
                val before=review.keys.toSet()
                for(issue in issues) {
                    cancelled();val changeable=issue.keys.filter{l[it]!=r[it]}
                    if(changeable.isEmpty())throw HistorySyncGraphInvalid()
                    for(key in changeable) {
                        val old=review[key]
                        val related=(old?.related.orEmpty()+issue.keys.filter{it!=key}).distinct().sortedWith(compareBy({it.kind},{it.id}))
                        review[key]=if(old!=null)old.copy(related=related)else HistorySyncConflict(key,base[key],l[key],r[key],issue.reason,related)
                    }
                }
                if(before==review.keys)break
                check(review.size<=keys.size)
            }
            return HistorySyncGraphMerge(base,l,r,left,right,automatic,review.values.sortedWith(compareBy({it.key.kind},{it.key.id})))
        }
    }
}
