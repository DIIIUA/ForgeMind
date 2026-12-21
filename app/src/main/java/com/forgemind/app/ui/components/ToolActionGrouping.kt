package com.forgemind.app.ui.components

import com.forgemind.app.data.model.*

internal data class ToolActionBlock(val startIndex: Int, val target: ToolActionTarget?, val cards: List<ToolExecutionCard>) {
    val completed: Int get() = cards.count { it.status != ToolExecutionStatus.RUNNING && it.status != ToolExecutionStatus.NEEDS_APPROVAL }
    val errors: Int get() = cards.count { it.status == ToolExecutionStatus.ERROR || it.status == ToolExecutionStatus.DENIED }
    val running: Boolean get() = cards.any { it.status == ToolExecutionStatus.RUNNING }
    val needsApproval: Boolean get() = cards.any { it.status == ToolExecutionStatus.NEEDS_APPROVAL }
    val key: String get() = "$startIndex:${cards.first().callId}"
}

/** A projection only: stable order, no deduplication, payload changes or replay of tool calls. */
internal fun groupToolActions(cards: List<ToolExecutionCard>): List<ToolActionBlock> {
    val result = mutableListOf<ToolActionBlock>()
    var currentTarget: ToolActionTarget? = null
    var currentStart = 0
    val currentCards = mutableListOf<ToolExecutionCard>()
    fun flush() {
        if (currentCards.isNotEmpty()) result += ToolActionBlock(currentStart, currentTarget, currentCards.toList())
        currentCards.clear()
    }
    for ((index, card) in cards.withIndex()) {
        val target = if (card.actionTarget != null) card.actionTarget.takeIf { it.key.isNotEmpty() }
            else if (card.toolName == "codemode_execute") {
                if (card.status == ToolExecutionStatus.ERROR || card.status == ToolExecutionStatus.DENIED) null
                else CodeModeLiteralTarget.forCard(card)
            } else ToolActionTargets.forTool(card.toolName, card.argumentsJson)
        if (currentCards.isNotEmpty() && (target == null || currentTarget?.key != target.key)) flush()
        if (currentCards.isEmpty()) { currentStart = index; currentTarget = target }
        currentCards += card
    }
    flush()
    return result
}
