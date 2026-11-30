package com.forgemind.app.data.sync

import java.io.Closeable
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

class HistorySyncVerifiedRemote(val head:HistorySyncObservedHead?,val snapshot:HistorySyncSnapshot):Closeable {
    override fun close()=snapshot.close()
}
/** GET-only authentication, complete snapshot/blob readback and stable-head check BEFORE any local
 * credential generation or selection publication. A reachable empty server is reported as empty,
 * never substituted for a failed/decryption-error response.
 */
object HistorySyncRemoteVerification {
    suspend fun read(protocol:HistorySyncProtocol,workspace:String,scratch:File,configurationSupported:Boolean=false):HistorySyncVerifiedRemote {
        val coroutine=currentCoroutineContext();val head=protocol.current()
        val snapshot=if(head==null)HistorySyncSnapshot.capture(workspace,scratch){} else {
            val plain=protocol.downloadSnapshot(head.pointer.current)
            try{if(configurationSupported)HistorySyncSnapshot.readWithConfiguration(plain,scratch,workspace,ConfigurationSyncScope.entries.toSet()){coroutine.ensureActive()}
                else HistorySyncSnapshot.read(plain,scratch,workspace){coroutine.ensureActive()}}finally{plain.delete()}
        }
        try {
            HistorySyncNativeGraph.validate(snapshot,scratch)
            if(protocol.current()!=head)throw HistorySyncHeadChanged()
            return HistorySyncVerifiedRemote(head,snapshot)
        }catch(error:Throwable){snapshot.close();throw error}
    }
    suspend fun requireSame(protocol:HistorySyncProtocol,head:HistorySyncObservedHead?) {
        if(protocol.current()!=head)throw HistorySyncHeadChanged()
    }
}
