package com.forgemind.app.data.archive

import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.db.ChatSessionEntity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The String API and disk-backed ZIP export share the exact same Markdown rendering. */
object ArchiveMarkdownWriter {
    fun fileName(rawTitle:String,fallback:String="chat"):String = rawTitle
        .replace(Regex("[\\\\/:*?\"<>|\\r\\n\\t]+")," ").trim().replace(Regex("\\s+"),"_").take(48).ifBlank{fallback}

    fun write(session:ChatSessionEntity,messages:Sequence<ChatMessageEntity>,out:Appendable) {
        val fmt=SimpleDateFormat("yyyy-MM-dd HH:mm:ss",Locale.getDefault())
        out.appendLine("# ${session.title}").appendLine()
        out.appendLine("- **Провайдер:** ${session.providerId}")
        out.appendLine("- **Модель:** ${session.modelId}")
        out.appendLine("- **Среда:** ${session.workspaceEnv} (`${session.workspacePath}`)")
        out.appendLine("- **Создан:** ${fmt.format(Date(session.createdAt))}")
        if(session.compactedSummary.isNotBlank())out.appendLine().appendLine("## Сжатая память диалога").appendLine(session.compactedSummary)
        out.appendLine().appendLine("---").appendLine()
        for(msg in messages) {
            val role=when(msg.role) {
                "USER"->"👤 Пользователь"
                "ASSISTANT"->"🤖 ${msg.modelId?:session.modelId}"
                "TOOL"->"🛠 Инструмент (${msg.toolName?:""})"
                else->"⚙️ ${msg.role}"
            }
            out.appendLine("### $role · ${fmt.format(Date(msg.createdAt))}")
            if(msg.thinking.isNotBlank())out.appendLine("<details><summary>Ход мыслей</summary>").appendLine()
                .appendLine(msg.thinking).appendLine("</details>").appendLine()
            out.appendLine(msg.content).appendLine()
        }
    }
}
