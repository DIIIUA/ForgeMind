package com.forgemind.app.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey
import androidx.sqlite.db.SupportSQLiteDatabase
import com.forgemind.app.agent.ModelHandoffPolicy
import com.forgemind.app.data.history.JsonArrayMetadataReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.StringReader
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.UUID
import kotlinx.serialization.json.*

/** Disposable projection. It is rebuilt from originals on archive import; it is never the chat text. */
@Entity(tableName="message_read_metadata",foreignKeys=[ForeignKey(entity=ChatMessageEntity::class,
    parentColumns=["id"],childColumns=["id"],onDelete=ForeignKey.CASCADE)])
data class MessageReadMetadataEntity(@PrimaryKey val id:String,val revision:String,val contentHash:String,
    val toolIdsJson:String,val longContent:Boolean,val hasImage:Boolean,
    val handoffProvider:String?,val handoffModel:String?)

object MessageReadMetadataSql {
    const val GRAPH_INDEX="CREATE INDEX IF NOT EXISTS index_chat_messages_graph_read ON chat_messages(sessionId,orderIndex,createdAt,id,role,parentMessageId,toolCallId,toolName,isStreaming,isError,excludedFromContext,providerId,modelId,assistantId,promptTokens,completionTokens)"
    const val CREATE="CREATE TABLE IF NOT EXISTS message_read_metadata (id TEXT NOT NULL, revision TEXT NOT NULL, contentHash TEXT NOT NULL, toolIdsJson TEXT NOT NULL, longContent INTEGER NOT NULL, hasImage INTEGER NOT NULL, handoffProvider TEXT, handoffModel TEXT, PRIMARY KEY(id), FOREIGN KEY(id) REFERENCES chat_messages(id) ON UPDATE NO ACTION ON DELETE CASCADE)"
    const val MISSING="SELECT m.id FROM chat_messages m LEFT JOIN message_read_metadata r ON r.id=m.id WHERE r.id IS NULL ORDER BY m.id LIMIT 128"
    fun toolIds(raw:String):String=toolIds(StringReader(raw))
    private fun toolIds(reader:java.io.Reader):String {
        val fields=JsonArrayMetadataReader.fields(reader,setOf("id")) ?: return "null"
        return buildJsonArray {fields.forEach { f -> f["id"]?.let { id ->add(buildJsonObject {put("id",id)}) }}}.toString()
    }
    private fun image(reader:java.io.Reader):Boolean=JsonArrayMetadataReader.fields(reader,setOf("kind","mimeType"))
        ?.any {it["kind"].equals("image",true) || it["mimeType"]?.startsWith("image/")==true}==true
    fun from(message:ChatMessageEntity,contentHash:String=LargeTextCodec.hash(message.content.toByteArray(Charsets.UTF_8))):MessageReadMetadataEntity {
        val target=ModelHandoffPolicy.packet(message)?.to
        return MessageReadMetadataEntity(message.id,UUID.randomUUID().toString(),contentHash,toolIds(message.toolCallsJson),
            message.content.length>2400,image(StringReader(message.attachmentsJson)),target?.providerId,target?.modelId)
    }
    fun put(db:SupportSQLiteDatabase,row:MessageReadMetadataEntity) {
        db.execSQL("INSERT OR REPLACE INTO message_read_metadata(id,revision,contentHash,toolIdsJson,longContent,hasImage,handoffProvider,handoffModel) VALUES(?,?,?,?,?,?,?,?)",
            arrayOf(row.id,row.revision,row.contentHash,row.toolIdsJson,if(row.longContent) 1 else 0,if(row.hasImage) 1 else 0,row.handoffProvider,row.handoffModel))
    }
    /** Direct/legacy SQL mutations cannot retain a projection of older text or arguments. */
    fun installTriggers(db:SupportSQLiteDatabase) {
        db.execSQL("DROP TRIGGER IF EXISTS message_metadata_update")
        db.execSQL("CREATE TRIGGER IF NOT EXISTS message_metadata_update AFTER UPDATE OF content,thinking,toolCallsJson,toolCardsJson,attachmentsJson,sessionId,role,toolName,isStreaming,isError,excludedFromContext,parentMessageId ON chat_messages BEGIN DELETE FROM message_read_metadata WHERE id=NEW.id; END")
        for(table in listOf("large_text_fields","large_text_chunks")) for(action in listOf("INSERT","UPDATE","DELETE")) {
            val ref=if(action=="DELETE") "OLD" else "NEW"
            db.execSQL("CREATE TRIGGER IF NOT EXISTS message_metadata_${table}_${action.lowercase()} AFTER $action ON $table WHEN $ref.ownerTable='chat_messages' BEGIN DELETE FROM message_read_metadata WHERE id=$ref.ownerId; END")
        }
    }
    fun repairMissing(db:SupportSQLiteDatabase):Int {
        if(db.isReadOnly) return 0
        val own=!db.inTransaction();if(own) db.beginTransaction()
        try {
            var repaired=0
            while(true) {
                val ids=db.query(MISSING).use { c ->buildList {while(c.moveToNext()) add(c.getString(0))} }
                if(ids.isEmpty()) break
                for(id in ids) {
                    val content=fieldHeader(db,id,"content")
                    val hash=content?.third ?: field(db,id,"content").use { input ->
                        val digest=MessageDigest.getInstance("SHA-256");val buffer=ByteArray(65536)
                        while(true) {val n=input.read(buffer);if(n<0) break;digest.update(buffer,0,n)}
                        LargeTextCodec.hex(digest.digest())
                    }
                    val long=if(content!=null) {
                        if(content.first>LargeTextCodec.INLINE_BYTES) true
                        else reader(db,id,"content").use { it.readText().length>2400 }
                    } else db.query("SELECT CASE WHEN length(CAST(content AS BLOB))>65536 THEN NULL ELSE content END FROM chat_messages WHERE id=?",arrayOf(id)).use {c ->check(c.moveToFirst());c.isNull(0) || c.getString(0).length>2400}
                    val calls=reader(db,id,"toolCallsJson").use(::toolIds)
                    val hasImage=reader(db,id,"attachmentsJson").use(::image)
                    val packetOwner=db.query("SELECT role='SYSTEM' AND toolName=?,sessionId FROM chat_messages WHERE id=?",arrayOf(ModelHandoffPolicy.EVENT_TOOL_NAME,id)).use {c ->check(c.moveToFirst());(c.getInt(0)!=0) to c.getString(1)}
                    val target=if(packetOwner.first) reader(db,id,"content").use {r ->runCatching {ModelHandoffPolicy.decode(r.readText()).takeIf {it.sessionId==packetOwner.second}?.to}.getOrNull()} else null
                    put(db,MessageReadMetadataEntity(id,UUID.randomUUID().toString(),hash,calls,long,hasImage,target?.providerId,target?.modelId));repaired++
                }
            }
            if(own) db.setTransactionSuccessful();return repaired
        } finally {if(own) db.endTransaction()}
    }
    private fun fieldHeader(db:SupportSQLiteDatabase,id:String,name:String):Triple<Long,Int,String>? =
        db.query("SELECT byteCount,partCount,sha256 FROM large_text_fields WHERE ownerTable='chat_messages' AND ownerId=? AND fieldName=?",arrayOf(id,name)).use {c ->
            if(c.moveToFirst()) Triple(c.getLong(0),c.getInt(1),c.getString(2)) else null
        }
    private fun reader(db:SupportSQLiteDatabase,id:String,name:String)=InputStreamReader(field(db,id,name),
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT))
    /** One native SQLite slice/chunk per read. Never puts an oversized string in CursorWindow. */
    private fun field(db:SupportSQLiteDatabase,id:String,name:String):InputStream {
        require(name in setOf("content","toolCallsJson","attachmentsJson"))
        val header=fieldHeader(db,id,name)
        val size=header?.first ?: db.query("SELECT length(CAST(`$name` AS BLOB)) FROM chat_messages WHERE id=?",arrayOf(id)).use {c ->check(c.moveToFirst());c.getLong(0)}
        val digest=MessageDigest.getInstance("SHA-256")
        return object:InputStream() {
            var offset=0L;var chunk=ByteArray(0);var position=0;var part=0;var checked=false
            private fun eof() {
                if(checked) return;checked=true
                if(header!=null) {
                    val actual=db.query("SELECT COUNT(*) FROM large_text_chunks WHERE ownerTable='chat_messages' AND ownerId=? AND fieldName=?",arrayOf(id,name)).use {c ->c.moveToFirst();c.getInt(0)}
                    check(part==header.second && actual==part && LargeTextCodec.hex(digest.digest())==header.third) {"Large-text integrity check failed; originals retained"}
                }
            }
            override fun read():Int {val one=ByteArray(1);return if(read(one,0,1)<0) -1 else one[0].toInt() and 255}
            override fun read(out:ByteArray,off:Int,len:Int):Int {
                if(len==0) return 0
                if(offset==size) {eof();return -1}
                if(position==chunk.size) {
                    chunk=if(header!=null) db.query("SELECT data FROM large_text_chunks WHERE ownerTable='chat_messages' AND ownerId=? AND fieldName=? AND partIndex=?",arrayOf(id,name,part++)).use {c ->check(c.moveToFirst()) {"Missing large-text chunk"};c.getBlob(0)}
                    else db.query("SELECT substr(CAST(`$name` AS BLOB),?,65536) FROM chat_messages WHERE id=?",arrayOf(offset+1,id)).use {c ->check(c.moveToFirst());c.getBlob(0)}
                    position=0;check(chunk.isNotEmpty() && chunk.size<=65536 && chunk.size<=size-offset) {"Invalid text chunk"}
                }
                val n=minOf(len,chunk.size-position);chunk.copyInto(out,off,position,position+n);digest.update(chunk,position,n);position+=n;offset+=n;return n
            }
            override fun close() {val buffer=ByteArray(65536);while(read(buffer)>=0) {}}
        }
    }
}
