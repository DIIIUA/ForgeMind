package com.forgemind.app

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import com.forgemind.app.data.model.*
import com.forgemind.app.voice.*
import kotlinx.coroutines.*
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.sin

/** Isolated, silent decoder tests. Never opens the owner's app, settings, histories or audio focus. */
@androidx.annotation.OptIn(markerClass=[androidx.media3.common.util.UnstableApi::class])
class VoiceStreamingDeviceTests : Instrumentation() {
    override fun onCreate(arguments:Bundle?) {super.onCreate(arguments);start()}
    override fun onStart() {
        val results=Bundle();val lines=mutableListOf<String>()
        try {
            check(targetContext.packageName=="com.forgemind.app.voiceqa") {"QA package required"}
            runBlocking {
                repeat(5) {index ->
                    val r=exercise(pcm(3000),SpeechSocketAudio.PCM16,false)
                    check(r.firstBeforeEof && r.maxBufferingMs<=500) {"Streaming acceptance failed"}
                    lines+="PCM_${index+1} PASS player_start_ms=${r.startMs} max_buffering_ms=${r.maxBufferingMs} underruns=${r.underruns} bytes=${r.bytes}"
                }
                val wave=wav(pcm(3000));val wr=exercise(wave,SpeechSocketAudio.WAV,false)
                check(wr.firstBeforeEof);lines+="WAV PASS player_start_ms=${wr.startMs} bytes=${wr.bytes}"
                val mp3=context.assets.open("tts-tone.mp3").use {it.readBytes()}
                val mr=exercise(mp3,SpeechSocketAudio.MP3,false,packetSize=128,packetDelay=12)
                check(mr.firstBeforeEof);lines+="MP3 PASS player_start_ms=${mr.startMs} bytes=${mr.bytes}"
                val pause=exercise(pcm(3000),SpeechSocketAudio.PCM16,true)
                check(pause.pausePreserved);lines+="PAUSE_RESUME PASS"
                pauseBeforeCreation();lines+="EARLY_PAUSE_RESUME PASS"
                cancelWhileWaiting();lines+="CANCEL_WAITING PASS"
                cancelThenReplace();lines+="CANCEL_REPLACE PASS"
            }
            results.putString("stream","VOICE_STREAMING_PASS\n"+lines.joinToString("\n"))
            finish(Activity.RESULT_OK,results)
        } catch(t:Throwable) {
            results.putString("stream","VOICE_STREAMING_FAIL type=${t.javaClass.simpleName}\n"+lines.joinToString("\n"))
            finish(Activity.RESULT_CANCELED,results)
        }
    }
    private data class Receipt(val startMs:Long,val maxBufferingMs:Long,val firstBeforeEof:Boolean,val bytes:Long,val pausePreserved:Boolean,val underruns:Long)
    private suspend fun exercise(audio:ByteArray,format:SpeechSocketAudio,pause:Boolean,
        packetSize:Int=960,packetDelay:Long=10):Receipt = coroutineScope {
        TestServer(audio,packetSize,packetDelay).use {server ->
            val pipe=SpeechAudioPipe();val trace=SpeechPlaybackTrace();val startedAt=System.nanoTime()
            val first=AtomicLong(0);val underruns=AtomicLong(0);var bufferingAt=0L;var maxBuffer=0L;val position=AtomicLong(0)
            val playing=CountDownLatch(1);val decoder=SpeechStreamingPlayer(targetContext,playbackGain=0f)
            val producer=launch(Dispatchers.IO) {SpeechHttpTransport().stream(endpoint(server.url,format),"Synthetic Android voice check",pipe,trace,0){_,_->}}
            val consumer=launch {
                decoder.play(pipe,1f,false,current={isActive},onPlaying={
                    val now=System.nanoTime()
                    if(bufferingAt>0) {maxBuffer=maxOf(maxBuffer,(now-bufferingAt)/1_000_000);bufferingAt=0}
                    playing.countDown()
                },onBuffering={if(first.get()>0 && bufferingAt==0L) bufferingAt=System.nanoTime()},onPositionUs={position.set(it)},onAudioStarted={first.compareAndSet(0,System.nanoTime())},onUnderrun={underruns.incrementAndGet()})
            }
            var pausePreserved=!pause
            try {
                check(withContext(Dispatchers.IO){playing.await(8,TimeUnit.SECONDS)}) {"Decoder did not start"}
                if(pause) {
                    delay(300);decoder.pause();delay(200);val before=position.get();delay(250)
                    pausePreserved=position.get()-before<=100_000
                    decoder.resume()
                }
                withTimeout(15000) {consumer.join();producer.join()}
                check(pipe.receivedBytes()==audio.size.toLong()) {"Audio bytes lost"}
                check(first.get()>0) {"Audio playback head did not advance"}
                Receipt((first.get()-startedAt)/1_000_000,maxBuffer,
                    server.finished.get()>0 && first.get()<server.finished.get(),pipe.receivedBytes(),pausePreserved,underruns.get())
            } finally {consumer.cancel();producer.cancel();decoder.stop();pipe.close()}
        }
    }
    private suspend fun pauseBeforeCreation()=coroutineScope {
        val pipe=SpeechAudioPipe();pipe.begin(SpeechAudioFormat(SpeechSocketAudio.PCM16))
        pipe.writeAudio(pcm(1000));pipe.finish()
        val decoder=SpeechStreamingPlayer(targetContext,playbackGain=0f)
        val buffering=CompletableDeferred<Unit>();val started=AtomicLong(0)
        decoder.pause();decoder.speed(1.25f)
        val consumer=launch {decoder.play(pipe,1f,false,{isActive},{},{buffering.complete(Unit)},
            onAudioStarted={started.incrementAndGet()})}
        try {
            withTimeout(5000) {buffering.await()};delay(400)
            check(started.get()==0L) {"Pause before player creation was lost"}
            decoder.resume();withTimeout(5000) {consumer.join()}
            check(started.get()>0)
        } finally {consumer.cancel();decoder.stop();pipe.close()}
    }
    private suspend fun cancelWhileWaiting()=coroutineScope {
        TestServer(pcm(1000),960,5,initialDelay=2000).use {server ->
            val pipe=SpeechAudioPipe();val decoder=SpeechStreamingPlayer(targetContext,playbackGain=0f)
            val producer=launch(Dispatchers.IO) {SpeechHttpTransport().stream(endpoint(server.url,SpeechSocketAudio.PCM16),"Cancellation",pipe,SpeechPlaybackTrace(),0){_,_->}}
            val consumer=launch {decoder.play(pipe,1f,false,{isActive},{},{})}
            withTimeout(2000) {pipe.format.await()};val start=System.nanoTime()
            producer.cancel();consumer.cancel();decoder.stop();pipe.close()
            withTimeout(2000) {producer.join();consumer.join()}
            check((System.nanoTime()-start)/1_000_000<2000)
        }
    }
    private suspend fun cancelThenReplace()=coroutineScope {
        TestServer(pcm(6000),960,20).use {server ->
            val pipe=SpeechAudioPipe();val decoder=SpeechStreamingPlayer(targetContext,playbackGain=0f)
            val started=CountDownLatch(1)
            val producer=launch(Dispatchers.IO) {SpeechHttpTransport().stream(endpoint(server.url,SpeechSocketAudio.PCM16),"First synthetic",pipe,SpeechPlaybackTrace(),0){_,_->}}
            val consumer=launch {decoder.play(pipe,1f,false,{isActive},{started.countDown()},{})}
            check(withContext(Dispatchers.IO){started.await(8,TimeUnit.SECONDS)})
            consumer.cancel();producer.cancel();decoder.stop();pipe.close()
            withTimeout(2000) {producer.join();consumer.join()}
        }
        val replacement=exercise(pcm(2000),SpeechSocketAudio.PCM16,false)
        check(replacement.firstBeforeEof)
    }
    private fun endpoint(url:String,format:SpeechSocketAudio)=SpeechHttpEndpoint(SpeechEndpointRole.TTS,url,"","","en","",
        SpeechHttpOptions(protocol=SpeechHttpProtocol.CUSTOM_JSON,audioFormat=format,auth=SpeechHttpAuth.NONE))
    private fun pcm(durationMs:Int):ByteArray {
        val samples=durationMs*24;val bytes=ByteArray(samples*2)
        for(i in 0 until samples) {val value=(sin(2*PI*440*i/24000)*1000).toInt();bytes[i*2]=value.toByte();bytes[i*2+1]=(value shr 8).toByte()}
        return bytes
    }
    private fun wav(pcm:ByteArray):ByteArray {
        val out=java.nio.ByteBuffer.allocate(44+pcm.size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        out.put("RIFF".toByteArray());out.putInt(36+pcm.size);out.put("WAVEfmt ".toByteArray());out.putInt(16)
        out.putShort(1);out.putShort(1);out.putInt(24000);out.putInt(48000);out.putShort(2);out.putShort(16)
        out.put("data".toByteArray());out.putInt(pcm.size);out.put(pcm);return out.array()
    }
    private class TestServer(private val bytes:ByteArray,private val packetSize:Int,private val packetDelay:Long,
        private val initialDelay:Long=50):AutoCloseable {
        private val server=ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))
        val url="http://127.0.0.1:${server.localPort}/speech"
        val finished=AtomicLong(0)
        @Volatile private var connection:Socket?=null
        private val worker=Executors.newSingleThreadExecutor()
        init {worker.submit {
            try {server.accept().use {socket ->
                connection=socket;socket.soTimeout=5000
                val input=socket.getInputStream();val header=StringBuilder()
                while(!header.endsWith("\r\n\r\n") && header.length<16384) {val n=input.read();if(n<0) return@submit;header.append(n.toChar())}
                check(header.startsWith("POST "))
                val size=Regex("(?im)^Content-Length: ([0-9]+)").find(header)?.groupValues?.get(1)?.toInt() ?: 0
                repeat(size){check(input.read()>=0)}
                val out=socket.getOutputStream()
                out.write("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nTransfer-Encoding: chunked\r\nConnection: close\r\n\r\n".toByteArray());out.flush()
                Thread.sleep(initialDelay)
                var offset=0
                while(offset<bytes.size) {
                    val n=minOf(packetSize,bytes.size-offset)
                    out.write((n.toString(16)+"\r\n").toByteArray());out.write(bytes,offset,n);out.write("\r\n".toByteArray());out.flush()
                    offset+=n;Thread.sleep(packetDelay)
                }
                out.write("0\r\n\r\n".toByteArray());out.flush();finished.set(System.nanoTime())
            }} catch(_:Exception) {} finally {connection=null}
        }}
        override fun close() {runCatching{connection?.close()};runCatching{server.close()};worker.shutdownNow()}
    }
}
