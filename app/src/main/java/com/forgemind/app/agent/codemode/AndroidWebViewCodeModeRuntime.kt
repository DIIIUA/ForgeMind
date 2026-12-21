package com.forgemind.app.agent.codemode

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.Keep
import com.forgemind.app.llm.LlmHttpFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.io.ByteArrayInputStream
import java.util.Collections
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Isolated headless Android WebView V8 sandbox for Cloudflare-style Code Mode.
 * - Zero extra native `.so` binaries (keeps 16 KB ELF alignment & Play compliance).
 * - Zero network/file/storage access (`blockNetworkLoads`, `allowFileAccess=false`,
 *   `shouldInterceptRequest` blocks all non-sandbox URLs, browser network globals stripped).
 * - Fresh WebView per script execution, deterministically destroyed on completion, timeout, or Stop.
 */
class AndroidWebViewCodeModeRuntime(
    private val context: Context
) : CodeModeJsRuntime {

    @Keep
    private class HostJsBridge(
        private val runId: String,
        private val maxCalls: Int,
        private val bridgeScope: CoroutineScope,
        private val dispatcher: CodeModeHostDispatcher,
        private val traceList: MutableList<CodeModeCallTrace>,
        private val onReady: () -> Unit,
        private val onBootstrapError: (String) -> Unit,
        private val onReplyToJs: (callId: String, payloadB64: String) -> Unit,
        private val onFinish: (ok: Boolean, payloadJson: String) -> Unit
    ) {
        private val callCounter = AtomicInteger(0)

        @Keep
        @JavascriptInterface
        fun ready() {
            onReady()
        }

        @Keep
        @JavascriptInterface
        fun bootstrapError(message: String) {
            onBootstrapError(message)
        }

        @Keep
        @JavascriptInterface
        fun invoke(callId: String, target: String, argsB64: String) {
            val idx = callCounter.incrementAndGet()
            bridgeScope.launch(Dispatchers.IO) {
                val t0 = System.currentTimeMillis()
                try {
                    val res = if (idx > maxCalls) {
                        CodeModeDispatchResult(
                            ok = false,
                            text = "Code Mode call limit exceeded (max $maxCalls tool calls per script).",
                            isError = true
                        )
                    } else {
                        try {
                            val argsJson = CodeModeSandboxJs.fromBase64Utf8(argsB64)
                            dispatcher.dispatch(target, argsJson)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (oom: OutOfMemoryError) {
                            Log.e("CodeModeV8", "OutOfMemoryError during Code Mode call '$target'", oom)
                            CodeModeDispatchResult(
                                ok = false,
                                text = "Out of memory while executing '$target'. Free RAM or use a smaller local model/payload.",
                                isError = true
                            )
                        } catch (t: Throwable) {
                            CodeModeDispatchResult(
                                ok = false,
                                text = "Tool bridge error for '$target': ${t.message ?: t::class.java.simpleName}",
                                isError = true
                            )
                        }
                    }
                    val safeText = if (res.text.length > MAX_BRIDGE_REPLY_TEXT_CHARS) {
                        res.text.take(MAX_BRIDGE_REPLY_TEXT_CHARS) + "\n...[truncated for Code Mode memory safety]"
                    } else {
                        res.text
                    }
                    val dur = System.currentTimeMillis() - t0
                    traceList.add(
                        CodeModeCallTrace(
                            index = idx,
                            target = target,
                            ok = res.ok,
                            durationMs = dur,
                            preview = safeText.replace('\n', ' ').take(120)
                        )
                    )
                    val responseJson = res.toBridgeResponseJson(
                        safeText = safeText,
                        maxDiffChars = MAX_BRIDGE_DIFF_CHARS
                    )
                    onReplyToJs(callId, CodeModeSandboxJs.toBase64Utf8(responseJson))
                } catch (ce: CancellationException) {
                    throw ce
                } catch (fatal: Throwable) {
                    Log.e("CodeModeV8", "Fatal error delivering Code Mode reply for '$target'", fatal)
                    val delivered = runCatching {
                        val fallbackJson = if (fatal is OutOfMemoryError) {
                            """{"ok":false,"isError":true,"text":"Out of memory while returning result from Code Mode tool."}"""
                        } else {
                            buildJsonObject {
                                put("ok", JsonPrimitive(false))
                                put("isError", JsonPrimitive(true))
                                put("text", JsonPrimitive("Bridge reply error: ${fatal.message ?: fatal::class.java.simpleName}"))
                            }.toString()
                        }
                        onReplyToJs(callId, CodeModeSandboxJs.toBase64Utf8(fallbackJson))
                    }.isSuccess
                    if (!delivered) {
                        onFinish(
                            false,
                            """{"ok":false,"error":"Code Mode tool bridge failed fatally (${fatal::class.java.simpleName})."}"""
                        )
                    }
                }
            }
        }

        @Keep
        @JavascriptInterface
        fun finish(finishedRunId: String, ok: Boolean, payloadB64: String) {
            if (finishedRunId != runId) return
            val decoded = runCatching { CodeModeSandboxJs.fromBase64Utf8(payloadB64) }
                .getOrElse { """{"ok":false,"error":"Failed to decode JS result payload"}""" }
            onFinish(ok, decoded)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override suspend fun execute(
        code: String,
        serverSlugs: Map<String, String>,
        timeoutMs: Long,
        maxCalls: Int,
        dispatcher: CodeModeHostDispatcher
    ): CodeModeRunResult = execute(code,serverSlugs,timeoutMs,maxCalls,dispatcher,emptyMap())

    @SuppressLint("SetJavaScriptEnabled")
    override suspend fun execute(code:String,serverSlugs:Map<String,String>,timeoutMs:Long,maxCalls:Int,
        dispatcher:CodeModeHostDispatcher,toolBindings:Map<String,String>):CodeModeRunResult {
        val startedMs = System.currentTimeMillis()
        val runId = UUID.randomUUID().toString().replace("-", "").take(16)
        val traceList = Collections.synchronizedList(mutableListOf<CodeModeCallTrace>())
        val bridgeScope = CodeModeBridgeLifecycle.create(kotlinx.coroutines.currentCoroutineContext())
        val pageReady = CompletableDeferred<Unit>()
        val resultDeferred = CompletableDeferred<Pair<Boolean, String>>()
        val webViewRef = java.util.concurrent.atomic.AtomicReference<WebView?>(null)

        val approvalTracker = kotlinx.coroutines.currentCoroutineContext()[CodeModeApprovalTracker]
        try {
            val createdView = withTimeout(15_000L) {
                val view = withContext(Dispatchers.Main) {
                    WebView(context.applicationContext).apply {
                        webViewRef.set(this)
                        settings.apply {
                            javaScriptEnabled = true
                            allowFileAccess = false
                            allowContentAccess = false
                            @Suppress("DEPRECATION")
                            allowFileAccessFromFileURLs = false
                            @Suppress("DEPRECATION")
                            allowUniversalAccessFromFileURLs = false
                            blockNetworkLoads = true
                            blockNetworkImage = true
                            databaseEnabled = false
                            domStorageEnabled = false
                            javaScriptCanOpenWindowsAutomatically = false
                            cacheMode = WebSettings.LOAD_NO_CACHE
                            setSupportMultipleWindows(false)
                        }

                        val bridge = HostJsBridge(
                            runId = runId,
                            maxCalls = maxCalls,
                            bridgeScope = bridgeScope,
                            dispatcher = dispatcher,
                            traceList = traceList,
                            onReady = {
                                if (!pageReady.isCompleted) pageReady.complete(Unit)
                            },
                            onBootstrapError = { msg ->
                                Log.w("CodeModeV8", "Sandbox JS bootstrap error: $msg")
                                if (!pageReady.isCompleted) pageReady.complete(Unit)
                                if (!resultDeferred.isCompleted) {
                                    val errJson = buildJsonObject {
                                        put("ok", JsonPrimitive(false))
                                        put("error", JsonPrimitive("Sandbox JS error: $msg"))
                                    }.toString()
                                    resultDeferred.complete(false to errJson)
                                }
                            },
                            onReplyToJs = { callId, payloadB64 ->
                                val safeId = callId.replace("'", "")
                                val safeB64 = payloadB64.replace("'", "")
                                bridgeScope.launch(Dispatchers.Main) {
                                    runCatching {
                                        this@apply.evaluateJavascript(
                                            "window.__fmResolve && window.__fmResolve('$safeId','$safeB64');",
                                            null
                                        )
                                    }
                                }
                            },
                            onFinish = { ok, payloadJson ->
                                if (!resultDeferred.isCompleted) {
                                    resultDeferred.complete(ok to payloadJson)
                                }
                            }
                        )
                        addJavascriptInterface(bridge, "__fmHost")

                        webChromeClient = object : WebChromeClient() {
                            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                                if (consoleMessage != null) {
                                    Log.d("CodeModeV8", "[${consoleMessage.messageLevel()}] ${consoleMessage.message()} (line ${consoleMessage.lineNumber()})")
                                }
                                return true
                            }
                        }

                        webViewClient = object : WebViewClient() {
                            override fun shouldInterceptRequest(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): WebResourceResponse? {
                                val u = request?.url?.toString().orEmpty()
                                if (u == "about:blank" || u.startsWith("data:")) {
                                    return null
                                }
                                return WebResourceResponse(
                                    "text/plain",
                                    "utf-8",
                                    403,
                                    "Forbidden",
                                    emptyMap(),
                                    ByteArrayInputStream(ByteArray(0))
                                )
                            }

                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): Boolean = true

                            override fun onPageFinished(view: WebView?, url: String?) {
                                view?.evaluateJavascript("typeof window.__fmRunCodeMode") { res ->
                                    if (res?.contains("function") == true && !pageReady.isCompleted) {
                                        pageReady.complete(Unit)
                                    }
                                }
                            }

                            override fun onRenderProcessGone(
                                view: WebView?,
                                detail: RenderProcessGoneDetail?
                            ): Boolean {
                                val didCrash = detail?.didCrash() == true
                                Log.e("CodeModeV8", "Sandbox WebView render process gone (didCrash=$didCrash)")
                                if (!pageReady.isCompleted) pageReady.complete(Unit)
                                if (!resultDeferred.isCompleted) {
                                    val errJson = buildJsonObject {
                                        put("ok", JsonPrimitive(false))
                                        put(
                                            "error",
                                            JsonPrimitive(
                                                if (didCrash) {
                                                    "Code Mode sandbox WebView crashed during execution."
                                                } else {
                                                    "Code Mode sandbox WebView was terminated by Android (likely out of memory)."
                                                }
                                            )
                                        )
                                    }.toString()
                                    resultDeferred.complete(false to errJson)
                                }
                                return true
                            }
                        }

                        onResume()
                        resumeTimers()
                        // Null baseUrl loads cleanly under about:blank even when blockNetworkLoads=true
                        loadDataWithBaseURL(
                            null,
                            CodeModeSandboxJs.buildSandboxHtml(),
                            "text/html",
                            "utf-8",
                            null
                        )
                    }
                }
                pageReady.await()
                view
            }

            val codeB64 = CodeModeSandboxJs.toBase64Utf8(code)
            val slugsB64 = CodeModeSandboxJs.toBase64Utf8(CodeModeSandboxJs.encodeServerSlugs(serverSlugs))
            val bindingsB64 = CodeModeSandboxJs.toBase64Utf8(CodeModeSandboxJs.encodeServerSlugs(toolBindings))
            withContext(Dispatchers.Main) {
                createdView.evaluateJavascript(
                    "window.__fmRunCodeMode('$runId','$codeB64','$slugsB64','$bindingsB64');",
                    null
                )
            }

            val (ok, payloadJson) = if (approvalTracker != null) {
                approvalTracker.awaitWithSeparateBudgets(resultDeferred, timeoutMs)
            } else {
                withTimeout(timeoutMs) { resultDeferred.await() }
            }
            return parseJsPayload(
                ok = ok,
                payloadJson = payloadJson,
                trace = traceList.toList(),
                durationMs = System.currentTimeMillis() - startedMs
            )
        } catch (apTimeout: ApprovalWaitTimeoutException) {
            approvalTracker?.expireAllPending("expired_on_approval_timeout")
            return CodeModeRunResult(
                ok = false,
                errorMessage = apTimeout.message ?: "Code Mode approval wait timed out.",
                trace = traceList.toList(),
                durationMs = System.currentTimeMillis() - startedMs
            )
        } catch (execTimeout: ExecutionBudgetTimeoutException) {
            approvalTracker?.expireAllPending("expired_on_timeout")
            return CodeModeRunResult(
                ok = false,
                errorMessage = execTimeout.message ?: "Code Mode execution timed out after ${timeoutMs / 1000}s.",
                trace = traceList.toList(),
                durationMs = System.currentTimeMillis() - startedMs
            )
        } catch (_: TimeoutCancellationException) {
            // Atomically expire any pending owner approvals BEFORE returning so a late tap can never mutate state.
            approvalTracker?.expireAllPending("expired_on_timeout")
            return CodeModeRunResult(
                ok = false,
                errorMessage = "Code Mode execution timed out after ${timeoutMs / 1000}s.",
                trace = traceList.toList(),
                durationMs = System.currentTimeMillis() - startedMs
            )
        } finally {
            val drained = CodeModeBridgeLifecycle.close(bridgeScope)
            if (!drained) {
                Log.w(
                    "CodeModeV8",
                    "Code Mode bridge still had non-cooperative in-flight work after ${CodeModeBridgeLifecycle.DEFAULT_CLOSE_GRACE_MS}ms; detaching and destroying sandbox WebView"
                )
            }
            val toDestroy = webViewRef.getAndSet(null)
            if (toDestroy != null) {
                withContext(NonCancellable + Dispatchers.Main) {
                    withTimeoutOrNull(WEBVIEW_DESTROY_TIMEOUT_MS) {
                        runCatching {
                            toDestroy.stopLoading()
                            toDestroy.removeJavascriptInterface("__fmHost")
                            toDestroy.loadUrl("about:blank")
                            toDestroy.clearHistory()
                            toDestroy.destroy()
                        }
                    }
                }
            }
        }
    }

    companion object {
        private const val MAX_BRIDGE_REPLY_TEXT_CHARS = 1_500_000
        private const val MAX_BRIDGE_DIFF_CHARS = 250_000
        private const val WEBVIEW_DESTROY_TIMEOUT_MS = 2_000L
    }

    private fun parseJsPayload(
        ok: Boolean,
        payloadJson: String,
        trace: List<CodeModeCallTrace>,
        durationMs: Long
    ): CodeModeRunResult {
        val obj = runCatching { LlmHttpFactory.json.parseToJsonElement(payloadJson).jsonObject }.getOrNull()
            ?: return CodeModeRunResult(
                ok = ok,
                valueJson = if (ok) payloadJson else null,
                errorMessage = if (ok) null else payloadJson,
                trace = trace,
                durationMs = durationMs
            )

        val logs = (obj["logs"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            .orEmpty()
        val isOk = ok && ((obj["ok"] as? JsonPrimitive)?.booleanOrNull ?: ok)

        return if (isOk) {
            val hasValue = (obj["hasValue"] as? JsonPrimitive)?.booleanOrNull ?: true
            val valEl = obj["value"]
            val formattedValue = when {
                !hasValue || valEl == null || valEl is JsonNull -> null
                valEl is JsonPrimitive && valEl.isString -> valEl.content
                else -> valEl.toString()
            }
            CodeModeRunResult(
                ok = true,
                valueJson = formattedValue,
                logs = logs,
                trace = trace,
                durationMs = durationMs
            )
        } else {
            val errMsg = (obj["error"] as? JsonPrimitive)?.contentOrNull ?: "Unknown JavaScript error"
            CodeModeRunResult(
                ok = false,
                errorMessage = errMsg,
                errorDetails=obj["error_details"] as? JsonObject,
                partialResults=(obj["partial_results"] as? JsonArray).orEmpty().mapNotNull {it as? JsonObject},
                logs = logs,
                trace = trace,
                durationMs = durationMs
            )
        }
    }
}
