package com.forgemind.app.data.recovery

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class StoragePhase { CHECKING, READY, BLOCKED, SWITCHED }
enum class StorageProblem { NONE, SELECTION, MISSING, CORRUPTION, OPEN_FAILED, RECOVERY_FAILED, CONFIGURATION, PROTECTED_STORAGE, HISTORY_SYNC, OWNER_RESTORE }
data class StorageState(val phase: StoragePhase = StoragePhase.CHECKING, val database: String = "",
    val problem: StorageProblem = StorageProblem.NONE) {
    val ownerHistoryRepairable get()=phase==StoragePhase.READY || phase==StoragePhase.BLOCKED && problem==StorageProblem.HISTORY_SYNC
}

/** An older successful open must not undo a corruption signal received while it was opening. */
class StorageRecoveryGate {
    private var generation = 0L
    private val mutable = MutableStateFlow(StorageState())
    val state = mutable.asStateFlow()
    @Synchronized fun checking(name: String): Long {
        generation++; mutable.value = StorageState(StoragePhase.CHECKING, name); return generation
    }
    @Synchronized fun ready(token: Long, name: String): Boolean {
        if (token != generation) return false
        mutable.value = StorageState(StoragePhase.READY, name); return true
    }
    @Synchronized fun block(name: String, reason: StorageProblem) {
        generation++; mutable.value = StorageState(StoragePhase.BLOCKED, name, reason)
    }
    /** Ancillary recovery must not replace a corruption or database-switch signal racing with it. */
    @Synchronized fun blockUnlessUnavailable(name:String,reason:StorageProblem):Boolean {
        if(mutable.value.phase in setOf(StoragePhase.BLOCKED,StoragePhase.SWITCHED))return false
        generation++;mutable.value=StorageState(StoragePhase.BLOCKED,name,reason);return true
    }
    @Synchronized fun switched(name: String) {
        generation++; mutable.value = StorageState(StoragePhase.SWITCHED, name)
    }
    fun requireReady() { check(state.value.phase == StoragePhase.READY) { "Chat storage is unavailable; open recovery in ForgeMind" } }
    companion object {
        fun corruption(failure: Throwable): Boolean {
            var current: Throwable? = failure
            repeat(16) {
                val value = current ?: return false
                if (value.javaClass.name == "android.database.sqlite.SQLiteDatabaseCorruptException") return true
                current = value.cause
            }
            return false
        }
    }
}
