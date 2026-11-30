package com.forgemind.app.data.sync

import kotlinx.coroutines.*
import kotlinx.serialization.Serializable
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.*
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit

@Serializable
data class HistorySyncRemoteConfig(val directoryUrl:String,val username:String="",val workspace:String) {
    fun validate(){target(false);require(':' !in username && username.length<=1024);require(UUID.fromString(workspace).toString()==workspace)}
    internal fun target(loopback:Boolean):HttpUrl {
        val url=directoryUrl.trim().toHttpUrlOrNull()?:error("Invalid history sync directory")
        require(url.isHttps || loopback && url.host in setOf("127.0.0.1","localhost","::1"))
        require(url.username.isEmpty() && url.password.isEmpty() && url.query==null && url.fragment==null)
        require(UUID.fromString(workspace).toString()==workspace && ':' !in username && username.length<=1024)
        return url.newBuilder().encodedPath(url.encodedPath.trimEnd('/')+"/").addPathSegment(workspace).addPathSegment("").build()
    }
}
data class HistorySyncRemoteRoot(val bytes:ByteArray,val etag:String) {override fun toString()="HistorySyncRemoteRoot(redacted)"}
class HistorySyncHttpFailure(val operation:String,val code:Int):IOException("History sync $operation: HTTP $code")
class HistorySyncHeadChanged:IOException("Another device changed the history synchronization head")

internal object HistorySyncHashes {
    fun bytes(value:ByteArray)=MessageDigest.getInstance("SHA-256").digest(value).joinToString(""){"%02x".format(it)}
    fun file(file:File,cancelled:()->Unit={}):String {
        val sha=MessageDigest.getInstance("SHA-256");val buffer=ByteArray(65536)
        file.inputStream().use{input->while(true){cancelled();val n=input.read(buffer);if(n<0)break;sha.update(buffer,0,n)}}
        return sha.digest().joinToString(""){"%02x".format(it)}
    }
}

/** Cooperative WebDAV/HTTP storage: immutable objects, full readback and strong If-Match root CAS. */
class HistorySyncTransport internal constructor(client:OkHttpClient=OkHttpClient(),private val allowLoopbackForTests:Boolean=false) {
    private val client=client.newBuilder().followRedirects(false).followSslRedirects(false)
        .cookieJar(CookieJar.NO_COOKIES).authenticator(Authenticator.NONE)
        .connectTimeout(30,TimeUnit.SECONDS).readTimeout(60,TimeUnit.SECONDS)
        .writeTimeout(120,TimeUnit.SECONDS).callTimeout(8,TimeUnit.MINUTES).build()
    private fun url(config:HistorySyncRemoteConfig,name:String):HttpUrl {
        require(name=="index" || HistorySyncObjectRef.validName(name))
        return config.target(allowLoopbackForTests).newBuilder().addPathSegment(name).build()
    }
    private fun request(config:HistorySyncRemoteConfig,password:String,url:HttpUrl)=Request.Builder().url(url).apply {
        if(config.username.isNotEmpty())header("Authorization",Credentials.basic(config.username,password,Charsets.UTF_8))
    }
    /** Structured IO is joined before return/cancellation, so callers can safely dispose owned temp files. */
    private suspend fun <T> perform(request:Request,consume:(Response)->T):T=coroutineScope {
        val call=client.newCall(request)
        val cancellation=launch(start=CoroutineStart.UNDISPATCHED){try{awaitCancellation()}finally{call.cancel()}}
        try{withContext(Dispatchers.IO){call.execute().use(consume)}}
        catch(error:Throwable){currentCoroutineContext().ensureActive();throw error}
        finally{cancellation.cancel()}
    }
    private fun bounded(response:Response,limit:Long):ByteArray {
        val body=requireNotNull(response.body);require(body.contentLength()<=limit)
        return body.byteStream().use{input->val out=ByteArrayOutputStream();val buffer=ByteArray(8192)
            while(true){val n=input.read(buffer);if(n<0)break;require(out.size().toLong()+n<=limit);out.write(buffer,0,n)};out.toByteArray()}
    }
    private fun strongEtag(response:Response):String=checkNotNull(response.header("ETag")).also(::validateEtag)
    internal fun validateEtag(tag:String) {
        require(tag.length in 2..512 && tag.first()=='"' && tag.last()=='"' &&
            tag.substring(1,tag.lastIndex).all{it.code in 0x21..0x7e && it!='"'}){"A strong ETag is required for history synchronization"}
    }
    suspend fun ensureCollection(config:HistorySyncRemoteConfig,password:String) {
        val req=request(config,password,config.target(allowLoopbackForTests)).method("MKCOL",ByteArray(0).toRequestBody()).build()
        perform(req){response->if(response.code !in setOf(201,405))throw HistorySyncHttpFailure("MKCOL",response.code)}
    }
    suspend fun root(config:HistorySyncRemoteConfig,password:String):HistorySyncRemoteRoot? =
        perform(request(config,password,url(config,"index")).get().build()){response->
            when(response.code){404->null;200->HistorySyncRemoteRoot(bounded(response,MAX_METADATA),strongEtag(response))
                else->throw HistorySyncHttpFailure("GET head",response.code)}
        }
    suspend fun metadata(config:HistorySyncRemoteConfig,password:String,name:String):ByteArray =
        perform(request(config,password,url(config,name)).get().build()){response->
            if(response.code!=200)throw HistorySyncHttpFailure("GET revision",response.code)
            bounded(response,MAX_METADATA)
        }
    suspend fun download(config:HistorySyncRemoteConfig,password:String,objectRef:HistorySyncObjectRef,destination:File) {
        objectRef.validate();require(!destination.exists() && destination.createNewFile())
        try{perform(request(config,password,url(config,objectRef.name)).get().build()){response->
            if(response.code!=200)throw HistorySyncHttpFailure("GET object",response.code)
            val body=requireNotNull(response.body);require(body.contentLength()<0 || body.contentLength()==objectRef.bytes)
            val digest=MessageDigest.getInstance("SHA-256");var bytes=0L
            FileOutputStream(destination).use{out->body.byteStream().use{input->val buffer=ByteArray(65536)
                while(true){val n=input.read(buffer);if(n<0)break;bytes+=n;require(bytes<=objectRef.bytes);out.write(buffer,0,n);digest.update(buffer,0,n)}}
                out.fd.sync()}
            check(bytes==objectRef.bytes && digest.digest().joinToString(""){"%02x".format(it)}==objectRef.sha256){"Synchronization object changed"}
        }}catch(error:Throwable){destination.delete();throw error}
    }
    suspend fun upload(config:HistorySyncRemoteConfig,password:String,objectRef:HistorySyncObjectRef,source:File) {
        objectRef.validate();val coroutine=currentCoroutineContext()
        check(source.length()==objectRef.bytes && HistorySyncHashes.file(source){coroutine.ensureActive()}==objectRef.sha256)
        val req=request(config,password,url(config,objectRef.name)).header("If-None-Match","*")
            .put(source.asRequestBody("application/octet-stream".toMediaType())).build()
        perform(req){response->if(response.code !in setOf(200,201,204,412))throw HistorySyncHttpFailure("PUT object",response.code)}
        // A retry encountering the same immutable name is accepted only after exact readback.
        val checkFile=File(source.parentFile,"sync-readback-${UUID.randomUUID()}.partial")
        try{download(config,password,objectRef,checkFile)}finally{checkFile.delete()}
        check(HistorySyncHashes.file(source){coroutine.ensureActive()}==objectRef.sha256)
    }
    suspend fun compareAndSetRoot(config:HistorySyncRemoteConfig,password:String,expectedEtag:String?,bytes:ByteArray):String {
        require(bytes.size in 1..MAX_METADATA.toInt());expectedEtag?.let(::validateEtag)
        val req=request(config,password,url(config,"index")).apply {
            if(expectedEtag==null)header("If-None-Match","*") else header("If-Match",expectedEtag)
        }.put(bytes.toRequestBody("application/octet-stream".toMediaType())).build()
        perform(req){response->if(response.code==412)throw HistorySyncHeadChanged()
            if(response.code !in setOf(200,201,204))throw HistorySyncHttpFailure("PUT head",response.code)}
        val observed=checkNotNull(root(config,password));check(observed.bytes.contentEquals(bytes)){"Head publication is uncertain; retain the previous local base"}
        return observed.etag
    }
    companion object {const val MAX_METADATA=65536L}
}
