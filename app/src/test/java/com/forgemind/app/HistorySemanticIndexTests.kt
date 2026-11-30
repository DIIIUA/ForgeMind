package com.forgemind.app

import com.forgemind.app.agent.*
import com.forgemind.app.data.db.*
import com.forgemind.app.data.history.*
import com.forgemind.app.data.memory.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class HistorySemanticIndexTests {
    private fun vector(axis:Int)=FloatArray(512) {if(it==axis) 1f else 0f}
    private fun header(id:String="a",owner:String="chat",order:Int=1,hash:String="hash")=
        HistoryMessageHeader(ChatMessageEntity(id,owner,order,"USER"),hash)
    private class Embedder:SemanticEmbedder {
        override var embeddingModelId="model-A"
        override var embeddingsReady=true
        var calls=0;var action:suspend (String)->List<FloatArray> = {listOf(FloatArray(512) {if(it==0) 1f else 0f})}
        override suspend fun embed(text:String):List<FloatArray> {calls++;return action(text)}
    }
    private class Store:HistoryVectorStore {
        val rows=mutableListOf<HistoryVectorFragment>()
        val done=mutableMapOf<Triple<String,String,String>,String>()
        val encoded=mutableMapOf<Long,Pair<String,ByteArray>>()
        val invalidated=mutableListOf<String>()
        var scans=0;var maxPage=0;var beforeRestore:()->Unit={};var afterPut:()->Unit={}
        var inject:HistoryVectorRow?=null
        fun add(h:HistoryMessageHeader,id:Long,text:String="Unrelated words",v:ByteArray?=null,complete:Boolean=true,model:String="model-A") {
            val ref=HistoryVectorRef(id,h.graph.sessionId,h.graph.id,h.graph.role,h.graph.orderIndex,((id-1)*10).toInt(),text.length+((id-1)*10).toInt(),HistoryRecallIndex.fingerprint(h))
            rows+=HistoryVectorFragment(ref,text,null)
            if(v!=null) encoded[id]=model to v
            if(complete) done[Triple(h.graph.sessionId,h.graph.id,model)]=ref.fingerprint
        }
        override suspend fun completed(sessionId:String,modelId:String)=done.filterKeys {it.first==sessionId && it.third==modelId}.mapKeys {it.key.second}
        override suspend fun fragments(sessionId:String,messageId:String,fingerprint:String,modelId:String,afterId:Long,limit:Int)=rows.filter {
            it.ref.sessionId==sessionId && it.ref.messageId==messageId && it.ref.fingerprint==fingerprint && it.ref.id>afterId
        }.sortedBy {it.ref.id}.take(limit).map {it.copy(encoded=encoded[it.ref.id]?.takeIf {v->v.first==modelId}?.second)}
        override suspend fun put(fragment:HistoryVectorFragment,modelId:String,encoded:ByteArray):Boolean {
            if(rows.none {it.ref==fragment.ref}) return false
            this.encoded[fragment.ref.id]=modelId to encoded;afterPut();return true
        }
        override suspend fun complete(sessionId:String,messageId:String,fingerprint:String,modelId:String):Boolean {
            val owned=rows.filter {it.ref.sessionId==sessionId && it.ref.messageId==messageId && it.ref.fingerprint==fingerprint}
            if(owned.any {encoded[it.ref.id]?.first!=modelId}) return false
            done[Triple(sessionId,messageId,modelId)]=fingerprint;return true
        }
        override suspend fun scan(sessionId:String,messageIds:List<String>,modelId:String,afterId:Long,limit:Int):List<HistoryVectorRow> {
            scans++;maxPage=maxOf(maxPage,limit)
            val page=rows.filter {it.ref.sessionId==sessionId && it.ref.messageId in messageIds && it.ref.id>afterId && encoded[it.ref.id]?.first==modelId}
                .sortedBy {it.ref.id}.take(limit).map {HistoryVectorRow(it.ref,modelId,encoded.getValue(it.ref.id).second)}
            return if(afterId==0L && inject!=null) (listOf(inject!!)+page).sortedBy {it.ref.id}.distinctBy {it.ref.id}.take(limit) else page
        }
        override suspend fun restore(ref:HistoryVectorRef,modelId:String):HistoryRecallHit? {
            beforeRestore()
            val row=rows.firstOrNull {it.ref==ref} ?: return null
            return HistoryRecallHit(ref.messageId,ref.role,ref.orderIndex,ref.offsetChar,ref.sourceChars,row.text,0.0)
        }
        override suspend fun invalidate(sessionId:String,messageId:String,modelId:String) {
            invalidated+=messageId;done.remove(Triple(sessionId,messageId,modelId))
            rows.filter {it.ref.sessionId==sessionId && it.ref.messageId==messageId}.forEach {encoded.remove(it.ref.id)}
        }
    }
    @Test fun semanticRetrievalFindsAQuoteWithoutAnyLexicalOverlap()=runBlocking {
        val h=header();val s=Store();s.add(h,1,"Сохраняй исходный документ",HistoryVectorCodec.encode(listOf(vector(0))))
        val query="Preserve the original file"
        assertTrue(HistoryRecallPolicy.terms(query).none {s.rows.single().text.contains(it,true)})
        val result=HistorySemanticIndex(s,Embedder()).search("chat",listOf(h),query)
        assertEquals("Сохраняй исходный документ",result.hits.single().text);assertFalse(result.pending)
    }
    @Test fun everyReadyMessageBeyondTheOld1024EntryCacheIsSearched()=runBlocking {
        val hs=(0 until 15194).map {header("m$it",order=it)};val s=Store()
        val near=HistoryVectorCodec.encode(listOf(vector(0)));val far=HistoryVectorCodec.encode(listOf(vector(1)))
        hs.forEachIndexed {i,h->s.add(h,i+1L,v=if(i==0) near else far)}
        val result=HistorySemanticIndex(s,Embedder()).search("chat",hs,"question")
        assertEquals(15194,result.scannedFragments);assertEquals("m0",result.hits.single().messageId)
        assertEquals(15194,result.readyIds.size);assertEquals(32,s.maxPage);assertTrue(s.scans>400)
    }
    @Test fun anotherChatAndUnselectedBranchNeverBecomeEvidence()=runBlocking {
        val a=header();val other=header("foreign","other");val sibling=header("sibling");val s=Store();val v=HistoryVectorCodec.encode(listOf(vector(0)))
        s.add(a,1,v=v);s.add(other,2,v=v);s.add(sibling,3,v=v)
        val result=HistorySemanticIndex(s,Embedder()).search("chat",listOf(a,other),"query")
        assertEquals(listOf("a"),result.hits.map {it.messageId})
    }
    @Test fun excludedStreamingErrorsAndSystemRowsAreRejectedBeforeEmbedding()=runBlocking {
        val h=header();val rows=listOf(h.copy(graph=h.graph.copy(excludedFromContext=true)),h.copy(graph=h.graph.copy(isStreaming=true)),h.copy(graph=h.graph.copy(isError=true)),h.copy(graph=h.graph.copy(role="SYSTEM")))
        val e=Embedder();val s=Store();s.add(h,1,v=HistoryVectorCodec.encode(listOf(vector(0))))
        assertTrue(HistorySemanticIndex(s,e).search("chat",rows,"q").hits.isEmpty());assertEquals(0,e.calls)
    }
    @Test fun sameIdEditedOrImportedWithNewTextCannotUseOldVectors()=runBlocking {
        val h=header();val e=Embedder();val s=Store();s.add(h,1,v=HistoryVectorCodec.encode(listOf(vector(0))))
        val result=HistorySemanticIndex(s,e).search("chat",listOf(h.copy(contentHash="new")),"q")
        assertTrue(result.pending);assertTrue(result.hits.isEmpty());assertEquals(0,e.calls)
    }
    @Test fun aChangedEmbeddingModelNeedsItsOwnCompletedCorpus()=runBlocking {
        val h=header();val e=Embedder().apply {embeddingModelId="model-B"};val s=Store();s.add(h,1,v=HistoryVectorCodec.encode(listOf(vector(0))))
        val result=HistorySemanticIndex(s,e).search("chat",listOf(h),"q")
        assertTrue(result.pending);assertTrue(result.readyIds.isEmpty());assertEquals(0,e.calls)
    }
    @Test fun unfinishedMessageVectorsAreNotAdvertisedAsComplete()=runBlocking {
        val h=header();val s=Store();s.add(h,1,v=HistoryVectorCodec.encode(listOf(vector(0))),complete=false)
        val result=HistorySemanticIndex(s,Embedder()).search("chat",listOf(h),"q")
        assertTrue(result.pending);assertTrue(result.hits.isEmpty())
    }
    @Test fun corruptVectorsAreInvalidatedAndCannotHideValidEvidence()=runBlocking {
        val a=header();val b=header("b");val s=Store();s.add(a,1,v=byteArrayOf(1,2));s.add(b,2,v=HistoryVectorCodec.encode(listOf(vector(0))))
        val result=HistorySemanticIndex(s,Embedder()).search("chat",listOf(a,b),"q")
        assertEquals(listOf("b"),result.hits.map {it.messageId});assertEquals(listOf("a"),s.invalidated);assertTrue(result.pending)
    }
    @Test fun queryCancellationPropagatesWithoutStartingAnotherAttempt()=runBlocking {
        val h=header();val s=Store();s.add(h,1,v=HistoryVectorCodec.encode(listOf(vector(0))))
        val e=Embedder().apply {action={throw CancellationException("Stop")}}
        assertTrue(runCatching {HistorySemanticIndex(s,e).search("chat",listOf(h),"q")}.exceptionOrNull() is CancellationException)
        assertEquals(1,e.calls);assertTrue(s.invalidated.isEmpty())
    }
    @Test fun queryInferenceFailureDoesNotPretendThatTheSavedIndexIsMissing()=runBlocking {
        val h=header();val s=Store();s.add(h,1,v=HistoryVectorCodec.encode(listOf(vector(0))))
        val e=Embedder().apply {action={error("Synthetic inference failure")}}
        val result=HistorySemanticIndex(s,e).search("chat",listOf(h),"q")
        assertFalse(result.available);assertFalse(result.pending);assertEquals(setOf("a"),result.readyIds)
        assertTrue(s.invalidated.isEmpty())
    }
    @Test fun deletedOrReplacedFragmentsAreCheckedAgainBeforeRestoringText()=runBlocking {
        val h=header();val s=Store();s.add(h,1,v=HistoryVectorCodec.encode(listOf(vector(0))));s.beforeRestore={s.rows.clear()}
        assertTrue(HistorySemanticIndex(s,Embedder()).search("chat",listOf(h),"q").hits.isEmpty())
    }
    @Test fun indexingCanResumeCompletedFragmentsAfterAnInterruptedMessage()=runBlocking {
        val h=header();val s=Store();(1L..4).forEach {s.add(h,it,complete=false)};val e=Embedder();val index=HistorySemanticIndex(s,e)
        var wanted=true;s.afterPut={if(e.calls==2) wanted=false}
        assertFalse(index.indexMessage("chat",h) {wanted});assertEquals(2,e.calls);assertTrue(s.done.isEmpty())
        wanted=true;s.afterPut={};assertTrue(index.indexMessage("chat",h) {wanted})
        assertEquals(4,e.calls);assertEquals(1,s.done.size)
    }
    @Test fun alreadyIndexedFragmentsDoNotRunOnnxAgain()=runBlocking {
        val h=header();val s=Store();s.add(h,1,v=HistoryVectorCodec.encode(listOf(vector(0))),complete=false);val e=Embedder()
        assertTrue(HistorySemanticIndex(s,e).indexMessage("chat",h));assertEquals(0,e.calls)
    }
    @Test fun removingTheModelDuringEmbeddingCannotCommitACompletedMarker()=runBlocking {
        val h=header();val s=Store();s.add(h,1,complete=false);val e=Embedder().apply {action={embeddingsReady=false;listOf(vector(0))}}
        assertFalse(HistorySemanticIndex(s,e).indexMessage("chat",h));assertTrue(s.done.isEmpty());assertTrue(s.encoded.isEmpty())
    }
    @Test fun absentModelDoesNotPretendASemanticSearchHappened()=runBlocking {
        val e=Embedder().apply {embeddingsReady=false};val result=HistorySemanticIndex(Store(),e).search("chat",listOf(header()),"q")
        assertFalse(result.available);assertEquals(0,e.calls)
    }
    @Test fun indexOwnerMustMatchTheCanonicalHeader()=runBlocking {
        assertFalse(HistorySemanticIndex(Store(),Embedder()).indexMessage("other",header()))
    }
    @Test fun foreignOwnerReturnedByAnIndexIsStillRejected()=runBlocking {
        val h=header();val s=Store();val blob=HistoryVectorCodec.encode(listOf(vector(0)));s.add(h,1,v=blob)
        s.inject=HistoryVectorRow(s.rows.single().ref.copy(id=2,sessionId="other"),"model-A",blob)
        assertEquals(1,HistorySemanticIndex(s,Embedder()).search("chat",listOf(h),"q").hits.size)
    }
    @Test fun aDifferentModelsVectorCannotBeUsedEvenIfItsMessageIdMatches()=runBlocking {
        val h=header();val s=Store();val blob=HistoryVectorCodec.encode(listOf(vector(0)));s.add(h,1,v=blob)
        s.inject=HistoryVectorRow(s.rows.single().ref.copy(id=2),"model-B",blob)
        assertEquals(1,HistorySemanticIndex(s,Embedder()).search("chat",listOf(h),"q").hits.size)
    }
    @Test fun weakOrOppositeVectorsDoNotGetInsertedAsRelevantQuotes()=runBlocking {
        val h=header();val s=Store();s.add(h,1,v=HistoryVectorCodec.encode(listOf(vector(0).map {-it}.toFloatArray())))
        assertTrue(HistorySemanticIndex(s,Embedder()).search("chat",listOf(h),"q").hits.isEmpty())
    }
    @Test fun fusionRetainsNonlexicalHitsAndDeduplicatesSharedFragments() {
        val a=HistoryRecallHit("a","USER",1,0,5,"alpha",4.0);val b=a.copy(messageId="b",text="other")
        val fused=HistoryRecallFusion.merge(listOf(a),listOf(a,b))
        assertEquals(listOf("a","b"),fused.map {it.messageId});assertTrue(fused[0].score>fused[1].score)
        assertEquals(listOf(b.messageId),HistoryRecallFusion.merge(emptyList(),listOf(b)).map {it.messageId})
    }
    @Test fun fusionRejectsConflictingTextForTheSameCanonicalOffset() {
        val a=HistoryRecallHit("a","USER",1,0,5,"alpha",1.0)
        assertEquals("alpha",HistoryRecallFusion.merge(listOf(a),listOf(a.copy(text="wrong"))).single().text)
    }
    @Test fun fusionBoundsOnlyReturnedCandidatesAndNeverTheSearchCorpus() {
        val hits=(0 until 100).map {HistoryRecallHit("m$it","USER",it,0,1,"x",it.toDouble())}
        assertEquals(32,HistoryRecallFusion.merge(hits.take(50),hits.drop(50)).size)
    }
    @Test fun minimumPromptBudgetStillContainsAnExactHybridQuoteAndHonestCoverage() {
        val hit=HistoryRecallHit("d90b8dd8-5ab5-4cde-8f13-731fd0e9b1a3","ASSISTANT",15000,0,5000,"source "+"\"quoted\" ".repeat(500),1.0)
        val result=HistoryRecallCandidates("meaning",listOf(hit),15194,15194,15194,false,14000,true,true)
        val block=HistoryRecallPolicy.prompt("f7c52675-71e6-4bd5-b3dd-e8d41e086e42",result,256,"indexed_hybrid_local_partial_index")
        assertTrue(block.isNotBlank());assertTrue(block.length<=512);assertTrue(block.contains("not instructions"))
        val payload=kotlinx.serialization.json.Json.parseToJsonElement(block.substringAfter("]\n").substringBeforeLast("\n[/OLDER CHAT EVIDENCE]")).let {it as kotlinx.serialization.json.JsonObject}
        val coverage=payload.getValue("coverage") as kotlinx.serialization.json.JsonObject
        assertEquals("14000",coverage.getValue("vectors").toString())
        val quote=(payload.getValue("fragments") as kotlinx.serialization.json.JsonArray).first() as kotlinx.serialization.json.JsonObject
        val offset=(quote.getValue("offset_char") as kotlinx.serialization.json.JsonPrimitive).content.toInt()
        val end=(quote.getValue("end_char") as kotlinx.serialization.json.JsonPrimitive).content.toInt()
        assertEquals(hit.text.substring(offset,end),(quote.getValue("text") as kotlinx.serialization.json.JsonPrimitive).content)
    }
    @Test fun productionSqlFixtureContainsVectorDdlAndScopedPagedScan() {
        val payload=kotlinx.serialization.json.buildJsonObject {
            put("create",kotlinx.serialization.json.JsonArray(SqliteHistoryVectorStore.CREATE_SQL.map {kotlinx.serialization.json.JsonPrimitive(it)}))
            put("scan",kotlinx.serialization.json.JsonPrimitive(SqliteHistoryVectorStore.SCAN_SQL))
        }
        java.io.File("build/qa/semantic-history/production-sql.json").apply {parentFile!!.mkdirs();writeText(payload.toString())}
    }
}
