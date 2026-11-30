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
    val snapshotId: String? = null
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
                        val entries = sftp.ls(remoteDir) as List<ChannelSftp.LsEntry>
                        entries.filter { it.filename != "." && it.filename != ".." }
                            .sortedWith(compareByDescending<ChannelSftp.LsEntry> { it.attrs.isDir }
                                .thenBy { it.filename.lowercase() })
                            .map { e ->
                                val full = if (remoteDir == "/") "/${e.filename}" else "$remoteDir/${e.filename}"
                                val mod = e.attrs.mTime * 1000L
                                WorkspaceFileItem(
                                    name = e.filename,
                                    path = full,
                                    isDirectory = e.attrs.isDir,
                                    sizeBytes = e.attrs.size,
                                    lastModified = mod,
                                    envType = env,
                                    createdAt = mod
                                )
                            }
                    }
                }
                WorkspaceEnvType.SAF -> {
                    val normPath = normalizeSafPath(path)
                    val dirDoc = resolveSafDocument(normPath, createDirs = false)
                        ?: error("No SAF folder selected or path not found: $path")
                    if (!dirDoc.isDirectory) error("Path is not a directory: $path")
                    dirDoc.listFiles()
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

    suspend fun searchCodebase(
        env: WorkspaceEnvType,
        query: String,
        internalProject: String = "default",
        maxMatches: Int = 60,
        sshServer: String? = null,
        contextLines: Int = 0
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            if (query.isBlank()) error("Search query cannot be empty")
            when (env) {
                WorkspaceEnvType.INTERNAL, WorkspaceEnvType.DEVICE_STORAGE -> {
                    val root = if (env == WorkspaceEnvType.DEVICE_STORAGE) {
                        getDeviceStorageRoot()
                    } else {
                        getInternalProjectDir(internalProject)
                    }
                    val baseCanon = root.canonicalFile
                    val hits = mutableListOf<String>()
                    root.walkTopDown()
                        .maxDepth(if (env == WorkspaceEnvType.DEVICE_STORAGE) 5 else Int.MAX_VALUE)
                        .onEnter { dir ->
                            dir.name != ".git" && dir.name != "node_modules" &&
                                !(env == WorkspaceEnvType.DEVICE_STORAGE && dir.parentFile?.canonicalFile == baseCanon && dir.name == "Android")
                        }
                        .filter { it.isFile && it.length() < 2 * 1024 * 1024 && !isLikelyBinary(it.name) }
                        .forEach { file ->
                            if (hits.size >= maxMatches) return@forEach
                            val rel = file.canonicalFile.relativeTo(baseCanon).invariantSeparatorsPath
                            runCatching {
                                if (contextLines > 0) {
                                    val all = file.readLines()
                                    all.forEachIndexed { idx, line ->
                                        if (hits.size < maxMatches && line.contains(query, ignoreCase = true)) {
                                            val from = (idx - contextLines).coerceAtLeast(0)
                                            val to = (idx + contextLines).coerceAtMost(all.lastIndex)
                                            hits += (from..to).joinToString("\n") { i ->
                                                "$rel:${i + 1}${if (i == idx) ">" else " "} ${all[i].take(200)}"
                                            } + "\n--"
                                        }
                                    }
                                } else {
                                    file.bufferedReader().useLines { seq ->
                                        seq.forEachIndexed { idx, line ->
                                            if (hits.size < maxMatches && line.contains(query, ignoreCase = true)) {
                                                hits += "$rel:${idx + 1}: ${line.trim().take(180)}"
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    if (hits.isEmpty()) "No matches found for '$query'." else hits.joinToString("\n")
                }
                WorkspaceEnvType.TERMUX_SSH -> {
                    val ctxFlag = if (contextLines > 0) "-C ${contextLines.coerceAtMost(20)} " else ""
                    val cmd = "grep -rnIi $ctxFlag--exclude-dir=.git --exclude-dir=node_modules --exclude-dir=build " +
                        "${TermuxBridge.shellSingleQuote(query)} . | head -n $maxMatches"
                    val res = termuxBridge.runCommand(cmd, timeoutSeconds = 20, serverHint = sshServer)
                    if (res.error != null) error(res.error)
                    res.stdout.ifBlank { "No matches found for '$query'." }
                }
                WorkspaceEnvType.SAF -> {
                    val files = searchFiles(WorkspaceEnvType.SAF, "", internalProject, 120).getOrThrow()
                    val hits = mutableListOf<String>()
                    for (rel in files) {
                        if (hits.size >= maxMatches) break
                        if (isLikelyBinary(rel)) continue
                        val text = readRawBytes(WorkspaceEnvType.SAF, rel, internalProject).getOrNull()
                            ?.toString(Charsets.UTF_8) ?: continue
                        text.lines().forEachIndexed { idx, line ->
                            if (hits.size < maxMatches && line.contains(query, ignoreCase = true)) {
                                hits += "$rel:${idx + 1}: ${line.trim().take(180)}"
                            }
                        }
                    }
                    if (hits.isEmpty()) "No matches found for '$query'." else hits.joinToString("\n")
                }
            }
        }
    }

    suspend fun readFile(
        env: WorkspaceEnvType,
        path: String,
        offsetLine: Int = 1,
        limitLines: Int = 300,
        internalProject: String = "default",
        sshServer: String? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val bytes = readRawBytes(env, path, internalProject, sshServer).getOrThrow()
            if (path.lowercase().endsWith(".pdf")) {
                return@runCatching extractPdfText(bytes, path)
            }
            if (isLikelyBinary(path) || looksBinaryBytes(bytes)) {
                error("File '$path' is binary (${bytes.size} bytes). Use send_file_to_chat or a specialized tool.")
            }
            val text = bytes.toString(Charsets.UTF_8)
            val lines = text.lines()
            val start = (offsetLine - 1).coerceAtLeast(0)
            if (start >= lines.size && lines.isNotEmpty()) {
                return@runCatching "File '$path' has ${lines.size} lines, offset $offsetLine is out of bounds."
            }
            val end = (start + limitLines.coerceIn(1, 1500)).coerceAtMost(lines.size)
            val slice = (start until end).joinToString("\n") { i -> "${i + 1}| ${lines[i]}" }
            "File: $path (lines ${start + 1}..$end of ${lines.size})\n$slice"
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
            val dst = resolveSafeInternal(root, archivePath.ifBlank { defaultName })
            val dstPath = dst.absolutePath.let { if (it.lowercase().endsWith(".zip")) it else "$it.zip" }
            val dstFile = File(dstPath)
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
                    val target = resolveSafeInternal(root, path)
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
                        sftp.get(remote, out)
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
        dryRun: Boolean = false
    ): Result<WriteOrEditResult> = withContext(Dispatchers.IO) {
        runCatching {
            val prevBytes = readRawBytes(env, path, internalProject, sshServer).getOrNull()
            val existed = prevBytes != null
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

            writeRawBytes(env, path, content.toByteArray(Charsets.UTF_8), internalProject, sshServer).getOrThrow()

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
                            envType = env.id,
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
                snapshotId = snapId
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
        dryRun: Boolean = false
    ): Result<WriteOrEditResult> = withContext(Dispatchers.IO) {
        runCatching {
            val current = readRawText(env, path, internalProject, sshServer).getOrThrow()
            val match = TolerantEdit.apply(current, oldString, newString, path)
            val updated = match.updated
            if (dryRun) {
                return@runCatching WriteOrEditResult(
                    message = "DRY RUN: nothing written to '$path'." + match.note + " Review the diff, then call again without dry_run.",
                    diffText = DiffUtils.generateUnifiedDiff(path, current, updated),
                    snapshotId = null
                )
            }
            writeRawBytes(env, path, updated.toByteArray(Charsets.UTF_8), internalProject, sshServer).getOrThrow()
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
                            envType = env.id,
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
                snapshotId = snapId
            )
        }
    }

    fun sha256Hex(bytes: ByteArray): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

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
                            envType = env.id,
                            filePath = path,
                            fileExistedBefore = true,
                            previousContent = current,
                            newContent = applied.text,
                            diffPreview = diff
                        )
                    )
                )
            }
            WriteOrEditResult(
                message = "Patched '$path': ${applied.hunks} hunk(s), new sha256 ${sha256Hex(newBytes)}.$noteText",
                diffText = diff,
                snapshotId = snapId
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
        sshServer: String? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val prev = readRawBytes(env, path, internalProject, sshServer).getOrNull() ?: ByteArray(0)
            if (prev.isNotEmpty() && looksBinaryBytes(prev)) error("'$path' looks binary; file_append works on text files only.")
            val needsBreak = ensureNewline && prev.isNotEmpty() && prev.last() != '\n'.code.toByte()
            val add = ((if (needsBreak) "\n" else "") + text).toByteArray(Charsets.UTF_8)
            writeRawBytes(env, path, prev + add, internalProject, sshServer).getOrThrow()
            "Appended ${add.size} bytes to '$path'${if (prev.isEmpty()) " (created)" else ""}; size now ${prev.size + add.size} bytes."
        }
    }

    /** System notification posted on behalf of the agent (notify_user tool). Returns false without permission. */
    fun postAgentNotification(title: String, text: String, level: String): Boolean {
        val nm = context.getSystemService(android.content.Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager ?: return false
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) return false
        val channelId = "forgemind_agent_messages"
        if (android.os.Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(channelId) == null) {
            nm.createNotificationChannel(
                android.app.NotificationChannel(channelId, "Сообщения агента", android.app.NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
        val pi = launch?.let {
            android.app.PendingIntent.getActivity(context, 7101, it, android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val heading = title.ifBlank {
            when (level) { "success" -> "Агент: готово"; "warning" -> "Агент: нужно внимание"; "error" -> "Агент: ошибка"; else -> "Агент" }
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
        return com.forgemind.app.agent.TermuxDeleteApproval.snapshot(WorkspaceEnvType.fromId(snapshot.envType),
            snapshot.fileExistedBefore, snapshot.previousContent != null)
    }

    suspend fun previewSnapshotRestore(
        snapshotId: String,
        internalProject: String = "default"
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val snap = snapshotDao.getById(snapshotId) ?: error("Snapshot not found: $snapshotId")
            val env = WorkspaceEnvType.fromId(snap.envType)
            val currentBytes = readRawBytes(env, snap.filePath, internalProject).getOrNull()
            val currentText = currentBytes?.toString(Charsets.UTF_8).orEmpty()
            val targetText = if (snap.fileExistedBefore) snap.previousContent.orEmpty() else ""
            buildString {
                appendLine("=== DRY RUN snapshot_restore: id=${snap.id} ===")
                appendLine("Target: ${snap.envType}:${snap.filePath} | existedBefore=${snap.fileExistedBefore} | restored=${snap.restored}")
                if (!snap.fileExistedBefore) {
                    appendLine("Action: file did not exist before edit; restore would DELETE '${snap.filePath}' (${currentBytes?.size ?: 0} bytes currently).")
                } else if (snap.previousContent == null) {
                    appendLine("Action: CANNOT restore automatically — previous file content exceeded SQLite row limit and was omitted from the snapshot.")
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
        dryRun: Boolean = false
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val ids = snapshotIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            require(ids.isNotEmpty()) { "Provide at least one snapshot_id" }
            val lines = mutableListOf<String>()
            var okCount = 0
            var failCount = 0
            for (id in ids) {
                val r = if (dryRun) {
                    previewSnapshotRestore(id, internalProject)
                } else {
                    restoreSnapshot(id, internalProject, userConfirmed)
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

    suspend fun restoreSnapshot(snapshotId: String, internalProject: String = "default", userConfirmed: Boolean = false): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val snap = snapshotDao.getById(snapshotId) ?: error("Snapshot not found")
                val env = WorkspaceEnvType.fromId(snap.envType)
                if (snap.fileExistedBefore) {
                    val prev = snap.previousContent
                        ?: error("Snapshot '${snap.filePath}' omitted full previous content (file exceeded SQLite row limit) and cannot be restored automatically.")
                    writeRawBytes(env, snap.filePath, prev.toByteArray(Charsets.UTF_8), internalProject).getOrThrow()
                } else {
                    deleteFile(env, snap.filePath, internalProject, userConfirmed = userConfirmed).getOrThrow()
                }
                snapshotDao.markRestored(snapshotId)
                "Reverted: ${snap.filePath}"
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
                        sftp.put(ByteArrayInputStream(bytes), remote, ChannelSftp.OVERWRITE)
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
        userConfirmed: Boolean = false
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            if (env == WorkspaceEnvType.TERMUX_SSH) require(userConfirmed) { "Deletion in Termux requires explicit user confirmation" }
            if (env == WorkspaceEnvType.TERMUX_SSH && termuxBridge.usesRemoteBridge(sshServer) && termuxBridge.remote.available()) {
                termuxBridge.remote.files("delete", termuxBridge.remotePath(path, sshServer), confirmed = userConfirmed)
                return@runCatching "Deleted in Termux: $path"
            }
            if (env == WorkspaceEnvType.TERMUX_SSH && termuxBridge.usesSharedTerminal(sshServer)) {
                val file = directTermuxFile(path)
                requireMutableTermuxItem(file)
                check(file.exists() && file.deleteRecursively()) { "Could not delete: $path" }
                return@runCatching "Deleted in Termux: $path"
            }
            val clean = path.trim()
            if (clean.isEmpty() || clean == "." || clean == "./" || clean == "/" || clean == "~") {
                error("Cannot delete the environment root directory ('$path')")
            }
            when (env) {
                WorkspaceEnvType.INTERNAL -> {
                    val root = getInternalProjectDir(internalProject)
                    val target = resolveSafeInternal(root, clean)
                    if (target.canonicalFile == root.canonicalFile) error("Cannot delete workspace root")
                    if (!target.exists()) error("File or folder not found: $path")
                    if (!target.deleteRecursively()) error("Failed to delete: $path")
                    "Deleted: $path"
                }
                WorkspaceEnvType.DEVICE_STORAGE -> {
                    val root = getDeviceStorageRoot()
                    val target = resolveSafeDeviceStorage(clean)
                    if (target.canonicalFile == root.canonicalFile) error("Cannot delete Phone Storage root")
                    if (!target.exists()) error("File or folder not found in Phone Storage: $path")
                    if (!target.deleteRecursively()) error("Failed to delete in Phone Storage: $path")
                    "Deleted in Phone Storage: $path"
                }
                WorkspaceEnvType.TERMUX_SSH -> {
                    val remote = termuxBridge.withSftp(sshServer) { _, baseDir ->
                        val resolved = resolveRemotePath(baseDir, clean)
                        if (resolved.trimEnd('/') == baseDir.trimEnd('/') || resolved.trimEnd('/') == "/") {
                            error("Cannot delete SSH project root: $resolved")
                        }
                        resolved
                    }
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
                        runCatching { target.readLines().size }.getOrNull()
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
                    val res = termuxBridge.runCommand(
                        "ls -ld --full-time ${TermuxBridge.shellSingleQuote(remote)} 2>/dev/null || stat ${TermuxBridge.shellSingleQuote(remote)}",
                        timeoutSeconds = 12,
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
                    val dstParent = dstRemote.substringBeforeLast('/', "")
                    val mkdirPrefix = if (dstParent.isNotBlank()) "mkdir -p ${TermuxBridge.shellSingleQuote(dstParent)} && " else ""
                    val res = termuxBridge.runCommand(
                        "${mkdirPrefix}mv ${TermuxBridge.shellSingleQuote(srcRemote)} ${TermuxBridge.shellSingleQuote(dstRemote)}",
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
                    val srcParent = srcClean.substringBeforeLast('/', "")
                    val dstParent = dstClean.substringBeforeLast('/', "")
                    val doc = resolveSafDocument(srcClean, createDirs = false) ?: error("SAF source not found: $sourcePath")
                    if (srcParent == dstParent) {
                        val newName = dstClean.substringAfterLast('/')
                        if (!doc.renameTo(newName)) error("Failed to rename SAF item")
                        "Renamed in SAF: '$srcClean' -> '$dstClean'"
                    } else {
                        if (doc.isDirectory) error("Moving folders across SAF directories is not supported — move files individually")
                        val bytes = readRawBytes(WorkspaceEnvType.SAF, srcClean, internalProject).getOrThrow()
                        writeRawBytes(WorkspaceEnvType.SAF, dstClean, bytes, internalProject).getOrThrow()
                        doc.delete()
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
            val srcIsDir = isDirectoryItem(sourceEnv, sourcePath, internalProject, sourceSshServer)
            if (srcIsDir) {
                if (sourceEnv == targetEnv && sourceSshServer == targetSshServer) {
                    val normSrc = sourcePath.trim().trimEnd('/')
                    val normDst = targetPath.trim().trimEnd('/')
                    if (normDst == normSrc || normDst.startsWith("$normSrc/")) {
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
                if (move && sourceEnv == targetEnv && sourceSshServer == targetSshServer) {
                    return@runCatching moveOrRenameFile(
                        env = sourceEnv,
                        sourcePath = sourcePath,
                        targetPath = targetPath,
                        internalProject = internalProject,
                        sshServer = sourceSshServer
                    ).getOrThrow()
                }
                val data = readRawBytes(sourceEnv, sourcePath, internalProject, sourceSshServer).getOrThrow()
                writeRawBytes(targetEnv, targetPath, data, internalProject, targetSshServer).getOrThrow()
                if (move && !(sourceEnv == targetEnv && sourceSshServer == targetSshServer && sourcePath.trim() == targetPath.trim())) {
                    deleteFile(sourceEnv, sourcePath, internalProject, sourceSshServer, userConfirmed).getOrThrow()
                }
                val verb = if (move) "Moved" else "Transferred"
                "$verb ${data.size} bytes from ${sourceEnv.label}:$sourcePath to ${targetEnv.label}:$targetPath"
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
                val bytes = readRawBytes(sourceEnv, child.path, internalProject, sourceSshServer).getOrThrow()
                writeRawBytes(targetEnv, destChildPath, bytes, internalProject, targetSshServer).getOrThrow()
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
            val fileName = queryDisplayName(uri) ?: "uploaded_${System.currentTimeMillis()}"
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: error("Failed to read selected file")
            val dest = if (targetDirPath.isBlank()) fileName else "${targetDirPath.trimEnd('/')}/$fileName"
            writeRawBytes(targetEnv, dest, bytes, internalProject, sshServer).getOrThrow()
            "Uploaded '$fileName' (${bytes.size} bytes) -> ${targetEnv.label}: $dest"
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
                        val bytes = context.contentResolver.openInputStream(child.uri)?.use { it.readBytes() }
                        if (bytes == null) {
                            skipped++
                            continue
                        }
                        writeRawBytes(targetEnv, destChild, bytes, internalProject, sshServer).getOrThrow()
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
        runCatching {
            PDDocument.load(bytes).use { doc ->
                val text = PDFTextStripper().getText(doc)
                "PDF '$path' (${doc.numberOfPages} pages):\n\n$text"
            }
        }.getOrElse { "PDF read error for '$path': ${it.message}" }

    private fun resolveSafeInternal(root: File, relPath: String): File {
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
        return when {
            clean.isEmpty() || clean == "." -> baseDir
            clean.startsWith("/") -> clean
            clean.startsWith("~/") -> "${baseDir.trimEnd('/')}/${clean.removePrefix("~/")}"
            else -> "${baseDir.trimEnd('/')}/${clean.trimStart('/')}"
        }
    }

    private fun mkdirsSftp(sftp: ChannelSftp, path: String) {
        val parts = path.split('/').filter { it.isNotBlank() }
        var cur = if (path.startsWith("/")) "" else "."
        for (p in parts) {
            cur = "$cur/$p"
            try {
                sftp.stat(cur)
            } catch (_: SftpException) {
                sftp.mkdir(cur)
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
                    val latch = CountDownLatch(1)
                    // Pass null mimeTypes so Android's ModernMediaScanner re-stats the real file size
                    // and updates MediaStore/DocumentsUI cleanly for Chrome's file picker.
                    MediaScannerConnection.scanFile(
                        context.applicationContext,
                        arrayOf(realPath),
                        null
                    ) { _, scannedUri ->
                        if (scannedUri != null) {
                            runCatching { resolver.notifyChange(scannedUri, null) }
                        }
                        latch.countDown()
                    }
                    latch.await(1500, TimeUnit.MILLISECONDS)
                }
                runCatching { resolver.notifyChange(targetUri, null) }
            }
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
