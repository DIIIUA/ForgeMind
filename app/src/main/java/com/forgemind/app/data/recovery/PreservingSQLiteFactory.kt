package com.forgemind.app.data.recovery

import android.database.sqlite.SQLiteDatabaseCorruptException
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlin.coroutines.CoroutineContext

/** A deliberate recovery gate, distinct from corruption or an unexpected database failure. */
class PreservedDatabaseBlockedException : IllegalStateException("Database is preserved and blocked pending recovery")

/** Room launches invalidation notifications independently of the caller's recovery scope.
 * A denied notification must not crash the process or grant it access to the blocked database.
 * Ordinary awaited queries still return this exception to their caller; other uncaught failures
 * retain the normal thread exception handler.
 */
internal fun preservingRoomQueryContext(
    unhandled: (Thread, Throwable) -> Unit = { thread, failure -> thread.uncaughtExceptionHandler.uncaughtException(thread, failure) }
): CoroutineContext = Dispatchers.IO + CoroutineExceptionHandler { _, failure ->
    if (failure !is PreservedDatabaseBlockedException) unhandled(Thread.currentThread(), failure)
}

/** Never call the default corruption callback: its documented behavior deletes the database file. */
internal class PreservingCorruptionCallback(private val original: SupportSQLiteOpenHelper.Callback,
    private val onCorruption: () -> Unit) : SupportSQLiteOpenHelper.Callback(original.version) {
    override fun onConfigure(db: SupportSQLiteDatabase) = original.onConfigure(db)
    override fun onCreate(db: SupportSQLiteDatabase) = original.onCreate(db)
    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = original.onUpgrade(db, oldVersion, newVersion)
    override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = original.onDowngrade(db, oldVersion, newVersion)
    override fun onOpen(db: SupportSQLiteDatabase) = original.onOpen(db)
    override fun onCorruption(db: SupportSQLiteDatabase) {
        onCorruption()
        throw SQLiteDatabaseCorruptException("ForgeMind preserved the database for recovery")
    }
}

class PreservingSQLiteFactory(private val mayOpen: () -> Boolean, private val onCorruption: () -> Unit,
    private val delegate: SupportSQLiteOpenHelper.Factory = FrameworkSQLiteOpenHelperFactory()) : SupportSQLiteOpenHelper.Factory {
    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper {
        val callback = PreservingCorruptionCallback(configuration.callback, onCorruption)
        val helper = delegate.create(SupportSQLiteOpenHelper.Configuration.builder(configuration.context)
            .name(configuration.name).callback(callback).noBackupDirectory(configuration.useNoBackupDirectory)
            .allowDataLossOnRecovery(false).build())
        return object : SupportSQLiteOpenHelper by helper {
            private fun open(readOnly: Boolean): SupportSQLiteDatabase {
                if (!mayOpen()) throw PreservedDatabaseBlockedException()
                return try { if (readOnly) helper.readableDatabase else helper.writableDatabase }
                catch (failure: Exception) {
                    if (StorageRecoveryGate.corruption(failure)) onCorruption()
                    throw failure
                }
            }
            override val writableDatabase: SupportSQLiteDatabase get() = open(false)
            override val readableDatabase: SupportSQLiteDatabase get() = open(true)
        }
    }
}
