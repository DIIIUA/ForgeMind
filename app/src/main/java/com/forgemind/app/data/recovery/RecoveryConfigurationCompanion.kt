package com.forgemind.app.data.recovery

import com.forgemind.app.data.config.ConfigurationBinding
import kotlinx.serialization.Serializable
import java.util.UUID

/** Durable link to immutable configuration ciphertext; contains no settings, password or raw key. */
@Serializable
data class RecoveryConfigurationCompanion(val id:String,val candidateFingerprint:String,val selection:DatabaseSelectionPlan) {
    val binding get()=ConfigurationBinding(selection.selected.active,selection.selected.revision,selection.selectedFingerprint)
    fun validate() {
        require(UUID.fromString(id).toString()==id)
        require(candidateFingerprint.matches(Regex("[a-f0-9]{64}")))
        selection.validate();binding.validate()
    }
    internal fun validateFor(record:RecoveryAttemptRecord) {
        validate()
        require(selection.source==record.source && selection.sourceFingerprint==record.sourceFingerprint)
        require(selection.selected.active==record.target && selection.selected.revision==record.selectedRevision)
    }
}
