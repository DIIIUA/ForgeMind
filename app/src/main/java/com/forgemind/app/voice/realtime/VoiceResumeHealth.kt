package com.forgemind.app.voice.realtime

/** Resuming silence is not a user request. Watch only the first new transcribed input,
 * and let actual provider progress disarm the existing bounded response watchdog. */
internal class VoiceResumeHealth {
    private var awaitingInput=false
    @Synchronized fun resumed() {awaitingInput=true}
    @Synchronized fun progress() {awaitingInput=false}
    @Synchronized fun pause() {awaitingInput=false}
    @Synchronized fun input():Boolean = awaitingInput.also {awaitingInput=false}
}
