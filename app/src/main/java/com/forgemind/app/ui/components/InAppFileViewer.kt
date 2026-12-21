package com.forgemind.app.ui.components

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Base64
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import com.forgemind.app.R
import com.forgemind.app.bridge.InAppDocumentParser
import com.forgemind.app.data.model.AttachmentKind
import com.forgemind.app.data.model.ChatAttachment
import com.forgemind.app.ui.EditorTabKind
import com.forgemind.app.ui.OpenEditorTab
import com.forgemind.app.ui.formatByteCount
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.MonoFont
import com.forgemind.app.llm.LlmHttpFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import com.forgemind.app.ui.theme.ForgeType
import com.forgemind.app.ui.theme.ForgeRadius
import com.forgemind.app.ui.theme.FmIcons

fun openLocalFileExternally(
    context: Context,
    file: File,
    mimeType: String,
    displayName: String,
    onError: (String) -> Unit
) {
    if (!file.exists()) {
        onError(context.getString(R.string.file_not_found_name, displayName))
        return
    }
    runCatching {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType.ifBlank { "*/*" })
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, context.getString(R.string.open_file_name, displayName)))
    }.onFailure {
        onError(context.getString(R.string.no_app_to_open, it.message.orEmpty()))
    }
}

fun shareLocalFileExternally(
    context: Context,
    file: File,
    mimeType: String,
    displayName: String,
    onError: (String) -> Unit
) {
    if (!file.exists()) {
        onError(context.getString(R.string.file_not_found_name, displayName))
        return
    }
    runCatching {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType.ifBlank { "*/*" }
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, context.getString(R.string.share_file_name, displayName)))
    }.onFailure {
        onError(context.getString(R.string.share_failed, it.message.orEmpty()))
    }
}

@Composable
fun ZoomableImageBox(
    imageFile: File,
    contentDescription: String?,
    modifier: Modifier = Modifier
) {
    var scale by remember(imageFile.absolutePath) { mutableFloatStateOf(1f) }
    var offset by remember(imageFile.absolutePath) { mutableStateOf(Offset.Zero) }

    Box(
        modifier = modifier
            .background(Color(0xFF0A0D12))
            .pointerInput(imageFile.absolutePath) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val nextScale = (scale * zoom).coerceIn(1f, 5f)
                    scale = nextScale
                    offset = if (nextScale <= 1.02f) {
                        Offset.Zero
                    } else {
                        offset + pan
                    }
                }
            }
            .pointerInput(imageFile.absolutePath) {
                detectTapGestures(
                    onDoubleTap = {
                        if (scale > 1.2f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            scale = 2.5f
                        }
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        AsyncImage(
            model = imageFile,
            contentDescription = contentDescription,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .padding(8.dp)
                .graphicsLayer(
                    scaleX = scale,
                    scaleY = scale,
                    translationX = offset.x,
                    translationY = offset.y
                )
        )

        if (scale > 1.05f) {
            Surface(
                color = Color.Black.copy(alpha = 0.72f),
                shape = ForgeRadius.ShapeL,
                onClick = {
                    scale = 1f
                    offset = Offset.Zero
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 14.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(FmIcons.Refresh, null, tint = Color.White, modifier = Modifier.size(14.dp))
                    Text(
                        text = "${String.format(Locale.US, "%.1fx", scale)} • ${stringResource(R.string.viewer_zoom_reset)}",
                        color = Color.White,
                        fontSize = ForgeType.Caption
                    )
                }
            }
        }
    }
}

@Composable
fun PdfInAppPane(
    pdfFile: File,
    extractedText: String,
    onOpenExternal: () -> Unit,
    onCopyText: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var showTextMode by remember(pdfFile.absolutePath) { mutableStateOf(false) }
    val renderMutex = remember(pdfFile.absolutePath) { Mutex() }
    val rendererClosed = remember(pdfFile.absolutePath) { java.util.concurrent.atomic.AtomicBoolean(false) }
    var rendererState by remember(pdfFile.absolutePath) { mutableStateOf<Pair<ParcelFileDescriptor, PdfRenderer>?>(null) }
    var openingRenderer by remember(pdfFile.absolutePath) { mutableStateOf(true) }

    LaunchedEffect(pdfFile.absolutePath) {
        openingRenderer = true
        val opened = withContext(Dispatchers.IO) {
            runCatching {
                val fd = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
                val renderer = PdfRenderer(fd)
                fd to renderer
            }.getOrNull()
        }
        if (rendererClosed.get()) {
            withContext(Dispatchers.IO) {
                runCatching { opened?.second?.close() }
                runCatching { opened?.first?.close() }
            }
        } else {
            rendererState = opened
        }
        openingRenderer = false
    }

    DisposableEffect(pdfFile.absolutePath) {
        onDispose {
            rendererClosed.set(true)
            val pair = rendererState
            rendererState = null
            if (pair != null) {
                kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
                    renderMutex.withLock {
                        runCatching { pair.second.close() }
                        runCatching { pair.first.close() }
                    }
                }
            }
        }
    }

    val pageCount = rendererState?.second?.pageCount ?: 0

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(ForgeColors.SurfaceDark)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (pageCount > 0) {
                FilterChip(
                    selected = !showTextMode,
                    onClick = { showTextMode = false },
                    label = { Text(stringResource(R.string.viewer_tab_pages) + " ($pageCount)", fontSize = ForgeType.Caption) }
                )
            }
            FilterChip(
                selected = showTextMode || (!openingRenderer && pageCount == 0),
                onClick = { showTextMode = true },
                label = { Text(stringResource(R.string.viewer_tab_text), fontSize = ForgeType.Caption) }
            )
            Spacer(modifier = Modifier.weight(1f))
            if (showTextMode && extractedText.isNotBlank()) {
                IconButton(onClick = { onCopyText(extractedText) }, modifier = Modifier.size(32.dp)) {
                    Icon(FmIcons.Copy, stringResource(R.string.action_copy), tint = ForgeColors.AccentBlue, modifier = Modifier.size(17.dp))
                }
            }
            IconButton(onClick = onOpenExternal, modifier = Modifier.size(32.dp)) {
                Icon(FmIcons.OpenExternal, stringResource(R.string.viewer_open_external), tint = ForgeColors.TextSecondary, modifier = Modifier.size(18.dp))
            }
        }
        HorizontalDivider(color = ForgeColors.BorderSubtle)

        if (openingRenderer && !showTextMode) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(modifier = Modifier.size(28.dp))
            }
        } else if (showTextMode || rendererState == null || pageCount == 0) {
            PlainDocumentReader(
                text = extractedText,
                modifier = Modifier.fillMaxSize(),
                onOpenExternal = onOpenExternal
            )
        } else {
            val renderer = rendererState!!.second
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFF0E1218)),
                contentPadding = PaddingValues(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(pageCount) { index ->
                    PdfPageCard(
                        renderer = renderer,
                        mutex = renderMutex,
                        closed = rendererClosed,
                        pageIndex = index,
                        totalPages = pageCount
                    )
                }
            }
        }
    }
}

@Composable
private fun PdfPageCard(
    renderer: PdfRenderer,
    mutex: Mutex,
    closed: java.util.concurrent.atomic.AtomicBoolean,
    pageIndex: Int,
    totalPages: Int
) {
    val pageBitmap by produceState<Bitmap?>(initialValue = null, renderer, pageIndex) {
        value = withContext(Dispatchers.IO) {
            mutex.withLock {
                if (closed.get()) return@withLock null
                runCatching {
                    renderer.openPage(pageIndex).use { page ->
                        val pw = page.width.coerceAtLeast(1)
                        val ph = page.height.coerceAtLeast(1)
                        var targetWidth = 1120
                        var scale = targetWidth.toFloat() / pw
                        var targetHeight = (ph * scale).toInt().coerceAtLeast(1)
                        if (targetHeight > 2800) {
                            scale = 2800f / ph
                            targetHeight = 2800
                            targetWidth = (pw * scale).toInt().coerceIn(64, 1120)
                        }
                        val bmp = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
                        Canvas(bmp).drawColor(AndroidColor.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bmp
                    }
                }.getOrNull()
            }
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.viewer_page_fmt, pageIndex + 1, totalPages),
            fontSize = ForgeType.Caption,
            color = ForgeColors.TextSecondary,
            modifier = Modifier.padding(bottom = 4.dp, start = 2.dp)
        )
        Surface(
            color = Color.White,
            shape = ForgeRadius.ShapeS,
            shadowElevation = 2.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            val bmp = pageBitmap
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = stringResource(R.string.viewer_page_fmt, pageIndex + 1, totalPages),
                    contentScale = ContentScale.FillWidth,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(bmp.width.toFloat() / bmp.height.coerceAtLeast(1))
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(220.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp))
                }
            }
        }
    }
}

@Composable
fun PlainDocumentReader(
    text: String,
    modifier: Modifier = Modifier,
    isMarkdown: Boolean = false,
    onCopyCode: (String) -> Unit = {},
    onOpenExternal: (() -> Unit)? = null
) {
    var searchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }

    Column(modifier = modifier.fillMaxSize()) {
        if (!isMarkdown) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End
            ) {
                if (searchOpen) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text(stringResource(R.string.files_find_hint), fontSize = ForgeType.Caption) },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 6.dp)
                    )
                }
                IconButton(onClick = { searchOpen = !searchOpen; if (!searchOpen) searchQuery = "" }, modifier = Modifier.size(32.dp)) {
                    Icon(FmIcons.Search, stringResource(R.string.files_search_in_file), tint = ForgeColors.TextSecondary, modifier = Modifier.size(18.dp))
                }
            }
        }

        if (text.isBlank()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(FmIcons.FileDoc, null, tint = ForgeColors.TextSecondary, modifier = Modifier.size(40.dp))
                    Text(stringResource(R.string.viewer_empty_doc), color = ForgeColors.TextSecondary, fontSize = ForgeType.Meta)
                    if (onOpenExternal != null) {
                        OutlinedButton(onClick = onOpenExternal) {
                            Icon(FmIcons.OpenExternal, null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.viewer_open_external), fontSize = ForgeType.Meta)
                        }
                    }
                }
            }
        } else {
            val filteredText = remember(text, searchQuery) {
                if (searchQuery.isBlank()) text
                else text.lines()
                    .filter { it.contains(searchQuery, ignoreCase = true) }
                    .joinToString("\n")
            }
            SelectionContainer {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(14.dp)
                ) {
                    if (isMarkdown) {
                        RichMarkdownText(markdown = filteredText, onCopyCode = onCopyCode)
                    } else {
                        Text(
                            text = filteredText,
                            fontSize = ForgeType.Meta,
                            lineHeight = 20.sp,
                            fontFamily = MonoFont,
                            color = ForgeColors.TextPrimary
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun InAppFileTabViewer(
    tab: OpenEditorTab,
    onAttachToChat: () -> Unit,
    onCopyText: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val cacheFile = remember(tab.localCachePath) { tab.localCachePath?.let { File(it) } }
    val copiedToast = stringResource(R.string.copied_to_clipboard)

    fun openExternal() {
        if (cacheFile != null) {
            openLocalFileExternally(context, cacheFile, tab.mimeType, tab.title) { err ->
                onCopyText(err)
            }
        }
    }

    fun shareFile() {
        if (cacheFile != null) {
            shareLocalFileExternally(context, cacheFile, tab.mimeType, tab.title) { err ->
                onCopyText(err)
            }
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        // Header toolbar for non-code tabs (Image / PDF / Document / Archive / Binary)
        Surface(color = ForgeColors.SurfaceDark) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = tab.title,
                        fontSize = ForgeType.Meta,
                        fontWeight = FontWeight.SemiBold,
                        color = ForgeColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = listOfNotNull(
                            formatByteCount(tab.sizeBytes),
                            tab.subtitle
                        ).joinToString(" • "),
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (tab.content.isNotBlank()) {
                    IconButton(
                        onClick = {
                            copyToClipboard(context, tab.title, tab.content)
                            onCopyText(copiedToast)
                        },
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(FmIcons.Copy, stringResource(R.string.action_copy), tint = ForgeColors.AccentBlue, modifier = Modifier.size(18.dp))
                    }
                }
                IconButton(onClick = onAttachToChat, modifier = Modifier.size(34.dp)) {
                    Icon(FmIcons.Send, stringResource(R.string.files_attach_chat), tint = ForgeColors.AccentEmerald, modifier = Modifier.size(18.dp))
                }
                if (cacheFile != null) {
                    IconButton(onClick = { openExternal() }, modifier = Modifier.size(34.dp)) {
                        Icon(FmIcons.OpenExternal, stringResource(R.string.viewer_open_external), tint = ForgeColors.TextPrimary, modifier = Modifier.size(18.dp))
                    }
                    IconButton(onClick = { shareFile() }, modifier = Modifier.size(34.dp)) {
                        Icon(FmIcons.Share, stringResource(R.string.action_share), tint = ForgeColors.AccentBlue, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
        HorizontalDivider(color = ForgeColors.BorderSubtle)

        when (tab.kind) {
            EditorTabKind.IMAGE -> {
                if (cacheFile != null && cacheFile.exists()) {
                    ZoomableImageBox(
                        imageFile = cacheFile,
                        contentDescription = tab.title,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    )
                } else {
                    PlainDocumentReader(text = "", onOpenExternal = { openExternal() })
                }
            }

            EditorTabKind.PDF -> {
                if (cacheFile != null && cacheFile.exists()) {
                    PdfInAppPane(
                        pdfFile = cacheFile,
                        extractedText = tab.content,
                        onOpenExternal = { openExternal() },
                        onCopyText = { txt ->
                            copyToClipboard(context, tab.title, txt)
                            onCopyText(copiedToast)
                        },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    )
                } else {
                    PlainDocumentReader(
                        text = tab.content,
                        modifier = Modifier.weight(1f),
                        onOpenExternal = { openExternal() }
                    )
                }
            }

            EditorTabKind.DOCUMENT, EditorTabKind.ARCHIVE -> {
                PlainDocumentReader(
                    text = tab.content,
                    isMarkdown = false,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    onOpenExternal = if (cacheFile != null) ({ openExternal() }) else null
                )
            }

            EditorTabKind.BINARY -> {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(Icons.Rounded.InsertDriveFile, null, tint = ForgeColors.AccentAmber, modifier = Modifier.size(48.dp))
                        Text(stringResource(R.string.viewer_binary_title), fontSize = ForgeType.Title, fontWeight = FontWeight.Bold, color = ForgeColors.TextPrimary)
                        Text(
                            text = "${tab.title} (${formatByteCount(tab.sizeBytes)} • ${tab.mimeType})",
                            fontSize = ForgeType.Meta,
                            color = ForgeColors.AccentBlue
                        )
                        Text(
                            text = stringResource(R.string.viewer_binary_desc),
                            fontSize = ForgeType.Meta,
                            color = ForgeColors.TextSecondary
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(onClick = onAttachToChat) {
                                Icon(FmIcons.Send, null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.files_attach_chat), fontSize = ForgeType.Caption)
                            }
                            if (cacheFile != null) {
                                OutlinedButton(onClick = { openExternal() }) {
                                    Icon(FmIcons.OpenExternal, null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(R.string.action_open), fontSize = ForgeType.Caption)
                                }
                            }
                        }
                    }
                }
            }

            else -> Unit
        }
    }
}

object ChatImageGalleryHelper {
    private val imageHttpClient by lazy {
        LlmHttpFactory.baseClientBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .build()
    }

    data class MaterializedImage(
        val file: File,
        val mimeType: String,
        val displayName: String
    )

    fun resolveCoilModel(source: String): Any {
        val trimmed = source.trim()
        if (trimmed.startsWith("data:image", ignoreCase = true)) {
            val comma = trimmed.indexOf(',')
            if (comma > 0) {
                val payload = trimmed.substring(comma + 1).trim()
                val decoded = runCatching { Base64.decode(payload, Base64.DEFAULT) }.getOrNull()
                if (decoded != null && decoded.isNotEmpty()) return decoded
            }
        }
        if (trimmed.startsWith("file://", ignoreCase = true)) {
            val path = runCatching { Uri.parse(trimmed).path }.getOrNull()
            if (!path.isNullOrBlank()) return File(path)
        }
        if (trimmed.startsWith("/") || File(trimmed).exists()) {
            return File(trimmed)
        }
        return trimmed
    }

    private fun guessImageMimeAndExt(hintNameOrUrl: String, headerMime: String? = null, bytes: ByteArray? = null): Pair<String, String> {
        val headerClean = headerMime?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
        if (headerClean.startsWith("image/")) {
            val ext = when {
                headerClean.contains("png") -> "png"
                headerClean.contains("webp") -> "webp"
                headerClean.contains("gif") -> "gif"
                headerClean.contains("svg") -> "svg"
                else -> "jpg"
            }
            return headerClean to ext
        }
        if (bytes != null && bytes.size >= 12) {
            if (bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() && bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()) {
                return "image/png" to "png"
            }
            if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()) {
                return "image/jpeg" to "jpg"
            }
            if (bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte()) {
                return "image/webp" to "webp"
            }
            if (bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[2] == 'F'.code.toByte()) {
                return "image/gif" to "gif"
            }
        }
        val cleanUrl = hintNameOrUrl.substringBefore('?').substringBefore('#').lowercase(Locale.US)
        return when {
            cleanUrl.endsWith(".png") -> "image/png" to "png"
            cleanUrl.endsWith(".webp") -> "image/webp" to "webp"
            cleanUrl.endsWith(".gif") -> "image/gif" to "gif"
            cleanUrl.endsWith(".svg") -> "image/svg+xml" to "svg"
            else -> "image/jpeg" to "jpg"
        }
    }

    private fun buildCleanFileName(suggestedName: String, fallbackExt: String): String {
        val raw = suggestedName
            .substringBefore('?')
            .substringBefore('#')
            .substringAfterLast('/')
            .trim()
            .replace(Regex("[^a-zA-Z0-9._\\-а-яА-ЯёЁіІїЇєЄґҐ]"), "_")
            .trim('_')
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        if (raw.isBlank() || raw.length > 80 || raw.startsWith("data_image", ignoreCase = true)) {
            return "ForgeMind_$stamp.$fallbackExt"
        }
        return if (raw.contains('.')) raw else "${raw}.$fallbackExt"
    }

    suspend fun materializeImage(
        context: Context,
        source: String,
        suggestedName: String = ""
    ): Result<MaterializedImage> = withContext(Dispatchers.IO) {
        runCatching {
            val trimmed = source.trim()
            require(trimmed.isNotEmpty()) { "Empty image source" }

            when {
                trimmed.startsWith("data:image", ignoreCase = true) -> {
                    val header = trimmed.substringBefore(',')
                    val mimePart = header.removePrefix("data:").substringBefore(';').ifBlank { "image/png" }
                    val payload = trimmed.substringAfter(',', "")
                    val bytes = Base64.decode(payload, Base64.DEFAULT)
                    require(bytes.isNotEmpty()) { "Empty base64 image" }
                    val (mime, ext) = guessImageMimeAndExt(suggestedName, mimePart, bytes)
                    val name = buildCleanFileName(suggestedName, ext)
                    val cacheFile = File(context.cacheDir, "chat_img_${trimmed.hashCode().toUInt()}_$name")
                    cacheFile.writeBytes(bytes)
                    MaterializedImage(cacheFile, mime, name)
                }

                trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true) -> {
                    val req = Request.Builder()
                        .url(trimmed)
                        .header("User-Agent", "Mozilla/5.0 (Android 14; Mobile) ForgeMind/1.0")
                        .get()
                        .build()
                    imageHttpClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) error("HTTP ${resp.code}")
                        val bytes = resp.body?.bytes() ?: error("Empty image body")
                        require(bytes.isNotEmpty()) { "Empty image body" }
                        val (mime, ext) = guessImageMimeAndExt(
                            suggestedName.ifBlank { trimmed },
                            resp.header("Content-Type"),
                            bytes
                        )
                        val name = buildCleanFileName(suggestedName.ifBlank { trimmed }, ext)
                        val cacheFile = File(context.cacheDir, "chat_img_${trimmed.hashCode().toUInt()}_$name")
                        cacheFile.writeBytes(bytes)
                        MaterializedImage(cacheFile, mime, name)
                    }
                }

                trimmed.startsWith("content://", ignoreCase = true) -> {
                    val uri = Uri.parse(trimmed)
                    val crMime = context.contentResolver.getType(uri)
                    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: error("Cannot read content URI")
                    val (mime, ext) = guessImageMimeAndExt(suggestedName, crMime, bytes)
                    val name = buildCleanFileName(suggestedName, ext)
                    val cacheFile = File(context.cacheDir, "chat_img_${trimmed.hashCode().toUInt()}_$name")
                    cacheFile.writeBytes(bytes)
                    MaterializedImage(cacheFile, mime, name)
                }

                else -> {
                    val file = if (trimmed.startsWith("file://", ignoreCase = true)) {
                        File(Uri.parse(trimmed).path ?: trimmed.removePrefix("file://"))
                    } else {
                        File(trimmed)
                    }
                    require(file.exists() && file.length() > 0L) {
                        context.getString(R.string.file_not_found_name, suggestedName.ifBlank { file.name })
                    }
                    val head = ByteArray(minOf(16, file.length().toInt()))
                    file.inputStream().use { it.read(head) }
                    val (mime, ext) = guessImageMimeAndExt(suggestedName.ifBlank { file.name }, null, head)
                    val name = buildCleanFileName(suggestedName.ifBlank { file.name }, ext)
                    MaterializedImage(file, mime, name)
                }
            }
        }
    }

    suspend fun saveToGallery(
        context: Context,
        source: String,
        suggestedName: String = ""
    ): Result<String> = withContext(Dispatchers.IO) {
        materializeImage(context, source, suggestedName).mapCatching { img ->
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, img.displayName)
                put(MediaStore.Images.Media.MIME_TYPE, img.mimeType)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/ForgeMind")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }
            val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            } else {
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            }
            val itemUri = resolver.insert(collection, values)
                ?: error("MediaStore rejected ${img.displayName}")
            try {
                resolver.openOutputStream(itemUri)?.use { out ->
                    img.file.inputStream().use { inp -> inp.copyTo(out) }
                } ?: error("Cannot open Gallery output stream")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val doneValues = ContentValues().apply {
                        put(MediaStore.Images.Media.IS_PENDING, 0)
                    }
                    resolver.update(itemUri, doneValues, null, null)
                }
            } catch (t: Throwable) {
                runCatching { resolver.delete(itemUri, null, null) }
                throw t
            }
            img.displayName
        }
    }

    fun triggerDownloadWithToast(
        context: Context,
        scope: kotlinx.coroutines.CoroutineScope,
        source: String,
        suggestedName: String = "",
        onFeedback: ((String) -> Unit)? = null
    ) {
        val isRemote = source.startsWith("http://", ignoreCase = true) || source.startsWith("https://", ignoreCase = true)
        if (isRemote) {
            Toast.makeText(context, context.getString(R.string.image_saving_toast), Toast.LENGTH_SHORT).show()
        }
        scope.launch {
            saveToGallery(context, source, suggestedName).fold(
                onSuccess = { savedName ->
                    val msg = context.getString(R.string.image_saved_gallery_fmt, savedName)
                    if (onFeedback != null) onFeedback(msg)
                    else Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                },
                onFailure = { err ->
                    val msg = context.getString(R.string.image_save_failed_fmt, err.message.orEmpty())
                    if (onFeedback != null) onFeedback(msg)
                    else Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                }
            )
        }
    }
}

@Composable
fun FullscreenChatImageDialog(
    imageSource: String,
    title: String,
    onDismiss: () -> Unit,
    onFeedback: (String) -> Unit,
    images: List<ChatImagePreview> = emptyList()
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val gallery = images.ifEmpty { listOf(ChatImagePreview(imageSource, title)) }
    val initialPage = remember(imageSource, title) {
        gallery.indexOfFirst { it.source == imageSource && it.title == title }.coerceAtLeast(0)
    }
    val pager = rememberPagerState(initialPage = initialPage, pageCount = { gallery.size })
    val currentImage = gallery[pager.currentPage.coerceIn(gallery.indices)]
    var zoomedSource by remember { mutableStateOf<String?>(null) }
    var displayedScale by remember { mutableFloatStateOf(1f) }
    var resetZoom by remember { mutableIntStateOf(0) }

    LaunchedEffect(pager.currentPage, currentImage.source) { zoomedSource = null; displayedScale = 1f }
    var showChrome by remember { mutableStateOf(true) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
            contentAlignment = Alignment.Center
        ) {
            HorizontalPager(
                state = pager,
                userScrollEnabled = zoomedSource != currentImage.source,
                key = { page -> "$page:${gallery[page].source}" },
                modifier = Modifier.fillMaxSize()
            ) { page ->
                val image = gallery[page]
                var scale by remember(image.source) { mutableFloatStateOf(1f) }
                var offset by remember(image.source) { mutableStateOf(Offset.Zero) }
                LaunchedEffect(pager.currentPage, resetZoom) {
                    scale = 1f; offset = Offset.Zero
                    if(page == pager.currentPage) { displayedScale = 1f; zoomedSource = null }
                }
                val transform = rememberTransformableState { zoom, pan, _ ->
                    scale = (scale * zoom).coerceIn(1f, 6f)
                    offset = if(scale <= 1.02f) Offset.Zero else offset + pan
                    if(page == pager.currentPage) { displayedScale = scale; zoomedSource = image.source.takeIf { scale > 1.02f } }
                }
                AsyncImage(
                    model = remember(image.source) { ChatImageGalleryHelper.resolveCoilModel(image.source) },
                    contentDescription = image.title,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                        .transformable(state = transform, canPan = { scale > 1.02f })
                        .pointerInput(image.source) {
                            detectTapGestures(onTap = { showChrome = !showChrome }, onDoubleTap = {
                                scale = if(scale > 1.2f) 1f else 2.8f
                                offset = Offset.Zero
                                displayedScale = scale
                                zoomedSource = image.source.takeIf { scale > 1.02f }
                            })
                        }.graphicsLayer(
                        scaleX = if (page == pager.currentPage) scale else 1f,
                        scaleY = if (page == pager.currentPage) scale else 1f,
                        translationX = if (page == pager.currentPage) offset.x else 0f,
                        translationY = if (page == pager.currentPage) offset.y else 0f
                    )
                )
            }

            AnimatedVisibility(
                visible = showChrome,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.TopCenter)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.62f))
                        .statusBarsPadding()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = currentImage.title.ifBlank { "Image" },
                        color = Color.White,
                        fontSize = ForgeType.Meta,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (gallery.size > 1) Text(
                        stringResource(R.string.attachment_gallery_position, pager.currentPage + 1, gallery.size),
                        color = Color.White,
                        fontSize = ForgeType.Caption
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .size(38.dp)
                            .background(Color.White.copy(alpha = 0.14f), CircleShape)
                    ) {
                        Icon(FmIcons.Close, stringResource(R.string.action_close), tint = Color.White)
                    }
                }
            }

            AnimatedVisibility(
                visible = showChrome,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.BottomCenter)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.68f))
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (gallery.size > 1) {
                        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                            IconButton(
                                enabled = pager.currentPage > 0,
                                onClick = { scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } }
                            ) {
                                Icon(FmIcons.ChevronLeft, stringResource(R.string.attachment_gallery_previous), tint = Color.White.copy(alpha = if (pager.currentPage > 0) 1f else .3f))
                            }
                            IconButton(
                                enabled = pager.currentPage < gallery.lastIndex,
                                onClick = { scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } }
                            ) {
                                Icon(FmIcons.ChevronRight, stringResource(R.string.attachment_gallery_next), tint = Color.White.copy(alpha = if (pager.currentPage < gallery.lastIndex) 1f else .3f))
                            }
                        }
                    }
                    if (displayedScale > 1.05f) {
                        Surface(
                            color = Color.White.copy(alpha = 0.15f),
                            shape = ForgeRadius.ShapeM,
                            onClick = {
                                resetZoom++
                                displayedScale = 1f
                                zoomedSource = null
                            }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(FmIcons.Refresh, null, tint = Color.White, modifier = Modifier.size(14.dp))
                                Text(
                                    text = "${String.format(Locale.US, "%.1fx", displayedScale)} • ${stringResource(R.string.viewer_zoom_reset)}",
                                    color = Color.White,
                                    fontSize = ForgeType.Caption
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = {
                                ChatImageGalleryHelper.triggerDownloadWithToast(
                                    context = context,
                                    scope = scope,
                                    source = currentImage.source,
                                    suggestedName = currentImage.title,
                                    onFeedback = onFeedback
                                )
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ForgeColors.AccentEmerald,
                                contentColor = Color(0xFF06130E)
                            ),
                            shape = ForgeRadius.ShapeS,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(FmIcons.Download, null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.image_download_btn),
                                fontWeight = FontWeight.SemiBold,
                                fontSize = ForgeType.Meta
                            )
                        }

                        IconButton(
                            onClick = {
                                scope.launch {
                                    ChatImageGalleryHelper.materializeImage(context, currentImage.source, currentImage.title).fold(
                                        onSuccess = { img ->
                                            shareLocalFileExternally(context, img.file, img.mimeType, img.displayName, onFeedback)
                                        },
                                        onFailure = { err ->
                                            onFeedback(context.getString(R.string.share_failed, err.message.orEmpty()))
                                        }
                                    )
                                }
                            },
                            modifier = Modifier
                                .size(42.dp)
                                .background(Color.White.copy(alpha = 0.14f), CircleShape)
                        ) {
                            Icon(FmIcons.Share, stringResource(R.string.action_share), tint = Color.White)
                        }

                        IconButton(
                            onClick = {
                                scope.launch {
                                    ChatImageGalleryHelper.materializeImage(context, currentImage.source, currentImage.title).fold(
                                        onSuccess = { img ->
                                            openLocalFileExternally(context, img.file, img.mimeType, img.displayName, onFeedback)
                                        },
                                        onFailure = { err ->
                                            onFeedback(context.getString(R.string.no_app_to_open, err.message.orEmpty()))
                                        }
                                    )
                                }
                            },
                            modifier = Modifier
                                .size(42.dp)
                                .background(Color.White.copy(alpha = 0.14f), CircleShape)
                        ) {
                            Icon(FmIcons.OpenExternal, stringResource(R.string.viewer_open_external), tint = Color.White)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun InAppAttachmentViewerDialog(
    attachment: ChatAttachment,
    onDismiss: () -> Unit,
    onSave: () -> Unit,
    onShare: () -> Unit,
    onError: (String) -> Unit
) {
    val context = LocalContext.current
    val file = remember(attachment.localPath) { File(attachment.localPath) }
    val copiedMsg = stringResource(R.string.copied_to_clipboard)
    val isImage = attachment.kind == AttachmentKind.IMAGE || InAppDocumentParser.isImageExtension(attachment.name)
    if (isImage) {
        FullscreenChatImageDialog(
            imageSource = attachment.localPath,
            title = attachment.name,
            onDismiss = onDismiss,
            onFeedback = onError
        )
        return
    }
    val isPdf = attachment.kind == AttachmentKind.PDF || InAppDocumentParser.isPdfExtension(attachment.name)
    val isMarkdown = InAppDocumentParser.isMarkdownExtension(attachment.name)

    val loadedText by produceState<String?>(initialValue = attachment.previewText, attachment.localPath) {
        if (value == null && file.exists()) {
            value = withContext(Dispatchers.IO) {
                runCatching {
                    val maxPreviewBytes = 16 * 1024 * 1024
                    if (file.length() > maxPreviewBytes.toLong()) {
                        return@runCatching ""
                    }
                    val bytes = file.inputStream().use {
                        com.forgemind.app.data.knowledge.KnowledgeSourceStore.readBounded(it, maxPreviewBytes)
                    }
                    when {
                        isPdf -> InAppDocumentParser.parsePdf(bytes).text
                        InAppDocumentParser.isOfficeDocumentExtension(attachment.name) ->
                            InAppDocumentParser.parseOfficeOrStructuredDocument(attachment.name, bytes).text
                        InAppDocumentParser.isArchiveExtension(attachment.name) ->
                            InAppDocumentParser.listArchiveEntries(bytes).text
                        !com.forgemind.app.bridge.WorkspaceManager.looksBinaryBytes(bytes) ->
                            bytes.toString(Charsets.UTF_8)
                        else -> ""
                    }
                }.getOrDefault("")
            }
        }
    }

    RestoreDialogDensity {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            color = ForgeColors.BgDeep,
            modifier = Modifier.fillMaxSize()
        ) {
            Column(modifier = Modifier.fillMaxSize().navigationBarsPadding()) {
                Surface(color = ForgeColors.SurfaceDark) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (isPdf) FmIcons.FilePdf else FmIcons.FileDoc,
                            contentDescription = null,
                            tint = ForgeColors.AccentBlue,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = attachment.name,
                                fontSize = ForgeType.Body,
                                fontWeight = FontWeight.SemiBold,
                                color = ForgeColors.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = formatByteCount(attachment.sizeBytes),
                                fontSize = ForgeType.Caption,
                                color = ForgeColors.TextSecondary
                            )
                        }
                        IconButton(onClick = onSave) {
                            Icon(FmIcons.Download, stringResource(R.string.action_save), tint = ForgeColors.AccentEmerald)
                        }
                        IconButton(onClick = { openLocalFileExternally(context, file, attachment.mimeType, attachment.name, onError) }) {
                            Icon(FmIcons.OpenExternal, stringResource(R.string.viewer_open_external), tint = ForgeColors.TextPrimary)
                        }
                        IconButton(onClick = onShare) {
                            Icon(FmIcons.Share, stringResource(R.string.action_share), tint = ForgeColors.AccentBlue)
                        }
                        IconButton(onClick = onDismiss) {
                            Icon(FmIcons.Close, stringResource(R.string.action_close), tint = ForgeColors.TextSecondary)
                        }
                    }
                }
                HorizontalDivider(color = ForgeColors.BorderSubtle)
                if (isPdf && file.exists()) {
                    PdfInAppPane(
                        pdfFile = file,
                        extractedText = loadedText.orEmpty(),
                        onOpenExternal = { openLocalFileExternally(context, file, attachment.mimeType, attachment.name, onError) },
                        onCopyText = { txt ->
                            copyToClipboard(context, attachment.name, txt)
                            onError(copiedMsg)
                        },
                        modifier = Modifier.weight(1f)
                    )
                } else if (loadedText == null && file.exists()) {
                    Box(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = ForgeColors.AccentBlue)
                    }
                } else {
                    PlainDocumentReader(
                        text = loadedText.orEmpty(),
                        isMarkdown = isMarkdown,
                        modifier = Modifier.weight(1f),
                        onCopyCode = { code ->
                            copyToClipboard(context, "Code", code)
                            onError(copiedMsg)
                        },
                        onOpenExternal = { openLocalFileExternally(context, file, attachment.mimeType, attachment.name, onError) }
                    )
                }
            }
        }
    }
    }
}
