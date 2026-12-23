package com.forgemind.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.ForgeRadius
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** The entire measured original header must fit inside the clipped viewport. */
internal object InlineCollapseGeometry {
    fun offset(originTop: Float, visibleTop: Float, visibleHeight: Float,
        blockHeight: Int, buttonHeight: Int, inset: Int): Int? {
        if (!originTop.isFinite() || !visibleTop.isFinite() || !visibleHeight.isFinite() ||
            buttonHeight <= 0 || visibleHeight < buttonHeight || blockHeight < buttonHeight) return null
        val clipped = visibleTop - originTop
        if (clipped <= 0f) return null
        val minimum = ceil(clipped.toDouble()).toInt().coerceAtLeast(0)
        val maximum = minOf(blockHeight - buttonHeight,
            floor((clipped + visibleHeight - buttonHeight).toDouble()).toInt())
        if (maximum < minimum) return null
        return (clipped.roundToInt() + inset.coerceAtLeast(0)).coerceIn(minimum, maximum)
    }
}

/** Reuses one compact header in place or pinned; hidden original has no duplicate actions.
 * Bring the original row into view BEFORE shrinking, so a LazyColumn cannot recycle the
 * expanded item and cancel its scroll request halfway through collapse. */
@Composable
internal fun InlineCollapseOverlay(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    header: @Composable (onToggle: () -> Unit) -> Unit,
    content: @Composable () -> Unit
) {
    var headerOffset by remember { mutableStateOf<Int?>(null) }
    val density = LocalDensity.current
    var headerHeight by remember(density) { mutableIntStateOf(with(density) { 40.dp.roundToPx() }) }
    var blockWidth by remember { mutableIntStateOf(0) }
    var collapsing by remember { mutableStateOf(false) }
    val inset = with(density) { 4.dp.roundToPx() }
    val bringIntoView = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    val toggle: () -> Unit = {
        if (!expanded) onExpandedChange(true)
        else if (!collapsing) {
            collapsing = true
            scope.launch {
                try {
                    bringIntoView.bringIntoView(Rect(0f, 0f, blockWidth.toFloat(), headerHeight.toFloat()))
                    onExpandedChange(false)
                } finally { collapsing = false }
            }
        }
    }
    val pinned = expanded && headerOffset != null
    Box(Modifier.fillMaxWidth().bringIntoViewRequester(bringIntoView).onGloballyPositioned { coordinates ->
        blockWidth = coordinates.size.width
        val bounds = coordinates.boundsInWindow()
        headerOffset = if (expanded) InlineCollapseGeometry.offset(coordinates.positionInWindow().y,
            bounds.top, bounds.height, coordinates.size.height, headerHeight, inset) else null
    }) {
        Column {
            Box(Modifier.fillMaxWidth().onSizeChanged { headerHeight = it.height }
                .then(if (pinned) Modifier.alpha(0f).clearAndSetSemantics { } else Modifier)) {
                header(toggle)
            }
            if (expanded) content()
        }
        if (pinned) Surface(
            modifier = Modifier.fillMaxWidth().offset { IntOffset(0, headerOffset ?: 0) }.zIndex(1f),
            color = ForgeColors.SurfaceElevated,
            shape = ForgeRadius.ShapeS,
            border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
            shadowElevation = 2.dp
        ) { header(toggle) }
    }
}
