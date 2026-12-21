package com.forgemind.app

import com.forgemind.app.voice.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

class AndroidSpeechProgressTests {
    @Test fun `segments and current partial form a complete ordered transcript`() {
        val p = AndroidSpeechProgress { 0L }
        p.partial("первый черновик"); p.segment("Первая фраза.")
        p.partial("вторая"); p.partial("вторая фраза"); p.segment("Вторая фраза.")
        p.partial("Третья мысль")
        assertEquals("Первая фраза. Вторая фраза. Третья мысль", p.result(null))
    }
    @Test fun `identical successive spoken segments are retained`() {
        val p = AndroidSpeechProgress { 0L }
        p.segment("Да"); p.segment("Да"); p.segment("Да")
        assertEquals("Да Да Да", p.result(""))
    }
    @Test fun `an empty segment commits rather than erases a valid partial`() {
        val p = AndroidSpeechProgress { 0L }
        p.partial("тихая речь"); p.segment(" "); p.partial("продолжение")
        assertEquals("тихая речь продолжение", p.result(null))
    }
    @Test fun `a full final snapshot is not appended again after segments`() {
        val p = AndroidSpeechProgress { 0L }
        p.segment("Один"); p.segment("Два")
        assertEquals("Один Два", p.result("Один Два"))
        assertEquals("Один Два Три", p.result("Один Два Три"))
    }
    @Test fun `empty terminal results preserve every segment and the final partial`() {
        val p = AndroidSpeechProgress { 0L }
        p.segment("Сохранено"); p.partial("и ещё"); p.partial(null)
        assertEquals("Сохранено и ещё", p.result(""))
    }
    @Test fun `late segments do not extend the explicit stop deadline`() {
        var now=0L; val p=AndroidSpeechProgress { now }
        p.awaitFinal(userStopped=true); now=4000
        p.segment("Последняя фраза"); p.activity()
        assertEquals(1000L,p.remainingMs()); now=5000; assertEquals(0L,p.remainingMs())
        assertEquals("Последняя фраза",p.result(null))
    }
    @Test fun `long segmented Unicode dictation is never truncated`() {
        val p=AndroidSpeechProgress { 0L }; val parts=(1..10000).map { "Фраза $it 🙂" }
        parts.forEach(p::segment)
        assertEquals(parts.joinToString(" "),p.result(null))
    }
    @Test fun `continuous quiet speech callbacks survive beyond the old25 second total limit`() {
        var now = 0L
        val progress = AndroidSpeechProgress { now }
        repeat(120) { now += 1_000L; progress.rms(-2f) }
        assertEquals(25_000L, progress.remainingMs())
        now += 25_000L
        assertEquals(0L, progress.remainingMs())
    }
    @Test fun `an unresponsive recognizer still times out without progress`() {
        var now = 0L; val progress = AndroidSpeechProgress { now }
        now = 24_999L; assertEquals(1L, progress.remainingMs())
        now++; assertEquals(0L, progress.remainingMs())
    }
    @Test fun `partial snapshots keep recognition alive without repeating prior words`() {
        var now = 0L; val progress = AndroidSpeechProgress { now }
        now = 20_000L; progress.partial("Первая мысль")
        now = 40_000L; progress.partial("Первая мысль и продолжение")
        assertEquals(25_000L, progress.remainingMs())
        assertEquals("Первая мысль и продолжение", progress.result(null))
    }
    @Test fun `empty final and empty partial cannot erase recognized Unicode text`() {
        val progress = AndroidSpeechProgress { 0L }
        val full = "🙂 Тихая длинная речь.\n".repeat(10_000)
        progress.partial(full); progress.partial("")
        assertEquals(full.trim(), progress.result(" "))
    }
    @Test fun `nonempty corrected final replaces rather than appends a partial snapshot`() {
        val progress = AndroidSpeechProgress { 0L }
        progress.partial("предварительный")
        assertEquals("окончательный", progress.result(" окончательный "))
    }
    @Test fun `natural speech end waits for final without imposing a total recording limit`() {
        var now = 0L; val progress = AndroidSpeechProgress { now }
        now = 100_000L; assertTrue(progress.awaitFinal())
        now += 20_000L; progress.rms(12f); progress.partial("поздний текст")
        assertEquals(5_000L, progress.remainingMs())
    }
    @Test fun `explicit stop cannot hang or be extended by late end and audio callbacks`() {
        var now = 0L; val progress = AndroidSpeechProgress { now }
        assertTrue(progress.awaitFinal(userStopped = true))
        now = 4_000L; assertFalse(progress.awaitFinal()); progress.rms(20f)
        assertEquals(1_000L, progress.remainingMs())
        now = 5_000L; assertEquals(0L, progress.remainingMs())
    }
    @Test fun `stop shortens an already pending natural final wait`() {
        var now = 0L; val progress = AndroidSpeechProgress { now }
        progress.awaitFinal(); now = 1_000L
        assertFalse(progress.awaitFinal(userStopped = true))
        assertEquals(5_000L, progress.remainingMs())
    }
    @Test fun `invalid amplitude cannot keep a stalled service alive`() {
        var now = 0L; val progress = AndroidSpeechProgress { now }
        now = 24_000L; progress.rms(Float.NaN); progress.rms(Float.POSITIVE_INFINITY)
        assertEquals(1_000L, progress.remainingMs())
    }
    @Test fun `only rapid empty results back off while real utterances restart promptly`() {
        assertEquals(listOf(400L, 800L, 1600L, 2000L, 2000L),
            (1..5).map { AndroidDictationRetry.delayMs(it, 50L) })
        assertEquals(100L, AndroidDictationRetry.delayMs(0, 50L))
        assertEquals(100L, AndroidDictationRetry.delayMs(4, 3_000L))
        assertEquals(2_000L, AndroidDictationRetry.delayMs(Int.MAX_VALUE, 0))
    }
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `stopping during retry wait returns immediately without another listening attempt`() = runTest {
        val ticket = DictationTicket(ChatDictationState("id", "chat", com.forgemind.app.data.model.DictationMode.TAP_TO_RECORD, false))
        val wait = async { AndroidDictationRetry.awaitRestart(ticket, 4, 0) }
        runCurrent(); advanceTimeBy(100)
        ticket.finish(DictationDelivery.DRAFT); runCurrent()
        assertFalse(wait.await()); assertEquals(100L, testScheduler.currentTime)
    }
}
