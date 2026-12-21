package com.forgemind.app.ui.screens.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.forgemind.app.R
import com.forgemind.app.data.model.DiscoveredMediaModel
import com.forgemind.app.data.model.MediaApiProtocol
import com.forgemind.app.data.model.MediaDiscoveryResult
import com.forgemind.app.data.model.MediaDiscoveryTraceStep
import com.forgemind.app.data.model.MediaEndpointConfig
import com.forgemind.app.data.model.MediaEndpointKind
import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.media.MediaGenerationResult
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.components.ForgeBadge
import com.forgemind.app.ui.components.ForgeGroup
import com.forgemind.app.ui.components.ForgeGroupTitle
import com.forgemind.app.ui.components.copyToClipboard
import com.forgemind.app.ui.resolvedDisplayName
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.ForgeRadius
import com.forgemind.app.ui.theme.ForgeType
import com.forgemind.app.ui.theme.MonoFont

@Composable
fun MediaEndpointsSettingsPane(vm: MainViewModel) {
    val mediaSettings by vm.mediaGenerationSettings.collectAsState()
    val providerConfigs by vm.providerConfigs.collectAsState()
    val agentSettings by vm.agentSettings.collectAsState()
    val mcpHostSettings by vm.mcpHostSettings.collectAsState()
    val mcpHostRuntime by vm.mcpHostRuntime.collectAsState()
    val testBusy by vm.mediaTestBusy.collectAsState()
    val lastTestResult by vm.mediaLastTestResult.collectAsState()
    val discoverBusy by vm.mediaDiscoverBusy.collectAsState()
    val discoveredByEndpoint by vm.mediaDiscoveredModels.collectAsState()
    val context = LocalContext.current

    var editingEndpoint by remember { mutableStateOf<MediaEndpointConfig?>(null) }
    var editingIsNew by remember { mutableStateOf(false) }
    var testingEndpoint by remember { mutableStateOf<MediaEndpointConfig?>(null) }
    var browsingModelsEndpoint by remember { mutableStateOf<MediaEndpointConfig?>(null) }
    var deletingEndpoint by remember { mutableStateOf<MediaEndpointConfig?>(null) }

    deletingEndpoint?.let { target ->
        AlertDialog(
            onDismissRequest = { deletingEndpoint = null },
            containerColor = ForgeColors.SurfaceCard,
            title = { Text(stringResource(R.string.action_delete)) },
            text = { Text("${target.name} (${target.modelId.ifBlank { target.protocol.name }})") },
            confirmButton = {
                TextButton(onClick = {
                    vm.deleteMediaEndpoint(target.id)
                    deletingEndpoint = null
                }) { Text(stringResource(R.string.action_delete), color = ForgeColors.DangerRed) }
            },
            dismissButton = {
                TextButton(onClick = { deletingEndpoint = null }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }

    val imageEndpoints = remember(mediaSettings) { mediaSettings.endpoints.filter { it.kind == MediaEndpointKind.IMAGE } }
    val videoEndpoints = remember(mediaSettings) { mediaSettings.endpoints.filter { it.kind == MediaEndpointKind.VIDEO } }

    editingEndpoint?.let { ep ->
        MediaEndpointEditorDialog(
            initial = ep,
            isNew = editingIsNew,
            providers = providerConfigs,
            discoverBusy = discoverBusy,
            initialDiscovery = discoveredByEndpoint[ep.id],
            onDiscover = { draft, cb -> vm.discoverMediaModels(draft, cb) },
            onDismiss = { editingEndpoint = null },
            onSave = { updated ->
                vm.upsertMediaEndpoint(updated)
                editingEndpoint = null
            }
        )
    }

    browsingModelsEndpoint?.let { ep ->
        MediaModelsBrowserDialog(
            endpoint = ep,
            busy = discoverBusy,
            discovery = discoveredByEndpoint[ep.id],
            onScan = { vm.discoverMediaModels(ep) },
            onSelectModel = { model ->
                vm.upsertMediaEndpoint(
                    ep.copy(
                        modelId = model.id,
                        savedModels = (listOf(model.id) + ep.savedModels).distinct().take(24)
                    )
                )
                browsingModelsEndpoint = null
            },
            onDismiss = { browsingModelsEndpoint = null }
        )
    }

    testingEndpoint?.let { ep ->
        MediaEndpointTestDialog(
            endpoint = ep,
            busy = testBusy,
            lastResult = lastTestResult?.takeIf { it.endpointId == ep.id || it.endpointId.isBlank() },
            onRun = { prompt -> vm.testMediaEndpoint(ep, prompt) },
            onDismiss = {
                testingEndpoint = null
                vm.clearMediaTestResult()
            }
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Intro & chat-tool explanation
        Surface(
            color = ForgeColors.SurfaceCard,
            shape = ForgeRadius.ShapeM,
            border = BorderStroke(1.dp, ForgeColors.BorderSubtle)
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(R.string.media_gen_intro),
                    fontSize = ForgeType.Meta,
                    color = ForgeColors.TextSecondary,
                    lineHeight = 18.sp
                )
                Text(
                    text = "Tools: media_endpoints (list/discover) · media_generate_image · media_generate_video",
                    fontSize = 11.sp,
                    fontFamily = MonoFont,
                    color = ForgeColors.AccentCyan
                )
            }
        }

        // Quick-add preset chips
        ForgeGroupTitle(stringResource(R.string.media_gen_quick_add_title))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val presets = listOf(
                MediaApiProtocol.OPENAI_IMAGES to "+ OpenAI Image",
                MediaApiProtocol.OPENROUTER_CHAT_IMAGE to "+ OpenRouter Image",
                MediaApiProtocol.VENICE_IMAGE to "+ Venice Image",
                MediaApiProtocol.GEMINI_IMAGEN to "+ Google Imagen",
                MediaApiProtocol.CUSTOM_IMAGE_HTTP to "+ LAN / Custom Image",
                MediaApiProtocol.OPENAI_VIDEOS to "+ OpenAI Sora",
                MediaApiProtocol.VENICE_VIDEO to "+ Venice Video",
                MediaApiProtocol.GEMINI_VEO to "+ Google Veo",
                MediaApiProtocol.CUSTOM_VIDEO_ASYNC to "+ Custom / LAN Video"
            )
            presets.forEach { (proto, label) ->
                AssistChip(
                    onClick = {
                        editingIsNew = true
                        editingEndpoint = MediaEndpointConfig.preset(proto)
                    },
                    label = { Text(label, fontSize = 12.sp) }
                )
            }
        }

        // Image endpoints list
        ForgeGroupTitle(stringResource(R.string.media_gen_images_section))
        if (imageEndpoints.isEmpty()) {
            Surface(
                color = ForgeColors.SurfaceCard,
                shape = ForgeRadius.ShapeM,
                border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = stringResource(R.string.media_gen_empty_images),
                    fontSize = ForgeType.Meta,
                    color = ForgeColors.TextSecondary,
                    modifier = Modifier.padding(12.dp)
                )
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                imageEndpoints.forEach { ep ->
                    MediaEndpointCard(
                        endpoint = ep,
                        providers = providerConfigs,
                        localOnlyMode = agentSettings.localOnlyMode,
                        cachedDiscovery = discoveredByEndpoint[ep.id],
                        onToggleEnabled = { vm.upsertMediaEndpoint(ep.copy(enabled = it)) },
                        onSetDefault = { vm.setMediaEndpointDefault(ep.id) },
                        onDiscoverModels = {
                            browsingModelsEndpoint = ep
                            if (discoveredByEndpoint[ep.id] == null) {
                                vm.discoverMediaModels(ep)
                            }
                        },
                        onEdit = {
                            editingIsNew = false
                            editingEndpoint = ep
                        },
                        onTest = {
                            vm.clearMediaTestResult()
                            testingEndpoint = ep
                        },
                        onDelete = { deletingEndpoint = ep }
                    )
                }
            }
        }

        // Video endpoints list
        ForgeGroupTitle(stringResource(R.string.media_gen_videos_section))
        if (videoEndpoints.isEmpty()) {
            Surface(
                color = ForgeColors.SurfaceCard,
                shape = ForgeRadius.ShapeM,
                border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = stringResource(R.string.media_gen_empty_videos),
                    fontSize = ForgeType.Meta,
                    color = ForgeColors.TextSecondary,
                    modifier = Modifier.padding(12.dp)
                )
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                videoEndpoints.forEach { ep ->
                    MediaEndpointCard(
                        endpoint = ep,
                        providers = providerConfigs,
                        localOnlyMode = agentSettings.localOnlyMode,
                        cachedDiscovery = discoveredByEndpoint[ep.id],
                        onToggleEnabled = { vm.upsertMediaEndpoint(ep.copy(enabled = it)) },
                        onSetDefault = { vm.setMediaEndpointDefault(ep.id) },
                        onDiscoverModels = {
                            browsingModelsEndpoint = ep
                            if (discoveredByEndpoint[ep.id] == null) {
                                vm.discoverMediaModels(ep)
                            }
                        },
                        onEdit = {
                            editingIsNew = false
                            editingEndpoint = ep
                        },
                        onTest = {
                            vm.clearMediaTestResult()
                            testingEndpoint = ep
                        },
                        onDelete = { deletingEndpoint = ep }
                    )
                }
            }
        }

        // Local HTTP endpoints card
        ForgeGroupTitle(stringResource(R.string.media_gen_local_http_title))
        ForgeGroup {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (mcpHostSettings.enabled && mcpHostRuntime.isRunning) {
                    val port = mcpHostRuntime.boundPort.takeIf { it > 0 } ?: mcpHostSettings.port
                    val base = "http://127.0.0.1:$port"
                    val routes = listOf(
                        "GET $base/api/media/endpoints",
                        "POST $base/api/media/discover",
                        "POST $base/api/media/generate-image",
                        "POST $base/api/media/generate-video",
                        "POST $base/v1/images/generations"
                    )
                    routes.forEach { route ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = route,
                                fontSize = 11.sp,
                                fontFamily = MonoFont,
                                color = ForgeColors.AccentEmerald,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = {
                                    copyToClipboard(context, "Media Endpoint", route.substringAfter(' '))
                                    vm.showToast(context.getString(R.string.copied_to_clipboard))
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text(stringResource(R.string.action_copy), fontSize = 11.sp)
                            }
                        }
                    }
                } else {
                    Text(
                        text = stringResource(R.string.media_gen_local_http_off),
                        fontSize = ForgeType.Meta,
                        color = ForgeColors.TextSecondary,
                        lineHeight = 18.sp
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MediaEndpointCard(
    endpoint: MediaEndpointConfig,
    providers: Map<String, ProviderConfig>,
    localOnlyMode: Boolean,
    cachedDiscovery: MediaDiscoveryResult?,
    onToggleEnabled: (Boolean) -> Unit,
    onSetDefault: () -> Unit,
    onDiscoverModels: () -> Unit,
    onEdit: () -> Unit,
    onTest: () -> Unit,
    onDelete: () -> Unit
) {
    com.forgemind.app.ui.components.SettingsDisclosure(title = endpoint.name) {

    val isLocal = endpoint.isLocalOrPrivate(providers)
    val isReady = endpoint.isReady(providers, localOnlyMode)
    val hasKey = endpoint.resolvedApiKey(providers).isNotBlank()
    val (statusLabel, statusColor) = when {
        !endpoint.enabled -> stringResource(R.string.media_gen_status_disabled) to ForgeColors.TextTertiary
        localOnlyMode && !isLocal -> stringResource(R.string.media_gen_status_local_only_blocked) to ForgeColors.DangerRed
        endpoint.requiresApiKey(providers) && !hasKey -> stringResource(R.string.media_gen_status_missing_key) to ForgeColors.AccentAmber
        else -> stringResource(R.string.media_gen_status_ready) to ForgeColors.AccentEmerald
    }

    Surface(
        color = ForgeColors.SurfaceCard,
        shape = ForgeRadius.ShapeM,
        border = BorderStroke(
            1.dp,
            if (endpoint.isDefault && isReady) ForgeColors.AccentEmerald.copy(alpha = 0.5f) else ForgeColors.BorderSubtle
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = endpoint.name,
                            fontSize = ForgeType.Body,
                            fontWeight = FontWeight.SemiBold,
                            color = ForgeColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (endpoint.isDefault) {
                            ForgeBadge(stringResource(R.string.media_gen_default_badge), ForgeColors.AccentBlue)
                        }
                    }
                    Text(
                        text = buildString {
                            append(endpoint.protocol.displayName.substringBefore(" ("))
                            if (endpoint.resolvedModel().isNotBlank()) {
                                append(" · ")
                                append(endpoint.resolvedModel())
                            }
                        },
                        fontSize = 11.sp,
                        color = ForgeColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Switch(checked = endpoint.enabled, onCheckedChange = onToggleEnabled)
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                ForgeBadge(statusLabel, statusColor)
                ForgeBadge(if (isLocal) "LAN" else "Cloud", if (isLocal) ForgeColors.AccentEmerald else ForgeColors.AccentCyan)
                if (endpoint.linkedProviderId.isNotBlank()) {
                    ForgeBadge("key:${endpoint.linkedProviderId}", ForgeColors.TextSecondary)
                }
                if (endpoint.kind == MediaEndpointKind.IMAGE && endpoint.resolvedMaxImages() != MediaEndpointConfig.DEFAULT_MAX_IMAGES_PER_REQUEST) {
                    ForgeBadge(
                        "max ${endpoint.resolvedMaxImages()}",
                        if (endpoint.resolvedMaxImages() > MediaEndpointConfig.DEFAULT_MAX_IMAGES_PER_REQUEST) {
                            ForgeColors.AccentAmber
                        } else ForgeColors.TextSecondary
                    )
                }
                if (cachedDiscovery != null && cachedDiscovery.models.isNotEmpty()) {
                    ForgeBadge(
                        stringResource(
                            R.string.media_gen_discovered_badge_fmt,
                            cachedDiscovery.imageCount,
                            cachedDiscovery.videoCount
                        ),
                        ForgeColors.AccentAmber
                    )
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (!endpoint.isDefault) {
                    OutlinedButton(
                        onClick = onSetDefault,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(stringResource(R.string.media_gen_set_default), fontSize = 11.sp)
                    }
                }
                OutlinedButton(
                    onClick = onDiscoverModels,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(stringResource(R.string.media_gen_models_btn), fontSize = 11.sp)
                }
                OutlinedButton(
                    onClick = onTest,
                    enabled = isReady,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(stringResource(R.string.media_gen_test_btn), fontSize = 11.sp)
                }
                OutlinedButton(
                    onClick = onEdit,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(stringResource(R.string.action_edit), fontSize = 11.sp)
                }
                TextButton(
                    onClick = onDelete,
                    colors = ButtonDefaults.textButtonColors(contentColor = ForgeColors.DangerRed),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(stringResource(R.string.action_delete), fontSize = 11.sp)
                }
            }
        }
    }

    }
}

@Composable
private fun MediaDiscoveryPanel(
    result: MediaDiscoveryResult?,
    busy: Boolean,
    selectedModelId: String,
    preferredKind: MediaEndpointKind,
    onSelectModel: (DiscoveredMediaModel) -> Unit
) {
    var search by remember(result?.scannedAtMs) { mutableStateOf("") }
    var kindFilter by remember(result?.scannedAtMs) { mutableStateOf("all") }
    var showTrace by remember(result?.scannedAtMs) { mutableStateOf(result != null && result.models.isEmpty()) }

    if (busy) {
        Surface(
            color = ForgeColors.SurfaceElevated,
            shape = ForgeRadius.ShapeM,
            border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                Text(
                    text = stringResource(R.string.media_gen_discover_running),
                    fontSize = ForgeType.Meta,
                    color = ForgeColors.TextSecondary
                )
            }
        }
        return
    }
    if (result == null) return

    val filtered = remember(result, search, kindFilter) {
        val q = search.trim()
        result.models.filter { m ->
            val kindOk = when (kindFilter) {
                "image" -> m.supportsImage
                "video" -> m.supportsVideo
                else -> true
            }
            val qOk = q.isEmpty() ||
                m.id.contains(q, ignoreCase = true) ||
                m.name.contains(q, ignoreCase = true) ||
                m.description.contains(q, ignoreCase = true) ||
                m.tags.any { it.contains(q, ignoreCase = true) }
            kindOk && qOk
        }
    }

    Surface(
        color = ForgeColors.SurfaceElevated,
        shape = ForgeRadius.ShapeM,
        border = BorderStroke(
            1.dp,
            if (result.ok) ForgeColors.AccentCyan.copy(alpha = 0.4f) else ForgeColors.DangerRed.copy(alpha = 0.5f)
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // Summary line
            Text(
                text = if (result.ok) {
                    stringResource(
                        R.string.media_gen_discover_summary_fmt,
                        result.models.size,
                        result.imageCount,
                        result.videoCount,
                        result.totalRawModels
                    )
                } else {
                    "${result.errorCode ?: "ERROR"}: ${result.error.orEmpty()}"
                },
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = if (result.ok) ForgeColors.AccentEmerald else ForgeColors.DangerRed
            )
            if (result.resolvedCatalogUrl.isNotBlank()) {
                Text(
                    text = result.resolvedCatalogUrl,
                    fontSize = 10.sp,
                    fontFamily = MonoFont,
                    color = ForgeColors.TextTertiary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // Filter pills + search
            if (result.models.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = kindFilter == "all",
                        onClick = { kindFilter = "all" },
                        label = { Text(stringResource(R.string.media_gen_filter_all_fmt, result.models.size), fontSize = 11.sp) }
                    )
                    FilterChip(
                        selected = kindFilter == "image",
                        onClick = { kindFilter = "image" },
                        label = { Text(stringResource(R.string.media_gen_filter_image_fmt, result.imageCount), fontSize = 11.sp) }
                    )
                    FilterChip(
                        selected = kindFilter == "video",
                        onClick = { kindFilter = "video" },
                        label = { Text(stringResource(R.string.media_gen_filter_video_fmt, result.videoCount), fontSize = 11.sp) }
                    )
                }

                if (result.models.size > 5) {
                    OutlinedTextField(
                        value = search,
                        onValueChange = { search = it },
                        placeholder = { Text(stringResource(R.string.media_gen_discover_search_hint), fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 240.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (filtered.isEmpty()) {
                        Text(
                            text = stringResource(R.string.media_gen_discover_no_matches),
                            fontSize = 12.sp,
                            color = ForgeColors.TextTertiary
                        )
                    } else {
                        filtered.take(80).forEach { model ->
                            val selected = model.id.equals(selectedModelId.trim(), ignoreCase = true)
                            val kindMismatch = (preferredKind == MediaEndpointKind.IMAGE && !model.supportsImage) ||
                                (preferredKind == MediaEndpointKind.VIDEO && !model.supportsVideo)
                            Surface(
                                color = if (selected) ForgeColors.AccentCyan.copy(alpha = 0.14f) else ForgeColors.SurfaceCard,
                                shape = ForgeRadius.ShapeS,
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) ForgeColors.AccentCyan else ForgeColors.BorderSubtle
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectModel(model) }
                            ) {
                                Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = (if (selected) "✓ " else "") + model.name,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (selected) ForgeColors.AccentCyan else ForgeColors.TextPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        if (model.pricingHint.isNotBlank()) {
                                            Text(
                                                text = model.pricingHint,
                                                fontSize = 10.sp,
                                                fontFamily = MonoFont,
                                                color = ForgeColors.AccentAmber
                                            )
                                        }
                                    }
                                    Text(
                                        text = model.id,
                                        fontSize = 10.sp,
                                        fontFamily = MonoFont,
                                        color = ForgeColors.TextSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Row(
                                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        if (model.supportsImage) ForgeBadge("IMAGE", ForgeColors.AccentCyan)
                                        if (model.supportsVideo) ForgeBadge("VIDEO", ForgeColors.AccentAmber)
                                        if (model.supportsEdit) ForgeBadge("EDIT", ForgeColors.AccentEmerald)
                                        if (model.sourceFormat.isNotBlank()) ForgeBadge(model.sourceFormat, ForgeColors.TextTertiary)
                                        if (kindMismatch) {
                                            ForgeBadge(
                                                stringResource(R.string.media_gen_kind_other_badge),
                                                ForgeColors.AccentAmber
                                            )
                                        }
                                    }
                                    if (model.description.isNotBlank()) {
                                        Text(
                                            text = model.description,
                                            fontSize = 11.sp,
                                            color = ForgeColors.TextTertiary,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Expandable auto-tracing diagnostics log
            if (result.trace.isNotEmpty()) {
                TextButton(
                    onClick = { showTrace = !showTrace },
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = stringResource(
                            if (showTrace) R.string.media_gen_trace_hide_fmt else R.string.media_gen_trace_show_fmt,
                            result.trace.size
                        ),
                        fontSize = 11.sp,
                        color = ForgeColors.AccentCyan
                    )
                }
                if (showTrace) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        result.trace.forEach { step ->
                            MediaTraceStepRow(step)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MediaTraceStepRow(step: MediaDiscoveryTraceStep) {
    val statusColor = when (step.status) {
        "ok" -> ForgeColors.AccentEmerald
        "empty" -> ForgeColors.AccentAmber
        "blocked_local_only", "http_error", "network_error" -> ForgeColors.DangerRed
        else -> ForgeColors.TextTertiary
    }
    Surface(
        color = ForgeColors.SurfaceCard,
        shape = ForgeRadius.ShapeS,
        border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(7.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val badgeText = step.httpCode?.let { "$it" } ?: step.status.uppercase()
                ForgeBadge(badgeText, statusColor)
                if (step.detectedFormat.isNotBlank()) {
                    ForgeBadge(step.detectedFormat, ForgeColors.AccentCyan)
                }
                Text(
                    text = "${step.latencyMs}ms",
                    fontSize = 10.sp,
                    fontFamily = MonoFont,
                    color = ForgeColors.TextTertiary
                )
            }
            Text(
                text = "${step.method} ${step.url}",
                fontSize = 10.sp,
                fontFamily = MonoFont,
                color = ForgeColors.TextSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (step.detail.isNotBlank()) {
                Text(
                    text = step.detail,
                    fontSize = 11.sp,
                    color = ForgeColors.TextTertiary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun MediaModelsBrowserDialog(
    endpoint: MediaEndpointConfig,
    busy: Boolean,
    discovery: MediaDiscoveryResult?,
    onScan: () -> Unit,
    onSelectModel: (DiscoveredMediaModel) -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            color = ForgeColors.BgDeep,
            shape = ForgeRadius.ShapeL,
            border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .fillMaxHeight(0.84f)
        ) {
            Column(modifier = Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.media_gen_browser_title_fmt, endpoint.name),
                            fontSize = ForgeType.Title,
                            fontWeight = FontWeight.SemiBold,
                            color = ForgeColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = stringResource(R.string.media_gen_browser_subtitle),
                            fontSize = 11.sp,
                            color = ForgeColors.TextSecondary
                        )
                    }
                    OutlinedButton(
                        onClick = onScan,
                        enabled = !busy,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = stringResource(if (busy) R.string.settings_scanning_short else R.string.media_gen_discover_btn),
                            fontSize = 11.sp
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MediaDiscoveryPanel(
                        result = discovery,
                        busy = busy,
                        selectedModelId = endpoint.resolvedModel(),
                        preferredKind = endpoint.kind,
                        onSelectModel = onSelectModel
                    )
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.action_close))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MediaEndpointEditorDialog(
    initial: MediaEndpointConfig,
    isNew: Boolean,
    providers: Map<String, ProviderConfig>,
    discoverBusy: Boolean,
    initialDiscovery: MediaDiscoveryResult?,
    onDiscover: (MediaEndpointConfig, (MediaDiscoveryResult) -> Unit) -> Unit,
    onDismiss: () -> Unit,
    onSave: (MediaEndpointConfig) -> Unit
) {
    val context = LocalContext.current
    var name by remember(initial) { mutableStateOf(initial.name) }
    var protocol by remember(initial) { mutableStateOf(initial.protocol) }
    var linkedProviderId by remember(initial) { mutableStateOf(initial.linkedProviderId) }
    var apiKey by remember(initial) { mutableStateOf(initial.apiKey) }
    var baseUrl by remember(initial) { mutableStateOf(initial.baseUrl) }
    var modelsEndpointUrl by remember(initial) { mutableStateOf(initial.modelsEndpointUrl) }
    var statusUrlTemplate by remember(initial) { mutableStateOf(initial.statusUrlTemplate) }
    var modelId by remember(initial) { mutableStateOf(initial.modelId) }
    var savedModels by remember(initial) { mutableStateOf(initial.savedModels) }
    var defaultSize by remember(initial) { mutableStateOf(initial.defaultSize) }
    var defaultAspect by remember(initial) { mutableStateOf(initial.defaultAspectRatio) }
    var maxImages by remember(initial) { mutableStateOf(initial.resolvedMaxImages().toString()) }
    var defaultDuration by remember(initial) { mutableStateOf(initial.defaultDurationSeconds.toString()) }
    var defaultResolution by remember(initial) { mutableStateOf(initial.defaultResolution) }
    var outputJsonPath by remember(initial) { mutableStateOf(initial.outputJsonPath) }
    var jobIdJsonPath by remember(initial) { mutableStateOf(initial.jobIdJsonPath) }
    var customHeaders by remember(initial) { mutableStateOf(initial.customHeadersJson) }
    var extraBody by remember(initial) { mutableStateOf(initial.extraBodyJson) }
    var allowInsecureSsl by remember(initial) { mutableStateOf(initial.allowInsecureSsl) }
    var showAdvanced by remember { mutableStateOf(false) }
    var protoMenuOpen by remember { mutableStateOf(false) }
    var provMenuOpen by remember { mutableStateOf(false) }
    var discoveryResult by remember(initial.id) { mutableStateOf(initialDiscovery) }

    val sortedProviders = remember(providers) { providers.values.sortedBy { it.providerId } }

    fun buildDraft(): MediaEndpointConfig = initial.copy(
        name = name,
        kind = protocol.kind,
        protocol = protocol,
        linkedProviderId = linkedProviderId,
        apiKey = apiKey,
        baseUrl = baseUrl,
        modelsEndpointUrl = modelsEndpointUrl,
        statusUrlTemplate = statusUrlTemplate,
        modelId = modelId,
        savedModels = savedModels,
        defaultSize = defaultSize,
        defaultAspectRatio = defaultAspect,
        maxImagesPerRequest = (maxImages.toIntOrNull() ?: MediaEndpointConfig.DEFAULT_MAX_IMAGES_PER_REQUEST)
            .coerceIn(1, MediaEndpointConfig.HARD_MAX_IMAGES_PER_REQUEST),
        defaultDurationSeconds = defaultDuration.toIntOrNull() ?: initial.defaultDurationSeconds,
        defaultResolution = defaultResolution,
        outputJsonPath = outputJsonPath,
        jobIdJsonPath = jobIdJsonPath,
        customHeadersJson = customHeaders,
        extraBodyJson = extraBody,
        allowInsecureSsl = allowInsecureSsl
    ).normalized()

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            color = ForgeColors.BgDeep,
            shape = ForgeRadius.ShapeL,
            border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .fillMaxHeight(0.90f)
        ) {
            Column(modifier = Modifier.fillMaxSize().padding(14.dp)) {
                Text(
                    text = stringResource(if (isNew) R.string.media_gen_editor_title_new else R.string.media_gen_editor_title_edit),
                    fontSize = ForgeType.Title,
                    fontWeight = FontWeight.SemiBold,
                    color = ForgeColors.TextPrimary
                )
                Spacer(Modifier.height(10.dp))

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text(stringResource(R.string.media_gen_field_name)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    ExposedDropdownMenuBox(
                        expanded = protoMenuOpen,
                        onExpandedChange = { protoMenuOpen = !protoMenuOpen }
                    ) {
                        OutlinedTextField(
                            value = protocol.displayName,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text(stringResource(R.string.media_gen_field_protocol)) },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = protoMenuOpen) },
                            modifier = Modifier.menuAnchor().fillMaxWidth()
                        )
                        ExposedDropdownMenu(
                            expanded = protoMenuOpen,
                            onDismissRequest = { protoMenuOpen = false }
                        ) {
                            MediaApiProtocol.entries.forEach { item ->
                                DropdownMenuItem(
                                    text = { Text(item.displayName, fontSize = 13.sp) },
                                    onClick = {
                                        protocol = item
                                        if (isNew) {
                                            val preset = MediaEndpointConfig.preset(item)
                                            if (baseUrl.isBlank() || baseUrl == initial.baseUrl) baseUrl = preset.baseUrl
                                            if (modelId.isBlank() || modelId == initial.modelId) modelId = preset.modelId
                                            if (linkedProviderId.isBlank() || linkedProviderId == initial.linkedProviderId) linkedProviderId = preset.linkedProviderId
                                        }
                                        protoMenuOpen = false
                                    }
                                )
                            }
                        }
                    }

                    val linkedLabel = if (linkedProviderId.isBlank()) {
                        stringResource(R.string.media_gen_linked_none)
                    } else {
                        providers[linkedProviderId]?.resolvedDisplayName(context) ?: linkedProviderId
                    }
                    ExposedDropdownMenuBox(
                        expanded = provMenuOpen,
                        onExpandedChange = { provMenuOpen = !provMenuOpen }
                    ) {
                        OutlinedTextField(
                            value = linkedLabel,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text(stringResource(R.string.media_gen_field_linked_provider)) },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = provMenuOpen) },
                            modifier = Modifier.menuAnchor().fillMaxWidth()
                        )
                        ExposedDropdownMenu(
                            expanded = provMenuOpen,
                            onDismissRequest = { provMenuOpen = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.media_gen_linked_none), fontSize = 13.sp) },
                                onClick = { linkedProviderId = ""; provMenuOpen = false }
                            )
                            sortedProviders.forEach { p ->
                                DropdownMenuItem(
                                    text = {
                                        val hasK = p.parsedKeys().isNotEmpty()
                                        Text(
                                            text = "${p.resolvedDisplayName(context)} (${p.providerId})" + if (hasK) " ✓" else "",
                                            fontSize = 13.sp
                                        )
                                    },
                                    onClick = { linkedProviderId = p.providerId; provMenuOpen = false }
                                )
                            }
                        }
                    }

                    com.forgemind.app.ui.components.SecretOutlinedTextField(
                        value = apiKey,
                        onValueChange = { apiKey = it },
                        label = { Text(stringResource(R.string.media_gen_field_api_key)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = baseUrl,
                        onValueChange = { baseUrl = it },
                        label = { Text(stringResource(R.string.media_gen_field_base_url)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (protocol == MediaApiProtocol.CUSTOM_VIDEO_ASYNC) {
                        OutlinedTextField(
                            value = statusUrlTemplate,
                            onValueChange = { statusUrlTemplate = it },
                            label = { Text(stringResource(R.string.media_gen_field_status_url)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    // Model ID + Auto-Trace & Scan button (matching ordinary LLM provider UX)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = modelId,
                            onValueChange = { modelId = it },
                            label = { Text(stringResource(R.string.media_gen_field_model)) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(
                            onClick = {
                                onDiscover(buildDraft()) { res -> discoveryResult = res }
                            },
                            enabled = !discoverBusy,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 12.dp)
                        ) {
                            Text(
                                text = stringResource(
                                    if (discoverBusy) R.string.settings_scanning_short else R.string.media_gen_discover_btn
                                ),
                                fontSize = 11.sp
                            )
                        }
                    }

                    if (savedModels.isNotEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            savedModels.take(12).forEach { savedId ->
                                FilterChip(
                                    selected = modelId.trim().equals(savedId, ignoreCase = true),
                                    onClick = { modelId = savedId },
                                    label = { Text(savedId, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                                )
                            }
                        }
                    }

                    // Visual discovered models catalog + expandable trace log
                    MediaDiscoveryPanel(
                        result = discoveryResult,
                        busy = discoverBusy,
                        selectedModelId = modelId,
                        preferredKind = protocol.kind,
                        onSelectModel = { picked ->
                            modelId = picked.id
                            if (savedModels.none { it.equals(picked.id, ignoreCase = true) }) {
                                savedModels = (listOf(picked.id) + savedModels).take(24)
                            }
                        }
                    )

                    if (protocol.kind == MediaEndpointKind.IMAGE) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = defaultSize,
                                onValueChange = { defaultSize = it },
                                label = { Text(stringResource(R.string.media_gen_field_size)) },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = defaultAspect,
                                onValueChange = { defaultAspect = it },
                                label = { Text(stringResource(R.string.media_gen_field_aspect)) },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        val parsedMaxImages = maxImages.trim().toIntOrNull()
                        val maxImagesInvalid = maxImages.trim().isNotEmpty() &&
                            (parsedMaxImages == null || parsedMaxImages !in 1..MediaEndpointConfig.HARD_MAX_IMAGES_PER_REQUEST)
                        val effectiveMaxImages = parsedMaxImages ?: MediaEndpointConfig.DEFAULT_MAX_IMAGES_PER_REQUEST
                        OutlinedTextField(
                            value = maxImages,
                            onValueChange = { v -> maxImages = v.filter(Char::isDigit).take(3) },
                            label = { Text(stringResource(R.string.media_gen_field_max_images)) },
                            placeholder = { Text("4") },
                            isError = maxImagesInvalid,
                            singleLine = true,
                            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                                keyboardType = androidx.compose.ui.text.input.KeyboardType.Number
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            listOf(1, 4, 10, 20, 30).forEach { presetVal ->
                                FilterChip(
                                    selected = parsedMaxImages == presetVal,
                                    onClick = { maxImages = presetVal.toString() },
                                    label = { Text(presetVal.toString(), fontSize = 11.sp) }
                                )
                            }
                        }
                        Text(
                            text = stringResource(R.string.media_gen_max_images_hint),
                            fontSize = ForgeType.Caption,
                            color = ForgeColors.TextSecondary
                        )
                        if (effectiveMaxImages > MediaEndpointConfig.DEFAULT_MAX_IMAGES_PER_REQUEST) {
                            Surface(
                                color = ForgeColors.AccentAmber.copy(alpha = 0.14f),
                                shape = ForgeRadius.ShapeS,
                                border = BorderStroke(1.dp, ForgeColors.AccentAmber.copy(alpha = 0.45f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = stringResource(R.string.media_gen_max_images_warn),
                                    fontSize = ForgeType.Caption,
                                    color = ForgeColors.AccentAmber,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                                )
                            }
                        }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = defaultAspect,
                                onValueChange = { defaultAspect = it },
                                label = { Text(stringResource(R.string.media_gen_field_aspect)) },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = defaultDuration,
                                onValueChange = { defaultDuration = it.filter(Char::isDigit) },
                                label = { Text(stringResource(R.string.media_gen_field_duration)) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f)
                            )
                        }
                        OutlinedTextField(
                            value = defaultResolution,
                            onValueChange = { defaultResolution = it },
                            label = { Text(stringResource(R.string.media_gen_field_resolution)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    TextButton(onClick = { showAdvanced = !showAdvanced }) {
                        Text(stringResource(R.string.media_gen_advanced_toggle), fontSize = 12.sp)
                    }

                    if (showAdvanced) {
                        OutlinedTextField(
                            value = modelsEndpointUrl,
                            onValueChange = { modelsEndpointUrl = it },
                            label = { Text(stringResource(R.string.media_gen_field_models_url)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = outputJsonPath,
                            onValueChange = { outputJsonPath = it },
                            label = { Text(stringResource(R.string.media_gen_field_output_path)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (protocol.kind == MediaEndpointKind.VIDEO) {
                            OutlinedTextField(
                                value = jobIdJsonPath,
                                onValueChange = { jobIdJsonPath = it },
                                label = { Text(stringResource(R.string.media_gen_field_job_id_path)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        val headersInvalid = customHeaders.trim().isNotEmpty() && runCatching {
                            kotlinx.serialization.json.Json.parseToJsonElement(customHeaders.trim())
                        }.isFailure
                        val extraBodyInvalid = extraBody.trim().isNotEmpty() && runCatching {
                            kotlinx.serialization.json.Json.parseToJsonElement(extraBody.trim())
                        }.isFailure
                        val trimmedBaseUrl = baseUrl.trim()
                        val urlInvalid = trimmedBaseUrl.isNotEmpty() &&
                            !trimmedBaseUrl.startsWith("http://", ignoreCase = true) &&
                            !trimmedBaseUrl.startsWith("https://", ignoreCase = true)
                        OutlinedTextField(
                            value = customHeaders,
                            onValueChange = { customHeaders = it },
                            isError = headersInvalid,
                            label = { Text(stringResource(R.string.media_gen_field_headers)) },
                            minLines = 2,
                            maxLines = 4,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = extraBody,
                            onValueChange = { extraBody = it },
                            isError = extraBodyInvalid,
                            label = { Text(stringResource(R.string.media_gen_field_extra_body)) },
                            minLines = 2,
                            maxLines = 4,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = stringResource(R.string.media_gen_field_insecure_ssl),
                                fontSize = ForgeType.Meta,
                                color = ForgeColors.TextPrimary
                            )
                            Switch(checked = allowInsecureSsl, onCheckedChange = { allowInsecureSsl = it })
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
                val canSave = !runCatching {
                    val h = customHeaders.trim()
                    if (h.isNotEmpty()) kotlinx.serialization.json.Json.parseToJsonElement(h)
                    val eb = extraBody.trim()
                    if (eb.isNotEmpty()) kotlinx.serialization.json.Json.parseToJsonElement(eb)
                }.isFailure && (
                    baseUrl.trim().isEmpty() ||
                        baseUrl.trim().startsWith("http://", ignoreCase = true) ||
                        baseUrl.trim().startsWith("https://", ignoreCase = true)
                    ) && (
                    protocol !in setOf(MediaApiProtocol.CUSTOM_IMAGE_HTTP, MediaApiProtocol.CUSTOM_VIDEO_ASYNC) ||
                        baseUrl.trim().isNotEmpty()
                    ) && (
                    protocol.kind != MediaEndpointKind.IMAGE ||
                        maxImages.trim().isEmpty() ||
                        (maxImages.trim().toIntOrNull() in 1..MediaEndpointConfig.HARD_MAX_IMAGES_PER_REQUEST)
                    )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.action_cancel))
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(enabled = canSave, onClick = { onSave(buildDraft()) }) {
                        Text(stringResource(R.string.action_save))
                    }
                }
            }
        }
    }
}

@Composable
private fun MediaEndpointTestDialog(
    endpoint: MediaEndpointConfig,
    busy: Boolean,
    lastResult: MediaGenerationResult?,
    onRun: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var prompt by remember(endpoint.id) {
        mutableStateOf(
            if (endpoint.kind == MediaEndpointKind.IMAGE) "Minimalist geometric sunset over mountains, clean vector art"
            else "Gentle ocean waves on a sunset beach, smooth cinematic camera pan"
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ForgeColors.SurfaceCard,
        title = { Text(stringResource(R.string.media_gen_test_dialog_title_fmt, endpoint.name), fontSize = ForgeType.Title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = prompt,
                    onValueChange = { prompt = it },
                    label = { Text(stringResource(R.string.media_gen_test_prompt_label)) },
                    minLines = 2,
                    maxLines = 4,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                )
                if (busy) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(stringResource(R.string.media_gen_test_running), fontSize = ForgeType.Meta, color = ForgeColors.TextSecondary)
                    }
                } else if (lastResult != null) {
                    val color = when {
                        lastResult.ok && lastResult.status == "COMPLETED" -> ForgeColors.AccentEmerald
                        lastResult.ok -> ForgeColors.AccentAmber
                        else -> ForgeColors.DangerRed
                    }
                    val summary = when {
                        lastResult.ok && lastResult.status == "COMPLETED" -> stringResource(
                            R.string.media_gen_test_ok_fmt,
                            lastResult.files.size,
                            lastResult.elapsedMs,
                            lastResult.files.firstOrNull()?.workspacePath.orEmpty()
                        )
                        lastResult.ok -> stringResource(R.string.media_gen_test_in_progress_fmt, lastResult.jobId.orEmpty())
                        else -> "${lastResult.errorCode ?: "ERROR"}: ${lastResult.error.orEmpty()}"
                    }
                    Text(text = summary, fontSize = ForgeType.Meta, color = color)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onRun(prompt) },
                enabled = !busy && prompt.isNotBlank()
            ) {
                Text(stringResource(R.string.media_gen_test_btn))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_close))
            }
        }
    )
}
