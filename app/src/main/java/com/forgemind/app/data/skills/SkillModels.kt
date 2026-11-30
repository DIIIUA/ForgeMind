package com.forgemind.app.data.skills

import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class SkillCapability(val tool: String,val serverId: String?=null,val serverTool: String?=null) {
    fun key()=if(tool=="mcp_call_tool") "$tool:${serverId.orEmpty()}:${serverTool.orEmpty()}" else tool
}
@Serializable
data class SkillBundle(val version: Int=1,val name: String,val description: String="",val instructions: String="",
    val script: String="",val capabilities: List<SkillCapability> = emptyList(),val resources: Map<String,String> = emptyMap())
@Serializable
data class SkillRecord(val id: String,val bundle: SkillBundle,val digest: String,val source: String,
    val revision: Long=1,val approvedDigest: String?=null,val enabled: Boolean=false,
    val granted: List<SkillCapability> = emptyList(),val updatedAt: Long=System.currentTimeMillis()) {
    val approved: Boolean get()=enabled && approvedDigest==digest && SkillPolicy.digest(bundle)==digest
}
object SkillPolicy {
    val json=Json { encodeDefaults=true;ignoreUnknownKeys=false }
    const val MAX_PACKAGE_BYTES=2*1024*1024
    const val MAX_RECORDS=100
    val deniedTools=setOf("codemode_execute","codemode_search","skill_manage","agent_team","mcp_connect","mcp_read_resource","mcp_list_servers","capabilities_catalog")
    fun digest(bundle: SkillBundle): String {
        val canonical=bundle.copy(capabilities=bundle.capabilities.sortedBy { it.key() },resources=bundle.resources.toSortedMap())
        return MessageDigest.getInstance("SHA-256").digest(json.encodeToString(canonical).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }
    fun safePath(path: String): Boolean = path.isNotBlank() && path.length<=240 && !path.startsWith("/") &&
        !path.contains('\\') && !path.contains(':') && path.split('/').none { it in setOf("",".","..") }
    fun validate(bundle: SkillBundle) {
        require(bundle.version==1 && bundle.name.isNotBlank() && bundle.name.length<=160 && bundle.description.length<=2000)
        require(bundle.instructions.isNotBlank() || bundle.script.isNotBlank()) { "Instructions or script required" }
        require(bundle.capabilities.size<=40 && bundle.capabilities.map { it.key() }.distinct().size==bundle.capabilities.size)
        bundle.capabilities.forEach { cap ->
            require(cap.tool.matches(Regex("[a-z][a-z0-9_]*")) && cap.tool !in deniedTools)
            if(cap.tool=="mcp_call_tool") require(!cap.serverId.isNullOrBlank() && !cap.serverTool.isNullOrBlank() &&
                cap.serverId.length<=128 && !cap.serverId.contains(':') && cap.serverTool.length<=200)
            else require(cap.serverId==null && cap.serverTool==null)
        }
        require(bundle.resources.size<=80 && bundle.resources.keys.all(::safePath))
        require(json.encodeToString(bundle).toByteArray(Charsets.UTF_8).size<=MAX_PACKAGE_BYTES) { "Skill package exceeds 2 MiB" }
    }
    fun validateRecord(record: SkillRecord) {
        validate(record.bundle)
        require(record.id.matches(Regex("[A-Za-z0-9_.-]{1,128}")) && record.revision>0 && record.source.length<=2048)
        require(digest(record.bundle)==record.digest) { "Skill content hash mismatch" }
        require(record.approvedDigest==null || record.approvedDigest==record.digest)
        require(record.granted.all { it in record.bundle.capabilities })
        require(!record.enabled || record.approvedDigest==record.digest)
    }
    fun validateAll(records: List<SkillRecord>) {
        require(records.size<=MAX_RECORDS && records.map { it.id }.distinct().size==records.size)
        records.forEach(::validateRecord)
        require(records.sumOf { json.encodeToString(it).toByteArray(Charsets.UTF_8).size.toLong() }<=8L*1024*1024)
    }
}
