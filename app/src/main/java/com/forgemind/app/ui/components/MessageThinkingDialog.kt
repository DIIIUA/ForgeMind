package com.forgemind.app.ui.components

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.forgemind.app.R

/** The caller owns this dialog by session/message, so thoughts never come from another answer. */
@Composable
fun MessageThinkingDialog(text: String, onClose: () -> Unit, onCopy: () -> Unit) {
    FullTextDialog(stringResource(R.string.chat_msg_thoughts),text,onClose,onCopy)
}

@Composable
fun FullTextDialog(title:String,text:String,onClose:()->Unit,onCopy:()->Unit) {
    val blocks=remember(text) {LongTextChunks.ranges(text)}
    CompactFeatureDialog(title, onClose,scrollable=false) {
        Row {
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onCopy) { Text(stringResource(R.string.action_copy)) }
        }
        SelectionContainer(Modifier.weight(1f,fill=false).fillMaxWidth()) {
            LazyColumn(Modifier.fillMaxWidth()) {
                items(blocks.size,key={blocks[it].first}) {index ->
                    val block=text.substring(blocks[index])
                    // The item boundary already supplies the final line break, avoiding an extra
                    // blank line. Copy always uses the complete, unchanged original string.
                    val shown=when {
                        index==blocks.lastIndex -> block
                        block.endsWith("\r\n") -> block.dropLast(2)
                        block.endsWith("\n") -> block.dropLast(1)
                        else -> block
                    }
                    Text(shown,style=MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}
