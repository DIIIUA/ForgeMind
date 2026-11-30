package com.forgemind.app.data.sync

import kotlinx.serialization.Serializable

@Serializable data class ConfigurationSyncConflict(val key:ConfigurationSyncKey,val base:String?,val local:String?,val remote:String?)
data class ConfigurationSyncResolution(val previewToken:String,val choices:Map<ConfigurationSyncKey,HistorySyncSide>)
data class ConfigurationSyncMergePlan(val previewToken:String,val state:ConfigurationSyncState?,
    val conflicts:List<ConfigurationSyncConflict>) {
    fun requireResolved():ConfigurationSyncState?{check(conflicts.isEmpty()){"Configuration synchronization needs review"};return state}
    override fun toString()="ConfigurationSyncMergePlan(conflicts=${conflicts.size}, values=redacted)"
}

/** No scope opt-in means no observation and no deletion. Deletions require a shared, observed base.
 * Secret opting out preserves the server's encrypted values; it never clears either device's vault.
 */
object ConfigurationSyncMerge {
    fun plan(base:ConfigurationSyncState?,local:ConfigurationSyncState?,remote:ConfigurationSyncState?,
        resolution:ConfigurationSyncResolution?=null):ConfigurationSyncMergePlan {
        val states=listOf(base,local,remote);states.filterNotNull().forEach{it.validate()}
        val indices=states.map{it?.index().orEmpty()};val originals=states.map{it?.rows?.associateBy{row->row.key}.orEmpty()}
        val token=HistorySyncHashes.bytes(states.joinToString("\n"){state->
            if(state==null)"unobserved" else ConfigurationSyncCodec.encode(state).let{bytes->try{HistorySyncHashes.bytes(bytes)}finally{bytes.fill(0)}}
        }.toByteArray(Charsets.US_ASCII))
        require(resolution==null || resolution.previewToken==token){"Configuration synchronization changed after review"}
        val choices=resolution?.choices.orEmpty();val conflicts=mutableListOf<ConfigurationSyncConflict>()
        val rows=mutableListOf<ConfigurationSyncRow>();val scopes=states.filterNotNull().flatMap{it.scopes}.toSet()
        for(scope in scopes.sortedBy{it.name}) {
            val l=local?.scopes?.contains(scope)==true;val r=remote?.scopes?.contains(scope)==true
            if(!l || !r) {
                val source=if(l)1 else if(r)2 else 0
                rows+=originals[source].values.filter{it.key.kind.scope==scope};continue
            }
            val keys=(indices[0].keys+indices[1].keys+indices[2].keys).filter{it.kind.scope==scope}
                .sortedWith(compareBy({it.kind.name},{it.id}))
            for(key in keys) {
                val b=indices[0][key];val a=indices[1][key];val c=indices[2][key]
                val source=when {
                    a==c->1
                    a==b->2
                    c==b->1
                    else->{conflicts+=ConfigurationSyncConflict(key,b,a,c)
                        choices[key]?.let{if(it==HistorySyncSide.LOCAL)1 else 2}}
                }
                source?.let{originals[it][key]}?.let{rows+=it}
            }
        }
        val conflictKeys=conflicts.map{it.key}.toSet()
        require(choices.keys.all{it in conflictKeys}){"Configuration resolution is stale or outside observed scopes"}
        val unresolved=conflicts.filter{it.key !in choices}
        val state=if(scopes.isEmpty())null else ConfigurationSyncState(scopes=scopes,rows=rows).also{it.validate()}
        return ConfigurationSyncMergePlan(token,state,unresolved)
    }
}
