package com.forgemind.app

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.lifecycle.ViewModelProvider
import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.data.model.TtsProviderType
import com.forgemind.app.data.model.VoiceSettings
import com.forgemind.app.edge.EdgeWorkspaceActivity
import com.forgemind.app.license.EditionLimitException
import com.forgemind.app.scheduling.ScheduledPrompt
import com.forgemind.app.ui.MainViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.util.UUID

/** Isolated emulator-only checks. Never starts Termux or submits a model prompt. */
class EditionAndSpeechScenario : Instrumentation() {
    private var liveSpeech = false
    private var probeOnly = false
    override fun onCreate(arguments: Bundle?) {
        liveSpeech = arguments?.getString("liveSpeech") == "true"
        probeOnly = arguments?.getString("probeOnly") == "true"
        super.onCreate(arguments)
        start()
    }
    private fun <T> main(block: () -> T): T {
        var result: Result<T>? = null
        runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }
    override fun onStart() {
        val results = mutableListOf<String>()
        try {
            check(android.os.Build.HARDWARE in setOf("ranchu", "goldfish")) { "Emulator only" }
            if (probeOnly) {
                val client = com.forgemind.app.llm.LlmHttpFactory.baseClientBuilder()
                    .connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
                    .eventListener(object : okhttp3.EventListener() {
                        override fun connectStart(call: okhttp3.Call, address: java.net.InetSocketAddress, proxy: java.net.Proxy) {
                            android.util.Log.i("ForgeMindTts", "probe=connect_start")
                        }
                        override fun secureConnectEnd(call: okhttp3.Call, handshake: okhttp3.Handshake?) {
                            android.util.Log.i("ForgeMindTts", "probe=tls_ready")
                        }
                        override fun responseHeadersEnd(call: okhttp3.Call, response: okhttp3.Response) {
                            android.util.Log.i("ForgeMindTts", "probe=http code=${response.code}")
                        }
                        override fun callFailed(call: okhttp3.Call, ioe: java.io.IOException) {
                            android.util.Log.i("ForgeMindTts", "probe=failed type=${ioe.javaClass.simpleName}")
                        }
                    }).build()
                runBlocking {
                    val bytes = withTimeout(95000) {
                        com.forgemind.app.voice.MicrosoftEdgeTtsClient.synthesizeMp3(
                            client, "Проверка голоса работает.", "ru-RU-SvetlanaNeural")
                    }
                    results += "probe_audio_bytes=${bytes.size}"
                }
                finish(Activity.RESULT_OK,Bundle().apply {putString("results",results.joinToString("\n"))})
                return
            }
            waitForIdleSync()
            val c = (targetContext.applicationContext as ForgeMindApp).container
            val classic = startActivitySync(Intent(targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            fun actualViewModel(activity: Activity) = main {
                activity.javaClass.getDeclaredMethod("getVm").apply { isAccessible = true }.invoke(activity) as MainViewModel
            }
            val vm = actualViewModel(classic)
            runBlocking {
                withTimeout(15000) { vm.settingsLoaded.first { it } }
                main { vm.setupWizard.complete() }
                if (BuildConfig.DEMO_BUILD) {
                    main {
                        c.browserController.createOrSelectTab("qa_second")
                        check(runCatching { c.browserController.createOrSelectTab("qa_third") }.exceptionOrNull() is EditionLimitException)
                        check(c.browserController.agentTabs.value.size == 2)
                    }
                    withTimeout(10000) {
                        while (true) {
                            val texts = mutableListOf<String>()
                            fun read(n: AccessibilityNodeInfo?) {
                                if (n == null) return
                                n.text?.toString()?.let(texts::add)
                                for (i in 0 until n.childCount) read(n.getChild(i))
                            }
                            read(uiAutomation.rootInActiveWindow)
                            if (texts.any { it == targetContext.getString(R.string.demo_limit_title) }) break
                            delay(80)
                        }
                    }
                    main { c.editionAccess.dismissNotice() }
                    results += "demo_third_browser_tab_blocked_and_upgrade_dialog_visible=PASS"
                    val firstId="qa-schedule-a-${UUID.randomUUID()}"
                    val secondId="qa-schedule-b-${UUID.randomUUID()}"
                    try {
                        c.conversationFeatures.saveSchedule(ScheduledPrompt(firstId,"qa-chat","First","Static QA","once","2030-01-01T12:00:00Z"))
                        check(runCatching { c.conversationFeatures.saveSchedule(ScheduledPrompt(secondId,"qa-chat","Second","Static QA","once","2030-01-01T12:00:00Z")) }.exceptionOrNull() is EditionLimitException)
                        check(c.conversationFeatures.schedules.value.none { it.id==secondId })
                        c.conversationFeatures.saveSchedule(c.conversationFeatures.schedules.value.first { it.id==firstId }.copy(enabled=false))
                        c.conversationFeatures.saveSchedule(ScheduledPrompt(secondId,"qa-chat","Second","Static QA","once","2030-01-01T12:00:00Z"))
                        results += "demo_schedule_limit_before_save_and_pause_frees_capacity=PASS"
                    } finally {
                        c.conversationFeatures.removeSchedule(firstId)
                        c.conversationFeatures.removeSchedule(secondId)
                        main { c.editionAccess.dismissNotice() }
                    }
                    check(com.forgemind.app.setup.TermuxHelperSetup.ROOT.contains("/forgemind-demo/"))
                    results += "demo_termux_namespace_separate_without_starting_termux=PASS"
                }

                if (liveSpeech) {
                    val oldVoice=c.settingsRepo.voiceSettings.value
                    val settings=VoiceSettings(ttsProvider=TtsProviderType.MICROSOFT_EDGE,edgeTtsVoice="ru-RU-SvetlanaNeural",autoSpeakReplies=true,streamSpeakReplies=true)
                    c.settingsRepo.saveVoiceSettings(settings)
                    try {
                        suspend fun measure(label: String, start: ()->Unit) {
                            main(start)
                            val observed=withTimeout(30000) {
                                combine(c.ttsManager.firstAudioLatencyMs,c.ttsManager.lastError) { ms,error -> ms to error }
                                    .first { it.first!=null || it.second!=null }
                            }
                            check(observed.first!=null) { "Speech failed: ${observed.second}" }
                            val field=c.ttsManager.javaClass.getDeclaredField("activeMediaPlayer").apply { isAccessible=true }
                            val advanced = withTimeoutOrNull(5000) {
                                while (true) {
                                    val player=field.get(c.ttsManager) as? android.media.MediaPlayer
                                    val position=runCatching { player?.currentPosition ?: 0 }.getOrDefault(0)
                                    if (position > 0) return@withTimeoutOrNull position
                                    delay(50)
                                }
                                @Suppress("UNREACHABLE_CODE") 0
                            }
                            check(advanced!=null) { "Playback did not advance: start_ms=${observed.first}, speaking=${c.ttsManager.isSpeaking.value}, paused=${c.ttsManager.isPaused.value}, player=${field.get(c.ttsManager)!=null}" }
                            check(c.ttsManager.lastError.value == null) { "Playback failed after start" }
                            results += "$label: media_start_ms=${observed.first}, playback_position_ms=$advanced"
                            main { c.ttsManager.stop() }
                            delay(700)
                        }
                        measure("edge_settings_short") { vm.speakMessage("qa-short","Проверка голоса работает.") }
                        val longText="Проверяем начало озвучивания длинного ответа в приложении. ".repeat(24)
                        measure("edge_classic_ready_long") { vm.speakMessage("qa-classic",longText) }
                        val edge=startActivitySync(Intent(targetContext,EdgeWorkspaceActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as EdgeWorkspaceActivity
                        val edgeVm=actualViewModel(edge)
                        check(edgeVm===vm) { "Classic and Edge must use the same ViewModel" }
                        measure("edge_window_ready_long") { edgeVm.speakMessage("qa-window",longText) }
                        measure("edge_stream_without_punctuation") {
                            val sid = checkNotNull(vm.currentSessionId.value)
                            c.ttsManager.setFocusedSession(sid)
                            val token = c.ttsManager.startStreaming(settings,c.ttsManager.captureAutoReply(sid))
                            c.ttsManager.updateStreaming("qa-stream","Это начало ответа без точки в конце фразы которое раньше ждало окончания всего предложения",token)
                        }
                        main { edge.finish() }
                    } finally { main {c.ttsManager.stop()};c.settingsRepo.saveVoiceSettings(oldVoice) }
                }
            }
            finish(Activity.RESULT_OK,Bundle().apply {putString("results",results.joinToString("\n"))})
        } catch(t:Throwable) {
            finish(Activity.RESULT_CANCELED,Bundle().apply {putString("results",results.joinToString("\n"));putString("failure",t.stackTraceToString())})
        }
    }
}
