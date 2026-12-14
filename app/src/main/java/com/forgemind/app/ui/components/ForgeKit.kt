package com.forgemind.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.ForgeMotion
import com.forgemind.app.ui.theme.ForgeRadius
import com.forgemind.app.ui.theme.ForgeSpace
import com.forgemind.app.ui.theme.ForgeType
import com.forgemind.app.ui.theme.InterFont
import com.forgemind.app.ui.theme.FmIcons

/*
 * ForgeKit — shared building blocks of the 2026-11 redesign.
 * Every list, page and window is assembled from these, so any combination of features looks the same.
 */

/** Clickable with a ripple that shares its interaction source with [pressScale]. */
@Composable
fun Modifier.forgePressable(
    interactionSource: MutableInteractionSource,
    enabled: Boolean = true,
    onClick: () -> Unit
): Modifier = this
    .clickable(interactionSource = interactionSource, indication = androidx.compose.material3.ripple(), enabled = enabled, onClick = onClick)

@Composable
private fun pressScale(source: MutableInteractionSource): Float {
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, animationSpec = ForgeMotion.press(), label = "press")
    return scale
}

/** Page header: back, title on one line, optional trailing actions. 56 dp. */
@Composable
fun ForgePageHeader(
    title: String,
    onBack: () -> Unit,
    backDescription: String,
    actions: @Composable () -> Unit = {}
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .padding(horizontal = ForgeSpace.XXS),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ForgeIconButton(
            icon = FmIcons.Back,
            contentDescription = backDescription,
            onClick = onBack,
            size = ForgeSpace.Touch,
            iconSize = 22.dp
        )
        Text(
            text = title,
            fontSize = ForgeType.Title,
            fontWeight = FontWeight.SemiBold,
            color = ForgeColors.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(start = ForgeSpace.XXS)
        )
        actions()
    }
    HorizontalDivider(thickness = 1.dp, color = ForgeColors.Divider)
}

/** Small caption above a group of rows. */
@Composable
fun ForgeGroupTitle(text: String) {
    Text(
        text = text,
        fontSize = ForgeType.Meta,
        lineHeight = 18.sp,
        fontWeight = FontWeight.SemiBold,
        color = ForgeColors.TextSecondary,
        modifier = Modifier.padding(start = ForgeSpace.XS, top = ForgeSpace.L, bottom = ForgeSpace.XS)
    )
}

/** A card that holds rows separated by inset dividers. */
@Composable
fun ForgeGroup(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(ForgeRadius.ShapeM)
            .background(ForgeColors.SurfaceCard)
            .border(1.dp, ForgeColors.BorderHighlight.copy(alpha = 0.45f), ForgeRadius.ShapeM),
        content = content
    )
}

@Composable
fun ForgeRowDivider() {
    HorizontalDivider(modifier = Modifier.padding(start = 64.dp), thickness = 1.dp, color = ForgeColors.Divider)
}

/** A card with padding for free-form content (forms, guides). */
@Composable
fun ForgeCard(
    modifier: Modifier = Modifier,
    title: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(ForgeRadius.ShapeM)
            .background(ForgeColors.SurfaceCard)
            .border(1.dp, ForgeColors.BorderHighlight.copy(alpha = 0.45f), ForgeRadius.ShapeM)
            .padding(ForgeSpace.M),
        verticalArrangement = Arrangement.spacedBy(ForgeSpace.S)
    ) {
        if (!title.isNullOrBlank()) {
            Text(title, fontSize = ForgeType.Body, fontWeight = FontWeight.SemiBold, color = ForgeColors.TextPrimary)
        }
        content()
    }
}

/**
 * Navigation row: icon tile, title on one line, subtitle up to two lines, optional trailing value, chevron.
 */
@Composable
fun ForgeNavRow(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    trailing: @Composable () -> Unit = {},
    onClick: () -> Unit
) {
    val source = remember { MutableInteractionSource() }
    val scale = pressScale(source)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .forgePressable(source, onClick = onClick)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .padding(start = 14.dp, end = ForgeSpace.S, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .background(ForgeColors.AccentText.copy(alpha = 0.14f), ForgeRadius.ShapeS)
                .border(1.dp, ForgeColors.AccentText.copy(alpha = 0.28f), ForgeRadius.ShapeS),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = ForgeColors.AccentText, modifier = Modifier.size(20.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                title,
                fontSize = ForgeType.Body,
                fontWeight = FontWeight.Medium,
                color = ForgeColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    subtitle,
                    fontSize = ForgeType.Meta,
                    lineHeight = 18.sp,
                    color = ForgeColors.TextSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        trailing()
        Icon(
            FmIcons.ChevronRight,
            contentDescription = null,
            tint = ForgeColors.TextTertiary,
            modifier = Modifier.size(18.dp)
        )
    }
}

/** Switch row: the whole row toggles; subtitle up to three lines. */
@Composable
fun ForgeSwitchRow(
    title: String,
    checked: Boolean,
    subtitle: String? = null,
    enabled: Boolean = true,
    quickControlId: String? = null,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(ForgeRadius.ShapeS)
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(vertical = ForgeSpace.XS),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = ForgeSpace.S)) {
            Text(title, fontSize = ForgeType.Body, color = ForgeColors.TextPrimary)
            if (!subtitle.isNullOrBlank()) {
                Text(
                    subtitle,
                    fontSize = ForgeType.Meta,
                    lineHeight = 18.sp,
                    color = ForgeColors.TextSecondary,
                    maxLines = 5,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        com.forgemind.app.quickcontrols.QuickControlPinButton(quickControlId, title)
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = ForgeColors.OnAccentFill,
                checkedTrackColor = ForgeColors.AccentFill,
                uncheckedThumbColor = ForgeColors.TextTertiary,
                uncheckedTrackColor = ForgeColors.SurfaceElevated,
                uncheckedBorderColor = ForgeColors.BorderHighlight
            )
        )
    }
}

/**
 * Text setting that applies on its own: a check button appears only while the text differs from the
 * saved value; Done on the keyboard applies too. No page-wide "Save" needed.
 */
@Composable
fun ForgeTextSetting(
    label: String,
    saved: String,
    onCommit: (String) -> Unit,
    saveDescription: String,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    minLines: Int = 1,
    numeric: Boolean = false,
    secret: Boolean = false,
    quickControlId: String? = null,
    importInstructionFile: Boolean = false
) {
    var draft by androidx.compose.runtime.remember(saved) { androidx.compose.runtime.mutableStateOf(saved) }
    var revealed by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    val dirty = draft != saved
    val single = minLines <= 1
    if (importInstructionFile) InstructionFileImportButton(label) { draft = it }
    androidx.compose.material3.OutlinedTextField(
        value = draft,
        onValueChange = { draft = if (numeric) it.filter(Char::isDigit) else it },
        label = { Text(label) },
        placeholder = placeholder?.let { { Text(it, color = ForgeColors.TextTertiary) } },
        singleLine = single,
        minLines = minLines,
        maxLines = if (single) 1 else 8,
        visualTransformation = if (secret && !revealed) {
            androidx.compose.ui.text.input.PasswordVisualTransformation()
        } else {
            androidx.compose.ui.text.input.VisualTransformation.None
        },
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
            keyboardType = when {
                numeric -> androidx.compose.ui.text.input.KeyboardType.Number
                secret -> androidx.compose.ui.text.input.KeyboardType.Password
                else -> androidx.compose.ui.text.input.KeyboardType.Text
            },
            autoCorrectEnabled = !secret,
            imeAction = if (single) androidx.compose.ui.text.input.ImeAction.Done else androidx.compose.ui.text.input.ImeAction.Default
        ),
        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { if (dirty) onCommit(draft) }),
        trailingIcon = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                com.forgemind.app.quickcontrols.QuickControlPinButton(quickControlId, label)
                if (secret) {
                    androidx.compose.material3.IconButton(onClick = { revealed = !revealed }) {
                        Icon(
                            imageVector = if (revealed) Icons.Rounded.VisibilityOff
                            else Icons.Rounded.Visibility,
                            contentDescription = androidx.compose.ui.res.stringResource(
                                if (revealed) com.forgemind.app.R.string.action_hide_secret
                                else com.forgemind.app.R.string.action_show_secret
                            ),
                            tint = ForgeColors.TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                AnimatedVisibility(visible = dirty, enter = fadeIn(ForgeMotion.enter()), exit = fadeOut(ForgeMotion.exit())) {
                    ForgeIconButton(
                        icon = FmIcons.Check,
                        contentDescription = saveDescription,
                        onClick = { onCommit(draft) },
                        active = true,
                        size = 40.dp,
                        iconSize = 20.dp
                    )
                }
            }
        },
        shape = ForgeRadius.ShapeS,
        colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
            focusedBorderColor = ForgeColors.AccentText,
            unfocusedBorderColor = ForgeColors.BorderSubtle,
            focusedLabelColor = ForgeColors.AccentText,
            unfocusedLabelColor = ForgeColors.TextSecondary,
            cursorColor = ForgeColors.AccentText
        ),
        textStyle = TextStyle(fontFamily = InterFont, fontSize = ForgeType.Body, color = ForgeColors.TextPrimary),
        modifier = modifier.fillMaxWidth()
    )
}

/** Segmented choice: one rounded track, the selected segment filled with the accent tint. */
@Composable
fun <T> ForgeSegmented(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(ForgeRadius.ShapeFull)
            .background(ForgeColors.SurfaceElevated)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        options.forEach { (value, label) ->
            val isSelected = value == selected
            val bg by androidx.compose.animation.animateColorAsState(
                if (isSelected) ForgeColors.AccentFill else Color.Transparent,
                animationSpec = ForgeMotion.standard(),
                label = "segment"
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 40.dp)
                    .clip(ForgeRadius.ShapeFull)
                    .background(bg)
                    .clickable { onSelect(value) }
                    .padding(horizontal = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    label,
                    fontSize = ForgeType.Meta,
                    lineHeight = 16.sp,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (isSelected) ForgeColors.OnAccentFill else ForgeColors.TextSecondary,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(vertical = 6.dp)
                )
            }
        }
    }
}

/** Choice among many options: pill chips that wrap onto new lines, nothing is cut. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun <T> ForgeChoiceChips(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier
) {
    androidx.compose.foundation.layout.FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ForgeSpace.XS),
        verticalArrangement = Arrangement.spacedBy(ForgeSpace.XS)
    ) {
        options.forEach { (value, label) ->
            ForgeActionPill(
                text = label,
                onClick = { onSelect(value) },
                active = value == selected,
                minHeight = 40.dp
            )
        }
    }
}

/** Small status badge: tinted background, text in the same hue. */
@Composable
fun ForgeBadge(text: String, color: Color) {
    Text(
        text = text,
        fontSize = ForgeType.Caption,
        fontWeight = FontWeight.SemiBold,
        color = color,
        maxLines = 1,
        modifier = Modifier
            .clip(ForgeRadius.ShapeFull)
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 10.dp, vertical = 3.dp)
    )
}

/** Search field for lists and settings. */
@Composable
fun ForgeSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    clearDescription: String,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(ForgeSpace.Touch)
            .clip(ForgeRadius.ShapeFull)
            .background(ForgeColors.SurfaceCard)
            .border(1.dp, ForgeColors.BorderSubtle, ForgeRadius.ShapeFull)
            .padding(start = 14.dp, end = ForgeSpace.XXS),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(FmIcons.Search, contentDescription = null, tint = ForgeColors.TextTertiary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Box(modifier = Modifier.weight(1f)) {
            if (query.isEmpty()) {
                Text(placeholder, fontSize = ForgeType.Body, color = ForgeColors.TextTertiary, maxLines = 1)
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = TextStyle(fontFamily = InterFont, fontSize = ForgeType.Body, color = ForgeColors.TextPrimary),
                cursorBrush = SolidColor(ForgeColors.AccentText),
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (query.isNotEmpty()) {
            ForgeIconButton(
                icon = FmIcons.Close,
                contentDescription = clearDescription,
                onClick = { onQueryChange("") },
                size = 40.dp,
                iconSize = 18.dp
            )
        }
    }
}

/**
 * Save bar that slides in only while a page has unsaved changes, so forms never need a lonely
 * button at the very bottom of a long scroll.
 */
@Composable
fun ForgeSaveBar(
    visible: Boolean,
    saveLabel: String,
    resetLabel: String,
    onSave: () -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = visible,
        enter = slideInVertically(ForgeMotion.enter()) { it } + fadeIn(ForgeMotion.enter()),
        exit = slideOutVertically(ForgeMotion.exit()) { it } + fadeOut(ForgeMotion.exit()),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(ForgeColors.SurfaceDark)
                .padding(horizontal = ForgeSpace.M, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(ForgeSpace.XS, Alignment.End),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ForgeActionPill(text = resetLabel, onClick = onReset, minHeight = 44.dp)
            ForgeFilledButton(text = saveLabel, onClick = onSave)
        }
    }
}
