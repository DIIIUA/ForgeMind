package com.forgemind.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.data.model.ChatAttachment
import com.forgemind.app.ui.theme.*
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChatAttachmentStrip(
    attachments: List<ChatAttachment>,
    alignEnd: Boolean = false,
    onOpen: (ChatAttachment) -> Unit,
    onSave: (ChatAttachment) -> Unit,
    onShare: (ChatAttachment) -> Unit
) {
    val groups = remember(attachments) { groupChatAttachments(attachments) }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp, if (alignEnd) Alignment.End else Alignment.Start),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        groups.forEachIndexed { index, group ->
            key(index, group.first().id) {
                if (group.size == 1) {
                    val file = group.single()
                    ChatAttachmentCard(file, { onOpen(file) }, { onSave(file) }, { onOpen(file) }, { onShare(file) })
                } else {
                    ChatAttachmentGallery(group, onOpen, onSave, onShare)
                }
            }
        }
    }
}

@Composable
private fun ChatAttachmentGallery(
    attachments: List<ChatAttachment>,
    onOpen: (ChatAttachment) -> Unit,
    onSave: (ChatAttachment) -> Unit,
    onShare: (ChatAttachment) -> Unit
) {
    val pager = rememberPagerState(pageCount = { attachments.size })
    val scope = rememberCoroutineScope()
    Surface(
        modifier = Modifier.width(280.dp),
        color = ForgeColors.SurfaceElevated,
        shape = ForgeRadius.ShapeS,
        border = BorderStroke(1.dp, ForgeColors.BorderSubtle)
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    enabled = pager.currentPage > 0,
                    onClick = { scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } }
                ) {
                    Icon(FmIcons.ChevronLeft, stringResource(R.string.attachment_gallery_previous), tint = if (pager.currentPage > 0) ForgeColors.TextPrimary else ForgeColors.TextSecondary.copy(alpha = .35f))
                }
                Text(
                    stringResource(R.string.attachment_gallery_position, (pager.currentPage + 1).coerceAtMost(attachments.size), attachments.size),
                    modifier = Modifier.weight(1f),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    fontSize = ForgeType.Caption,
                    color = ForgeColors.TextSecondary
                )
                IconButton(
                    enabled = pager.currentPage < attachments.lastIndex,
                    onClick = { scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } }
                ) {
                    Icon(FmIcons.ChevronRight, stringResource(R.string.attachment_gallery_next), tint = if (pager.currentPage < attachments.lastIndex) ForgeColors.TextPrimary else ForgeColors.TextSecondary.copy(alpha = .35f))
                }
            }
            HorizontalPager(
                state = pager,
                key = { page -> "$page:${attachments[page].id}" },
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top
            ) { page ->
                val file = attachments[page]
                ChatAttachmentCard(
                    attachment = file,
                    onImageClick = { onOpen(file) },
                    onSaveClick = { onSave(file) },
                    onOpenClick = { onOpen(file) },
                    onShareClick = { onShare(file) },
                    modifier = Modifier.fillMaxWidth(),
                    inGallery = true
                )
            }
        }
    }
}
