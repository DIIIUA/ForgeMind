package com.forgemind.app.data.archive

import java.io.Closeable
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** The app's live imports are hidden from the retained-data browser until their owned streams close. */
object ArchiveImportActivity {
    private val active=ConcurrentHashMap<String,Any>()
    fun begin(file:File):Closeable {
        val path=file.canonicalPath;val lease=Any();check(active.putIfAbsent(path,lease)==null)
        return Closeable{active.remove(path,lease)}
    }
    fun isActive(file:File)=active.containsKey(file.canonicalPath)
}
