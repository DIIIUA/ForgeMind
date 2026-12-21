package com.forgemind.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.data.model.ToolExecutionCard
import com.forgemind.app.ui.theme.*

internal fun toolActionStateKey(card: ToolExecutionCard, index: Int): String = "$index:${card.callId}"

@Composable
internal fun ToolActionGroupView(
    block: ToolActionBlock,
    open: Boolean,
    onToggle: () -> Unit,
    scrollState: LazyListState,
    expandedTools: MutableMap<String, Boolean>,
    onRestoreSnapshot: (String) -> Unit,
    onToolQuickJump: ((ToolQuickJump) -> Unit)?
) {
    val target = block.target ?: return
    val title = stringResource(when(target.kind) {
        "read" -> R.string.tool_action_read_fmt
        "edit" -> R.string.tool_action_edit_fmt
        else -> R.string.tool_action_object_fmt
    }, target.label)
    val statusColor = when {
        block.needsApproval -> ForgeColors.AccentAmber
        block.errors > 0 -> ForgeColors.DangerRed
        block.running -> ForgeColors.AccentText
        else -> ForgeColors.AccentEmerald
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 3.dp)
            .clip(ForgeRadius.ShapeS).background(ForgeColors.SurfaceDark)
            .border(1.dp, ForgeColors.BorderSubtle, ForgeRadius.ShapeS)
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 46.dp)
                .clickable(role = Role.Button, onClickLabel = stringResource(if(open) R.string.tool_action_collapse else R.string.tool_action_expand), onClick = onToggle)
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            when {
                block.needsApproval -> Icon(FmIcons.Hourglass,null,tint=statusColor,modifier=Modifier.size(16.dp))
                block.running -> CircularProgressIndicator(Modifier.size(15.dp),color=statusColor,strokeWidth=1.6.dp)
                block.errors>0 -> Icon(FmIcons.Error,null,tint=statusColor,modifier=Modifier.size(16.dp))
                else -> Icon(FmIcons.CheckCircle,null,tint=statusColor,modifier=Modifier.size(16.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(title,color=ForgeColors.TextPrimary,fontSize=ForgeType.Caption,fontWeight=FontWeight.SemiBold,
                    maxLines=1,overflow=TextOverflow.Ellipsis)
                val count=stringResource(R.string.tool_action_progress_fmt,block.completed,block.cards.size)
                val errors=if(block.errors>0) " · "+stringResource(R.string.tool_action_errors_fmt,block.errors) else ""
                Text(count+errors,color=if(block.errors>0) ForgeColors.DangerRed else ForgeColors.TextSecondary,
                    fontSize=ForgeType.Caption,maxLines=1,overflow=TextOverflow.Ellipsis)
            }
            Icon(if(open) FmIcons.ChevronUp else FmIcons.ChevronDown,null,tint=ForgeColors.TextSecondary,modifier=Modifier.size(16.dp))
        }
        if(open) {
            val anyExpanded=block.cards.indices.any { expandedTools[toolActionStateKey(block.cards[it],block.startIndex+it)]==true }
            val height=if(anyExpanded) 360.dp else (minOf(block.cards.size,8)*44).dp
            LazyColumn(state=scrollState,modifier=Modifier.fillMaxWidth().heightIn(max=height)) {
                itemsIndexed(block.cards,key={index,card->toolActionStateKey(card,block.startIndex+index)}) { index, card ->
                    val key=toolActionStateKey(card,block.startIndex+index)
                    ToolExecutionCardView(card,onRestoreSnapshot,inGroup=true,onToolQuickJump=onToolQuickJump,
                        expandedOverride=expandedTools[key] ?: false,onExpandedChange={expandedTools[key]=it})
                }
            }
        }
    }
}
