package com.forgemind.app.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.forgemind.app.R
import com.forgemind.app.ui.theme.FmIcons
import com.forgemind.app.ui.theme.ForgeColors

/** Modal dialogs keep the app's base density when a floating module scales its own content. */
val LocalDialogDensity = staticCompositionLocalOf<Density?> { null }

/** True when this screen is in Classic mode or is the topmost active Edge floating window. */
val LocalEdgeWindowIsTop = compositionLocalOf { true }

/** Restores unscaled app density inside Dialog / AlertDialog / ModalBottomSheet opened from Edge windows. */
@Composable
fun RestoreDialogDensity(content: @Composable () -> Unit) {
    val density = LocalDialogDensity.current ?: LocalDensity.current
    CompositionLocalProvider(LocalDensity provides density, content = content)
}

/** Fixed close/header with a bounded, independently scrolling body in classic and overlay chat. */
@Composable
fun CompactFeatureDialog(title:String,onClose:()->Unit,scrollable:Boolean=true,
    content:@Composable ColumnScope.()->Unit) {
    val maxHeight=minOf(560.dp,LocalConfiguration.current.screenHeightDp.dp*0.76f)
    RestoreDialogDensity {
    Dialog(onDismissRequest=onClose,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.imePadding().widthIn(max=520.dp).fillMaxWidth(0.94f).heightIn(max=maxHeight),
            shape=RoundedCornerShape(20.dp),color=ForgeColors.SurfaceCard,contentColor=ForgeColors.TextPrimary,
            border=androidx.compose.foundation.BorderStroke(1.dp, ForgeColors.BorderHighlight.copy(alpha = 0.5f)),
            tonalElevation=4.dp) {
            Column {
                Row(Modifier.fillMaxWidth().padding(start=16.dp,end=4.dp,top=4.dp,bottom=2.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    Text(title,Modifier.weight(1f),style=MaterialTheme.typography.titleMedium,
                        fontWeight=FontWeight.SemiBold,maxLines=2,overflow=TextOverflow.Ellipsis)
                    IconButton(onClick=onClose) {
                        Icon(FmIcons.Close,stringResource(R.string.action_close),Modifier.size(20.dp),tint=ForgeColors.TextSecondary)
                    }
                }
                HorizontalDivider(color=ForgeColors.Divider)
                val body=Modifier.weight(1f,fill=false)
                Column((if(scrollable) body.verticalScroll(rememberScrollState()) else body).padding(14.dp),
                    verticalArrangement=Arrangement.spacedBy(8.dp),content=content)
            }
        }
    }
    }
}
