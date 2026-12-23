package com.forgemind.app.bridge

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import com.forgemind.app.data.db.FileSnapshotDao
import com.forgemind.app.data.db.FileSnapshotEntity
import com.forgemind.app.data.model.AttachmentKind
import com.forgemind.app.data.model.ChatAttachment
import com.forgemind.app.data.model.WorkspaceEnvType
import com.forgemind.app.data.model.WorkspaceFileItem
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.SftpException
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.URLDecoder
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

data class WriteOrEditResult(
    val message: String,
    val diffText: String,
    val snapshotId: String? = null,
    val newSha256: String? = null
)

data class FolderImportResult(
    val folderName: String,
    val attachments: List<ChatAttachment>,
    val skippedCount: Int = 0
)

class WorkspaceManager(
    private val context: Context,
    private val termuxBridge: TermuxBridge,
    private val snapshotDao: FileSnapshotDao
) {
    val workspacesRoot: File by lazy {
        File(context.filesDir, "workspaces").apply {
            mkdirs()
            val def = File(this, "default")
            if (!def.exists()) {
                def.mkdirs()
                File(def, "README.md").writeText(
                    "# ForgeMind Workspace\n\nLocal project sandbox. The AI agent, code editor, embedded terminal, and Web Preview share access to these files.\n"
                )
            }
        }
    }

    val chatFilesDir: File by lazy {
        File(context.filesDir, "chat_files").apply { mkdirs() }
    }

    @Volatile
    var safRootUri: Uri? = null

    @Volatile
    var deviceStorageRootOverride: File? = null

    fun getDeviceStorageRoot(): File {
        deviceStorageRootOverride?.let { return it.apply { mkdirs() } }
        val ext = runCatching { Environment.getExternalStorageDirectory() }.getOrNull()
        return if (ext != null && ext.path.isNotBlank()) ext else File("/storage/emulated/0")
    }

    fun hasFullDeviceStorageAccess(): Boolean {
        if (deviceStorageRootOverride != null) return true
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            true
        }
    }

    fun getInternalProjectDir(projectName: String = "default"): File {
        val safe = projectName.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "default" }
        return File(workspacesRoot, safe).apply { mkdirs() }
    }

    fun tempRootDir(internalProject: String = "default"): File =
        File(getInternalProjectDir(internalProject), TEMP_ROOT_REL).apply { mkdirs() }

    fun tempBrowserDir(internalProject: String = "default"): File =
        File(getInternalProjectDir(internalProject), TEMP_BROWSER_REL).apply { mkdirs() }

    fun tempScrapedDir(internalProject: String = "default"): File =
        File(getInternalProjectDir(internalProject), TEMP_SCRAPED_REL).apply { mkdirs() }

    fun tempImagesDir(internalProject: String = "default"): File =
        File(getInternalProjectDir(internalProject), TEMP_IMAGES_REL).apply { mkdirs() }

    fun tempDownloadsDir(internalProject: String = "default"): File =
        File(getInternalProjectDir(internalProject), TEMP_DOWNLOADS_REL).apply { mkdirs() }

    fun tempExportsDir(internalProject: String = "default"): File =
        File(getInternalProjectDir(internalProject), TEMP_EXPORTS_REL).apply { mkdirs() }

    fun termuxPackagesFile(internalProject: String = "default"): File =
        File(tempRootDir(internalProject), TEMP_TERMUX_PACKAGES_NAME)

    private fun readFileCreatedAtMillis(file: File): Long {
        val modified = file.lastModified()
        return runCatching {
            val attrs = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
            val created = attrs.creationTime().toMillis()
            if (created > 0L) created else modified
        }.getOrDefault(modified)
    }

    suspend fun listFiles(
        env: WorkspaceEnvType,
        path: String = "",
        internalProject: String = "default",
        sshServer: String? = null
    ): Result<List<WorkspaceFileItem>> = withContext(Dispatchers.IO) {
        runCatching {
            if (env == WorkspaceEnvType.TERMUX_SSH && termuxBridge.usesRemoteBridge(sshServer) && termuxBridge.remote.available()) {
                val result = mutableListOf<WorkspaceFileItem>()
                var offset = 0
                do {
                    val page = termuxBridge.remote.files("list", termuxBridge.remotePath(path, sshServer), offset = offset)
                    @Suppress("DEPRECATION") val rows = page.getParcelableArrayList<android.os.Bundle>("entries").orEmpty()
                    result += rows.map {
                        val mod = it.getLong("modified")
                        val created = it.getLong("created", mod).takeIf { c -> c > 0L } ?: mod
                        WorkspaceFileItem(
                            name = it.getString("name")!!,
                            path = it.getString("path")!!,
                            isDirectory = it.getBoolean("directory"),
                            sizeBytes = it.getLong("size"),
                            lastModified = mod,
                            envType = env,
                            createdAt = created
                        )
                    }
                    offset = page.getInt("nextOffset", -1)
                } while (offset >= 0)
                return@runCatching result
            }
            if (env == WorkspaceEnvType.TERMUX_SSH && termuxBridge.usesSharedTerminal(sshServer)) {
                val dir = directTermuxFile(path)
                check(dir.isDirectory) { "Folder not found: $path" }
                return@runCatching (dir.listFiles() ?: error("Cannot read $path"))
                    .sortedWith(compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase() })
                    .map {
                        WorkspaceFileItem(
                            name = it.name,
                            path = it.absolutePath,
                            isDirectory = it.isDirectory,
                            sizeBytes = if (it.isFile) it.length() else 0L,
                            lastModified = it.lastModified(),
                            envType = env,
                            createdAt = readFileCreatedAtMillis(it)
                        )
                    }
            }
            when (env) {
                WorkspaceEnvType.INTERNAL -> {
                    val root = getInternalProjectDir(internalProject)
                    val target = resolveSafeInternal(root, path)
                    if (!target.exists()) error("Folder not found: $path")
                    if (!target.isDirectory) error("Path is a file, not a folder: $path")
                    val baseCanon = root.canonicalFile
                    (target.listFiles() ?: emptyArray())
                        .sortedWith(compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase() })
                        .map { f ->
                            val rel = f.canonicalFile.relativeTo(baseCanon).invariantSeparatorsPath
                            WorkspaceFileItem(
                                name = f.name,
                                path = rel,
                                isDirectory = f.isDirectory,
                                sizeBytes = if (f.isFile) f.length() else 0L,
                                lastModified = f.lastModified(),
                                envType = env,
                                createdAt = readFileCreatedAtMillis(f)
                            )
                        }
                }
                WorkspaceEnvType.DEVICE_STORAGE -> {
                    val root = getDeviceStorageRoot()
                    val target = resolveSafeDeviceStorage(path)
                    if (!target.exists()) {
                        if (!hasFullDeviceStorageAccess()) {
                            error("Full Phone Storage access is required. Tap 'Grant Access' above.")
                        }
                        error("Folder not found in Phone Storage: $path")
                    }
                    if (!target.isDirectory) error("Path is a file, not a folder: $path")
                    val rawChildren = target.listFiles()
                    if (rawChildren == null && !hasFullDeviceStorageAccess()) {
                        error("Full Phone Storage access is required. Tap 'Grant Access' above.")
                    }
                    val baseCanon = root.canonicalFile
                    (rawChildren ?: emptyArray())
                        .sortedWith(compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase() })
                        .map { f ->
                            val rel = f.canonicalFile.relativeTo(baseCanon).invariantSeparatorsPath
                            WorkspaceFileItem(
                                name = f.name,
                                path = rel,
                                isDirectory = f.isDirectory,
                                sizeBytes = if (f.isFile) f.length() else 0L,
                                lastModified = f.lastModified(),
                                envType = env,
                                createdAt = readFileCreatedAtMillis(f)
                            )
                        }
                }
                WorkspaceEnvType.TERMUX_SSH -> {
                    termuxBridge.withSftp(sshServer) { sftp, baseDir ->
                        val remoteDir = resolveRemotePath(baseDir, path)
                        @Suppress("UNCHECKED_CAST")
                        val entries = sftp.ls(escapeSftpGlob(remoteDir)) as List<ChannelSftp.LsEntry>
                        entries.filter { it.filename != "." && it.filename != ".." }
                            .map { e ->
                                val full = if (remoteDir == "/") "/${e.filename}" else "$remoteDir/${e.filename}"
                                val resolvedAttrs = if (e.attrs.isLink) {
                                    runCatching { sftp.stat(full) }.getOrNull() ?: e.attrs
                                } else {
                                    e.attrs
                                }
                                val mod = resolvedAttrs.mTime * 1000L
                                WorkspaceFileItem(
                                    name = e.filename,
                                    path = full,
                                    isDirectory = resolvedAttrs.isDir,
                                    sizeBytes = resolvedAttrs.size,
                                    lastModified = mod,
                                    envType = env,
                                    createdAt = mod
                                )
                            }
                            .sortedWith(compareByDescending<WorkspaceFileItem> { it.isDirectory }
                                .thenBy { it.name.lowercase() })
                    }
                }
                WorkspaceEnvType.SAF -> {
                    val normPath = normalizeSafPath(path)
                    val dirDoc = resolveSafDocument(normPath, createDirs = false)
                        ?: error("No SAF folder selected or path not found: $path")
                    if (!dirDoc.isDirectory) error("Path is not a directory: $path")
                    listSafChildrenFast(dirDoc, normPath, env)
                }
            }
        }
    }

    suspend fun searchFiles(
        env: WorkspaceEnvType,
        query: String,
        internalProject: String = "default",
        maxResults: Int = 80,
        sshServer: String? = null
    ): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val q = query.trim().lowercase()
            when (env) {
                WorkspaceEnvType.INTERNAL -> {
                    val root = getInternalProjectDir(internalProject)
                    val baseCanon = root.canonicalFile
                    root.walkTopDown()
                        .filter { it.isFile && !it.path.contains("${File.separator}.git${File.separator}") }
                        .map { it.canonicalFile.relativeTo(baseCanon).invariantSeparatorsPath }
                        .filter { q.isEmpty() || it.lowercase().contains(q) }
                        .take(maxResults)
                        .toList()
                }
                WorkspaceEnvType.DEVICE_STORAGE -> {
                    val root = getDeviceStorageRoot()
                    val baseCanon = root.canonicalFile
                    root.walkTopDown()
                        .maxDepth(5)
                        .onEnter { dir ->
                            dir.name != ".git" && dir.name != "node_modules" &&
                                !(dir.parentFile?.canonicalFile == baseCanon && dir.name == "Android")
                        }
                        .filter { it.isFile }
                        .map { it.canonicalFile.relativeTo(baseCanon).invariantSeparatorsPath }
                        .filter { q.isEmpty() || it.lowercase().contains(q) }
                        .take(maxResults)
                        .toList()
                }
                WorkspaceEnvType.TERMUX_SSH -> {
                    val cmd = "find . -maxdepth 6 -not -path '*/.git/*' -not -path '*/node_modules/*' " +
                        (if (q.isNotBlank()) "-iname ${TermuxBridge.shellSingleQuote("*$query*")}" else "") +
                        " | head -n $maxResults"
                    val res = termuxBridge.runCommand(cmd, timeoutSeconds = 15, serverHint = sshServer)
                    if (res.error != null) error(res.error)
                    res.stdout.lines().map { it.trim() }.filter { it.isNotBlank() }
                }
                WorkspaceEnvType.SAF -> {
                    val root = safRootUri?.let { DocumentFile.fromTreeUri(context, it) }
                        ?: error("No SAF folder selected")
                    val matches = mutableListOf<String>()
                    fun walk(doc: DocumentFile, prefix: String) {
                        if (matches.size >= maxResults) return
                        for (child in doc.listFiles()) {
                            val name = child.name ?: continue
                            if (name == ".git" || name == "node_modules") continue
                            val rel = if (prefix.isEmpty()) name else "$prefix/$name"
                            if (child.isDirectory) {
                                walk(child, rel)
                            } else if (q.isEmpty() || rel.lowercase().contains(q)) {
                                matches += rel
                                if (matches.size >= maxResults) return
                            }
                        }
                    }
                    walk(root, "")
                    matches
                }
            }
        }
    }

    data class CodebaseSearchPage(
        val text: String,
        val matchCount: Int,
        val offset: Int,
        val maxResults: Int,
        val hasMore: Boolean,
        val nextCursor: Int?
    )

    suspend fun searchCodebase(
        env: WorkspaceEnvType,
        query: String,
        internalProject: String = "default",
        maxMatches: Int = 60,
        sshServer: String? = null,
        contextLines: Int = 0,
        subPath: String? = null,
        glob: String? = null,
        exclude: List<String> = emptyList(),
        cursor: Int = 0
    ): Result<String> = searchCodebasePaged(
        env = env,
        query = query,
        internalProject = internalProject,
        maxMatches = maxMatches,
        sshServer = sshServer,
        contextLines = contextLines,
        subPath = subPath,
        glob = glob,
        exclude = exclude,
        cursor = cursor
    ).map { it.text }

    suspend fun searchCodebasePaged(
        env: WorkspaceEnvType,
        query: String,
        internalProject: String = "default",
        maxMatches: Int = 60,
        sshServer: String? = null,
        contextLines: Int = 0,
        subPath: String? = null,
        glob: String? = null,
        exclude: List<String> = emptyList(),
        cursor: Int = 0
    ): Result<CodebaseSearchPage> = withContext(Dispatchers.IO) {
        runCatching {
            if (query.isBlank()) error("Search query cannot be empty")
            val boundedLimit = maxMatches.coerceIn(1, 200)
            val skip = cursor.coerceAtLeast(0)
            val collectCap = skip + boundedLimit + 1
            val globRegexes = parseGlobPatterns(glob)
            val excludeRegexes = parseGlobPatterns(exclude.joinToString(","))
            val excludeDirNames = buildSet {
                add(".git")
                add("node_modules")
                add("build")
                exclude.forEach { raw ->
                    val clean = raw.trim().trim('/').removePrefix("**/").removeSuffix("/**")
                    if (clean.isNotEmpty() && '*' !in clean && '?' !in clean && '/' !in clean) add(clean)
                }
            }
            fun pathMatchesFilters(rel: String, fileName: String): Boolean {
                val normRel = rel.replace('\\', '/').trimStart('/')
                if (excludeRegexes.any { it.matches(normRel) || it.matches(fileName) }) return false
                if (globRegexes.isNotEmpty() && globRegexes.none { it.matches(normRel) || it.matches(fileName) }) return false
                return true
            }

            when (env) {
                WorkspaceEnvType.INTERNAL, WorkspaceEnvType.DEVICE_STORAGE -> {
                    val baseRoot = if (env == WorkspaceEnvType.DEVICE_STORAGE) {
                        getDeviceStorageRoot()
                    } else {
                        getInternalProjectDir(internalProject)
                    }
                    val baseCanon = baseRoot.canonicalFile
                    val cleanSub = subPath?.trim()?.takeIf { it.isNotEmpty() && it != "." && it != "/" }
                    val scanTarget = if (cleanSub != null) {
                        if (env == WorkspaceEnvType.DEVICE_STORAGE) {
                            resolveSafeDeviceStorage(cleanSub)
                        } else {
                            resolveSafeInternal(baseRoot, cleanSub)
                        }
                    } else {
                        baseRoot
                    }
                    if (!scanTarget.exists()) error("Search path not found: '${cleanSub.orEmpty()}'")

                    val candidateFiles = if (scanTarget.isFile) {
                        listOf(scanTarget)
                    } else {
                        scanTarget.walkTopDown()
                            .maxDepth(if (env == WorkspaceEnvType.DEVICE_STORAGE) 6 else Int.MAX_VALUE)
                            .onEnter { dir ->
                                dir.name !in excludeDirNames &&
                                    !(env == WorkspaceEnvType.DEVICE_STORAGE && dir.parentFile?.canonicalFile == baseCanon && dir.name == "Android")
                            }
                            .filter { it.isFile && it.length() < 2 * 1024 * 1024 && !isLikelyBinary(it.name) }
                            .toList()
                            .sortedBy { it.canonicalFile.relativeTo(baseCanon).invariantSeparatorsPath }
                    }

                    val allCollected = mutableListOf<String>()
                    for (file in candidateFiles) {
                        if (allCollected.size >= collectCap) break
                        val rel = file.canonicalFile.relativeTo(baseCanon).invariantSeparatorsPath
                        if (!pathMatchesFilters(rel, file.name)) continue
                        runCatching {
                            if (contextLines > 0) {
                                val all = file.readLines()
                                all.forEachIndexed { idx, line ->
                                    if (allCollected.size < collectCap && line.contains(query, ignoreCase = true)) {
                                        val from = (idx - contextLines).coerceAtLeast(0)
                                        val to = (idx + contextLines).coerceAtMost(all.lastIndex)
                                        allCollected += (from..to).joinToString("\n") { i ->
                                            "$rel:${i + 1}${if (i == idx) ">" else " "} ${all[i].take(200)}"
                                        } + "\n--"
                                    }
                                }
                            } else {
                                file.bufferedReader().useLines { seq ->
                                    seq.forEachIndexed { idx, line ->
                                        if (allCollected.size < collectCap && line.contains(query, ignoreCase = true)) {
                                            allCollected += "$rel:${idx + 1}: ${line.trim().take(180)}"
                                        }
                                    }
                                }
                            }
                        }
                    }
                    val pageHits = allCollected.drop(skip).take(boundedLimit)
                    val hasMore = allCollected.size > skip + pageHits.size
                    val nextCur = if (hasMore) skip + pageHits.size else null
                    val body = if (pageHits.isEmpty()) {
                        "No matches found for '$query'."
                    } else {
                        buildString {
                            append(pageHits.joinToString("\n"))
                            if (nextCur != null) {
                                append("\n[more matches available; continue with cursor=$nextCur]")
                            }
                        }
                    }
                    CodebaseSearchPage(body, pageHits.size, skip, boundedLimit, hasMore, nextCur)
                }
                WorkspaceEnvType.TERMUX_SSH -> {
                    val ctxFlag = if (contextLines > 0) "-C ${contextLines.coerceAtMost(20)} " else ""
                    val includeFlags = glob?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
                        ?.joinToString(" ") { "--include=${TermuxBridge.shellSingleQuote(it)}" }
                        ?.takeIf { it.isNotEmpty() }?.let { "$it " } ?: ""
                    val excludeFlags = excludeDirNames.joinToString(" ") { "--exclude-dir=${TermuxBridge.shellSingleQuote(it)}" }
                    val targetArg = subPath?.trim()?.takeIf { it.isNotEmpty() }?.let { TermuxBridge.shellSingleQuote(it) } ?: "."
                    val totalTake = skip + boundedLimit + 1
                    val cmd = "grep -rnIi $ctxFlag$includeFlags$excludeFlags " +
                        "${TermuxBridge.shellSingleQuote(query)} $targetArg | head -n $totalTake"
                    val res = termuxBridge.runCommand(cmd, timeoutSeconds = 20, serverHint = sshServer)
                    if (res.error != null) error(res.error)
                    val lines = res.stdout.lineSequence().filter { it.isNotEmpty() }.toList()
                    val pageHits = lines.drop(skip).take(boundedLimit)
                    val hasMore = lines.size > skip + pageHits.size
                    val nextCur = if (hasMore) skip + pageHits.size else null
                    val body = if (pageHits.isEmpty()) {
                        "No matches found for '$query'."
                    } else {
                        buildString {
                            append(pageHits.joinToString("\n"))
                            if (nextCur != null) append("\n[more matches available; continue with cursor=$nextCur]")
                        }
                    }
                    CodebaseSearchPage(body, pageHits.size, skip, boundedLimit, hasMore, nextCur)
                }
                WorkspaceEnvType.SAF -> {
                    val cleanSub = subPath?.trim()?.trim('/')?.takeIf { it.isNotEmpty() }
                    val files = searchFiles(WorkspaceEnvType.SAF, "", internalProject, 240).getOrThrow()
                        .sorted()
                        .filter { rel ->
                            (cleanSub == null || rel == cleanSub || rel.startsWith("$cleanSub/")) &&
                                pathMatchesFilters(rel, rel.substringAfterLast('/'))
                        }
                    val allCollected = mutableListOf<String>()
                    for (rel in files) {
                        if (allCollected.size >= collectCap) break
                        if (isLikelyBinary(rel)) continue
                        val text = readRawBytes(WorkspaceEnvType.SAF, rel, internalProject).getOrNull()
                            ?.toString(Charsets.UTF_8) ?: continue
                        text.lines().forEachIndexed { idx, line ->
                            if (allCollected.size < collectCap && line.contains(query, ignoreCase = true)) {
                                allCollected += "$rel:${idx + 1}: ${line.trim().take(180)}"
                            }
                        }
                    }
                    val pageHits = allCollected.drop(skip).take(boundedLimit)
                    val hasMore = allCollected.size > skip + pageHits.size
                    val nextCur = if (hasMore) skip + pageHits.size else null
                    val body = if (pageHits.isEmpty()) {
                        "No matches found for '$query'."
                    } else {
                        buildString {
                            append(pageHits.joinToString("\n"))
                            if (nextCur != null) append("\n[more matches available; continue with cursor=$nextCur]")
                        }
                    }
                    CodebaseSearchPage(body, pageHits.size, skip, boundedLimit, hasMore, nextCur)
                }
            }
        }
    }

    private fun parseGlobPatterns(raw: String?): List<Regex> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split(',', ';')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { pattern ->
                val norm = pattern.replace('\\', '/')
                val regexStr = buildString {
                    append("^")
                    var i = 0
                    while (i < norm.length) {
                        when {
                            norm.startsWith("**/", i) -> {
                                append("(?:.*/)?")
                                i += 3
                            }
                            norm.startsWith("**", i) -> {
                                append(".*")
                                i += 2
                            }
                            norm[i] == '*' -> {
                                append("[^/]*")
                                i++
                            }
                            norm[i] == '?' -> {
                                append("[^/]")
                                i++
                            }
                            else -> {
                                append(Regex.escape(norm[i].toString()))
                                i++
                            }
                        }
                    }
                    append("$")
                }
                Regex(regexStr, RegexOption.IGNORE_CASE)
            }
    }

    data class PdfReadProvenance(
        val extractionMethod: String = "pdfbox_text_layer",
        val textLayerPresent: Boolean,
        val ocrUsed: Boolean = false,
        val pageCount: Int,
        val emptyPages: Int = 0,
        val warning: String? = null
    )

    data class FileReadPage(
        val text: String,
        val path: String,
        val sizeBytes: Long,
        val sha256: String,
        val totalLines: Int,
        val offsetLine: Int,
        val endLine: Int,
        val returnedLines: Int,
        val hasMore: Boolean,
        val nextOffsetLine: Int?,
        val truncatedByCharBudget: Boolean,
        val lineTruncated: Boolean = false,
        val pdfProvenance: PdfReadProvenance? = null
    )

    suspend fun readFile(
        env: WorkspaceEnvType,
        path: String,
        offsetLine: Int = 1,
        limitLines: Int = 300,
        internalProject: String = "default",
        sshServer: String? = null
    ): Result<String> = readFilePaged(
        env = env,
        path = path,
        offsetLine = offsetLine,
        limitLines = limitLines,
        maxChars = 60_000,
        internalProject = internalProject,
        sshServer = sshServer
    ).map { it.text }

    suspend fun readFilePaged(
        env: WorkspaceEnvType,
        path: String,
        offsetLine: Int = 1,
        limitLines: Int = 300,
        maxChars: Int = 24_000,
        internalProject: String = "default",
        sshServer: String? = null
    ): Result<FileReadPage> = withContext(Dispatchers.IO) {
        runCatching {
            val bytes = readRawBytes(env, path, internalProject, sshServer).getOrThrow()
            val sha = sha256Hex(bytes)
            if (path.lowercase().endsWith(".pdf")) {
                val (pdfText, prov) = extractPdfDetailed(bytes, path)
                val pdfLines = splitLogicalLines(pdfText)
                return@runCatching FileReadPage(
                    text = pdfText,
                    path = path,
                    sizeBytes = bytes.size.toLong(),
                    sha256 = sha,
                    totalLines = pdfLines.size,
                    offsetLine = if (pdfLines.isEmpty()) 0 else 1,
                    endLine = pdfLines.size,
                    returnedLines = pdfLines.size,
                    hasMore = false,
                    nextOffsetLine = null,
                    truncatedByCharBudget = false,
                    pdfProvenance = prov
                )
            }
            if (isLikelyBinary(path) || looksBinaryBytes(bytes)) {
                error("File '$path' is binary (${bytes.size} bytes). Use send_file_to_chat or a specialized tool.")
            }
            val text = bytes.toString(Charsets.UTF_8)
            val lines = splitLogicalLines(text)
            if (lines.isEmpty()) {
                return@runCatching FileReadPage(
                    text = "File: $path (lines 0..0 of 0)",
                    path = path,
                    sizeBytes = bytes.size.toLong(),
                    sha256 = sha,
                    totalLines = 0,
                    offsetLine = 0,
                    endLine = 0,
                    returnedLines = 0,
                    hasMore = false,
                    nextOffsetLine = null,
                    truncatedByCharBudget = false
                )
            }
            val start = (offsetLine - 1).coerceAtLeast(0)
            if (start >= lines.size) {
                return@runCatching FileReadPage(
                    text = "File '$path' has ${lines.size} lines, offset $offsetLine is out of bounds.",
                    path = path,
                    sizeBytes = bytes.size.toLong(),
                    sha256 = sha,
                    totalLines = lines.size,
                    offsetLine = offsetLine,
                    endLine = lines.size,
                    returnedLines = 0,
                    hasMore = false,
                    nextOffsetLine = null,
                    truncatedByCharBudget = false
                )
            }
            val hardEnd = (start + limitLines.coerceIn(1, 1500)).coerceAtMost(lines.size)
            val budget = maxChars.coerceIn(500, 60_000)
            val outLines = ArrayList<String>(hardEnd - start)
            var usedChars = 0
            var end = start
            var truncatedByBudget = false
            var lineTruncated = false
            for (i in start until hardEnd) {
                val formatted = "${i + 1}| ${lines[i]}"
                val addLen = formatted.length + if (outLines.isEmpty()) 0 else 1
                if (outLines.isNotEmpty() && usedChars + addLen > budget) {
                    truncatedByBudget = true
                    break
                }
                if (outLines.isEmpty() && formatted.length > budget) {
                    outLines += formatted.take(budget)
                    usedChars = budget
                    end = i + 1
                    truncatedByBudget = true
                    lineTruncated = true
                    break
                }
                outLines += formatted
                usedChars += addLen
                end = i + 1
            }
            val hasMore = end < lines.size
            val nextOff = if (hasMore) end + 1 else null
            val body = buildString {
                append("File: $path (lines ${start + 1}..$end of ${lines.size})")
                if (outLines.isNotEmpty()) {
                    append('\n')
                    append(outLines.joinToString("\n"))
                }
                if (lineTruncated) {
                    append("\n[line ${start + 1} truncated at $budget chars; increase max_chars if needed]")
                }
                if (nextOff != null) {
                    if (truncatedByBudget) {
                        append("\n[page capped at $budget chars; continue with offset_line=$nextOff]")
                    } else {
                        append("\n[more lines available; continue with offset_line=$nextOff]")
                    }
                }
            }
            FileReadPage(
                text = body,
                path = path,
                sizeBytes = bytes.size.toLong(),
                sha256 = sha,
                totalLines = lines.size,
                offsetLine = start + 1,
                endLine = end,
                returnedLines = (end - start).coerceAtLeast(0),
                hasMore = hasMore,
                nextOffsetLine = nextOff,
                truncatedByCharBudget = truncatedByBudget,
                lineTruncated = lineTruncated
            )
        }
    }

    suspend fun readRawText(
        env: WorkspaceEnvType,
        path: String,
        internalProject: String = "default",
        sshServer: String? = null
    ): Result<String> = runCatching {
        readRawBytes(env, path, internalProject, sshServer).getOrThrow().toString(Charsets.UTF_8)
    }

    /**
     * Create a ZIP archive in the internal workspace from a source file or folder.
     * If [archivePath] is blank, the archive is created next to the source as `<name>.zip`.
     */
    suspend fun createZipArchive(
        sourcePath: String,
        archivePath: String = "",
        internalProject: String = "default"
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val root = getInternalProjectDir(internalProject)
            val src = resolveSafeInternal(root, sourcePath)
            if (!src.exists()) error("Not found: $sourcePath")
            val defaultName = (if (src.isDirectory) src.name else src.nameWithoutExtension) + ".zip"
            val requestedName = archivePath.ifBlank { defaultName }.let {
                if (it.lowercase().endsWith(".zip")) it else "$it.zip"
            }
            val dstFile = resolveSafeInternal(root, requestedName)
            val count = ArchiveUtils.createZip(listOf(src), dstFile).getOrThrow()
            "Created archive '${dstFile.name}' (${dstFile.length()} bytes, files: $count) from '$sourcePath'."
        }
    }

    /** Extract a ZIP archive from the internal workspace into a target folder (default: folder named after the archive). */
    suspend fun extractZipArchive(
        archivePath: String,
        targetDirPath: String = "",
        internalProject: String = "default"
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val root = getInternalProjectDir(internalProject)
            val zip = resolveSafeInternal(root, archivePath)
            if (!zip.exists() || zip.isDirectory) error("Archive not found: $archivePath")
            val defaultTarget = zip.nameWithoutExtension.ifBlank { "extracted" }
            val target = resolveSafeInternal(root, targetDirPath.ifBlank { defaultTarget })
            if (!target.isDirectory && target.exists()) error("Target path is not a folder: $targetDirPath")
            val usedTarget = targetDirPath.ifBlank { defaultTarget }
            val count = ArchiveUtils.extractZip(zip, target).getOrThrow()
            val top = target.listFiles()?.take(12)?.joinToString(", ") { it.name }.orEmpty()
            "Extracted archive '${zip.name}' to '$usedTarget' (files: $count). Top items: $top"
        }
    }

    suspend fun readRawBytes(
        env: WorkspaceEnvType,
        path: String,
        internalProject: String = "default",
        sshServer: String? = null,
        maxBytes: Int? = null
    ): Result<ByteArray> = withContext(Dispatchers.IO) {
        fun read(input: java.io.InputStream): ByteArray = if (maxBytes == null) input.readBytes()
            else com.forgemind.app.data.knowledge.KnowledgeSourceStore.readBounded(input, maxBytes)
        runCatching {
            if (env == WorkspaceEnvType.TERMUX_SSH && termuxBridge.usesRemoteBridge(sshServer) && termuxBridge.remote.available()) {
                return@runCatching android.os.ParcelFileDescriptor.AutoCloseInputStream(
                    termuxBridge.remote.file(termuxBridge.remotePath(path, sshServer), "r")).use { read(it) }
            }
            if (env == WorkspaceEnvType.TERMUX_SSH && termuxBridge.usesSharedTerminal(sshServer)) return@runCatching directTermuxFile(path).inputStream().use { read(it) }
            when (env) {
                WorkspaceEnvType.INTERNAL -> {
                    val root = getInternalProjectDir(internalProject)
                    val target = resolveInternalReadFile(root, path)
                    if (!target.exists() || !target.isFile) error("File not found: $path")
                    target.inputStream().use { read(it) }
                }
                WorkspaceEnvType.DEVICE_STORAGE -> {
                    val target = resolveSafeDeviceStorage(path)
                    if (!target.exists() || !target.isFile) error("File not found in Phone Storage: $path")
                    target.inputStream().use { read(it) }
                }
                WorkspaceEnvType.TERMUX_SSH -> {
                    termuxBridge.withSftp(sshServer) { sftp, baseDir ->
                        val remote = resolveRemotePath(baseDir, path)
                        val out = object : ByteArrayOutputStream() {
                            override fun write(bytes: ByteArray, offset: Int, count: Int) {
                                require(maxBytes == null || size().toLong() + count <= maxBytes) { "Source is too large" }
                                super.write(bytes, offset, count)
                            }
                            override fun write(value: Int) {
                                require(maxBytes == null || size() < maxBytes) { "Source is too large" }
                                super.write(value)
                            }
                        }
                        sftp.get(escapeSftpGlob(remote), out)
                        out.toByteArray()
                    }
                }
                WorkspaceEnvType.SAF -> {
                    val normPath = normalizeSafPath(path)
                    val doc = resolveSafDocument(normPath, createDirs = false)
                        ?: error("SAF file not found: $path")
                    context.contentResolver.openInputStream(doc.uri)?.use { read(it) }
                        ?: error("Failed to open SAF stream for $path")
                }
            }
        }
    }

    suspend fun writeFile(
        env: WorkspaceEnvType,
        path: String,
        content: String,
        sessionId: String? = null,
        messageId: String? = null,
        saveSnapshot: Boolean = true,
        internalProject: String = "default",
        sshServer: String? = null,
        dryRun: Boolean = false,
        expectedSha256: String? = null
    ): Result<WriteOrEditResult> = withContext(Dispatchers.IO) {
        runCatching {
            if (env == WorkspaceEnvType.INTERNAL) resolveSafeInternal(getInternalProjectDir(internalProject), path)
            val prevBytes = readRawBytes(env, path, internalProject, sshServer).getOrNull()
            val existed = prevBytes != null
            verifyExpectedSha256(path, prevBytes, expectedSha256, operation = "writing")
            val prevText = if (prevBytes != null && !looksBinaryBytes(prevBytes)) {
                prevBytes.toString(Charsets.UTF_8)
            } else null
            if (dryRun) {
                return@runCatching WriteOrEditResult(
                    message = "DRY RUN: nothing written. '$path' would be ${if (existed) "overwritten" else "created"} (${content.toByteArray(Charsets.UTF_8).size} bytes). Review the diff, then call again without dry_run.",
                    diffText = DiffUtils.generateUnifiedDiff(path, prevText, content),
                    snapshotId = null
                )
            }

            val newBytes = content.toByteArray(Charsets.UTF_8)
            writeRawBytes(env, path, newBytes, internalProject, sshServer).getOrThrow()

            val diff = DiffUtils.generateUnifiedDiff(path, prevText, content)
            var snapId: String? = null
            if (saveSnapshot && sessionId != null && messageId != null) {
                snapId = UUID.randomUUID().toString()
                snapshotDao.upsert(
                    com.forgemind.app.data.db.SqliteRowBounds.sanitizeSnapshot(
                        FileSnapshotEntity(
                            id = snapId,
                            sessionId = sessionId,
                            messageId = messageId,
                            envType = encodeSnapshotEnv(env, sshServer),
                            filePath = path,
                            fileExistedBefore = existed,
                            previousContent = prevText,
                            newContent = content,
                            diffPreview = diff
                        )
                    )
                )
            }
            WriteOrEditResult(
                message = "File '$path' ${if (existed) "updated" else "created"} (${content.length} chars).",
                diffText = diff,
                snapshotId = snapId,
                newSha256 = sha256Hex(newBytes)
            )
        }
    }

    suspend fun editFile(
        env: WorkspaceEnvType,
        path: String,
        oldString: String,
        newString: String,
        sessionId: String? = null,
        messageId: String? = null,
        saveSnapshot: Boolean = true,
        internalProject: String = "default",
        sshServer: String? = null,
        dryRun: Boolean = false,
        expectedSha256: String? = null
    ): Result<WriteOrEditResult> = withContext(Dispatchers.IO) {
        runCatching {
            if (env == WorkspaceEnvType.INTERNAL) resolveSafeInternal(getInternalProjectDir(internalProject), path)
            val currentBytes = readRawBytes(env, path, internalProject, sshServer).getOrThrow()
            val currentSha = sha256Hex(currentBytes)
            if (!expectedSha256.isNullOrBlank() && !expectedSha256.trim().equals(currentSha, ignoreCase = true)) {
                error("'$path' changed since you read it: sha256 is now $currentSha, expected ${expectedSha256.trim()}. Re-read the file before editing.")
            }
            val current = currentBytes.toString(Charsets.UTF_8)
            val match = TolerantEdit.apply(current, oldString, newString, path)
            val updated = match.updated
            if (dryRun) {
                return@runCatching WriteOrEditResult(
                    message = "DRY RUN: nothing written to '$path'." + match.note + " Review the diff, then call again without dry_run.",
                    diffText = DiffUtils.generateUnifiedDiff(path, current, updated),
                    snapshotId = null
                )
            }
            val newBytes = updated.toByteArray(Charsets.UTF_8)
            writeRawBytes(env, path, newBytes, internalProject, sshServer).getOrThrow()
            val diff = DiffUtils.generateUnifiedDiff(path, current, updated)
            var snapId: String? = null
            if (saveSnapshot && sessionId != null && messageId != null) {
                snapId = UUID.randomUUID().toString()
                snapshotDao.upsert(
                    com.forgemind.app.data.db.SqliteRowBounds.sanitizeSnapshot(
                        FileSnapshotEntity(
                            id = snapId,
                            sessionId = sessionId,
                            messageId = messageId,
                            envType = encodeSnapshotEnv(env, sshServer),
                            filePath = path,
                            fileExistedBefore = true,
                            previousContent = current,
                            newContent = updated,
                            diffPreview = diff
                        )
                    )
                )
            }
            WriteOrEditResult(
                message = "Edit applied to '$path'." + match.note,
                diffText = diff,
                snapshotId = snapId,
                newSha256 = sha256Hex(newBytes)
            )
        }
    }

    fun sha256Hex(bytes: ByteArray): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun verifyExpectedSha256(
        path: String,
        currentBytes: ByteArray?,
        expectedSha256: String?,
        operation: String
    ) {
        val exp = expectedSha256?.trim()?.takeIf { it.isNotEmpty() } ?: return
        if (exp.equals("absent", ignoreCase = true) || exp.equals("none", ignoreCase = true)) {
            if (currentBytes != null) {
                error("'$path' already exists (expected absent, current sha256=${sha256Hex(currentBytes)}). Re-read before $operation.")
            }
            return
        }
        val bytes = currentBytes
            ?: error("'$path' does not exist; expected sha256 $exp before $operation.")
        val currentSha = sha256Hex(bytes)
        if (!exp.equals(currentSha, ignoreCase = true)) {
            error("'$path' changed since you read it: sha256 is now $currentSha, expected $exp. Re-read the file before $operation.")
        }
    }

    class SnapshotNotFoundException(val snapshotId: String) : IllegalStateException("Snapshot not found: $snapshotId")

    class SnapshotRestoreConflictException(
        val snapshotId: String,
        val filePath: String,
        val currentSha256: String?,
        val expectedSha256: String?,
        val diffPreview: String,
        message: String
    ) : IllegalStateException(message)

    /** Applies a unified diff to one file (file_patch). Optional optimistic lock on the current SHA-256. */
    suspend fun patchFile(
        env: WorkspaceEnvType,
        path: String,
        unifiedDiff: String,
        expectedSha256: String? = null,
        dryRun: Boolean = false,
        sessionId: String? = null,
        messageId: String? = null,
        saveSnapshot: Boolean = true,
        internalProject: String = "default",
        sshServer: String? = null
    ): Result<WriteOrEditResult> = withContext(Dispatchers.IO) {
        runCatching {
            if (env == WorkspaceEnvType.INTERNAL) resolveSafeInternal(getInternalProjectDir(internalProject), path)
            val currentBytes = readRawBytes(env, path, internalProject, sshServer).getOrNull()
                ?: error("'$path' does not exist. To create a new file use file_write.")
            if (looksBinaryBytes(currentBytes)) error("'$path' looks binary; file_patch works on text files only.")
            val currentSha = sha256Hex(currentBytes)
            if (!expectedSha256.isNullOrBlank() && !expectedSha256.trim().equals(currentSha, ignoreCase = true)) {
                error("'$path' changed since you read it: sha256 is now $currentSha, expected ${expectedSha256.trim()}. Re-read the file and rebuild the patch.")
            }
            val current = currentBytes.toString(Charsets.UTF_8)
            val applied = UnifiedPatch.apply(current, unifiedDiff)
            val diff = DiffUtils.generateUnifiedDiff(path, current, applied.text)
            val noteText = if (applied.notes.isEmpty()) "" else " Notes: " + applied.notes.joinToString("; ") + "."
            if (dryRun) {
                return@runCatching WriteOrEditResult(
                    message = "DRY RUN: ${applied.hunks} hunk(s) would apply cleanly to '$path'.$noteText Call again without dry_run to write.",
                    diffText = diff,
                    snapshotId = null
                )
            }
            val newBytes = applied.text.toByteArray(Charsets.UTF_8)
            writeRawBytes(env, path, newBytes, internalProject, sshServer).getOrThrow()
            var snapId: String? = null
            if (saveSnapshot && sessionId != null && messageId != null) {
                snapId = UUID.randomUUID().toString()
                snapshotDao.upsert(
                    com.forgemind.app.data.db.SqliteRowBounds.sanitizeSnapshot(
                        FileSnapshotEntity(
                            id = snapId,
                            sessionId = sessionId,
                            messageId = messageId,
                            envType = encodeSnapshotEnv(env, sshServer),
                            filePath = path,
                            fileExistedBefore = true,
                            previousContent = current,
                            newContent = applied.text,
                            diffPreview = diff
                        )
                    )
                )
            }
            val newSha = sha256Hex(newBytes)
            WriteOrEditResult(
                message = "Patched '$path': ${applied.hunks} hunk(s), new sha256 $newSha.$noteText",
                diffText = diff,
                snapshotId = snapId,
                newSha256 = newSha
            )
        }
    }

    /** Appends text to a file, creating it (and parent folders) when missing (file_append). */
    suspend fun appendFile(
        env: WorkspaceEnvType,
        path: String,
        text: String,
        ensureNewline: Boolean = true,
        internalProject: String = "default",
        sshServer: String? = null,
        sessionId: String? = null,
        messageId: String? = null,
        saveSnapshot: Boolean = false,
        expectedSha256: String? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            if (env == WorkspaceEnvType.INTERNAL) resolveSafeInternal(getInternalProjectDir(internalProject), path)
            val prevBytes = readRawBytes(env, path, internalProject, sshServer).getOrNull()
            val existed = prevBytes != null
            verifyExpectedSha256(path, prevBytes, expectedSha256, operation = "appending")
            val prev = prevBytes ?: ByteArray(0)
            if (prev.isNotEmpty() && looksBinaryBytes(prev)) error("'$path' looks binary; file_append works on text files only.")
            val needsBreak = ensureNewline && prev.isNotEmpty() && prev.last() != '\n'.code.toByte()
            val addedText = (if (needsBreak) "\n" else "") + text
            val add = addedText.toByteArray(Charsets.UTF_8)
            val combined = prev + add
            writeRawBytes(env, path, combined, internalProject, sshServer).getOrThrow()
            if (saveSnapshot && sessionId != null && messageId != null) {
                val prevText = if (existed) prev.toString(Charsets.UTF_8) else null
                val newText = combined.toString(Charsets.UTF_8)
                val diff = DiffUtils.generateUnifiedDiff(path, prevText, newText)
                snapshotDao.upsert(
                    com.forgemind.app.data.db.SqliteRowBounds.sanitizeSnapshot(
                        FileSnapshotEntity(
                            id = UUID.randomUUID().toString(),
                            sessionId = sessionId,
                            messageId = messageId,
                            envType = encodeSnapshotEnv(env, sshServer),
                            filePath = path,
                            fileExistedBefore = existed,
                            previousContent = prevText,
                            newContent = newText,
                            diffPreview = diff
                        )
                    )
                )
            }
            "Appended ${add.size} bytes to '$path'${if (!existed) " (created)" else ""}; size now ${combined.size} bytes."
        }
    }

    /** System notification posted on behalf of the agent (notify_user tool). Returns false without permission. */
    fun postAgentNotification(title: String, text: String, level: String): Boolean {
        val nm = context.getSystemService(android.content.Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager ?: return false
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) return false
        val l10n = com.forgemind.app.i18n.LocaleHelper.wrapContext(context)
        val channelId = "forgemind_agent_messages"
        if (android.os.Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(channelId) == null) {
            nm.createNotificationChannel(
                android.app.NotificationChannel(
                    channelId,
                    l10n.getString(com.forgemind.app.R.string.notif_channel_agent_messages),
                    android.app.NotificationManager.IMPORTANCE_DEFAULT
                )
            )
        }
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
        val pi = launch?.let {
            android.app.PendingIntent.getActivity(context, 7101, it, android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val heading = title.ifBlank {
            when (level) {
                "success" -> l10n.getString(com.forgemind.app.R.string.notif_agent_done)
                "warning" -> l10n.getString(com.forgemind.app.R.string.notif_agent_attention)
                "error" -> l10n.getString(com.forgemind.app.R.string.notif_agent_error)
                else -> l10n.getString(com.forgemind.app.R.string.notif_agent_default)
            }
        }
        val n = androidx.core.app.NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(heading)
            .setContentText(text)
            .setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .apply { if (pi != null) setContentIntent(pi) }
            .build()
        nm.notify((System.currentTimeMillis() % 100000).toInt() + 7200, n)
        return true
    }

    suspend fun snapshotDeletesTermux(snapshotId: String): Boolean {
        val snapshot = snapshotDao.getById(snapshotId) ?: return false
        val (env, _) = decodeSnapshotEnv(snapshot.envType)
        return com.forgemind.app.agent.TermuxDeleteApproval.snapshot(
            env,
            snapshot.fileExistedBefore,
            snapshot.previousContent != null
        )
    }

    suspend fun getSnapshotById(snapshotId: String): FileSnapshotEntity? = withContext(Dispatchers.IO) {
        snapshotDao.getById(snapshotId)
    }

    suspend fun previewSnapshotRestore(
        snapshotId: String,
        internalProject: String = "default",
        requiredSessionId: String? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val snap = snapshotDao.getById(snapshotId) ?: throw SnapshotNotFoundException(snapshotId)
            if (requiredSessionId != null && snap.sessionId != requiredSessionId) {
                error("Snapshot '$snapshotId' does not belong to the active chat session")
            }
            val (env, sshServer) = decodeSnapshotEnv(snap.envType)
            val currentBytes = readRawBytes(env, snap.filePath, internalProject, sshServer = sshServer).getOrNull()
            val currentSha = currentBytes?.let { sha256Hex(it) }
            val currentText = currentBytes?.toString(Charsets.UTF_8).orEmpty()
            val targetText = if (snap.fileExistedBefore) snap.previousContent.orEmpty() else ""
            val diverged = snap.newContent != null && (
                currentBytes == null ||
                    (currentText != snap.newContent && (!snap.fileExistedBefore || currentText != targetText))
                )
            buildString {
                appendLine("=== DRY RUN snapshot_restore: id=${snap.id} ===")
                appendLine("Target: ${snap.envType}:${snap.filePath} | existedBefore=${snap.fileExistedBefore} | restored=${snap.restored} | diverged=$diverged")
                currentSha?.let { appendLine("Current SHA-256: $it") }
                if (diverged) {
                    appendLine("Warning: file has newer changes since this snapshot; real restore requires expected_current_sha256='${currentSha.orEmpty()}' or force=true.")
                }
                if (!snap.fileExistedBefore) {
                    appendLine("Action: file did not exist before edit; restore would DELETE '${snap.filePath}' (${currentBytes?.size ?: 0} bytes currently).")
                } else if (snap.previousContent == null) {
                    appendLine("Action: CANNOT restore automatically — previous file content was not stored (binary file or exceeded SQLite row limit).")
                } else if (currentBytes != null && currentText == targetText) {
                    appendLine("Action: current file already matches snapshot content (no diff).")
                } else {
                    val diff = DiffUtils.generateUnifiedDiff(snap.filePath, currentText, targetText)
                    appendLine("Action: would restore previous content (${targetText.length} chars vs current ${currentText.length} chars):")
                    appendLine(diff.take(6_000))
                }
            }.trimEnd()
        }
    }

    suspend fun restoreSnapshotsBatch(
        snapshotIds: List<String>,
        internalProject: String = "default",
        userConfirmed: Boolean = false,
        dryRun: Boolean = false,
        requiredSessionId: String? = null,
        expectedCurrentSha256: String? = null,
        force: Boolean = false,
        createBackupSnapshot: Boolean = true
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val ids = snapshotIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            require(ids.isNotEmpty()) { "Provide at least one snapshot_id" }
            val lines = mutableListOf<String>()
            var okCount = 0
            var failCount = 0
            for (id in ids) {
                val r = if (dryRun) {
                    previewSnapshotRestore(id, internalProject, requiredSessionId)
                } else {
                    restoreSnapshot(
                        snapshotId = id,
                        internalProject = internalProject,
                        userConfirmed = userConfirmed,
                        requiredSessionId = requiredSessionId,
                        expectedCurrentSha256 = if (ids.size == 1) expectedCurrentSha256 else null,
                        force = force,
                        createBackupSnapshot = createBackupSnapshot
                    )
                }
                r.fold(
                    onSuccess = { msg ->
                        okCount++
                        lines += msg
                    },
                    onFailure = { err ->
                        failCount++
                        lines += "ERROR [$id]: ${err.message}"
                    }
                )
            }
            val header = if (dryRun) {
                "DRY RUN batch preview (${ids.size} snapshot(s): ok=$okCount, errors=$failCount):"
            } else {
                "Batch snapshot restore finished (${ids.size} snapshot(s): restored=$okCount, errors=$failCount):"
            }
            "$header\n\n${lines.joinToString("\n\n")}"
        }
    }

    suspend fun restoreSnapshot(
        snapshotId: String,
        internalProject: String = "default",
        userConfirmed: Boolean = false,
        requiredSessionId: String? = null,
        expectedCurrentSha256: String? = null,
        force: Boolean = false,
        createBackupSnapshot: Boolean = true
    ): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val snap = snapshotDao.getById(snapshotId) ?: throw SnapshotNotFoundException(snapshotId)
                if (requiredSessionId != null && snap.sessionId != requiredSessionId) {
                    error("Snapshot '$snapshotId' does not belong to the active chat session")
                }
                val (env, sshServer) = decodeSnapshotEnv(snap.envType)
                val currentBytes = readRawBytes(env, snap.filePath, internalProject, sshServer = sshServer).getOrNull()
                val currentSha = currentBytes?.let { sha256Hex(it) }
                val currentText = if (currentBytes != null && !looksBinaryBytes(currentBytes)) {
                    currentBytes.toString(Charsets.UTF_8)
                } else null
                val targetText = if (snap.fileExistedBefore) snap.previousContent else null

                if (!force) {
                    val explicitExp = expectedCurrentSha256?.trim()?.takeIf { it.isNotEmpty() }
                    if (explicitExp != null) {
                        val matches = if (explicitExp.equals("absent", ignoreCase = true) || explicitExp.equals("none", ignoreCase = true)) {
                            currentBytes == null
                        } else {
                            currentSha != null && explicitExp.equals(currentSha, ignoreCase = true)
                        }
                        if (!matches) {
                            val diff = DiffUtils.generateUnifiedDiff(snap.filePath, currentText, targetText.orEmpty()).take(4_000)
                            throw SnapshotRestoreConflictException(
                                snapshotId = snapshotId,
                                filePath = snap.filePath,
                                currentSha256 = currentSha,
                                expectedSha256 = explicitExp,
                                diffPreview = diff,
                                message = "RESTORE_CONFLICT for '${snap.filePath}': current sha256 is ${currentSha ?: "absent"}, expected $explicitExp. Re-inspect or pass force=true.\n$diff"
                            )
                        }
                    } else if (snap.newContent != null) {
                        val expectedSnapshotSha = sha256Hex(snap.newContent.toByteArray(Charsets.UTF_8))
                        val alreadyAtTarget = snap.fileExistedBefore && targetText != null && currentText == targetText
                        val matchesSnapshotOutput = currentText != null && currentText == snap.newContent
                        if (!matchesSnapshotOutput && !alreadyAtTarget) {
                            val diff = DiffUtils.generateUnifiedDiff(snap.filePath, currentText, targetText.orEmpty()).take(4_000)
                            throw SnapshotRestoreConflictException(
                                snapshotId = snapshotId,
                                filePath = snap.filePath,
                                currentSha256 = currentSha,
                                expectedSha256 = expectedSnapshotSha,
                                diffPreview = diff,
                                message = "RESTORE_CONFLICT for '${snap.filePath}': file has newer changes since snapshot '$snapshotId' (current sha256=${currentSha ?: "absent"}, snapshot post-edit sha256=$expectedSnapshotSha). Pass expected_current_sha256='${currentSha ?: "absent"}' to acknowledge current disk state or force=true to overwrite.\n$diff"
                            )
                        }
                    }
                }

                var backupSnapId: String? = null
                if (createBackupSnapshot && currentBytes != null && (!snap.fileExistedBefore || currentText != targetText)) {
                    val backupDiff = DiffUtils.generateUnifiedDiff(snap.filePath, currentText, targetText.orEmpty())
                    val id = UUID.randomUUID().toString()
                    snapshotDao.upsert(
                        com.forgemind.app.data.db.SqliteRowBounds.sanitizeSnapshot(
                            FileSnapshotEntity(
                                id = id,
                                sessionId = snap.sessionId,
                                messageId = "pre-restore-${snap.id}",
                                envType = snap.envType,
                                filePath = snap.filePath,
                                fileExistedBefore = true,
                                previousContent = currentText,
                                newContent = targetText,
                                diffPreview = backupDiff
                            )
                        )
                    )
                    backupSnapId = id
                }

                if (snap.fileExistedBefore) {
                    val prev = snap.previousContent
                        ?: error("Snapshot '${snap.filePath}' did not retain previous text content (binary file or exceeded SQLite row limit) and cannot be restored automatically.")
                    writeRawBytes(env, snap.filePath, prev.toByteArray(Charsets.UTF_8), internalProject, sshServer = sshServer).getOrThrow()
                } else {
                    deleteFile(env, snap.filePath, internalProject, sshServer = sshServer, userConfirmed = userConfirmed).getOrThrow()
                }
                snapshotDao.markRestored(snapshotId)
                if (backupSnapId != null) {
                    "Reverted: ${snap.filePath} (pre_restore_snapshot_id=$backupSnapId)"
                } else {
                    "Reverted: ${snap.filePath}"
                }
            }
        }

    suspend fun writeRawBytes(
        env: WorkspaceEnvType,
        path: String,
        bytes: ByteArray,
        internalProject: String = "default",
        sshServer: String? = null
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (env == WorkspaceEnvType.TERMUX_SSH && termuxBridge.usesRemoteBridge(sshServer) && termuxBridge.remote.available()) {
                termuxBridge.remote.writeFile(termuxBridge.remotePath(path, sshServer), bytes)
                return@runCatching Unit
            }
            if (env == WorkspaceEnvType.TERMUX_SSH && termuxBridge.usesSharedTerminal(sshServer)) {
                val file = directTermuxFile(path)
                file.parentFile?.mkdirs()
                return@runCatching file.writeBytes(bytes)
            }
            when (env) {
                WorkspaceEnvType.INTERNAL -> {
                    val root = getInternalProjectDir(internalProject)
                    val target = resolveSafeInternal(root, path)
                    target.parentFile?.mkdirs()
                    target.writeBytes(bytes)
                }
                WorkspaceEnvType.DEVICE_STORAGE -> {
                    val target = resolveSafeDeviceStorage(path)
                    target.parentFile?.mkdirs()
                    target.writeBytes(bytes)
                }
                WorkspaceEnvType.TERMUX_SSH -> {
                    termuxBridge.withSftp(sshServer) { sftp, baseDir ->
                        val remote = resolveRemotePath(baseDir, path)
                        val parent = remote.substringBeforeLast('/', "")
                        if (parent.isNotBlank()) mkdirsSftp(sftp, parent)
                        sftp.put(ByteArrayInputStream(bytes), escapeSftpGlob(remote), ChannelSftp.OVERWRITE)
                    }
                }
                WorkspaceEnvType.SAF -> {
                    val rootUri = safRootUri ?: error("No SAF folder selected")
                    val rootDoc = DocumentFile.fromTreeUri(context, rootUri)
                        ?: error("Failed to open SAF root")
                    val normPath = normalizeSafPath(path)
                    val parts = normPath.trim('/').split('/').filter { it.isNotBlank() }
                    if (parts.isEmpty()) error("Invalid SAF path: '$path' points to the SAF root directory")
                    var cur = rootDoc
                    for (dir in parts.dropLast(1)) {
                        cur = cur.findFile(dir) ?: cur.createDirectory(dir)
                            ?: error("Failed to create folder $dir")
                    }
                    val fileName = parts.last()
                    writeSafBytes(cur, fileName, bytes)
                }
            }
        }
    }

    private fun writeSafBytes(parent: DocumentFile, fileName: String, bytes: ByteArray) {
        val mime = guessMime(fileName)
        val existing = parent.findFile(fileName)
        if (existing != null) {
            if (existing.isDirectory) {
                error("Cannot overwrite existing SAF folder '$fileName' with a file")
            }
            val wroteExisting = tryWriteUri(existing.uri, bytes, modes = listOf("wt", "rwt"), mimeType = mime)
            if (wroteExisting) return
            if (!existing.delete()) {
                error("Failed to overwrite SAF file $fileName")
            }
        }

        var created = parent.createFile(mime, fileName)
            ?: parent.createFile("application/octet-stream", fileName)
            ?: error("Failed to create SAF file $fileName")

        if (created.name != fileName) {
            runCatching { created.renameTo(fileName) }
            parent.findFile(fileName)?.let { created = it }
        }

        if (!tryWriteUri(created.uri, bytes, modes = listOf("wt", "rwt", "w"), mimeType = mime)) {
            error("Failed to write SAF file $fileName")
        }
    }

    private fun writeSafStream(parent: DocumentFile, fileName: String, input: InputStream): Long {
        val mime = guessMime(fileName)
        val existing = parent.findFile(fileName)
        if (existing != null && existing.isDirectory) {
            error("Cannot overwrite existing SAF folder '$fileName' with a file")
        }
        var targetDoc = existing
        if (targetDoc == null) {
            var created = parent.createFile(mime, fileName)
                ?: parent.createFile("application/octet-stream", fileName)
                ?: error("Failed to create SAF file $fileName")
            if (created.name != fileName) {
                runCatching { created.renameTo(fileName) }
                parent.findFile(fileName)?.let { created = it }
            }
            targetDoc = created
        }
        val uri = targetDoc.uri
        var pfd: ParcelFileDescriptor? = null
        var fallbackOut: OutputStream? = null
        for (mode in listOf("wt", "rwt", "w")) {
            pfd = runCatching { context.contentResolver.openFileDescriptor(uri, mode) }.getOrNull()
            if (pfd != null) break
            fallbackOut = runCatching { context.contentResolver.openOutputStream(uri, mode) }.getOrNull()
            if (fallbackOut != null) break
        }
        val written = when {
            pfd != null -> ParcelFileDescriptor.AutoCloseOutputStream(pfd).use { out ->
                val n = input.copyTo(out, 64 * 1024)
                out.flush()
                runCatching { pfd.fileDescriptor.sync() }
                n
            }
            fallbackOut != null -> fallbackOut.use { out ->
                val n = input.copyTo(out, 64 * 1024)
                out.flush()
                n
            }
            else -> error("Failed to open SAF output stream for $fileName")
        }
        notifySafFileWritten(context, uri, written, mime)
        return written
    }

    private fun listSafChildrenFast(dirDoc: DocumentFile, normPath: String, env: WorkspaceEnvType): List<WorkspaceFileItem> {
        val rootUri = safRootUri
        val docId = runCatching { DocumentsContract.getDocumentId(dirDoc.uri) }.getOrNull()
        if (rootUri != null && !docId.isNullOrBlank()) {
            val fast = runCatching {
                val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(rootUri, docId)
                val projection = arrayOf(
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_SIZE,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED
                )
                context.contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
                    val nameIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val mimeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    val sizeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                    val modIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                    val out = mutableListOf<WorkspaceFileItem>()
                    while (c.moveToNext()) {
                        val name = (if (nameIdx >= 0) c.getString(nameIdx) else null)?.takeIf { it.isNotBlank() } ?: "item"
                        val mime = if (mimeIdx >= 0) c.getString(mimeIdx) else null
                        val isDir = mime == DocumentsContract.Document.MIME_TYPE_DIR
                        val size = if (!isDir && sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx).coerceAtLeast(0L) else 0L
                        val mod = if (modIdx >= 0 && !c.isNull(modIdx)) c.getLong(modIdx).coerceAtLeast(0L) else 0L
                        val childPath = if (normPath.isBlank()) name else "${normPath.trimEnd('/')}/$name"
                        out += WorkspaceFileItem(
                            name = name,
                            path = childPath,
                            isDirectory = isDir,
                            sizeBytes = size,
                            lastModified = mod,
                            envType = env,
                            createdAt = mod
                        )
                    }
                    out.sortedWith(compareByDescending<WorkspaceFileItem> { it.isDirectory }.thenBy { it.name.lowercase() })
                }
            }.getOrNull()
            if (fast != null) return fast
        }
        return dirDoc.listFiles()
            .sortedWith(compareByDescending<DocumentFile> { it.isDirectory }.thenBy { it.name.orEmpty().lowercase() })
            .map { df ->
                val name = df.name ?: "item"
                val childPath = if (normPath.isBlank()) name else "${normPath.trimEnd('/')}/$name"
                val mod = df.lastModified()
                WorkspaceFileItem(
                    name = name,
                    path = childPath,
                    isDirectory = df.isDirectory,
                    sizeBytes = df.length(),
                    lastModified = mod,
                    envType = env,
                    createdAt = mod
                )
            }
    }

    suspend fun existsInEnv(
        env: WorkspaceEnvType,
        path: String,
        internalProject: String = "default",
        sshServer: String? = null
    ): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            when (env) {
                WorkspaceEnvType.INTERNAL -> resolveSafeInternal(getInternalProjectDir(internalProject), path).exists()
                WorkspaceEnvType.DEVICE_STORAGE -> resolveSafeDeviceStorage(path).exists()
                WorkspaceEnvType.SAF -> resolveSafDocument(normalizeSafPath(path), createDirs = false) != null
                WorkspaceEnvType.TERMUX_SSH -> {
                    if (termuxBridge.usesRemoteBridge(sshServer) && termuxBridge.remote.available()) {
                        return@runCatching termuxBridge.remote.files("stat", termuxBridge.remotePath(path, sshServer))
                            .getBoolean("exists")
                    }
                    if (termuxBridge.usesSharedTerminal(sshServer)) {
                        return@runCatching directTermuxFile(path).exists()
                    }
                    termuxBridge.withSftp(sshServer) { sftp, baseDir ->
                        runCatching {
                            sftp.stat(resolveRemotePath(baseDir, path))
                            true
                        }.getOrDefault(false)
                    }
                }
            }
        }.getOrDefault(false)
    }

    suspend fun writeStreamToEnv(
        env: WorkspaceEnvType,
        path: String,
        input: InputStream,
        internalProject: String = "default",
        sshServer: String? = null
    ): Long = withContext(Dispatchers.IO) {
        if (env == WorkspaceEnvType.TERMUX_SSH && termuxBridge.usesRemoteBridge(sshServer) && termuxBridge.remote.available()) {
            return@withContext termuxBridge.remote.writeStream(termuxBridge.remotePath(path, sshServer), input)
        }
        if (env == WorkspaceEnvType.TERMUX_SSH && termuxBridge.usesSharedTerminal(sshServer)) {
            val file = directTermuxFile(path)
            file.parentFile?.mkdirs()
            return@withContext file.outputStream().use { out -> input.copyTo(out, 64 * 1024) }
        }
        when (env) {
            WorkspaceEnvType.INTERNAL -> {
                val root = getInternalProjectDir(internalProject)
                val target = resolveSafeInternal(root, path)
                target.parentFile?.mkdirs()
                target.outputStream().use { out -> input.copyTo(out, 64 * 1024) }
            }
            WorkspaceEnvType.DEVICE_STORAGE -> {
                val target = resolveSafeDeviceStorage(path)
                target.parentFile?.mkdirs()
                target.outputStream().use { out -> input.copyTo(out, 64 * 1024) }
            }
            WorkspaceEnvType.TERMUX_SSH -> {
                var counted = 0L
                val countingInput = object : java.io.FilterInputStream(input) {
                    override fun read(): Int {
                        val b = super.read()
                        if (b >= 0) counted++
                        return b
                    }
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        val n = super.read(b, off, len)
                        if (n > 0) counted += n
                        return n
                    }
                }
                termuxBridge.withSftp(sshServer) { sftp, baseDir ->
                    val remote = resolveRemotePath(baseDir, path)
                    val parent = remote.substringBeforeLast('/', "")
                    if (parent.isNotBlank()) mkdirsSftp(sftp, parent)
                    sftp.put(countingInput, escapeSftpGlob(remote), ChannelSftp.OVERWRITE)
                }
                counted
            }
            WorkspaceEnvType.SAF -> {
                val rootUri = safRootUri ?: error("No SAF folder selected")
                val rootDoc = DocumentFile.fromTreeUri(context, rootUri)
                    ?: error("Failed to open SAF root")
                val normPath = normalizeSafPath(path)
                val parts = normPath.trim('/').split('/').filter { it.isNotBlank() }
                if (parts.isEmpty()) error("Invalid SAF path: '$path' points to the SAF root directory")
                var cur = rootDoc
                for (dir in parts.dropLast(1)) {
                    cur = cur.findFile(dir) ?: cur.createDirectory(dir)
                        ?: error("Failed to create folder $dir")
                }
                writeSafStream(cur, parts.last(), input)
            }
        }
    }

    private suspend fun streamTransferSingleFile(
        sourceEnv: WorkspaceEnvType,
        sourcePath: String,
        targetEnv: WorkspaceEnvType,
        targetPath: String,
        internalProject: String = "default",
        sourceSshServer: String? = null,
        targetSshServer: String? = null
    ): Long = withContext(Dispatchers.IO) {
        if (sourceEnv == WorkspaceEnvType.TERMUX_SSH && termuxBridge.usesRemoteBridge(sourceSshServer) && termuxBridge.remote.available()) {
            return@withContext ParcelFileDescriptor.AutoCloseInputStream(
                termuxBridge.remote.file(termuxBridge.remotePath(sourcePath, sourceSshServer), "r")
            ).use { input ->
                writeStreamToEnv(targetEnv, targetPath, input, internalProject, targetSshServer)
            }
        }
        if (sourceEnv == WorkspaceEnvType.TERMUX_SSH && termuxBridge.usesSharedTerminal(sourceSshServer)) {
            val src = directTermuxFile(sourcePath)
            if (!src.exists() || !src.isFile) error("File not found: $sourcePath")
            return@withContext src.inputStream().use { input ->
                writeStreamToEnv(targetEnv, targetPath, input, internalProject, targetSshServer)
            }
        }
        when (sourceEnv) {
            WorkspaceEnvType.INTERNAL -> {
                val target = resolveSafeInternal(getInternalProjectDir(internalProject), sourcePath)
                if (!target.exists() || !target.isFile) error("File not found: $sourcePath")
                target.inputStream().use { input ->
                    writeStreamToEnv(targetEnv, targetPath, input, internalProject, targetSshServer)
                }
            }
            WorkspaceEnvType.DEVICE_STORAGE -> {
                val target = resolveSafeDeviceStorage(sourcePath)
                if (!target.exists() || !target.isFile) error("File not found in Phone Storage: $sourcePath")
                target.inputStream().use { input ->
                    writeStreamToEnv(targetEnv, targetPath, input, internalProject, targetSshServer)
                }
            }
            WorkspaceEnvType.SAF -> {
                val doc = resolveSafDocument(normalizeSafPath(sourcePath), createDirs = false)
                    ?: error("SAF file not found: $sourcePath")
                context.contentResolver.openInputStream(doc.uri)?.use { input ->
                    writeStreamToEnv(targetEnv, targetPath, input, internalProject, targetSshServer)
                } ?: error("Failed to open SAF stream for $sourcePath")
            }
            WorkspaceEnvType.TERMUX_SSH -> {
                if (targetEnv == WorkspaceEnvType.INTERNAL || targetEnv == WorkspaceEnvType.DEVICE_STORAGE) {
                    val dst = if (targetEnv == WorkspaceEnvType.INTERNAL) {
                        resolveSafeInternal(getInternalProjectDir(internalProject), targetPath)
                    } else {
                        resolveSafeDeviceStorage(targetPath)
                    }
                    dst.parentFile?.mkdirs()
                    termuxBridge.withSftp(sourceSshServer) { sftp, baseDir ->
                        val remote = resolveRemotePath(baseDir, sourcePath)
                        dst.outputStream().use { out ->
                            sftp.get(escapeSftpGlob(remote), out)
                        }
                    }
                    dst.length()
                } else {
                    val stageDir = File(context.cacheDir, "transfers").apply { mkdirs() }
                    val tmp = File.createTempFile("fm_xfer_", ".tmp", stageDir)
                    try {
                        termuxBridge.withSftp(sourceSshServer) { sftp, baseDir ->
                            val remote = resolveRemotePath(baseDir, sourcePath)
                            tmp.outputStream().use { out ->
                                sftp.get(escapeSftpGlob(remote), out)
                            }
                        }
                        tmp.inputStream().use { input ->
                            writeStreamToEnv(targetEnv, targetPath, input, internalProject, targetSshServer)
                        }
                    } finally {
                        runCatching { tmp.delete() }
                    }
                }
            }
        }
    }

    private fun tryWriteUri(uri: Uri, bytes: ByteArray, modes: List<String>, mimeType: String? = null): Boolean {
        for (mode in modes) {
            val ok = runCatching {
                val pfd = context.contentResolver.openFileDescriptor(uri, mode)
                if (pfd != null) {
                    ParcelFileDescriptor.AutoCloseOutputStream(pfd).use { out ->
                        out.write(bytes)
                        out.flush()
                        runCatching { pfd.fileDescriptor.sync() }
                    }
                    true
                } else {
                    context.contentResolver.openOutputStream(uri, mode)?.use { out ->
                        out.write(bytes)
                        out.flush()
                        true
                    } ?: false
                }
            }.getOrDefault(false)
            if (ok) {
                notifySafFileWritten(context, uri, bytes.size.toLong(), mimeType)
                return true
            }
        }
        return false
    }

    suspend fun deleteFile(
        env: WorkspaceEnvType,
        path: String,
        internalProject: String = "default",
        sshServer: String? = null,
        userConfirmed: Boolean = false,
        dryRun: Boolean = false
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val clean = path.trim()
            if (clean.isEmpty() || clean == "." || clean == "./" || clean == "/" || clean == "~") {
                error("Cannot delete the environment root directory ('$path')")
            }
            if (env == WorkspaceEnvType.TERMUX_SSH && !dryRun) require(userConfirmed) { "Deletion in Termux requires explicit user confirmation" }
            if (env == WorkspaceEnvType.TERMUX_SSH && termuxBridge.usesRemoteBridge(sshServer) && termuxBridge.remote.available()) {
                if (dryRun) {
                    val info = termuxBridge.remote.files("stat", termuxBridge.remotePath(path, sshServer))
                    check(info.getBoolean("exists")) { "Object not found: $path" }
                    return@runCatching "Dry run: would delete in Termux: $path. No files were deleted."
                }
                termuxBridge.remote.files("delete", termuxBridge.remotePath(path, sshServer), confirmed = userConfirmed)
                return@runCatching "Deleted in Termux: $path"
            }
            if (env == WorkspaceEnvType.TERMUX_SSH && termuxBridge.usesSharedTerminal(sshServer)) {
                val file = directTermuxFile(path)
                requireMutableTermuxItem(file)
                check(file.exists()) { "Object not found: $path" }
                if (dryRun) return@runCatching "Dry run: would delete in Termux: $path. No files were deleted."
                check(file.deleteRecursively()) { "Could not delete: $path" }
                return@runCatching "Deleted in Termux: $path"
            }
            when (env) {
                WorkspaceEnvType.INTERNAL -> {
                    val root = getInternalProjectDir(internalProject)
                    val target = resolveSafeInternal(root, clean)
                    if (target.canonicalFile == root.canonicalFile) error("Cannot delete workspace root")
                    if (!target.exists()) error("File or folder not found: $path")
                    if (dryRun) return@runCatching "Dry run: would delete ${if (target.isDirectory) "folder and its contents" else "file"}: $path. No files were deleted."
                    if (!target.deleteRecursively()) error("Failed to delete: $path")
                    "Deleted: $path"
                }
                WorkspaceEnvType.DEVICE_STORAGE -> {
                    val root = getDeviceStorageRoot()
                    val target = resolveSafeDeviceStorage(clean)
                    if (target.canonicalFile == root.canonicalFile) error("Cannot delete Phone Storage root")
                    if (!target.exists()) error("File or folder not found in Phone Storage: $path")
                    if (dryRun) return@runCatching "Dry run: would delete in Phone Storage: $path. No files were deleted."
                    if (!target.deleteRecursively()) error("Failed to delete in Phone Storage: $path")
                    "Deleted in Phone Storage: $path"
                }
                WorkspaceEnvType.TERMUX_SSH -> {
                    val remote = termuxBridge.withSftp(sshServer) { channel, baseDir ->
                        val resolved = resolveRemotePath(baseDir, clean)
                        if (resolved.trimEnd('/') == baseDir.trimEnd('/') || resolved.trimEnd('/') == "/") {
                            error("Cannot delete SSH project root: $resolved")
                        }
                        if (dryRun) {
                            // SFTP metadata only. Never send rm or a delete RPC during a preview.
                            channel.lstat(resolved)
                        }
                        resolved
                    }
                    if (dryRun) return@runCatching "Dry run: would delete in Termux/SSH: $remote. No files were deleted."
                    val res = termuxBridge.runCommand("rm -rf ${TermuxBridge.shellSingleQuote(remote)}", serverHint = sshServer)
                    if (res.error != null || res.exitCode != 0) {
                        error(res.stderr.ifBlank { res.error ?: "Delete failed" })
                    }
                    "Deleted in Termux/SSH: $path"
                }
                WorkspaceEnvType.SAF -> {
                    val normPath = normalizeSafPath(clean)
                    if (normPath.isBlank()) error("Cannot delete the SAF root folder")
                    val doc = resolveSafDocument(normPath, createDirs = false) ?: error("Not found: $path")
                    if (doc.uri == safRootUri) error("Cannot delete the SAF root folder")
                    if (dryRun) return@runCatching "Dry run: would delete SAF item: $normPath. No files were deleted."
                    if (!doc.delete()) error("Failed to delete SAF item: $path")
                    "Deleted in SAF: $normPath"
                }
            }
        }
    }

    suspend fun createFolder(
        env: WorkspaceEnvType,
        path: String,
        internalProject: String = "default",
        sshServer: String? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            if (env == WorkspaceEnvType.TERMUX_SSH && termuxBridge.usesRemoteBridge(sshServer) && termuxBridge.remote.available()) {
                termuxBridge.remote.files("mkdir", termuxBridge.remotePath(path, sshServer))
                return@runCatching "Folder created in Termux: $path"
            }
            if (env == WorkspaceEnvType.TERMUX_SSH && termuxBridge.usesSharedTerminal(sshServer)) {
                val file = directTermuxFile(path)
                check(file.isDirectory || file.mkdirs()) { "Could not create: $path" }
                return@runCatching "Folder created in Termux: $path"
            }
            when (env) {
                WorkspaceEnvType.INTERNAL -> {
                    val root = getInternalProjectDir(internalProject)
                    val target = resolveSafeInternal(root, path)
                    if (!target.exists() && !target.mkdirs()) error("Failed to create folder $path")
                    "Folder created: $path"
                }
                WorkspaceEnvType.DEVICE_STORAGE -> {
                    val target = resolveSafeDeviceStorage(path)
                    if (!target.exists() && !target.mkdirs()) error("Failed to create folder in Phone Storage: $path")
                    "Folder created in Phone Storage: $path"
                }
                WorkspaceEnvType.TERMUX_SSH -> {
                    termuxBridge.withSftp(sshServer) { sftp, baseDir ->
                        mkdirsSftp(sftp, resolveRemotePath(baseDir, path))
                    }
                    "Folder created in Termux/SSH: $path"
                }
                WorkspaceEnvType.SAF -> {
                    val rootUri = safRootUri ?: error("No SAF folder selected")
                    val normPath = normalizeSafPath(path)
                    var cur = DocumentFile.fromTreeUri(context, rootUri) ?: error("SAF root is unavailable")
                    for (seg in normPath.trim('/').split('/').filter { it.isNotBlank() }) {
                        cur = cur.findFile(seg) ?: cur.createDirectory(seg)
                            ?: error("Failed to create folder $seg")
                    }
                    "Folder created in SAF: ${normPath.ifBlank { "/" }}"
                }
            }
        }
    }

    suspend fun getFileInfo(
        env: WorkspaceEnvType,
        path: String,
        internalProject: String = "default",
        sshServer: String? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            if (env == WorkspaceEnvType.TERMUX_SSH && termuxBridge.usesRemoteBridge(sshServer) && termuxBridge.remote.available()) {
                val info = termuxBridge.remote.files("stat", termuxBridge.remotePath(path, sshServer))
                check(info.getBoolean("exists")) { "Object not found: $path" }
                return@runCatching "Environment: Termux bridge\nPath: " + info.getString("path") +
                    "\nDirectory: " + info.getBoolean("directory") + "\nBytes: " + info.getLong("size")
            }
            if (env == WorkspaceEnvType.TERMUX_SSH && termuxBridge.usesSharedTerminal(sshServer)) {
                val file = directTermuxFile(path)
                check(file.exists()) { "Object not found: $path" }
                return@runCatching "Environment: Termux (direct)\nPath: ${file.absolutePath}\nDirectory: ${file.isDirectory}\nBytes: ${file.length()}"
            }
            val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
            when (env) {
                WorkspaceEnvType.INTERNAL, WorkspaceEnvType.DEVICE_STORAGE -> {
                    val root = if (env == WorkspaceEnvType.DEVICE_STORAGE) {
                        getDeviceStorageRoot()
                    } else {
                        getInternalProjectDir(internalProject)
                    }
                    val target = if (env == WorkspaceEnvType.DEVICE_STORAGE) {
                        resolveSafeDeviceStorage(path)
                    } else {
                        resolveSafeInternal(root, path)
                    }
                    if (!target.exists()) error("Object not found: $path")
                    val kind = if (target.isDirectory) "directory" else "file"
                    val lines = if (target.isFile && !isLikelyBinary(target.name) && target.length() < 2 * 1024 * 1024) {
                        runCatching { splitLogicalLines(target.readText(Charsets.UTF_8)).size }.getOrNull()
                    } else null
                    buildString {
                        appendLine("Environment: ${env.id}")
                        appendLine("Path: $path")
                        appendLine("Absolute path: ${target.canonicalPath}")
                        appendLine("Type: $kind")
                        appendLine("Size: ${target.length()} bytes")
                        if (target.isFile && target.length() <= 32L * 1024 * 1024) {
                            appendLine("SHA-256: ${runCatching { sha256Hex(target.readBytes()) }.getOrDefault("n/a")}")
                        }
                        if (lines != null) appendLine("Lines: $lines")
                        if (target.isDirectory) appendLine("Items inside: ${target.listFiles()?.size ?: 0}")
                        appendLine("Modified: ${fmt.format(Date(target.lastModified()))}")
                    }.trimEnd()
                }
                WorkspaceEnvType.TERMUX_SSH -> {
                    val remote = termuxBridge.withSftp(sshServer) { _, baseDir -> resolveRemotePath(baseDir, path) }
                    val q = TermuxBridge.shellSingleQuote(remote)
                    val pyProbe = "if command -v python3 >/dev/null 2>&1; then python3 -c " +
                        TermuxBridge.shellSingleQuote(
                            "import hashlib,os,sys,datetime\n" +
                                "p=sys.argv[1]\n" +
                                "if not os.path.exists(p): sys.stderr.write('Object not found: '+p+'\\n'); sys.exit(1)\n" +
                                "st=os.stat(p); is_dir=os.path.isdir(p); kind='directory' if is_dir else 'file'\n" +
                                "print('Absolute path: '+os.path.realpath(p))\n" +
                                "print('Type: '+kind)\n" +
                                "print('Size: '+str(st.st_size)+' bytes')\n" +
                                "if not is_dir and st.st_size<=33554432:\n" +
                                "  h=hashlib.sha256()\n" +
                                "  with open(p,'rb') as f:\n" +
                                "    for b in iter(lambda: f.read(65536), b''): h.update(b)\n" +
                                "  print('SHA-256: '+h.hexdigest())\n" +
                                "if not is_dir and st.st_size<2097152:\n" +
                                "  try:\n" +
                                "    raw=open(p,'rb').read()\n" +
                                "    if b'\\x00' not in raw[:8192]:\n" +
                                "      txt=raw.decode('utf-8')\n" +
                                "      ls=txt.splitlines()\n" +
                                "      print('Lines: '+str(len(ls)))\n" +
                                "  except Exception: pass\n" +
                                "if is_dir:\n" +
                                "  try: print('Items inside: '+str(len(os.listdir(p))))\n" +
                                "  except Exception: pass\n" +
                                "print('Modified: '+datetime.datetime.fromtimestamp(st.st_mtime).strftime('%Y-%m-%d %H:%M:%S'))\n"
                        ) +
                        " $q; else ls -ld --full-time $q 2>/dev/null || stat $q; fi"
                    val res = termuxBridge.runCommand(
                        pyProbe,
                        timeoutSeconds = 15,
                        serverHint = sshServer
                    )
                    if (res.error != null || res.exitCode != 0) {
                        error(res.stderr.ifBlank { res.error ?: "Object not found: $path" })
                    }
                    "Environment: termux_ssh\nPath: $remote\n${res.stdout.trim()}"
                }
                WorkspaceEnvType.SAF -> {
                    val normPath = normalizeSafPath(path)
                    val doc = resolveSafDocument(normPath, createDirs = false) ?: error("SAF object not found: $path")
                    buildString {
                        appendLine("Environment: saf")
                        appendLine("Path: ${normPath.ifBlank { "/" }}")
                        appendLine("Name: ${doc.name ?: "-"}")
                        appendLine("Type: ${if (doc.isDirectory) "directory" else doc.type ?: "file"}")
                        appendLine("Size: ${doc.length()} bytes")
                        appendLine("Modified: ${fmt.format(Date(doc.lastModified()))}")
                        if (doc.isDirectory) appendLine("Items inside: ${doc.listFiles().size}")
                    }.trimEnd()
                }
            }
        }
    }

    suspend fun moveOrRenameFile(
        env: WorkspaceEnvType,
        sourcePath: String,
        targetPath: String,
        internalProject: String = "default",
        sshServer: String? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            if (env == WorkspaceEnvType.TERMUX_SSH && termuxBridge.usesRemoteBridge(sshServer) && termuxBridge.remote.available()) {
                termuxBridge.remote.files("move", termuxBridge.remotePath(sourcePath, sshServer), termuxBridge.remotePath(targetPath, sshServer))
                return@runCatching "Moved in Termux: '$sourcePath' -> '$targetPath'"
            }
            if (env == WorkspaceEnvType.TERMUX_SSH && termuxBridge.usesSharedTerminal(sshServer)) {
                val src = directTermuxFile(sourcePath)
                val dst = directTermuxFile(targetPath)
                requireMutableTermuxItem(src)
                requireMutableTermuxItem(dst)
                check(src.exists() && !dst.exists()) { "Source missing or destination exists" }
                check(!dst.path.startsWith(src.path + File.separator)) { "Cannot move a folder into itself" }
                dst.parentFile?.mkdirs()
                check(src.renameTo(dst)) { "Could not move: $sourcePath" }
                return@runCatching "Moved in Termux: '$sourcePath' -> '$targetPath'"
            }
            if (sourcePath.isBlank() || targetPath.isBlank()) error("Both source_path and target_path are required")
            when (env) {
                WorkspaceEnvType.INTERNAL, WorkspaceEnvType.DEVICE_STORAGE -> {
                    val root = if (env == WorkspaceEnvType.DEVICE_STORAGE) {
                        getDeviceStorageRoot()
                    } else {
                        getInternalProjectDir(internalProject)
                    }
                    val src = if (env == WorkspaceEnvType.DEVICE_STORAGE) {
                        resolveSafeDeviceStorage(sourcePath)
                    } else {
                        resolveSafeInternal(root, sourcePath)
                    }
                    val dst = if (env == WorkspaceEnvType.DEVICE_STORAGE) {
                        resolveSafeDeviceStorage(targetPath)
                    } else {
                        resolveSafeInternal(root, targetPath)
                    }
                    if (!src.exists()) error("Source not found: $sourcePath")
                    if (src.canonicalFile == root.canonicalFile) error("Cannot move environment root")
                    if (dst.canonicalFile.path.startsWith(src.canonicalFile.path + File.separator)) {
                        error("Cannot move a folder into itself: '$targetPath'")
                    }
                    dst.parentFile?.mkdirs()
                    if (dst.exists()) error("Destination already exists: $targetPath")
                    val moved = src.renameTo(dst)
                    if (!moved) {
                        if (src.isDirectory) {
                            val copied = src.copyRecursively(dst, overwrite = false)
                            if (!copied) error("Failed to copy directory to '$targetPath'")
                            src.deleteRecursively()
                        } else {
                            src.copyTo(dst, overwrite = false)
                            src.delete()
                        }
                    }
                    "Moved: '$sourcePath' -> '$targetPath'"
                }
                WorkspaceEnvType.TERMUX_SSH -> {
                    val (srcRemote, dstRemote) = termuxBridge.withSftp(sshServer) { _, baseDir ->
                        resolveRemotePath(baseDir, sourcePath) to resolveRemotePath(baseDir, targetPath)
                    }
                    if (srcRemote == dstRemote) return@runCatching "Moved in Termux/SSH: '$sourcePath' -> '$targetPath'"
                    val dstParent = dstRemote.substringBeforeLast('/', "")
                    val qSrc = TermuxBridge.shellSingleQuote(srcRemote)
                    val qDst = TermuxBridge.shellSingleQuote(dstRemote)
                    val mkdirPrefix = if (dstParent.isNotBlank()) "mkdir -p -- ${TermuxBridge.shellSingleQuote(dstParent)} && " else ""
                    val res = termuxBridge.runCommand(
                        "if [ -e $qDst ]; then echo 'Destination already exists' >&2; exit 17; fi && ${mkdirPrefix}mv -- $qSrc $qDst",
                        timeoutSeconds = 15,
                        serverHint = sshServer
                    )
                    if (res.error != null || res.exitCode != 0) {
                        error(res.stderr.ifBlank { res.error ?: "Move failed" })
                    }
                    "Moved in Termux/SSH: '$sourcePath' -> '$targetPath'"
                }
                WorkspaceEnvType.SAF -> {
                    val srcClean = normalizeSafPath(sourcePath).trim('/')
                    val dstClean = normalizeSafPath(targetPath).trim('/')
                    if (srcClean.isBlank() || dstClean.isBlank()) {
                        error("Cannot move or rename the SAF root directory")
                    }
                    if (srcClean == dstClean) return@runCatching "Moved in SAF: '$srcClean' -> '$dstClean'"
                    val srcParent = srcClean.substringBeforeLast('/', "")
                    val dstParent = dstClean.substringBeforeLast('/', "")
                    val doc = resolveSafDocument(srcClean, createDirs = false) ?: error("SAF source not found: $sourcePath")
                    if (srcParent == dstParent) {
                        val newName = dstClean.substringAfterLast('/')
                        if (!doc.renameTo(newName)) error("Failed to rename SAF item")
                        "Renamed in SAF: '$srcClean' -> '$dstClean'"
                    } else {
                        if (doc.isDirectory) error("Moving folders across SAF directories is not supported — move files individually")
                        streamTransferSingleFile(
                            sourceEnv = WorkspaceEnvType.SAF,
                            sourcePath = srcClean,
                            targetEnv = WorkspaceEnvType.SAF,
                            targetPath = dstClean,
                            internalProject = internalProject
                        )
                        if (!doc.delete()) error("Copied to '$dstClean' but failed to delete source '$srcClean'")
                        "Moved in SAF: '$srcClean' -> '$dstClean'"
                    }
                }
            }
        }
    }

    suspend fun listSessionSnapshots(sessionId: String, limit: Int = 20): List<FileSnapshotEntity> =
        withContext(Dispatchers.IO) {
            snapshotDao.getRecentForSession(sessionId, limit)
        }

    private fun resolveEffectiveSshProfileId(sshServer: String?): String? {
        return runCatching { termuxBridge.resolveProfile(sshServer).id }.getOrElse {
            sshServer?.trim()?.takeIf { it.isNotEmpty() }
        }
    }

    private suspend fun canonicalComparablePath(
        env: WorkspaceEnvType,
        path: String,
        internalProject: String,
        sshServer: String?
    ): String = when (env) {
        WorkspaceEnvType.INTERNAL -> runCatching {
            resolveSafeInternal(getInternalProjectDir(internalProject), path).canonicalPath
        }.getOrElse { path.trim().trimEnd('/') }
        WorkspaceEnvType.DEVICE_STORAGE -> runCatching {
            resolveSafeDeviceStorage(path).canonicalPath
        }.getOrElse { path.trim().trimEnd('/') }
        WorkspaceEnvType.SAF -> normalizeSafPath(path).trim().trim('/')
        WorkspaceEnvType.TERMUX_SSH -> runCatching {
            if (termuxBridge.usesRemoteBridge(sshServer)) {
                normalizePosixLexicalPath(termuxBridge.remotePath(path, sshServer))
            } else if (termuxBridge.usesSharedTerminal(sshServer)) {
                directTermuxFile(path).canonicalPath
            } else {
                val baseDir = runCatching { termuxBridge.resolveProfile(sshServer).defaultWorkDir.ifBlank { "/data/data/com.termux/files/home" } }
                    .getOrDefault("/data/data/com.termux/files/home")
                resolveRemotePath(baseDir, path)
            }
        }.getOrElse { normalizePosixLexicalPath(path.trim()) }
    }

    suspend fun transferFile(
        sourceEnv: WorkspaceEnvType,
        sourcePath: String,
        targetEnv: WorkspaceEnvType,
        targetPath: String,
        internalProject: String = "default",
        sourceSshServer: String? = null,
        targetSshServer: String? = null,
        move: Boolean = false,
        userConfirmed: Boolean = false
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            if (move && sourceEnv == WorkspaceEnvType.TERMUX_SSH) require(userConfirmed) { "Moving out of Termux requires explicit confirmation" }
            val sameEndpoint = sourceEnv == targetEnv && (
                sourceEnv != WorkspaceEnvType.TERMUX_SSH ||
                    resolveEffectiveSshProfileId(sourceSshServer) == resolveEffectiveSshProfileId(targetSshServer)
                )
            val canonSrc = canonicalComparablePath(sourceEnv, sourcePath, internalProject, sourceSshServer)
            val canonDst = canonicalComparablePath(targetEnv, targetPath, internalProject, targetSshServer)
            val srcIsDir = isDirectoryItem(sourceEnv, sourcePath, internalProject, sourceSshServer)
            if (srcIsDir) {
                if (sameEndpoint) {
                    val normSrc = canonSrc.trimEnd('/')
                    val normDst = canonDst.trimEnd('/')
                    if (normDst == normSrc || normDst.startsWith("$normSrc/") || normDst.startsWith("$normSrc${File.separator}")) {
                        error("Cannot copy or move a folder into itself: '$targetPath'")
                    }
                }
                val copiedCount = copyDirectoryTree(
                    sourceEnv = sourceEnv,
                    sourceDirPath = sourcePath,
                    targetEnv = targetEnv,
                    targetDirPath = targetPath,
                    internalProject = internalProject,
                    sourceSshServer = sourceSshServer,
                    targetSshServer = targetSshServer
                )
                if (move) {
                    deleteFile(sourceEnv, sourcePath, internalProject, sourceSshServer, userConfirmed).getOrThrow()
                }
                val verb = if (move) "Moved" else "Copied"
                "$verb folder (${copiedCount} files) from ${sourceEnv.label}:$sourcePath to ${targetEnv.label}:$targetPath"
            } else {
                if (sameEndpoint && canonSrc == canonDst) {
                    error("Source and destination refer to the same file: '$targetPath'")
                }
                if (move && sameEndpoint) {
                    return@runCatching moveOrRenameFile(
                        env = sourceEnv,
                        sourcePath = sourcePath,
                        targetPath = targetPath,
                        internalProject = internalProject,
                        sshServer = sourceSshServer
                    ).getOrThrow()
                }
                val transferredBytes = streamTransferSingleFile(
                    sourceEnv = sourceEnv,
                    sourcePath = sourcePath,
                    targetEnv = targetEnv,
                    targetPath = targetPath,
                    internalProject = internalProject,
                    sourceSshServer = sourceSshServer,
                    targetSshServer = targetSshServer
                )
                if (move && !(sameEndpoint && canonSrc == canonDst)) {
                    deleteFile(sourceEnv, sourcePath, internalProject, sourceSshServer, userConfirmed).getOrThrow()
                }
                val verb = if (move) "Moved" else "Transferred"
                "$verb $transferredBytes bytes from ${sourceEnv.label}:$sourcePath to ${targetEnv.label}:$targetPath"
            }
        }
    }

    private suspend fun isDirectoryItem(
        env: WorkspaceEnvType,
        path: String,
        internalProject: String,
        sshServer: String?
    ): Boolean = when (env) {
        WorkspaceEnvType.INTERNAL -> resolveSafeInternal(getInternalProjectDir(internalProject), path).isDirectory
        WorkspaceEnvType.DEVICE_STORAGE -> resolveSafeDeviceStorage(path).isDirectory
        WorkspaceEnvType.SAF -> resolveSafDocument(normalizeSafPath(path), createDirs = false)?.isDirectory == true
        WorkspaceEnvType.TERMUX_SSH -> runCatching {
            if (termuxBridge.usesRemoteBridge(sshServer) && termuxBridge.remote.available())
                return@runCatching termuxBridge.remote.files("stat", termuxBridge.remotePath(path, sshServer)).getBoolean("directory")
            if (termuxBridge.usesSharedTerminal(sshServer)) return@runCatching directTermuxFile(path).isDirectory
            termuxBridge.withSftp(sshServer) { sftp, baseDir ->
                sftp.stat(resolveRemotePath(baseDir, path)).isDir
            }
        }.getOrDefault(false)
    }

    private suspend fun copyDirectoryTree(
        sourceEnv: WorkspaceEnvType,
        sourceDirPath: String,
        targetEnv: WorkspaceEnvType,
        targetDirPath: String,
        internalProject: String,
        sourceSshServer: String?,
        targetSshServer: String?
    ): Int {
        createFolder(targetEnv, targetDirPath, internalProject, targetSshServer).getOrThrow()
        val children = listFiles(sourceEnv, sourceDirPath, internalProject, sourceSshServer).getOrThrow()
        var count = 0
        for (child in children) {
            val destChildPath = joinEnvPath(targetEnv, targetDirPath, child.name)
            if (child.isDirectory) {
                count += copyDirectoryTree(
                    sourceEnv = sourceEnv,
                    sourceDirPath = child.path,
                    targetEnv = targetEnv,
                    targetDirPath = destChildPath,
                    internalProject = internalProject,
                    sourceSshServer = sourceSshServer,
                    targetSshServer = targetSshServer
                )
            } else {
                streamTransferSingleFile(
                    sourceEnv = sourceEnv,
                    sourcePath = child.path,
                    targetEnv = targetEnv,
                    targetPath = destChildPath,
                    internalProject = internalProject,
                    sourceSshServer = sourceSshServer,
                    targetSshServer = targetSshServer
                )
                count++
            }
        }
        return count
    }

    fun joinEnvPath(env: WorkspaceEnvType, dirPath: String, itemName: String): String {
        val cleanName = itemName.trim('/')
        val cleanDir = dirPath.trim()
        return when (env) {
            WorkspaceEnvType.TERMUX_SSH -> when {
                cleanDir.isEmpty() || cleanDir == "." -> cleanName
                cleanDir == "/" -> "/$cleanName"
                else -> "${cleanDir.trimEnd('/')}/$cleanName"
            }
            else -> if (cleanDir.isEmpty() || cleanDir == "." || cleanDir == "/") {
                cleanName
            } else {
                "${cleanDir.trim('/')}/$cleanName"
            }
        }
    }

    suspend fun importDeviceUriToEnv(
        uri: Uri,
        targetEnv: WorkspaceEnvType,
        targetDirPath: String,
        internalProject: String = "default",
        sshServer: String? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val rawName = queryDisplayName(uri) ?: "uploaded_${System.currentTimeMillis()}"
            val fileName = sanitizeUploadFileName(rawName, "uploaded_${System.currentTimeMillis()}")
            val dest = joinEnvPath(targetEnv, targetDirPath, fileName)
            val written = context.contentResolver.openInputStream(uri)?.use { input ->
                writeStreamToEnv(targetEnv, dest, input, internalProject, sshServer)
            } ?: error("Failed to read selected file")
            "Uploaded '$fileName' ($written bytes) -> ${targetEnv.label}: $dest"
        }
    }

    suspend fun importUriToChatAttachment(
        uri: Uri,
        internalProject: String = "default"
    ): Result<ChatAttachment> = withContext(Dispatchers.IO) {
        runCatching {
            val rawName = queryDisplayName(uri) ?: "file_${System.currentTimeMillis()}"
            val cleanName = rawName.substringAfterLast('/').substringAfterLast('\\')
                .replace("..", "_").ifBlank { "file_${System.currentTimeMillis()}" }
            val mime = context.contentResolver.getType(uri) ?: guessMime(cleanName)
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: error("Failed to read selected file")

            // Store inside the AI home directory (internal workspace) so files remain accessible to both the agent and AI Files
            val homeDir = getInternalProjectDir(internalProject)
            val targetFile = resolveNonCollidingHomeFile(homeDir, cleanName, bytes)
            if (!targetFile.exists()) {
                targetFile.writeBytes(bytes)
            }
            buildChatAttachment(targetFile, mime, targetFile.name, isFromAssistant = false)
        }
    }

    suspend fun importFolderTreeToChatAttachments(
        treeUri: Uri,
        internalProject: String = "default",
        maxFiles: Int = 25,
        maxTotalBytes: Long = 64L * 1024 * 1024
    ): Result<FolderImportResult> = withContext(Dispatchers.IO) {
        runCatching {
            val rootDoc = DocumentFile.fromTreeUri(context, treeUri)
                ?: error("Cannot open selected folder")
            val rawFolderName = rootDoc.name?.trim().orEmpty()
                .replace(Regex("[\\\\/:*?\"<>|]"), "_")
                .ifBlank { "folder_${System.currentTimeMillis()}" }
            val homeDir = getInternalProjectDir(internalProject)
            val destRoot = File(homeDir, rawFolderName).apply { mkdirs() }
            val attachments = mutableListOf<ChatAttachment>()
            var totalBytes = 0L
            var skipped = 0

            fun walk(doc: DocumentFile, relDir: String, depth: Int) {
                if (depth > 4) return
                val children = doc.listFiles().sortedWith(
                    compareBy<DocumentFile> { it.isDirectory }.thenBy { it.name.orEmpty().lowercase() }
                )
                for (child in children) {
                    val name = child.name?.trim().orEmpty()
                    if (name.isEmpty() || name == ".git" || name == "node_modules" || name == ".Trash") continue
                    val safeName = name.replace("..", "_").replace('/', '_').replace('\\', '_')
                    if (child.isDirectory) {
                        val nextRel = if (relDir.isEmpty()) safeName else "$relDir/$safeName"
                        walk(child, nextRel, depth + 1)
                    } else {
                        if (attachments.size >= maxFiles) {
                            skipped++
                            continue
                        }
                        val len = child.length().coerceAtLeast(0L)
                        if (len > 32L * 1024 * 1024 || (len > 0L && totalBytes + len > maxTotalBytes)) {
                            skipped++
                            continue
                        }
                        val bytes = runCatching {
                            context.contentResolver.openInputStream(child.uri)?.use { it.readBytes() }
                        }.getOrNull()
                        if (bytes == null) {
                            skipped++
                            continue
                        }
                        if (totalBytes + bytes.size > maxTotalBytes) {
                            skipped++
                            continue
                        }
                        val targetDir = if (relDir.isEmpty()) destRoot else File(destRoot, relDir).apply { mkdirs() }
                        val targetFile = resolveNonCollidingHomeFile(targetDir, safeName, bytes)
                        if (!targetFile.exists()) {
                            targetFile.writeBytes(bytes)
                        }
                        val mime = child.type ?: context.contentResolver.getType(child.uri) ?: guessMime(safeName)
                        val displayName = if (relDir.isEmpty()) "$rawFolderName/$safeName" else "$rawFolderName/$relDir/$safeName"
                        attachments += buildChatAttachment(targetFile, mime, displayName, isFromAssistant = false)
                        totalBytes += bytes.size
                    }
                }
            }

            walk(rootDoc, "", 0)
            FolderImportResult(
                folderName = rawFolderName,
                attachments = attachments,
                skippedCount = skipped
            )
        }
    }

    suspend fun importFolderTreeToEnv(
        treeUri: Uri,
        targetEnv: WorkspaceEnvType,
        targetDirPath: String,
        internalProject: String = "default",
        sshServer: String? = null,
        maxFiles: Int = 200
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val rootDoc = DocumentFile.fromTreeUri(context, treeUri)
                ?: error("Cannot open selected folder")
            val rawFolderName = rootDoc.name?.trim().orEmpty()
                .replace(Regex("[\\\\/:*?\"<>|]"), "_")
                .ifBlank { "folder_${System.currentTimeMillis()}" }
            val destBase = joinEnvPath(targetEnv, targetDirPath, rawFolderName)
            createFolder(targetEnv, destBase, internalProject, sshServer).getOrThrow()
            var copied = 0
            var skipped = 0

            suspend fun walk(doc: DocumentFile, envDir: String, depth: Int) {
                if (depth > 6) return
                for (child in doc.listFiles()) {
                    val name = child.name?.trim().orEmpty()
                    if (name.isEmpty() || name == ".git" || name == "node_modules") continue
                    val safeName = name.replace("..", "_").replace('/', '_').replace('\\', '_')
                    val destChild = joinEnvPath(targetEnv, envDir, safeName)
                    if (child.isDirectory) {
                        createFolder(targetEnv, destChild, internalProject, sshServer).getOrThrow()
                        walk(child, destChild, depth + 1)
                    } else {
                        if (copied >= maxFiles) {
                            skipped++
                            continue
                        }
                        val stream = context.contentResolver.openInputStream(child.uri)
                        if (stream == null) {
                            skipped++
                            continue
                        }
                        stream.use { input ->
                            writeStreamToEnv(targetEnv, destChild, input, internalProject, sshServer)
                        }
                        copied++
                    }
                }
            }

            walk(rootDoc, destBase, 0)
            val skipNote = if (skipped > 0) " (skipped: $skipped)" else ""
            "Imported folder '$rawFolderName' ($copied files$skipNote) -> ${targetEnv.label}: $destBase"
        }
    }

    suspend fun attachWorkspaceFolderToChat(
        env: WorkspaceEnvType,
        folderPath: String,
        internalProject: String = "default",
        sshServer: String? = null,
        maxFiles: Int = 25,
        maxTotalBytes: Long = 64L * 1024 * 1024
    ): Result<FolderImportResult> = withContext(Dispatchers.IO) {
        runCatching {
            val folderName = folderPath.trimEnd('/').substringAfterLast('/').ifBlank { env.label }
            val attachments = mutableListOf<ChatAttachment>()
            var totalBytes = 0L
            var skipped = 0

            suspend fun walk(currentPath: String, relPrefix: String, depth: Int) {
                if (depth > 3) return
                val entries = listFiles(env, currentPath, internalProject, sshServer).getOrThrow()
                for (entry in entries) {
                    if (entry.name == ".git" || entry.name == "node_modules") continue
                    val rel = if (relPrefix.isEmpty()) entry.name else "$relPrefix/${entry.name}"
                    if (entry.isDirectory) {
                        walk(entry.path, rel, depth + 1)
                    } else {
                        if (attachments.size >= maxFiles) {
                            skipped++
                            continue
                        }
                        if (entry.sizeBytes > 32L * 1024 * 1024 || totalBytes + entry.sizeBytes > maxTotalBytes) {
                            skipped++
                            continue
                        }
                        val att = prepareAssistantOutgoingFile(env, entry.path, internalProject, sshServer).getOrNull()
                        if (att == null) {
                            skipped++
                            continue
                        }
                        attachments += att.copy(name = "$folderName/$rel", isFromAssistant = false)
                        totalBytes += att.sizeBytes
                    }
                }
            }

            walk(folderPath, "", 0)
            FolderImportResult(
                folderName = folderName,
                attachments = attachments,
                skippedCount = skipped
            )
        }
    }

    private fun resolveNonCollidingHomeFile(homeDir: File, fileName: String, bytes: ByteArray): File {
        val candidate = File(homeDir, fileName)
        if (!candidate.exists()) return candidate
        if (candidate.length() == bytes.size.toLong() && runCatching { candidate.readBytes().contentEquals(bytes) }.getOrDefault(false)) {
            return candidate
        }
        val dotIdx = fileName.lastIndexOf('.')
        val stem = if (dotIdx > 0) fileName.substring(0, dotIdx) else fileName
        val ext = if (dotIdx > 0) fileName.substring(dotIdx) else ""
        var counter = 1
        while (counter < 1000) {
            val alt = File(homeDir, "${stem}_$counter$ext")
            if (!alt.exists()) return alt
            counter++
        }
        return File(homeDir, "${System.currentTimeMillis()}_$fileName")
    }

    suspend fun prepareAssistantOutgoingFile(
        env: WorkspaceEnvType,
        path: String,
        internalProject: String = "default",
        sshServer: String? = null
    ): Result<ChatAttachment> = withContext(Dispatchers.IO) {
        runCatching {
            val bytes = readRawBytes(env, path, internalProject, sshServer).getOrThrow()
            val name = path.substringAfterLast('/').ifBlank { "artifact.bin" }
            val outFile = File(chatFilesDir, "ai_${System.currentTimeMillis()}_${name.replace("..", "_")}")
            outFile.writeBytes(bytes)
            buildChatAttachment(outFile, guessMime(name), name, isFromAssistant = true)
        }
    }

    data class InspectedImageResult(
        val attachment: ChatAttachment,
        val width: Int,
        val height: Int,
        val originalWidth: Int,
        val originalHeight: Int,
        val originalSizeBytes: Long
    )

    suspend fun prepareImageForInspection(
        env: WorkspaceEnvType,
        path: String,
        internalProject: String = "default",
        sshServer: String? = null,
        maxEdge: Int = 1280,
        quality: Int = 82,
        attachToChat: Boolean = false
    ): Result<InspectedImageResult> = withContext(Dispatchers.IO) {
        runCatching {
            val rawBytes = readRawBytes(env, path, internalProject, sshServer).getOrThrow()
            if (rawBytes.isEmpty()) error("Image file '$path' is empty (0 bytes)")
            val safeEdge = maxEdge.coerceIn(256, 2048)
            val safeQuality = quality.coerceIn(30, 95)
            val baseName = path.substringAfterLast('/').substringAfterLast('\\').ifBlank { "image.png" }
            val safeStem = baseName.substringBeforeLast('.').replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "image" }.take(40)
            val inspectDir = tempImagesDir(internalProject)

            val boundsOpts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, boundsOpts)
            val origW = boundsOpts.outWidth
            val origH = boundsOpts.outHeight

            val outFile: File
            val outMime: String
            val finalW: Int
            val finalH: Int

            if (origW > 0 && origH > 0) {
                var sampleSize = 1
                val maxOrig = maxOf(origW, origH)
                while (maxOrig / (sampleSize * 2) >= safeEdge) {
                    sampleSize *= 2
                }
                val decodeOpts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sampleSize }
                val decoded = android.graphics.BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts)
                    ?: error("Failed to decode image '$path'")
                val scaled = if (maxOf(decoded.width, decoded.height) > safeEdge) {
                    val ratio = safeEdge.toFloat() / maxOf(decoded.width, decoded.height).toFloat()
                    val tw = (decoded.width * ratio).toInt().coerceAtLeast(1)
                    val th = (decoded.height * ratio).toInt().coerceAtLeast(1)
                    android.graphics.Bitmap.createScaledBitmap(decoded, tw, th, true).also {
                        if (it !== decoded) decoded.recycle()
                    }
                } else {
                    decoded
                }
                finalW = scaled.width
                finalH = scaled.height
                val usePng = baseName.endsWith(".png", ignoreCase = true) && finalW * finalH <= 900_000
                val ext = if (usePng) "png" else "jpg"
                outMime = if (usePng) "image/png" else "image/jpeg"
                outFile = File(inspectDir, "inspect_${System.currentTimeMillis()}_${safeStem}.$ext")
                try {
                    java.io.FileOutputStream(outFile).use { fos ->
                        val fmt = if (usePng) android.graphics.Bitmap.CompressFormat.PNG else android.graphics.Bitmap.CompressFormat.JPEG
                        if (!scaled.compress(fmt, safeQuality, fos)) {
                            error("Failed to compress image '$path'")
                        }
                        fos.flush()
                    }
                } finally {
                    scaled.recycle()
                }
            } else {
                // Fallback for headless unit tests or raw image bytes when Android BitmapFactory isn't loaded.
                val tmp = File(inspectDir, "inspect_${System.currentTimeMillis()}_${baseName.replace("..", "_")}")
                tmp.writeBytes(rawBytes)
                val headerMime = detectImageMimeByHeader(tmp)
                    ?: guessMime(baseName).takeIf { it.startsWith("image/") }
                    ?: run {
                        tmp.delete()
                        error("File '$path' does not look like a supported image (png/jpg/webp/gif).")
                    }
                outFile = tmp
                outMime = headerMime
                finalW = 0
                finalH = 0
            }

            val att = buildChatAttachment(
                outFile,
                outMime,
                baseName,
                isFromAssistant = true
            ).copy(hiddenFromChatUi = !attachToChat)

            InspectedImageResult(
                attachment = att,
                width = finalW,
                height = finalH,
                originalWidth = origW,
                originalHeight = origH,
                originalSizeBytes = rawBytes.size.toLong()
            )
        }
    }

    suspend fun exportLocalFileToUri(localPath: String, targetUri: Uri): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val f = File(localPath)
            if (!f.exists()) error("Local file not found")
            writeStreamToSafUri(context, targetUri, guessMime(f.name)) { out ->
                f.inputStream().use { it.copyTo(out) }
            }
            Unit
        }
    }

    fun buildAttachmentFromLocalFile(
        file: File,
        isFromAssistant: Boolean = true,
        fallbackMime: String? = null
    ): ChatAttachment {
        val rawMime = fallbackMime?.takeIf { it.isNotBlank() && it != "application/octet-stream" }
            ?: guessMime(file.name).takeIf { it != "text/plain" || !isLikelyBinary(file.name) }
            ?: "application/octet-stream"
        return buildChatAttachment(file, rawMime, file.name, isFromAssistant = isFromAssistant)
    }

    private fun detectImageMimeByHeader(file: File): String? {
        if (!file.exists() || !file.isFile || file.length() < 4L) return null
        return runCatching {
            val buf = ByteArray(12)
            val n = file.inputStream().use { it.read(buf) }
            when {
                n >= 8 && buf[0] == 0x89.toByte() && buf[1] == 0x50.toByte() &&
                    buf[2] == 0x4E.toByte() && buf[3] == 0x47.toByte() -> "image/png"
                n >= 3 && buf[0] == 0xFF.toByte() && buf[1] == 0xD8.toByte() &&
                    buf[2] == 0xFF.toByte() -> "image/jpeg"
                n >= 12 && buf[0] == 'R'.code.toByte() && buf[1] == 'I'.code.toByte() &&
                    buf[2] == 'F'.code.toByte() && buf[3] == 'F'.code.toByte() &&
                    buf[8] == 'W'.code.toByte() && buf[9] == 'E'.code.toByte() &&
                    buf[10] == 'B'.code.toByte() && buf[11] == 'P'.code.toByte() -> "image/webp"
                n >= 6 && buf[0] == 'G'.code.toByte() && buf[1] == 'I'.code.toByte() &&
                    buf[2] == 'F'.code.toByte() && buf[3] == '8'.code.toByte() -> "image/gif"
                else -> null
            }
        }.getOrNull()
    }

    private fun buildChatAttachment(
        file: File,
        mime: String,
        name: String,
        isFromAssistant: Boolean
    ): ChatAttachment {
        val lowerName = name.lowercase()
        val headerImageMime = if (!mime.startsWith("image/")) detectImageMimeByHeader(file) else null
        val effectiveMime = when {
            headerImageMime != null -> headerImageMime
            mime == "application/octet-stream" || mime.isBlank() -> guessMime(name)
            else -> mime
        }
        val kind = when {
            effectiveMime.startsWith("image/") || lowerName.endsWithAny(".png", ".jpg", ".jpeg", ".webp", ".gif", ".bmp", ".heic", ".heif") -> AttachmentKind.IMAGE
            effectiveMime == "application/pdf" || lowerName.endsWith(".pdf") -> AttachmentKind.PDF
            effectiveMime.startsWith("video/") || lowerName.endsWithAny(".mp4", ".mkv", ".mov", ".webm", ".avi", ".3gp", ".m4v") -> AttachmentKind.VIDEO
            effectiveMime.startsWith("audio/") || lowerName.endsWithAny(".wav", ".mp3", ".m4a", ".ogg", ".flac", ".aac", ".opus") -> AttachmentKind.AUDIO
            !isLikelyBinary(name) && file.length() < 512 * 1024 -> AttachmentKind.CODE_TEXT
            else -> AttachmentKind.BINARY
        }
        val preview = when (kind) {
            AttachmentKind.CODE_TEXT -> runCatching { file.readText().take(8000) }.getOrNull()
            AttachmentKind.PDF -> runCatching { extractPdfText(file.readBytes(), name).take(8000) }.getOrNull()
            else -> null
        }
        return ChatAttachment(
            id = UUID.randomUUID().toString(),
            name = name,
            mimeType = effectiveMime,
            localPath = file.absolutePath,
            sizeBytes = file.length(),
            kind = kind,
            previewText = preview,
            isFromAssistant = isFromAssistant
        )
    }

    private fun queryDisplayName(uri: Uri): String? {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) return c.getString(0)
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun extractPdfText(bytes: ByteArray, path: String): String =
        extractPdfDetailed(bytes, path).first

    internal fun extractPdfDetailed(bytes: ByteArray, path: String): Pair<String, PdfReadProvenance> =
        formatPdfProvenance(InAppDocumentParser.parsePdf(bytes), path)

    internal fun formatPdfProvenance(parsed: ParsedDocumentResult, path: String): Pair<String, PdfReadProvenance> {
        val prov = PdfReadProvenance(
            extractionMethod = parsed.extractionMethod.ifBlank { "pdfbox_text_layer" },
            textLayerPresent = parsed.textLayerPresent,
            ocrUsed = parsed.ocrUsed,
            pageCount = parsed.pageCount,
            emptyPages = parsed.emptyPages,
            warning = parsed.warning
        )
        val formatted = buildString {
            append(
                "PDF '$path' (pages=${prov.pageCount}, extraction_method=${prov.extractionMethod}, " +
                    "text_layer_present=${prov.textLayerPresent}, ocr_used=${prov.ocrUsed}, empty_pages=${prov.emptyPages}):"
            )
            if (!prov.warning.isNullOrBlank()) {
                append("\nWarning: ${prov.warning}")
            }
            if (parsed.text.isNotBlank()) {
                append("\n\n")
                append(parsed.text)
            }
        }
        return formatted to prov
    }

    // Attachment metadata exposes an absolute localPath outside the project directory.
    // Only reads use this bridge; writes/deletes keep the existing project boundary.
    private fun chatAttachmentFile(path: String): File? {
        val candidate = File(path.trim())
        if (candidate.isAbsolute) {
            val file = candidate.canonicalFile
            val attachments = chatFilesDir.canonicalFile
            if (file == attachments || file.path.startsWith(attachments.path + File.separator)) return file
        }
        return null
    }

    private fun resolveInternalReadFile(root: File, path: String): File =
        chatAttachmentFile(path) ?: resolveSafeInternal(root, path)

    private fun resolveSafeInternal(root: File, relPath: String): File {
        require(chatAttachmentFile(relPath) == null) {
            "Chat attachments are read-only here. Copy the file into the workspace before editing."
        }
        val clean = relPath.trim().trimStart('/')
        val target = if (clean.isEmpty() || clean == ".") root else File(root, clean)
        val rootCanon = root.canonicalPath
        val targetCanon = target.canonicalPath
        if (targetCanon != rootCanon && !targetCanon.startsWith(rootCanon + File.separator)) {
            error("Path traversal outside workspace is not allowed: $relPath")
        }
        return target
    }

    private fun resolveSafeDeviceStorage(rawPath: String): File {
        val root = getDeviceStorageRoot()
        val rootCanon = root.canonicalPath
        var cleaned = rawPath.replace('\\', '/').trim()
        val prefixes = buildList {
            add(rootCanon.replace('\\', '/').trimEnd('/'))
            add("/storage/emulated/0")
            add("/sdcard")
            add("/storage/self/primary")
        }.distinct()
        for (prefix in prefixes) {
            if (cleaned.equals(prefix, ignoreCase = true)) {
                cleaned = ""
                break
            }
            if (cleaned.startsWith("$prefix/", ignoreCase = true)) {
                cleaned = cleaned.substring(prefix.length + 1)
                break
            }
        }
        cleaned = cleaned.trimStart('/')
        val target = if (cleaned.isEmpty() || cleaned == ".") root else File(root, cleaned)
        val targetCanon = target.canonicalPath
        if (targetCanon != rootCanon && !targetCanon.startsWith(rootCanon + File.separator)) {
            error("Path traversal outside Phone Storage is not allowed: $rawPath")
        }
        return target
    }

    private fun directTermuxFile(path: String): File {
        SharedTermuxRuntime.requireReady(context)
        val clean = path.trim()
        return when {
            clean.isEmpty() || clean == "~" -> File(SharedTermuxRuntime.HOME)
            clean.startsWith("~/") -> File(SharedTermuxRuntime.HOME, clean.removePrefix("~/"))
            clean.startsWith("/") -> File(clean)
            else -> File(SharedTermuxRuntime.HOME, clean)
        }.canonicalFile
    }

    private fun requireMutableTermuxItem(file: File) {
        val protected = listOf(File(SharedTermuxRuntime.HOME), File(SharedTermuxRuntime.PREFIX), workspacesRoot)
        check(protected.none { it.canonicalPath == file.path || it.canonicalPath.startsWith(file.path + File.separator) }) {
            "Cannot delete or move an environment root"
        }
    }

    private fun resolveRemotePath(baseDir: String, path: String): String {
        val clean = path.trim()
        val raw = when {
            clean.isEmpty() || clean == "." -> baseDir
            clean.startsWith("/") -> clean
            clean == "~" -> baseDir
            clean.startsWith("~/") -> "${baseDir.trimEnd('/')}/${clean.removePrefix("~/")}"
            else -> "${baseDir.trimEnd('/')}/${clean.trimStart('/')}"
        }
        return normalizePosixLexicalPath(raw)
    }

    private fun mkdirsSftp(sftp: ChannelSftp, path: String) {
        val norm = normalizePosixLexicalPath(path)
        if (norm.isBlank() || norm == "/") return
        if (runCatching { sftp.stat(norm).isDir }.getOrDefault(false)) return
        val parts = norm.split('/').filter { it.isNotBlank() }
        var cur = if (norm.startsWith("/")) "" else "."
        for (p in parts) {
            cur = if (cur == ".") p else "$cur/$p"
            try {
                sftp.stat(cur)
            } catch (e: SftpException) {
                if (e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) {
                    sftp.mkdir(cur)
                } else if (e.id != ChannelSftp.SSH_FX_PERMISSION_DENIED) {
                    throw e
                }
            }
        }
    }

    private fun normalizeSafPath(rawPath: String): String =
        normalizeSafRelativePath(rawPath, safRootUri?.toString())

    private fun resolveSafDocument(relPath: String, createDirs: Boolean): DocumentFile? {
        val uri = safRootUri ?: return null
        val normPath = normalizeSafRelativePath(relPath, uri.toString())
        var cur = DocumentFile.fromTreeUri(context, uri) ?: return null
        val parts = normPath.trim('/').split('/').filter { it.isNotBlank() }
        for (p in parts) {
            val next = cur.findFile(p)
            cur = next ?: if (createDirs) cur.createDirectory(p) ?: return null else return null
        }
        return cur
    }

    private fun countOccurrences(haystack: String, needle: String): Int {
        if (needle.isEmpty()) return 0
        var count = 0
        var idx = 0
        while (true) {
            val found = haystack.indexOf(needle, idx)
            if (found < 0) break
            count++
            idx = found + needle.length
        }
        return count
    }

    private fun String.endsWithAny(vararg suffixes: String): Boolean = suffixes.any { this.endsWith(it) }

    companion object {
        private val BINARY_EXT = setOf(
            "png", "jpg", "jpeg", "gif", "webp", "bmp", "ico", "mp3", "wav", "ogg", "m4a",
            "mp4", "mkv", "mov", "avi", "zip", "rar", "7z", "tar", "gz", "apk", "apks",
            "so", "dex", "class", "jar", "exe", "bin", "db", "sqlite", "ttf", "otf", "woff2", "gguf", "litertlm", "mnn"
        )

        fun isLikelyBinary(name: String): Boolean =
            name.substringAfterLast('.', "").lowercase() in BINARY_EXT

        fun looksBinaryBytes(bytes: ByteArray): Boolean {
            val sample = bytes.take(1024)
            return sample.any { it.toInt() == 0 }
        }

        fun guessMimeType(name: String): String = guessMime(name)

        fun guessMime(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "bmp" -> "image/bmp"
            "svg" -> "image/svg+xml"
            "heic" -> "image/heic"
            "heif" -> "image/heif"
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "mov" -> "video/quicktime"
            "webm" -> "video/webm"
            "avi" -> "video/x-msvideo"
            "3gp" -> "video/3gpp"
            "pdf" -> "application/pdf"
            "doc" -> "application/msword"
            "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "xls" -> "application/vnd.ms-excel"
            "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            "ppt" -> "application/vnd.ms-powerpoint"
            "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            "rtf" -> "application/rtf"
            "csv" -> "text/csv"
            "xml" -> "application/xml"
            "json" -> "application/json"
            "yaml", "yml" -> "application/x-yaml"
            "html", "htm" -> "text/html"
            "css" -> "text/css"
            "js", "mjs" -> "application/javascript"
            "md", "markdown" -> "text/markdown"
            "wav" -> "audio/wav"
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "ogg", "opus" -> "audio/ogg"
            "flac" -> "audio/flac"
            "aac" -> "audio/aac"
            "zip" -> "application/zip"
            "tar" -> "application/x-tar"
            "gz", "tgz" -> "application/gzip"
            "7z" -> "application/x-7z-compressed"
            "rar" -> "application/vnd.rar"
            else -> "text/plain"
        }

        fun decodeSafTreePath(uriString: String?): String? {
            if (uriString.isNullOrBlank()) return null
            val treePart = uriString
                .substringAfter("/tree/", missingDelimiterValue = "")
                .substringBefore("/document/")
                .substringBefore('?')
                .substringBefore('#')
            if (treePart.isBlank()) return null
            return runCatching {
                URLDecoder.decode(treePart.replace("+", "%2B"), "UTF-8")
            }.getOrDefault(treePart)
        }

        fun safUriToDisplayPath(uriString: String?): String? {
            val decoded = decodeSafTreePath(uriString) ?: return null
            return when {
                decoded.startsWith("primary:") -> {
                    val sub = decoded.removePrefix("primary:").trim('/')
                    if (sub.isBlank()) "/storage/emulated/0" else "/storage/emulated/0/$sub"
                }
                decoded.startsWith("home:") -> {
                    val sub = decoded.removePrefix("home:").trim('/')
                    if (sub.isBlank()) "/storage/emulated/0/Documents" else "/storage/emulated/0/Documents/$sub"
                }
                decoded.startsWith("raw:") -> decoded.removePrefix("raw:")
                decoded.contains(':') -> {
                    val vol = decoded.substringBefore(':')
                    val sub = decoded.substringAfter(':').trim('/')
                    if (sub.isBlank()) "/storage/$vol" else "/storage/$vol/$sub"
                }
                else -> decoded
            }
        }

        /**
         * Normalizes a user/agent-supplied SAF path relative to the selected SAF root URI.
         * Strips redundant absolute prefixes matching the SAF root (e.g. `/storage/emulated/0/Movies/docs`
         * or `/sdcard/Movies/docs` -> `docs` when SAF root is `primary:Movies`), and rejects absolute
         * Android filesystem paths outside the selected SAF folder instead of duplicating `/storage/emulated/0/...`.
         */
        fun normalizeSafRelativePath(rawPath: String, safRootUriString: String?): String {
            var cleaned = rawPath.replace('\\', '/').trim()
            if (cleaned.isEmpty() || cleaned == "." || cleaned == "./" || cleaned == "/") {
                return ""
            }
            while (cleaned.startsWith("./")) {
                cleaned = cleaned.removePrefix("./").trimStart('/')
            }

            if (cleaned.startsWith("/")) {
                val displayRoot = safUriToDisplayPath(safRootUriString)?.replace('\\', '/')?.trimEnd('/')
                val rootCandidates = buildList {
                    if (!displayRoot.isNullOrBlank()) {
                        add(displayRoot)
                        if (displayRoot.startsWith("/storage/emulated/0")) {
                            val tail = displayRoot.removePrefix("/storage/emulated/0")
                            add(if (tail.isEmpty()) "/sdcard" else "/sdcard$tail")
                            add(if (tail.isEmpty()) "/storage/self/primary" else "/storage/self/primary$tail")
                        }
                    }
                }.distinct()

                val normalizedAbs = "/" + cleaned.trim('/').split('/').filter { it.isNotBlank() }.joinToString("/")
                var matchedRelative: String? = null
                for (cand in rootCandidates) {
                    val normCand = "/" + cand.trim('/')
                    if (normalizedAbs.equals(normCand, ignoreCase = true)) {
                        matchedRelative = ""
                        break
                    }
                    val prefix = if (normCand == "/") "/" else "$normCand/"
                    if (normalizedAbs.startsWith(prefix, ignoreCase = true)) {
                        matchedRelative = normalizedAbs.substring(prefix.length)
                        break
                    }
                }

                if (matchedRelative != null) {
                    cleaned = matchedRelative
                } else {
                    val lower = normalizedAbs.lowercase()
                    val looksLikeAndroidFsRoot = lower.startsWith("/storage/") ||
                        lower == "/sdcard" || lower.startsWith("/sdcard/") ||
                        lower.startsWith("/mnt/") || lower.startsWith("/data/") ||
                        lower.startsWith("/system/") || lower.startsWith("/proc/")
                    if (looksLikeAndroidFsRoot) {
                        val rootHint = displayRoot ?: "(no SAF root selected)"
                        throw IllegalArgumentException(
                            "Absolute path '$rawPath' is outside the selected SAF folder '$rootHint'. Pass a relative path inside the SAF folder."
                        )
                    }
                    cleaned = normalizedAbs.trimStart('/')
                }
            }

            val segments = cleaned.trim('/').split('/').filter { it.isNotBlank() && it != "." }
            if (segments.any { it == ".." }) {
                throw IllegalArgumentException("Path traversal ('..') is not allowed in SAF path: $rawPath")
            }
            return segments.joinToString("/")
        }

        fun formatSafTreeLabel(uriString: String?): String {
            if (uriString.isNullOrBlank()) return "Not selected"
            val decoded = decodeSafTreePath(uriString) ?: return uriString
            return when {
                decoded.startsWith("primary:") -> {
                    val sub = decoded.removePrefix("primary:").trim('/')
                    if (sub.isBlank()) "Phone Storage (root)" else "Phone Storage / $sub"
                }
                decoded.startsWith("home:") -> {
                    val sub = decoded.removePrefix("home:").trim('/')
                    if (sub.isBlank()) "Documents" else "Documents / $sub"
                }
                decoded.startsWith("raw:") -> decoded.removePrefix("raw:")
                decoded.contains(':') -> {
                    val vol = decoded.substringBefore(':')
                    val sub = decoded.substringAfter(':').trim('/')
                    if (sub.isBlank()) "$vol (root)" else "$vol / $sub"
                }
                else -> decoded
            }
        }

        fun resolveExternalStoragePathFromSafDocumentId(
            authority: String?,
            documentId: String?,
            externalStorageRoot: String = "/storage/emulated/0"
        ): String? {
            val auth = authority?.trim()?.lowercase() ?: return null
            val rawId = documentId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val root = externalStorageRoot.trimEnd('/').ifEmpty { "/storage/emulated/0" }
            return when (auth) {
                "com.android.externalstorage.documents" -> {
                    val colon = rawId.indexOf(':')
                    if (colon < 0) return null
                    val volume = rawId.substring(0, colon)
                    val rel = rawId.substring(colon + 1).trimStart('/')
                    when {
                        volume.equals("primary", ignoreCase = true) ->
                            if (rel.isEmpty()) root else "$root/$rel"
                        volume.equals("home", ignoreCase = true) ->
                            if (rel.isEmpty()) "$root/Documents" else "$root/Documents/$rel"
                        volume.isNotBlank() ->
                            if (rel.isEmpty()) "/storage/$volume" else "/storage/$volume/$rel"
                        else -> null
                    }
                }
                "com.android.providers.downloads.documents" -> {
                    if (rawId.startsWith("raw:", ignoreCase = true)) {
                        rawId.substring(4).takeIf { it.startsWith("/") }
                    } else null
                }
                else -> null
            }
        }

        fun extractMediaStoreIdFromSafDocumentId(authority: String?, documentId: String?): Long? {
            val auth = authority?.trim()?.lowercase() ?: return null
            val rawId = documentId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return when (auth) {
                "com.android.providers.downloads.documents" -> when {
                    rawId.startsWith("msf:", ignoreCase = true) -> rawId.substring(4).toLongOrNull()
                    rawId.all { it.isDigit() } -> rawId.toLongOrNull()
                    else -> null
                }
                "com.android.providers.media.documents" -> {
                    val colon = rawId.indexOf(':')
                    if (colon > 0) rawId.substring(colon + 1).toLongOrNull() else null
                }
                else -> null
            }
        }

        fun resolveExternalStoragePathFromSafUri(context: Context, uri: Uri): String? {
            val docId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
                ?: uri.lastPathSegment
            val root = runCatching { Environment.getExternalStorageDirectory().absolutePath }
                .getOrDefault("/storage/emulated/0")
            resolveExternalStoragePathFromSafDocumentId(uri.authority, docId, root)?.let { return it }

            val mediaId = extractMediaStoreIdFromSafDocumentId(uri.authority, docId) ?: return null
            val queryUris = buildList {
                add(MediaStore.Files.getContentUri("external"))
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    add(MediaStore.Downloads.EXTERNAL_CONTENT_URI)
                }
            }
            for (collection in queryUris) {
                val found = runCatching {
                    val cols = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        arrayOf(
                            MediaStore.MediaColumns.DATA,
                            MediaStore.MediaColumns.RELATIVE_PATH,
                            MediaStore.MediaColumns.DISPLAY_NAME
                        )
                    } else {
                        arrayOf(MediaStore.MediaColumns.DATA)
                    }
                    context.contentResolver.query(
                        collection,
                        cols,
                        "${MediaStore.MediaColumns._ID}=?",
                        arrayOf(mediaId.toString()),
                        null
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val dataIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                            val dataPath = if (dataIdx >= 0) cursor.getString(dataIdx) else null
                            if (!dataPath.isNullOrBlank()) return@use dataPath
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                val relIdx = cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                                val nameIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                                val rel = if (relIdx >= 0) cursor.getString(relIdx)?.trim('/') else null
                                val name = if (nameIdx >= 0) cursor.getString(nameIdx)?.trim('/') else null
                                if (!name.isNullOrBlank()) {
                                    val prefix = root.trimEnd('/')
                                    return@use if (rel.isNullOrBlank()) "$prefix/$name" else "$prefix/$rel/$name"
                                }
                            }
                        }
                        null
                    }
                }.getOrNull()
                if (!found.isNullOrBlank()) return found
            }
            return null
        }

        private class CountingOutputStream(private val delegate: OutputStream) : OutputStream() {
            var bytesWritten: Long = 0L
                private set

            override fun write(b: Int) {
                delegate.write(b)
                bytesWritten++
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                delegate.write(b, off, len)
                bytesWritten += len.toLong()
            }

            override fun flush() {
                delegate.flush()
            }
        }

        /**
         * Writes content to a SAF [targetUri] using `"wt"` + `AutoCloseOutputStream` + `fd.sync()`,
         * then forces Android MediaStore / MediaScanner re-indexing so Chrome's `<input type="file">`
         * and DocumentsUI immediately see the real file size instead of a cached `0 B`.
         */
        suspend fun <R> writeStreamToSafUri(
            context: Context,
            targetUri: Uri,
            mimeType: String? = null,
            writer: suspend (OutputStream) -> R
        ): R {
            val resolver = context.contentResolver
            var writtenBytes = 0L
            val result: R
            val pfd = runCatching { resolver.openFileDescriptor(targetUri, "wt") }.getOrNull()
            if (pfd != null) {
                result = ParcelFileDescriptor.AutoCloseOutputStream(pfd).use { baseOut ->
                    val counting = CountingOutputStream(baseOut)
                    val r = writer(counting)
                    counting.flush()
                    baseOut.flush()
                    runCatching { pfd.fileDescriptor.sync() }
                    writtenBytes = counting.bytesWritten
                    r
                }
            } else {
                val fallback = resolver.openOutputStream(targetUri, "wt")
                    ?: resolver.openOutputStream(targetUri)
                    ?: error("Failed to open output stream for $targetUri")
                result = fallback.use { baseOut ->
                    val counting = CountingOutputStream(baseOut)
                    val r = writer(counting)
                    counting.flush()
                    baseOut.flush()
                    writtenBytes = counting.bytesWritten
                    r
                }
            }
            notifySafFileWritten(context, targetUri, writtenBytes, mimeType)
            return result
        }

        fun writeBytesToSafUri(
            context: Context,
            targetUri: Uri,
            bytes: ByteArray,
            mimeType: String? = null
        ): Long {
            val resolver = context.contentResolver
            val pfd = runCatching { resolver.openFileDescriptor(targetUri, "wt") }.getOrNull()
            if (pfd != null) {
                ParcelFileDescriptor.AutoCloseOutputStream(pfd).use { baseOut ->
                    baseOut.write(bytes)
                    baseOut.flush()
                    runCatching { pfd.fileDescriptor.sync() }
                }
            } else {
                val fallback = resolver.openOutputStream(targetUri, "wt")
                    ?: resolver.openOutputStream(targetUri)
                    ?: error("Failed to open output stream for $targetUri")
                fallback.use { baseOut ->
                    baseOut.write(bytes)
                    baseOut.flush()
                }
            }
            notifySafFileWritten(context, targetUri, bytes.size.toLong(), mimeType)
            return bytes.size.toLong()
        }

        fun notifySafFileWritten(
            context: Context,
            targetUri: Uri,
            writtenBytes: Long = -1L,
            mimeType: String? = null
        ) {
            val resolver = context.contentResolver
            runCatching { resolver.notifyChange(targetUri, null) }

            val docId = runCatching { DocumentsContract.getDocumentId(targetUri) }.getOrNull()
                ?: targetUri.lastPathSegment
            val mediaId = extractMediaStoreIdFromSafDocumentId(targetUri.authority, docId)
            val realPath = runCatching { resolveExternalStoragePathFromSafUri(context, targetUri) }.getOrNull()
            val diskSize = realPath?.let { path ->
                runCatching { File(path).takeIf { it.exists() && it.isFile }?.length() }.getOrNull()
            } ?: -1L
            val effectiveSize = if (diskSize > 0L) diskSize else writtenBytes

            if (effectiveSize >= 0L) {
                val nowSec = System.currentTimeMillis() / 1000L
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.SIZE, effectiveSize)
                    put(MediaStore.MediaColumns.DATE_MODIFIED, nowSec)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        put(MediaStore.MediaColumns.IS_PENDING, 0)
                    }
                }
                if (mediaId != null) {
                    runCatching {
                        val fileUri = ContentUris.withAppendedId(MediaStore.Files.getContentUri("external"), mediaId)
                        resolver.update(fileUri, values, null, null)
                        resolver.notifyChange(fileUri, null)
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        runCatching {
                            val dlUri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, mediaId)
                            resolver.update(dlUri, values, null, null)
                            resolver.notifyChange(dlUri, null)
                        }
                    }
                }
                if (!realPath.isNullOrBlank()) {
                    runCatching {
                        resolver.update(
                            MediaStore.Files.getContentUri("external"),
                            values,
                            "${MediaStore.MediaColumns.DATA}=?",
                            arrayOf(realPath)
                        )
                    }
                }
            }

            if (!realPath.isNullOrBlank()) {
                runCatching {
                    // Pass null mimeTypes so Android's ModernMediaScanner re-stats the real file size
                    // and updates MediaStore/DocumentsUI asynchronously without stalling batch transfers.
                    MediaScannerConnection.scanFile(
                        context.applicationContext,
                        arrayOf(realPath),
                        null
                    ) { _, scannedUri ->
                        if (scannedUri != null) {
                            runCatching { resolver.notifyChange(scannedUri, null) }
                        }
                    }
                }
                runCatching { resolver.notifyChange(targetUri, null) }
            }
        }

        fun encodeSnapshotEnv(env: WorkspaceEnvType, sshServer: String?): String {
            val cleanSsh = sshServer?.trim()?.takeIf { it.isNotEmpty() }
            return if (env == WorkspaceEnvType.TERMUX_SSH && cleanSsh != null) "${env.id}@$cleanSsh" else env.id
        }

        fun decodeSnapshotEnv(raw: String): Pair<WorkspaceEnvType, String?> {
            val env = WorkspaceEnvType.fromId(raw)
            val ssh = if (env == WorkspaceEnvType.TERMUX_SSH && raw.contains('@')) {
                raw.substringAfter('@').trim().takeIf { it.isNotEmpty() }
            } else null
            return env to ssh
        }

        /**
         * Splits text into logical lines matching standard POSIX/editor line counting:
         * a trailing newline terminates the last line rather than creating a phantom extra line.
         * Shared by `file_read` and `file_info` so both always report the exact same line count.
         */
        fun splitLogicalLines(text: String): List<String> {
            if (text.isEmpty()) return emptyList()
            val raw = text.lines()
            return if (text.endsWith("\n") || text.endsWith("\r")) raw.dropLast(1) else raw
        }

        fun escapeSftpGlob(path: String): String {
            val sb = StringBuilder(path.length)
            for (ch in path) {
                if (ch == '\\' || ch == '*' || ch == '?') sb.append('\\')
                sb.append(ch)
            }
            return sb.toString()
        }

        fun normalizePosixLexicalPath(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return ""
            val absolute = trimmed.startsWith("/")
            val stack = ArrayDeque<String>()
            for (seg in trimmed.split('/')) {
                when {
                    seg.isEmpty() || seg == "." -> continue
                    seg == ".." -> {
                        if (stack.isNotEmpty() && stack.last() != "..") {
                            stack.removeLast()
                        } else if (!absolute) {
                            stack.addLast("..")
                        }
                    }
                    else -> stack.addLast(seg)
                }
            }
            val joined = stack.joinToString("/")
            return if (absolute) {
                if (joined.isEmpty()) "/" else "/$joined"
            } else {
                joined.ifEmpty { "." }
            }
        }

        fun sanitizeUploadFileName(rawName: String?, fallback: String): String {
            val rawBase = rawName.orEmpty()
                .replace('\u0000', '_')
                .substringAfterLast('/')
                .substringAfterLast('\\')
                .trim()
            if (rawBase.isEmpty() || rawBase == "." || rawBase == "..") return fallback
            val base = rawBase.replace("..", "_").trim()
            return if (base.isEmpty() || base == ".") fallback else base
        }

        const val TEMP_ROOT_REL = "_temp"
        const val TEMP_BROWSER_REL = "_temp/browser"
        const val TEMP_SCRAPED_REL = "_temp/scraped"
        const val TEMP_IMAGES_REL = "_temp/images"
        const val TEMP_DOWNLOADS_REL = "_temp/downloads"
        const val TEMP_EXPORTS_REL = "_temp/exports"
        const val TEMP_TERMUX_PACKAGES_NAME = "termux_packages.txt"
        const val TEMP_TERMUX_PACKAGES_REL = "_temp/termux_packages.txt"
    }
}
