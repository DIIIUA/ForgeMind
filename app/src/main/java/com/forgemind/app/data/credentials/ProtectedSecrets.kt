package com.forgemind.app.data.credentials

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

interface ProtectedSecretBackend {
    fun snapshot():Map<String,String>
    /** Atomic replacement; a failure must retain the previous durable value. */
    fun replace(values:Map<String,String>)
}
interface LegacySecretSource {
    fun snapshot():Map<String,String>
    /** Only clear a snapshot already verified in protected storage. Never accepts new plaintext values. */
    fun clearIfUnchanged(expected:Map<String,String>):Boolean
}
@Serializable enum class SecretVersionOrigin { LEGACY, PREVIOUS, IMPORTED }
@Serializable private data class SecretVersion(val id:String,val key:String,val value:String,val origin:SecretVersionOrigin,val capturedAt:Long=0) {
    override fun toString()="SecretVersion(id=$id, value=redacted)"
}
@Serializable private data class SecretHistory(val version:Int=1,val revision:Long=0,val scanned:Boolean=false,
    val entries:List<SecretVersion> = emptyList())
data class SecretVersionInfo(val id:String,val key:String,val origin:SecretVersionOrigin,val active:Boolean,val capturedAt:Long)
data class SecretRecoveryInfo(val available:Boolean,val revision:Long=0,val legacyPending:Int=0,
    val versions:List<SecretVersionInfo> = emptyList())
class SecretStorageUnavailable:IllegalStateException("Protected secret storage unavailable; saved data was kept")

/** No plaintext downgrade. Recovery observes names/origins only; secret snapshots are owner-only. */
class ProtectedSecrets(private val backend:ProtectedSecretBackend,private val legacy:LegacySecretSource,
    private val lock:Any=Any()) {
    private val json=Json{encodeDefaults=true;ignoreUnknownKeys=false}
    private data class Loaded(val active:Map<String,String>,val history:SecretHistory,val legacyPending:Int)
    private fun history(values:Map<String,String>):SecretHistory=values[HISTORY]?.let {
        require(it.length<=MAX_HISTORY_CHARS)
        json.decodeFromString<SecretHistory>(it).also {state->
            require(state.version==1 && state.revision>=0 && state.entries.map{it.id}.distinct().size==state.entries.size)
            require(state.entries.all{entry->validKey(entry.key) && validUnicode(entry.value) && UUID.fromString(entry.id).toString()==entry.id})
        }
    }?:SecretHistory()
    private fun packed(active:Map<String,String>,history:SecretHistory):Map<String,String> {
        require(active.keys.all(::validKey));val encoded=json.encodeToString(history);require(encoded.length<=MAX_HISTORY_CHARS)
        return active+mapOf(HISTORY to encoded)
    }
    private fun persist(before:Map<String,String>,after:Map<String,String>) {
        try {backend.replace(after);check(backend.snapshot()==after)}
        catch(error:Exception) {runCatching{backend.replace(before)};throw SecretStorageUnavailable()}
    }
    private fun add(entries:MutableList<SecretVersion>,key:String,value:String,origin:SecretVersionOrigin) {
        if(entries.none{it.key==key && it.value==value && it.origin==origin})entries+=SecretVersion(UUID.randomUUID().toString(),key,value,origin,System.currentTimeMillis())
    }
    private fun load():Loaded {
        val before=backend.snapshot();val old=history(before);val active=(before-HISTORY).toMutableMap()
        require(active.keys.all(::validKey));val source=legacy.snapshot();require(source.keys.all(::validKey) && source.values.all(::validUnicode))
        val versions=old.entries.toMutableList()
        source.forEach{(key,value)->
            if(!old.scanned && key !in active)active[key]=value
            if(active[key]!=null && active[key]!=value)add(versions,key,active.getValue(key),SecretVersionOrigin.PREVIOUS)
            add(versions,key,value,SecretVersionOrigin.LEGACY)
        }
        val changed=!old.scanned || versions!=old.entries
        val next=if(changed)old.copy(revision=Math.addExact(old.revision,1),scanned=true,entries=versions) else old
        val after=packed(active,next)
        if(after!=before)persist(before,after)
        // A failed clear may have changed only the in-memory SharedPreferences view. Protected copies are already durable.
        val cleared=source.isEmpty() || runCatching{check(backend.snapshot()==after);legacy.clearIfUnchanged(source)}.getOrDefault(false)
        return Loaded(active.toMap(),next,if(cleared)0 else source.size)
    }
    private fun <T> guarded(action:()->T):T=try{action()}catch(error:Exception){
        if(error is kotlinx.coroutines.CancellationException)throw error
        throw SecretStorageUnavailable()
    }
    fun getString(key:String,default:String?=null):String?=synchronized(lock){guarded{require(validKey(key));load().active[key]?:default}}
    /** Includes opaque encrypted-history metadata so existing password-protected settings v4 keeps old values. */
    val all:Map<String,String> get()=synchronized(lock){guarded{load().let{packed(it.active,it.history)}}}
    fun inspect():SecretRecoveryInfo=synchronized(lock) {
        try {val loaded=load();SecretRecoveryInfo(true,loaded.history.revision,loaded.legacyPending,
            loaded.history.entries.map{SecretVersionInfo(it.id,it.key,it.origin,loaded.active[it.key]==it.value,it.capturedAt)})}
        catch(_:Exception){SecretRecoveryInfo(false,legacyPending=runCatching{legacy.snapshot().size}.getOrDefault(-1))}
    }
    fun edit()=Editor()
    inner class Editor internal constructor() {
        private val changes=linkedMapOf<String,String?>();private var clear=false
        fun putString(key:String,value:String?)=apply{changes[key]=value}
        fun remove(key:String)=apply{changes[key]=null}
        fun clear()=apply{clear=true}
        fun commit():Boolean=synchronized(lock){guarded{change(clear,changes);true}}
        fun apply(){commit()}
    }
    private fun change(clear:Boolean,changes:Map<String,String?>,imported:Boolean=false) {
        require(changes.keys.all{it==HISTORY || validKey(it)} && changes.values.filterNotNull().all(::validUnicode))
        val incoming=changes[HISTORY]?.let{history(mapOf(HISTORY to it))}
        val loaded=load();val active=if(clear)linkedMapOf() else loaded.active.toMutableMap()
        changes.filterKeys{it!=HISTORY}.forEach{(key,value)->if(value==null)active.remove(key) else active[key]=value}
        val versions=loaded.history.entries.toMutableList()
        incoming?.entries?.forEach{entry->
            require(versions.none{it.id==entry.id && it!=entry})
            if(versions.none{it.key==entry.key && it.value==entry.value && it.origin==entry.origin})versions+=entry
        }
        loaded.active.forEach{(key,value)->if(active[key]!=value)add(versions,key,value,SecretVersionOrigin.PREVIOUS)}
        if(imported)changes.filterKeys{it!=HISTORY}.forEach{(key,value)->if(value!=null)add(versions,key,value,SecretVersionOrigin.IMPORTED)}
        val next=loaded.history.copy(revision=Math.addExact(loaded.history.revision,1),entries=versions)
        persist(packed(loaded.active,loaded.history),packed(active,next))
    }
    fun select(id:String,expectedRevision:Long)=synchronized(lock){guarded {
        val loaded=load();check(loaded.history.revision==expectedRevision)
        val entry=loaded.history.entries.singleOrNull{it.id==id}?:error("Secret version changed")
        val versions=loaded.history.entries.toMutableList()
        loaded.active[entry.key]?.takeIf{it!=entry.value}?.let{add(versions,entry.key,it,SecretVersionOrigin.PREVIOUS)}
        val next=loaded.history.copy(revision=Math.addExact(loaded.history.revision,1),entries=versions)
        persist(packed(loaded.active,loaded.history),packed(loaded.active+mapOf(entry.key to entry.value),next))
    }}
    /** Owner export can rescue legacy keys during a keystore outage; never used by model/tool reads. */
    internal fun ownerExport(legacyOnly:Boolean):Map<String,String> = synchronized(lock){guarded {
        if(legacyOnly)legacy.snapshot().also{require(it.keys.all(::validKey))}.toMap() else all
    }}
    internal fun ownerImport(values:Map<String,String>)=synchronized(lock){guarded {
        validateExport(values)
        change(false,values,imported=true)
    }}
    /** Build the exact merged recovery outcome without mutating this store. */
    internal fun plannedReplacement(incoming:Map<String,String>,fallbacks:Map<String,String> = emptyMap()):Map<String,String> = synchronized(lock) {
        validateExport(incoming);require(fallbacks.keys.all(::validKey))
        var data=all
        val temporary=ProtectedSecrets(object:ProtectedSecretBackend {
            override fun snapshot()=data
            override fun replace(values:Map<String,String>){data=values.toMap()}
        },object:LegacySecretSource {
            override fun snapshot()=emptyMap<String,String>()
            override fun clearIfUnchanged(expected:Map<String,String>)=true
        })
        temporary.change(true,(fallbacks+incoming),imported=true)
        val state=temporary.load();val entries=state.history.entries.toMutableList()
        fallbacks.forEach{(key,value)->temporary.add(entries,key,value,SecretVersionOrigin.IMPORTED)}
        temporary.packed(state.active,state.history.copy(entries=entries))
    }
    /** Revisions/UUIDs can differ after a retried commit; no retained value may disappear. */
    internal fun recoveryMatches(required:Map<String,String>,actual:Map<String,String>):Boolean = try {
        validateExport(required);validateExport(actual)
        val wanted=history(required).entries;val present=history(actual).entries
        (required-HISTORY)==(actual-HISTORY) && wanted.all{entry->present.any{it.key==entry.key && it.value==entry.value && it.origin==entry.origin}}
    }catch(_:Exception){false}
    fun validateExport(values:Map<String,String>) {
        try{require(values.keys.all{it==HISTORY || validKey(it)} && values.values.all(::validUnicode));history(values)}
        catch(_:Exception){throw IllegalArgumentException("Invalid protected secret metadata")}
    }
    companion object {
        const val HISTORY="__forgemind_secret_recovery_v1"
        private const val MAX_HISTORY_CHARS=16*1024*1024
        private fun validKey(key:String)=key.isNotBlank() && key.length<=512 && key!=HISTORY && validUnicode(key)
        private fun validUnicode(text:String):Boolean {
            var i=0
            while(i<text.length){val c=text[i++]
                if(c.isHighSurrogate()){if(i==text.length || !text[i++].isLowSurrogate())return false}
                else if(c.isLowSurrogate())return false
            };return true
        }
    }
}
