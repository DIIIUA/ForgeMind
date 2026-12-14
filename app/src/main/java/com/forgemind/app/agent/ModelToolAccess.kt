package com.forgemind.app.agent

import com.forgemind.app.agent.codemode.CodeModeEngine
import com.forgemind.app.data.model.AgentSettings

/** Checked with current settings at dispatch, including calls returned by an earlier model request. */
internal fun modelToolAccessError(name: String, settings: AgentSettings): String? = when {
    !settings.enableTools -> "Tool access was disabled by the user. Nothing was dispatched."
    name in setOf(CodeModeEngine.TOOL_SEARCH, CodeModeEngine.TOOL_EXECUTE) && !settings.codeModeTools ->
        "Code Mode was disabled by the user. Nothing was dispatched."
    else -> null
}
