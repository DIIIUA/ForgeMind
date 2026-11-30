package com.forgemind.app.data.sync

import java.io.File
import java.nio.file.Files

data class ConfigurationSyncLocation(val paths:HistorySyncStoragePaths,val client:HistorySyncClient) {
    val ciphertext get()=File(File(File(paths.clients,client.slot),client.binding),"configuration")
    val metadata get()=File(File(File(paths.metadata,"configuration"),client.slot),client.binding)
}

/** Join both sides of the backup boundary, using the existing regular client witness as authority.
 * Missing noBackup data, missing metadata or orphan journals cannot disappear from discovery.
 * No key, canonical database or service is opened here; partial files never authorize replay.
 */
object ConfigurationSyncLocations {
    fun forClient(paths:HistorySyncStoragePaths,client:HistorySyncClient):ConfigurationSyncLocation {
        client.validate();return ConfigurationSyncLocation(paths,client)
    }
    private fun directories(root:File):List<File> {
        check(!Files.isSymbolicLink(root.toPath()))
        if(!root.exists())return emptyList()
        check(root.isDirectory);val files=checkNotNull(root.listFiles());require(files.size<=100000)
        files.forEach{check(!Files.isSymbolicLink(it.toPath()))}
        return files.filter{it.isDirectory}.also{list->list.forEach{require(HistorySyncMerge.hash(it.name))}}
    }
    private fun artifacts(root:File,metadata:Boolean):Boolean {
        check(!Files.isSymbolicLink(root.toPath()))
        if(!root.exists())return false
        check(root.isDirectory);val files=checkNotNull(root.listFiles());require(files.size<=100000)
        files.forEach {
            check(it.isFile && !Files.isSymbolicLink(it.toPath()))
            val partial=it.name.startsWith(".") && it.name.endsWith(".partial")
            require(partial || if(metadata)it.extension=="head" || it.name=="transaction.json"
                else it.extension=="cfgintent" || it.name=="transaction.lock") {"Unknown retained configuration artifact"}
        }
        return files.any{if(metadata)it.extension=="head" || it.name=="transaction.json" else it.extension=="cfgintent"}
    }
    fun list(paths:HistorySyncStoragePaths,syncDirectory:(File)->Unit):List<ConfigurationSyncLocation> {
        check(!Files.isSymbolicLink(paths.metadata.toPath()) && !Files.isSymbolicLink(paths.privateRoot.toPath()))
        val pairs=linkedSetOf<Pair<String,String>>()
        for(slot in directories(File(paths.metadata,"configuration")))for(binding in directories(slot))
            if(artifacts(binding,true))pairs+=slot.name to binding.name
        for(slot in directories(paths.clients))for(binding in directories(slot))
            if(artifacts(File(binding,"configuration"),false))pairs+=slot.name to binding.name
        if(pairs.isEmpty())return emptyList()
        val known=HistorySyncClients(paths.clients,paths.clientRoute,syncDirectory).identities().associateBy{it.slot to it.binding}
        return pairs.sortedWith(compareBy({it.first},{it.second})).map{pair->
            val client=checkNotNull(known[pair]){"Retained configuration has no client witness"}
            forClient(paths,client)
        }
    }
}
