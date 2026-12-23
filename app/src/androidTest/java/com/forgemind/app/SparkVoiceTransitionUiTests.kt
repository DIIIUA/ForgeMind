package com.forgemind.app

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.forgemind.app.data.model.*
import com.forgemind.app.ui.components.ChatHandsFreeButton
import com.forgemind.app.ui.theme.ForgeMindTheme
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Isolated QA package only. No microphone, sockets, real credentials or owner database. */
class SparkVoiceTransitionUiTests {
    @get:Rule val ui=createComposeRule()
    @Test fun composerButtonStartsThenStopsInsteadOfPausing() {
        var active by mutableStateOf(false);var starts=0;var stops=0
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        ui.setContent { ForgeMindTheme { Box {
            ChatHandsFreeButton(active=active,enabled=true,onStart={starts++;active=true},onStop={stops++;active=false})
        } } }
        val button=ui.onNodeWithContentDescription(context.getString(R.string.voice_handsfree_btn))
        repeat(2) {
            button.performTouchInput {click()};ui.runOnIdle {assertTrue(active)}
            button.performTouchInput {click()};ui.runOnIdle {assertFalse(active)}
        }
        ui.runOnIdle {assertEquals(2,starts);assertEquals(2,stops)}
    }
    @Test fun actualRepositoryResolvesSparkWhileOrdinaryBackendIsSelected() = runBlocking {
        val app=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ForgeMindApp
        check(app.packageName=="com.forgemind.app.sparkvoiceqa") {"Fixed QA package required"}
        val repo=app.container.settingsRepo
        withTimeout(15000) { if (!repo.initialization.value) repo.loadAll(persistMigrations=false); repo.initialization.first {it} }
        val id="synthetic-live-transition"
        val profile=RealtimeVoiceProfile(protocol=RealtimeVoiceProtocol.OPENAI_REALTIME,
            endpoint="wss://example.invalid/live",model="base-model",voice="base-voice",
            credentialSource=RealtimeCredentialSource.INDEPENDENT,auth=RealtimeVoiceAuth.NONE)
        val connection=SpeechConnection(id,"Synthetic",SpeechConnectionKind.REALTIME,
            realtimeProvider=RealtimeVoiceProvider.CUSTOM,realtime=profile)
        repo.saveSpeechConnection(connection,SpeechConnectionCredentials(),select=false)
        repo.updateRealtimePreferences {it.copy(handsFreeBackend=HandsFreeBackend.STANDARD)}
        val before=repo.voiceSettings.value;val spark=SparkChatConfig(id,"spark-voice")
        val expected=spark.resolve(before,"spark-model")!!
        suspend fun rejected(block:suspend ()->Unit) {
            val failure=try {block();null} catch(e:IllegalStateException) {e}
            assertEquals("voice_settings_changed",failure?.message)
        }
        rejected {repo.resolveRealtimeSession(expected)} // Ordinary guard remains strict.
        val config=repo.resolveRealtimeSession(expected) {spark.resolve(it,"spark-model")}
        assertNotNull(config);assertEquals("spark-model",config!!.modelId)
        assertEquals(before,repo.voiceSettings.value) // Resolving is not a settings write.
        repo.saveSpeechConnection(connection.copy(realtime=profile.copy(endpoint="wss://changed.invalid/live")),
            SpeechConnectionCredentials(),select=false)
        rejected {repo.resolveRealtimeSession(expected) {spark.resolve(it,"spark-model")}}
        repo.deleteSpeechConnection(id)
        rejected {repo.resolveRealtimeSession(expected) {spark.resolve(it,"spark-model")}}
    }
}
