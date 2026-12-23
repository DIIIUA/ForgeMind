package com.forgemind.app

import com.forgemind.app.voice.realtime.VoiceConnectionDiagnostics
import org.junit.Assert.*
import org.junit.Test

class VoiceConnectionDiagnosticsTests {
    @Test fun numericMemoryIsBoundedAndRejectsPrivatePayloads() {
        repeat(200) { VoiceConnectionDiagnostics.remember("FM_ENTRY_V1 method=0 n=$it") }
        val snapshot=VoiceConnectionDiagnostics.snapshot()
        assertEquals(192,snapshot.size)
        assertEquals("FM_ENTRY_V1 method=0 n=8",snapshot.first())
        assertEquals("FM_ENTRY_V1 method=0 n=199",snapshot.last())
        for (privateLine in listOf("FM_ENTRY_V1 key=secret","FM_ENTRY_V1 text=hello",
            "FM_ENTRY_V1 n=1\nAuthorization: Bearer private", "FM_ENTRY_V1 url=https://private")) {
            try { VoiceConnectionDiagnostics.remember(privateLine);fail("Private diagnostic accepted") }
            catch (_:IllegalArgumentException) { }
        }
        assertEquals(snapshot,VoiceConnectionDiagnostics.snapshot())
    }
    @Test fun closeDiagnosticsNeverContainTheProviderReasonOrPrivateData() {
        val lines=mutableListOf<String>();var now=10L
        val d=VoiceConnectionDiagnostics(lines::add) {now}
        d.mark(VoiceConnectionDiagnostics.Phase.SETUP,1234)
        now=25;d.closed(1007,"Invalid parameters: private-endpoint?key=secret, private conversation")
        d.failed("unknown_private_secret")
        assertEquals(3,lines.size)
        assertTrue(lines[1].contains("code=1007 reason=1"))
        assertTrue(lines.all {Regex("FM_LIVE_V1 op=[0-9]+ event=[0-9]+ phase=[0-9]+ code=[0-9]+ reason=[0-9]+ chars=[0-9]+ ms=[0-9]+").matches(it)})
        for(word in listOf("private","endpoint","secret","conversation")) assertFalse(lines.toString().contains(word))
    }
    @Test fun stagesDistinguishSetupRejectionFromHistoryAndLiveFailures() {
        val lines=mutableListOf<String>();val d=VoiceConnectionDiagnostics(lines::add)
        d.mark(VoiceConnectionDiagnostics.Phase.OPENING)
        d.mark(VoiceConnectionDiagnostics.Phase.SETUP,42)
        d.mark(VoiceConnectionDiagnostics.Phase.READY)
        d.mark(VoiceConnectionDiagnostics.Phase.HISTORY,19000)
        d.closed(1008,"context token limit exceeded")
        assertTrue(lines.last().contains("phase=4 code=1008 reason=2"))
        assertTrue(lines[3].contains("chars=19000"))
    }
    @Test fun continuousAudioDoesNotFloodTheLogAndOnlyNumericHttpCodesAreEmitted() {
        val lines=mutableListOf<String>();val d=VoiceConnectionDiagnostics(lines::add)
        repeat(1000) {d.mark(VoiceConnectionDiagnostics.Phase.LIVE)}
        d.failed("http_429")
        assertEquals(2,lines.size)
        assertTrue(lines.last().contains("code=429 reason=4"))
        d.localStop();assertTrue(lines.last().contains("code=1000 reason=10"))
    }
    @Test fun unknownReasonsStayUnknownAndAuthenticationIsNotMistakenForContext() {
        assertEquals(VoiceConnectionDiagnostics.Reason.UNKNOWN,VoiceConnectionDiagnostics.reasonClass("some private text"))
        assertEquals(VoiceConnectionDiagnostics.Reason.AUTH,VoiceConnectionDiagnostics.reasonClass("invalid api key"))
        assertEquals(VoiceConnectionDiagnostics.Reason.SCHEMA,VoiceConnectionDiagnostics.reasonClass("function_declarations invalid"))
        assertEquals(VoiceConnectionDiagnostics.Reason.SETTINGS,VoiceConnectionDiagnostics.failureClass("voice_settings_changed"))
        assertEquals(VoiceConnectionDiagnostics.Reason.PROVIDER_POLICY,VoiceConnectionDiagnostics.reasonClass("policy violation"))
        assertEquals(VoiceConnectionDiagnostics.Reason.QUOTA,VoiceConnectionDiagnostics.reasonClass("too many sessions"))
        assertEquals(VoiceConnectionDiagnostics.Reason.INVALID_REQUEST,VoiceConnectionDiagnostics.reasonClass("invalid argument"))
    }
}
