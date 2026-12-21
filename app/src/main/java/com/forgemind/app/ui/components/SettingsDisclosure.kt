package com.forgemind.app.ui.components

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.ui.theme.*

/** Retains the body composition: collapsing a form must never discard remembered drafts or picker results. */
@Composable
fun SettingsDisclosure(title: String, initiallyExpanded: Boolean = false, modifier: Modifier = Modifier,
    revealKey: Any? = null,
    content: @Composable ColumnScope.() -> Unit) {
    var expanded by rememberSaveable(title) { mutableStateOf(initiallyExpanded) }
    LaunchedEffect(revealKey) { if (revealKey != null) expanded = true }
    val focus = LocalFocusManager.current
    val stateLabel = stringResource(if (expanded) R.string.settings_section_expanded else R.string.settings_section_collapsed)
    val angle by animateFloatAsState(if (expanded) 180f else 0f, label = "settings_disclosure_arrow")
    Surface(shape = ForgeRadius.ShapeM, color = ForgeColors.SurfaceCard,
        border = BorderStroke(1.dp, ForgeColors.BorderSubtle), modifier = modifier.fillMaxWidth()) {
        Column(Modifier.animateContentSize()) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .clickable(role = Role.Button) { if (expanded) focus.clearFocus(force = true); expanded = !expanded }
                .semantics { heading(); stateDescription = stateLabel }
                .padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, modifier = Modifier.weight(1f), color = ForgeColors.TextPrimary,
                    fontSize = ForgeType.Meta, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.width(8.dp))
                Icon(FmIcons.ChevronDown, contentDescription = stateLabel, tint = ForgeColors.TextSecondary,
                    modifier = Modifier.size(18.dp).rotate(angle))
            }
            Column(Modifier.fillMaxWidth().clipToBounds()
                .then(if (expanded) Modifier else Modifier.clearAndSetSemantics {})
                .layout { measurable, constraints ->
                    val child = measurable.measure(constraints.copy(minHeight = 0))
                    layout(child.width, if (expanded) child.height else 0) {
                        if (expanded) child.placeRelative(0, 0)
                    }
                }.padding(horizontal = 8.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
        }
    }
}

@Composable
fun SettingsDisclosureCard(modifier: Modifier = Modifier, title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    if (title.isNullOrBlank()) ForgeCard(modifier = modifier, content = content)
    else SettingsDisclosure(title, modifier = modifier, content = content)
}
