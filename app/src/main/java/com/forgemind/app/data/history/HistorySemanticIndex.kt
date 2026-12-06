package com.forgemind.app.data.history

import com.forgemind.app.agent.HistoryRecallHit
import com.forgemind.app.data.memory.SemanticEmbedder
import com.forgemind.app.data.memory.SemanticMath
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import java.util.PriorityQueue

data class HistoryVectorRef(val id:Long,val sessionId:String,val messageId:String,val role:String,
    val orderIndex:Int,val offsetChar:Int,val sourceChars:Int,val fingerprint:String)
data class HistoryVectorFragment(val ref:HistoryVectorRef,val text:String,val encoded:ByteArray?)
data class HistoryVectorRow(val ref:HistoryVectorRef,val modelId:String,val encoded:ByteArray)
interface HistoryVectorStore {
    suspend fun completed(sessionId:String,modelId:String):Map<String,String>
    suspend fun fragments(sessionId:String,messageId:String,fingerprint:String,modelId:String,afterId:Long,limit:Int):List<HistoryVectorFragment>
    suspend fun put(fragment:HistoryVectorFragment,modelId:String,encoded:ByteArray):Boolean
    suspend fun complete(sessionId:String,messageId:String,fingerprint:String,modelId:String):Boolean
    suspend fun scan(sessionId:String,messageIds:List<String>,modelId:String,afterId:Long,limit:Int):List<HistoryVectorRow>
    suspend fun restore(ref:HistoryVectorRef,modelId:String):HistoryRecallHit?
    suspend fun invalidate(sessionId:String,messageId:String,modelId:String)
}
data class HistorySemanticResult(val hits:List<HistoryRecallHit>,val readyIds:Set<String>,
    val scannedFragments:Int,val available:Boolean,val pending:Boolean)

/** Searches every ready vector, independently of lexical candidates, retaining only bounded top refs. */
class HistorySemanticIndex(private val store:HistoryVectorStore,private val embedder:SemanticEmbedder) {
    val ready get()=embedder.embeddingsReady
    suspend fun completed(sessionId:String)=store.completed(sessionId,embedder.embeddingModelId)
    suspend fun indexMessage(sessionId:String,header:HistoryMessageHeader,stillWanted:()->Boolean={true}):Boolean {
        if(!ready || header.graph.sessionId!=sessionId) return false
        val model=embedder.embeddingModelId;val fp=HistoryRecallIndex.fingerprint(header);var after=0L
        while(true) {
            currentCoroutineContext().ensureActive()
            if(!ready || embedder.embeddingModelId!=model || !stillWanted()) return false
            val page=store.fragments(sessionId,header.graph.id,fp,model,after,PAGE_SIZE)
            if(page.isEmpty()) break
            for(fragment in page) {
                currentCoroutineContext().ensureActive()
                if(!stillWanted() || !ready || embedder.embeddingModelId!=model) return false
                check(fragment.ref.id>after && fragment.ref.sessionId==sessionId && fragment.ref.messageId==header.graph.id && fragment.ref.fingerprint==fp)
                after=fragment.ref.id
                if(fragment.encoded?.let(HistoryVectorCodec::decode)!=null) continue
                val encoded=HistoryVectorCodec.encode(embedder.embed(fragment.text))
                if(!stillWanted() || !ready || embedder.embeddingModelId!=model || !store.put(fragment,model,encoded)) return false
            }
        }
        return stillWanted() && ready && store.complete(sessionId,header.graph.id,fp,model)
    }
    suspend fun search(sessionId:String,headers:List<HistoryMessageHeader>,query:String):HistorySemanticResult {
        require(query.isNotBlank() && query.length<=8000)
        if(!ready) return HistorySemanticResult(emptyList(),emptySet(),0,false,false)
        val model=embedder.embeddingModelId
        val expected=headers.filter {it.graph.sessionId==sessionId && !it.graph.isStreaming && !it.graph.isError &&
            !it.graph.excludedFromContext && it.graph.role in setOf("USER","ASSISTANT","TOOL")}.associateBy {it.graph.id}
        val saved=store.completed(sessionId,model)
        val eligible=expected.filter {(id,h)->saved[id]==HistoryRecallIndex.fingerprint(h)}
        if(eligible.isEmpty()) return HistorySemanticResult(emptyList(),emptySet(),0,true,expected.isNotEmpty())
        val q=try {embedder.embed(query)} catch(cancelled:CancellationException) {throw cancelled}
            catch(td:ThreadDeath) {throw td}
            catch(_:Throwable) {return HistorySemanticResult(emptyList(),eligible.keys,0,false,eligible.size<expected.size)}
        require(q.isNotEmpty() && q.all {it.size==HistoryVectorCodec.DIMENSIONS && it.all(Float::isFinite)})
        val normalized=q.map(SemanticMath::normalize)
        data class Scored(val ref:HistoryVectorRef,val score:Double)
        val best=PriorityQueue(compareBy<Scored> {it.score}.thenBy {it.ref.orderIndex}.thenByDescending {it.ref.offsetChar})
        val invalid=mutableSetOf<String>();var scanned=0
        for(ids in eligible.keys.toList().chunked(300)) {
            var after=0L
            while(true) {
                currentCoroutineContext().ensureActive()
                val page=store.scan(sessionId,ids,model,after,PAGE_SIZE)
                if(page.isEmpty()) break
                for(row in page) {
                    currentCoroutineContext().ensureActive();check(row.ref.id>after);after=row.ref.id
                    val h=eligible[row.ref.messageId] ?: continue
                    if(row.ref.sessionId!=sessionId || row.modelId!=model || row.ref.fingerprint!=HistoryRecallIndex.fingerprint(h) ||
                        row.ref.role!=h.graph.role || row.ref.orderIndex!=h.graph.orderIndex || row.ref.messageId !in ids) continue
                    val vectors=HistoryVectorCodec.decode(row.encoded)
                    if(vectors==null) {invalid+=row.ref.messageId;continue}
                    scanned++
                    val score=SemanticMath.score(normalized,vectors).toDouble()
                    if(score>=MIN_SIMILARITY) {
                        best+=Scored(row.ref,score);if(best.size>32) best.poll()
                    }
                }
            }
        }
        for(id in invalid) store.invalidate(sessionId,id,model)
        if(!ready || embedder.embeddingModelId!=model) return HistorySemanticResult(emptyList(),emptySet(),scanned,false,true)
        val hits=best.toList().filter {it.ref.messageId !in invalid}.sortedWith(compareByDescending<Scored> {it.score}
            .thenByDescending {it.ref.orderIndex}.thenBy {it.ref.offsetChar}).mapNotNull {s ->store.restore(s.ref,model)?.copy(score=s.score)}
        val readyIds=eligible.keys-invalid
        return HistorySemanticResult(hits,readyIds,scanned,true,readyIds.size<expected.size)
    }
    companion object {const val PAGE_SIZE=32;const val MIN_SIMILARITY=0.30}
}

object HistoryRecallFusion {
    fun merge(lexical:List<HistoryRecallHit>,semantic:List<HistoryRecallHit>):List<HistoryRecallHit> {
        val refs=linkedMapOf<Pair<String,Int>,HistoryRecallHit>();val scores=mutableMapOf<Pair<String,Int>,Double>()
        for(list in listOf(lexical,semantic)) for((rank,hit) in list.withIndex()) {
            val key=hit.messageId to hit.offsetChar
            val old=refs[key]
            if(old!=null && (old.text!=hit.text || old.sourceChars!=hit.sourceChars || old.role!=hit.role || old.orderIndex!=hit.orderIndex)) continue
            refs.putIfAbsent(key,hit);scores[key]=(scores[key] ?: 0.0)+1.0/(61+rank)
        }
        return refs.map {(key,hit)->hit.copy(score=scores.getValue(key))}.sortedWith(
            compareByDescending<HistoryRecallHit> {it.score}.thenByDescending {it.orderIndex}.thenBy {it.offsetChar}).take(32)
    }
}
