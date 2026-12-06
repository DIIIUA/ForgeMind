package com.forgemind.app.ui

import com.forgemind.app.data.model.DefaultChatTitles
import com.forgemind.app.ui.components.MdSegment
import com.forgemind.app.ui.components.splitMarkdownSegments
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatPolishRegressionTest {

    @Test
    fun defaultChatTitles_recognizedAcrossAll13BundledLocales() {
        val localizedDefaults = listOf(
            "",
            "   ",
            "New chat",
            "new chat",
            "Новый чат",
            "Новий чат",
            "Neuer Chat",
            "Nuevo chat",
            "Nouveau chat",
            "Novo chat",
            "Yeni sohbet",
            "محادثة جديدة",
            "नई चैट",
            "新しいチャット",
            "새 채팅",
            "新对话"
        )
        for (title in localizedDefaults) {
            assertTrue("Expected default chat title to match: '$title'", DefaultChatTitles.isDefault(title))
        }
        assertTrue(DefaultChatTitles.isDefault("Custom Locale Chat", currentLocalizedDefault = "custom locale chat"))
        assertFalse(DefaultChatTitles.isDefault("Fix login redirect bug"))
        assertFalse(DefaultChatTitles.isDefault("Отладка SSH в Termux"))
    }

    @Test
    fun splitMarkdownSegments_preservesNestedTripleBackticksInsideFourBacktickFence() {
        val md = buildString {
            appendLine("Intro text")
            appendLine("````markdown")
            appendLine("```kotlin")
            appendLine("fun greet() = println(\"hi\")")
            appendLine("```")
            appendLine("````")
            append("Outro text")
        }

        val segments = splitMarkdownSegments(md)
        assertEquals(3, segments.size)
        assertEquals(MdSegment.TextBlock("Intro text"), segments[0])
        val code = segments[1] as MdSegment.CodeBlock
        assertEquals("markdown", code.lang)
        assertTrue("Nested opening fence must remain intact", code.code.contains("```kotlin"))
        assertTrue("Nested closing fence must remain intact", code.code.contains("```"))
        assertTrue(code.code.contains("fun greet()"))
        assertEquals(MdSegment.TextBlock("Outro text"), segments[2])
    }

    @Test
    fun splitMarkdownSegments_handlesStandardAndUnclosedFencesCleanly() {
        val md = "Before\n```python\nprint(1)\n```\nAfter\n```bash\necho hi"
        val segments = splitMarkdownSegments(md)
        assertEquals(4, segments.size)
        assertEquals(MdSegment.TextBlock("Before"), segments[0])
        assertEquals(MdSegment.CodeBlock("python", "print(1)"), segments[1])
        assertEquals(MdSegment.TextBlock("After"), segments[2])
        assertEquals(MdSegment.CodeBlock("bash", "echo hi"), segments[3])
    }

    @Test
    fun chatTerminalCommand_preservesNoLeadingIndentInvariant() {
        val valid = ChatTerminalCommand.extract("/term ls -la")
        assertEquals("ls -la", valid)

        // Intentional guard against indented pasted code triggering shell commands
        assertNull(ChatTerminalCommand.extract("    /term pwd"))
        assertNull(ChatTerminalCommand.extract("\t/term pwd"))
    }
}
