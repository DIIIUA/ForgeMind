package com.forgemind.app.ui.screens.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.forgemind.app.R
import com.forgemind.app.data.model.ProviderCategory
import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.ui.localizedLabel
import com.forgemind.app.llm.CustomHeadersParser
import com.forgemind.app.llm.LlmHttpFactory
import com.forgemind.app.llm.ProviderConfigImporter
import com.forgemind.app.ui.components.ForgeActionPill
import com.forgemind.app.ui.theme.FmIcons
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.ForgeRadius
import com.forgemind.app.ui.theme.ForgeType
import com.forgemind.app.ui.theme.MonoFont
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.util.UUID

private val prettyExtraJson = Json {
    prettyPrint = true
    prettyPrintIndent = "  "
}

private data class HeaderRowDraft(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val value: String,
    val revealed: Boolean = false
)

@Composable
internal fun ProviderSectionCard(
    title: String,
    icon: ImageVector,
    accentColor: Color = ForgeColors.AccentBlue,
    badge: String? = null,
    badgeColor: Color = accentColor,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        color = ForgeColors.SurfaceCard,
        shape = ForgeRadius.ShapeS,
        border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .background(accentColor.copy(alpha = 0.16f), RoundedCornerShape(8.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                    Text(
                        text = title,
                        fontSize = ForgeType.Meta,
                        fontWeight = FontWeight.SemiBold,
                        color = ForgeColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (!badge.isNullOrBlank()) {
                    Surface(
                        color = badgeColor.copy(alpha = 0.14f),
                        shape = ForgeRadius.ShapeXS,
                        border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.45f))
                    ) {
                        Text(
                            text = badge,
                            fontSize = ForgeType.Caption,
                            fontWeight = FontWeight.SemiBold,
                            color = badgeColor,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                }
            }
            content()
        }
    }
}

/**
 * Dual-mode Custom HTTP Headers editor (`Fields` key-value rows + multi-line `JSON`).
 * Never truncates multi-line pasted text or whitespace, validates live, masks secret values,
 * and supports smart paste of pretty JSON, wrapped `customHeaders`, `Header: Value` lines, or `curl -H`.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CustomHeadersEditorCard(
    headersJson: String,
    onHeadersJsonChange: (String) -> Unit,
    keySeed: Any = Unit,
    compact: Boolean = false
) {
    val clipboard = LocalClipboardManager.current
    val parseResult = remember(headersJson) { CustomHeadersParser.parse(headersJson) }
    var jsonMode by remember(keySeed) { mutableStateOf(!parseResult.isValid) }
    var rows by remember(keySeed) {
        mutableStateOf(
            parseResult.headers.entries.map { (k, v) -> HeaderRowDraft(name = k, value = v) }
        )
    }

    // Keep key-value rows synchronized whenever headersJson changes externally (e.g. template/import/paste)
    LaunchedEffect(headersJson) {
        val currentMap = rows.filter { it.name.isNotBlank() }.associate { it.name.trim() to it.value.trim() }
        if (parseResult.isValid && parseResult.headers != currentMap) {
            val prevReveal = rows.associate { it.name.trim().lowercase() to it.revealed }
            rows = parseResult.headers.entries.map { (k, v) ->
                HeaderRowDraft(
                    name = k,
                    value = v,
                    revealed = prevReveal[k.trim().lowercase()] ?: false
                )
            }
        }
    }

    fun emitRowsToJson(nextRows: List<HeaderRowDraft>) {
        rows = nextRows
        val map = linkedMapOf<String, String>()
        for (r in nextRows) {
            val k = r.name.trim()
            if (k.isNotEmpty()) map[k] = r.value.trim()
        }
        onHeadersJsonChange(CustomHeadersParser.toPrettyJson(map))
    }

    fun pasteFromClipboard() {
        val rawClip = clipboard.getText()?.text.orEmpty()
        if (rawClip.isBlank()) return
        val parsed = CustomHeadersParser.parse(rawClip)
        if (parsed.isValid && parsed.headers.isNotEmpty()) {
            val merged = linkedMapOf<String, String>()
            if (parseResult.isValid) merged.putAll(parseResult.headers)
            merged.putAll(parsed.headers)
            val pretty = CustomHeadersParser.toPrettyJson(merged)
            rows = merged.entries.map { (k, v) -> HeaderRowDraft(name = k, value = v) }
            onHeadersJsonChange(pretty)
        } else {
            // Switch to JSON mode so the user sees the exact pasted text and validation hint
            jsonMode = true
            onHeadersJsonChange(rawClip)
        }
    }

    val statusColor = when {
        !parseResult.isValid -> ForgeColors.DangerRed
        parseResult.headers.isNotEmpty() -> ForgeColors.AccentEmerald
        else -> ForgeColors.TextSecondary
    }
    val statusBadge = when {
        !parseResult.isValid -> "JSON !"
        parseResult.headers.isNotEmpty() -> stringResource(R.string.prov_headers_valid_fmt, parseResult.headers.size)
        else -> null
    }

    Surface(
        color = if (compact) ForgeColors.SurfaceElevated else ForgeColors.SurfaceCard,
        shape = ForgeRadius.ShapeS,
        border = BorderStroke(
            1.dp,
            if (!parseResult.isValid) ForgeColors.DangerRed.copy(alpha = 0.65f)
            else if (parseResult.headers.isNotEmpty()) ForgeColors.AccentCyan.copy(alpha = 0.45f)
            else ForgeColors.BorderSubtle
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Header row + mode toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = FmIcons.Shield,
                        contentDescription = null,
                        tint = if (!parseResult.isValid) ForgeColors.DangerRed else ForgeColors.AccentCyan,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = stringResource(R.string.prov_section_headers),
                        fontSize = ForgeType.Meta,
                        fontWeight = FontWeight.SemiBold,
                        color = ForgeColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ForgeActionPill(
                        text = stringResource(R.string.prov_headers_mode_fields),
                        active = !jsonMode,
                        enabled = parseResult.isValid,
                        accentColor = ForgeColors.AccentCyan,
                        minHeight = 26.dp,
                        fontSize = ForgeType.Caption,
                        horizontalPadding = 8.dp,
                        verticalPadding = 3.dp,
                        onClick = {
                            if (parseResult.isValid) {
                                rows = parseResult.headers.entries.map { (k, v) -> HeaderRowDraft(name = k, value = v) }
                                jsonMode = false
                            }
                        }
                    )
                    ForgeActionPill(
                        text = stringResource(R.string.prov_headers_mode_json),
                        active = jsonMode,
                        accentColor = ForgeColors.AccentBlue,
                        minHeight = 26.dp,
                        fontSize = ForgeType.Caption,
                        horizontalPadding = 8.dp,
                        verticalPadding = 3.dp,
                        onClick = {
                            if (parseResult.isValid) {
                                onHeadersJsonChange(CustomHeadersParser.toPrettyJson(parseResult.headers))
                            }
                            jsonMode = true
                        }
                    )
                }
            }

            // Quick Action Pills: Paste | + CF-Access | + Header | Format | Clear
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                ForgeActionPill(
                    text = stringResource(R.string.prov_headers_paste_btn),
                    icon = FmIcons.Paste,
                    accentColor = ForgeColors.AccentBlue,
                    minHeight = 28.dp,
                    fontSize = ForgeType.Caption,
                    horizontalPadding = 8.dp,
                    verticalPadding = 3.dp,
                    onClick = { pasteFromClipboard() }
                )
                ForgeActionPill(
                    text = stringResource(R.string.prov_headers_cf_access_btn),
                    icon = FmIcons.Shield,
                    accentColor = ForgeColors.AccentAmber,
                    minHeight = 28.dp,
                    fontSize = ForgeType.Caption,
                    horizontalPadding = 8.dp,
                    verticalPadding = 3.dp,
                    onClick = {
                        val existing = if (parseResult.isValid) parseResult.headers.toMutableMap() else linkedMapOf()
                        if (existing.keys.none { it.equals("CF-Access-Client-Id", ignoreCase = true) }) {
                            existing["CF-Access-Client-Id"] = ""
                        }
                        if (existing.keys.none { it.equals("CF-Access-Client-Secret", ignoreCase = true) }) {
                            existing["CF-Access-Client-Secret"] = ""
                        }
                        rows = existing.entries.map { (k, v) -> HeaderRowDraft(name = k, value = v) }
                        onHeadersJsonChange(CustomHeadersParser.toPrettyJson(existing))
                        jsonMode = false
                    }
                )
                if (!jsonMode) {
                    ForgeActionPill(
                        text = stringResource(R.string.prov_headers_add_btn),
                        icon = FmIcons.Add,
                        accentColor = ForgeColors.AccentEmerald,
                        minHeight = 28.dp,
                        fontSize = ForgeType.Caption,
                        horizontalPadding = 8.dp,
                        verticalPadding = 3.dp,
                        onClick = {
                            rows = rows + HeaderRowDraft(name = "", value = "", revealed = true)
                        }
                    )
                } else {
                    ForgeActionPill(
                        text = stringResource(R.string.prov_headers_format_btn),
                        icon = FmIcons.FileCode,
                        accentColor = ForgeColors.AccentEmerald,
                        enabled = parseResult.isValid && headersJson.isNotBlank(),
                        minHeight = 28.dp,
                        fontSize = ForgeType.Caption,
                        horizontalPadding = 8.dp,
                        verticalPadding = 3.dp,
                        onClick = {
                            onHeadersJsonChange(CustomHeadersParser.formatForEditor(headersJson))
                        }
                    )
                }
                if (headersJson.trim().isNotEmpty() && headersJson.trim() != "{}" || rows.isNotEmpty()) {
                    ForgeActionPill(
                        text = stringResource(R.string.prov_headers_clear_btn),
                        icon = FmIcons.Close,
                        accentColor = ForgeColors.DangerRed,
                        minHeight = 28.dp,
                        fontSize = ForgeType.Caption,
                        horizontalPadding = 8.dp,
                        verticalPadding = 3.dp,
                        onClick = {
                            rows = emptyList()
                            onHeadersJsonChange("{}")
                        }
                    )
                }
            }

            if (!jsonMode && parseResult.isValid) {
                if (rows.isEmpty()) {
                    Text(
                        text = stringResource(R.string.prov_headers_empty_hint),
                        fontSize = ForgeType.Caption,
                        lineHeight = 16.sp,
                        color = ForgeColors.TextSecondary
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        rows.forEachIndexed { idx, row ->
                            val isSecret = CustomHeadersParser.isSensitiveHeader(row.name)
                            Surface(
                                color = ForgeColors.SurfaceDark,
                                shape = ForgeRadius.ShapeXS,
                                border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        OutlinedTextField(
                                            value = row.name,
                                            onValueChange = { nextName ->
                                                val updated = rows.toMutableList()
                                                updated[idx] = row.copy(name = nextName.replace("\n", "").replace("\r", ""))
                                                emitRowsToJson(updated)
                                            },
                                            label = { Text(stringResource(R.string.prov_headers_name_label), fontSize = ForgeType.Caption) },
                                            placeholder = { Text("CF-Access-Client-Id", fontFamily = MonoFont, fontSize = ForgeType.Caption) },
                                            textStyle = TextStyle(fontFamily = MonoFont, fontSize = ForgeType.Caption),
                                            singleLine = true,
                                            isError = row.name.isNotBlank() && !CustomHeadersParser.isValidHeaderName(row.name.trim()),
                                            modifier = Modifier.weight(1f)
                                        )
                                        IconButton(
                                            onClick = {
                                                val updated = rows.toMutableList().apply { removeAt(idx) }
                                                emitRowsToJson(updated)
                                            },
                                            modifier = Modifier.size(34.dp)
                                        ) {
                                            Icon(
                                                imageVector = FmIcons.Delete,
                                                contentDescription = stringResource(R.string.action_delete),
                                                tint = ForgeColors.DangerRed,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                    OutlinedTextField(
                                        value = row.value,
                                        onValueChange = { nextVal ->
                                            val updated = rows.toMutableList()
                                            updated[idx] = row.copy(value = nextVal.replace("\n", "").replace("\r", ""))
                                            emitRowsToJson(updated)
                                        },
                                        label = { Text(stringResource(R.string.prov_headers_value_label), fontSize = ForgeType.Caption) },
                                        textStyle = TextStyle(fontFamily = MonoFont, fontSize = ForgeType.Caption),
                                        singleLine = true,
                                        visualTransformation = if (isSecret && !row.revealed) PasswordVisualTransformation() else VisualTransformation.None,
                                        trailingIcon = if (isSecret) {
                                            {
                                                IconButton(
                                                    onClick = {
                                                        val updated = rows.toMutableList()
                                                        updated[idx] = row.copy(revealed = !row.revealed)
                                                        rows = updated
                                                    },
                                                    modifier = Modifier.size(32.dp)
                                                ) {
                                                    Icon(
                                                        imageVector = if (row.revealed) FmIcons.LockOpen else FmIcons.Lock,
                                                        contentDescription = stringResource(if (row.revealed) R.string.action_hide_secret else R.string.action_show_secret),
                                                        tint = ForgeColors.TextSecondary,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                }
                                            }
                                        } else null,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                // Multi-line JSON editor: singleLine = false guarantees multi-line / spaced JSON pastes in full!
                OutlinedTextField(
                    value = headersJson,
                    onValueChange = { onHeadersJsonChange(it) },
                    label = { Text(stringResource(R.string.settings_custom_headers_json)) },
                    placeholder = {
                        Text(
                            "{\n  \"CF-Access-Client-Id\": \"...\",\n  \"CF-Access-Client-Secret\": \"...\"\n}",
                            fontFamily = MonoFont,
                            fontSize = ForgeType.Caption
                        )
                    },
                    textStyle = TextStyle(fontFamily = MonoFont, fontSize = ForgeType.Caption, lineHeight = 18.sp),
                    singleLine = false,
                    minLines = 3,
                    maxLines = 10,
                    isError = !parseResult.isValid,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (!parseResult.isValid) {
                Surface(
                    color = ForgeColors.DangerRed.copy(alpha = 0.12f),
                    shape = ForgeRadius.ShapeXS,
                    border = BorderStroke(1.dp, ForgeColors.DangerRed.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(FmIcons.Warning, null, tint = ForgeColors.DangerRed, modifier = Modifier.size(15.dp))
                        Text(
                            text = parseResult.error.orEmpty(),
                            fontSize = ForgeType.Caption,
                            lineHeight = 16.sp,
                            color = ForgeColors.DangerRed
                        )
                    }
                }
            } else if (statusBadge != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(FmIcons.CheckCircle, null, tint = statusColor, modifier = Modifier.size(14.dp))
                    Text(
                        text = statusBadge,
                        fontSize = ForgeType.Caption,
                        color = statusColor,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ExtraBodyJsonField(
    extraBodyJson: String,
    onExtraBodyJsonChange: (String) -> Unit
) {
    val clipboard = LocalClipboardManager.current
    val validation = remember(extraBodyJson) {
        val cleaned = CustomHeadersParser.sanitizeText(extraBodyJson)
        if (cleaned.isBlank() || cleaned == "{}") {
            true to null
        } else {
            val noTrailing = CustomHeadersParser.stripTrailingCommas(cleaned)
            val parsed = runCatching { LlmHttpFactory.json.parseToJsonElement(noTrailing) }.getOrNull()
            if (parsed is JsonObject) true to parsed else false to null
        }
    }
    val isValid = validation.first
    val parsedObj = validation.second

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(
            value = extraBodyJson,
            onValueChange = { onExtraBodyJsonChange(it) },
            label = { Text(stringResource(R.string.prov_extra_body_label)) },
            placeholder = {
                Text(
                    "{\"chat_template_kwargs\":{\"enable_thinking\":false}}",
                    fontFamily = MonoFont,
                    fontSize = ForgeType.Caption
                )
            },
            textStyle = TextStyle(fontFamily = MonoFont, fontSize = ForgeType.Caption, lineHeight = 18.sp),
            singleLine = false,
            minLines = 2,
            maxLines = 8,
            isError = !isValid,
            supportingText = if (!isValid) {
                { Text(stringResource(R.string.prov_extra_body_invalid), color = ForgeColors.DangerRed, fontSize = ForgeType.Caption) }
            } else if (parsedObj != null && parsedObj.isNotEmpty()) {
                { Text(stringResource(R.string.prov_extra_body_valid), color = ForgeColors.AccentEmerald, fontSize = ForgeType.Caption) }
            } else null,
            modifier = Modifier.fillMaxWidth()
        )

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            ForgeActionPill(
                text = stringResource(R.string.prov_headers_paste_btn),
                icon = FmIcons.Paste,
                accentColor = ForgeColors.AccentBlue,
                minHeight = 28.dp,
                fontSize = ForgeType.Caption,
                horizontalPadding = 8.dp,
                verticalPadding = 3.dp,
                onClick = {
                    val clip = clipboard.getText()?.text.orEmpty()
                    if (clip.isNotBlank()) onExtraBodyJsonChange(clip)
                }
            )
            if (parsedObj != null && parsedObj.isNotEmpty()) {
                ForgeActionPill(
                    text = stringResource(R.string.prov_headers_format_btn),
                    icon = FmIcons.FileCode,
                    accentColor = ForgeColors.AccentEmerald,
                    minHeight = 28.dp,
                    fontSize = ForgeType.Caption,
                    horizontalPadding = 8.dp,
                    verticalPadding = 3.dp,
                    onClick = {
                        onExtraBodyJsonChange(prettyExtraJson.encodeToString(JsonObject.serializer(), parsedObj))
                    }
                )
            }
            val extraSnippets = listOf(
                "Clear {}" to "{}",
                "Qwen no-think" to "{\"chat_template_kwargs\":{\"enable_thinking\":false}}",
                "OpenRouter fallbacks" to "{\"provider\":{\"allow_fallbacks\":true}}",
                "OpenRouter image gen" to "{\"modalities\":[\"image\",\"text\"]}",
                "Reasoning high" to "{\"reasoning_effort\":\"high\"}"
            )
            extraSnippets.forEach { (label, snippet) ->
                ForgeActionPill(
                    text = label,
                    fontSize = ForgeType.Caption,
                    minHeight = 28.dp,
                    horizontalPadding = 8.dp,
                    verticalPadding = 3.dp,
                    onClick = { onExtraBodyJsonChange(snippet) }
                )
            }
        }
    }
}

/**
 * 1-tap JSON / cURL importer dialog for adding Cloudflare Access / Ollama / OpenAI / Anthropic / Gemini
 * endpoints without manual field-by-field copy-pasting.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ImportProviderJsonDialog(
    targetCategory: ProviderCategory? = null,
    onDismiss: () -> Unit,
    onImport: (ProviderConfig) -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var rawInput by remember { mutableStateOf("") }

    val parsed = remember(rawInput) {
        if (rawInput.isBlank()) null else ProviderConfigImporter.parse(rawInput)
    }
    val draft = parsed?.getOrNull()
    val errorMsg = parsed?.exceptionOrNull()?.message

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(FmIcons.FileCode, null, tint = ForgeColors.AccentCyan, modifier = Modifier.size(20.dp))
                Text(
                    text = stringResource(R.string.prov_import_title),
                    fontSize = ForgeType.Title,
                    fontWeight = FontWeight.Bold
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = stringResource(R.string.prov_import_desc),
                    fontSize = ForgeType.Caption,
                    lineHeight = 16.sp,
                    color = ForgeColors.TextSecondary
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    ForgeActionPill(
                        text = stringResource(R.string.prov_headers_paste_btn),
                        icon = FmIcons.Paste,
                        accentColor = ForgeColors.AccentBlue,
                        active = true,
                        minHeight = 30.dp,
                        fontSize = ForgeType.Caption,
                        onClick = {
                            val clip = clipboard.getText()?.text.orEmpty()
                            if (clip.isNotBlank()) rawInput = clip
                        }
                    )
                    if (rawInput.isNotEmpty()) {
                        ForgeActionPill(
                            text = stringResource(R.string.prov_headers_clear_btn),
                            icon = FmIcons.Close,
                            accentColor = ForgeColors.DangerRed,
                            minHeight = 30.dp,
                            fontSize = ForgeType.Caption,
                            onClick = { rawInput = "" }
                        )
                    }
                }

                OutlinedTextField(
                    value = rawInput,
                    onValueChange = { rawInput = it },
                    label = { Text(stringResource(R.string.prov_import_field_label)) },
                    placeholder = {
                        Text(
                            "{\n  \"apiUrl\": \"https://...\",\n  \"customHeaders\": {\n    \"CF-Access-Client-Id\": \"...\"\n  }\n}",
                            fontFamily = MonoFont,
                            fontSize = ForgeType.Caption
                        )
                    },
                    textStyle = TextStyle(fontFamily = MonoFont, fontSize = ForgeType.Caption, lineHeight = 17.sp),
                    singleLine = false,
                    minLines = 5,
                    maxLines = 12,
                    isError = errorMsg != null,
                    modifier = Modifier.fillMaxWidth()
                )

                if (errorMsg != null) {
                    Surface(
                        color = ForgeColors.DangerRed.copy(alpha = 0.12f),
                        shape = ForgeRadius.ShapeXS,
                        border = BorderStroke(1.dp, ForgeColors.DangerRed.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = errorMsg,
                            fontSize = ForgeType.Caption,
                            lineHeight = 16.sp,
                            color = ForgeColors.DangerRed,
                            modifier = Modifier.padding(8.dp)
                        )
                    }
                }

                if (draft != null) {
                    Surface(
                        color = ForgeColors.AccentEmerald.copy(alpha = 0.10f),
                        shape = ForgeRadius.ShapeS,
                        border = BorderStroke(1.dp, ForgeColors.AccentEmerald.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(FmIcons.CheckCircle, null, tint = ForgeColors.AccentEmerald, modifier = Modifier.size(16.dp))
                                Text(
                                    text = stringResource(R.string.prov_import_preview_title),
                                    fontSize = ForgeType.Caption,
                                    fontWeight = FontWeight.Bold,
                                    color = ForgeColors.AccentEmerald
                                )
                            }
                            HorizontalDivider(color = ForgeColors.AccentEmerald.copy(alpha = 0.25f))
                            Text(
                                text = draft.displayName,
                                fontSize = ForgeType.Meta,
                                fontWeight = FontWeight.SemiBold,
                                color = ForgeColors.TextPrimary
                            )
                            Text(
                                text = draft.baseUrl,
                                fontFamily = MonoFont,
                                fontSize = ForgeType.Caption,
                                color = ForgeColors.AccentCyan
                            )
                            Text(
                                text = "${draft.wireProtocol.localizedLabel(context)} • ${draft.authMode.localizedLabel(context)}",
                                fontSize = ForgeType.Caption,
                                color = ForgeColors.TextSecondary
                            )
                            if (draft.modelId.isNotBlank()) {
                                Text(
                                    text = "Model: ${draft.modelId}",
                                    fontFamily = MonoFont,
                                    fontSize = ForgeType.Caption,
                                    color = ForgeColors.TextPrimary
                                )
                            }
                            if (draft.customHeaders.isNotEmpty()) {
                                Text(
                                    text = stringResource(R.string.prov_headers_valid_fmt, draft.customHeaders.size),
                                    fontSize = ForgeType.Caption,
                                    fontWeight = FontWeight.SemiBold,
                                    color = ForgeColors.AccentAmber
                                )
                                draft.customHeaders.forEach { (k, v) ->
                                    Text(
                                        text = "  $k: ${CustomHeadersParser.maskHeaderValue(k, v)}",
                                        fontFamily = MonoFont,
                                        fontSize = ForgeType.Caption,
                                        color = ForgeColors.TextSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            draft.notes.forEach { note ->
                                Text(
                                    text = "• $note",
                                    fontSize = ForgeType.Caption,
                                    color = ForgeColors.TextSecondary
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = draft != null,
                onClick = {
                    if (draft != null) {
                        onImport(ProviderConfigImporter.toProviderConfig(draft, targetCategory))
                    }
                }
            ) {
                Icon(FmIcons.CheckCircle, null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.prov_import_btn))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}
