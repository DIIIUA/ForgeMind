package com.forgemind.app

import com.forgemind.app.voice.AutoReplySpeechPolicy
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class AutoReplySpeechTests {
    @Test fun aBackgroundTurnCannotAcquireAutomaticSpeechEvenWhenItIsTheOnlyRunningTurn() {
        val policy = AutoReplySpeechPolicy()
        assertNull(policy.capture("a"))
        policy.select("b")
        assertNull(policy.capture("a"))
        assertNotNull(policy.capture("b"))
    }

    @Test fun delayedSynthesisCannotStartAfterSelectingAnotherChatOrSpark() = runBlocking {
        for (destination in listOf("ordinary-b", "spark-b")) {
            val policy = AutoReplySpeechPolicy(); policy.select("a")
            val owner = policy.capture("a")!!
            val audio = CompletableDeferred<Unit>(); var played = false
            val playback = launch {
                audio.await()
                if (policy.allows(owner)) played = true
            }
            yield(); policy.select(destination); audio.complete(Unit); playback.join()
            assertFalse(played)
        }
    }

    @Test fun returningToTheSourceChatDoesNotResurrectAPendingResponse() {
        val policy = AutoReplySpeechPolicy(); policy.select("a")
        val old = policy.capture("a")!!
        policy.select("b"); policy.select("a")
        assertFalse(policy.allows(old))
        assertTrue(policy.allows(policy.capture("a")!!))
    }

    @Test fun selectingTheSameChatDoesNotCancelItsCurrentSpeech() {
        val policy = AutoReplySpeechPolicy(); policy.select("a")
        val owner = policy.capture("a")!!
        repeat(3) { policy.select("a") }
        assertTrue(policy.allows(owner))
    }

    @Test fun handsFreeOrDictationRevokesDelayedSpeechEvenInTheSameChat() {
        val policy = AutoReplySpeechPolicy(); policy.select("a")
        val old = policy.capture("a")!!
        policy.invalidate()
        assertFalse(policy.allows(old))
        assertTrue(policy.allows(policy.capture("a")!!))
    }

    @Test fun switchingToAnotherVoiceChatCannotBeUndoneByAnOldCallback() {
        val policy = AutoReplySpeechPolicy(); policy.select("a")
        val old = policy.capture("a")!!
        policy.select("b"); val current = policy.capture("b")!!
        assertFalse(policy.allows(old))
        assertTrue(policy.allows(current))
    }
}
