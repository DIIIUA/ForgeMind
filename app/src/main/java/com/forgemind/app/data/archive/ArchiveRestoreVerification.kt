package com.forgemind.app.data.archive

import java.io.File
import java.security.MessageDigest
import kotlinx.serialization.json.*

object ArchiveAttachmentPaths {
    /** Change only localPath; provider-specific and future metadata must survive restoration. */
    fun remapMetadata(raw: String, clearMissing: Boolean = false, resolve: (String) -> String?): String {
        val original = Json.parseToJsonElement(raw).jsonArray
        var changed = false
        val result = original.map { element ->
            val fields = element.jsonObject
            val path = requireNotNull(fields["localPath"]?.jsonPrimitive?.contentOrNull) { "Вложение без пути к файлу" }
            val restored = resolve(path)
            when {
                restored != null && restored != path -> {
                    changed = true
                    JsonObject(fields + ("localPath" to JsonPrimitive(restored)))
                }
                restored == null && clearMissing && path.isNotEmpty() -> {
                    changed = true
                    JsonObject(fields + ("localPath" to JsonPrimitive("")))
                }
                else -> element
            }
        }
        return if (changed) JsonArray(result).toString() else raw
    }

    /** Different files with the same name must never overwrite each other inside a ZIP. */
    fun relative(file: File): String {
        val canonical = file.canonicalFile
        val key = MessageDigest.getInstance("SHA-256").digest(canonical.path.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val name = canonical.name.replace(Regex("[\\\\/:\\x00]"), "_").ifBlank { "attachment" }
        return "$key/$name".also(ArchiveZipCodec::validatePath)
    }
}

object ArchiveRestoreVerification {
    /** Run before the Room transaction commits; compare whole entities, including reasoning/JSON. */
    fun <T> requireExact(kind: String, id: String, expected: T, actual: T?) {
        check(actual != null && actual == expected) {
            "Проверка восстановления не пройдена ($kind, $id). Изменения отменены."
        }
    }
}
