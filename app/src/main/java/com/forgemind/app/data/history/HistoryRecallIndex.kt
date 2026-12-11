package com.forgemind.app.data.history

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.forgemind.app.agent.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.PriorityQueue
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ln

/** A disposable private index. Its slow backfill never runs in a model-request coroutine. */
class HistoryRecallIndex(context:Context,private val source:ChatHistorySource,scope:CoroutineScope?=null,embedder:com.forgemind.app.data.memory.SemanticEmbedder?=null) {
    private val helper=object:SQLiteOpenHelper(context,File(context.noBackupFilesDir,"chat-history-recall-v1.db").absolutePath,null,2) {
        override fun onCreate(db:SQLiteDatabase) {CREATE_SQL.forEach {db.execSQL(it)}}
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int) {
            upgradeDerivedIndex(db,oldVersion,newVersion)
        }
    }.apply {setWriteAheadLoggingEnabled(true)}
    private val semantic=embedder?.let {HistorySemanticIndex(SqliteHistoryVectorStore {helper.writableDatabase},it)}
    private data class Work(val snapshot:ChatHistorySnapshot,val headers:List<HistoryMessageHeader>)
    private val archiveFailures=ConcurrentHashMap<String,String>()
    private val pending=ConcurrentHashMap<String,Work>()
    private val signal=Channel<Unit>(Channel.CONFLATED)
    private val worker=(scope ?: CoroutineScope(SupervisorJob()+Dispatchers.IO)).launch(Dispatchers.IO) {
        for(ignored in signal) while(pending.isNotEmpty()) {
            val entry=pending.entries.firstOrNull() ?: break
            if(!pending.remove(entry.key,entry.value)) continue
            try {rebuild(entry.value)} catch(cancelled:CancellationException) {throw cancelled}
            catch(_:Exception) { archiveFailures[entry.key]="Не удалось подготовить поисковую базу чата" }
        }
    }
    suspend fun close() {worker.cancelAndJoin();signal.close();helper.close()}
    private fun enqueue(snapshot:ChatHistorySnapshot,headers:List<HistoryMessageHeader>) {
        pending[snapshot.session.id]=Work(snapshot,headers);signal.trySend(Unit)
    }
    /** Explicit database mode waits for the worker; originals are never hidden behind an unbuilt index. */
    suspend fun ensureArchiveReady(snapshot:ChatHistorySnapshot,branch:List<HistoryMessageHeader>)=withContext(Dispatchers.IO) {
        val eligible=branch.filter {it.graph.role in setOf("USER","ASSISTANT","TOOL") && !it.graph.isError && !it.graph.isStreaming}
        fun missing():List<HistoryMessageHeader> {
            val db=helper.readableDatabase
            val saved=mutableMapOf<String,String>()
            for(batch in eligible.chunked(300)) {
                val sql="SELECT messageId,fingerprint FROM indexed_messages WHERE sessionId=? AND messageId IN (${batch.joinToString(",") {"?"}})"
                db.rawQuery(sql,(listOf(snapshot.session.id)+batch.map {it.graph.id}).toTypedArray()).use {c ->
                    while(c.moveToNext()) saved[c.getString(0)]=c.getString(1)
                }
            }
            return eligible.filter {saved[it.graph.id]!=fingerprint(it)}
        }
        val needed=missing()
        if(needed.isNotEmpty()) {
            archiveFailures.remove(snapshot.session.id)
            enqueue(snapshot,needed)
            try {withTimeout(120_000L) {
                while(missing().isNotEmpty()) {
                    currentCoroutineContext().ensureActive()
                    archiveFailures[snapshot.session.id]?.let {error(it)}
                    delay(150L)
                }
            }} catch(timeout:TimeoutCancellationException) {
                throw IllegalStateException("Подготовка базы чата ещё не завершена. Повторите позже; исходная история сохранена.",timeout)
            }
        }
        val fresh=source.snapshot(snapshot.session.id) ?: error("Чат уже удалён")
        val current=fresh.headers.associateBy {it.graph.id}
        check(fresh.session.branchSelectionsJson==snapshot.session.branchSelectionsJson &&
            fresh.session.compactedUpToOrder==snapshot.session.compactedUpToOrder && eligible.all {current[it.graph.id]==it}) {
            "История изменилась при подготовке базы. Повторите операцию; оригиналы сохранены."
        }
    }
    private suspend fun rebuild(work:Work) {
        val db=helper.writableDatabase
        val sid=work.snapshot.session.id
        val liveSessions=source.sessionIds()
        val storedSessions=db.rawQuery("SELECT DISTINCT sessionId FROM indexed_messages",null).use {c ->buildList {while(c.moveToNext()) add(c.getString(0))}}
        storedSessions.filter {it !in liveSessions}.forEach {removeSession(db,it)}
        val live=source.snapshot(sid) ?: run {removeSession(db,sid);return}
        var current=live.headers.associateBy {it.graph.id}
        val indexed=db.rawQuery("SELECT messageId FROM indexed_messages WHERE sessionId=?",arrayOf(sid)).use {c ->buildList {while(c.moveToNext()) add(c.getString(0))}}
        for(id in indexed) if(id !in current) remove(db,sid,id)
        for(header in work.headers.asReversed()) {
            currentCoroutineContext().ensureActive()
            if(pending.containsKey(sid)) break
            var activeHeader = current[header.graph.id] ?: continue
            if(activeHeader.graph.id != header.graph.id) continue
            var text: String? = null
            var staleAttempt = 0
            while (text == null) {
                staleAttempt++
                val m = activeHeader.graph
                val fp = fingerprint(activeHeader)
                val old = db.rawQuery("SELECT fingerprint FROM indexed_messages WHERE sessionId=? AND messageId=?",arrayOf(sid,m.id)).use {if(it.moveToFirst()) it.getString(0) else null}
                if (old == fp) break
                try {
                    text = source.content(activeHeader)
                } catch (stale: StaleHistorySnapshotException) {
                    if (staleAttempt >= 3) throw stale
                    val refreshed = source.snapshot(sid) ?: return
                    current = refreshed.headers.associateBy { it.graph.id }
                    activeHeader = current[header.graph.id] ?: break
                }
            }
            val resolvedText = text ?: continue
            val m = activeHeader.graph
            val fingerprint = fingerprint(activeHeader)
            db.beginTransaction()
            try {
                removeRows(db,sid,m.id)
                for((offset,fragment) in HistoryRecallPolicy.fragments(resolvedText)) {
                    currentCoroutineContext().ensureActive()
                    db.execSQL("INSERT INTO history_fragments(sessionId,messageId,role,orderIndex,offsetChar,sourceChars) VALUES(?,?,?,?,?,?)",arrayOf(sid,m.id,m.role,m.orderIndex,offset,resolvedText.length))
                    val rowId=db.rawQuery("SELECT last_insert_rowid()",null).use {it.moveToFirst();it.getLong(0)}
                    db.execSQL("INSERT INTO history_fts(rowid,text) VALUES(?,?)",arrayOf(rowId,fragment))
                }
                db.execSQL("INSERT OR REPLACE INTO indexed_messages(sessionId,messageId,fingerprint) VALUES(?,?,?)",arrayOf(sid,m.id,fingerprint))
                db.setTransactionSuccessful()
            } finally {db.endTransaction()}
            delay(2)
        }
        val vectors=semantic?.takeIf {it.ready} ?: return
        val done=vectors.completed(sid)
        for(header in work.headers.asReversed()) {
            currentCoroutineContext().ensureActive()
            if(pending.containsKey(sid) || !vectors.ready) break
            if(header!=current[header.graph.id] || done[header.graph.id]==fingerprint(header)) continue
            vectors.indexMessage(sid,header) {!pending.containsKey(sid)}
            delay(2)
        }
    }
    private data class Ref(val id:Long,val messageId:String,val role:String,val order:Int,val offset:Int,val chars:Int,val score:Double)
    suspend fun candidates(snapshot:ChatHistorySnapshot,branch:List<HistoryMessageHeader>,includedIds:Set<String>,
        query:String,questionOrder:Int):HistoryRecallCandidates=withContext(Dispatchers.IO) {
        val terms=HistoryRecallPolicy.terms(query)
        if(query.isBlank()) return@withContext HistoryRecallCandidates(query,emptyList())
        val eligible=branch.filter {it.graph.id !in includedIds && it.graph.orderIndex<questionOrder &&
            it.graph.role in setOf("USER","ASSISTANT","TOOL") && !it.graph.isStreaming && !it.graph.isError}
        val db=helper.readableDatabase
        val saved=mutableMapOf<String,String>()
        for(batch in eligible.chunked(300)) {
            val sql="SELECT messageId,fingerprint FROM indexed_messages WHERE sessionId=? AND messageId IN (${batch.joinToString(",") {"?"}})"
            db.rawQuery(sql,(listOf(snapshot.session.id)+batch.map {it.graph.id}).toTypedArray()).use {c ->while(c.moveToNext()) saved[c.getString(0)]=c.getString(1)}
        }
        val ready=eligible.filter {saved[it.graph.id]==fingerprint(it)}

        val best=PriorityQueue(compareBy<Ref> {it.score}.thenBy {it.order}.thenByDescending {it.offset})
        var matched=0
        // Rank all eligible matches using compact matchinfo; restore only 32 final fragment texts.
        for(batch in (if(terms.isEmpty()) emptyList() else ready.chunked(300))) {
            currentCoroutineContext().ensureActive()
            val sql="$MATCH_SQL AND f.messageId IN (${batch.joinToString(",") {"?"}})"
            val args=(listOf(matchQuery(terms),snapshot.session.id)+batch.map {it.graph.id}).toTypedArray()
            db.rawQuery(sql,args).use {c ->while(c.moveToNext()) {
                currentCoroutineContext().ensureActive();matched++
                val score=matchScore(c.getBlob(6))*(if(c.getString(2)=="USER") 1.2 else 1.0)
                if(score>0) {best+=Ref(c.getLong(0),c.getString(1),c.getString(2),c.getInt(3),c.getInt(4),c.getInt(5),score);if(best.size>32) best.poll()}
            }}
        }
        val fingerprints=ready.associate {it.graph.id to fingerprint(it)}
        val hits=best.toList().sortedWith(compareByDescending<Ref> {it.score}.thenByDescending {it.order}.thenBy {it.offset}).mapNotNull {ref ->
            db.rawQuery("SELECT history_fts.text FROM history_fts JOIN history_fragments f ON f.id=history_fts.rowid JOIN indexed_messages i ON i.sessionId=f.sessionId AND i.messageId=f.messageId WHERE f.id=? AND f.sessionId=? AND f.messageId=? AND f.offsetChar=? AND i.fingerprint=?",
                arrayOf(ref.id.toString(),snapshot.session.id,ref.messageId,ref.offset.toString(),fingerprints.getValue(ref.messageId))).use {c ->
                if(!c.moveToFirst()) null else HistoryRecallHit(ref.messageId,ref.role,ref.order,ref.offset,ref.chars,c.getString(0),ref.score)
            }
        }
        val semanticRequested=semantic?.ready==true
        val semanticResult=if(semanticRequested) try {semantic?.search(snapshot.session.id,ready,query)}
            catch(cancelled:CancellationException) {throw cancelled}
            catch(td:ThreadDeath) {throw td}
            catch(_:Throwable) {null} else null
        val semanticReady=semanticResult?.readyIds.orEmpty()
        val toIndex=eligible.filter {saved[it.graph.id]!=fingerprint(it) || semanticRequested && it.graph.id !in semanticReady}
        if(toIndex.isNotEmpty()) enqueue(snapshot,toIndex)
        HistoryRecallCandidates(query,HistoryRecallFusion.merge(hits,semanticResult?.hits.orEmpty()),eligible.size,matched,ready.size,ready.size<eligible.size,
            semanticIndexedMessages=semanticReady.size,semanticIndexPending=semanticRequested && semanticReady.size<eligible.size,
            semanticAvailable=semanticResult?.available==true,semanticScannedFragments=semanticResult?.scannedFragments ?: 0,
            retrievalMode=if(semanticResult?.available==true) "indexed_hybrid_local" else if(semanticRequested) "indexed_text_recall_semantic_unavailable" else "indexed_text_recall")
    }
    data class IndexedSessionHit(
        val sessionId: String,
        val messageId: String,
        val role: String,
        val orderIndex: Int,
        val offsetChar: Int,
        val sourceChars: Int,
        val text: String,
        val score: Double
    )

    data class FolderIndexSearchResult(
        val hits: List<IndexedSessionHit>,
        val indexedSessionIds: Set<String>
    )

    private data class MultiRef(
        val id: Long,
        val sessionId: String,
        val messageId: String,
        val role: String,
        val order: Int,
        val offset: Int,
        val chars: Int,
        val score: Double
    )

    /** Fast read-only multi-session FTS search used for Folder Shared Context across active + archived sibling chats. */
    suspend fun searchSessions(
        sessionIds: Set<String>,
        query: String,
        limit: Int = 12
    ): FolderIndexSearchResult = withContext(Dispatchers.IO) {
        if (sessionIds.isEmpty() || query.isBlank()) {
            return@withContext FolderIndexSearchResult(emptyList(), emptySet())
        }
        val terms = HistoryRecallPolicy.terms(query)
        val matchExpr = if (terms.isEmpty()) "" else matchQuery(terms)
        val db = helper.readableDatabase
        val indexedSessions = linkedSetOf<String>()
        for (batch in sessionIds.toList().chunked(300)) {
            currentCoroutineContext().ensureActive()
            val sql = "SELECT DISTINCT sessionId FROM indexed_messages WHERE sessionId IN (${batch.joinToString(",") { "?" }})"
            db.rawQuery(sql, batch.toTypedArray()).use { c ->
                while (c.moveToNext()) indexedSessions += c.getString(0)
            }
        }
        if (matchExpr.isBlank() || indexedSessions.isEmpty()) {
            return@withContext FolderIndexSearchResult(emptyList(), indexedSessions)
        }
        val capped = limit.coerceIn(1, 32)
        val best = PriorityQueue(compareBy<MultiRef> { it.score }.thenBy { it.order }.thenByDescending { it.offset })
        for (batch in indexedSessions.toList().chunked(300)) {
            currentCoroutineContext().ensureActive()
            val sql = "SELECT f.id,f.sessionId,f.messageId,f.role,f.orderIndex,f.offsetChar,f.sourceChars,matchinfo(history_fts,'pcx') " +
                "FROM history_fts JOIN history_fragments f ON f.id=history_fts.rowid " +
                "WHERE history_fts MATCH ? AND f.sessionId IN (${batch.joinToString(",") { "?" }})"
            val args = (listOf(matchExpr) + batch).toTypedArray()
            db.rawQuery(sql, args).use { c ->
                while (c.moveToNext()) {
                    currentCoroutineContext().ensureActive()
                    val score = matchScore(c.getBlob(7)) * (if (c.getString(3) == "USER") 1.2 else 1.0)
                    if (score > 0.0) {
                        best += MultiRef(c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getInt(4), c.getInt(5), c.getInt(6), score)
                        if (best.size > capped * 2) best.poll()
                    }
                }
            }
        }
        val sorted = best.toList()
            .sortedWith(compareByDescending<MultiRef> { it.score }.thenByDescending { it.order }.thenBy { it.offset })
            .take(capped)
        val hits = sorted.mapNotNull { ref ->
            db.rawQuery(
                "SELECT history_fts.text FROM history_fts JOIN history_fragments f ON f.id=history_fts.rowid " +
                    "WHERE f.id=? AND f.sessionId=? AND f.messageId=? AND f.offsetChar=?",
                arrayOf(ref.id.toString(), ref.sessionId, ref.messageId, ref.offset.toString())
            ).use { c ->
                if (!c.moveToFirst()) null
                else IndexedSessionHit(ref.sessionId, ref.messageId, ref.role, ref.order, ref.offset, ref.chars, c.getString(0), ref.score)
            }
        }
        FolderIndexSearchResult(hits, indexedSessions)
    }

    /** Quietly schedules background indexing for a cold sibling chat without blocking the calling request. */
    fun enqueueColdSession(snapshot: ChatHistorySnapshot) {
        if (pending.containsKey(snapshot.session.id)) return
        val eligible = snapshot.headers.filter {
            it.graph.role in setOf("USER", "ASSISTANT", "TOOL") && !it.graph.isError && !it.graph.isStreaming
        }
        if (eligible.isNotEmpty()) {
            enqueue(snapshot, eligible)
        }
    }

    private fun removeRows(db:SQLiteDatabase,sid:String,id:String) {
        db.execSQL("DELETE FROM semantic_messages WHERE sessionId=? AND messageId=?",arrayOf(sid,id))
        db.execSQL("DELETE FROM history_vectors WHERE fragmentId IN (SELECT id FROM history_fragments WHERE sessionId=? AND messageId=?)",arrayOf(sid,id))
        db.execSQL("DELETE FROM history_fts WHERE rowid IN (SELECT id FROM history_fragments WHERE sessionId=? AND messageId=?)",arrayOf(sid,id))
        db.execSQL("DELETE FROM history_fragments WHERE sessionId=? AND messageId=?",arrayOf(sid,id))
        db.execSQL("DELETE FROM indexed_messages WHERE sessionId=? AND messageId=?",arrayOf(sid,id))
    }
    private fun remove(db:SQLiteDatabase,sid:String,id:String) {
        db.beginTransaction();try {removeRows(db,sid,id);db.setTransactionSuccessful()} finally {db.endTransaction()}
    }
    private fun removeSession(db:SQLiteDatabase,sid:String) {
        val ids=db.rawQuery("SELECT messageId FROM indexed_messages WHERE sessionId=?",arrayOf(sid)).use {c ->buildList {while(c.moveToNext()) add(c.getString(0))}}
        ids.forEach {remove(db,sid,it)}
    }
    /** Purges cached semantic history vectors (e.g. when the local ONNX model is removed). */
    suspend fun clearSemanticVectors() = withContext(Dispatchers.IO) {
        runCatching {
            val db = helper.writableDatabase
            db.beginTransaction()
            try {
                db.execSQL("DELETE FROM semantic_messages")
                db.execSQL("DELETE FROM history_vectors")
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }
    companion object {
        /** Purges semantic vectors directly on disk even if no HistoryRecallIndex instance is open yet. */
        suspend fun clearPersistedSemanticVectors(context: Context) = withContext(Dispatchers.IO) {
            val dbFile = File(context.noBackupFilesDir, "chat-history-recall-v1.db")
            if (!dbFile.isFile) return@withContext
            runCatching {
                SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                    db.beginTransaction()
                    try {
                        db.execSQL("DELETE FROM semantic_messages")
                        db.execSQL("DELETE FROM history_vectors")
                        db.setTransactionSuccessful()
                    } finally {
                        db.endTransaction()
                    }
                }
            }
        }
        fun upgradeDerivedIndex(db:SQLiteDatabase,oldVersion:Int,newVersion:Int) {
            check(oldVersion==1 && newVersion==2);SqliteHistoryVectorStore.CREATE_SQL.forEach {db.execSQL(it)}
        }
        val CREATE_SQL=listOf(
            "CREATE TABLE indexed_messages(sessionId TEXT NOT NULL,messageId TEXT NOT NULL,fingerprint TEXT NOT NULL,PRIMARY KEY(sessionId,messageId))",
            "CREATE TABLE history_fragments(id INTEGER PRIMARY KEY,sessionId TEXT NOT NULL,messageId TEXT NOT NULL,role TEXT NOT NULL,orderIndex INTEGER NOT NULL,offsetChar INTEGER NOT NULL,sourceChars INTEGER NOT NULL)",
            "CREATE INDEX history_fragment_owner ON history_fragments(sessionId,messageId)",
            "CREATE VIRTUAL TABLE history_fts USING fts4(text,tokenize=unicode61)")+SqliteHistoryVectorStore.CREATE_SQL
        const val MATCH_SQL="SELECT f.id,f.messageId,f.role,f.orderIndex,f.offsetChar,f.sourceChars,matchinfo(history_fts,'pcx') FROM history_fts JOIN history_fragments f ON f.id=history_fts.rowid WHERE history_fts MATCH ? AND f.sessionId=?"
        fun fingerprint(header:HistoryMessageHeader)="${header.contentHash}:${header.graph.role}:${header.graph.orderIndex}"
        fun matchQuery(terms:List<String>)=terms.filter {it.matches(Regex("[\\p{L}\\p{N}_]{2,}"))}.take(16).joinToString(" OR ") {"\"$it*\""}
        /** Native-endian uint32 pcx data; other chats' word frequencies do not affect this score. */
        fun matchScore(blob:ByteArray):Double {
            if(blob.size<8 || blob.size%4!=0) return 0.0
            val b=ByteBuffer.wrap(blob).order(ByteOrder.nativeOrder())
            val phrases=b.int.toLong() and 0xffffffffL;val columns=b.int.toLong() and 0xffffffffL
            if(phrases !in 1..16 || columns!=1L || blob.size.toLong()!=8+phrases*columns*12) return 0.0
            var score=0.0
            repeat(phrases.toInt()) {val hits=b.int.toLong() and 0xffffffffL;b.int;b.int;if(hits>0) score+=1.0+ln(1.0+hits)}
            return score
        }
    }
}
