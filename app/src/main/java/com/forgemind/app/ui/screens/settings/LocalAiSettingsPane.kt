package com.forgemind.app.ui.screens.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.localai.LocalAiBackendPref
import com.forgemind.app.localai.LocalAiModelEntryState
import com.forgemind.app.localai.LocalAiModelManager
import com.forgemind.app.localai.LocalAiTaskKind
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.components.ForgeBadge
import com.forgemind.app.ui.components.ForgeCard
import com.forgemind.app.ui.components.copyToClipboard
import com.forgemind.app.ui.theme.FmIcons
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.ForgeRadius
import com.forgemind.app.ui.theme.ForgeSpace
import com.forgemind.app.ui.theme.ForgeType
import com.forgemind.app.ui.theme.MonoFont
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LocalAiSettingsPane(vm: MainViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by vm.localAiState.collectAsState()
    val mcpHostCfg by vm.mcpHostSettings.collectAsState()
    val mcpHostRuntime by vm.mcpHostRuntime.collectAsState()

    var pendingImportKind by remember { mutableStateOf(LocalAiTaskKind.VISION) }
    var deleteCandidateId by remember { mutableStateOf<String?>(null) }

    var testImagePrompt by remember { mutableStateOf("Describe what is shown in this image and list any visible text.") }
    var testTextInput by remember { mutableStateOf("ForgeMind runs on-device LiteRT-LM models offline for private image and text analysis.") }
    var testTextPrompt by remember { mutableStateOf("Extract 2 key facts as bullet points.") }
    var testRunning by remember { mutableStateOf(false) }
    var testJob by remember { mutableStateOf<Job?>(null) }
    var testOutput by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        vm.refreshLocalAiState()
    }

    val pickModelFile = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            vm.importCustomLocalAiModel(uri, pendingImportKind)
        }
    }

    val pickTestImage = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            testJob?.cancel()
            testJob = scope.launch {
                testRunning = true
                testOutput = null
                try {
                    val res = vm.testLocalAiImageUri(uri, testImagePrompt)
                    testOutput = if (res.ok) {
                        "[${res.modelId} · ${res.backend} · ${res.durationMs} ms]\n${res.text}"
                    } else {
                        "Error: ${res.error}"
                    }
                } catch (_: CancellationException) {
                    testOutput = "Cancelled"
                } finally {
                    testRunning = false
                }
            }
        }
    }

    val deleteTarget = deleteCandidateId?.let { id -> state.entries.firstOrNull { it.spec.id == id } }
    if (deleteTarget != null) {
        AlertDialog(
            onDismissRequest = { deleteCandidateId = null },
            containerColor = ForgeColors.SurfaceCard,
            titleContentColor = ForgeColors.TextPrimary,
            textContentColor = ForgeColors.TextPrimary,
            title = { Text(stringResource(R.string.local_ai_delete_title), fontWeight = FontWeight.SemiBold) },
            text = { Text(stringResource(R.string.local_ai_delete_body, deleteTarget.spec.title), fontSize = ForgeType.Body) },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = ForgeColors.DangerRed),
                    onClick = {
                        val id = deleteTarget.spec.id
                        deleteCandidateId = null
                        vm.deleteLocalAiModel(id)
                    }
                ) { Text(stringResource(R.string.action_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { deleteCandidateId = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    val isRussian = remember(configuration) {
        val lang = configuration.locales[0]?.language ?: Locale.getDefault().language
        lang.equals("ru", ignoreCase = true) || lang.equals("uk", ignoreCase = true)
    }

    // 1. Built-in Local HTTP Endpoint card
    com.forgemind.app.ui.components.SettingsDisclosureCard(title = stringResource(R.string.local_ai_endpoint_title)) {
        Text(
            stringResource(R.string.local_ai_endpoint_desc),
            fontSize = ForgeType.Meta,
            color = ForgeColors.TextSecondary
        )
        val serverRunning = mcpHostRuntime.isRunning
        val port = mcpHostRuntime.boundPort.takeIf { it > 0 } ?: mcpHostCfg.port
        val baseUrl = "http://127.0.0.1:$port"

        SwitchRow(stringResource(R.string.local_ai_endpoint_enable_switch), mcpHostCfg.enabled) { enabled ->
            vm.updateMcpHostSettings(mcpHostCfg.copy(enabled = enabled), showSavedToast = false)
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ForgeBadge(
                text = if (serverRunning) "ONLINE · 127.0.0.1:$port" else "OFFLINE",
                color = if (serverRunning) ForgeColors.AccentEmerald else ForgeColors.TextTertiary
            )
            if (state.visionReady) ForgeBadge("Vision", ForgeColors.AccentBlue)
            if (state.textReady) ForgeBadge("Text", ForgeColors.AccentEmerald)
        }
        mcpHostRuntime.lastError?.takeIf { it.isNotBlank() && !serverRunning }?.let { err ->
            Text(
                text = err,
                fontSize = ForgeType.Caption,
                color = ForgeColors.DangerRed
            )
        }

        val endpointsBlock = buildString {
            appendLine("GET  $baseUrl/api/local-ai/status")
            appendLine("POST $baseUrl/api/local-ai/analyze-image")
            appendLine("POST $baseUrl/api/local-ai/analyze-text")
            append("POST $baseUrl/v1/chat/completions")
        }
        Text(
            text = endpointsBlock,
            fontFamily = MonoFont,
            fontSize = ForgeType.Caption,
            color = ForgeColors.TextPrimary
        )

        val authHeader = if (mcpHostCfg.requireAuth && mcpHostCfg.authToken.isNotBlank()) {
            " -H \"Authorization: Bearer ${mcpHostCfg.authToken}\""
        } else ""
        val curlExample = "curl -s -X POST \"$baseUrl/api/local-ai/analyze-image\"$authHeader -H \"Content-Type: application/json\" -d '{\"path\":\"/storage/emulated/0/Download/photo.jpg\",\"prompt\":\"Describe image\"}'"

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = {
                    copyToClipboard(context, "ForgeMind Local AI URL", "$baseUrl/api/local-ai")
                    vm.showToast(context.getString(R.string.copied_to_clipboard))
                },
                modifier = Modifier.weight(1f)
            ) {
                Icon(FmIcons.Copy, null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.local_ai_copy_url), fontSize = ForgeType.Caption)
            }
            OutlinedButton(
                onClick = {
                    copyToClipboard(context, "ForgeMind Local AI curl", curlExample)
                    vm.showToast(context.getString(R.string.copied_to_clipboard))
                },
                modifier = Modifier.weight(1f)
            ) {
                Icon(FmIcons.Copy, null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(6.dp))
                Text("curl", fontSize = ForgeType.Caption)
            }
        }
    }

    // 2. Runtime & Acceleration card
    com.forgemind.app.ui.components.SettingsDisclosureCard(title = stringResource(R.string.local_ai_runtime_title)) {
        Text(
            stringResource(R.string.local_ai_runtime_desc),
            fontSize = ForgeType.Meta,
            color = ForgeColors.TextSecondary
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            FilterChip(
                selected = state.backendPref == LocalAiBackendPref.AUTO_GPU,
                onClick = { vm.setLocalAiBackendPref(LocalAiBackendPref.AUTO_GPU) },
                label = { Text(stringResource(R.string.local_ai_backend_gpu), fontSize = ForgeType.Caption) }
            )
            FilterChip(
                selected = state.backendPref == LocalAiBackendPref.CPU_ONLY,
                onClick = { vm.setLocalAiBackendPref(LocalAiBackendPref.CPU_ONLY) },
                label = { Text(stringResource(R.string.local_ai_backend_cpu), fontSize = ForgeType.Caption) }
            )
        }

        val ramLabel = if (!state.loadedModelId.isNullOrBlank()) {
            stringResource(
                R.string.local_ai_ram_loaded_fmt,
                state.loadedModelId.orEmpty(),
                state.loadedBackend.orEmpty()
            )
        } else {
            stringResource(R.string.local_ai_ram_idle)
        }
        Text(
            text = "$ramLabel · ${stringResource(R.string.local_ai_storage_used_fmt, LocalAiModelManager.formatSizeMb(state.totalStorageBytes))}",
            fontSize = ForgeType.Caption,
            color = ForgeColors.TextSecondary
        )
        if (state.deviceTotalRamBytes > 0L) {
            Text(
                text = stringResource(
                    R.string.local_ai_device_ram_fmt,
                    LocalAiModelManager.formatSizeMb(state.deviceAvailableRamBytes),
                    LocalAiModelManager.formatSizeMb(state.deviceTotalRamBytes)
                ),
                fontSize = ForgeType.Caption,
                color = ForgeColors.TextSecondary
            )
        }
        SwitchRow(
            title = stringResource(R.string.local_ai_ram_guard_title),
            checked = state.enforceRamGuard,
            subtitle = stringResource(R.string.local_ai_ram_guard_sub),
            onCheckedChange = { vm.setLocalAiRamGuard(it) }
        )

        if (state.downloadingModelId != null) {
            LinearProgressIndicator(
                progress = { (state.downloadPercent.coerceIn(0, 100)) / 100f },
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    state.statusText,
                    fontSize = ForgeType.Caption,
                    color = ForgeColors.AccentText,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { vm.cancelLocalAiDownload() }) {
                    Text(stringResource(R.string.action_cancel), color = ForgeColors.DangerRed)
                }
            }
        } else if (state.statusText.isNotBlank()) {
            Text(state.statusText, fontSize = ForgeType.Caption, color = ForgeColors.AccentText)
        }
        state.lastError?.let { err ->
            Text(err, fontSize = ForgeType.Caption, color = ForgeColors.DangerRed)
        }

        if (!state.loadedModelId.isNullOrBlank()) {
            OutlinedButton(
                onClick = { vm.unloadLocalAiRuntime() },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(R.string.local_ai_unload_ram))
            }
        }
    }

    // 3. Vision + Text models section
    val visionModels = state.entries.filter { it.spec.kind == LocalAiTaskKind.VISION }
    com.forgemind.app.ui.components.SettingsDisclosureCard(title = stringResource(R.string.local_ai_vision_section)) {
        Text(
            stringResource(R.string.local_ai_vision_section_desc),
            fontSize = ForgeType.Meta,
            color = ForgeColors.TextSecondary
        )
        visionModels.forEach { entry ->
            LocalAiModelCardItem(
                entry = entry,
                isRussian = isRussian,
                deviceTotalRamBytes = state.deviceTotalRamBytes,
                anyDownloading = state.downloadingModelId != null,
                onDownload = { vm.downloadLocalAiModel(entry.spec.id) },
                onDiscardPartial = { vm.discardLocalAiPartial(entry.spec.id) },
                onActivate = { vm.setActiveLocalAiModel(entry.spec.id, LocalAiTaskKind.VISION) },
                onDelete = { deleteCandidateId = entry.spec.id }
            )
        }
        OutlinedButton(
            onClick = {
                pendingImportKind = LocalAiTaskKind.VISION
                pickModelFile.launch(arrayOf("*/*"))
            },
            enabled = state.downloadingModelId == null,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(FmIcons.FolderOpen, null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.local_ai_import_vision))
        }
    }

    // 4. Text-only models section
    val textModels = state.entries.filter { it.spec.kind == LocalAiTaskKind.TEXT }
    com.forgemind.app.ui.components.SettingsDisclosureCard(title = stringResource(R.string.local_ai_text_section)) {
        Text(
            stringResource(R.string.local_ai_text_section_desc),
            fontSize = ForgeType.Meta,
            color = ForgeColors.TextSecondary
        )
        textModels.forEach { entry ->
            LocalAiModelCardItem(
                entry = entry,
                isRussian = isRussian,
                deviceTotalRamBytes = state.deviceTotalRamBytes,
                anyDownloading = state.downloadingModelId != null,
                onDownload = { vm.downloadLocalAiModel(entry.spec.id) },
                onDiscardPartial = { vm.discardLocalAiPartial(entry.spec.id) },
                onActivate = { vm.setActiveLocalAiModel(entry.spec.id, LocalAiTaskKind.TEXT) },
                onDelete = { deleteCandidateId = entry.spec.id }
            )
        }
        OutlinedButton(
            onClick = {
                pendingImportKind = LocalAiTaskKind.TEXT
                pickModelFile.launch(arrayOf("*/*"))
            },
            enabled = state.downloadingModelId == null,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(FmIcons.FolderOpen, null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.local_ai_import_text))
        }
    }

    // 5. Built-in quick verification card
    com.forgemind.app.ui.components.SettingsDisclosureCard(title = stringResource(R.string.local_ai_test_title)) {
        OutlinedTextField(
            value = testImagePrompt,
            onValueChange = { testImagePrompt = it },
            label = { Text(stringResource(R.string.local_ai_test_image_prompt)) },
            modifier = Modifier.fillMaxWidth()
        )
        Button(
            onClick = { pickTestImage.launch(arrayOf("image/*")) },
            enabled = state.visionReady && !testRunning && !state.busy,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(FmIcons.FileImage, null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.local_ai_test_image_btn))
        }

        HorizontalDivider(color = ForgeColors.BorderSubtle)

        OutlinedTextField(
            value = testTextInput,
            onValueChange = { testTextInput = it },
            label = { Text(stringResource(R.string.local_ai_test_text_input)) },
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = testTextPrompt,
            onValueChange = { testTextPrompt = it },
            label = { Text(stringResource(R.string.local_ai_test_text_prompt)) },
            modifier = Modifier.fillMaxWidth()
        )
        Button(
            onClick = {
                testJob?.cancel()
                testJob = scope.launch {
                    testRunning = true
                    testOutput = null
                    try {
                        val res = vm.testLocalAiText(testTextInput, testTextPrompt)
                        testOutput = if (res.ok) {
                            "[${res.modelId} · ${res.backend} · ${res.durationMs} ms]\n${res.text}"
                        } else {
                            "Error: ${res.error}"
                        }
                    } catch (_: CancellationException) {
                        testOutput = "Cancelled"
                    } finally {
                        testRunning = false
                    }
                }
            },
            enabled = state.textReady && !testRunning && !state.busy,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(FmIcons.Play, null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.local_ai_test_text_btn))
        }

        if (testRunning) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                Text(
                    state.statusText.ifBlank { "..." },
                    fontSize = ForgeType.Caption,
                    color = ForgeColors.TextSecondary,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = {
                        vm.cancelLocalAiInference()
                        testJob?.cancel()
                    }
                ) {
                    Text(stringResource(R.string.action_stop), color = ForgeColors.DangerRed)
                }
            }
        }
        testOutput?.let { out ->
            Surface(
                color = ForgeColors.BgDeep,
                shape = ForgeRadius.ShapeS,
                border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = out,
                    fontSize = ForgeType.Caption,
                    fontFamily = MonoFont,
                    color = ForgeColors.TextPrimary,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }
    }
}

@Composable
private fun LocalAiModelCardItem(
    entry: LocalAiModelEntryState,
    isRussian: Boolean,
    deviceTotalRamBytes: Long,
    anyDownloading: Boolean,
    onDownload: () -> Unit,
    onDiscardPartial: () -> Unit,
    onActivate: () -> Unit,
    onDelete: () -> Unit
) {
    com.forgemind.app.ui.components.SettingsDisclosure(title = entry.spec.title) {

    val isActive = if (entry.spec.kind == LocalAiTaskKind.VISION) entry.isActiveForVision else entry.isActiveForText
    val deviceRamGb = if (deviceTotalRamBytes > 0L) (deviceTotalRamBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)) else 0.0
    val exceedsDeviceRam = deviceTotalRamBytes > 0L &&
        !LocalAiModelManager.evaluateRamSafety(
            fileSizeBytes = if (entry.installed) entry.installedBytes else entry.spec.sizeBytes,
            visionEnabled = entry.spec.supportsVision,
            totalRamBytes = deviceTotalRamBytes,
            availRamBytes = deviceTotalRamBytes
        ).allowed
    val ramTight = !exceedsDeviceRam && deviceRamGb > 0.0 && entry.spec.minRamGb > deviceRamGb + 0.75
    Surface(
        color = if (isActive) ForgeColors.AccentTint else ForgeColors.BgDeep,
        shape = ForgeRadius.ShapeS,
        border = BorderStroke(1.dp, if (isActive) ForgeColors.AccentBlue else ForgeColors.BorderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = entry.spec.title,
                    fontSize = ForgeType.Body,
                    fontWeight = FontWeight.SemiBold,
                    color = ForgeColors.TextPrimary,
                    modifier = Modifier.weight(1f)
                )
                ForgeBadge(
                    text = LocalAiModelManager.formatSizeMb(if (entry.installed) entry.installedBytes else entry.spec.sizeBytes),
                    color = if (entry.installed) ForgeColors.AccentEmerald else ForgeColors.TextSecondary
                )
            }
            Text(
                text = if (isRussian) entry.spec.summaryRu else entry.spec.summaryEn,
                fontSize = ForgeType.Caption,
                color = ForgeColors.TextSecondary
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "RAM ≥ ${entry.spec.minRamGb} GB",
                    fontSize = ForgeType.Caption,
                    color = when {
                        exceedsDeviceRam -> ForgeColors.DangerRed
                        ramTight -> ForgeColors.AccentAmber
                        else -> ForgeColors.TextTertiary
                    }
                )
                if (exceedsDeviceRam) {
                    ForgeBadge(stringResource(R.string.local_ai_too_large_badge), ForgeColors.DangerRed)
                }
                if (isActive) {
                    ForgeBadge(stringResource(R.string.local_ai_active_badge), ForgeColors.AccentBlue)
                }
                if (entry.isLoadedInRam) {
                    ForgeBadge("RAM", ForgeColors.AccentEmerald)
                }
            }
            Spacer(Modifier.height(2.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!entry.installed) {
                    Button(
                        onClick = onDownload,
                        enabled = !anyDownloading && !entry.spec.isCustom,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(FmIcons.Download, null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (entry.isDownloading) "${entry.downloadPercent}%"
                            else stringResource(R.string.local_ai_download_btn),
                            fontSize = ForgeType.Caption
                        )
                    }
                    if (!entry.isDownloading && entry.partialBytes > 0L) {
                        TextButton(onClick = onDiscardPartial, enabled = !anyDownloading) {
                            Icon(FmIcons.Delete, null, tint = ForgeColors.DangerRed, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                LocalAiModelManager.formatSizeMb(entry.partialBytes),
                                color = ForgeColors.DangerRed,
                                fontSize = ForgeType.Caption
                            )
                        }
                    }
                } else {
                    if (!isActive) {
                        OutlinedButton(
                            onClick = onActivate,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(FmIcons.Check, null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.local_ai_use_btn), fontSize = ForgeType.Caption)
                        }
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                    TextButton(onClick = onDelete, enabled = !anyDownloading) {
                        Icon(FmIcons.Delete, null, tint = ForgeColors.DangerRed, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.action_delete), color = ForgeColors.DangerRed, fontSize = ForgeType.Caption)
                    }
                }
            }
        }
    }

    }
}
