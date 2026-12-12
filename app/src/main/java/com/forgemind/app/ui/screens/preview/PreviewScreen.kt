package com.forgemind.app.ui.screens.preview

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.PersistableBundle
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.forgemind.app.R
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.components.ForgeIconButton
import com.forgemind.app.ui.theme.FmIcons
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.ForgeRadius
import com.forgemind.app.ui.theme.ForgeType
import com.forgemind.app.web.AgentBrowserController
import com.forgemind.app.web.AgentBrowserTabInfo
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun PreviewScreen(vm: MainViewModel) {
    val watchAgent by vm.agentBrowserMode.collectAsState()
    val agentTurbo by vm.agentBrowserTurbo.collectAsState()
    val agentTabs by vm.agentBrowserTabs.collectAsState()
    val activeAgentTabId by vm.activeAgentBrowserTabId.collectAsState()
    val agentUrl by vm.aiBrowserUrl.collectAsState()
    val agentTitle by vm.agentBrowserTitle.collectAsState()
    val agentLoading by vm.agentBrowserLoading.collectAsState()
    val agentProgress by vm.agentBrowserProgress.collectAsState()
    val agentCanGoBack by vm.agentBrowserCanGoBack.collectAsState()
    val agentCanGoForward by vm.agentBrowserCanGoForward.collectAsState()
    val lastBanner by vm.agentBrowserBanner.collectAsState()
    val actionLog by vm.agentBrowserLogs.collectAsState()
    val agentConsole by vm.agentBrowserConsole.collectAsState()

    val userTabs by vm.browserController.userTabs.collectAsState()
    val activeUserTabId by vm.browserController.activeUserTabId.collectAsState()
    val userUrl by vm.userBrowserUrl.collectAsState()
    val userTitle by vm.userBrowserTitle.collectAsState()
    val userLoading by vm.userBrowserLoading.collectAsState()
    val userProgress by vm.userBrowserProgress.collectAsState()
    val userCanGoBack by vm.userBrowserCanGoBack.collectAsState()
    val userCanGoForward by vm.userBrowserCanGoForward.collectAsState()
    val userConsole by vm.userBrowserConsole.collectAsState()
    val tabThumbnails by vm.browserTabThumbnails.collectAsState()

    val previewPort by vm.previewPort.collectAsState()

    val currentTabs = if (watchAgent) agentTabs else userTabs
    val activeTabId = if (watchAgent) activeAgentTabId else activeUserTabId
    val maxTabsLimit = if (watchAgent) {
        AgentBrowserController.MAX_AGENT_TABS
    } else {
        AgentBrowserController.MAX_USER_TABS
    }
    val modeAccent = if (watchAgent) ForgeColors.AccentEmerald else ForgeColors.AccentBlue

    val activeUrl = if (watchAgent) agentUrl else userUrl
    val isLoading = if (watchAgent) agentLoading else userLoading
    val loadProgress = if (watchAgent) agentProgress else userProgress
    val canGoBack = if (watchAgent) agentCanGoBack else userCanGoBack
    val canGoForward = if (watchAgent) agentCanGoForward else userCanGoForward
    val consoleLogs = if (watchAgent) agentConsole else userConsole

    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    var urlInput by remember { mutableStateOf("") }
    var isUrlFocused by remember { mutableStateOf(false) }
    var showTurboInfoDialog by remember { mutableStateOf(false) }
    var showTabsGrid by remember { mutableStateOf(false) }
    var showCookiesDialog by remember { mutableStateOf(false) }
    // "none", "agent", or "console"
    var activeDrawer by remember { mutableStateOf("none") }
    var lastDrawer by remember { mutableStateOf("agent") }
    if (activeDrawer != "none") {
        lastDrawer = activeDrawer
    }

    val isTopWindow = com.forgemind.app.ui.components.LocalEdgeWindowIsTop.current
    BackHandler(enabled = isTopWindow && showTabsGrid) {
        showTabsGrid = false
    }
    BackHandler(enabled = isTopWindow && !showTabsGrid && activeDrawer != "none") {
        activeDrawer = "none"
    }
    BackHandler(enabled = isTopWindow && !showTabsGrid && activeDrawer == "none" && canGoBack) {
        scope.launch { vm.browserController.goBack(forAgent = watchAgent) }
    }

    val pulseTransition = rememberInfiniteTransition(label = "agentBrowserPulse")
    val liveDotAlpha by pulseTransition.animateFloat(
        initialValue = 0.4f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(900),
            repeatMode = RepeatMode.Reverse
        ),
        label = "liveDotAlpha"
    )

    var lastObservedActiveUrl by remember { mutableStateOf(activeUrl) }
    LaunchedEffect(watchAgent, activeTabId) {
        lastObservedActiveUrl = activeUrl
        urlInput = activeUrl
    }

    LaunchedEffect(activeUrl) {
        lastObservedActiveUrl = activeUrl
        if (!isUrlFocused && activeUrl != urlInput) {
            urlInput = activeUrl
        }
    }

    fun navigateTo(raw: String) {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return
        urlInput = trimmed
        showTabsGrid = false
        vm.openBrowserUrl(trimmed, forAgent = watchAgent)
        focusManager.clearFocus()
    }

    fun openNewTabForCurrentMode() {
        vm.browserController.captureTabThumbnail(forAgent = watchAgent, tabId = activeTabId)
        if (watchAgent) {
            if (!vm.createNewAgentBrowserTab()) return
        } else {
            try { vm.browserController.createOrSelectUserTab() }
            catch (_: com.forgemind.app.license.EditionLimitException) { return }
        }
        urlInput = ""
        showTabsGrid = false
    }

    fun toggleTabsGrid() {
        if (!showTabsGrid) {
            vm.browserController.captureTabThumbnail(forAgent = watchAgent, tabId = activeTabId)
            showTabsGrid = true
        } else {
            showTabsGrid = false
        }
    }

    val agentHasLiveActivity = agentUrl.isNotBlank() ||
        agentLoading ||
        agentTabs.any { it.url.isNotBlank() || it.isLoading }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ForgeColors.BgDeep)
    ) {
        Surface(color = ForgeColors.SurfaceDark) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                // 1. Address, History, Home & Compact Tab-Count Switcher Button
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    ForgeIconButton(
                        icon = FmIcons.Back,
                        contentDescription = stringResource(R.string.action_back),
                        enabled = canGoBack,
                        size = 33.dp,
                        iconSize = 17.dp,
                        onClick = { scope.launch { vm.browserController.goBack(forAgent = watchAgent) } }
                    )
                    ForgeIconButton(
                        icon = FmIcons.Forward,
                        contentDescription = stringResource(R.string.action_forward),
                        enabled = canGoForward,
                        size = 33.dp,
                        iconSize = 17.dp,
                        onClick = { scope.launch { vm.browserController.goForward(forAgent = watchAgent) } }
                    )
                    ForgeIconButton(
                        icon = FmIcons.Refresh,
                        contentDescription = stringResource(R.string.action_refresh),
                        enabled = activeUrl.isNotBlank(),
                        size = 33.dp,
                        iconSize = 17.dp,
                        onClick = {
                            scope.launch { vm.browserController.reload(forAgent = watchAgent, waitFinishMs = 5_000L) }
                        }
                    )

                    Surface(
                        color = ForgeColors.SurfaceCard,
                        shape = ForgeRadius.ShapeS,
                        border = BorderStroke(
                            1.dp,
                            if (isUrlFocused) modeAccent else ForgeColors.BorderHighlight.copy(alpha = 0.75f)
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(36.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(start = 10.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                                if (urlInput.isEmpty()) {
                                    Text(
                                        text = stringResource(R.string.browser_address_hint),
                                        fontSize = ForgeType.Caption,
                                        color = ForgeColors.TextSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                BasicTextField(
                                    value = urlInput,
                                    onValueChange = { urlInput = it },
                                    singleLine = true,
                                    textStyle = TextStyle(
                                        fontSize = ForgeType.Meta,
                                        color = ForgeColors.TextPrimary
                                    ),
                                    cursorBrush = SolidColor(modeAccent),
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                                    keyboardActions = KeyboardActions(onGo = { navigateTo(urlInput) }),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .onFocusChanged { isUrlFocused = it.isFocused }
                                )
                            }
                            if (urlInput.isNotBlank()) {
                                Box(
                                    modifier = Modifier
                                        .size(26.dp)
                                        .clip(ForgeRadius.ShapeXS)
                                        .background(modeAccent.copy(alpha = 0.2f))
                                        .clickable { navigateTo(urlInput) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        FmIcons.Forward,
                                        contentDescription = stringResource(R.string.browser_go_desc),
                                        tint = modeAccent,
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                            }
                        }
                    }

                    ForgeIconButton(
                        icon = FmIcons.Home,
                        contentDescription = stringResource(R.string.browser_home),
                        tint = ForgeColors.TextPrimary,
                        size = 33.dp,
                        iconSize = 17.dp,
                        onClick = {
                            showTabsGrid = false
                            urlInput = ""
                            vm.openBrowserUrl("", forAgent = watchAgent)
                        }
                    )

                    // Compact Chrome-style square tab-count button (opens preview tile grid on tap; never auto-opens)
                    val tabsSwitcherDesc = stringResource(R.string.browser_tabs_switcher_desc)
                    Surface(
                        color = if (showTabsGrid) modeAccent.copy(alpha = 0.24f) else ForgeColors.SurfaceCard,
                        shape = ForgeRadius.ShapeS,
                        border = BorderStroke(
                            width = if (showTabsGrid || currentTabs.size > 1) 1.5.dp else 1.dp,
                            color = if (showTabsGrid || currentTabs.size > 1) modeAccent else ForgeColors.BorderHighlight
                        ),
                        modifier = Modifier
                            .size(33.dp)
                            .clip(ForgeRadius.ShapeS)
                            .semantics { contentDescription = tabsSwitcherDesc }
                            .clickable { toggleTabsGrid() }
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = currentTabs.size.coerceAtLeast(1).toString(),
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = if (currentTabs.size >= 10) 11.sp else 12.sp,
                                color = if (showTabsGrid || currentTabs.size > 1) modeAccent else ForgeColors.TextPrimary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }

                // 2. Crisp Single-Row Segmented Mode Switcher + Compact Utility Toolbar
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        color = ForgeColors.SurfaceCard,
                        shape = ForgeRadius.ShapeS,
                        border = BorderStroke(1.dp, ForgeColors.BorderHighlight.copy(alpha = 0.72f))
                    ) {
                        Row(
                            modifier = Modifier.padding(2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            val mySelected = !watchAgent
                            Box(
                                modifier = Modifier
                                    .clip(ForgeRadius.ShapeS)
                                    .background(
                                        if (mySelected) ForgeColors.AccentBlue.copy(alpha = 0.22f)
                                        else Color.Transparent
                                    )
                                    .clickable {
                                        vm.browserController.captureTabThumbnail(forAgent = watchAgent, tabId = activeTabId)
                                        vm.setAgentBrowserMode(false)
                                    }
                                    .padding(horizontal = 9.dp, vertical = 5.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = stringResource(R.string.browser_mode_my),
                                    fontFamily = FontFamily.SansSerif,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = ForgeType.Caption,
                                    color = if (mySelected) ForgeColors.AccentBlue else ForgeColors.TextSecondary,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }

                            val agentSelected = watchAgent
                            Box(
                                modifier = Modifier
                                    .clip(ForgeRadius.ShapeS)
                                    .background(
                                        if (agentSelected) ForgeColors.AccentEmerald.copy(alpha = 0.22f)
                                        else Color.Transparent
                                    )
                                    .clickable {
                                        vm.browserController.captureTabThumbnail(forAgent = watchAgent, tabId = activeTabId)
                                        vm.setAgentBrowserMode(true)
                                    }
                                    .padding(horizontal = 9.dp, vertical = 5.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Text(
                                        text = stringResource(R.string.browser_mode_agent_live),
                                        fontFamily = FontFamily.SansSerif,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = ForgeType.Caption,
                                        color = if (agentSelected) ForgeColors.AccentEmerald else ForgeColors.TextSecondary,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                    if (agentHasLiveActivity) {
                                        Box(
                                            modifier = Modifier
                                                .size(6.dp)
                                                .graphicsLayer { alpha = if (agentLoading) liveDotAlpha else 1f }
                                                .background(ForgeColors.AccentEmerald, CircleShape)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.weight(1f))

                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        // Compact Cookies import/export pill
                        Surface(
                            color = if (showCookiesDialog) modeAccent.copy(alpha = 0.20f) else ForgeColors.SurfaceCard,
                            shape = ForgeRadius.ShapeS,
                            border = BorderStroke(
                                1.dp,
                                if (showCookiesDialog) modeAccent.copy(alpha = 0.55f) else ForgeColors.BorderSubtle
                            ),
                            modifier = Modifier
                                .height(28.dp)
                                .clip(ForgeRadius.ShapeS)
                                .clickable { showCookiesDialog = true }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    FmIcons.Key,
                                    contentDescription = stringResource(R.string.browser_cookies_btn),
                                    tint = if (showCookiesDialog) modeAccent else ForgeColors.TextSecondary,
                                    modifier = Modifier.size(13.dp)
                                )
                                Text(
                                    text = stringResource(R.string.browser_cookies_btn),
                                    fontFamily = FontFamily.SansSerif,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = ForgeType.Caption,
                                    color = if (showCookiesDialog) modeAccent else ForgeColors.TextPrimary,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }

                        // Compact ⚡ Turbo toggle + info pill
                        Surface(
                            color = if (agentTurbo) ForgeColors.AccentAmber.copy(alpha = 0.20f) else ForgeColors.SurfaceCard,
                            shape = ForgeRadius.ShapeS,
                            border = BorderStroke(
                                1.dp,
                                if (agentTurbo) ForgeColors.AccentAmber.copy(alpha = 0.55f) else ForgeColors.BorderSubtle
                            ),
                            modifier = Modifier.height(28.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .height(28.dp)
                                        .clickable { vm.setAgentBrowserTurbo(!agentTurbo) }
                                        .padding(horizontal = 7.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        FmIcons.Turbo,
                                        contentDescription = stringResource(R.string.browser_turbo_toggle_desc),
                                        tint = if (agentTurbo) ForgeColors.AccentAmber else ForgeColors.TextSecondary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .width(1.dp)
                                        .height(14.dp)
                                        .background(ForgeColors.BorderSubtle)
                                )
                                Box(
                                    modifier = Modifier
                                        .size(width = 24.dp, height = 28.dp)
                                        .clickable { showTurboInfoDialog = true },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        FmIcons.Info,
                                        contentDescription = stringResource(R.string.turbo_info_title),
                                        tint = if (agentTurbo) ForgeColors.AccentAmber else ForgeColors.TextSecondary,
                                        modifier = Modifier.size(13.dp)
                                    )
                                }
                            }
                        }

                        // Compact Console / AI Action Log sheet toggle with badge
                        val drawerOpen = activeDrawer != "none"
                        val badgeCount = if (watchAgent) actionLog.size else consoleLogs.size
                        Surface(
                            color = if (drawerOpen) modeAccent.copy(alpha = 0.20f) else ForgeColors.SurfaceCard,
                            shape = ForgeRadius.ShapeS,
                            border = BorderStroke(
                                1.dp,
                                if (drawerOpen) modeAccent.copy(alpha = 0.55f) else ForgeColors.BorderSubtle
                            ),
                            modifier = Modifier
                                .height(28.dp)
                                .clip(ForgeRadius.ShapeS)
                                .clickable {
                                    activeDrawer = if (drawerOpen) {
                                        "none"
                                    } else {
                                        if (watchAgent) "agent" else "console"
                                    }
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    FmIcons.Terminal,
                                    contentDescription = stringResource(R.string.browser_js_console),
                                    tint = if (drawerOpen) modeAccent else ForgeColors.TextPrimary,
                                    modifier = Modifier.size(13.dp)
                                )
                                if (badgeCount > 0) {
                                    Text(
                                        text = badgeCount.toString(),
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = ForgeType.Caption,
                                        color = if (drawerOpen) modeAccent else ForgeColors.TextSecondary,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }

                        // Compact Local Preview Server pill (with Stop control when running)
                        val serverRunning = previewPort > 0
                        Surface(
                            color = if (serverRunning) ForgeColors.AccentCyan.copy(alpha = 0.20f) else ForgeColors.SurfaceCard,
                            shape = ForgeRadius.ShapeS,
                            border = BorderStroke(
                                1.dp,
                                if (serverRunning) ForgeColors.AccentCyan.copy(alpha = 0.55f) else ForgeColors.BorderSubtle
                            ),
                            modifier = Modifier.height(28.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Row(
                                    modifier = Modifier
                                        .height(28.dp)
                                        .clickable {
                                            showTabsGrid = false
                                            vm.startStaticPreviewServer(openInBrowser = true)
                                        }
                                        .padding(horizontal = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        FmIcons.FolderOpen,
                                        contentDescription = stringResource(R.string.browser_local_server),
                                        tint = if (serverRunning) ForgeColors.AccentCyan else ForgeColors.TextSecondary,
                                        modifier = Modifier.size(13.dp)
                                    )
                                    Text(
                                        text = if (serverRunning) ":$previewPort" else stringResource(R.string.browser_local_server),
                                        fontFamily = if (serverRunning) FontFamily.Monospace else FontFamily.SansSerif,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = ForgeType.Caption,
                                        color = if (serverRunning) ForgeColors.AccentCyan else ForgeColors.TextPrimary,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                                if (serverRunning) {
                                    Box(
                                        modifier = Modifier
                                            .width(1.dp)
                                            .height(14.dp)
                                            .background(ForgeColors.AccentCyan.copy(alpha = 0.4f))
                                    )
                                    Box(
                                        modifier = Modifier
                                            .size(width = 24.dp, height = 28.dp)
                                            .clickable { vm.stopStaticPreviewServer() },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            FmIcons.Close,
                                            contentDescription = stringResource(R.string.browser_stop_local_server),
                                            tint = ForgeColors.AccentCyan,
                                            modifier = Modifier.size(13.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = watchAgent && !showTabsGrid,
            enter = expandVertically(tween(200)) + fadeIn(tween(180)),
            exit = shrinkVertically(tween(150)) + fadeOut(tween(120))
        ) {
            Surface(
                color = ForgeColors.AccentEmerald.copy(alpha = 0.14f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .graphicsLayer { alpha = liveDotAlpha }
                            .background(ForgeColors.AccentEmerald, CircleShape)
                    )
                    Text(
                        text = lastBanner ?: stringResource(R.string.browser_agent_banner),
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // Loading must not resize the WebView or shift the browser chrome.
        Box(Modifier.fillMaxWidth().height(2.dp)) {
            if (isLoading) {
                LinearProgressIndicator(
                    progress = { (loadProgress / 100f).coerceIn(0.05f, 1f) },
                    modifier = Modifier.fillMaxSize(),
                    color = modeAccent
                )
            }
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (activeUrl.isBlank()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    val heroTint = modeAccent
                    Surface(
                        color = heroTint.copy(alpha = 0.12f),
                        shape = ForgeRadius.ShapeL,
                        border = BorderStroke(1.dp, heroTint.copy(alpha = 0.28f)),
                        modifier = Modifier.size(68.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                if (watchAgent) FmIcons.AiSpark else FmIcons.Browser,
                                contentDescription = null,
                                tint = heroTint,
                                modifier = Modifier.size(34.dp)
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(
                        if (watchAgent) stringResource(R.string.browser_agent_title) else stringResource(R.string.browser_user_title),
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        color = ForgeColors.TextPrimary
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (watchAgent) {
                            stringResource(R.string.browser_agent_desc)
                        } else {
                            stringResource(R.string.browser_user_desc)
                        },
                        fontSize = ForgeType.Meta,
                        color = ForgeColors.TextSecondary,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(18.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { navigateTo("https://duckduckgo.com") },
                            colors = ButtonDefaults.buttonColors(containerColor = ForgeColors.AccentBlue)
                        ) {
                            Icon(FmIcons.Browser, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.browser_open_search), fontSize = ForgeType.Meta, maxLines = 1, softWrap = false)
                        }
                        OutlinedButton(
                            border = BorderStroke(1.dp, ForgeColors.BorderHighlight),
                            onClick = { vm.startStaticPreviewServer(openInBrowser = true) }
                        ) {
                            Icon(FmIcons.FolderOpen, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.browser_local_ai_files), fontSize = ForgeType.Meta, color = ForgeColors.TextPrimary, maxLines = 1, softWrap = false)
                        }
                    }
                    if (!watchAgent) {
                        Spacer(Modifier.height(10.dp))
                        OutlinedButton(
                            border = BorderStroke(1.dp, ForgeColors.AccentEmerald.copy(alpha = 0.65f)),
                            onClick = { vm.setAgentBrowserMode(true) }
                        ) {
                            Icon(
                                FmIcons.AiSpark,
                                null,
                                tint = ForgeColors.AccentEmerald,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.browser_peek_agent), fontSize = ForgeType.Meta, color = ForgeColors.TextPrimary, maxLines = 1, softWrap = false)
                        }
                    }
                }
            } else {
                BrowserPage(
                    controller = vm.browserController,
                    forAgent = watchAgent,
                    tabId = activeTabId,
                    modifier = Modifier.fillMaxSize()
                )
            }

            // Compact Square-Tiles Tab Switcher Overlay (only shown on user tap)
            androidx.compose.animation.AnimatedVisibility(
                visible = showTabsGrid,
                enter = fadeIn(tween(150)),
                exit = fadeOut(tween(120)),
                modifier = Modifier.fillMaxSize()
            ) {
                BrowserTabsGridOverlay(
                    tabs = currentTabs,
                    activeTabId = activeTabId,
                    maxTabsLimit = maxTabsLimit,
                    isAgentMode = watchAgent,
                    modeAccent = modeAccent,
                    liveDotAlpha = liveDotAlpha,
                    thumbnails = tabThumbnails,
                    onSelectTab = { tabId ->
                        if (watchAgent) {
                            vm.switchAgentBrowserTab(tabId)
                        } else {
                            vm.browserController.switchUserTab(tabId)
                        }
                        showTabsGrid = false
                    },
                    onCloseTab = { tabId ->
                        if (watchAgent) {
                            vm.closeAgentBrowserTab(tabId)
                        } else {
                            vm.browserController.closeUserTab(tabId)
                        }
                    },
                    onNewTab = { openNewTabForCurrentMode() },
                    onCloseOthers = {
                        if (watchAgent) {
                            vm.closeOtherAgentBrowserTabs()
                        } else {
                            vm.closeOtherUserBrowserTabs()
                        }
                    },
                    onDismiss = { showTabsGrid = false }
                )
            }
        }

        AnimatedVisibility(
            visible = activeDrawer != "none",
            enter = expandVertically(tween(200)) + fadeIn(tween(150)),
            exit = shrinkVertically(tween(160)) + fadeOut(tween(120))
        ) {
            val isAgentLog = lastDrawer == "agent"
            val entries = if (isAgentLog) actionLog else consoleLogs
            Column {
                HorizontalDivider(color = ForgeColors.BorderSubtle)
                Surface(color = ForgeColors.BgDeep, modifier = Modifier.height(185.dp).fillMaxWidth()) {
                    Column(modifier = Modifier.fillMaxSize().padding(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Surface(
                                    color = if (isAgentLog) ForgeColors.AccentEmerald.copy(alpha = 0.18f) else ForgeColors.SurfaceCard,
                                    shape = ForgeRadius.ShapeXS,
                                    border = BorderStroke(
                                        1.dp,
                                        if (isAgentLog) ForgeColors.AccentEmerald.copy(alpha = 0.5f) else ForgeColors.BorderSubtle
                                    ),
                                    modifier = Modifier
                                        .clip(ForgeRadius.ShapeXS)
                                        .clickable { activeDrawer = "agent" }
                                ) {
                                    Text(
                                        text = stringResource(R.string.browser_agent_log_count, actionLog.size),
                                        fontSize = ForgeType.Caption,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (isAgentLog) ForgeColors.AccentEmerald else ForgeColors.TextSecondary,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                                Surface(
                                    color = if (!isAgentLog) ForgeColors.AccentBlue.copy(alpha = 0.18f) else ForgeColors.SurfaceCard,
                                    shape = ForgeRadius.ShapeXS,
                                    border = BorderStroke(
                                        1.dp,
                                        if (!isAgentLog) ForgeColors.AccentBlue.copy(alpha = 0.5f) else ForgeColors.BorderSubtle
                                    ),
                                    modifier = Modifier
                                        .clip(ForgeRadius.ShapeXS)
                                        .clickable { activeDrawer = "console" }
                                ) {
                                    Text(
                                        text = "${stringResource(R.string.browser_js_console)} (${consoleLogs.size})",
                                        fontSize = ForgeType.Caption,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (!isAgentLog) ForgeColors.AccentBlue else ForgeColors.TextSecondary,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                IconButton(
                                    onClick = {
                                        if (isAgentLog) vm.browserController.clearActionLog()
                                        else if (watchAgent) vm.browserController.clearLogs()
                                        else vm.browserController.clearUserLogs()
                                    },
                                    modifier = Modifier.size(26.dp)
                                ) {
                                    Icon(FmIcons.Delete, stringResource(R.string.action_clear), tint = ForgeColors.TextSecondary, modifier = Modifier.size(16.dp))
                                }
                                IconButton(
                                    onClick = { activeDrawer = "none" },
                                    modifier = Modifier.size(26.dp)
                                ) {
                                    Icon(FmIcons.Close, stringResource(R.string.action_cancel), tint = ForgeColors.TextSecondary, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        if (entries.isEmpty()) {
                            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                Text(
                                    if (isAgentLog) stringResource(R.string.browser_no_agent_actions) else stringResource(R.string.browser_no_console_msgs),
                                    fontSize = ForgeType.Caption,
                                    color = ForgeColors.TextSecondary
                                )
                            }
                        } else {
                            LazyColumn(modifier = Modifier.weight(1f)) {
                                items(entries) { log ->
                                    Text(
                                        log,
                                        fontSize = ForgeType.Caption,
                                        fontFamily = FontFamily.Monospace,
                                        color = if (log.contains("ERROR", ignoreCase = true) || log.startsWith("ERR:")) {
                                            ForgeColors.DangerRed
                                        } else {
                                            ForgeColors.TextPrimary
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCookiesDialog) {
        BrowserCookiesDialog(
            controller = vm.browserController,
            forAgent = watchAgent,
            tabId = activeTabId,
            activeUrl = activeUrl,
            modeAccent = modeAccent,
            onDismiss = { showCookiesDialog = false }
        )
    }

    if (showTurboInfoDialog) {
        AlertDialog(
            onDismissRequest = { showTurboInfoDialog = false },
            title = {
                Text(
                    stringResource(R.string.turbo_info_title),
                    fontSize = ForgeType.Title,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    val statusTint = if (agentTurbo) ForgeColors.AccentAmber else ForgeColors.TextSecondary
                    Surface(
                        color = statusTint.copy(alpha = 0.14f),
                        shape = ForgeRadius.ShapeS,
                        border = BorderStroke(1.dp, statusTint.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stringResource(
                                if (agentTurbo) R.string.turbo_info_status_on else R.string.turbo_info_status_off
                            ),
                            fontSize = ForgeType.Caption,
                            fontWeight = FontWeight.SemiBold,
                            color = if (agentTurbo) ForgeColors.AccentAmber else ForgeColors.TextPrimary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                        )
                    }
                    if (agentTabs.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = stringResource(R.string.browser_ai_windows_fmt, agentTabs.size),
                                fontSize = ForgeType.Caption,
                                fontWeight = FontWeight.SemiBold,
                                color = ForgeColors.AccentEmerald
                            )
                            agentTabs.forEach { tab ->
                                val label = tab.title.ifBlank { tab.url.ifBlank { stringResource(R.string.browser_empty_tab_label) } }
                                Text(
                                    text = "• [${tab.id}${if (tab.isActive) "*" else ""}] $label",
                                    fontSize = ForgeType.Caption,
                                    color = ForgeColors.TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                    Text(
                        text = stringResource(R.string.turbo_info_body),
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.TextPrimary,
                        lineHeight = 17.sp
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = { vm.toggleAgentBrowserTurbo() },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (agentTurbo) ForgeColors.SurfaceElevated else ForgeColors.AccentAmber
                    )
                ) {
                    Text(
                        stringResource(
                            if (agentTurbo) R.string.turbo_toggle_turn_off else R.string.turbo_toggle_turn_on
                        ),
                        fontSize = ForgeType.Caption,
                        color = if (agentTurbo) ForgeColors.TextPrimary else ForgeColors.contentOn(ForgeColors.AccentAmber)
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showTurboInfoDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@Composable
private fun BrowserTabsGridOverlay(
    tabs: List<AgentBrowserTabInfo>,
    activeTabId: String,
    maxTabsLimit: Int,
    isAgentMode: Boolean,
    modeAccent: Color,
    liveDotAlpha: Float,
    thumbnails: Map<String, Bitmap>,
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onNewTab: () -> Unit,
    onCloseOthers: () -> Unit,
    onDismiss: () -> Unit
) {
    Surface(
        color = ForgeColors.BgDeep.copy(alpha = 0.97f),
        modifier = Modifier.fillMaxSize()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Grid header bar
            Surface(color = ForgeColors.SurfaceDark) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .background(modeAccent, CircleShape)
                    )
                    Text(
                        text = stringResource(
                            if (isAgentMode) R.string.browser_tabs_grid_title_agent else R.string.browser_tabs_grid_title_my,
                            tabs.size,
                            maxTabsLimit
                        ),
                        fontWeight = FontWeight.Bold,
                        fontSize = ForgeType.Meta,
                        color = ForgeColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )

                    if (tabs.size < maxTabsLimit) {
                        Surface(
                            color = modeAccent.copy(alpha = 0.18f),
                            shape = ForgeRadius.ShapeS,
                            border = BorderStroke(1.dp, modeAccent.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .clip(ForgeRadius.ShapeS)
                                .clickable { onNewTab() }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    FmIcons.Add,
                                    contentDescription = null,
                                    tint = modeAccent,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = stringResource(R.string.browser_new_tab_btn),
                                    fontSize = ForgeType.Caption,
                                    fontWeight = FontWeight.SemiBold,
                                    color = modeAccent,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }

                    if (tabs.size > 1) {
                        Surface(
                            color = ForgeColors.SurfaceCard,
                            shape = ForgeRadius.ShapeS,
                            border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
                            modifier = Modifier
                                .clip(ForgeRadius.ShapeS)
                                .clickable { onCloseOthers() }
                        ) {
                            Text(
                                text = stringResource(R.string.browser_tabs_close_others),
                                fontSize = ForgeType.Caption,
                                color = ForgeColors.TextSecondary,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(ForgeRadius.ShapeS)
                            .background(ForgeColors.SurfaceCard)
                            .clickable { onDismiss() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            FmIcons.Close,
                            contentDescription = stringResource(R.string.action_cancel),
                            tint = ForgeColors.TextPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            HorizontalDivider(color = ForgeColors.BorderSubtle)

            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 148.dp),
                contentPadding = PaddingValues(10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                items(
                    items = tabs,
                    key = { "${if (isAgentMode) "agent" else "user"}_${it.id}" }
                ) { tab ->
                    val thumbKey = AgentBrowserController.tabThumbnailKey(isAgentMode, tab.id)
                    val thumbnail = thumbnails[thumbKey]
                    TabSquarePreviewCard(
                        tab = tab,
                        isSelected = tab.id == activeTabId,
                        isAgentMode = isAgentMode,
                        modeAccent = modeAccent,
                        liveDotAlpha = liveDotAlpha,
                        thumbnail = thumbnail,
                        onSelect = { onSelectTab(tab.id) },
                        onClose = { onCloseTab(tab.id) }
                    )
                }
            }
        }
    }
}

@Composable
private fun TabSquarePreviewCard(
    tab: AgentBrowserTabInfo,
    isSelected: Boolean,
    isAgentMode: Boolean,
    modeAccent: Color,
    liveDotAlpha: Float,
    thumbnail: Bitmap?,
    onSelect: () -> Unit,
    onClose: () -> Unit
) {
    val tabDomain = remember(tab.url) { formatTabDomainPreview(tab.url) }
    val cardTitle = tab.title.ifBlank {
        tabDomain.ifBlank { stringResource(R.string.browser_empty_tab_label) }
    }
    val cardShape = RoundedCornerShape(12.dp)

    Surface(
        color = ForgeColors.SurfaceCard,
        shape = cardShape,
        border = BorderStroke(
            width = if (isSelected) 2.dp else 1.dp,
            color = if (isSelected) modeAccent else ForgeColors.BorderSubtle
        ),
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(0.92f)
            .clip(cardShape)
            .clickable { onSelect() }
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Compact card title bar + close button
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        if (isSelected) modeAccent.copy(alpha = 0.16f) else ForgeColors.SurfaceDark
                    )
                    .padding(start = 8.dp, end = 4.dp, top = 5.dp, bottom = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                if (tab.isLoading) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .graphicsLayer { alpha = liveDotAlpha }
                            .background(ForgeColors.AccentAmber, CircleShape)
                    )
                } else {
                    Icon(
                        imageVector = if (isAgentMode) FmIcons.AiSpark else FmIcons.Browser,
                        contentDescription = null,
                        tint = if (isSelected) modeAccent else ForgeColors.TextSecondary,
                        modifier = Modifier.size(13.dp)
                    )
                }

                Text(
                    text = cardTitle,
                    fontSize = ForgeType.Caption,
                    fontWeight = FontWeight.SemiBold,
                    color = ForgeColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .clickable { onClose() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        FmIcons.Close,
                        contentDescription = stringResource(R.string.browser_close_tab_desc),
                        tint = ForgeColors.TextSecondary,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }

            // Visual page preview area
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(ForgeColors.BgDeep)
            ) {
                val safeBmp = thumbnail?.takeIf { !it.isRecycled }
                if (safeBmp != null) {
                    Image(
                        bitmap = safeBmp.asImageBitmap(),
                        contentDescription = cardTitle,
                        contentScale = ContentScale.Crop,
                        alignment = Alignment.TopCenter,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        modeAccent.copy(alpha = 0.10f),
                                        ForgeColors.BgDeep
                                    )
                                )
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.padding(10.dp)
                        ) {
                            Icon(
                                imageVector = if (isAgentMode) FmIcons.AiSpark else FmIcons.Browser,
                                contentDescription = null,
                                tint = modeAccent.copy(alpha = 0.55f),
                                modifier = Modifier.size(28.dp)
                            )
                            Text(
                                text = tabDomain.ifBlank { stringResource(R.string.browser_empty_tab_label) },
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                color = ForgeColors.TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }

                // Bottom domain / tab_id badge scrim
                val badgeText = buildString {
                    if (isAgentMode) append("[${tab.id}] ")
                    append(tabDomain.ifBlank { "—" })
                    if (tab.isLoading) append(" · ${tab.progress}%")
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .background(Color(0xC80D1117))
                        .padding(horizontal = 7.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = badgeText,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        color = if (tab.isLoading) ForgeColors.AccentAmber else Color(0xFFE6EDF3),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (tab.isLoading) {
                    LinearProgressIndicator(
                        progress = { (tab.progress / 100f).coerceIn(0.08f, 1f) },
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(2.dp),
                        color = modeAccent
                    )
                }
            }
        }
    }
}

@Composable
private fun BrowserCookiesDialog(
    controller: AgentBrowserController,
    forAgent: Boolean,
    tabId: String,
    activeUrl: String,
    modeAccent: Color,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var targetUrl by remember(tabId) { mutableStateOf(activeUrl) }
    var selectedFormat by remember { mutableStateOf("json") }
    var cookieText by remember { mutableStateOf("") }
    var userEditedCookies by remember { mutableStateOf(false) }
    var reloadAfterImport by remember { mutableStateOf(true) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var statusIsError by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var confirmClearCookies by remember { mutableStateOf(false) }

    fun runExport(fmt: String) {
        scope.launch {
            busy = true
            statusText = null
            controller.exportCookies(
                forAgent = forAgent,
                tabId = tabId,
                urlOverride = targetUrl.trim().takeIf { it.isNotEmpty() },
                format = fmt
            ).fold(
                onSuccess = { res ->
                    cookieText = res.data
                    userEditedCookies = false
                    statusIsError = false
                    statusText = if (res.count == 0) {
                        context.getString(R.string.browser_cookies_empty_domain_fmt, res.domain)
                    } else {
                        context.getString(R.string.browser_cookies_count_fmt, res.domain, res.count, res.format.uppercase())
                    }
                },
                onFailure = { err ->
                    statusIsError = true
                    statusText = err.message ?: context.getString(R.string.browser_cookies_export_err)
                }
            )
            busy = false
        }
    }

    LaunchedEffect(tabId) {
        if (activeUrl.isNotBlank() && !userEditedCookies) {
            runExport(selectedFormat)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(FmIcons.Key, null, tint = modeAccent, modifier = Modifier.size(18.dp))
                Text(
                    text = "${stringResource(R.string.browser_cookies_title)} · [$tabId]",
                    fontSize = ForgeType.Title,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Target URL field
                Surface(
                    color = ForgeColors.BgDeep,
                    shape = ForgeRadius.ShapeS,
                    border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(modifier = Modifier.padding(horizontal = 9.dp, vertical = 7.dp)) {
                        if (targetUrl.isEmpty()) {
                            Text(
                                text = stringResource(R.string.browser_cookies_url_hint),
                                fontSize = ForgeType.Caption,
                                color = ForgeColors.TextSecondary
                            )
                        }
                        BasicTextField(
                            value = targetUrl,
                            onValueChange = { targetUrl = it },
                            singleLine = true,
                            textStyle = TextStyle(
                                fontSize = ForgeType.Caption,
                                fontFamily = FontFamily.Monospace,
                                color = ForgeColors.TextPrimary
                            ),
                            cursorBrush = SolidColor(modeAccent),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                // Format toggle (JSON / Netscape) + Export + Copy
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf("json" to "JSON", "netscape" to "Netscape").forEach { (fmt, label) ->
                        val active = selectedFormat == fmt
                        Surface(
                            color = if (active) modeAccent.copy(alpha = 0.22f) else ForgeColors.SurfaceCard,
                            shape = ForgeRadius.ShapeXS,
                            border = BorderStroke(1.dp, if (active) modeAccent else ForgeColors.BorderSubtle),
                            modifier = Modifier
                                .clip(ForgeRadius.ShapeXS)
                                .clickable {
                                    selectedFormat = fmt
                                    if (targetUrl.isNotBlank() && !userEditedCookies) runExport(fmt)
                                }
                        ) {
                            Text(
                                text = label,
                                fontSize = ForgeType.Caption,
                                fontWeight = FontWeight.SemiBold,
                                color = if (active) modeAccent else ForgeColors.TextSecondary,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                            )
                        }
                    }

                    Spacer(Modifier.weight(1f))

                    Surface(
                        color = ForgeColors.SurfaceCard,
                        shape = ForgeRadius.ShapeXS,
                        border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
                        modifier = Modifier
                            .clip(ForgeRadius.ShapeXS)
                            .clickable(enabled = !busy) { runExport(selectedFormat) }
                    ) {
                        Text(
                            text = stringResource(R.string.browser_cookies_export),
                            fontSize = ForgeType.Caption,
                            color = ForgeColors.TextPrimary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }

                    Surface(
                        color = ForgeColors.SurfaceCard,
                        shape = ForgeRadius.ShapeXS,
                        border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
                        modifier = Modifier
                            .clip(ForgeRadius.ShapeXS)
                            .clickable(enabled = cookieText.isNotBlank()) {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                val clip = ClipData.newPlainText("Cookies", cookieText).apply {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        description.extras = PersistableBundle().apply {
                                            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                                        }
                                    }
                                }
                                cm?.setPrimaryClip(clip)
                                Toast.makeText(context, R.string.toast_copied_clipboard, Toast.LENGTH_SHORT).show()
                            }
                    ) {
                        Icon(
                            FmIcons.Copy,
                            contentDescription = stringResource(R.string.browser_cookies_copy),
                            tint = ForgeColors.TextPrimary,
                            modifier = Modifier.padding(5.dp).size(14.dp)
                        )
                    }
                }

                // Cookie JSON / Netscape editor box
                Surface(
                    color = ForgeColors.BgDeep,
                    shape = ForgeRadius.ShapeS,
                    border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 140.dp, max = 210.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(9.dp)
                    ) {
                        if (cookieText.isEmpty()) {
                            Text(
                                text = stringResource(R.string.browser_cookies_hint),
                                fontSize = ForgeType.Caption,
                                color = ForgeColors.TextSecondary
                            )
                        }
                        BasicTextField(
                            value = cookieText,
                            onValueChange = {
                                cookieText = it
                                userEditedCookies = true
                            },
                            textStyle = TextStyle(
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = ForgeColors.TextPrimary,
                                lineHeight = 15.sp
                            ),
                            cursorBrush = SolidColor(modeAccent),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { reloadAfterImport = !reloadAfterImport }
                ) {
                    Checkbox(
                        checked = reloadAfterImport,
                        onCheckedChange = { reloadAfterImport = it },
                        colors = CheckboxDefaults.colors(checkedColor = modeAccent),
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.browser_cookies_reload_after),
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.TextSecondary
                    )
                }

                if (!statusText.isNullOrBlank()) {
                    Text(
                        text = statusText.orEmpty(),
                        fontSize = ForgeType.Caption,
                        color = if (statusIsError) ForgeColors.DangerRed else modeAccent,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(
                    enabled = !busy && targetUrl.isNotBlank(),
                    onClick = { confirmClearCookies = true }
                ) {
                    Text(
                        stringResource(R.string.browser_cookies_clear),
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.DangerRed
                    )
                }
                Button(
                    enabled = !busy && cookieText.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(containerColor = modeAccent),
                    onClick = {
                        scope.launch {
                            busy = true
                            controller.importCookies(
                                rawData = cookieText,
                                forAgent = forAgent,
                                tabId = tabId,
                                urlOverride = targetUrl.trim().takeIf { it.isNotEmpty() },
                                format = "auto",
                                reloadTab = reloadAfterImport
                            ).fold(
                                onSuccess = { res ->
                                    statusIsError = false
                                    userEditedCookies = false
                                    statusText = context.getString(
                                        R.string.browser_cookies_import_ok_fmt,
                                        res.importedCount,
                                        res.domains.joinToString(", ")
                                    )
                                },
                                onFailure = { err ->
                                    statusIsError = true
                                    statusText = err.message ?: context.getString(R.string.browser_cookies_import_err)
                                }
                            )
                            busy = false
                        }
                    }
                ) {
                    Text(
                        stringResource(R.string.browser_cookies_import),
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.contentOn(modeAccent),
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel), fontSize = ForgeType.Caption)
            }
        }
    )

    if (confirmClearCookies) {
        AlertDialog(
            onDismissRequest = { confirmClearCookies = false },
            title = { Text(stringResource(R.string.browser_cookies_clear_confirm_title)) },
            text = { Text(stringResource(R.string.browser_cookies_clear_confirm_body_fmt, targetUrl.ifBlank { tabId })) },
            confirmButton = {
                TextButton(onClick = {
                    confirmClearCookies = false
                    scope.launch {
                        busy = true
                        controller.clearCookies(
                            forAgent = forAgent,
                            tabId = tabId,
                            urlOverride = targetUrl.trim().takeIf { it.isNotEmpty() },
                            clearAllDomains = false
                        ).fold(
                            onSuccess = { msg ->
                                cookieText = ""
                                userEditedCookies = false
                                statusIsError = false
                                statusText = msg
                            },
                            onFailure = { err ->
                                statusIsError = true
                                statusText = err.message ?: context.getString(R.string.browser_cookies_clear_err)
                            }
                        )
                        busy = false
                    }
                }) {
                    Text(stringResource(R.string.browser_cookies_clear), color = ForgeColors.DangerRed)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearCookies = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

private fun formatTabDomainPreview(rawUrl: String): String {
    val clean = rawUrl.trim()
    if (clean.isBlank() || clean.equals("about:blank", ignoreCase = true)) return ""
    val stripped = clean
        .removePrefix("https://")
        .removePrefix("http://")
        .removePrefix("www.")
        .trimEnd('/')
    val slashIdx = stripped.indexOf('/')
    return if (slashIdx < 0) {
        stripped
    } else {
        val host = stripped.substring(0, slashIdx)
        val path = stripped.substring(slashIdx).substringBefore('?').substringBefore('#')
        if (path.length <= 1) host else "$host${path.take(28)}"
    }
}
