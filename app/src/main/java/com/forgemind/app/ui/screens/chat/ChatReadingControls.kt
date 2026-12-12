package com.forgemind.app.ui.screens.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.ForgeType
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import com.forgemind.app.ui.theme.ForgeRadius
import com.forgemind.app.ui.theme.FmIcons
import androidx.compose.foundation.layout.size

@Stable
class ChatReadingState(val listState: LazyListState) {
    var follow by mutableStateOf(true)
    var programmatic by mutableStateOf(false)
    var initialized by mutableStateOf(false)
    var count by mutableIntStateOf(0)
    var leadingItems by mutableIntStateOf(0)
    var touchActive by mutableStateOf(false)
    var dragActive by mutableStateOf(false)
    var manualScrollPending by mutableStateOf(false)
    var pinnedMessageId by mutableStateOf<String?>(null)
    var pinnedMinHeightPx by mutableIntStateOf(0)
    val interacting: Boolean get() = touchActive || dragActive || listState.isScrollInProgress || programmatic
    val atBottom: Boolean get() = !listState.canScrollForward
    suspend fun jump(index: Int) {
        programmatic = true
        try { listState.scrollToItem(index.coerceIn(0, count)) }
        finally { programmatic = false }
    }
    suspend fun jumpMessage(index:Int) {jump(index+leadingItems)}
    suspend fun bottom() {
        pinnedMessageId = null
        pinnedMinHeightPx = 0
        follow = true
        jump(count)
    }
}

/** Observe the finger before scroll slop is reached; do not consume clicks or list gestures. */
fun Modifier.chatReadingTouchTracking(state: ChatReadingState): Modifier = pointerInput(state) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        state.touchActive = true
        try { waitForUpOrCancellation(pass = PointerEventPass.Initial) }
        finally { state.touchActive = false }
    }
}

@Composable
fun rememberChatReadingState(
    sessionId: String?,
    messages: List<ChatMessageEntity>,
    running: Boolean,
    autoFollow: Boolean,
    pinStart: Boolean,
    leadingItems: Int = 0,
    latestWindow: Boolean = true,
    hasNewer: Boolean = false,
    suppressInitialBottom: Boolean = false
): ChatReadingState {
    val state = remember(sessionId) { ChatReadingState(LazyListState()) }
    state.leadingItems = leadingItems
    state.count = messages.size + leadingItems + if (hasNewer) 1 else 0
    val last = messages.lastOrNull()
    LaunchedEffect(state, last?.id) {
        if (last == null) return@LaunchedEffect
        val action = ChatScrollPolicy.onNewTail(state.initialized, latestWindow, suppressInitialBottom,
            last.role, running, pinStart, autoFollow, state.follow, state.interacting)
        state.initialized = true
        when (action) {
            ChatScrollPolicy.Action.NONE -> Unit
            ChatScrollPolicy.Action.BOTTOM -> state.bottom()
            ChatScrollPolicy.Action.ANSWER_START -> {
                state.follow = false
                state.pinnedMessageId = last.id
                state.pinnedMinHeightPx = (state.listState.layoutInfo.viewportSize.height - 24).coerceAtLeast(1)
                state.jumpMessage(messages.lastIndex)
            }
        }
    }
    LaunchedEffect(state, last?.content?.length, last?.thinking?.length, last?.toolCardsJson?.length) {
        if (latestWindow && autoFollow && state.follow && !state.interacting && state.initialized) {
            state.bottom()
        }
    }
    // Any user drag immediately disengages auto-follow even if it starts mid-programmatic scroll.
    LaunchedEffect(state) {
        state.listState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) {
                state.dragActive = true
                state.manualScrollPending = true
                state.follow = false
            } else if (interaction is DragInteraction.Stop || interaction is DragInteraction.Cancel) {
                state.dragActive = false
            }
        }
    }
    // Re-engage auto-follow only when the user manually settles back at the bottom.
    LaunchedEffect(state) {
        snapshotFlow {
            Triple(state.listState.isScrollInProgress && !state.programmatic,
                state.manualScrollPending && !state.interacting, state.listState.canScrollForward)
        }
            .distinctUntilChanged()
            .collect { (manualScroll, settled, canDown) ->
                if (manualScroll) {
                    state.follow = false
                    state.manualScrollPending = true
                } else if (settled) {
                    state.manualScrollPending = false
                    state.follow = !canDown
                }
            }
    }
    // Keep the latest message visible when the IME keyboard shrinks the list viewport.
    LaunchedEffect(state, latestWindow, autoFollow) {
        var previousHeight = 0
        snapshotFlow { state.listState.layoutInfo.viewportSize.height }
            .distinctUntilChanged()
            .collect { height ->
                if (previousHeight > 0 && height in 1 until previousHeight &&
                    latestWindow && autoFollow && state.follow && !state.interacting && state.initialized
                ) {
                    state.bottom()
                }
                if (height > 0) previousHeight = height
            }
    }
    return state
}

@Composable
fun ChatReadingControls(
    state: ChatReadingState,
    autoFollow: Boolean,
    pinStart: Boolean,
    onSettings: (Boolean, Boolean) -> Unit,
    modifier: Modifier = Modifier,
    onJumpToStart:(()->Unit)?=null,
    onPreviousPage:(()->Unit)?=null,
    onNextPage:(()->Unit)?=null
) {
    val scope = rememberCoroutineScope()
    var settings by remember { mutableStateOf(false) }
    val compactPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
    Surface(
        modifier = modifier,
        shape = ForgeRadius.ShapeL,
        color = ForgeColors.SurfaceElevated.copy(alpha = 0.94f),
        border = BorderStroke(1.dp, ForgeColors.BorderSubtle)
    ) {
        Row(
            modifier = Modifier.height(38.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(
                onClick = {state.follow=false;if(onJumpToStart!=null) onJumpToStart() else scope.launch {state.jump(0)}},
                contentPadding = compactPadding,
                modifier = Modifier.height(36.dp)
            ) { androidx.compose.material3.Icon(FmIcons.JumpTop, contentDescription = stringResource(R.string.action_up), tint = ForgeColors.TextSecondary, modifier = Modifier.size(18.dp)) }
            TextButton(
                onClick = {state.follow=false;if(state.listState.firstVisibleItemIndex<=state.leadingItems && onPreviousPage!=null) onPreviousPage() else scope.launch {state.jump(state.listState.firstVisibleItemIndex-1)}},
                contentPadding = compactPadding,
                modifier = Modifier.height(36.dp)
            ) { androidx.compose.material3.Icon(FmIcons.ArrowUp, contentDescription = stringResource(R.string.team_previous), tint = ForgeColors.TextSecondary, modifier = Modifier.size(18.dp)) }
            TextButton(
                onClick = {state.follow=false;if(!state.listState.canScrollForward && onNextPage!=null) onNextPage() else scope.launch {state.jump(state.listState.firstVisibleItemIndex+1)}},
                contentPadding = compactPadding,
                modifier = Modifier.height(36.dp)
            ) { androidx.compose.material3.Icon(FmIcons.ArrowDown, contentDescription = stringResource(R.string.team_next), tint = ForgeColors.TextSecondary, modifier = Modifier.size(18.dp)) }
            TextButton(
                onClick = { settings = true },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                modifier = Modifier.height(36.dp)
            ) { Text(stringResource(R.string.chat_reading_btn), color = ForgeColors.AccentText, fontSize = ForgeType.Caption, fontWeight = FontWeight.Medium) }
        }
    }
    if (settings) {
        AlertDialog(
            onDismissRequest = { settings = false },
            containerColor = ForgeColors.SurfaceCard,
            titleContentColor = ForgeColors.TextPrimary,
            textContentColor = ForgeColors.TextPrimary,
            title = { Text(stringResource(R.string.chat_reading_dialog_title), fontSize = ForgeType.Title, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = autoFollow, onCheckedChange = { onSettings(it, pinStart) })
                        Text(stringResource(R.string.settings_reading_autofollow), fontSize = ForgeType.Body)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = pinStart, onCheckedChange = { onSettings(autoFollow, it) })
                        Text(stringResource(R.string.settings_reading_pin_start), fontSize = ForgeType.Body)
                    }
                    Text(
                        stringResource(R.string.chat_reading_hint),
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.TextSecondary
                    )
                }
            },
            confirmButton = { TextButton(onClick = { settings = false }) { Text(stringResource(R.string.action_close)) } }
        )
    }
}
