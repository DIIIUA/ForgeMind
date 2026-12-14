package com.forgemind.app.ui.screens.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.data.db.ChatSwitcherEntry
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.components.*
import com.forgemind.app.ui.theme.*

/** Always present, including when no model is generating and the list is empty. */
@Composable
fun ChatSwitcherButton(count: Int, runningCount: Int, onClick: () -> Unit) {
    val tint = if (runningCount > 0) ForgeColors.AccentEmerald else ForgeColors.TextPrimary
    val description = stringResource(R.string.chat_switcher_open_fmt, count)
    Surface(
        color = if (runningCount > 0) ForgeColors.AccentEmerald.copy(alpha = 0.14f) else ForgeColors.SurfaceElevated,
        shape = ForgeRadius.ShapeFull,
        border = BorderStroke(1.dp, if (runningCount > 0) tint.copy(alpha = 0.55f) else ForgeColors.BorderSubtle),
        modifier = Modifier.padding(end = 4.dp).semantics { contentDescription = description }
            .clickable(onClick = onClick)
    ) {
        Row(Modifier.heightIn(min = 44.dp).padding(horizontal = 9.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(FmIcons.Chat, null, Modifier.size(18.dp), tint = tint)
            Text(count.toString(), fontSize = ForgeType.Caption, fontWeight = FontWeight.SemiBold, color = tint)
        }
    }
}

@Composable
fun ChatSwitcherDialog(
    vm: MainViewModel,
    entries: List<ChatSwitcherEntry>,
    runningIds: Set<String>,
    banners: Map<String, String>,
    currentId: String?,
    onClose: () -> Unit
) {
    val saved by vm.chatSwitcherState.collectAsState()
    var choosing by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    CompactFeatureDialog(stringResource(if (choosing) R.string.chat_switcher_choose else R.string.chat_switcher_title),
        onClose = { if (choosing) choosing = false else onClose() }, scrollable = false) {
        Text(stringResource(R.string.chat_switcher_hint), color = ForgeColors.TextSecondary, fontSize = ForgeType.Caption)
        if (choosing) {
            // Do not load the complete labels catalogue until the user opens this chooser.
            val choices by vm.chatSwitcherChoices.collectAsState()
            ForgeSearchField(query, { query = it }, stringResource(R.string.drawer_search_chats), stringResource(R.string.action_clear))
            val filtered = remember(choices, query) { choices.filter { query.isBlank() || it.title.contains(query.trim(), ignoreCase = true) } }
            LazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 340.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(filtered, key = { it.id }) { chat ->
                    val selected = chat.id in saved.manualIds
                    Row(Modifier.fillMaxWidth().clickable { vm.setChatSwitcherManual(chat.id, !selected) }.padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(selected, { vm.setChatSwitcherManual(chat.id, it) })
                        Column(Modifier.weight(1f)) {
                            Text(chat.title.ifBlank { stringResource(R.string.chat_switcher_untitled) }, color = ForgeColors.TextPrimary,
                                fontSize = ForgeType.Body, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (chat.isArchived) Text(stringResource(R.string.chat_switcher_archived), color = ForgeColors.TextSecondary, fontSize = ForgeType.Caption)
                        }
                    }
                }
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { choosing = true }) {
                    Icon(FmIcons.Add, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(stringResource(R.string.chat_switcher_choose))
                }
                Spacer(Modifier.weight(1f))
                if (runningIds.size > 1) TextButton(onClick = { vm.stopAllAgents() }) {
                    Text(stringResource(R.string.parallel_chats_stop_all), color = ForgeColors.DangerRed)
                }
            }
            if (entries.isEmpty()) Text(stringResource(R.string.chat_switcher_empty), color = ForgeColors.TextSecondary, fontSize = ForgeType.Body)
            LazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 340.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(entries, key = { it.id }) { chat ->
                    val running = chat.id in runningIds
                    val manual = chat.id in saved.manualIds
                    Surface(color = ForgeColors.SurfaceElevated, shape = ForgeRadius.ShapeS,
                        border = BorderStroke(1.dp, if (chat.id == currentId) ForgeColors.AccentFill else ForgeColors.BorderSubtle),
                        modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).clickable { vm.selectSession(chat.id); onClose() }.padding(horizontal = 5.dp, vertical = 6.dp)) {
                                Text(chat.title.ifBlank { stringResource(R.string.chat_switcher_untitled) }, fontWeight = FontWeight.SemiBold,
                                    fontSize = ForgeType.Body, color = ForgeColors.TextPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(if (running) banners[chat.id] ?: stringResource(R.string.chat_agent_working)
                                    else stringResource(if (manual) R.string.chat_switcher_pinned else R.string.chat_switcher_automatic),
                                    fontSize = ForgeType.Caption, color = if (running) ForgeColors.AccentEmerald else ForgeColors.TextSecondary,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            ForgeIconButton(FmIcons.Pin, stringResource(if (manual) R.string.chat_switcher_unpin else R.string.chat_switcher_pin),
                                onClick = { vm.setChatSwitcherManual(chat.id, !manual) }, active = manual,
                                tint = if (manual) ForgeColors.AccentText else ForgeColors.TextSecondary, size = 38.dp, iconSize = 17.dp)
                            if (running) ForgeIconButton(FmIcons.Stop, stringResource(R.string.action_stop_full),
                                onClick = { vm.stopAgent(chat.id) }, tint = ForgeColors.DangerRed, size = 38.dp, iconSize = 17.dp)
                            else ForgeIconButton(FmIcons.Close, stringResource(R.string.chat_switcher_remove),
                                onClick = { vm.removeChatSwitcherEntry(chat.id) }, tint = ForgeColors.TextSecondary, size = 38.dp, iconSize = 17.dp)
                        }
                    }
                }
            }
        }
    }
}
