package com.forgemind.app.data.sync

import com.forgemind.app.data.archive.PortableSettings
import com.forgemind.app.data.credentials.ProtectedSecrets

/** Typed ordinary DataStore values only. No clear(), coercion or secret-store access. */
object ConfigurationSyncPreferences {
    fun entries(value:PortableSettings):Map<String,Any> {
        require(value.secrets.isEmpty() && value.proxySecrets==null)
        val result=linkedMapOf<String,Any>()
        for(map in listOf(value.strings,value.booleans,value.ints,value.longs,value.floats,value.doubles,value.stringSets))
            for((name,item) in map){require(name.isNotBlank() && name.length<=512 && name !in result);result[name]=item}
        require(result.size<=4096);require(value.floats.values.all{it.isFinite()} && value.doubles.values.all{it.isFinite()})
        return result
    }
    fun ordinary(value:PortableSettings)=value.copy(secrets=emptyMap(),proxySecrets=null)
    fun fromEntries(values:Map<String,Any>):PortableSettings {
        require(values.values.all{it is String || it is Boolean || it is Int || it is Long || it is Float || it is Double ||
            it is Set<*> && it.all{item->item is String}})
        fun <T> pick(test:(Any)->Boolean,convert:(Any)->T)=values.filterValues(test).mapValues{convert(it.value)}
        return PortableSettings(strings=pick({it is String}){it as String},booleans=pick({it is Boolean}){it as Boolean},
            ints=pick({it is Int}){it as Int},longs=pick({it is Long}){it as Long},floats=pick({it is Float}){it as Float},
            doubles=pick({it is Double}){it as Double},stringSets=pick({it is Set<*>}){v->(v as Set<*>).map{it as String}.toSet()}).also{entries(it)}
    }
    fun apply(current:PortableSettings,before:PortableSettings,after:PortableSettings):PortableSettings =
        fromEntries(ConfigurationSyncMapPatch.apply(entries(current),entries(before),entries(after)))
}

/** Each changed key must still have its exact authenticated before or after value. Unknown keys survive. */
object ConfigurationSyncMapPatch {
    fun <V:Any> changed(before:Map<String,V>,after:Map<String,V>)=(before.keys+after.keys).filter{before[it]!=after[it]}.toSet()
    fun <V:Any> apply(current:Map<String,V>,before:Map<String,V>,after:Map<String,V>):Map<String,V> {
        val changed=changed(before,after);val result=current.toMutableMap()
        for(name in changed) {
            check(current[name]==before[name] || current[name]==after[name]){"A synchronized value changed outside the operation"}
            after[name]?.let{result[name]=it}?:result.remove(name)
        }
        return result.toMap()
    }
}

/** Same production ProtectedSecrets editor as normal writes: prior active values enter retained history. */
object ConfigurationSyncSecretPatch {
    fun apply(store:ProtectedSecrets,before:Map<String,String>,after:Map<String,String>) {
        require((before.keys+after.keys).all(ConfigurationSyncPolicy::secretName))
        val names=before.keys+after.keys;val current=names.mapNotNull{name->store.getString(name,null)?.let{name to it}}.toMap()
        val desired=ConfigurationSyncMapPatch.apply(current,before,after);val editor=store.edit()
        for(name in ConfigurationSyncMapPatch.changed(current,desired)) {
            if(name in desired)editor.putString(name,desired.getValue(name)) else editor.remove(name)
        }
        if(current!=desired)check(editor.commit())
        val actual=names.mapNotNull{name->store.getString(name,null)?.let{name to it}}.toMap()
        check(actual==desired){"Protected synchronization readback differs"}
    }
}
