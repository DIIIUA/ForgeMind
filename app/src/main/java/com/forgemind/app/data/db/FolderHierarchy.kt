package com.forgemind.app.data.db

import androidx.room.withTransaction
import kotlinx.coroutines.flow.map

/** Folder nesting does not change the scope of chat/folder memory. */
object FolderHierarchy {
    const val MAX_DEPTH = 3
    fun validColor(color: String): Boolean = color.isEmpty() || color.matches(Regex("#[0-9a-fA-F]{6}"))

    fun validate(folders: List<ChatFolderEntity>) {
        val byId = folders.associateBy { it.id }
        require(byId.size == folders.size && byId.keys.none { it.isBlank() }) { "Повторные или пустые ID папок" }
        for (folder in folders) {
            require(validColor(folder.colorHex)) { "Цвет папки: #RRGGBB или цвет по умолчанию" }
            val visited = mutableSetOf<String>()
            var current: ChatFolderEntity? = folder
            while (current != null) {
                require(visited.add(current.id)) { "Папка не может содержать себя или своего родителя" }
                require(visited.size <= MAX_DEPTH) { "Допускается не более трёх уровней папок" }
                current = current.parentId?.let { requireNotNull(byId[it]) { "Родительская папка не найдена" } }
            }
        }
    }

    fun descendants(id: String, folders: List<ChatFolderEntity>): Set<String> {
        val children = folders.groupBy { it.parentId }
        val result = mutableSetOf<String>()
        val pending = ArrayDeque<String>(); pending.add(id)
        while (pending.isNotEmpty()) {
            val next = pending.removeLast()
            if (result.add(next)) children[next].orEmpty().forEach { pending.add(it.id) }
        }
        return result
    }

    fun path(id: String, folders: List<ChatFolderEntity>): String {
        val byId = folders.associateBy { it.id }
        val parts = mutableListOf<String>(); val seen = mutableSetOf<String>()
        var current = byId[id]
        while (current != null && seen.add(current.id)) { parts += current.name; current = current.parentId?.let(byId::get) }
        return parts.asReversed().joinToString(" / ")
    }

    fun ordered(folders: List<ChatFolderEntity>): List<ChatFolderEntity> {
        val sorted = folders.sortedWith(compareBy<ChatFolderEntity> { it.name }.thenBy { it.id })
        val children = sorted.groupBy { it.parentId }
        val result = mutableListOf<ChatFolderEntity>(); val visited = mutableSetOf<String>()
        // Show every row even in an externally damaged tree; never recurse forever or hide orphans.
        for (seed in children[null].orEmpty() + sorted) {
            val pending = ArrayDeque<ChatFolderEntity>(); pending.add(seed)
            while (pending.isNotEmpty()) {
                val folder = pending.removeLast()
                if (visited.add(folder.id)) { result += folder; children[folder.id].orEmpty().asReversed().forEach(pending::addLast) }
            }
        }
        return result
    }

    fun availableParents(editing: ChatFolderEntity?, folders: List<ChatFolderEntity>): List<ChatFolderEntity> {
        val ownIds = editing?.let { descendants(it.id, folders) }.orEmpty()
        val byId = folders.associateBy { it.id }
        fun depth(id: String): Int { val seen = mutableSetOf<String>(); var node = byId[id]
            while (node != null && seen.add(node.id)) node = node.parentId?.let(byId::get)
            return seen.size
        }
        val height = if(editing == null) 1 else ownIds.maxOf { depth(it) - depth(editing.id) + 1 }
        return ordered(folders).filter { it.id !in ownIds && depth(it.id) + height <= MAX_DEPTH }
    }
}

/** All writers, including chat tools and archive import, use the same transactional rules. */
internal class HierarchicalFolderDao(private val db: ForgeMindDatabase, private val raw: ChatFolderDao) : ChatFolderDao by raw {
    override suspend fun getAll() = FolderHierarchy.ordered(raw.getAll())
    override fun observeAll() = raw.observeAll().map(FolderHierarchy::ordered)
    private suspend fun validate(folder: ChatFolderEntity) = FolderHierarchy.validate(raw.getAll().filterNot { it.id == folder.id } + folder)
    override suspend fun insertFolder(folder: ChatFolderEntity): Long = db.withTransaction {
        if (raw.getById(folder.id) == null) validate(folder)
        raw.insertFolder(folder)
    }
    override suspend fun updateFolder(folder: ChatFolderEntity) = db.withTransaction {
        if (raw.getById(folder.id) != null) validate(folder)
        raw.updateFolder(folder)
    }
    override suspend fun upsert(folder: ChatFolderEntity) = db.withTransaction { validate(folder); raw.upsert(folder) }
    override suspend fun importFolders(folders: List<ChatFolderEntity>) = db.withTransaction {
        require(folders.map { it.id }.distinct().size == folders.size) { "Повторные ID папок" }
        val existing = raw.getAll().associateBy { it.id }
        FolderHierarchy.validate((existing + folders.associateBy { it.id }).values.toList())
        // Detach replaced nodes first so valid final moves cannot form temporary cycles/deep trees.
        for (folder in folders) existing[folder.id]?.let { raw.updateFolder(it.copy(parentId = null)) }
        for (folder in FolderHierarchy.ordered(folders)) raw.upsert(folder)
    }
    override suspend fun deleteById(id: String) = db.withTransaction {
        val folder = raw.getById(id) ?: return@withTransaction
        for (child in raw.getAll().filter { it.parentId == id }) raw.updateFolder(child.copy(parentId = folder.parentId))
        db.sessionDao().clearFolder(id)
        raw.deleteById(id)
    }
}
