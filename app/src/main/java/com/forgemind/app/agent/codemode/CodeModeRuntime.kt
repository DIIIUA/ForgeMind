package com.forgemind.app.agent.codemode

import com.forgemind.app.agent.ToolRunOutput
import com.forgemind.app.data.model.ChatAttachment
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import java.util.Base64

data class CodeModeCallTrace(
    val index: Int,
    val target: String,
    val ok: Boolean,
    val durationMs: Long,
    val preview: String = ""
)

data class CodeModeDispatchResult(
    val ok: Boolean,
    val text: String,
    val isError: Boolean,
    val diffText: String? = null,
    val snapshotId: String? = null,
    val mcpServerName: String? = null,
    val outgoingAttachments: List<ChatAttachment> = emptyList(),
    val refreshToolSchemas: Boolean = false,
    val structuredData: JsonObject? = null,
    val errorCode: String? = null,
    val retryable: Boolean? = null,
    val warnings: List<String> = emptyList()
) {
    fun toBridgeResponseJson(safeText: String = text, maxDiffChars: Int = 16_000): String = buildJsonObject {
        put("ok", JsonPrimitive(ok))
        put("isError", JsonPrimitive(isError))
        put("text", JsonPrimitive(safeText))
        diffText?.let { put("diff", JsonPrimitive(it.take(maxDiffChars))) }
        snapshotId?.let { put("snapshotId", JsonPrimitive(it)) }
        mcpServerName?.let { put("mcpServerName", JsonPrimitive(it)) }
        structuredData?.let { put("data", it) }
        errorCode?.let { put("errorCode", JsonPrimitive(it)) }
        retryable?.let { put("retryable", JsonPrimitive(it)) }
        if (warnings.isNotEmpty()) {
            put("warnings", buildJsonArray { warnings.forEach { add(JsonPrimitive(it)) } })
        }
    }.toString()

    companion object {
        fun fromToolOutput(out: ToolRunOutput): CodeModeDispatchResult = CodeModeDispatchResult(
            ok = !out.isError,
            text = out.text,
            isError = out.isError,
            diffText = out.diffText,
            snapshotId = out.snapshotId,
            mcpServerName = out.mcpServerName,
            outgoingAttachments = out.outgoingAttachments,
            refreshToolSchemas = out.refreshToolSchemas,
            structuredData = out.structuredData,
            errorCode = out.errorCode,
            retryable = out.retryable,
            warnings = out.warnings
        )
    }
}

fun interface CodeModeHostDispatcher {
    suspend fun dispatch(target: String, argsJson: String): CodeModeDispatchResult
}

fun interface CodeModeInnerToolInvoker {
    suspend fun invoke(toolName: String, argsJson: String): ToolRunOutput
}

data class CodeModeRunResult(
    val ok: Boolean,
    val valueJson: String? = null,
    val errorMessage: String? = null,
    val logs: List<String> = emptyList(),
    val trace: List<CodeModeCallTrace> = emptyList(),
    val durationMs: Long = 0L,
    val errorDetails:JsonObject? = null,
    val partialResults:List<JsonObject> = emptyList()
)

/**
 * Sandboxed JavaScript execution engine for Cloudflare-style Code Mode.
 * On Android devices this is backed by an isolated, network-disabled headless WebView (V8);
 * in JVM unit tests a lightweight deterministic implementation can be injected.
 */
interface CodeModeJsRuntime {
    suspend fun execute(
        code: String,
        serverSlugs: Map<String, String>,
        timeoutMs: Long,
        maxCalls: Int,
        dispatcher: CodeModeHostDispatcher
    ): CodeModeRunResult
    suspend fun execute(code:String,serverSlugs:Map<String,String>,timeoutMs:Long,maxCalls:Int,
        dispatcher:CodeModeHostDispatcher,toolBindings:Map<String,String>):CodeModeRunResult =
        execute(code,serverSlugs,timeoutMs,maxCalls,dispatcher)
}

object CodeModeSandboxJs {

    fun toBase64Utf8(text: String): String =
        Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))

    fun fromBase64Utf8(b64: String): String =
        String(Base64.getDecoder().decode(b64), Charsets.UTF_8)

    fun toJsSlug(name: String): String {
        val cleaned = name.trim().lowercase()
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
        if (cleaned.isEmpty()) return "server"
        return if (cleaned.first().isDigit()) "s_$cleaned" else cleaned
    }

    /**
     * Minimal blank sandbox document that strips browser network/storage APIs and installs
     * the Base64-safe async bridge (`tools`, `tools.raw`, `mcp`, `call`, `search`, `console`).
     */
    fun buildSandboxHtml(): String = """
<!doctype html>
<html>
<head><meta charset="utf-8"><title>fm-codemode</title></head>
<body>
<script>
(function () {
  "use strict";

  const deny = (name) => function () {
    throw new Error("Direct browser API '" + name + "' is disabled in Code Mode sandbox. Use tools.* or mcp.* instead.");
  };
  try { window.fetch = deny("fetch"); } catch (_) {}
  try { window.XMLHttpRequest = deny("XMLHttpRequest"); } catch (_) {}
  try { window.WebSocket = deny("WebSocket"); } catch (_) {}
  try { window.EventSource = deny("EventSource"); } catch (_) {}
  try { window.open = deny("window.open"); } catch (_) {}
  try { window.alert = deny("alert"); } catch (_) {}
  try { window.confirm = deny("confirm"); } catch (_) {}
  try { window.prompt = deny("prompt"); } catch (_) {}
  try { window.Worker = deny("Worker"); } catch (_) {}
  try { window.SharedWorker = deny("SharedWorker"); } catch (_) {}
  try { window.BroadcastChannel = deny("BroadcastChannel"); } catch (_) {}
  try {
    if (navigator && typeof navigator.sendBeacon === "function") {
      Object.defineProperty(navigator, "sendBeacon", { value: deny("navigator.sendBeacon"), configurable: false });
    }
  } catch (_) {}

  const utf8ToB64 = (str) => {
    const bytes = new TextEncoder().encode(String(str));
    let bin = "";
    const chunk = 0x8000;
    for (let i = 0; i < bytes.length; i += chunk) {
      bin += String.fromCharCode.apply(null, bytes.subarray(i, i + chunk));
    }
    return btoa(bin);
  };

  const b64ToUtf8 = (b64) => {
    const bin = atob(String(b64 || ""));
    const bytes = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
    return new TextDecoder("utf-8").decode(bytes);
  };

  const pending = Object.create(null);
  let callSeq = 0;

  window.__fmResolve = function (callId, payloadB64) {
    const entry = pending[callId];
    if (!entry) return;
    delete pending[callId];
    try {
      const parsed = JSON.parse(b64ToUtf8(payloadB64));
      entry.resolve(parsed);
    } catch (err) {
      entry.reject(new Error("Bridge decode error: " + String(err)));
    }
  };

  function hostInvoke(target, argsObj) {
    return new Promise((resolve, reject) => {
      const id = "c_" + (++callSeq);
      pending[id] = { resolve, reject };
      let argsJson = "{}";
      try {
        argsJson = JSON.stringify(argsObj == null ? {} : argsObj);
      } catch (e) {
        delete pending[id];
        reject(new Error("Failed to serialize arguments for '" + target + "': " + String(e)));
        return;
      }
      try {
        window.__fmHost.invoke(id, String(target), utf8ToB64(argsJson));
      } catch (e) {
        delete pending[id];
        reject(new Error("Host bridge invoke failed: " + String(e)));
      }
    });
  }

  function smartParseText(text) {
    if (typeof text !== "string") return text;
    const trimmed = text.trim();
    if ((trimmed.startsWith("{") && trimmed.endsWith("}")) ||
        (trimmed.startsWith("[") && trimmed.endsWith("]"))) {
      try { return JSON.parse(trimmed); } catch (_) {}
    }
    return text;
  }

  function makeSlug(name) {
    const s = String(name || "").trim().toLowerCase().replace(/[^a-z0-9]+/g, "_").replace(/^_+|_+$/g, "");
    if (!s) return "server";
    return /^[0-9]/.test(s) ? ("s_" + s) : s;
  }

  function safeStringify(val) {
    if (val === undefined) return "undefined";
    if (typeof val === "string") return val;
    try { return JSON.stringify(val); } catch (_) { return String(val); }
  }

  window.__fmRunCodeMode = async function (runId, codeB64, slugsB64, bindingsB64) {
    const logs = [];
    let invocationSequence = 0;
    let lastOutput = null;
    const partialResults=[];
    const unwrap = res => {
      const data=res && res.data;
      // A file_read metadata object contains no file contents. Preserve its documented text result;
      // the stable raw envelope exposes metadata alongside text, without loss or boxed-string tricks.
      if(data && typeof data.server_id === "string" && data.phase && data.result !== undefined) return data.result;
      if(data && (Array.isArray(data.servers) || typeof data.dry_run === "boolean"))
        return Object.assign({text:res.text},data);
      return smartParseText(res && res.text);
    };
    const failure = (res, tool) => {
      const code=res && res.errorCode || "TOOL_FAILED";
      const callIndex=res && res.call_index || null;
      const error=new Error("["+code+"; tool="+tool+(callIndex!==null?"; call_index="+callIndex:"")+"] "+(res && res.text || ("Tool failed: "+tool)));
      error.name="ToolError";error.tool=tool;error.code=res && res.errorCode || "TOOL_FAILED";
      error.retryable=!!(res && res.retryable);error.retriable=error.retryable;
      error.phase=res && res.data && res.data.phase || "tool";error.result=res;
      error.call_index=res && res.call_index || null;
      return error;
    };
    const invoke = async (target, args) => {
      const index = ++invocationSequence;
      try {
        const result = await hostInvoke(target, args);
        if(result && result.tool===undefined) result.tool=target;
        if(result && result.code===undefined) result.code=result.errorCode || (result.ok ? null : "TOOL_FAILED");
        if(result && result.retryable===undefined) result.retryable=false;
        if(result) {
          result.call_index=index;
          if(!result.ok && result.message===undefined) result.message=result.text || "Tool failed";
        }
        if(partialResults.length<40) partialResults.push({index,target,ok:!!(result&&result.ok),code:result&&result.errorCode||null,
          text:String(result&&result.text||"").slice(0,1000),preview_truncated:String(result&&result.text||"").length>1000});
        if (!lastOutput || index >= lastOutput.index) {
          lastOutput = { index, target, result };
        }
        return result;
      } catch (error) {
        if (!lastOutput || index >= lastOutput.index) {
          lastOutput = { index, target, result: { ok: false, text: String(error) } };
        }
        error.tool=target;error.code=error.code||"BRIDGE_FAILURE";error.retryable=false;error.phase="bridge";error.call_index=index;
        throw error;
      }
    };
    const pushLog = (level, args) => {
      if (logs.length >= 200) return;
      const line = (level ? ("[" + level + "] ") : "") +
        Array.prototype.map.call(args, safeStringify).join(" ");
      logs.push(line.length > 2000 ? line.slice(0, 2000) + "...[truncated]" : line);
    };
    const sandboxConsole = {
      log: function () { pushLog("", arguments); },
      info: function () { pushLog("INFO", arguments); },
      warn: function () { pushLog("WARN", arguments); },
      error: function () { pushLog("ERROR", arguments); },
      debug: function () { pushLog("DEBUG", arguments); }
    };

    const serverMap = Object.create(null);
    try {
      const initial = JSON.parse(b64ToUtf8(slugsB64));
      if (initial && typeof initial === "object") {
        for (const k of Object.keys(initial)) serverMap[k] = initial[k];
      }
    } catch (_) {}

    const invokeArguments = function (namedTarget, positionalTarget, args) {
      if (args.length === 0) return invoke(namedTarget, {});
      const first = args[0];
      if (args.length === 1 && first !== null && typeof first === "object" && !Array.isArray(first))
        return invoke(namedTarget, first);
      return invoke(positionalTarget, args);
    };
    const rawToolsProxy = new Proxy(Object.create(null), {
      get: function (_target, prop) {
        if (typeof prop !== "string" || prop === "then") return undefined;
        return async function (...args) {
          const res = await invokeArguments("tool:" + prop, "tool-pos:" + prop, args);
          if (res && res.data === undefined && typeof res.text === "string") {
            const parsed = smartParseText(res.text);
            if (parsed !== res.text && parsed !== null && typeof parsed === "object") {
              res.data = parsed;
            }
          }
          return res;
        };
      }
    });

    const toolsProxy = new Proxy(Object.create(null), {
      get: function (_target, prop) {
        if (prop === "raw") return rawToolsProxy;
        if (typeof prop !== "string" || prop === "then") return undefined;
        return async function (...args) {
          const res = await invokeArguments("tool:" + prop, "tool-pos:" + prop, args);
          if (!res || !res.ok) {
            throw failure(res,prop);
          }
          return unwrap(res);
        };
      }
    });

    const mcpHelpers = {
      servers: async function (opts) {
        const res = await invoke("tool:mcp_list_servers", opts || {});
        if (!res || !res.ok) throw failure(res,"mcp_list_servers");
        const data=unwrap(res);return data && Array.isArray(data.servers) ? data.servers : data;
      },
      tools: async function (server, query) {
        const args = (typeof server === "object" && server !== null)
          ? server
          : { server: server || "", query: query || "" };
        const res = await invoke("codemode:mcp_tools", args);
        if (!res || !res.ok) throw failure(res,"mcp.tools");
        return unwrap(res);
      },
      connect: async function (nameOrOpts, url, transport, headers) {
        let payload;
        if (typeof nameOrOpts === "object" && nameOrOpts !== null) {
          payload = Object.assign({}, nameOrOpts);
          if (payload.headers && typeof payload.headers === "object" && !payload.headers_json) {
            payload.headers_json = JSON.stringify(payload.headers);
            delete payload.headers;
          }
        } else {
          payload = { name: String(nameOrOpts || "remote_mcp"), url: String(url || "") };
          if (transport) payload.transport = String(transport);
          if (headers) payload.headers_json = typeof headers === "string" ? headers : JSON.stringify(headers);
        }
        const res = await invoke("tool:mcp_connect", payload);
        if (!res || !res.ok) throw failure(res,"mcp_connect");
        if (payload.name) {
          serverMap[makeSlug(payload.name)] = payload.name;
        }
        return smartParseText(res.text);
      },
      call: async function (server, toolName, ...args) {
        const resolvedServer = serverMap[server] || server;
        const res = await invokeArguments("mcp_call:" + resolvedServer + ":" + toolName, "mcp_call_pos:" + resolvedServer + ":" + toolName, args);
        if (!res || !res.ok) throw failure(res,"mcp:"+resolvedServer+":"+toolName);
        return unwrap(res);
      },
      readResource: async function (server, uri) {
        const resolvedServer = serverMap[server] || server;
        const res = await invoke("tool:mcp_read_resource", { server: resolvedServer, uri: uri });
        if (!res || !res.ok) throw failure(res,"mcp_read_resource");
        return smartParseText(res.text);
      }
    };

    const mcpProxy = new Proxy(mcpHelpers, {
      get: function (target, prop) {
        if (prop in target) return target[prop];
        if (typeof prop !== "string" || prop === "then") return undefined;
        const resolvedServer = serverMap[prop] || prop;
        return new Proxy(Object.create(null), {
          get: function (_t, toolProp) {
            if (typeof toolProp !== "string" || toolProp === "then") return undefined;
            return async function (...args) {
              const res = await invokeArguments("mcp_call:" + resolvedServer + ":" + toolProp, "mcp_call_pos:" + resolvedServer + ":" + toolProp, args);
              if (!res || !res.ok) {
                throw failure(res,"mcp:"+resolvedServer+":"+toolProp);
              }
              return unwrap(res);
            };
          }
        });
      }
    });

    const callFn = async function (name, ...args) {
      const s = String(name || "").trim();
      if (s.startsWith("mcp:")) {
        const rest = s.slice(4);
        const idx = rest.indexOf(":");
        if (idx <= 0) throw new Error("Expected 'mcp:<server>:<tool>' format, got: " + s);
        return await mcpHelpers.call(rest.slice(0, idx), rest.slice(idx + 1), ...args);
      }
      return await toolsProxy[s](...args);
    };

    const searchFn = async function (opts) {
      const payload = Object.assign({format:"json"},(typeof opts === "string") ? {query:opts} : (opts || {}));
      const res = await invoke("codemode:search", payload);
      if (!res || !res.ok) throw failure(res,"codemode_search");
      return smartParseText(res.text);
    };

    const scopeNames = ["tools", "mcp", "call", "search", "console", "functions"];
    const scopeValues = [toolsProxy, mcpProxy, callFn, searchFn, sandboxConsole, toolsProxy];
    try {
      const bindings = bindingsB64 ? JSON.parse(b64ToUtf8(bindingsB64)) : {};
      for (const alias of Object.keys(bindings)) {
        if (!/^[A-Za-z_][A-Za-z0-9_]*${'$'}/.test(alias) || scopeNames.includes(alias) || alias in window) continue;
        const canonical = bindings[alias];
        scopeNames.push(alias);scopeValues.push((...args) => toolsProxy[canonical](...args));
      }
    } catch (_) {}
    let userCodeStarted = false;
    try {
      const userCode = b64ToUtf8(codeB64).trim();
      const AsyncFunction = Object.getPrototypeOf(async function () {}).constructor;
      let result;

      const looksLikeFunctionExpr =
        /^async\s*(\(|[A-Za-z_${'$'}][\w${'$'}]*\s*=>|function\b)/.test(userCode) ||
        /^function\b/.test(userCode) ||
        /^\(\s*[\w${'$'},\s=]*\)\s*=>/.test(userCode);

      let invokedAsFn = false;
      if (looksLikeFunctionExpr) {
        let candidate;
        const exprCandidate = userCode.replace(/;+\s*${'$'}/, "");
        try {
          const factory = new Function(...scopeNames, "return (" + exprCandidate + ");");
          candidate = factory(...scopeValues);
        } catch (_) { /* Only expression parsing can fall back to a script body. */ }
        if (typeof candidate === "function") {
          invokedAsFn = true;
          // Runtime failures propagate; never reinterpret/re-run a function after it started tools.
          userCodeStarted = true;
          result = await candidate();
        }
      }

      if (!invokedAsFn) {
        const bodyFn = new AsyncFunction(...scopeNames, userCode);
        userCodeStarted = true;
        result = await bodyFn(...scopeValues);
      }

      if (result === undefined && logs.length === 0 && lastOutput) {
        const returned = lastOutput.result;
        result = {
          source:"automatic_last_call", generated_by_script:false,
          automatic_output: "The script had no return or console output; showing the last invoked bridge result. This does not mean the tool returned undefined.",
          target: lastOutput.target,
          ok: !!(returned && returned.ok),
          result: returned && returned.ok ? smartParseText(returned.text) : { error: returned && returned.text }
        };
      }
      const seenRefs = new WeakSet();
      const safeReplacer = function (_k, v) {
        if (typeof v === "bigint") return v.toString();
        if (v && typeof v === "object") {
          if (seenRefs.has(v)) return "[Circular]";
          seenRefs.add(v);
        }
        return v;
      };
      const payload = JSON.stringify({
        ok: true,
        value: result === undefined ? null : result,
        hasValue: result !== undefined,
        logs: logs
      }, safeReplacer);
      window.__fmHost.finish(String(runId), true, utf8ToB64(payload));
    } catch (err) {
      let msg = (err && err.stack) ? String(err.stack) : String(err);
      const conflict = err && err.name === "SyntaxError" &&
        /Identifier ['"]([^'"]+)['"] has already been declared/.exec(String(err.message));
      const reservedBinding = !userCodeStarted && conflict && scopeNames.includes(conflict[1]);
      if (reservedBinding) {
        msg = "Code Mode already provides '" + conflict[1] + "'. Choose another local variable name (for example serverTools). No tool call was dispatched by this script.\n" + msg;
      }
      const payload = JSON.stringify({
        ok: false,
        error: msg,
        error_details:{tool:err && err.tool || null,code:reservedBinding ? "RESERVED_BINDING" : err && err.code || "JAVASCRIPT_ERROR",retryable:!!(err&&err.retryable),phase:err&&err.phase||"script",call_index:err&&err.call_index||null},
        partial_results:partialResults,
        logs: logs
      });
      window.__fmHost.finish(String(runId), false, utf8ToB64(payload));
    }
  };

  window.addEventListener("error", function (ev) {
    try {
      if (window.__fmHost && window.__fmHost.bootstrapError) {
        window.__fmHost.bootstrapError(String((ev && ev.message) || ev));
      }
    } catch (_) {}
  });

  try {
    if (window.__fmHost && window.__fmHost.ready) {
      window.__fmHost.ready();
    }
  } catch (_) {}
})();
</script>
</body>
</html>
""".trimIndent()

    fun encodeServerSlugs(slugs: Map<String, String>): String =
        buildJsonObject {
            for ((k, v) in slugs) put(k, JsonPrimitive(v))
        }.toString()
}
