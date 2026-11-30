package com.forgemind.app

import com.forgemind.app.data.recovery.*
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy
import java.io.IOException

class StorageRecoveryPolicyTests {
    @Test fun corruptionWinsOverAnOlderSuccessfulStartup() {
        val gate=StorageRecoveryGate();val ticket=gate.checking("forgemind.db")
        gate.block("forgemind.db",StorageProblem.CORRUPTION)
        assertFalse(gate.ready(ticket,"forgemind.db"));assertEquals(StoragePhase.BLOCKED,gate.state.value.phase)
    }
    @Test fun switchingDatabaseCannotBeUndoneByAStaleHealthCheck() {
        val gate=StorageRecoveryGate();val ticket=gate.checking("forgemind.db");gate.switched("new database")
        assertFalse(gate.ready(ticket,"forgemind.db"));assertEquals(StoragePhase.SWITCHED,gate.state.value.phase)
    }
    @Test fun dispatchIsAvailableOnlyAfterTheCurrentCheckSucceeds() {
        val gate=StorageRecoveryGate();assertThrows(IllegalStateException::class.java){gate.requireReady()}
        val ticket=gate.checking("forgemind.db");assertTrue(gate.ready(ticket,"forgemind.db"));gate.requireReady()
        gate.block("forgemind.db",StorageProblem.MISSING);assertThrows(IllegalStateException::class.java){gate.requireReady()}
    }
    @Test fun errorTextAloneDoesNotDeclareCorruption() {
        assertFalse(StorageRecoveryGate.corruption(IOException("database corrupt")))
        assertFalse(StorageRecoveryGate.corruption(IllegalStateException("file is not a database")))
    }
    @Test fun delegateCorruptionHandlerIsNeverCalledEvenIfMarkerPersistenceFails() {
        var preserved=false;var destructive=false
        val delegate=object:SupportSQLiteOpenHelper.Callback(17) {
            override fun onCreate(db:SupportSQLiteDatabase)=Unit
            override fun onUpgrade(db:SupportSQLiteDatabase,oldVersion:Int,newVersion:Int)=Unit
            override fun onCorruption(db:SupportSQLiteDatabase){destructive=true;error("must never run")}
        }
        val database=Proxy.newProxyInstance(SupportSQLiteDatabase::class.java.classLoader,arrayOf(SupportSQLiteDatabase::class.java)) { _,method,_->
            error("No database method should be called by the preservation callback: ${method.name}")
        } as SupportSQLiteDatabase
        val callback=PreservingCorruptionCallback(delegate){preserved=true;throw IOException("synthetic full disk")}
        assertThrows(IOException::class.java){callback.onCorruption(database)}
        assertTrue(preserved);assertFalse(destructive)
    }
}
