package com.forgemind.app.ui.components

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import android.widget.Toast
import com.forgemind.app.R
import kotlinx.coroutines.*
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

object InstructionFileText {
    const val MAX_BYTES = 4 * 1024 * 1024
    fun read(input: InputStream): String {
        val out = java.io.ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        while (true) {
            val count = input.read(chunk)
            if (count < 0) break
            require(out.size() + count <= MAX_BYTES) { "instruction_file_too_large" }
            out.write(chunk, 0, count)
        }
        return decode(out.toByteArray())
    }
    fun decode(bytes: ByteArray): String {
        require(bytes.size <= MAX_BYTES) { "instruction_file_too_large" }
        fun prefix(vararg values: Int) = bytes.size >= values.size && values.indices.all { (bytes[it].toInt() and 255) == values[it] }
        val (charset, offset) = when {
            prefix(0xEF, 0xBB, 0xBF) -> Charsets.UTF_8 to 3
            prefix(0xFF, 0xFE) -> Charsets.UTF_16LE to 2
            prefix(0xFE, 0xFF) -> Charsets.UTF_16BE to 2
            else -> Charsets.UTF_8 to 0
        }
        val text = charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset)).toString()
        require(text.none { it == '\u0000' || it.isISOControl() && it !in "\r\n\t" }) { "instruction_file_not_text" }
        require(text.isNotBlank()) { "instruction_file_empty" }
        return text
    }
}

/** Imports into the visible draft. No save, provider request, or preset mutation is performed. */
@Composable
fun InstructionFileImportButton(targetKey: String, enabled: Boolean = true, onImported: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val latestTarget by rememberUpdatedState(targetKey)
    val latestImport by rememberUpdatedState(onImported)
    var requestedTarget by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val owner = requestedTarget
        if (uri != null && owner == latestTarget) scope.launch {
            busy = true
            try {
                val text = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use(InstructionFileText::read) ?: error("instruction_file_unavailable")
                }
                if (latestTarget == owner) latestImport(text)
            } catch (ce: CancellationException) { throw ce }
            catch (_: Exception) { Toast.makeText(context, R.string.instruction_import_failed, Toast.LENGTH_LONG).show() }
            finally { busy = false }
        }
    }
    TextButton(enabled = enabled && !busy, onClick = { requestedTarget = targetKey; launcher.launch(arrayOf("*/*")) }) {
        Text(stringResource(R.string.instruction_import_file))
    }
}
