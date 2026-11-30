package com.forgemind.app.data.sync

import com.forgemind.app.data.prefs.ConversationFeatureStore
import com.forgemind.app.scheduling.ScheduledPrompt

/** Real application preferences adapter; grants/runs/compaction history are never imported. */
class HistorySyncFeatureSchedules(private val features:ConversationFeatureStore):HistorySyncScheduleStore {
    override val gate get()=features.historySyncScheduleGate
    override fun capture()=features.captureSyncSchedules()
    override fun replace(before:List<ScheduledPrompt>,after:List<ScheduledPrompt>)=features.replaceSyncSchedules(before,after)
}
