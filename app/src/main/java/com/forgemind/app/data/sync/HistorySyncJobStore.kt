package com.forgemind.app.data.sync

import com.forgemind.app.data.config.ConfigurationDocuments
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.withLock

internal fun historySyncDirectory(directory:File,syncDirectory:(File)->Unit) {
    val missing=mutableListOf<File>();var current:File?=directory
    while(current!=null && !current.exists()){missing+=current;current=current.parentFile}
    check(directory.isDirectory || directory.mkdirs());check(!Files.isSymbolicLink(directory.toPath()))
    for(created in missing){syncDirectory(created);created.parentFile?.let(syncDirectory)}
}

/** Dedicated job keys, never part of provider/vault/configuration export namespaces. */
interface HistorySyncJobCipher {
    fun create(generation:String)
    fun encrypt(generation:String,plain:ByteArray,aad:ByteArray):ByteArray
    fun decrypt(generation:String,encrypted:ByteArray,aad:ByteArray):ByteArray
}
class HistorySyncJobUnavailable:IllegalStateException("History synchronization credentials unavailable; retained data was kept")
class HistorySyncOwnerPasswordMismatch:IllegalStateException("Owner password does not match the retained synchronization key")

@Serializable data class HistorySyncJobProfile(val slot:String,val remote:HistorySyncRemoteConfig,val writer:String,
    val generation:String,val ciphertextSha256:String,val keyProof:String,val revision:Long,
    val enabled:Boolean=true,val background:Boolean=false,val unmetered:Boolean=true,val intervalMinutes:Long=60,val clientEpoch:String?=null,
    val configurationScopes:Set<ConfigurationSyncScope> = emptySet()) {
    fun validate() {
        remote.validate();require(slot==HistorySyncJobStore.slot(remote))
        require(UUID.fromString(writer).toString()==writer && UUID.fromString(generation).toString()==generation)
        require(HistorySyncMerge.hash(ciphertextSha256) && HistorySyncMerge.hash(keyProof) && revision>0)
        require(intervalMinutes in 15..10080)
        clientEpoch?.let{require(UUID.fromString(it).toString()==it)}
    }
    override fun toString()="HistorySyncJobProfile(slot=$slot, revision=$revision, credentials=redacted)"
}
@Serializable private data class JobRoute(val version:Int=1,val revision:Long=0,val active:String?=null,
    val profiles:List<HistorySyncJobProfile> = emptyList())
@Serializable private data class JobEnvelope(val payload:String,val sha256:String)

/** Authenticated maximum consent for this immutable encrypted generation. Metadata may stop work,
 * but cannot expand this consent. Revisions/selecting a saved profile do not grant new capabilities.
 */
@Serializable private data class JobAuthorization(val remote:HistorySyncRemoteConfig,val writer:String,val clientEpoch:String?,
    val configurationScopes:Set<ConfigurationSyncScope>,val enabled:Boolean,val background:Boolean,
    val unmetered:Boolean,val intervalMinutes:Long) {
    fun permits(profile:HistorySyncJobProfile)=remote==profile.remote && writer==profile.writer && clientEpoch==profile.clientEpoch &&
        configurationScopes==profile.configurationScopes && (!profile.enabled || enabled) && (!profile.background || background) &&
        unmetered==profile.unmetered && intervalMinutes==profile.intervalMinutes
    companion object {
        fun from(profile:HistorySyncJobProfile)=JobAuthorization(profile.remote,profile.writer,profile.clientEpoch,
            profile.configurationScopes.sortedBy{it.name}.toSet(),profile.enabled,profile.background,profile.unmetered,profile.intervalMinutes)
    }
}

/** Caller owns/always closes the key. HTTP password is a transient JVM String, not guaranteed erasable. */
class HistorySyncJobLease(val profile:HistorySyncJobProfile,val key:HistorySyncKey,val transportPassword:String):Closeable {
    override fun close()=key.close()
    override fun toString()="HistorySyncJobLease(redacted)"
}

/** Immutable encrypted generations in noBackup + metadata-only route/witness in filesDir.
 * A missing key/ciphertext/route never initializes a new empty selection. Old generations are retained.
 * A single process lock and OS file lock serialize route CAS across UI/workers/processes.
 */
class HistorySyncJobStore(private val root:File,private val route:File,private val cipher:HistorySyncJobCipher,
    private val syncDirectory:(File)->Unit,private val clientEpoch:String?=null) {
    private val json=Json{encodeDefaults=true;ignoreUnknownKeys=false}
    private val lock=locks.computeIfAbsent(root.canonicalPath){ReentrantLock()}
    init {
        clientEpoch?.let{require(UUID.fromString(it).toString()==it)}
        historySyncDirectory(root,syncDirectory);historySyncDirectory(route.parentFile!!,syncDirectory)
        check(!Files.isSymbolicLink(root.toPath()) && !Files.isSymbolicLink(route.toPath()))
    }
    private fun <T> locked(action:()->T):T=lock.withLock {
        val file=File(root,"jobs.lock");check(!Files.isSymbolicLink(file.toPath()))
        FileOutputStream(file,true).channel.use{channel->channel.lock().use{action()}}
    }
    private fun readBytes(file:File,max:Long):ByteArray {
        check(!Files.isSymbolicLink(file.toPath()) && file.isFile && file.length() in 1..max)
        return file.readBytes()
    }
    private fun stamp():String?=if(route.exists())HistorySyncHashes.bytes(readBytes(route,MAX_ROUTE))else null
    private fun raw():JobRoute {
        check(!Files.isSymbolicLink(route.toPath()))
        if(!route.exists()) {
            check(checkNotNull(root.listFiles()).none{it.extension=="job"}){"Retained job keys lost their route"}
            return JobRoute()
        }
        val envelope=json.decodeFromString<JobEnvelope>(readBytes(route,MAX_ROUTE).toString(Charsets.UTF_8))
        val bytes=ConfigurationDocuments.utf8(envelope.payload)
        try{check(HistorySyncHashes.bytes(bytes)==envelope.sha256)}finally{bytes.fill(0)}
        return json.decodeFromString<JobRoute>(envelope.payload).also {
            require(it.version==1 && it.revision>=0 && it.profiles.size<=100)
            require(it.profiles.map{p->p.slot}.distinct().size==it.profiles.size)
            it.profiles.forEach(HistorySyncJobProfile::validate)
            require(it.profiles.all{profile->profile.clientEpoch==clientEpoch})
            require(it.active==null || it.profiles.any{p->p.slot==it.active})
            require(it.profiles.all{p->p.revision<=it.revision})
        }
    }
    private fun file(id:String):File {
        require(UUID.fromString(id).toString()==id)
        return File(root,"$id.job").also{check(!Files.isSymbolicLink(it.toPath()) && it.canonicalFile.parentFile==root.canonicalFile)}
    }
    private fun aad(profile:HistorySyncJobProfile)=ConfigurationDocuments.utf8(
        "ForgeMind/history-sync/job-key/v1\n"+profile.remote.workspace+"\n"+profile.slot+"\n"+profile.generation)
    private fun proof(key:HistorySyncKey,remote:HistorySyncRemoteConfig):String {
        val material=key.copyMaterial()
        return try {
            val mac=Mac.getInstance("HmacSHA256");mac.init(SecretKeySpec(material,"HmacSHA256"))
            mac.doFinal(ConfigurationDocuments.utf8("ForgeMind/history-sync/job-proof/v1\n"+remote.workspace+"\n"+slot(remote)))
                .joinToString(""){"%02x".format(it)}
        }finally{material.fill(0)}
    }
    private fun matches(a:String,b:String)=MessageDigest.isEqual(a.toByteArray(Charsets.US_ASCII),b.toByteArray(Charsets.US_ASCII))
    private fun encode(key:HistorySyncKey,password:String,profile:HistorySyncJobProfile):ByteArray {
        val material=key.copyMaterial();val text=ConfigurationDocuments.utf8(password)
        val authorization=ConfigurationDocuments.utf8(json.encodeToString(JobAuthorization.from(profile)))
        try {
            require(text.size<=16384 && 44L+text.size+authorization.size<=MAX_SECRET-28)
            return ByteBuffer.allocate(44+text.size+authorization.size).putInt(2).put(material).putInt(text.size).put(text)
                .putInt(authorization.size).put(authorization).array()
        }finally{material.fill(0);text.fill(0);authorization.fill(0)}
    }
    private fun open(profile:HistorySyncJobProfile):HistorySyncJobLease {
        profile.validate()
        val encrypted=readBytes(file(profile.generation),MAX_SECRET)
        check(HistorySyncHashes.bytes(encrypted)==profile.ciphertextSha256)
        val plain=cipher.decrypt(profile.generation,encrypted,aad(profile))
        try {
            require(plain.size in 40..(MAX_SECRET-28).toInt())
            val input=ByteBuffer.wrap(plain);val version=input.int;require(version in 1..2)
            val material=ByteArray(32);input.get(material)
            val key=try{HistorySyncKey.fromMaterial(material)}finally{material.fill(0)}
            try {
                val length=input.int;require(length in 0..16384 && length<=input.remaining())
                val textBytes=ByteArray(length);input.get(textBytes)
                val text=try{decodeUtf8(textBytes)}finally{textBytes.fill(0)}
                if(version==1) {
                    // Old encrypted jobs authorize history only, regardless of a recomputed metadata checksum.
                    require(!input.hasRemaining() && profile.configurationScopes.isEmpty())
                }else {
                    require(input.remaining()>=4);val size=input.int;require(size>0 && size==input.remaining())
                    val bytes=ByteArray(size);input.get(bytes)
                    try{check(json.decodeFromString<JobAuthorization>(decodeUtf8(bytes)).permits(profile))}
                    finally{bytes.fill(0)}
                }
                check(matches(proof(key,profile.remote),profile.keyProof))
                return HistorySyncJobLease(profile,key,text)
            }catch(error:Throwable){key.close();throw error}
        }finally{plain.fill(0)}
    }
    private fun decodeUtf8(bytes:ByteArray)=Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
    private fun available(profile:HistorySyncJobProfile)=try{open(profile)}catch(_:Exception){throw HistorySyncJobUnavailable()}
    private fun encodeRoute(next:JobRoute):ByteArray {
        val text=json.encodeToString(next);val bytes=ConfigurationDocuments.utf8(text)
        val encoded=try{ConfigurationDocuments.utf8(json.encodeToString(JobEnvelope(text,HistorySyncHashes.bytes(bytes))))}finally{bytes.fill(0)}
        require(encoded.size<=MAX_ROUTE){"History sync configuration is too large"}
        return encoded
    }
    private fun publish(next:JobRoute,expected:String?) {
        val encoded=encodeRoute(next)
        val temp=File(route.parentFile,"sync-job-route-"+UUID.randomUUID()+".partial")
        try {
            FileOutputStream(temp).use{it.write(encoded);it.fd.sync()}
            check(stamp()==expected){"History sync configuration changed"}
            Files.move(temp.toPath(),route.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            syncDirectory(route.parentFile!!)
            check(raw()==next)
        }finally{encoded.fill(0);temp.delete()}
    }
    fun profiles():List<HistorySyncJobProfile> = locked{raw().profiles.toList()}
    fun active():HistorySyncJobProfile?=locked{val state=raw();state.profiles.singleOrNull{it.slot==state.active}}
    fun credentials(expected:HistorySyncJobProfile):HistorySyncJobLease=locked {
        check(raw().profiles.singleOrNull{it.slot==expected.slot}==expected){"History sync configuration changed"}
        available(expected)
    }
    /** Owner key may replace an unavailable Android wrapping key only when its retained proof agrees. */
    fun configure(remote:HistorySyncRemoteConfig,key:HistorySyncKey,password:String,expectedRevision:Long?,
        enabled:Boolean=true,background:Boolean=false,unmetered:Boolean=true,intervalMinutes:Long=60,select:Boolean=true,
        configurationScopes:Set<ConfigurationSyncScope>?=null):HistorySyncJobProfile=locked {
        configureLocked(remote,key,password,expectedRevision,enabled,background,unmetered,intervalMinutes,select,configurationScopes)
    }
    private fun configureLocked(remote:HistorySyncRemoteConfig,key:HistorySyncKey,password:String,expectedRevision:Long?,
        enabled:Boolean,background:Boolean,unmetered:Boolean,intervalMinutes:Long,select:Boolean,
        configurationScopes:Set<ConfigurationSyncScope>?):HistorySyncJobProfile {
        remote.validate();val current=raw();val expected=stamp();val slot=slot(remote)
        val previous=current.profiles.singleOrNull{it.slot==slot}
        check(previous?.revision==expectedRevision){"History sync profile changed"}
        require(previous!=null || current.profiles.size<100)
        val keyCheck=proof(key,remote)
        if(previous!=null && !matches(previous.keyProof,keyCheck))throw HistorySyncOwnerPasswordMismatch()
        // Never inherit unauthenticated metadata as secret consent during owner-key recovery.
        val scopes=configurationScopes?.toSet()?:previous?.takeIf{it.configurationScopes.isNotEmpty()}?.let {
            available(it).use{verified->verified.profile.configurationScopes.toSet()}
        }?:emptySet()
        val revision=Math.addExact(current.revision,1)
        val staged=HistorySyncJobProfile(slot,remote,previous?.writer?:UUID.randomUUID().toString(),
            UUID.randomUUID().toString(),"0".repeat(64),keyCheck,revision,enabled,background,unmetered,intervalMinutes,clientEpoch,scopes).also{it.validate()}
        // Reject an oversized form before creating any alias/wrapped generation, including first setup.
        encodeRoute(current.copy(revision=revision,active=if(select)slot else current.active,
            profiles=(current.profiles.filterNot{it.slot==slot}+staged).sortedBy{it.slot})).fill(0)
        val plain=encode(key,password,staged)
        val encrypted=try{cipher.create(staged.generation);cipher.encrypt(staged.generation,plain,aad(staged))}finally{plain.fill(0)}
        try {
            require(encrypted.size in 28..MAX_SECRET.toInt())
            val target=file(staged.generation);check(target.createNewFile())
            FileOutputStream(target).use{it.write(encrypted);it.fd.sync()};syncDirectory(root)
            val ready=staged.copy(ciphertextSha256=HistorySyncHashes.bytes(encrypted))
            open(ready).use{verified->check(matches(proof(verified.key,remote),keyCheck) && verified.transportPassword==password)}
            val next=current.copy(revision=revision,active=if(select)slot else current.active,
                profiles=(current.profiles.filterNot{it.slot==slot}+ready).sortedBy{it.slot})
            require(next.profiles.size<=100);publish(next,expected);return ready
        }finally{encrypted.fill(0)}
    }
    /** A same-policy ticket bump or a restrictive stop needs no decryption during a key outage.
     * Every other policy change gets a fresh authenticated generation, retaining its predecessor.
     */
    fun scheduling(expected:HistorySyncJobProfile,enabled:Boolean,background:Boolean,unmetered:Boolean,intervalMinutes:Long,
        configurationScopes:Set<ConfigurationSyncScope> = expected.configurationScopes):HistorySyncJobProfile=locked {
        val current=raw();val stamp=stamp();check(current.profiles.singleOrNull{it.slot==expected.slot}==expected)
        val next=expected.copy(revision=Math.addExact(current.revision,1),enabled=enabled,background=background,
            unmetered=unmetered,intervalMinutes=intervalMinutes).also{it.validate()}
        val restrictive=configurationScopes==expected.configurationScopes && (!enabled || expected.enabled) && (!background || expected.background) &&
            unmetered==expected.unmetered && intervalMinutes==expected.intervalMinutes
        if(restrictive) {
            publish(current.copy(revision=next.revision,profiles=current.profiles.map{if(it.slot==next.slot)next else it}),stamp);next
        }else available(expected).use{lease->configureLocked(expected.remote,lease.key,lease.transportPassword,expected.revision,
            enabled,background,unmetered,intervalMinutes,select=false,configurationScopes=configurationScopes)}
    }
    /** Explicit local scope selection; never authorize new fields through a metadata-only edit. */
    fun scopeSelection(expected:HistorySyncJobProfile,scopes:Set<ConfigurationSyncScope>):HistorySyncJobProfile=locked {
        check(raw().profiles.singleOrNull{it.slot==expected.slot}==expected){"History sync profile changed"}
        available(expected).use{lease->configureLocked(expected.remote,lease.key,lease.transportPassword,expected.revision,
            expected.enabled,expected.background,expected.unmetered,expected.intervalMinutes,select=false,configurationScopes=scopes)}
    }
    fun select(expected:HistorySyncJobProfile):HistorySyncJobProfile=locked {
        val current=raw();val stamp=stamp()
        check(current.profiles.singleOrNull{it.slot==expected.slot}==expected){"History sync profile changed"}
        val next=expected.copy(revision=Math.addExact(current.revision,1))
        publish(current.copy(revision=next.revision,active=next.slot,
            profiles=current.profiles.map{if(it.slot==next.slot)next else it}),stamp);next
    }
    companion object {
        private const val MAX_ROUTE=1024L*1024
        private const val MAX_SECRET=65536L
        private val locks=ConcurrentHashMap<String,ReentrantLock>()
        fun slot(remote:HistorySyncRemoteConfig):String {
            remote.validate()
            return HistorySyncHashes.bytes(ConfigurationDocuments.utf8(remote.target(false).toString()+"\n"+remote.username))
        }
    }
}
