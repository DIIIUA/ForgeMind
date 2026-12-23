package com.forgemind.app.voice.realtime

import kotlin.math.abs
import kotlin.math.sqrt

/** Conservative far-end echo detector. Compares actual PCM written to the speaker with
 * microphone PCM, never text/words. Distinct near-end speech passes, including barge-in.
 * All samples stay in a short in-memory ring; nothing is recorded or logged. */
internal class VoicePlaybackEchoGuard(private val inputRate: Int,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private val rate = 4000
    private val reference = DoubleArray(rate * 8 / 5)
    private val near = DoubleArray(rate * 60 / 1000)
    private var referenceCount = 0
    private var referenceHead = 0
    private var nearCount = 0
    private var nearHead = 0
    private var outputSample = 0L
    private var inputSample = 0L
    private var lastPlayback = Long.MIN_VALUE

    @Synchronized fun wrotePlayback(pcm: ByteArray, offset: Int, bytes: Int) {
        if(bytes <= 0) return
        val time = now()
        if(lastPlayback == Long.MIN_VALUE || time - lastPlayback > 1000) {
            referenceCount=0; referenceHead=0; nearCount=0; nearHead=0
        }
        lastPlayback=time
        for(i in offset until offset+bytes-1 step 2) {
            val sample=(pcm[i].toInt() and 255) or (pcm[i+1].toInt() shl 8)
            if(outputSample++ % (24000/rate) == 0L) {
                reference[referenceHead]=sample.toShort().toDouble()
                referenceHead=(referenceHead+1)%reference.size
                referenceCount=minOf(reference.size,referenceCount+1)
            }
        }
    }

    fun isPlaybackEcho(samples: ShortArray, count: Int): Boolean {
        val (mic,far)=synchronized(this) {
        if(inputRate % rate != 0 || lastPlayback == Long.MIN_VALUE || now()-lastPlayback > 800) {
            nearCount=0; nearHead=0
            return false
        }
        for(i in 0 until count) if(inputSample++ % (inputRate/rate) == 0L) {
            near[nearHead]=samples[i].toDouble()
            nearHead=(nearHead+1)%near.size; nearCount=minOf(near.size,nearCount+1)
        }
        if(nearCount < near.size || referenceCount < near.size) return false
        val oldest=(referenceHead-referenceCount+reference.size)%reference.size
        DoubleArray(near.size) {near[(nearHead+it)%near.size]} to
            DoubleArray(referenceCount) {reference[(oldest+it)%reference.size]}
        }
        // Release the shared ring before correlation. Speaker writes must never wait
        // for this analysis or acquire its lock while the hardware buffer drains.
        val mean=mic.average()
        var micEnergy=0.0
        for(i in mic.indices) { mic[i]-=mean; micEnergy+=mic[i]*mic[i] }
        if(micEnergy < mic.size*50.0*50.0) return false
        // A 60 ms waveform must match almost exactly. Do not mute a mixed human+speaker
        // frame merely because the assistant is playing or the words happen to be similar.
        var sum=0.0; var squares=0.0
        for(i in mic.indices) {sum+=far[i];squares+=far[i]*far[i]}
        for(start in 0..far.size-mic.size) {
            var product=0.0
            for(i in mic.indices) {
                product+=far[start+i]*mic[i]
            }
            val energy=squares-sum*sum/mic.size
            if(energy >= mic.size*50.0*50.0 && abs(product)/sqrt(energy*micEnergy) >= 0.985) return true
            if(start+mic.size < far.size) {
                val leaving=far[start];val entering=far[start+mic.size]
                sum+=entering-leaving;squares+=entering*entering-leaving*leaving
            }
        }
        return false
    }
}
