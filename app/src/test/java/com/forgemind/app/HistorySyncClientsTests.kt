package com.forgemind.app

import com.forgemind.app.data.sync.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors

class HistorySyncClientsTests {
    @get:Rule val temp=TemporaryFolder()
    private fun client(binding:String="b".repeat(64))=HistorySyncClient("a".repeat(64),UUID.randomUUID().toString(),binding)
    @Test fun newClientIsRegisteredWithBothDurableNativeParticipants() {
        val root=File(temp.newFolder(),"clients");val route=File(temp.newFolder(),"route.json");val clients=HistorySyncClients(root,route,{})
        assertTrue(clients.all().isEmpty());val client=client();val directory=clients.register(client)
        assertTrue(File(directory,"cursor").isDirectory);assertTrue(File(directory,"schedules").isDirectory)
        assertEquals(listOf(client),HistorySyncClients(root,route,{}).all())
        assertEquals(directory,clients.register(client))
    }
    @Test fun missingNoBackupClientWithARegularBackupWitnessCannotBecomeFreshState() {
        val root=temp.newFolder();val route=File(temp.newFolder(),"route.json");val clients=HistorySyncClients(root,route,{})
        val client=client();val directory=clients.register(client)
        check(File(directory,"cursor").delete());check(File(directory,"schedules").delete());check(directory.delete())
        try{HistorySyncClients(root,route,{}).all();fail()}catch(_:IllegalStateException){}
        try{clients.register(client);fail()}catch(_:IllegalStateException){}
        assertTrue(route.isFile)
    }
    @Test fun missingScheduleSubdirectoryIsNotSilentlyRecreated() {
        val clients=HistorySyncClients(temp.newFolder(),File(temp.newFolder(),"route.json"),{});val client=client()
        val directory=clients.register(client);check(File(directory,"schedules").delete())
        try{clients.all();fail()}catch(_:IllegalStateException){}
        try{clients.register(client);fail()}catch(_:IllegalStateException){}
        assertFalse(File(directory,"schedules").exists())
    }
    @Test fun missingWitnessWithRetainedNativeDataNeedsReview() {
        val root=temp.newFolder();val route=File(temp.newFolder(),"route.json");val clients=HistorySyncClients(root,route,{})
        val directory=clients.register(client());File(directory,"schedules/retained.intent").writeText("synthetic encrypted stand-in")
        check(route.delete())
        try{clients.all();fail()}catch(_:IllegalStateException){}
        assertTrue(File(directory,"schedules/retained.intent").isFile)
    }
    @Test fun differentDatabaseSelectionsKeepTheirOldClientsAndDoNotShareCursors() {
        val clients=HistorySyncClients(temp.newFolder(),File(temp.newFolder(),"route.json"),{});val first=client();val second=first.copy(binding="c".repeat(64))
        val a=clients.register(first);File(a,"cursor/retained.cursor").writeText("synthetic encrypted stand-in")
        val b=clients.register(second);assertNotEquals(a,b);assertEquals(setOf(first,second),clients.all().toSet())
        assertEquals("synthetic encrypted stand-in",File(a,"cursor/retained.cursor").readText())
    }
    @Test fun existingSlotAndBindingCannotBeReassignedToAnotherWorkspace() {
        val clients=HistorySyncClients(temp.newFolder(),File(temp.newFolder(),"route.json"),{});val first=client();clients.register(first)
        try{clients.register(first.copy(workspace=UUID.randomUUID().toString()));fail()}catch(_:IllegalStateException){}
        assertEquals(listOf(first),clients.all())
    }
    @Test fun uncertainWitnessBarrierRetainsThePublishedClientForStartup() {
        val root=temp.newFolder();val route=File(temp.newFolder(),"route.json");var reject=true
        val clients=HistorySyncClients(root,route,{if(it==route.parentFile && reject && route.exists())throw IOException("Synthetic uncertain witness")})
        val client=client();try{clients.register(client);fail()}catch(_:IOException){}
        reject=false;assertEquals(listOf(client),HistorySyncClients(root,route,{}).all())
    }
    @Test fun independentInstancesSerializeRegistrationWithoutLosingEitherClient() {
        val root=temp.newFolder();val route=File(temp.newFolder(),"route.json");val first=client();val second=first.copy(binding="d".repeat(64))
        val pool=Executors.newFixedThreadPool(2)
        try {
            val a=pool.submit<File>{HistorySyncClients(root,route,{}).register(first)}
            val b=pool.submit<File>{HistorySyncClients(root,route,{}).register(second)}
            a.get();b.get();assertEquals(setOf(first,second),HistorySyncClients(root,route,{}).all().toSet())
        }finally{pool.shutdownNow()}
    }
    @Test fun syncFailureCannotDowngradeCorruptionOrReviveAnOlderReadyTicket() {
        val gate=com.forgemind.app.data.recovery.StorageRecoveryGate()
        val ticket=gate.checking("db")
        assertTrue(gate.blockUnlessUnavailable("db",com.forgemind.app.data.recovery.StorageProblem.HISTORY_SYNC))
        assertFalse(gate.ready(ticket,"db"))
        gate.block("db",com.forgemind.app.data.recovery.StorageProblem.CORRUPTION)
        assertFalse(gate.blockUnlessUnavailable("db",com.forgemind.app.data.recovery.StorageProblem.HISTORY_SYNC))
        assertEquals(com.forgemind.app.data.recovery.StorageProblem.CORRUPTION,gate.state.value.problem)
        gate.switched("other")
        assertFalse(gate.blockUnlessUnavailable("db",com.forgemind.app.data.recovery.StorageProblem.HISTORY_SYNC))
        assertEquals(com.forgemind.app.data.recovery.StoragePhase.SWITCHED,gate.state.value.phase)
    }
}
