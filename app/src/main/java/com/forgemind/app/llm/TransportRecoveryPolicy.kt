package com.forgemind.app.llm

import java.io.IOException
import java.security.cert.CertificateException
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.SSLPeerUnverifiedException
import kotlinx.coroutines.*
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** The agent owns reconnects; adapter compatibility repairs and explicit key rotation remain separate. */
class AgentManagedReconnect:AbstractCoroutineContextElement(Key) {
    companion object Key:CoroutineContext.Key<AgentManagedReconnect>
}
class IncompleteStreamException:IOException("Поток прерван до подтверждения завершения ответа")
class ProviderStreamException(message:String,val httpCode:Int?):Exception(message)
class ReconnectBudget {
    var failures:Int=0;private set
    fun reset() {failures=0}
    suspend fun failed(retryAfterMillis:Long?=null):Long? {
        currentCoroutineContext().ensureActive()
        return TransportRecoveryPolicy.reconnectDelayMillis(++failures,retryAfterMillis)
    }
}

object TransportRecoveryPolicy {
    const val MAX_RECONNECTS=3
    const val MAX_AUTO_WAIT_MS=120_000L
    fun transientHttp(code:Int?)=code in setOf(408,429,500,502,503,504,520,524,529)
    fun transientException(error:Throwable):Boolean {
        var e:Throwable?=error;var depth=0
        while(e!=null && depth++<16) {
            if(e is CancellationException || e is CertificateException || e is SSLPeerUnverifiedException) return false
            e=e.cause
        }
        return if(error is ProviderStreamException) transientHttp(error.httpCode) else error is IOException
    }
    fun failure(message:String,error:Throwable)=LlmStreamEvent.Error(message,
        (error as? ProviderStreamException)?.httpCode,transientException(error),incomplete=error is IncompleteStreamException)
    fun providerCode(code:Int?,type:String?):Int? = code?.takeIf {it in 400..599} ?: when(type?.lowercase()) {
        "overloaded_error" -> 529
        "server_error","api_error","internal_server_error" -> 500
        "rate_limit_error","rate_limit_exceeded" -> 429
        "authentication_error","invalid_api_key" -> 401
        "permission_error" -> 403
        "invalid_request_error","invalid_request","model_not_found" -> 400
        "insufficient_quota" -> 402
        else -> null
    }
    /** Retry-After is a minimum, never shortened to the automatic-wait ceiling. */
    fun retryAfterMillis(value:String?,nowMs:Long=System.currentTimeMillis()):Long? {
        val raw=value?.trim()?.takeIf {it.isNotEmpty()} ?: return null
        if(raw.all {it in '0'..'9'}) {
            val seconds=raw.toLongOrNull() ?: return Long.MAX_VALUE
            return if(seconds>Long.MAX_VALUE/1000) Long.MAX_VALUE else seconds*1000
        }
        if(raw.length>128) return null
        for(pattern in listOf("EEE, dd MMM yyyy HH:mm:ss zzz","EEEE, dd-MMM-yy HH:mm:ss zzz","EEE MMM d HH:mm:ss yyyy")) {
            val parser=SimpleDateFormat(pattern,Locale.US).apply {
                isLenient=false;timeZone=TimeZone.getTimeZone("GMT")
                set2DigitYearStart(Date(nowMs-50L*366*24*3600*1000))
            }
            val at=ParsePosition(0);val date=parser.parse(raw,at)
            if(date!=null && at.index==raw.length) return (date.time-nowMs).coerceAtLeast(0)
        }
        return null
    }
    fun reconnectDelayMillis(failedAttempts:Int,retryAfterMillis:Long?=null):Long? {
        if(failedAttempts !in 1..MAX_RECONNECTS) return null
        val wait=maxOf(1000L shl (failedAttempts-1),retryAfterMillis?.coerceAtLeast(0) ?: 0)
        return wait.takeIf {it<=MAX_AUTO_WAIT_MS}
    }
    suspend fun clientMayRetry(attempt:Int,retryAfterMillis:Long?=null):Boolean =
        currentCoroutineContext()[AgentManagedReconnect]==null && attempt in 1..2 &&
            (retryAfterMillis ?: 0)<=MAX_AUTO_WAIT_MS
    suspend fun clientWait(attempt:Int,error:LlmStreamEvent.Error?) {
        val wait=reconnectDelayMillis(attempt,error?.retryAfterMillis) ?: return
        delay(wait)
    }
    /** Cancellable countdown; never reaches the next network attempt after Stop. */
    suspend fun awaitRetry(waitMs:Long,onRemaining:suspend (Int)->Unit={}) {
        require(waitMs in 0..MAX_AUTO_WAIT_MS)
        var left=waitMs
        while(left>0) {
            currentCoroutineContext().ensureActive();onRemaining(((left+999)/1000).toInt())
            val step=minOf(1000,left);delay(step);left-=step
        }
        currentCoroutineContext().ensureActive()
    }
}
