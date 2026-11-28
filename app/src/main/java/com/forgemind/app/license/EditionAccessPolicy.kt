package com.forgemind.app.license

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Limits concern managed workspace capacity. User content and model budgets are never metered. */
enum class WorkspaceCapacity(val feature: String, val demoLimit: Int) {
    TERMINALS("parallel_terminals", 1),
    BROWSER_TABS("browser_tabs", 2),
    EDITOR_TABS("editor_tabs", 2),
    MCP_CONNECTIONS("mcp_connections", 1),
    ACTIVE_SCHEDULES("active_schedules", 1),
    IMAGE_BATCH("image_batch", 1),
    EDGE_WINDOWS("edge_windows", 1)
}

data class EditionLimitNotice(val capacity: WorkspaceCapacity, val current: Int, val limit: Int)

class EditionLimitException(val notice: EditionLimitNotice) : IllegalStateException(
    "edition_limit: ${notice.capacity.feature}; demo_limit=${notice.limit}; current=${notice.current}. " +
        "Reuse or close an existing workspace, or activate a full license. No existing data was removed."
)

/**
 * One live policy shared by UI, agent tools, Code Mode, MCP and HTTP entry points.
 * Full/Play builds stay full. Demo unlock uses the already verified SF1 feature grants,
 * checked at the time of an operation (including expiration), without a network dependency.
 */
class EditionAccessPolicy(
    val demoBuild: Boolean = false,
    private val hasVerifiedFeature: (String) -> Boolean = { false }
) {
    private val _notice = MutableStateFlow<EditionLimitNotice?>(null)
    val notice = _notice.asStateFlow()
    private val _activationRequested = MutableStateFlow(false)
    val activationRequested = _activationRequested.asStateFlow()

    fun limit(capacity: WorkspaceCapacity): Int =
        if (!demoBuild || hasVerifiedFeature(capacity.feature)) Int.MAX_VALUE else capacity.demoLimit

    val isLimited: Boolean get() = demoBuild && WorkspaceCapacity.entries.any { limit(it) != Int.MAX_VALUE }

    /** Call while holding the resource's own admission lock, before allocation or side effects. */
    fun requireCapacity(capacity: WorkspaceCapacity, current: Int, additional: Int = 1) {
        require(current >= 0 && additional >= 0)
        val maximum = limit(capacity)
        if (additional > 0 && current.toLong() + additional > maximum.toLong()) {
            val denied = EditionLimitNotice(capacity, current, maximum)
            _notice.value = denied
            throw EditionLimitException(denied)
        }
    }

    fun dismissNotice() { _notice.value = null }
    fun requestActivation() { _activationRequested.value = true }
    fun dismissActivation() { _activationRequested.value = false }
}

/** Reserves capacity across suspensions; parallel entry points cannot both take the last slot. */
class CapacityAdmission(
    private val policy: EditionAccessPolicy,
    private val capacity: WorkspaceCapacity,
    private val occupied: () -> Int
) {
    private var pending = 0
    @Synchronized fun reserve(): AutoCloseable {
        policy.requireCapacity(capacity, occupied() + pending)
        return hold()
    }
    /** Replacing an occupied slot preserves work even if a license expired above the new limit. */
    @Synchronized fun reserveReplacement(stillOccupied: () -> Boolean): AutoCloseable {
        check(stillOccupied()) { "Replacement requires the original workspace" }
        return hold()
    }
    private fun hold(): AutoCloseable {
        pending++
        return object : AutoCloseable {
            private var released = false
            override fun close() = synchronized(this@CapacityAdmission) {
                if (!released) { pending--; released = true }
            }
        }
    }
}
