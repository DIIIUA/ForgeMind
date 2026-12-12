package com.forgemind.app.ui.screens.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.forgemind.app.R
import com.forgemind.app.data.knowledge.KnowledgeDocumentEntity
import com.forgemind.app.data.memory.MemoryScope
import com.forgemind.app.ui.MainViewModel

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KnowledgeManagerDialog(vm: MainViewModel) {
    val session by vm.knowledgeDialogSession.collectAsState()
    val sid = session ?: return
    val currentSession by vm.currentSession.collectAsState()
    val providers by vm.providerConfigs.collectAsState()
    val documents by vm.knowledgeDocuments.collectAsState()
    val results by vm.knowledgeResults.collectAsState()
    val reading by vm.knowledgeReading.collectAsState()
    val busy by vm.knowledgeBusy.collectAsState()
    val error by vm.knowledgeError.collectAsState()
    val settings by vm.agentSettings.collectAsState()
    val semanticReady by vm.semanticModelReady.collectAsState()
    val androidContext = LocalContext.current
    var query by remember(sid) { mutableStateOf("") }
    var mode by remember(sid) { mutableStateOf("auto") }
    var lastSearchedQuery by remember(sid) { mutableStateOf("") }
    var lastSearchedMode by remember(sid) { mutableStateOf("auto") }
    var scope by remember(sid) { mutableStateOf(MemoryScope.CHAT) }
    var scopeMenu by remember { mutableStateOf(false) }
    var replacing by remember { mutableStateOf<KnowledgeDocumentEntity?>(null) }
    var removing by remember { mutableStateOf<KnowledgeDocumentEntity?>(null) }
    var showSemanticSettings by remember { mutableStateOf(false) }

    val availableScopes = remember(currentSession, providers) {
        val active = currentSession
        val resolvedModel = active?.let { s ->
            s.modelId.ifBlank { providers[s.providerId]?.modelId.orEmpty() }
        }.orEmpty()
        buildList {
            add(MemoryScope.CHAT)
            if (!active?.folderId.isNullOrBlank()) add(MemoryScope.FOLDER)
            if (!active?.assistantId.isNullOrBlank()) add(MemoryScope.ASSISTANT)
            if (active != null && active.providerId.isNotBlank() && resolvedModel.isNotBlank()) add(MemoryScope.MODEL)
            add(MemoryScope.GLOBAL)
        }
    }
    LaunchedEffect(availableScopes) {
        if (scope !in availableScopes) scope = MemoryScope.CHAT
    }

    val addPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) vm.importKnowledge(uris, scope, replacing = null)
    }
    val replacePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val target = replacing
        replacing = null
        if (uri != null && target != null) {
            vm.importKnowledge(listOf(uri), MemoryScope.valueOf(target.scopeType), replacing = target)
        }
    }
    LaunchedEffect(sid) { vm.refreshKnowledge() }
    com.forgemind.app.ui.components.RestoreDialogDensity {
    val maxDialogH = minOf(760.dp, androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp * 0.88f)
    Dialog(onDismissRequest = vm::closeKnowledge, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = MaterialTheme.shapes.large,
            color = com.forgemind.app.ui.theme.ForgeColors.SurfaceCard,
            contentColor = com.forgemind.app.ui.theme.ForgeColors.TextPrimary,
            modifier = Modifier.imePadding().fillMaxWidth().padding(12.dp).widthIn(max = 820.dp)
        ) {
            Column(Modifier.padding(16.dp).heightIn(max = maxDialogH), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.knowledge_title), style = MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.knowledge_description), style = MaterialTheme.typography.bodySmall)
                Row {
                    Text(stringResource(R.string.knowledge_enable), Modifier.weight(1f))
                    Switch(settings.knowledgeEnabled, { vm.saveAgentSettings(settings.copy(knowledgeEnabled = it)) })
                }
                if (settings.knowledgeEnabled) {
                    Text(
                        stringResource(R.string.knowledge_budget_fmt, settings.knowledgeBudgetTokens),
                        style = MaterialTheme.typography.bodySmall
                    )
                    Slider(
                        value = settings.knowledgeBudgetTokens.coerceIn(256, 4096).toFloat(),
                        onValueChange = {
                            vm.saveAgentSettings(
                                settings.copy(knowledgeBudgetTokens = (it.toInt() / 256 * 256).coerceIn(256, 4096))
                            )
                        },
                        valueRange = 256f..4096f,
                        steps = 14
                    )
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box {
                        TextButton(onClick = { scopeMenu = true }, enabled = !busy) { Text(knowledgeScopeLabel(scope)) }
                        DropdownMenu(scopeMenu, { scopeMenu = false }) {
                            availableScopes.forEach { option -> DropdownMenuItem(text = { Text(knowledgeScopeLabel(option)) },
                                onClick = { scope = option; scopeMenu = false }) }
                        }
                    }
                    Button(onClick = { replacing = null; addPicker.launch(arrayOf("*/*")) }, enabled = !busy) { Text(stringResource(R.string.knowledge_import)) }
                    TextButton(onClick = { vm.refreshKnowledge() }, enabled = !busy) { Text(stringResource(R.string.knowledge_refresh)) }
                }
                OutlinedTextField(query, { query = it }, label = { Text(stringResource(R.string.knowledge_query)) }, modifier = Modifier.fillMaxWidth(), maxLines = 3)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("auto", "text", "semantic").forEach { option -> FilterChip(mode == option, { mode = option }, label = { Text(stringResource(when(option) { "text" -> R.string.knowledge_mode_text; "semantic" -> R.string.knowledge_mode_semantic; else -> R.string.knowledge_mode_auto })) }, enabled = !busy) }
                    TextButton(onClick = {
                        lastSearchedQuery = query
                        lastSearchedMode = mode
                        vm.searchKnowledge(query, mode)
                    }, enabled = !busy && query.isNotBlank()) { Text(stringResource(R.string.knowledge_search)) }
                }
                if (mode == "semantic" && !semanticReady) {
                    TextButton(onClick = { showSemanticSettings = true }, enabled = !busy) {
                        Text(stringResource(R.string.semantic_dlg_download))
                    }
                }
                if (busy) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(Modifier.size(22.dp))
                    TextButton(onClick = vm::cancelKnowledge) { Text(stringResource(R.string.action_stop)) }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                LazyColumn(Modifier.weight(1f, fill = false).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    results?.let { result ->
                        item {
                            Text(stringResource(R.string.knowledge_results, result.hits.size), style = MaterialTheme.typography.bodySmall)
                            if (result.nextCandidateOffset != null) Text(stringResource(R.string.knowledge_candidate_note))
                            if (result.mode.endsWith("semantic_unavailable")) {
                                Text(stringResource(R.string.knowledge_semantic_fallback), style = MaterialTheme.typography.bodySmall)
                                TextButton(onClick = { showSemanticSettings = true }, enabled = !busy) {
                                    Text(stringResource(R.string.knowledge_semantic_setup_btn))
                                }
                            }
                        }
                        items(result.hits, key = { it.citation }) { hit ->
                            OutlinedCard(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(10.dp)) {
                                    Text(hit.title, style = MaterialTheme.typography.titleSmall)
                                    Text("${hit.citation} · ${hit.sourceName} · ${hit.startLine}–${hit.endLine}")
                                    SelectionContainer { Text(hit.text) }
                                    TextButton(onClick = { vm.readKnowledge(hit.citation) }, enabled = !busy) { Text(stringResource(R.string.knowledge_read)) }
                                }
                            }
                        }
                        result.nextCandidateOffset?.let { offset -> item {
                            TextButton(onClick = { vm.searchKnowledge(lastSearchedQuery.ifBlank { query }, lastSearchedMode, offset) }, enabled = !busy) { Text(stringResource(R.string.knowledge_next_candidates)) }
                        } }
                    }
                    item { Text(stringResource(R.string.knowledge_documents), style = MaterialTheme.typography.titleMedium) }
                    if (documents.isEmpty()) item { Text(stringResource(R.string.knowledge_empty)) }
                    items(documents, key = { it.id }) { doc ->
                        OutlinedCard(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(10.dp)) {
                                Text(doc.title, style = MaterialTheme.typography.titleSmall)
                                Text("${knowledgeScopeLabel(MemoryScope.valueOf(doc.scopeType))} · ${doc.chunkCount} · ${doc.sourceName} · v${doc.revision}", style = MaterialTheme.typography.bodySmall)
                                FlowRow {
                                    TextButton(onClick = { vm.readKnowledge("[KB:${doc.id}@${doc.revision}#0]") }, enabled = !busy) { Text(stringResource(R.string.knowledge_read)) }
                                    TextButton(onClick = { vm.toggleKnowledge(doc) }, enabled = !busy) { Text(stringResource(if (doc.enabled) R.string.knowledge_disable else R.string.knowledge_enable_document)) }
                                    TextButton(onClick = { replacing = doc; replacePicker.launch(arrayOf("*/*")) }, enabled = !busy) { Text(stringResource(R.string.knowledge_replace)) }
                                    TextButton(onClick = { removing = doc }, enabled = !busy) { Text(stringResource(R.string.knowledge_remove)) }
                                }
                            }
                        }
                    }
                    if (documents.size >= 100 && documents.size % 100 == 0) item {
                        TextButton(onClick = { vm.refreshKnowledge(more = true) }, enabled = !busy) { Text(stringResource(R.string.knowledge_more)) }
                    }
                }
                TextButton(onClick = { if (busy) vm.cancelKnowledge(); vm.closeKnowledge() }) { Text(stringResource(R.string.action_close)) }
            }
        }
    }
    }
    if (showSemanticSettings) SemanticModelDialog(vm) { showSemanticSettings = false }
    removing?.let { doc -> com.forgemind.app.ui.components.RestoreDialogDensity { AlertDialog(onDismissRequest = { removing = null },
        containerColor = com.forgemind.app.ui.theme.ForgeColors.SurfaceCard,
        title = { Text(stringResource(R.string.knowledge_remove)) },
        text = { Text(stringResource(R.string.knowledge_remove_confirm, doc.title)) },
        confirmButton = { TextButton(onClick = { vm.removeKnowledge(doc); removing = null }) { Text(stringResource(R.string.knowledge_remove)) } },
        dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.action_close)) } }) } }
    reading?.let { hit -> com.forgemind.app.ui.components.RestoreDialogDensity { AlertDialog(onDismissRequest = { vm.knowledgeReading.value = null },
        containerColor = com.forgemind.app.ui.theme.ForgeColors.SurfaceCard,
        title = { Text(hit.title) },
        text = { LazyColumn(Modifier.heightIn(max = 460.dp)) {
            item { SelectionContainer { Text("${hit.citation}\n${hit.sourceName}\n${hit.startLine}–${hit.endLine}\nSHA-256 ${hit.sourceHash}\n\n${hit.text}") } }
        } },
        confirmButton = { TextButton(onClick = {
            runCatching {
                (androidContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                    ?.setPrimaryClip(ClipData.newPlainText("Knowledge citation", hit.citation))
                vm.showToast(androidContext.getString(R.string.copied_to_clipboard))
            }
        }) { Text(stringResource(R.string.knowledge_copy_citation)) } },
        dismissButton = { TextButton(onClick = { vm.knowledgeReading.value = null }) { Text(stringResource(R.string.action_close)) } }) } }
}

@Composable
private fun knowledgeScopeLabel(scope: MemoryScope): String = stringResource(when(scope) {
    MemoryScope.CHAT -> R.string.knowledge_scope_chat
    MemoryScope.FOLDER -> R.string.knowledge_scope_folder
    MemoryScope.ASSISTANT -> R.string.knowledge_scope_assistant
    MemoryScope.MODEL -> R.string.knowledge_scope_model
    MemoryScope.GLOBAL -> R.string.knowledge_scope_global
})
