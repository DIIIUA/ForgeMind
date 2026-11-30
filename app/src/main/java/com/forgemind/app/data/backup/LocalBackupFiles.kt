package com.forgemind.app.data.backup

import java.io.File

data class LocalBackupCopy(val name: String, val modifiedAt: Long, val bytes: Long)

/** Only this installation's complete regular files belong to the rolling local history. */
class LocalBackupFiles(private val root: File, private val installationId: String) {
    init { require(installationId.matches(Regex("[A-Za-z0-9_-]+"))) }
    private val prefix = "forgemind-$installationId-"

    fun list(): List<LocalBackupCopy> = root.listFiles().orEmpty().filter { file ->
        file.name.startsWith(prefix) && file.name.matches(Regex("forgemind-[A-Za-z0-9_-]+\\.zip")) && file.isFile &&
            file.canonicalFile.parentFile == root.canonicalFile
    }.map { LocalBackupCopy(it.name, it.lastModified(), it.length()) }
        .sortedWith(compareByDescending<LocalBackupCopy> { it.modifiedAt }.thenByDescending { it.name })

    fun resolve(name: String): File {
        require(name.startsWith(prefix) && name.matches(Regex("forgemind-[A-Za-z0-9_-]+\\.zip"))) { "Некорректное имя локальной копии" }
        return File(root, name).also { check(it.canonicalFile.parentFile == root.canonicalFile) { "Копия за пределами папки бэкапов" } }
    }

    fun prune(keep: Int, newest: String) {
        require(keep >= 1)
        val copies = list()
        require(copies.any { it.name == newest })
        // Preserve the just-created archive even if the clock moved backwards or mtimes tie.
        val retained = copies.filter { it.name != newest }.take(keep - 1).mapTo(mutableSetOf()) { it.name }.apply { add(newest) }
        copies.filter { it.name !in retained }.forEach { resolve(it.name).delete() }
    }
}
