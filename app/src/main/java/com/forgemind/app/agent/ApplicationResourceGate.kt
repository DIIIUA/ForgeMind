package com.forgemind.app.agent

import com.forgemind.app.data.model.ToolActionTargets
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Shared by every executor. Explicit edits of the same known file cannot interleave.
 * Arbitrary shell/MCP effects cannot be inferred from a tool name and are not claimed as locked. */
internal class ApplicationResourceGate {
    private val stripes=Array(128){Mutex()}
    suspend fun <T> edit(tool: String,args: String,environment: String,workspace: String,action: suspend () -> T): T {
        val target=ToolActionTargets.forTool(tool,args,environment,workspace)
        if(target?.kind!="edit") return action()
        return stripes[(target.key.hashCode() and Int.MAX_VALUE)%stripes.size].withLock {action()}
    }
}
