package com.forgemind.app.ui.components

import com.forgemind.app.data.model.AttachmentKind
import com.forgemind.app.data.model.ChatAttachment
import java.util.Locale

/** Presentation only: never removes, rewrites or deduplicates stored attachments. */
internal fun ChatAttachment.isChatImage(): Boolean = kind == AttachmentKind.IMAGE ||
    mimeType.substringBefore(';').trim().startsWith("image/", ignoreCase = true) ||
    name.substringAfterLast('.', "").lowercase(Locale.ROOT) in
    setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "avif")

private fun ChatAttachment.galleryType(): String {
    if (isChatImage()) return "image"
    val mime = mimeType.substringBefore(';').trim().lowercase(Locale.ROOT)
    val type = if (mime.isNotEmpty() && mime != "application/octet-stream") mime
        else name.substringAfterLast('.', "").lowercase(Locale.ROOT).ifBlank { id }
    return "${kind.name}:$type"
}

/** One carousel per type within one message. Type groups follow first appearance;
 * files inside each group retain their original order, including repeated references. */
internal fun groupChatAttachments(attachments: List<ChatAttachment>): List<List<ChatAttachment>> {
    val groups = linkedMapOf<String,MutableList<ChatAttachment>>()
    for (attachment in attachments) {
        if (attachment.hiddenFromChatUi) continue
        val type = attachment.galleryType()
        groups.getOrPut(type) { mutableListOf() } += attachment
    }
    return groups.values.toList()
}

/** Streaming refresh decodes new objects; a selection must follow its stable identity. */
internal fun chatAttachmentBatch(attachments:List<ChatAttachment>,selected:ChatAttachment):List<ChatAttachment> =
    groupChatAttachments(attachments).firstOrNull {group -> group.any {
        (selected.id.isNotBlank() && it.id==selected.id) ||
            (selected.localPath.isNotBlank() && it.localPath==selected.localPath)
    }} ?: listOf(selected)

data class ChatImagePreview(val source: String, val title: String)
