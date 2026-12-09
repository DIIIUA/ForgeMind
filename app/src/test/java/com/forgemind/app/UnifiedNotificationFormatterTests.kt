package com.forgemind.app

import com.forgemind.app.notifications.UnifiedNotificationActionKind
import com.forgemind.app.notifications.UnifiedNotificationFormatter
import com.forgemind.app.notifications.UnifiedNotificationLabels
import com.forgemind.app.notifications.UnifiedNotificationState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnifiedNotificationFormatterTests {

    private val ruLabels = UnifiedNotificationLabels(
        appTitle = "ForgeMind",
        agentWorkingFallback = "Агент работает...",
        agentLineFmt = "Агент: %1\$s",
        edgeShortFmt = "Граней: %1\$d",
        edgeLineFmt = "Краевой интерфейс: активных граней %1\$d",
        floatingShort = "Плавающий чат",
        floatingLine = "Плавающий чат: активен",
        previewLineFmt = "Превью-сервер: 127.0.0.1:%1\$d",
        mcpLineFmt = "MCP-сервер: 127.0.0.1:%1\$d",
        tickerAction = "Строка",
        stopGeneric = "Стоп",
        stopAgent = "Стоп агент",
        stopEdge = "Стоп грани",
        stopFloating = "Стоп чат"
    )

    @Test
    fun termuxLineAvoidsDuplicatePrefix() {
        assertEquals("Termux 1.0.7", UnifiedNotificationFormatter.formatTermuxLine("Termux 1.0.7"))
        assertEquals("Termux: Не подключён", UnifiedNotificationFormatter.formatTermuxLine("Не подключён"))
        assertEquals("", UnifiedNotificationFormatter.formatTermuxLine("   "))
    }

    @Test
    fun edgeOnlyIncludesTermuxAndStopAndTicker() {
        val state = UnifiedNotificationState(
            edgeActive = true,
            edgeTriggerCount = 7,
            termuxConnected = true,
            termuxStatus = "Termux 1.0.7"
        )
        val content = UnifiedNotificationFormatter.format(state, ruLabels)
        assertEquals("ForgeMind", content.title)
        assertEquals("Граней: 7 · Termux 1.0.7", content.compactText)
        assertTrue(content.expandedText.contains("Краевой интерфейс: активных граней 7"))
        assertTrue(content.expandedText.contains("Termux 1.0.7"))
        assertEquals(
            listOf(UnifiedNotificationActionKind.TOGGLE_TICKER, UnifiedNotificationActionKind.STOP_EDGE),
            content.actions.map { it.kind }
        )
        assertEquals("Стоп", content.actions.last().label)
    }

    @Test
    fun agentPlusEdgeProvidesStopButtonsForBothAndTicker() {
        val state = UnifiedNotificationState(
            agentActive = true,
            agentStatus = "Модель отвечает...",
            edgeActive = true,
            edgeTriggerCount = 7,
            termuxConnected = true,
            termuxStatus = "Termux 1.0.7",
            previewPort = 8080,
            mcpHostPort = 8765
        )
        val content = UnifiedNotificationFormatter.format(state, ruLabels)
        assertEquals("ForgeMind · Модель отвечает...", content.title)
        assertTrue(content.expandedText.contains("Агент: Модель отвечает..."))
        assertTrue(content.expandedText.contains("Краевой интерфейс: активных граней 7"))
        assertTrue(content.expandedText.contains("Termux 1.0.7"))
        assertTrue(content.expandedText.contains("Превью-сервер: 127.0.0.1:8080"))
        assertTrue(content.expandedText.contains("MCP-сервер: 127.0.0.1:8765"))
        assertEquals(3, content.actions.size)
        assertEquals(
            listOf(
                UnifiedNotificationActionKind.STOP_AGENT,
                UnifiedNotificationActionKind.TOGGLE_TICKER,
                UnifiedNotificationActionKind.STOP_EDGE
            ),
            content.actions.map { it.kind }
        )
        assertEquals("Стоп агент", content.actions[0].label)
        assertEquals("Стоп грани", content.actions[2].label)
    }

    @Test
    fun allThreeServicesGuaranteeStopButtonForEveryServiceWithinThreeSlots() {
        val state = UnifiedNotificationState(
            agentActive = true,
            agentStatus = "Выполняю шаг 2/5",
            edgeActive = true,
            edgeTriggerCount = 4,
            floatingActive = true,
            termuxStatus = "Termux 1.0.7"
        )
        val content = UnifiedNotificationFormatter.format(state, ruLabels)
        assertEquals(3, content.actions.size)
        assertEquals(
            listOf(
                UnifiedNotificationActionKind.STOP_AGENT,
                UnifiedNotificationActionKind.STOP_EDGE,
                UnifiedNotificationActionKind.STOP_FLOATING
            ),
            content.actions.map { it.kind }
        )
        assertFalse(content.actions.any { it.kind == UnifiedNotificationActionKind.TOGGLE_TICKER })
    }

    @Test
    fun agentOnlyHasSingleGenericStopAction() {
        val state = UnifiedNotificationState(
            agentActive = true,
            agentStatus = ""
        )
        val content = UnifiedNotificationFormatter.format(state, ruLabels)
        assertEquals("ForgeMind · Агент работает...", content.title)
        assertEquals(1, content.actions.size)
        assertEquals(UnifiedNotificationActionKind.STOP_AGENT, content.actions[0].kind)
        assertEquals("Стоп", content.actions[0].label)
    }
}
