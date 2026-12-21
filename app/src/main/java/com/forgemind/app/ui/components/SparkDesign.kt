package com.forgemind.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.ui.theme.*

/** Distinct mode accent with the same contrast policy as the rest of the app. */
@Composable
internal fun sparkAccentColor(): Color = ForgeColors.readableOn(Color(0xFFA78BFA),
    listOf(ForgeColors.SurfaceDark,ForgeColors.SurfaceCard,ForgeColors.BgDeep),minimum=7.0)

@Composable
internal fun SparkCreateButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val accent=sparkAccentColor()
    val fill=accent.copy(alpha=.08f).compositeOver(ForgeColors.SurfaceCard)
    val foreground=ForgeColors.readableOn(accent,listOf(fill))
    val outline=ForgeColors.readableOn(accent.copy(alpha=.45f).compositeOver(fill),listOf(fill),minimum=3.0)
    Surface(onClick=onClick,color=fill,shape=ForgeRadius.ShapeM,border=BorderStroke(1.dp,outline),
        modifier=modifier.fillMaxWidth()) {
        Row(Modifier.heightIn(min=64.dp).padding(horizontal=12.dp,vertical=10.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(34.dp).background(accent.copy(alpha=.12f),ForgeRadius.ShapeS),contentAlignment=Alignment.Center) {
                Icon(FmIcons.AiSpark,null,tint=foreground,modifier=Modifier.size(20.dp))
            }
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)) {
                Text(stringResource(R.string.spark_new),color=foreground,fontSize=ForgeType.Meta,fontWeight=FontWeight.SemiBold)
                Text(stringResource(R.string.spark_create_hint),color=ForgeColors.readableOn(ForgeColors.TextSecondary,listOf(fill)),
                    fontSize=ForgeType.Caption)
            }
            Icon(FmIcons.Add,null,tint=foreground,modifier=Modifier.size(20.dp))
        }
    }
}
