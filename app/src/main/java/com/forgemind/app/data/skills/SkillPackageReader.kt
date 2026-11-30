package com.forgemind.app.data.skills

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Bounded snapshot import only: never executes install scripts or follows Markdown resource URLs. */
object SkillPackageReader {
    fun readBounded(input: InputStream,limit: Int=SkillPolicy.MAX_PACKAGE_BYTES): ByteArray {
        val out=java.io.ByteArrayOutputStream();val buffer=ByteArray(8192)
        while(true) { val n=input.read(buffer);if(n<0) break;require(out.size().toLong()+n<=limit) { "Skill package too large" };out.write(buffer,0,n) }
        return out.toByteArray()
    }
    private fun utf8(bytes: ByteArray): String = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
    fun parse(bytes: ByteArray,fileName: String): SkillBundle {
        require(bytes.size<=SkillPolicy.MAX_PACKAGE_BYTES)
        if(bytes.size>=4 && bytes[0]==0x50.toByte() && bytes[1]==0x4b.toByte()) return zip(bytes)
        val text=utf8(bytes)
        val bundle=if(text.trimStart().startsWith("{")) SkillPolicy.json.decodeFromString<SkillBundle>(text)
            else markdown(text,fileName)
        SkillPolicy.validate(bundle);return bundle
    }
    private fun markdown(text: String,fileName: String): SkillBundle {
        // Frontmatter remains part of the pinned original, not executable configuration.
        val lines=text.lineSequence().toList()
        val front=if(lines.firstOrNull()?.trim()=="---") lines.drop(1).takeWhile { it.trim()!="---" } else emptyList()
        fun field(name: String)=front.firstOrNull { it.startsWith("$name:") }?.substringAfter(':')?.trim()?.trim('\"','\'')
        return SkillBundle(name=field("name")?.takeIf { it.isNotBlank() }
            ?: lines.firstOrNull { it.startsWith("# ") }?.removePrefix("# ")?.trim()
            ?: fileName.substringBeforeLast('.').take(160).ifBlank { "Imported skill" },
            description=field("description").orEmpty(),instructions=text)
    }
    private fun zip(bytes: ByteArray): SkillBundle {
        val entries=linkedMapOf<String,String>();var total=0;var count=0
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while(true) {
                val entry=zip.nextEntry ?: break
                require(++count<=100) { "Too many skill files" }
                val name=entry.name.removeSuffix("/");require(SkillPolicy.safePath(name)) { "Unsafe skill path" }
                if(entry.isDirectory) continue
                require(name !in entries) { "Duplicate skill path" }
                val data=readBounded(zip,SkillPolicy.MAX_PACKAGE_BYTES-total);total+=data.size
                entries[name]=utf8(data)
            }
        }
        val manifests=entries.keys.filter { it.substringAfterLast('/')=="forgemind-skill.json" }
        require(manifests.size<=1) { "Choose one skill, not a repository with several manifests" }
        val bundle=if(manifests.isNotEmpty()) {
            val manifest=manifests.single();val prefix=manifest.substringBeforeLast('/',"").let { if(it.isEmpty()) "" else "$it/" }
            val declared=SkillPolicy.json.decodeFromString<SkillBundle>(entries.getValue(manifest))
            require(entries.keys.all { it.startsWith(prefix) }) { "Archive contains files outside the skill root" }
            val extra=entries.filterKeys { it!=manifest }.mapKeys { it.key.removePrefix(prefix) }
            require(extra.keys.none { it in declared.resources }) { "Duplicate skill resource" }
            declared.copy(resources=declared.resources+extra)
        } else {
            val markdowns=entries.keys.filter { it.substringAfterLast('/')=="SKILL.md" }
            require(markdowns.size==1) { "One SKILL.md or forgemind-skill.json required" }
            val main=markdowns.single();val prefix=main.substringBeforeLast('/',"").let { if(it.isEmpty()) "" else "$it/" }
            require(entries.keys.all { it.startsWith(prefix) }) { "Archive contains files outside the skill root" }
            markdown(entries.getValue(main),"SKILL.md").copy(resources=entries.filterKeys { it!=main }.mapKeys { it.key.removePrefix(prefix) })
        }
        SkillPolicy.validate(bundle);return bundle
    }
    fun normalizedSource(raw: String): String {
        val uri=URI(raw.trim())
        require(uri.scheme=="https" && !uri.host.isNullOrBlank() && uri.userInfo==null && uri.fragment==null && uri.query==null) { "Use an https source URL without credentials or query tokens" }
        val parts=uri.path.orEmpty().trim('/').split('/').mapIndexed { index,part -> if(index==1) part.removeSuffix(".git") else part }
        return if(uri.host.equals("github.com",true) && parts.size>=2) {
            require(parts.all { it.isNotBlank() && it !in setOf(".","..") })
            when {
                parts.size==2 -> "https://raw.githubusercontent.com/${parts[0]}/${parts[1]}/HEAD/SKILL.md"
                parts.size>=5 && parts[2]=="blob" -> "https://raw.githubusercontent.com/${parts[0]}/${parts[1]}/${parts.drop(3).joinToString("/")}"
                else -> error("Use the repository root or a direct file URL; for subfolders choose its SKILL.md or manifest")
            }
        } else uri.toASCIIString()
    }
    internal data class SourceResponse(val status: Int,val bytes: ByteArray=byteArrayOf(),val location: String?=null)
    private val sourceClient by lazy { okhttp3.OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(15,java.util.concurrent.TimeUnit.SECONDS).readTimeout(20,java.util.concurrent.TimeUnit.SECONDS)
        .callTimeout(30,java.util.concurrent.TimeUnit.SECONDS).build() }
    private suspend fun fetchSource(url: String): SourceResponse {
        val call=sourceClient.newCall(okhttp3.Request.Builder().url(url).header("Accept-Encoding","identity").build())
        val cancellation=com.forgemind.app.llm.cancelCallWithCoroutine(call)
        try { return call.execute().use { response ->
            if(response.code in 200..299) {
                val body=response.body ?: error("Empty skill source")
                require(body.contentLength()<=SkillPolicy.MAX_PACKAGE_BYTES) { "Skill package too large" }
                SourceResponse(response.code,body.byteStream().use { readBounded(it) })
            } else SourceResponse(response.code,location=response.header("Location"))
        } } finally { cancellation.dispose() }
    }
    internal suspend fun download(raw: String,fetch: suspend (String)->SourceResponse): Pair<SkillBundle,String> = withContext(Dispatchers.IO) {
        val normalized=normalizedSource(raw)
        val uri=URI(raw.trim());val root=uri.host.equals("github.com",true) && uri.path.trim('/').split('/').size==2
        val candidates=if(root) listOf(normalized.removeSuffix("SKILL.md")+"forgemind-skill.json",normalized) else listOf(normalized)
        for((candidateIndex,candidate) in candidates.withIndex()) {
            var url=candidate;var redirects=0
            while(true) {
                currentCoroutineContext().ensureActive()
                val response=fetch(url)
                if(response.status in 300..399) {
                    check(++redirects<=3) { "Too many skill source redirects" }
                    url=normalizedSource(URI(url).resolve(response.location ?: error("Source redirect missing")).toString())
                } else {
                    if(response.status==404 && candidateIndex<candidates.lastIndex) break
                    require(response.status in 200..299) { "Skill source returned HTTP ${response.status}" }
                    currentCoroutineContext().ensureActive()
                    return@withContext parse(response.bytes,URI(url).path.substringAfterLast('/')) to url
                }
            }
        }
        error("Skill source file not found")
    }
    suspend fun download(raw: String): Pair<SkillBundle,String> = download(raw,::fetchSource)
}
