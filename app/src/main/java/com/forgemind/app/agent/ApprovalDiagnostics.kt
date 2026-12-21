package com.forgemind.app.agent

import com.forgemind.app.data.model.PendingApproval
import com.forgemind.app.agent.codemode.CodeModeAuditEvent
import kotlinx.serialization.json.*

/** Read-only metadata; raw reviewed arguments stay in the owner UI, never in this diagnostic log. */
object ApprovalDiagnostics {
    private val actions=setOf("index","remove","set_enabled","create","update","delete","pause","enable","run_now",
        "list","write","edit","append","move","restore","plan_enable","plan_reset","run","connect","disconnect")
    private val knownKeys=setOf("action","id","document_id","expected_revision","path","source_path","target_path",
        "target_env","scope","enabled","dry_run","force","overwrite","name","title","prompt","content","text",
        "arguments_json","headers","api_key","token","password","client_secret","session_id","server")
    fun safeArguments(raw:String):JsonObject {
        val args=runCatching {Json.parseToJsonElement(raw) as? JsonObject}.getOrNull() ?: return buildJsonObject {}
        return buildJsonObject {
            (args["action"] as? JsonPrimitive)?.contentOrNull?.takeIf {it in actions}?.let {put("action",it)}
            for(key in listOf("dry_run","force","overwrite","enabled")) {
                val v=args[key] as? JsonPrimitive
                if(v?.isString==false) v.booleanOrNull?.let {put(key,it)}
            }
            (args["expected_revision"] as? JsonPrimitive)?.takeIf {!it.isString}?.longOrNull
                ?.takeIf {it in 1..1_000_000_000L}?.let {put("expected_revision",it)}
            (args["target_env"] as? JsonPrimitive)?.contentOrNull
                ?.takeIf {it in setOf("internal","device_storage","saf","termux_ssh")}?.let {put("target_env",it)}
            (args["scope"] as? JsonPrimitive)?.contentOrNull
                ?.takeIf {it in setOf("CHAT","GLOBAL","FOLDER","ASSISTANT","MODEL")}?.let {put("scope",it)}
        }
    }
    fun snapshot(p:PendingApproval, tool:String, nowMs:Long=System.currentTimeMillis()):JsonObject = buildJsonObject {
        put("approval_id",p.id);put("tool",tool)
        put("state",if(p.countdown!=null) "APPROVING" else "WAITING_OWNER")
        put("requested_at_ms",p.requestedAtMs);put("expires_at_ms",p.expiresAtMs)
        put("wait_ms",(nowMs-p.requestedAtMs).coerceAtLeast(0));put("remaining_ms",(p.expiresAtMs-nowMs).coerceAtLeast(0))
        put("arguments",safeArguments(p.editedArguments));put("arguments_redacted",true)
        put("argument_keys",buildJsonArray {
            val args=runCatching {Json.parseToJsonElement(p.editedArguments) as? JsonObject}.getOrNull()
            args?.keys?.filter {it in knownKeys}?.forEach {add(it)}
        })
        put("mutation_started",false);put("retry_safe",false);put("can_remember",p.canRemember)
        put("note","Waiting for the owner; do not duplicate this request. Approval is not proof that the operation completed.")
    }
    fun event(p:PendingApproval,tool:String,state:String,nowMs:Long=System.currentTimeMillis()):CodeModeAuditEvent {
        val error=state in setOf("denied","expired","cancelled","cancelled_for_pause","failed")
        return CodeModeAuditEvent(id="approval:${p.id}:$state",sessionId=p.sessionId,parentExecutionId=p.id,
            callIndex=if(state=="requested") 0 else 1,toolName=tool,category="approval",
            ok=state in setOf("approved","allowed_by_policy"),isError=error,
            errorCode=when(state) {"expired"->"APPROVAL_TIMEOUT";"denied"->"APPROVAL_DENIED";"cancelled","cancelled_for_pause"->"APPROVAL_CANCELLED";else->null},
            durationMs=if(state=="requested") 0 else (nowMs-p.requestedAtMs).coerceAtLeast(0),createdAt=nowMs,
            preview="approval=$state; no tool execution result is asserted",kind="approval",approvalId=p.id,
            approvalStatus=state,requestedAtMs=p.requestedAtMs,expiresAtMs=p.expiresAtMs)
    }
}
