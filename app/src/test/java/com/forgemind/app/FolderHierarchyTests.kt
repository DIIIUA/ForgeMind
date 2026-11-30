package com.forgemind.app

import com.forgemind.app.data.db.ChatFolderEntity
import com.forgemind.app.data.db.FolderHierarchy
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class FolderHierarchyTests {
    private fun folder(id: String, parent: String? = null, color: String = "") = ChatFolderEntity(id, id, 0, parent, color)
    private val tree get() = listOf(folder("root"), folder("child", "root"), folder("leaf", "child"), folder("other"))

    @Test fun validThreeLevelTreeAndColorsAreAccepted() {
        FolderHierarchy.validate(tree.map { it.copy(colorHex = "#aAbB00") })
        assertEquals("root / child / leaf", FolderHierarchy.path("leaf", tree))
        assertEquals(setOf("root", "child", "leaf"), FolderHierarchy.descendants("root", tree))
    }

    @Test fun fourthLevelIsRejected() {
        assertThrows(IllegalArgumentException::class.java) { FolderHierarchy.validate(tree + folder("too-deep", "leaf")) }
    }

    @Test fun cyclesAndSelfParentAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { FolderHierarchy.validate(listOf(folder("a", "a"))) }
        assertThrows(IllegalArgumentException::class.java) { FolderHierarchy.validate(listOf(folder("a", "b"), folder("b", "a"))) }
        assertThrows(IllegalArgumentException::class.java) { FolderHierarchy.validate(tree.map { if(it.id == "root") it.copy(parentId = "leaf") else it }) }
    }

    @Test fun missingParentsDuplicateIdsAndInvalidColorsAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { FolderHierarchy.validate(listOf(folder("a", "missing"))) }
        assertThrows(IllegalArgumentException::class.java) { FolderHierarchy.validate(listOf(folder("a"), folder("a"))) }
        for(color in listOf("red", "#abc", "#12345678", "#gg0000")) {
            assertThrows(IllegalArgumentException::class.java) { FolderHierarchy.validate(listOf(folder("a", color = color))) }
        }
    }

    @Test fun movingAFolderChecksItsEntireSubtree() {
        assertThrows(IllegalArgumentException::class.java) { FolderHierarchy.validate(tree.map { if(it.id == "root") it.copy(parentId = "other") else it }) }
        FolderHierarchy.validate(tree.map { if(it.id == "child") it.copy(parentId = "other") else it })
    }

    @Test fun parentChoicesExcludeDescendantsAndInsufficientDepth() {
        assertTrue(FolderHierarchy.availableParents(tree.first { it.id == "root" }, tree).isEmpty())
        assertEquals(setOf("root", "other"), FolderHierarchy.availableParents(tree.first { it.id == "child" }, tree).map { it.id }.toSet())
        assertFalse(FolderHierarchy.availableParents(null, tree).any { it.id == "leaf" })
    }

    @Test fun displayOrderIsTopologicalAndDisambiguatesSameNames() {
        val input = listOf(folder("a"), folder("b"), folder("one", "a").copy(name = "same"), folder("two", "b").copy(name = "same"))
        val ordered = FolderHierarchy.ordered(input.reversed())
        assertTrue(ordered.indexOfFirst { it.id == "a" } < ordered.indexOfFirst { it.id == "one" })
        assertNotEquals(FolderHierarchy.path("one", input), FolderHierarchy.path("two", input))
    }

    @Test fun damagedTreesRemainVisibleWithoutInfiniteRecursion() {
        val broken = listOf(folder("orphan", "absent"), folder("a", "b"), folder("b", "a"))
        assertEquals(broken.map { it.id }.toSet(), FolderHierarchy.ordered(broken).map { it.id }.toSet())
        assertTrue(FolderHierarchy.path("a", broken).isNotBlank())
        val deep = (0..3000).map { folder("$it", if(it == 0) null else "${it-1}") }
        assertEquals(deep.size, FolderHierarchy.ordered(deep.reversed()).size)
    }

    @Test fun legacyFolderJsonDefaultsToRootAndThemeColor() {
        val old = Json.decodeFromString<ChatFolderEntity>("""{"id":"old","name":"Old","createdAt":0}""")
        assertNull(old.parentId); assertEquals("", old.colorHex)
    }
}
