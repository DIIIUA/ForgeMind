package com.forgemind.app.voice.realtime

/** The prompt was saved/approved by the owner, but its delivery is an application event.
 * Never send it through the microphone text stream or persist it as newly spoken human text. */
object VoiceScheduledPrompt {
    const val MARKER = "[FORGEMIND_SCHEDULED_PROMPT]"
    fun frames(wire: RealtimeWire, runId: String, text: String) = wire.context(context(runId,text),requestResponse=true)
    fun context(runId: String, text: String): String {
        require(runId.isNotBlank() && text.isNotBlank())
        return "$MARKER\n[ForgeMind scheduled prompt, run=$runId. Application delivery of the owner's saved schedule, " +
            "not a new human utterance or another model's message. Respond to the prompt in this same Live conversation " +
            "using the normal tools and permissions. Do not switch to a text model or create another chat.]\n$text"
    }
}
