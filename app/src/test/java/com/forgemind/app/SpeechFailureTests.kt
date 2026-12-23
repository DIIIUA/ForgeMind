package com.forgemind.app

import com.forgemind.app.data.model.*
import com.forgemind.app.voice.*
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException

class SpeechFailureTests {
    private fun response(status:Int,body:String) = Response.Builder().request(Request.Builder().url("https://example.invalid").build())
        .protocol(Protocol.HTTP_1_1).code(status).message("synthetic").body(body.toResponseBody("application/json".toMediaType())).build()

    @Test fun unknown429DoesNotInventTheSpecificLimitOrReflectPrivateBody() {
        response(429,"""{"error":{"message":"private text token=secret"}}""").use {
            assertEquals("TTS_HTTP_429",SpeechFailure.http("TTS",it,true))
        }
    }
    @Test fun onlyKnownMachineLimitSourcesAreExposed() {
        val categories=mapOf("openrouter_free_tier_per_minute" to "FREE_RATE",
            "upstream_provider_shared_pool" to "UPSTREAM_CAPACITY","openrouter_in_flight_budget" to "IN_FLIGHT_BUDGET",
            "openrouter_key_limit" to "KEY_LIMIT","openrouter_credits" to "CREDITS")
        for((source,category) in categories) response(429,"""{"error":{"metadata":{"limit_source":"$source"},"message":"private"}}""").use {
            assertEquals("STT_WEBSOCKET_HTTP_429_$category",SpeechFailure.http("STT",it,true,true))
        }
    }
    @Test fun paymentResponseWithoutMetadataDoesNotAssertAnEmptyBalance() {
        response(402,"private upstream prose").use {assertEquals("STT_HTTP_402",SpeechFailure.http("STT",it,true))}
        response(402,"""{"error":{"metadata":{"limit_source":"openrouter_in_flight_budget"}}}""").use {
            assertEquals("TTS_HTTP_402_IN_FLIGHT_BUDGET",SpeechFailure.http("TTS",it,true))
        }
    }
    @Test fun otherProvidersCannotImpersonateOpenRouterLimitMetadata() {
        response(429,"""{"error":{"metadata":{"limit_source":"openrouter_credits"}}}""").use {
            assertEquals("TTS_HTTP_429",SpeechFailure.http("TTS",it,false))
        }
    }
    @Test fun unknownAndMalformedMetadataStaysFinite() {
        for(body in listOf("{","""{"error":{"metadata":{"limit_source":"private-secret-url"}}}""",
            """{"error":{"metadata":{"limit_source":{"value":"secret"}}}}""")) response(429,body).use {
            assertEquals("STT_HTTP_429",SpeechFailure.http("STT",it,true))
        }
    }
    @Test fun missingInworldVoiceIsAnActionableValidationFailureBeforeConnecting() {
        val endpoint=SpeechHttpEndpoint(SpeechEndpointRole.TTS,"https://example.invalid","inworld-test","","ru","",
            SpeechHttpOptions(transport=SpeechTransport.WEBSOCKET,webSocket=SpeechWebSocketOptions.inworldTts()))
        val failure=assertThrows(IOException::class.java) {InworldTtsWire(endpoint,"synthetic")}
        assertEquals("TTS_VOICE_REQUIRED",failure.message)
    }
    @Test fun httpTransportPreservesLimitStatusAndMakesOnlyOneRequest() = runBlocking {
        val server=MockWebServer();server.start()
        val file=File.createTempFile("speech-limit-",".wav")
        try {
            server.enqueue(MockResponse().setResponseCode(429).setBody("private provider body"))
            val endpoint=SpeechHttpEndpoint(SpeechEndpointRole.TTS,server.url("/v1/audio/speech").toString(),"synthetic","a","ru","",SpeechHttpOptions(auth=SpeechHttpAuth.NONE))
            try {SpeechHttpTransport().synthesize(endpoint,"test",file) {_,_ -> };fail("429 accepted as audio")}
            catch(error:IOException) {assertEquals("TTS_HTTP_429",error.message)}
            assertEquals(1,server.requestCount)
        } finally {file.delete();server.shutdown()}
    }
}
