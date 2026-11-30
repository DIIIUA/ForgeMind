package com.forgemind.app

import com.forgemind.app.data.sync.*
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.*
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.Closeable
import java.io.File
import java.util.UUID

/** In-memory conditional WebDAV server. All network tests are loopback; no user endpoint is contacted. */
internal class SyncTestRemote:Closeable {
    val server=MockWebServer();val workspace=UUID.randomUUID().toString()
    val objects=linkedMapOf<String,ByteArray>();var serial=0;var collection=false
    var beforeHeadPut:(()->Unit)?=null
    init {
        server.dispatcher=object:Dispatcher(){override fun dispatch(request:RecordedRequest):MockResponse=synchronized(objects) {
            val path=request.path!!.substringBefore('?');val collectionPath="/$workspace/"
            if(request.method=="MKCOL") {if(path!=collectionPath)return@synchronized MockResponse().setResponseCode(409)
                if(collection)return@synchronized MockResponse().setResponseCode(405);collection=true;return@synchronized MockResponse().setResponseCode(201)}
            if(!path.startsWith(collectionPath))return@synchronized MockResponse().setResponseCode(404)
            val name=path.removePrefix(collectionPath)
            if(request.method=="GET")return@synchronized objects[name]?.let {bytes->
                MockResponse().setBody(Buffer().write(bytes)).apply{if(name=="index")setHeader("ETag","\"$serial\"")}
            }?:MockResponse().setResponseCode(404)
            if(request.method=="PUT") {
                if(name=="index"){beforeHeadPut?.also{beforeHeadPut=null;it()}}
                val existing=objects[name]
                if(request.getHeader("If-None-Match")=="*" && existing!=null)return@synchronized MockResponse().setResponseCode(412)
                request.getHeader("If-Match")?.let{if(existing==null || it!="\"$serial\"")return@synchronized MockResponse().setResponseCode(412)}
                objects[name]=request.body.readByteArray();if(name=="index")serial++
                return@synchronized MockResponse().setResponseCode(201)
            }
            MockResponse().setResponseCode(405)
        }}
        server.start()
    }
    val config get()=HistorySyncRemoteConfig(server.url("/").toString(),workspace=workspace)
    fun protocol(root:File,key:HistorySyncKey)=HistorySyncProtocol(HistorySyncTransport(allowLoopbackForTests=true),config,"",key,root,UUID.randomUUID().toString())
    override fun close(){server.close()}
}

class HistorySyncProtocolTests {
    @get:Rule val temp=TemporaryFolder()
    private fun key()=HistorySyncKey.fromMaterial(ByteArray(32){it.toByte()})
    @Test fun encryptedRevisionChainPublishesAndDownloadsTheExactSnapshot()=runBlocking<Unit> {
        SyncTestRemote().use{remote->key().use{key->val protocol=remote.protocol(temp.newFolder(),key)
            val plain=temp.newFile().also{it.writeText("私有ные размышления🙂".repeat(100000)+"SYNC_END")}
            val staged=protocol.stageSnapshot(plain)
            val first=protocol.publish(staged,null);assertEquals(0,first.pointer.current.generation)
            assertEquals(first,protocol.current())
            val copy=protocol.downloadSnapshot(first.pointer.current)
            assertArrayEquals(plain.readBytes(),copy.readBytes());copy.delete();staged.file.delete()
            synchronized(remote.objects){assertTrue(remote.objects.values.none{it.toString(Charsets.ISO_8859_1).contains("SYNC_END")})}
        }}
    }
    @Test fun concurrentPublicationIsRejectedInsteadOfOverwritingAnotherDevice()=runBlocking<Unit> {
        SyncTestRemote().use{remote->key().use{key->val a=remote.protocol(temp.newFolder(),key);val b=remote.protocol(temp.newFolder(),key)
            val plain=temp.newFile().also{it.writeText("A")};val first=a.stageSnapshot(plain);a.publish(first,null)
            val staged=b.stageSnapshot(plain)
            try{b.publish(staged,null);fail()}catch(_:HistorySyncHeadChanged){}
            assertEquals(0,a.current()!!.pointer.current.generation)
            first.file.delete();staged.file.delete()
        }}
    }
    @Test fun multipleSkippedRemoteGenerationsAreVerifiedBackToTheExactLocalBase()=runBlocking<Unit> {
        SyncTestRemote().use{remote->key().use{key->val protocol=remote.protocol(temp.newFolder(),key);val plain=temp.newFile().also{it.writeText("state")}
            val staged=protocol.stageSnapshot(plain);val first=protocol.publish(staged,null)
            val second=protocol.publish(staged,first);val third=protocol.publish(staged,second)
            protocol.requireDescendant(first.pointer.current,third.pointer.current)
            try{protocol.requireDescendant(third.pointer.current,first.pointer.current);fail()}catch(_:IllegalStateException){}
            staged.file.delete()
        }}
    }
    @Test fun sameGenerationForkAndCorruptedImmutableRevisionAreRefused()=runBlocking<Unit> {
        SyncTestRemote().use{remote->key().use{key->val protocol=remote.protocol(temp.newFolder(),key);val plain=temp.newFile().also{it.writeText("state")}
            val staged=protocol.stageSnapshot(plain);val first=protocol.publish(staged,null)
            val wrong=first.pointer.current.copy(objectRef=first.pointer.current.objectRef.copy(sha256="a".repeat(64)))
            try{protocol.requireDescendant(wrong,first.pointer.current);fail()}catch(_:IllegalStateException){}
            synchronized(remote.objects){remote.objects[first.pointer.current.objectRef.name]!!.let{it[it.lastIndex]=(it.last().toInt() xor 1).toByte()}}
            try{protocol.revision(first.pointer.current);fail()}catch(_:IllegalStateException){}
            staged.file.delete()
        }}
    }
    @Test fun wrongWorkspaceKeyCannotOpenRootOrSnapshots()=runBlocking<Unit> {
        SyncTestRemote().use{remote->key().use{key->val protocol=remote.protocol(temp.newFolder(),key);val plain=temp.newFile().also{it.writeText("state")}
            val staged=protocol.stageSnapshot(plain);protocol.publish(staged,null)
            HistorySyncKey.fromMaterial(ByteArray(32){99}).use{wrong->try{remote.protocol(temp.newFolder(),wrong).current();fail()}catch(_:Exception){}}
            staged.file.delete()
        }}
    }
}
