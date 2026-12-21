package com.forgemind.app.web

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.net.http.SslError
import android.os.Environment
import com.forgemind.app.data.credentials.CredentialPrivacy
import com.forgemind.app.data.credentials.CredentialPolicy
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume

data class AgentBrowserTabInfo(
    val id: String,
    val url: String,
    val title: String,
    val isLoading: Boolean,
    val progress: Int,
    val canGoBack: Boolean,
    val canGoForward: Boolean,
    val isActive: Boolean
)

data class BrowserBatchStep(
    val action: String,
    val url: String? = null,
    val index: Int? = null,
    val selector: String? = null,
    val text: String? = null,
    val value: String? = null,
    val script: String? = null,
    val fields: Map<String, String>? = null,
    val submit: Boolean = false,
    val timeoutMs: Long? = null,
    val filename: String? = null,
    val attachToChat: Boolean = true,
    val tabId: String? = null,
    val newTab: Boolean = false
)

data class BrowserBatchOutcome(
    val summaryText: String,
    val capturedFiles: List<Pair<File, Boolean>>,
    val hadError: Boolean,
    val executedSteps: Int = 0,
    val succeededSteps: Int = 0,
    val failedSteps: Int = 0,
    val stoppedAtStep: Int? = null
)

data class CookieExportResult(
    val tabId: String?,
    val url: String,
    val domain: String,
    val format: String,
    val count: Int,
    val data: String,
    val sharedJarNote: String
)

data class CookieImportResult(
    val tabId: String?,
    val url: String,
    val importedCount: Int,
    val domains: List<String>,
    val reloaded: Boolean
)

data class HumanActionNotice(
    val tabId: String,
    val url: String,
    val title: String,
    val reason: String
)

data class BrowserNetworkEntry(
    val timestampMs: Long,
    val tabId: String,
    val method: String,
    val url: String,
    val isMainFrame: Boolean,
    val blockedByTurbo: Boolean = false,
    val statusCode: Int? = null,
    val error: String? = null
)

class AgentBrowserController(
    private val appContext: Context,
    private val editionAccess: com.forgemind.app.license.EditionAccessPolicy = com.forgemind.app.license.EditionAccessPolicy()
) {

    private class AgentTabSession(
        val id: String,
        initialUrl: String = "",
        initialTitle: String = ""
    ) {
        val opMutex = Mutex()
        val url = MutableStateFlow(initialUrl)
        val title = MutableStateFlow(initialTitle)
        val isLoading = MutableStateFlow(false)
        val progress = MutableStateFlow(0)
        val canGoBack = MutableStateFlow(false)
        val canGoForward = MutableStateFlow(false)
        val consoleLogs = MutableStateFlow<List<String>>(emptyList())

        @Volatile
        var webView: WebView? = null

        @Volatile
        var loadWaiter: CompletableDeferred<String>? = null

        val navGeneration = AtomicLong(0L)

        @Volatile
        var navStartedForGen: Long = -1L

        @Volatile
        var pendingLoadUrl: String? = null

        @Volatile
        var loadedWithBlockedImages: Boolean = false

        @Volatile
        var lastLoadError: String? = null

        val networkLock = Any()
        val networkLogs = ArrayDeque<BrowserNetworkEntry>()

        fun recordNetwork(entry: BrowserNetworkEntry) {
            synchronized(networkLock) {
                networkLogs.addLast(entry)
                while (networkLogs.size > MAX_NETWORK_LOG_PER_TAB) {
                    networkLogs.removeFirst()
                }
            }
        }
    }

    private val prefs: SharedPreferences? = runCatching {
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }.getOrNull()

    // User toggle in UI: false = isolated User browser, true = Live Agent view.
    private val _agentModeEnabled = MutableStateFlow(
        runCatching { prefs?.getBoolean(KEY_AGENT_MODE, false) ?: false }.getOrDefault(false)
    )
    val agentModeEnabled: StateFlow<Boolean> = _agentModeEnabled.asStateFlow()

    // Shared persistent AI + User Turbo toggle (tracker/font/video blocking + 0s CSS transitions + fast DOM settle)
    private val _turboModeEnabled = MutableStateFlow(
        runCatching { prefs?.getBoolean(KEY_TURBO_MODE, false) ?: false }.getOrDefault(false)
    )
    val turboModeEnabled: StateFlow<Boolean> = _turboModeEnabled.asStateFlow()

    @Volatile
    private var blockImagesPreferenceInTurbo: Boolean = _turboModeEnabled.value

    private val activeScreenshotCaptures = AtomicInteger(0)

    // --- Multi-Tab Isolated User Browser state ---
    private val userTabsLock = Any()
    private val userTabSessions = LinkedHashMap<String, AgentTabSession>()
    private val nextUserTabNumber = AtomicInteger(1)

    private val _activeUserTabId = MutableStateFlow("user_1")
    val activeUserTabId: StateFlow<String> = _activeUserTabId.asStateFlow()

    private val _userTabs = MutableStateFlow<List<AgentBrowserTabInfo>>(emptyList())
    val userTabs: StateFlow<List<AgentBrowserTabInfo>> = _userTabs.asStateFlow()

    // Mirrors of the currently active User tab for seamless UI binding
    private val _userCurrentUrl = MutableStateFlow("")
    val userCurrentUrl: StateFlow<String> = _userCurrentUrl.asStateFlow()

    private val _userPageTitle = MutableStateFlow("")
    val userPageTitle: StateFlow<String> = _userPageTitle.asStateFlow()

    private val _userIsLoading = MutableStateFlow(false)
    val userIsLoading: StateFlow<Boolean> = _userIsLoading.asStateFlow()

    private val _userLoadProgress = MutableStateFlow(0)
    val userLoadProgress: StateFlow<Int> = _userLoadProgress.asStateFlow()

    private val _userCanGoBack = MutableStateFlow(false)
    val userCanGoBack: StateFlow<Boolean> = _userCanGoBack.asStateFlow()

    private val _userCanGoForward = MutableStateFlow(false)
    val userCanGoForward: StateFlow<Boolean> = _userCanGoForward.asStateFlow()

    private val _userConsoleLogs = MutableStateFlow<List<String>>(emptyList())
    val userConsoleLogs: StateFlow<List<String>> = _userConsoleLogs.asStateFlow()

    // --- Multi-Tab Background Agent Browser state ---
    private val tabsLock = Any()
    private val tabSessions = LinkedHashMap<String, AgentTabSession>()
    private val nextTabNumber = AtomicInteger(1)

    private val _activeAgentTabId = MutableStateFlow("tab_1")
    val activeAgentTabId: StateFlow<String> = _activeAgentTabId.asStateFlow()

    private val _agentTabs = MutableStateFlow<List<AgentBrowserTabInfo>>(emptyList())
    val agentTabs: StateFlow<List<AgentBrowserTabInfo>> = _agentTabs.asStateFlow()

    // Mirrors of the currently active AI tab for seamless UI binding
    private val _currentUrl = MutableStateFlow("")
    val currentUrl: StateFlow<String> = _currentUrl.asStateFlow()

    private val _pageTitle = MutableStateFlow("")
    val pageTitle: StateFlow<String> = _pageTitle.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _loadProgress = MutableStateFlow(0)
    val loadProgress: StateFlow<Int> = _loadProgress.asStateFlow()

    private val _agentCanGoBack = MutableStateFlow(false)
    val agentCanGoBack: StateFlow<Boolean> = _agentCanGoBack.asStateFlow()

    private val _agentCanGoForward = MutableStateFlow(false)
    val agentCanGoForward: StateFlow<Boolean> = _agentCanGoForward.asStateFlow()

    private val _lastActionBanner = MutableStateFlow<String?>(null)
    val lastActionBanner: StateFlow<String?> = _lastActionBanner.asStateFlow()

    private val _humanActionNeeded = MutableStateFlow<HumanActionNotice?>(null)
    val humanActionNeeded: StateFlow<HumanActionNotice?> = _humanActionNeeded.asStateFlow()

    fun clearHumanActionNeeded(tabId: String? = null) {
        val cur = _humanActionNeeded.value ?: return
        if (tabId == null || cur.tabId == tabId) {
            _humanActionNeeded.value = null
        }
    }

    private val _actionLog = MutableStateFlow<List<String>>(emptyList())
    val actionLog: StateFlow<List<String>> = _actionLog.asStateFlow()

    private val _consoleLogs = MutableStateFlow<List<String>>(emptyList())
    val consoleLogs: StateFlow<List<String>> = _consoleLogs.asStateFlow()

    // Compact preview thumbnails keyed by "agent:<tabId>" / "user:<tabId>" for the tab grid switcher
    private val _tabThumbnails = MutableStateFlow<Map<String, Bitmap>>(emptyMap())
    val tabThumbnails: StateFlow<Map<String, Bitmap>> = _tabThumbnails.asStateFlow()

    // Incremented whenever Android recycles/kills a WebView renderer so BrowserPage re-attaches cleanly
    private val _rendererGeneration = MutableStateFlow(0L)
    val rendererGeneration: StateFlow<Long> = _rendererGeneration.asStateFlow()

    // Metadata cache for imported/managed cookies so JSON/Netscape exports preserve attributes
    private val cookieMetaLock = Any()
    private val cookieMetaMap = LinkedHashMap<String, BrowserCookieEntry>()

    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    init {
        restorePersistedTabs()
        restorePersistedUserTabs()
        restorePersistedCookieMeta()
    }

    private fun shouldCurrentlyBlockImages(): Boolean =
        _turboModeEnabled.value &&
            blockImagesPreferenceInTurbo &&
            !_agentModeEnabled.value &&
            activeScreenshotCaptures.get() <= 0

    fun setAgentMode(enabled: Boolean) {
        _agentModeEnabled.value = enabled
        runCatching { prefs?.edit()?.putBoolean(KEY_AGENT_MODE, enabled)?.apply() }
        applyImageGateToAllAgentWebViews(reloadActiveIfImagesWereBlocked = enabled)
    }

    fun setTurboMode(enabled: Boolean, blockImages: Boolean = enabled) {
        val changed = _turboModeEnabled.value != enabled
        _turboModeEnabled.value = enabled
        blockImagesPreferenceInTurbo = enabled && blockImages
        runCatching { prefs?.edit()?.putBoolean(KEY_TURBO_MODE, enabled)?.apply() }
        if (changed) {
            appendAction(if (enabled) "⚡ Turbo mode ON" else "⚡ Turbo mode OFF")
        }
        applyImageGateToAllAgentWebViews(reloadActiveIfImagesWereBlocked = !enabled)
    }

    private fun applyImageGateToAllAgentWebViews(reloadActiveIfImagesWereBlocked: Boolean = false) {
        val blockImgs = shouldCurrentlyBlockImages()
        val activeId = _activeAgentTabId.value
        val sessionsSnapshot = synchronized(tabsLock) { tabSessions.values.toList() }
        runOnMainBestEffort {
            for (s in sessionsSnapshot) {
                val wv = s.webView ?: continue
                wv.settings.apply {
                    blockNetworkImage = blockImgs
                    loadsImagesAutomatically = !blockImgs
                }
                if (!blockImgs && reloadActiveIfImagesWereBlocked && s.id == activeId && s.loadedWithBlockedImages) {
                    val curUrl = wv.url.orEmpty()
                    if (curUrl.isNotBlank() && curUrl != "about:blank") {
                        s.loadedWithBlockedImages = false
                        wv.reload()
                    }
                }
            }
        }
    }

    private fun restorePersistedTabs() {
        val savedJson = runCatching { prefs?.getString(KEY_AGENT_TABS_JSON, null) }.getOrNull()
        val savedActive = runCatching { prefs?.getString(KEY_ACTIVE_AGENT_TAB, null) }.getOrNull()
        val legacyUrl = runCatching { prefs?.getString(KEY_LAST_AGENT_URL, "").orEmpty() }.getOrDefault("")

        synchronized(tabsLock) {
            tabSessions.clear()
            if (!savedJson.isNullOrBlank()) {
                runCatching {
                    val arr = Json.parseToJsonElement(savedJson) as? JsonArray
                    arr?.forEach { item ->
                        if (tabSessions.size >= MAX_AGENT_TABS) return@forEach
                        val obj = item as? JsonObject ?: return@forEach
                        val rawId = (obj["id"] as? JsonPrimitive)?.contentOrNull
                        val id = sanitizeTabId(rawId) ?: return@forEach
                        val u = (obj["url"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                            .let { if (it == "about:blank") "" else it.trim() }
                        val t = (obj["title"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                        tabSessions[id] = AgentTabSession(id = id, initialUrl = u, initialTitle = t)
                        bumpTabSequenceFromId(id)
                    }
                }
            }
            if (tabSessions.isEmpty()) {
                val cleanLegacy = if (legacyUrl == "about:blank") "" else legacyUrl.trim()
                tabSessions["tab_1"] = AgentTabSession(id = "tab_1", initialUrl = cleanLegacy)
                nextTabNumber.set(2)
            }
            val chosenActive = if (savedActive != null && tabSessions.containsKey(savedActive)) {
                savedActive
            } else {
                tabSessions.keys.first()
            }
            _activeAgentTabId.value = chosenActive
            syncActiveAndTabListLocked(persist = false)
        }
    }

    private fun bumpTabSequenceFromId(id: String) {
        val num = id.removePrefix("tab_").toIntOrNull() ?: return
        while (true) {
            val cur = nextTabNumber.get()
            if (num < cur || nextTabNumber.compareAndSet(cur, num + 1)) break
        }
    }

    private fun allocateFreshTabIdLocked(): String {
        while (true) {
            val candidate = "tab_${nextTabNumber.getAndIncrement()}"
            if (!tabSessions.containsKey(candidate)) return candidate
        }
    }

    private fun syncActiveAndTabListLocked(persist: Boolean = true) {
        if (tabSessions.isEmpty()) {
            val fallbackId = allocateFreshTabIdLocked()
            tabSessions[fallbackId] = AgentTabSession(fallbackId)
            _activeAgentTabId.value = fallbackId
        }
        var activeId = _activeAgentTabId.value
        if (!tabSessions.containsKey(activeId)) {
            activeId = tabSessions.keys.last()
            _activeAgentTabId.value = activeId
        }
        val activeSession = tabSessions.getValue(activeId)
        _currentUrl.value = activeSession.url.value
        _pageTitle.value = activeSession.title.value
        _isLoading.value = activeSession.isLoading.value
        _loadProgress.value = activeSession.progress.value
        _agentCanGoBack.value = activeSession.canGoBack.value
        _agentCanGoForward.value = activeSession.canGoForward.value
        _consoleLogs.value = activeSession.consoleLogs.value

        val snapshot = tabSessions.values.map { s ->
            AgentBrowserTabInfo(
                id = s.id,
                url = s.url.value,
                title = s.title.value,
                isLoading = s.isLoading.value,
                progress = s.progress.value,
                canGoBack = s.canGoBack.value,
                canGoForward = s.canGoForward.value,
                isActive = s.id == activeId
            )
        }
        _agentTabs.value = snapshot

        if (persist) {
            persistTabsBestEffort(snapshot, activeId, activeSession.url.value)
        }
    }

    private fun persistTabsBestEffort(
        tabs: List<AgentBrowserTabInfo>,
        activeId: String,
        activeUrl: String
    ) {
        val p = prefs ?: return
        runCatching {
            val jsonStr = buildJsonArray {
                tabs.forEach { t ->
                    add(
                        buildJsonObject {
                            put("id", JsonPrimitive(t.id))
                            put("url", JsonPrimitive(if (t.url == "about:blank") "" else CredentialPrivacy.persistedUrl(t.url)))
                            put("title", JsonPrimitive(CredentialPrivacy.redactEverywhere(t.title).take(140)))
                        }
                    )
                }
            }.toString()
            val cleanActiveUrl = if (activeUrl == "about:blank") "" else CredentialPrivacy.persistedUrl(activeUrl.trim())
            p.edit()
                .putString(KEY_AGENT_TABS_JSON, jsonStr)
                .putString(KEY_ACTIVE_AGENT_TAB, activeId)
                .putString(KEY_LAST_AGENT_URL, cleanActiveUrl)
                .apply()
        }
    }

    private fun onSessionStateMutated(persist: Boolean = false) {
        synchronized(tabsLock) {
            syncActiveAndTabListLocked(persist = persist)
        }
    }

    private fun restorePersistedUserTabs() {
        val savedJson = runCatching { prefs?.getString(KEY_USER_TABS_JSON, null) }.getOrNull()
        val savedActive = runCatching { prefs?.getString(KEY_ACTIVE_USER_TAB, null) }.getOrNull()

        synchronized(userTabsLock) {
            userTabSessions.clear()
            if (!savedJson.isNullOrBlank()) {
                runCatching {
                    val arr = Json.parseToJsonElement(savedJson) as? JsonArray
                    arr?.forEach { item ->
                        if (userTabSessions.size >= MAX_USER_TABS) return@forEach
                        val obj = item as? JsonObject ?: return@forEach
                        val rawId = (obj["id"] as? JsonPrimitive)?.contentOrNull
                        val id = sanitizeTabId(rawId) ?: return@forEach
                        val u = (obj["url"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                            .let { if (it == "about:blank") "" else it.trim() }
                        val t = (obj["title"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                        userTabSessions[id] = AgentTabSession(id = id, initialUrl = u, initialTitle = t)
                        bumpUserTabSequenceFromId(id)
                    }
                }
            }
            if (userTabSessions.isEmpty()) {
                userTabSessions["user_1"] = AgentTabSession(id = "user_1")
                nextUserTabNumber.set(2)
            }
            val chosenActive = if (savedActive != null && userTabSessions.containsKey(savedActive)) {
                savedActive
            } else {
                userTabSessions.keys.first()
            }
            _activeUserTabId.value = chosenActive
            syncActiveUserTabAndListLocked(persist = false)
        }
    }

    private fun bumpUserTabSequenceFromId(id: String) {
        val num = id.removePrefix("user_").toIntOrNull() ?: return
        while (true) {
            val cur = nextUserTabNumber.get()
            if (num < cur || nextUserTabNumber.compareAndSet(cur, num + 1)) break
        }
    }

    private fun allocateFreshUserTabIdLocked(): String {
        while (true) {
            val candidate = "user_${nextUserTabNumber.getAndIncrement()}"
            if (!userTabSessions.containsKey(candidate)) return candidate
        }
    }

    private fun syncActiveUserTabAndListLocked(persist: Boolean = true) {
        if (userTabSessions.isEmpty()) {
            val fallbackId = allocateFreshUserTabIdLocked()
            userTabSessions[fallbackId] = AgentTabSession(fallbackId)
            _activeUserTabId.value = fallbackId
        }
        var activeId = _activeUserTabId.value
        if (!userTabSessions.containsKey(activeId)) {
            activeId = userTabSessions.keys.last()
            _activeUserTabId.value = activeId
        }
        val activeSession = userTabSessions.getValue(activeId)
        _userCurrentUrl.value = activeSession.url.value
        _userPageTitle.value = activeSession.title.value
        _userIsLoading.value = activeSession.isLoading.value
        _userLoadProgress.value = activeSession.progress.value
        _userCanGoBack.value = activeSession.canGoBack.value
        _userCanGoForward.value = activeSession.canGoForward.value
        _userConsoleLogs.value = activeSession.consoleLogs.value

        val snapshot = userTabSessions.values.map { s ->
            AgentBrowserTabInfo(
                id = s.id,
                url = s.url.value,
                title = s.title.value,
                isLoading = s.isLoading.value,
                progress = s.progress.value,
                canGoBack = s.canGoBack.value,
                canGoForward = s.canGoForward.value,
                isActive = s.id == activeId
            )
        }
        _userTabs.value = snapshot

        if (persist) {
            persistUserTabsBestEffort(snapshot, activeId)
        }
    }

    private fun persistUserTabsBestEffort(
        tabs: List<AgentBrowserTabInfo>,
        activeId: String
    ) {
        val p = prefs ?: return
        runCatching {
            val jsonStr = buildJsonArray {
                tabs.forEach { t ->
                    add(
                        buildJsonObject {
                            put("id", JsonPrimitive(t.id))
                            put("url", JsonPrimitive(if (t.url == "about:blank") "" else CredentialPrivacy.persistedUrl(t.url)))
                            put("title", JsonPrimitive(CredentialPrivacy.redactEverywhere(t.title).take(140)))
                        }
                    )
                }
            }.toString()
            p.edit()
                .putString(KEY_USER_TABS_JSON, jsonStr)
                .putString(KEY_ACTIVE_USER_TAB, activeId)
                .apply()
        }
    }

    private fun onUserSessionStateMutated(persist: Boolean = false) {
        synchronized(userTabsLock) {
            syncActiveUserTabAndListLocked(persist = persist)
        }
    }

    private fun flushCookiesBestEffort() {
        runCatching { CookieManager.getInstance().flush() }
    }

    fun clearUserLogs(tabId: String? = null) {
        synchronized(userTabsLock) {
            val targetId = sanitizeTabId(tabId) ?: _activeUserTabId.value
            userTabSessions[targetId]?.consoleLogs?.value = emptyList()
            syncActiveUserTabAndListLocked(persist = false)
        }
    }

    fun clearLogs(tabId: String? = null) {
        synchronized(tabsLock) {
            val targetId = sanitizeTabId(tabId) ?: _activeAgentTabId.value
            tabSessions[targetId]?.consoleLogs?.value = emptyList()
            syncActiveAndTabListLocked(persist = false)
        }
    }

    fun clearActionLog() {
        _actionLog.value = emptyList()
        _lastActionBanner.value = null
    }

    fun resetToHome() = resetUserToHome()

    fun resetUserToHome(tabId: String? = null) {
        val targetWebView = synchronized(userTabsLock) {
            syncActiveUserTabAndListLocked(persist = false)
            val resolvedId = sanitizeTabId(tabId)?.takeIf { userTabSessions.containsKey(it) } ?: _activeUserTabId.value
            val s = userTabSessions[resolvedId] ?: return
            s.loadWaiter?.cancel()
            s.loadWaiter = null
            s.pendingLoadUrl = null
            s.url.value = ""
            s.title.value = ""
            s.isLoading.value = false
            s.progress.value = 0
            s.canGoBack.value = false
            s.canGoForward.value = false
            removeTabThumbnail(forAgent = false, tabId = resolvedId)
            syncActiveUserTabAndListLocked(persist = true)
            s.webView
        }
        pauseAndBlankOnMain(targetWebView, pauseJs = true, clearHistory = true)
    }

    // ---- User Browser Multi-Tab Management API ----

    fun createOrSelectUserTab(
        requestedTabId: String? = null,
        initialUrl: String = "",
        makeActive: Boolean = true
    ): String {
        var evictedWebView: WebView? = null
        val chosenId = synchronized(userTabsLock) {
            val cleanReq = sanitizeTabId(requestedTabId)
            if (cleanReq != null && userTabSessions.containsKey(cleanReq)) {
                if (makeActive) _activeUserTabId.value = cleanReq
                syncActiveUserTabAndListLocked(persist = true)
                return cleanReq
            }
            editionAccess.requireCapacity(com.forgemind.app.license.WorkspaceCapacity.BROWSER_TABS, userTabSessions.size)
            if (userTabSessions.size >= MAX_USER_TABS) {
                val activeId = _activeUserTabId.value
                val victimKey = userTabSessions.keys.firstOrNull { it != activeId } ?: userTabSessions.keys.first()
                evictedWebView = userTabSessions.remove(victimKey)?.also { it.loadWaiter?.cancel(); it.loadWaiter = null }?.webView
                removeTabThumbnail(forAgent = false, tabId = victimKey)
            }
            val newId = cleanReq ?: allocateFreshUserTabIdLocked()
            bumpUserTabSequenceFromId(newId)
            val cleanInitUrl = if (initialUrl == "about:blank") "" else initialUrl.trim()
            userTabSessions[newId] = AgentTabSession(id = newId, initialUrl = cleanInitUrl)
            if (makeActive) {
                _activeUserTabId.value = newId
            }
            syncActiveUserTabAndListLocked(persist = true)
            newId
        }
        destroyWebViewOnMain(evictedWebView)
        return chosenId
    }

    fun switchUserTab(tabId: String): Boolean {
        val clean = sanitizeTabId(tabId) ?: return false
        return synchronized(userTabsLock) {
            if (!userTabSessions.containsKey(clean)) return@synchronized false
            _activeUserTabId.value = clean
            syncActiveUserTabAndListLocked(persist = true)
            true
        }
    }

    fun closeUserTab(tabId: String) {
        val clean = sanitizeTabId(tabId) ?: return
        var toDestroy: WebView? = null
        var toBlank: WebView? = null
        synchronized(userTabsLock) {
            val existing = userTabSessions[clean] ?: return
            existing.loadWaiter?.cancel()
            existing.loadWaiter = null
            existing.pendingLoadUrl = null
            if (userTabSessions.size == 1) {
                existing.url.value = ""
                existing.title.value = ""
                existing.isLoading.value = false
                existing.progress.value = 0
                existing.canGoBack.value = false
                existing.canGoForward.value = false
                existing.consoleLogs.value = emptyList()
                removeTabThumbnail(forAgent = false, tabId = clean)
                syncActiveUserTabAndListLocked(persist = true)
                toBlank = existing.webView
            } else {
                userTabSessions.remove(clean)
                removeTabThumbnail(forAgent = false, tabId = clean)
                toDestroy = existing.webView
                if (_activeUserTabId.value == clean) {
                    _activeUserTabId.value = userTabSessions.keys.last()
                }
                syncActiveUserTabAndListLocked(persist = true)
            }
        }
        if (toBlank != null) pauseAndBlankOnMain(toBlank, pauseJs = true, clearHistory = true)
        destroyWebViewOnMain(toDestroy)
    }

    fun closeOtherUserTabs(keepTabId: String? = null) {
        val toDestroy = mutableListOf<WebView?>()
        synchronized(userTabsLock) {
            val keep = sanitizeTabId(keepTabId)?.takeIf { userTabSessions.containsKey(it) } ?: _activeUserTabId.value
            val dropKeys = userTabSessions.keys.filter { it != keep }
            for (k in dropKeys) {
                val dropped = userTabSessions.remove(k)
                dropped?.loadWaiter?.cancel()
                dropped?.loadWaiter = null
                toDestroy += dropped?.webView
                removeTabThumbnail(forAgent = false, tabId = k)
            }
            _activeUserTabId.value = keep
            syncActiveUserTabAndListLocked(persist = true)
        }
        toDestroy.forEach { destroyWebViewOnMain(it) }
    }

    fun resetAgentBrowser(tabId: String? = null) {
        val target = synchronized(tabsLock) {
            val resolvedId = sanitizeTabId(tabId) ?: _activeAgentTabId.value
            val s = tabSessions[resolvedId] ?: return
            s.loadWaiter?.cancel()
            s.loadWaiter = null
            s.pendingLoadUrl = null
            s.url.value = ""
            s.title.value = ""
            s.isLoading.value = false
            s.progress.value = 0
            s.canGoBack.value = false
            s.canGoForward.value = false
            s.loadedWithBlockedImages = false
            s.lastLoadError = null
            removeTabThumbnail(forAgent = true, tabId = resolvedId)
            syncActiveAndTabListLocked(persist = true)
            s.id to s.webView
        }
        clearHumanActionNeeded(target.first)
        appendAction("[${target.first}] Reset to start page")
        pauseAndBlankOnMain(target.second, pauseJs = false, clearHistory = true)
    }

    // ---- Multi-Tab Management API ----

    fun createOrSelectTab(
        requestedTabId: String? = null,
        initialUrl: String = "",
        makeActive: Boolean = true,
        recordAction: Boolean = true
    ): String {
        val chosenId = synchronized(tabsLock) {
            val cleanReq = sanitizeTabId(requestedTabId)
            if (cleanReq != null && tabSessions.containsKey(cleanReq)) {
                if (makeActive) _activeAgentTabId.value = cleanReq
                syncActiveAndTabListLocked(persist = true)
                return cleanReq
            }
            editionAccess.requireCapacity(com.forgemind.app.license.WorkspaceCapacity.BROWSER_TABS, tabSessions.size)
            check(tabSessions.size < MAX_AGENT_TABS) {
                runCatching {
                    com.forgemind.app.i18n.LocaleHelper.wrapContext(appContext)
                        .getString(com.forgemind.app.R.string.browser_max_agent_tabs_fmt, MAX_AGENT_TABS)
                }.getOrNull()?.takeIf { it.isNotBlank() }
                    ?: "Maximum $MAX_AGENT_TABS agent tabs reached. Close an unused tab or reuse an existing one."
            }
            val newId = cleanReq ?: allocateFreshTabIdLocked()
            bumpTabSequenceFromId(newId)
            val cleanInitUrl = if (initialUrl == "about:blank") "" else initialUrl.trim()
            tabSessions[newId] = AgentTabSession(id = newId, initialUrl = cleanInitUrl)
            if (makeActive) {
                _activeAgentTabId.value = newId
            }
            syncActiveAndTabListLocked(persist = true)
            newId
        }
        if (recordAction) {
            appendAction("Opened tab [$chosenId]")
        }
        return chosenId
    }

    fun switchAgentTab(tabId: String): Boolean {
        val clean = sanitizeTabId(tabId) ?: return false
        val switched = synchronized(tabsLock) {
            if (!tabSessions.containsKey(clean)) return@synchronized false
            _activeAgentTabId.value = clean
            syncActiveAndTabListLocked(persist = true)
            true
        }
        if (switched) {
            appendAction("Switched active tab -> [$clean]")
        }
        return switched
    }

    fun closeAgentTab(tabId: String): Result<String> = runCatching {
        val clean = sanitizeTabId(tabId) ?: error("Invalid tab_id '$tabId'")
        var toDestroy: WebView? = null
        var toBlank: WebView? = null
        val summary = synchronized(tabsLock) {
            val existing = tabSessions[clean] ?: error("Tab '$clean' not found")
            existing.loadWaiter?.cancel()
            existing.loadWaiter = null
            existing.pendingLoadUrl = null
            if (tabSessions.size == 1) {
                // Keep one clean tab ready
                existing.url.value = ""
                existing.title.value = ""
                existing.isLoading.value = false
                existing.progress.value = 0
                existing.canGoBack.value = false
                existing.canGoForward.value = false
                existing.consoleLogs.value = emptyList()
                existing.loadedWithBlockedImages = false
                existing.lastLoadError = null
                removeTabThumbnail(forAgent = true, tabId = clean)
                syncActiveAndTabListLocked(persist = true)
                toBlank = existing.webView
                return@synchronized "Reset last remaining tab [$clean] to blank."
            }
            tabSessions.remove(clean)
            removeTabThumbnail(forAgent = true, tabId = clean)
            toDestroy = existing.webView
            if (_activeAgentTabId.value == clean) {
                _activeAgentTabId.value = tabSessions.keys.last()
            }
            syncActiveAndTabListLocked(persist = true)
            "Closed tab [$clean] (active is now [${_activeAgentTabId.value}], ${tabSessions.size} open)."
        }
        clearHumanActionNeeded(clean)
        if (toBlank != null) pauseAndBlankOnMain(toBlank, pauseJs = false, clearHistory = true)
        destroyWebViewOnMain(toDestroy)
        appendAction(summary)
        summary
    }

    fun closeOtherAgentTabs(keepTabId: String? = null): String {
        val toDestroy = mutableListOf<WebView?>()
        val droppedIds = mutableListOf<String>()
        val msg = synchronized(tabsLock) {
            val keep = sanitizeTabId(keepTabId)?.takeIf { tabSessions.containsKey(it) } ?: _activeAgentTabId.value
            val dropKeys = tabSessions.keys.filter { it != keep }
            for (k in dropKeys) {
                val dropped = tabSessions.remove(k)
                dropped?.loadWaiter?.cancel()
                dropped?.loadWaiter = null
                toDestroy += dropped?.webView
                droppedIds += k
                removeTabThumbnail(forAgent = true, tabId = k)
            }
            _activeAgentTabId.value = keep
            syncActiveAndTabListLocked(persist = true)
            "Closed ${dropKeys.size} background tab(s); kept [$keep]."
        }
        droppedIds.forEach { clearHumanActionNeeded(it) }
        toDestroy.forEach { destroyWebViewOnMain(it) }
        appendAction(msg)
        return msg
    }

    fun closeAllAgentTabs(): String {
        val toDestroy = mutableListOf<WebView?>()
        synchronized(tabsLock) {
            tabSessions.values.forEach {
                it.loadWaiter?.cancel()
                it.loadWaiter = null
                toDestroy += it.webView
                removeTabThumbnail(forAgent = true, tabId = it.id)
            }
            tabSessions.clear()
            nextTabNumber.set(1)
            val fresh = allocateFreshTabIdLocked()
            tabSessions[fresh] = AgentTabSession(fresh)
            _activeAgentTabId.value = fresh
            syncActiveAndTabListLocked(persist = true)
        }
        clearHumanActionNeeded()
        toDestroy.forEach { destroyWebViewOnMain(it) }
        val msg = "Closed all background tabs and reset to [tab_1]."
        appendAction(msg)
        return msg
    }

    /**
     * Dehydrates idle background WebViews under OS memory pressure while keeping tab metadata
     * and persisted URLs intact so tabs lazily re-hydrate on next selection or agent tool call.
     */
    fun trimBackgroundWebViews(keepActive: Boolean = true) {
        val toDestroy = mutableListOf<WebView>()
        synchronized(tabsLock) {
            val activeId = _activeAgentTabId.value
            for (s in tabSessions.values) {
                if (keepActive && s.id == activeId) continue
                if (s.opMutex.tryLock()) {
                    try {
                        val wv = s.webView
                        if (wv != null && wv.parent == null && !s.isLoading.value) {
                            s.webView = null
                            s.loadWaiter?.cancel()
                            s.loadWaiter = null
                            s.pendingLoadUrl = null
                            toDestroy += wv
                        }
                    } finally {
                        s.opMutex.unlock()
                    }
                }
            }
        }
        synchronized(userTabsLock) {
            val activeId = _activeUserTabId.value
            for (s in userTabSessions.values) {
                if (keepActive && s.id == activeId) continue
                val wv = s.webView
                if (wv != null && wv.parent == null && !s.isLoading.value) {
                    s.webView = null
                    s.loadWaiter?.cancel()
                    s.loadWaiter = null
                    s.pendingLoadUrl = null
                    toDestroy += wv
                }
            }
        }
        toDestroy.forEach { destroyWebViewOnMain(it) }
    }

    fun totalNetworkLogCount(): Int = synchronized(tabsLock) {
        tabSessions.values.sumOf { s -> synchronized(s.networkLock) { s.networkLogs.size } }
    }

    fun clearBrowserDiskCache() {
        val clearBlock = {
            synchronized(tabsLock) {
                tabSessions.values.forEach { session ->
                    runCatching { session.webView?.clearCache(true) }
                    synchronized(session.networkLock) { session.networkLogs.clear() }
                }
            }
            synchronized(userTabsLock) {
                userTabSessions.values.forEach { session ->
                    runCatching { session.webView?.clearCache(true) }
                }
            }
        }
        runCatching {
            val mainLooper = Looper.getMainLooper()
            if (mainLooper == null || Looper.myLooper() == mainLooper) {
                clearBlock()
            } else {
                Handler(mainLooper).post { runCatching { clearBlock() } }
            }
        }.onFailure {
            runCatching { clearBlock() }
        }
    }

    fun getNetworkLog(
        tabId: String? = null,
        filter: String? = null,
        limit: Int = 60,
        onlyErrorsOrBlocked: Boolean = false,
        clear: Boolean = false
    ): String {
        val targetTab = tabId?.trim()?.takeIf { it.isNotEmpty() }
        val entries = synchronized(tabsLock) {
            val sessions = if (targetTab != null) {
                listOfNotNull(tabSessions[targetTab])
            } else {
                val active = tabSessions[_activeAgentTabId.value]
                if (active != null) listOf(active) else tabSessions.values.toList()
            }
            val collected = mutableListOf<BrowserNetworkEntry>()
            for (s in sessions) {
                synchronized(s.networkLock) {
                    collected += s.networkLogs
                    if (clear) s.networkLogs.clear()
                }
            }
            collected
        }
        return CredentialPrivacy.observationEverywhere(formatNetworkEntries(
            entries = entries,
            tabLabel = targetTab ?: _activeAgentTabId.value,
            filter = filter,
            limit = limit,
            onlyErrorsOrBlocked = onlyErrorsOrBlocked,
            cleared = clear
        ))
    }

    fun listTabsSummary(compact: Boolean = false): String {
        val tabs = _agentTabs.value
        val turbo = _turboModeEnabled.value
        val live = _agentModeEnabled.value
        return buildString {
            appendLine(
                "Agent Browser Tabs (${tabs.size}/$MAX_AGENT_TABS, active=[${_activeAgentTabId.value}], " +
                    "⚡ Turbo=${if (turbo) "ON" else "off"}, UserWatchingLive=$live, persisted across restarts):"
            )
            val toRender = if (compact) tabs.filter { it.isActive }.ifEmpty { tabs.take(1) } else tabs
            toRender.forEach { t ->
                val activeMark = if (t.isActive) " *ACTIVE*" else ""
                val stateStr = if (t.isLoading) "loading ${t.progress}%" else "ready"
                val urlStr = t.url.ifBlank { "(blank)" }
                val titleStr = if (t.title.isNotBlank()) " \"${t.title.take(70)}\"" else ""
                appendLine("- [${t.id}$activeMark]$titleStr — $urlStr ($stateStr)")
            }
            if (compact && tabs.size > toRender.size) {
                appendLine("  (${tabs.size - toRender.size} other tab(s) omitted in compact mode; use compact=false or browser_agent_tabs_list for all)")
            }
        }.trimEnd()
    }

    suspend fun openParallelTabs(
        urls: List<String>,
        tabIds: List<String>? = null,
        waitFinishMs: Long = 15_000L,
        turbo: Boolean? = null,
        includeInspect: Boolean = true,
        includeMarkdown: Boolean = false,
        maxCharsPerTab: Int = 3500
    ): Result<String> = BrowserParallelWork.attempt {
        val cleanUrls = urls.map { it.trim() }
        cleanUrls.forEachIndexed { idx, u ->
            unsupportedSchemeReason(u)?.let { reason ->
                throw IllegalArgumentException("urls[${idx + 1}]: $reason")
            }
        }
        val cappedPerTab = maxCharsPerTab.coerceIn(120, 25_000)
        // Reserve the entire packet under one lock. Capacity errors have no tab/network side effects.
        val allocatedTargets = synchronized(tabsLock) {
            val blank = tabSessions.values.singleOrNull()?.takeIf { it.url.value.isBlank() }?.id
            val plan = BrowserParallelWork.openPlan(tabSessions.keys, blank, cleanUrls, tabIds)
            editionAccess.requireCapacity(com.forgemind.app.license.WorkspaceCapacity.BROWSER_TABS, tabSessions.size, plan.additionalTabs)
            val reserved = (tabSessions.keys + plan.targets.filterNotNull()).toMutableSet()
            val ids = plan.targets.map { requested -> requested ?: run {
                var generated = allocateFreshTabIdLocked()
                while (generated in reserved) generated = allocateFreshTabIdLocked()
                reserved.add(generated)
                generated
            } }
            ids.forEach { id ->
                if (id !in tabSessions) { bumpTabSequenceFromId(id); tabSessions[id] = AgentTabSession(id) }
            }
            _activeAgentTabId.value = ids.first()
            syncActiveAndTabListLocked(persist = true)
            ids.zip(cleanUrls)
        }
        if (turbo != null) setTurboMode(turbo)

        val t0 = System.currentTimeMillis()
        appendAction("Parallel open: ${allocatedTargets.size} tabs (turbo=${_turboModeEnabled.value})")

        val perTabOutputs = BrowserParallelWork.map(allocatedTargets) { (tid, rawUrl) ->
            tid to BrowserParallelWork.propagateCancellation(navigate(
                rawUrl = rawUrl, enableAgentMode = false, waitFinishMs = waitFinishMs,
                turbo = null, includeInspect = includeInspect, includeMarkdown = includeMarkdown,
                maxChars = cappedPerTab, tabId = tid, newTab = false, switchActiveOnNavigate = false
            ))
        }

        val totalMs = System.currentTimeMillis() - t0
        buildString {
            appendLine(
                "Opened ${perTabOutputs.size} tabs in parallel in ${totalMs}ms " +
                    "(⚡ Turbo=${if (_turboModeEnabled.value) "ON" else "off"}, active=[${_activeAgentTabId.value}]):"
            )
            appendLine(BrowserParallelWork.overview(perTabOutputs.map { (id,res) -> id to res.fold({ "OK ${it.take(350)}" }, { "ERROR: ${it.message}" }) }))
            for ((tid, res) in perTabOutputs) {
                appendLine()
                appendLine("=== TAB [$tid] ===")
                res.fold(
                    onSuccess = { appendLine(it) },
                    onFailure = { appendLine("ERROR: ${it.message}") }
                )
            }
        }.trim()
    }

    private fun selectedSessionsLocked(ids: List<String>?): List<AgentTabSession> {
        if (ids == null) return tabSessions.values.toList()
        require(ids.isNotEmpty() && ids.size <= MAX_AGENT_TABS) { "Pass 1..$MAX_AGENT_TABS tab_ids." }
        return ids.map { raw ->
            val id = BrowserParallelWork.requireId(raw)
            tabSessions[id] ?: error("Unknown tab_id '$id'. List tabs first; nothing was created.")
        }.distinctBy { it.id }
    }

    suspend fun searchAllTabs(
        queries: List<String>, tabIds: List<String>? = null, caseSensitive: Boolean = false,
        maxMatches: Int = 5, startOffset: Int = 0, maxCharsPerTab: Int = 3500
    ): Result<String> = BrowserParallelWork.attempt {
        val script = BrowserPageSearch.script(queries, caseSensitive, maxMatches, startOffset, maxCharsPerTab)
        val sessions = synchronized(tabsLock) { selectedSessionsLocked(tabIds) }
        appendAction("Search ${queries.size} queries across ${sessions.size} Agent Browser tabs")
        val results = BrowserParallelWork.map(sessions) { session ->
            session.id to BrowserParallelWork.attempt {
                withSerializedAgentOp(session.opMutex) {
                    ensureSessionHydrated(session)
                    val found = BrowserParallelWork.propagateCancellation(evalJsOnSession(session, script)).getOrThrow()
                    BrowserPageSearch.Snapshot(session.url.value,session.title.value,found).also { it.overview() }
                }
            }
        }
        buildString {
            appendLine("Search finished across ${results.size} tabs; per-tab errors do not discard other results.")
            appendLine("Use a single query with next_start_offset to continue a truncated match list.")
            appendLine(BrowserParallelWork.overview(results.map { (id,out) -> id to out.fold({ it.overview() }, { "ERROR: ${it.message}" }) }))
            results.forEach { (id, result) ->
                appendLine("\n=== TAB [$id] ===")
                appendLine(result.fold({ it.full() }, { "ERROR: ${it.message}" }))
            }
        }.trim()
    }

    suspend fun inspectAllTabs(
        format: String = "default",
        maxCharsPerTab: Int = 3500,
        tabIds: List<String>? = null
    ): Result<String> = BrowserParallelWork.attempt {
        val openSessions = synchronized(tabsLock) {
            selectedSessionsLocked(tabIds).filter { it.url.value.isNotBlank() }
        }
        if (openSessions.isEmpty()) {
            return@attempt "No non-blank Agent Browser tabs are currently open.\n${listTabsSummary()}"
        }
        val isMd = format.trim().equals("markdown", ignoreCase = true) ||
            format.trim().equals("md", ignoreCase = true)
        val cappedPerTab = maxCharsPerTab.coerceIn(120, 30_000)
        appendAction(
            if (isMd) "Markdown all tabs (${openSessions.size} tabs, max_chars_per_tab=$cappedPerTab)"
            else "Inspect all tabs (${openSessions.size} tabs, max_chars_per_tab=$cappedPerTab)"
        )
        val perTab = BrowserParallelWork.map(openSessions) { s ->
                    val out = if (isMd) {
                        extractMarkdown(
                            maxChars = cappedPerTab,
                            selector = null,
                            includeInteractive = true,
                            tabId = s.id,
                            recordAction = false
                        )
                    } else {
                        inspect(
                            maxTextChars = cappedPerTab,
                            format = "default",
                            tabId = s.id,
                            recordAction = false
                        )
                    }
                    s.id to BrowserParallelWork.propagateCancellation(out)
        }
        buildString {
            appendLine(listTabsSummary())
            for ((tid, res) in perTab) {
                appendLine()
                appendLine("=== TAB [$tid] ===")
                res.fold(
                    onSuccess = { appendLine(it) },
                    onFailure = { appendLine("ERROR: ${it.message}") }
                )
            }
        }.trim()
    }

    private fun resolveSessionForOp(
        tabId: String?,
        createIfMissing: Boolean = false,
        newTab: Boolean = false,
        makeActive: Boolean = false
    ): AgentTabSession {
        if (newTab) {
            val createdId = createOrSelectTab(requestedTabId = tabId, makeActive = makeActive)
            return synchronized(tabsLock) { tabSessions.getValue(createdId) }
        }
        val clean = sanitizeTabId(tabId)
        if (clean != null) {
            val existing = synchronized(tabsLock) { tabSessions[clean] }
            if (existing != null) {
                if (makeActive) switchAgentTab(clean)
                return existing
            }
            if (createIfMissing) {
                val createdId = createOrSelectTab(requestedTabId = clean, makeActive = makeActive)
                return synchronized(tabsLock) { tabSessions.getValue(createdId) }
            }
            error("Agent browser tab '$clean' does not exist. Open tabs: ${_agentTabs.value.joinToString { it.id }}")
        }
        return synchronized(tabsLock) {
            syncActiveAndTabListLocked(persist = false)
            tabSessions.getValue(_activeAgentTabId.value)
        }
    }

    private fun pauseAndBlankOnMain(wv: WebView?, pauseJs: Boolean, clearHistory: Boolean = false) {
        wv ?: return
        runOnMainBestEffort {
            wv.stopLoading()
            wv.loadUrl("about:blank")
            if (clearHistory) runCatching { wv.clearHistory() }
            if (pauseJs) wv.onPause()
        }
    }

    private fun destroyWebViewOnMain(wv: WebView?) {
        wv ?: return
        runOnMainBestEffort {
            runCatching {
                (wv.parent as? ViewGroup)?.removeView(wv)
                wv.stopLoading()
                wv.setDownloadListener(null)
                wv.webChromeClient = null
                wv.webViewClient = WebViewClient()
                wv.onPause()
                wv.removeAllViews()
                wv.destroy()
            }
        }
    }

    private fun runOnMainBestEffort(block: () -> Unit) {
        runCatching {
            val mainLooper = Looper.getMainLooper()
            if (mainLooper == null || Looper.myLooper() == mainLooper) {
                block()
            } else {
                Handler(mainLooper).post { runCatching { block() } }
            }
        }.onFailure {
            runCatching { block() }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createConfiguredWebView(
        isAgentBrowser: Boolean,
        urlState: MutableStateFlow<String>,
        titleState: MutableStateFlow<String>,
        loadingState: MutableStateFlow<Boolean>,
        progressState: MutableStateFlow<Int>,
        canBackState: MutableStateFlow<Boolean>,
        canFwdState: MutableStateFlow<Boolean>,
        consoleState: MutableStateFlow<List<String>>,
        onStateChanged: ((persist: Boolean) -> Unit)? = null,
        onPageStartedSignal: (() -> Unit)? = null,
        onAgentFinished: ((String?) -> Unit)? = null,
        onAlertBanner: ((String) -> Unit)? = null,
        onPageLoadedMeta: ((url: String?, blockedImages: Boolean, errorMsg: String?) -> Unit)? = null,
        onRendererGone: ((WebView?) -> Unit)? = null,
        tabIdForLog: String = "",
        onNetworkEvent: ((BrowserNetworkEntry) -> Unit)? = null
    ): WebView {
        ensureSlowWholeDocumentDraw()
        return WebView(appContext).apply {
            runCatching {
                val cm = CookieManager.getInstance()
                cm.setAcceptCookie(true)
                cm.setAcceptThirdPartyCookies(this, true)
            }
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                javaScriptCanOpenWindowsAutomatically = true
                setSupportMultipleWindows(false)
                mediaPlaybackRequiresUserGesture = false
                cacheMode = WebSettings.LOAD_DEFAULT
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                useWideViewPort = true
                loadWithOverviewMode = true
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
                val cleanedUa = BrowserCookieCodec.cleanWebViewUserAgent(userAgentString.orEmpty())
                if (cleanedUa.isNotBlank()) {
                    userAgentString = cleanedUa
                }
                if (isAgentBrowser && shouldCurrentlyBlockImages()) {
                    blockNetworkImage = true
                    loadsImagesAutomatically = false
                }
            }
            setDownloadListener { downloadUrl, userAgent, contentDisposition, mimetype, _ ->
                val cleanUrl = downloadUrl?.trim().orEmpty()
                if (!cleanUrl.startsWith("http://", ignoreCase = true) &&
                    !cleanUrl.startsWith("https://", ignoreCase = true)
                ) {
                    val line = "[DOWNLOAD] Blocked non-HTTP download URL"
                    consoleState.value = (consoleState.value + line).takeLast(150)
                    onStateChanged?.invoke(false)
                    return@setDownloadListener
                }
                val fileName = runCatching {
                    URLUtil.guessFileName(cleanUrl, contentDisposition, mimetype)
                }.getOrDefault("download.bin")
                val enqueued = runCatching {
                    val dm = appContext.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
                        ?: error("DownloadManager unavailable")
                    val req = DownloadManager.Request(Uri.parse(cleanUrl)).apply {
                        setMimeType(mimetype)
                        val cookies = runCatching { CookieManager.getInstance().getCookie(cleanUrl) }.getOrNull()
                        if (!cookies.isNullOrBlank()) addRequestHeader("Cookie", cookies)
                        if (!userAgent.isNullOrBlank()) addRequestHeader("User-Agent", userAgent)
                        setTitle(fileName)
                        setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                        setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
                    }
                    dm.enqueue(req)
                    true
                }.getOrDefault(false)
                val line = if (enqueued) "[DOWNLOAD] Started: $fileName" else "[DOWNLOAD] Failed to start: $fileName"
                consoleState.value = (consoleState.value + CredentialPrivacy.redactEverywhere(line)).takeLast(150)
                onAlertBanner?.invoke(line)
                onStateChanged?.invoke(false)
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val uri = request?.url ?: return false
                    val scheme = uri.scheme?.lowercase(Locale.ROOT).orEmpty()
                    if (scheme in setOf("http", "https", "about", "data", "blob", "javascript")) {
                        return false
                    }
                    if (scheme == "intent") {
                        val fallback = extractIntentFallbackUrl(uri.toString())
                        if (fallback != null) {
                            view?.loadUrl(fallback)
                        } else {
                            val line = "[NAV] Ignored external intent URI: ${uri.toString().take(120)}"
                            consoleState.value = (consoleState.value + CredentialPrivacy.redactEverywhere(line)).takeLast(150)
                            onStateChanged?.invoke(false)
                        }
                        return true
                    }
                    // Prevent ERR_UNKNOWN_URL_SCHEME from replacing the loaded page on tel:/mailto:/market:/tg: links
                    val line = "[NAV] Ignored non-HTTP URI ($scheme): ${uri.toString().take(100)}"
                    consoleState.value = (consoleState.value + CredentialPrivacy.redactEverywhere(line)).takeLast(150)
                    onStateChanged?.invoke(false)
                    return true
                }

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    if (isAgentBrowser && request != null) {
                        val reqUrl = request.url?.toString().orEmpty()
                        val reqMethod = runCatching { request.method }.getOrNull().orEmpty().ifBlank { "GET" }
                        val mainFrame = runCatching { request.isForMainFrame }.getOrDefault(false)
                        val blocked = !mainFrame && _turboModeEnabled.value &&
                            shouldBlockInTurboMode(reqUrl, shouldCurrentlyBlockImages())
                        if (reqUrl.isNotBlank() && !reqUrl.startsWith("data:", ignoreCase = true)) {
                            onNetworkEvent?.invoke(
                                BrowserNetworkEntry(
                                    timestampMs = System.currentTimeMillis(),
                                    tabId = tabIdForLog,
                                    method = reqMethod,
                                    url = reqUrl,
                                    isMainFrame = mainFrame,
                                    blockedByTurbo = blocked,
                                    statusCode = if (blocked) 204 else null
                                )
                            )
                        }
                        if (blocked) {
                            return WebResourceResponse(
                                "text/plain",
                                "utf-8",
                                204,
                                "No Content",
                                emptyMap(),
                                ByteArrayInputStream(ByteArray(0))
                            )
                        }
                    }
                    return super.shouldInterceptRequest(view, request)
                }

                override fun onReceivedHttpError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    errorResponse: WebResourceResponse?
                ) {
                    super.onReceivedHttpError(view, request, errorResponse)
                    if (isAgentBrowser && request != null && errorResponse != null) {
                        val reqUrl = request.url?.toString().orEmpty()
                        val reqMethod = runCatching { request.method }.getOrNull().orEmpty().ifBlank { "GET" }
                        val mainFrame = runCatching { request.isForMainFrame }.getOrDefault(false)
                        val code = errorResponse.statusCode
                        onNetworkEvent?.invoke(
                            BrowserNetworkEntry(
                                timestampMs = System.currentTimeMillis(),
                                tabId = tabIdForLog,
                                method = reqMethod,
                                url = reqUrl,
                                isMainFrame = mainFrame,
                                statusCode = code,
                                error = "HTTP $code ${errorResponse.reasonPhrase.orEmpty()}".trim()
                            )
                        )
                    }
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    onPageStartedSignal?.invoke()
                    loadingState.value = true
                    if (!url.isNullOrBlank() && url != "about:blank") {
                        urlState.value = url
                    }
                    canBackState.value = view?.canGoBack() == true
                    canFwdState.value = view?.canGoForward() == true
                    onStateChanged?.invoke(true)
                }

                override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                    val urlChanged = !url.isNullOrBlank() && url != "about:blank" && url != urlState.value
                    if (urlChanged) {
                        urlState.value = url!!
                    }
                    canBackState.value = view?.canGoBack() == true
                    canFwdState.value = view?.canGoForward() == true
                    onStateChanged?.invoke(urlChanged)
                }

                override fun onReceivedSslError(
                    view: WebView?,
                    handler: SslErrorHandler?,
                    error: SslError?
                ) {
                    handler?.cancel()
                    val failedUrl = error?.url.orEmpty().ifBlank { view?.url.orEmpty() }
                    val primaryErr = error?.primaryError ?: -1
                    val errMsg = "SSL_ERROR ($primaryErr): certificate rejected"
                    if (isAgentBrowser && failedUrl.isNotBlank()) {
                        onNetworkEvent?.invoke(
                            BrowserNetworkEntry(
                                timestampMs = System.currentTimeMillis(),
                                tabId = tabIdForLog,
                                method = "GET",
                                url = failedUrl,
                                isMainFrame = true,
                                error = errMsg
                            )
                        )
                    }
                    val line = "[SSL_ERROR] $errMsg — $failedUrl"
                    consoleState.value = (consoleState.value + CredentialPrivacy.redactEverywhere(line)).takeLast(150)
                    loadingState.value = false
                    onStateChanged?.invoke(false)
                    onPageLoadedMeta?.invoke(failedUrl, false, errMsg)
                    onAgentFinished?.invoke(failedUrl)
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    super.onReceivedError(view, request, error)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && request != null) {
                        val code = error?.errorCode ?: -1
                        val desc = error?.description?.toString().orEmpty()
                        val failedUrl = request.url?.toString().orEmpty()
                        val errMsg = "NET_ERROR ($code): $desc"
                        if (isAgentBrowser && failedUrl.isNotBlank()) {
                            onNetworkEvent?.invoke(
                                BrowserNetworkEntry(
                                    timestampMs = System.currentTimeMillis(),
                                    tabId = tabIdForLog,
                                    method = runCatching { request.method }.getOrNull().orEmpty().ifBlank { "GET" },
                                    url = failedUrl,
                                    isMainFrame = request.isForMainFrame,
                                    error = errMsg
                                )
                            )
                        }
                        if (request.isForMainFrame) {
                            val line = "[ERROR] $errMsg — $failedUrl"
                            consoleState.value = (consoleState.value + CredentialPrivacy.redactEverywhere(line)).takeLast(150)
                            loadingState.value = false
                            onStateChanged?.invoke(false)
                            onPageLoadedMeta?.invoke(failedUrl, false, errMsg)
                            onAgentFinished?.invoke(failedUrl)
                        }
                    }
                }

                override fun onRenderProcessGone(
                    view: WebView?,
                    detail: RenderProcessGoneDetail?
                ): Boolean {
                    val crashed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        detail?.didCrash() == true
                    } else {
                        false
                    }
                    val line = "[RENDERER] WebView renderer gone (crashed=$crashed) — will recreate lazily"
                    consoleState.value = (consoleState.value + CredentialPrivacy.redactEverywhere(line)).takeLast(150)
                    loadingState.value = false
                    onRendererGone?.invoke(view)
                    _rendererGeneration.update { it + 1L }
                    destroyWebViewOnMain(view)
                    onStateChanged?.invoke(false)
                    return true
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    loadingState.value = false
                    if (!url.isNullOrBlank() && url != "about:blank") {
                        urlState.value = url
                    }
                    val blockedImagesNow = isAgentBrowser && (view?.settings?.blockNetworkImage == true)
                    if (url != "about:blank") {
                        titleState.value = view?.title.orEmpty()
                        if (isAgentBrowser && _turboModeEnabled.value) {
                            view?.evaluateJavascript(TURBO_DISABLE_ANIMATIONS_JS, null)
                        }
                    }
                    canBackState.value = view?.canGoBack() == true
                    canFwdState.value = view?.canGoForward() == true
                    onStateChanged?.invoke(true)
                    flushCookiesBestEffort()
                    onPageLoadedMeta?.invoke(url, blockedImagesNow, null)
                    onAgentFinished?.invoke(url)
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    progressState.value = newProgress
                    onStateChanged?.invoke(false)
                }

                override fun onReceivedTitle(view: WebView?, title: String?) {
                    if (urlState.value.isNotBlank()) {
                        titleState.value = title.orEmpty()
                        onStateChanged?.invoke(true)
                    }
                }

                override fun onConsoleMessage(cm: ConsoleMessage?): Boolean {
                    if (cm != null) {
                        val line = "[${cm.messageLevel()}] ${cm.message()} (:${cm.lineNumber()})"
                        consoleState.value = (consoleState.value + CredentialPrivacy.redactEverywhere(line)).takeLast(150)
                        onStateChanged?.invoke(false)
                    }
                    return true
                }

                override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                    onAlertBanner?.invoke("JS alert: ${message.orEmpty().take(100)}")
                    result?.confirm()
                    return true
                }

                override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                    onAlertBanner?.invoke("JS confirm (dismissed): ${message.orEmpty().take(100)}")
                    result?.cancel()
                    return true
                }

                override fun onJsPrompt(
                    view: WebView?,
                    url: String?,
                    message: String?,
                    defaultValue: String?,
                    result: JsPromptResult?
                ): Boolean {
                    onAlertBanner?.invoke("JS prompt (dismissed): ${message.orEmpty().take(100)}")
                    result?.cancel()
                    return true
                }

                override fun onJsBeforeUnload(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                    result?.confirm()
                    return true
                }
            }
        }
    }

    private fun resolveUserSession(
        tabId: String? = null,
        createIfMissing: Boolean = false
    ): AgentTabSession {
        var evictedWebView: WebView? = null
        val resolved = synchronized(userTabsLock) {
            syncActiveUserTabAndListLocked(persist = false)
            val clean = sanitizeTabId(tabId)
            if (clean != null) {
                userTabSessions[clean]?.let { return@synchronized it }
                if (createIfMissing) {
                    editionAccess.requireCapacity(com.forgemind.app.license.WorkspaceCapacity.BROWSER_TABS, userTabSessions.size)
                    if (userTabSessions.size >= MAX_USER_TABS) {
                        val activeId = _activeUserTabId.value
                        val victimKey = userTabSessions.keys.firstOrNull { it != activeId } ?: userTabSessions.keys.first()
                        val dropped = userTabSessions.remove(victimKey)
                        dropped?.loadWaiter?.cancel()
                        dropped?.loadWaiter = null
                        evictedWebView = dropped?.webView
                        removeTabThumbnail(forAgent = false, tabId = victimKey)
                    }
                    bumpUserTabSequenceFromId(clean)
                    val created = AgentTabSession(id = clean)
                    userTabSessions[clean] = created
                    syncActiveUserTabAndListLocked(persist = true)
                    return@synchronized created
                }
            }
            userTabSessions.getValue(_activeUserTabId.value)
        }
        destroyWebViewOnMain(evictedWebView)
        return resolved
    }

    private fun ensureUserSessionWebViewOnMain(
        session: AgentTabSession,
        autoLoadSavedUrl: Boolean = true
    ): WebView {
        session.webView?.let { existing ->
            existing.onResume()
            return existing
        }
        return createConfiguredWebView(
            isAgentBrowser = false,
            urlState = session.url,
            titleState = session.title,
            loadingState = session.isLoading,
            progressState = session.progress,
            canBackState = session.canGoBack,
            canFwdState = session.canGoForward,
            consoleState = session.consoleLogs,
            onStateChanged = { persist -> onUserSessionStateMutated(persist) },
            onPageStartedSignal = {
                session.navStartedForGen = session.navGeneration.get()
                session.pendingLoadUrl = null
            },
            onPageLoadedMeta = { url, _, errMsg ->
                session.lastLoadError = errMsg
                if (errMsg == null && !url.isNullOrBlank() && url != "about:blank") {
                    scheduleThumbnailCapture(forAgent = false, tabId = session.id)
                }
            },
            onRendererGone = { goneView ->
                if (session.webView === goneView) {
                    session.webView = null
                }
            }
        ).also { created ->
            created.onResume()
            session.webView = created
            val savedUrl = session.url.value.trim()
            if (autoLoadSavedUrl && savedUrl.isNotBlank() && savedUrl != "about:blank") {
                session.pendingLoadUrl = savedUrl
                session.isLoading.value = true
                session.progress.value = 0
                created.loadUrl(savedUrl)
            }
        }
    }

    fun ensureUserWebView(tabId: String? = null): WebView {
        val session = resolveUserSession(tabId = tabId, createIfMissing = tabId != null)
        return ensureUserSessionWebViewOnMain(session, autoLoadSavedUrl = true)
    }

    private fun ensureSessionWebViewOnMain(
        session: AgentTabSession,
        autoLoadSavedUrl: Boolean = true
    ): WebView {
        session.webView?.let { existing ->
            existing.onResume()
            return existing
        }
        return createConfiguredWebView(
            isAgentBrowser = true,
            urlState = session.url,
            titleState = session.title,
            loadingState = session.isLoading,
            progressState = session.progress,
            canBackState = session.canGoBack,
            canFwdState = session.canGoForward,
            consoleState = session.consoleLogs,
            onStateChanged = { persist -> onSessionStateMutated(persist) },
            onPageStartedSignal = {
                session.navStartedForGen = session.navGeneration.get()
                session.pendingLoadUrl = null
            },
            onAgentFinished = { url ->
                val waiter = session.loadWaiter
                val currentGen = session.navGeneration.get()
                val matchesCurrentNav = session.navStartedForGen == currentGen || session.lastLoadError != null
                if (waiter != null && url != "about:blank" && matchesCurrentNav) {
                    waiter.complete(url.orEmpty())
                    session.loadWaiter = null
                }
            },
            onAlertBanner = { msg -> appendAction("[${session.id}] $msg") },
            onPageLoadedMeta = { url, blockedImages, errMsg ->
                session.loadedWithBlockedImages = blockedImages
                session.lastLoadError = errMsg
                if (errMsg == null && !url.isNullOrBlank() && url != "about:blank") {
                    scheduleThumbnailCapture(forAgent = true, tabId = session.id)
                }
            },
            onRendererGone = { goneView ->
                if (session.webView === goneView) {
                    session.webView = null
                }
                session.loadWaiter?.cancel()
                session.loadWaiter = null
                session.pendingLoadUrl = null
                appendAction("[${session.id}] Renderer recycled by OS; tab will reload on next use")
            },
            tabIdForLog = session.id,
            onNetworkEvent = { entry -> session.recordNetwork(entry) }
        ).also { created ->
            created.onResume()
            session.webView = created
            val savedUrl = session.url.value.trim()
            if (autoLoadSavedUrl && savedUrl.isNotBlank() && savedUrl != "about:blank") {
                session.pendingLoadUrl = savedUrl
                session.isLoading.value = true
                session.progress.value = 0
                created.loadUrl(savedUrl)
            }
        }
    }

    fun ensureAgentWebView(tabId: String? = null): WebView {
        val session = resolveSessionForOp(tabId, createIfMissing = true)
        return ensureSessionWebViewOnMain(session, autoLoadSavedUrl = true)
    }

    private suspend fun ensureSessionHydrated(session: AgentTabSession) {
        val needsHydrate = session.webView == null &&
            session.url.value.isNotBlank() &&
            session.url.value != "about:blank"
        if (!needsHydrate) return

        val waiter = CompletableDeferred<String>()
        withContext(Dispatchers.Main) {
            val wv = ensureSessionWebViewOnMain(session, autoLoadSavedUrl = false)
            layoutIfDetached(wv)
            val saved = session.url.value.trim()
            if (saved.isNotBlank() && saved != "about:blank" && (wv.url.isNullOrBlank() || wv.url == "about:blank")) {
                val gen = session.navGeneration.incrementAndGet()
                session.navStartedForGen = -1L
                session.pendingLoadUrl = saved
                session.isLoading.value = true
                session.progress.value = 0
                session.loadWaiter?.cancel()
                session.loadWaiter = waiter
                wv.loadUrl(saved)
            } else {
                waiter.complete(saved)
            }
        }
        withTimeoutOrNull(8_000L) { waiter.await() }
        withContext(Dispatchers.Main) {
            if (session.loadWaiter === waiter) session.loadWaiter = null
        }
        delay(if (_turboModeEnabled.value) 30L else 80L)
    }

    fun acquireAttachedWebView(
        forAgent: Boolean = _agentModeEnabled.value,
        urlToLoadIfBlank: String? = null,
        tabId: String? = null
    ): WebView {
        val session: AgentTabSession
        val wv: WebView
        if (forAgent) {
            session = synchronized(tabsLock) {
                syncActiveAndTabListLocked(persist = false)
                val clean = sanitizeTabId(tabId)
                (if (clean != null) tabSessions[clean] else null) ?: tabSessions.getValue(_activeAgentTabId.value)
            }
            wv = ensureSessionWebViewOnMain(session, autoLoadSavedUrl = false)
        } else {
            session = resolveUserSession(tabId = tabId, createIfMissing = false)
            wv = ensureUserSessionWebViewOnMain(session, autoLoadSavedUrl = false)
        }
        (wv.parent as? ViewGroup)?.removeView(wv)
        wv.onResume()
        val cur = (urlToLoadIfBlank?.takeIf { it.isNotBlank() } ?: session.url.value).trim()
        if (forAgent && !shouldCurrentlyBlockImages()) {
            wv.settings.blockNetworkImage = false
            wv.settings.loadsImagesAutomatically = true
        }
        val alreadyLoadingTarget = session.isLoading.value && session.pendingLoadUrl == cur
        if (cur.isNotBlank() && cur != "about:blank" && !alreadyLoadingTarget &&
            (wv.url.isNullOrBlank() || wv.url == "about:blank")
        ) {
            session.navGeneration.incrementAndGet()
            session.navStartedForGen = -1L
            session.pendingLoadUrl = cur
            session.isLoading.value = true
            session.progress.value = 0
            wv.loadUrl(cur)
        } else if (forAgent && session.loadedWithBlockedImages && !shouldCurrentlyBlockImages() && cur.isNotBlank()) {
            session.loadedWithBlockedImages = false
            wv.reload()
        }
        return wv
    }

    suspend fun navigate(
        rawUrl: String,
        enableAgentMode: Boolean = false,
        waitFinishMs: Long = 15_000L,
        turbo: Boolean? = null,
        includeInspect: Boolean = false,
        includeMarkdown: Boolean = false,
        maxChars: Int = 5500,
        tabId: String? = null,
        newTab: Boolean = false,
        switchActiveOnNavigate: Boolean = true
    ): Result<String> = BrowserParallelWork.attempt {
        unsupportedSchemeReason(rawUrl)?.let { throw IllegalArgumentException(it) }
        if (turbo != null) {
            setTurboMode(turbo)
        }
        val session = resolveSessionForOp(
            tabId = tabId,
            createIfMissing = true,
            newTab = newTab,
            makeActive = switchActiveOnNavigate && (newTab || tabId != null)
        )
        withSerializedAgentOp(session.opMutex) {
            navigateSessionUnlocked(
                session = session,
                rawUrl = rawUrl,
                enableAgentMode = enableAgentMode,
                waitFinishMs = waitFinishMs,
                includeInspect = includeInspect,
                includeMarkdown = includeMarkdown,
                maxChars = maxChars
            ).getOrThrow()
        }
    }

    private suspend fun navigateSessionUnlocked(
        session: AgentTabSession,
        rawUrl: String,
        enableAgentMode: Boolean = false,
        waitFinishMs: Long = 15_000L,
        includeInspect: Boolean = false,
        includeMarkdown: Boolean = false,
        maxChars: Int = 5500
    ): Result<String> = BrowserParallelWork.attempt {
        unsupportedSchemeReason(rawUrl)?.let { throw IllegalArgumentException(it) }
        val normalized = normalizeUrl(rawUrl)
        if (normalized.isBlank()) error("Empty URL")
        if (enableAgentMode) {
            setAgentMode(true)
        }
        val t0 = System.currentTimeMillis()
        val waiter = CompletableDeferred<String>()
        val navGen = session.navGeneration.incrementAndGet()
        withContext(Dispatchers.Main) {
            val wv = ensureSessionWebViewOnMain(session, autoLoadSavedUrl = false)
            wv.onResume()
            layoutIfDetached(wv)
            session.navStartedForGen = -1L
            session.lastLoadError = null
            session.pendingLoadUrl = if (normalized == "about:blank") null else normalized
            session.isLoading.value = normalized != "about:blank"
            session.progress.value = 0
            session.loadWaiter?.cancel()
            session.loadWaiter = if (normalized == "about:blank") null else waiter
            session.url.value = if (normalized == "about:blank") "" else normalized
            onSessionStateMutated(persist = true)
            appendAction("[${session.id}] Navigate: $normalized")
            wv.loadUrl(normalized)
        }
        if (normalized != "about:blank") {
            val turboActive = _turboModeEnabled.value
            withTimeoutOrNull(waitFinishMs.coerceIn(800L, 30_000L)) {
                if (!turboActive) {
                    waiter.await()
                } else {
                    coroutineScope {
                        val earlyDomJob = async {
                            delay(420L)
                            while (!waiter.isCompleted) {
                                val navStarted = session.navStartedForGen == navGen
                                if (navStarted && (session.progress.value >= 82 || !session.isLoading.value)) {
                                    val ready = withContext(Dispatchers.Main) {
                                        val wv = session.webView ?: return@withContext false
                                        val curUrl = wv.url.orEmpty()
                                        if (curUrl.isBlank() || curUrl == "about:blank") {
                                            false
                                        } else {
                                            val raw = withTimeoutOrNull(600L) {
                                                suspendCancellableCoroutine<String> { cont ->
                                                    wv.evaluateJavascript(TURBO_EARLY_DOM_CHECK_JS) { v ->
                                                        if (cont.isActive) cont.resume(v ?: "null")
                                                    }
                                                }
                                            }
                                            val ok = decodeJsResultString(raw ?: "0") == "1"
                                            if (ok) {
                                                wv.evaluateJavascript(TURBO_DISABLE_ANIMATIONS_JS, null)
                                                session.title.value = wv.title.orEmpty()
                                                waiter.complete(curUrl)
                                            }
                                            ok
                                        }
                                    }
                                    if (ready) break
                                }
                                delay(160L)
                            }
                        }
                        try {
                            waiter.await()
                        } finally {
                            earlyDomJob.cancel()
                        }
                    }
                }
            }
            withContext(Dispatchers.Main) {
                if (session.loadWaiter === waiter) session.loadWaiter = null
            }
        }
        delay(if (_turboModeEnabled.value) 35L else 100L)
        val elapsed = System.currentTimeMillis() - t0
        val (header, finalUrl, finalTitle) = withContext(Dispatchers.Main) {
            val wv = ensureSessionWebViewOnMain(session, autoLoadSavedUrl = false)
            val u = wv.url?.takeUnless { it == "about:blank" } ?: session.url.value
            val t = wv.title.orEmpty()
            session.url.value = u
            session.title.value = t
            onSessionStateMutated(persist = true)
            val h = "Opened in Agent Browser [${session.id}] (${elapsed}ms, ⚡ Turbo=${if (_turboModeEnabled.value) "ON" else "off"}): $u" +
                if (t.isNotBlank()) " — \"$t\"" else ""
            Triple(h, u, t)
        }
        val bodySampleRaw = evalJsOnSession(
            session,
            "(function(){try{var t=(document.body&&document.body.innerText||'').trim();return t.length+'|'+t.slice(0,2500);}catch(_){return '0|';}})();"
        ).getOrNull().orEmpty()
        val sepIdx = bodySampleRaw.indexOf('|')
        val bodyLength = if (sepIdx > 0) bodySampleRaw.substring(0, sepIdx).toIntOrNull() ?: bodySampleRaw.length else bodySampleRaw.length
        val bodySample = if (sepIdx >= 0) bodySampleRaw.substring(sepIdx + 1) else bodySampleRaw
        val gateReason = detectHumanVerificationGate(finalUrl, finalTitle, bodySample, bodyLength)
        if (gateReason != null) {
            _humanActionNeeded.value = HumanActionNotice(
                tabId = session.id,
                url = finalUrl,
                title = finalTitle,
                reason = gateReason
            )
            appendAction("[${session.id}] Human verification required ($gateReason)")
        } else {
            clearHumanActionNeeded(session.id)
        }
        buildString {
            append(header)
            if (gateReason != null) {
                append("\n\n").append(formatHumanActionPrompt(session.id, finalUrl, gateReason))
            }
            val effectiveMax = maxChars.coerceIn(120, 35_000)
            val snapBudget = if (effectiveMax < 600) {
                (effectiveMax - header.length - 2).coerceAtLeast(120)
            } else {
                effectiveMax
            }
            if (includeMarkdown) {
                val md = extractMarkdownSessionUnlocked(
                    session = session,
                    maxChars = snapBudget,
                    selector = null,
                    includeInteractive = true,
                    recordAction = false
                ).getOrNull()
                if (!md.isNullOrBlank()) {
                    append("\n\n").append(md)
                }
            } else if (includeInspect) {
                val snap = evalJsOnSession(session, buildInspectScript(snapBudget)).getOrNull()
                if (!snap.isNullOrBlank()) {
                    append("\n\n").append(snap)
                }
            }
        }
    }

    suspend fun navigateFromUser(rawUrl: String, tabId: String? = null) {
        val normalized = normalizeUrl(rawUrl)
        if (normalized.isBlank()) return
        val session = resolveUserSession(tabId = tabId, createIfMissing = tabId != null)
        withContext(Dispatchers.Main) {
            val wv = ensureUserSessionWebViewOnMain(session, autoLoadSavedUrl = false)
            wv.onResume()
            session.navGeneration.incrementAndGet()
            session.navStartedForGen = -1L
            session.pendingLoadUrl = if (normalized == "about:blank") null else normalized
            session.isLoading.value = normalized != "about:blank"
            session.progress.value = 0
            session.url.value = if (normalized == "about:blank") "" else normalized
            onUserSessionStateMutated(persist = true)
            wv.loadUrl(normalized)
        }
    }

    suspend fun goBack(forAgent: Boolean = true, waitFinish: Boolean = false, tabId: String? = null): Result<String> =
        BrowserParallelWork.attempt {
            if (forAgent) {
                val session = resolveSessionForOp(tabId)
                withSerializedAgentOp(session.opMutex) {
                    goBackInternal(session = session, waitFinish = waitFinish).getOrThrow()
                }
            } else {
                val userSession = resolveUserSession(tabId = tabId, createIfMissing = false)
                goBackInternal(session = null, waitFinish = waitFinish, userSession = userSession).getOrThrow()
            }
        }

    private suspend fun goBackInternal(
        session: AgentTabSession?,
        waitFinish: Boolean,
        userSession: AgentTabSession? = null
    ): Result<String> = BrowserParallelWork.attempt {
        if (session != null) ensureSessionHydrated(session)
        val resolvedUser = if (session == null) (userSession ?: resolveUserSession()) else null
        val urlState = session?.url ?: resolvedUser!!.url
        withContext(Dispatchers.Main) {
            val wv = if (session != null) {
                ensureSessionWebViewOnMain(session)
            } else {
                ensureUserSessionWebViewOnMain(resolvedUser!!)
            }
            if (!wv.canGoBack()) error("Back history is empty")
            if (session != null) appendAction("[${session.id}] History Back")
            wv.goBack()
        }
        if (waitFinish) delay(if (_turboModeEnabled.value) 80L else 220L)
        "Back -> ${urlState.value}"
    }

    suspend fun goForward(forAgent: Boolean = true, waitFinish: Boolean = false, tabId: String? = null): Result<String> =
        BrowserParallelWork.attempt {
            if (forAgent) {
                val session = resolveSessionForOp(tabId)
                withSerializedAgentOp(session.opMutex) {
                    goForwardInternal(session = session, waitFinish = waitFinish).getOrThrow()
                }
            } else {
                val userSession = resolveUserSession(tabId = tabId, createIfMissing = false)
                goForwardInternal(session = null, waitFinish = waitFinish, userSession = userSession).getOrThrow()
            }
        }

    private suspend fun goForwardInternal(
        session: AgentTabSession?,
        waitFinish: Boolean,
        userSession: AgentTabSession? = null
    ): Result<String> = BrowserParallelWork.attempt {
        if (session != null) ensureSessionHydrated(session)
        val resolvedUser = if (session == null) (userSession ?: resolveUserSession()) else null
        val urlState = session?.url ?: resolvedUser!!.url
        withContext(Dispatchers.Main) {
            val wv = if (session != null) {
                ensureSessionWebViewOnMain(session)
            } else {
                ensureUserSessionWebViewOnMain(resolvedUser!!)
            }
            if (!wv.canGoForward()) error("Forward history is empty")
            if (session != null) appendAction("[${session.id}] History Forward")
            wv.goForward()
        }
        if (waitFinish) delay(if (_turboModeEnabled.value) 80L else 220L)
        "Forward -> ${urlState.value}"
    }

    suspend fun reload(forAgent: Boolean = true, waitFinishMs: Long = 10_000L, tabId: String? = null): Result<String> =
        BrowserParallelWork.attempt {
            if (forAgent) {
                val session = resolveSessionForOp(tabId)
                withSerializedAgentOp(session.opMutex) {
                    reloadInternal(session = session, waitFinishMs = waitFinishMs).getOrThrow()
                }
            } else {
                val userSession = resolveUserSession(tabId = tabId, createIfMissing = false)
                reloadInternal(session = null, waitFinishMs = waitFinishMs, userSession = userSession).getOrThrow()
            }
        }

    private suspend fun reloadInternal(
        session: AgentTabSession?,
        waitFinishMs: Long = 10_000L,
        userSession: AgentTabSession? = null
    ): Result<String> = BrowserParallelWork.attempt {
        if (session != null) {
            ensureSessionHydrated(session)
            val waiter = CompletableDeferred<String>()
            withContext(Dispatchers.Main) {
                val wv = ensureSessionWebViewOnMain(session)
                session.navGeneration.incrementAndGet()
                session.navStartedForGen = -1L
                session.isLoading.value = true
                session.progress.value = 0
                session.loadWaiter?.cancel()
                session.loadWaiter = waiter
                appendAction("[${session.id}] Reload page")
                wv.reload()
            }
            withTimeoutOrNull(waitFinishMs) { waiter.await() }
            withContext(Dispatchers.Main) {
                if (session.loadWaiter === waiter) session.loadWaiter = null
            }
            "Page reloaded [${session.id}]: ${session.url.value}"
        } else {
            val resolvedUser = userSession ?: resolveUserSession()
            withContext(Dispatchers.Main) {
                ensureUserSessionWebViewOnMain(resolvedUser).reload()
            }
            "Page reloaded: ${resolvedUser.url.value}"
        }
    }

    suspend fun inspect(
        maxTextChars: Int = 5500,
        format: String = "default",
        tabId: String? = null,
        recordAction: Boolean = true
    ): Result<String> = BrowserParallelWork.attempt {
        val session = resolveSessionForOp(tabId)
        withSerializedAgentOp(session.opMutex) {
            inspectSessionUnlocked(session, maxTextChars, format, recordAction = recordAction).getOrThrow()
        }
    }

    private suspend fun inspectSessionUnlocked(
        session: AgentTabSession,
        maxTextChars: Int = 5500,
        format: String = "default",
        recordAction: Boolean = true
    ): Result<String> = BrowserParallelWork.attempt {
        ensureSessionHydrated(session)
        val isMd = format.trim().equals("markdown", ignoreCase = true) ||
            format.trim().equals("md", ignoreCase = true)
        if (recordAction) {
            appendAction("[${session.id}] " + if (isMd) "Extract live DOM as Markdown" else "Inspect DOM & interactive elements")
        }
        val tabPrefix = "[Tab: ${session.id} | ⚡ Turbo: ${if (_turboModeEnabled.value) "ON" else "off"}]"
        val effectiveBudget = maxTextChars.coerceIn(120, 35_000)
        val jsBudget = if (effectiveBudget < 600) {
            (effectiveBudget - tabPrefix.length - 1).coerceAtLeast(120)
        } else {
            effectiveBudget
        }
        val raw = if (isMd) {
            evalJsOnSession(
                session,
                buildMarkdownExtractScript(jsBudget, "null", true)
            ).getOrThrow()
        } else {
            evalJsOnSession(session, buildInspectScript(jsBudget)).getOrThrow()
        }
        val consoleErrors = session.consoleLogs.value.filter { it.contains("ERROR") }.takeLast(5)
        buildString {
            appendLine(tabPrefix)
            appendLine(raw)
            if (consoleErrors.isNotEmpty() && length + 40 < effectiveBudget) {
                appendLine("\nRecent JS console errors:")
                consoleErrors.forEach { appendLine("- $it") }
            }
        }.trimEnd()
    }

    suspend fun extractMarkdown(
        maxChars: Int = 16_000,
        selector: String? = null,
        includeInteractive: Boolean = true,
        tabId: String? = null,
        recordAction: Boolean = true
    ): Result<String> = BrowserParallelWork.attempt {
        val session = resolveSessionForOp(tabId)
        withSerializedAgentOp(session.opMutex) {
            extractMarkdownSessionUnlocked(
                session = session,
                maxChars = maxChars,
                selector = selector,
                includeInteractive = includeInteractive,
                recordAction = recordAction
            ).getOrThrow()
        }
    }

    private suspend fun extractMarkdownSessionUnlocked(
        session: AgentTabSession,
        maxChars: Int = 16_000,
        selector: String? = null,
        includeInteractive: Boolean = true,
        recordAction: Boolean = true
    ): Result<String> = BrowserParallelWork.attempt {
        ensureSessionHydrated(session)
        if (recordAction) {
            appendAction("[${session.id}] Extract live page Markdown")
        }
        val selLiteral = if (selector.isNullOrBlank()) "null" else JsonPrimitive(selector.trim()).toString()
        evalJsOnSession(
            session,
            buildMarkdownExtractScript(maxChars.coerceIn(120, 45_000), selLiteral, includeInteractive)
        ).getOrThrow()
    }

    suspend fun act(
        action: String,
        selector: String? = null,
        elementIndex: Int? = null,
        textMatch: String? = null,
        value: String? = null,
        autoInspect: Boolean = false,
        settleMs: Long? = null,
        tabId: String? = null
    ): Result<String> = BrowserParallelWork.attempt {
        val session = resolveSessionForOp(tabId)
        withSerializedAgentOp(session.opMutex) {
            actSessionUnlocked(
                session = session,
                action = action,
                selector = selector,
                elementIndex = elementIndex,
                textMatch = textMatch,
                value = value,
                autoInspect = autoInspect,
                settleMs = settleMs
            ).getOrThrow()
        }
    }

    private suspend fun actSessionUnlocked(
        session: AgentTabSession,
        action: String,
        selector: String? = null,
        elementIndex: Int? = null,
        textMatch: String? = null,
        value: String? = null,
        autoInspect: Boolean = false,
        settleMs: Long? = null
    ): Result<String> {
        val actNorm = action.trim().lowercase()
        when (actNorm) {
            "back" -> return goBackInternal(session = session, waitFinish = true)
            "forward" -> return goForwardInternal(session = session, waitFinish = true)
            "reload" -> return reloadInternal(session = session)
        }
        return BrowserParallelWork.attempt {
            ensureSessionHydrated(session)
            when (actNorm) {
                "wait" -> {
                    val ms = (value?.toLongOrNull() ?: 500L).coerceIn(25L, 10_000L)
                    appendAction("[${session.id}] Wait ${ms}ms")
                    delay(ms)
                    return@attempt "Wait ${ms}ms complete ([${session.id}] ${session.url.value})"
                }
                "scroll" -> {
                    val dir = (value ?: "down").trim().lowercase()
                    appendAction("[${session.id}] Scroll: $dir")
                    val js = when (dir) {
                        "top" -> "window.scrollTo(0, 0); 'scrolled to top'"
                        "bottom" -> "window.scrollTo(0, document.body.scrollHeight); 'scrolled to bottom'"
                        "up" -> "window.scrollBy(0, -Math.max(420, window.innerHeight * 0.75)); 'scrolled up'"
                        "down" -> "window.scrollBy(0, Math.max(420, window.innerHeight * 0.75)); 'scrolled down'"
                        else -> {
                            val px = dir.toIntOrNull() ?: 500
                            "window.scrollBy(0, $px); 'scrolled $px px'"
                        }
                    }
                    val res = evalJsOnSession(session, js).getOrThrow()
                    delay(settleMs ?: if (_turboModeEnabled.value) 20L else 60L)
                    return@attempt "$res ([${session.id}] scroll: ${session.url.value})"
                }
            }

            val payload = buildJsonObject {
                put("action", JsonPrimitive(actNorm))
                selector?.let { put("selector", JsonPrimitive(it)) }
                elementIndex?.let { put("index", JsonPrimitive(it)) }
                textMatch?.let { put("text", JsonPrimitive(it)) }
                value?.let { put("value", JsonPrimitive(it)) }
            }.toString()

            appendAction(
                "[${session.id}] " + when (actNorm) {
                    "click" -> "Click: ${selector ?: elementIndex?.let { "[$it]" } ?: textMatch ?: "?"}"
                    "type" -> "Type text into ${selector ?: elementIndex?.let { "[$it]" } ?: textMatch ?: "?"}"
                    "press_enter" -> "Submit (Enter) in ${selector ?: elementIndex?.let { "[$it]" } ?: textMatch ?: "active"}"
                    "select" -> "Select value '$value'"
                    else -> "Action $actNorm"
                }
            )

            val js = buildActScript(payload)
            val result = evalJsOnSession(session, js).getOrThrow()
            val waitAfter = settleMs ?: when {
                _turboModeEnabled.value -> if (actNorm == "type") 15L else 30L
                actNorm == "type" -> 45L
                else -> 90L
            }
            delay(waitAfter)
            withContext(Dispatchers.Main) {
                session.webView?.url?.takeIf { it.isNotBlank() && it != "about:blank" }?.let {
                    session.url.value = it
                }
                session.webView?.title?.let { session.title.value = it }
                onSessionStateMutated(persist = true)
            }
            flushCookiesBestEffort()
            if (result.startsWith("ERR:")) error(result)

            val freshElementsSuffix = if (autoInspect) {
                val compactIdx = evalJsOnSession(session, buildReindexSummaryScript(maxElements = 40)).getOrNull()
                if (!compactIdx.isNullOrBlank()) "\n$compactIdx" else ""
            } else ""

            "[${session.id}] $result | URL: ${session.url.value}$freshElementsSuffix"
        }
    }

    /**
     * Executes up to [BATCH_STEP_LIMIT] browser steps back-to-back with sub-50ms polling and zero LLM round-trip overhead.
     * Supports jumping freely across multiple background tabs via per-step `tabId` / `newTab`!
     * Respects persistent shared Turbo state unless `turbo` is explicitly provided.
     */
    suspend fun executeBatch(
        steps: List<BrowserBatchStep>, turbo: Boolean? = null, stopOnError: Boolean = true,
        returnInspect: Boolean = true, returnMarkdown: Boolean = false, maxChars: Int = 8000,
        tabId: String? = null, screenshotFileResolver: ((String?) -> File)? = null,
        parallel: Boolean = false
    ): Result<BrowserBatchOutcome> = BrowserParallelWork.attempt {
        if (!parallel) return@attempt BrowserParallelWork.propagateCancellation(executeSequentialBatch(
            steps, turbo, stopOnError, returnInspect, returnMarkdown, maxChars, tabId, screenshotFileResolver
        )).getOrThrow()
        val lanes = BrowserParallelWork.lanes(steps, tabId ?: _activeAgentTabId.value)
        synchronized(tabsLock) {
            val missing = lanes.filter { it.tabId !in tabSessions }
            missing.forEach { lane ->
                require(lane.steps.first().value.action.trim().lowercase() in setOf("navigate", "open", "goto") ||
                    steps[lane.steps.first().index].newTab) { "Unknown tab '${lane.tabId}': its first action must open/navigate it." }
            }
            check(tabSessions.size + missing.size <= MAX_AGENT_TABS) { "At most $MAX_AGENT_TABS tabs total; reuse or close tabs explicitly. Nothing was opened." }
            editionAccess.requireCapacity(com.forgemind.app.license.WorkspaceCapacity.BROWSER_TABS, tabSessions.size, missing.size)
            missing.forEach { lane -> bumpTabSequenceFromId(lane.tabId); tabSessions[lane.tabId] = AgentTabSession(lane.tabId) }
            syncActiveAndTabListLocked(persist = true)
        }
        if (turbo != null) setTurboMode(turbo)
        val outputs = BrowserParallelWork.map(lanes) { lane ->
            lane.tabId to BrowserParallelWork.propagateCancellation(executeSequentialBatch(
                lane.steps.map { it.value }, null, stopOnError, returnInspect, returnMarkdown, maxChars,
                lane.tabId, screenshotFileResolver, lane.steps.map { it.index + 1 }, steps.size.coerceAtMost(BATCH_STEP_LIMIT)
            ))
        }
        val totalExec = outputs.sumOf { it.second.getOrNull()?.executedSteps ?: 0 }
        val totalOk = outputs.sumOf { it.second.getOrNull()?.succeededSteps ?: 0 }
        val totalFail = outputs.sumOf { it.second.getOrNull()?.failedSteps ?: 1 }
        val firstStop = outputs.mapNotNull { it.second.getOrNull()?.stoppedAtStep }.minOrNull()
        BrowserBatchOutcome(
            summaryText = buildString {
                appendLine("Parallel packet: ${lanes.size} tabs, ${steps.size.coerceAtMost(BATCH_STEP_LIMIT)} total steps. Order is preserved within each tab; stop_on_error applies per tab.")
                // Status inventory precedes verbose page excerpts, so no tab disappears in truncation.
                appendLine(BrowserParallelWork.overview(outputs.map { (id,out) ->
                    id to out.fold({ outcome -> "${if(outcome.hadError) "ERROR" else "OK"}: ${outcome.summaryText.lineSequence().drop(1).take(5).joinToString("; ")}" }, { "ERROR: ${it.message}" })
                }))
                outputs.forEach { (id,out) -> appendLine("\n=== TAB [$id] ===\n${out.fold({it.summaryText},{"ERROR: ${it.message}"})}") }
            }.trim(),
            capturedFiles = outputs.flatMap { it.second.getOrNull()?.capturedFiles.orEmpty() },
            hadError = outputs.any { it.second.isFailure || it.second.getOrNull()?.hadError == true },
            executedSteps = totalExec,
            succeededSteps = totalOk,
            failedSteps = totalFail,
            stoppedAtStep = firstStop
        )
    }

    private suspend fun executeSequentialBatch(
        steps: List<BrowserBatchStep>,
        turbo: Boolean? = null,
        stopOnError: Boolean = true,
        returnInspect: Boolean = true,
        returnMarkdown: Boolean = false,
        maxChars: Int = 8000,
        tabId: String? = null,
        screenshotFileResolver: ((String?) -> File)? = null,
        originalStepNumbers: List<Int>? = null,
        packetSize: Int = steps.size.coerceAtMost(BATCH_STEP_LIMIT)
    ): Result<BrowserBatchOutcome> = BrowserParallelWork.attempt {
        val bounded = steps.take(BATCH_STEP_LIMIT)
        if (bounded.isEmpty()) error("steps list is empty")

        if (turbo != null) {
            setTurboMode(turbo)
        }

        var currentBatchSession = resolveSessionForOp(tabId, createIfMissing = tabId != null)

        val hasScreenshotStep = bounded.any { it.action.trim().equals("screenshot", ignoreCase = true) }
        if (hasScreenshotStep) {
            activeScreenshotCaptures.incrementAndGet()
            applyImageGateToAllAgentWebViews()
        }

        val batchStart = System.currentTimeMillis()
        val stepLogs = mutableListOf<String>()
        val captured = mutableListOf<Pair<File, Boolean>>()
        var hadErr = false
        var executedCount = 0
        var succeededCount = 0
        var failedCount = 0
        var stoppedAt: Int? = null

        try {
            appendAction("Batch run: ${bounded.size} steps (⚡ Turbo=${_turboModeEnabled.value})")
            for ((i, step) in bounded.withIndex()) {
                coroutineContext.ensureActive()
                val stepOrdinal = originalStepNumbers?.get(i) ?: (i + 1)
                val stepNum = "[$stepOrdinal/$packetSize]"
                val actName = step.action.trim().lowercase()
                val tStep = System.currentTimeMillis()
                executedCount++

                if (actName == "switch_tab") {
                    val targetTid = step.tabId ?: step.value
                    val switchRes = runCatching {
                        val s = resolveSessionForOp(targetTid, createIfMissing = false, makeActive = true)
                        currentBatchSession = s
                        "switched to [${s.id}] (${s.url.value.ifBlank { "blank" }})"
                    }
                    val stepMs = System.currentTimeMillis() - tStep
                    switchRes.fold(
                        onSuccess = {
                            succeededCount++
                            stepLogs += "$stepNum OK switch_tab (${stepMs}ms): $it"
                        },
                        onFailure = { err ->
                            hadErr = true
                            failedCount++
                            if (stoppedAt == null) stoppedAt = stepOrdinal
                            stepLogs += "$stepNum ERR switch_tab (${stepMs}ms): ${err.message}"
                        }
                    )
                    if (hadErr && stopOnError) break
                    continue
                }

                val stepSessionRes = runCatching {
                    if (step.newTab || step.tabId != null) {
                        resolveSessionForOp(
                            tabId = step.tabId,
                            createIfMissing = actName in setOf("navigate", "open", "goto") || step.newTab,
                            newTab = step.newTab,
                            makeActive = false
                        ).also { currentBatchSession = it }
                    } else {
                        currentBatchSession
                    }
                }

                val session = stepSessionRes.getOrElse { err ->
                    hadErr = true
                    failedCount++
                    if (stoppedAt == null) stoppedAt = stepOrdinal
                    stepLogs += "$stepNum ERR $actName (0ms): ${err.message}"
                    if (stopOnError) break else continue
                }

                val stepRes: Result<String> = withSerializedAgentOp(session.opMutex) {
                    when (actName) {
                        "navigate", "open", "goto" -> {
                            val target = step.url ?: step.value
                            if (target.isNullOrBlank()) {
                                Result.failure(IllegalArgumentException("navigate requires url"))
                            } else {
                                navigateSessionUnlocked(
                                    session = session,
                                    rawUrl = target,
                                    enableAgentMode = false,
                                    waitFinishMs = step.timeoutMs ?: 12_000L
                                ).also {
                                    runCatching { evalJsOnSession(session, buildReindexSummaryScript(maxElements = 80)) }
                                }
                            }
                        }

                        "fill_form", "fill" -> {
                            val fieldsMap = step.fields.orEmpty()
                            if (fieldsMap.isEmpty()) {
                                Result.failure(IllegalArgumentException("fill_form requires non-empty fields object"))
                            } else {
                                ensureSessionHydrated(session)
                                val fieldsJson = buildJsonObject {
                                    fieldsMap.forEach { (k, v) -> put(k, JsonPrimitive(v)) }
                                }.toString()
                                val fillRes = evalJsOnSession(session, buildFillFormScript(fieldsJson)).mapCatching { out ->
                                    if (out.startsWith("ERR:")) error(out)
                                    out
                                }
                                if (fillRes.isSuccess && step.submit) {
                                    val submitRes = actSessionUnlocked(
                                        session = session,
                                        action = "press_enter",
                                        selector = step.selector,
                                        elementIndex = step.index,
                                        textMatch = step.text,
                                        autoInspect = false,
                                        settleMs = if (_turboModeEnabled.value) 35L else 70L
                                    )
                                    runCatching { evalJsOnSession(session, buildReindexSummaryScript(maxElements = 80)) }
                                    submitRes.map { "${fillRes.getOrThrow()} + submit ($it)" }
                                } else {
                                    fillRes
                                }
                            }
                        }

                        "wait_selector" -> {
                            val sel = step.selector ?: step.value
                            if (sel.isNullOrBlank()) {
                                Result.failure(IllegalArgumentException("wait_selector requires selector"))
                            } else {
                                ensureSessionHydrated(session)
                                pollDomCondition(
                                    session = session,
                                    timeoutMs = (step.timeoutMs ?: 5_000L).coerceIn(100L, 20_000L),
                                    description = "selector '$sel'",
                                    checkJs = buildCheckSelectorVisibleScript(JsonPrimitive(sel).toString())
                                ).also {
                                    runCatching { evalJsOnSession(session, buildReindexSummaryScript(maxElements = 80)) }
                                }
                            }
                        }

                        "wait_text" -> {
                            val needle = step.text ?: step.value
                            if (needle.isNullOrBlank()) {
                                Result.failure(IllegalArgumentException("wait_text requires text"))
                            } else {
                                ensureSessionHydrated(session)
                                pollDomCondition(
                                    session = session,
                                    timeoutMs = (step.timeoutMs ?: 5_000L).coerceIn(100L, 20_000L),
                                    description = "text '${needle.take(40)}'",
                                    checkJs = buildCheckTextPresentScript(JsonPrimitive(needle).toString())
                                ).also {
                                    runCatching { evalJsOnSession(session, buildReindexSummaryScript(maxElements = 80)) }
                                }
                            }
                        }

                        "wait" -> {
                            val ms = (step.timeoutMs ?: step.value?.toLongOrNull() ?: 250L).coerceIn(20L, 10_000L)
                            delay(ms)
                            Result.success("waited ${ms}ms")
                        }

                        "eval_js", "js" -> {
                            val code = step.script ?: step.value
                            if (code.isNullOrBlank()) {
                                Result.failure(IllegalArgumentException("eval_js requires script"))
                            } else {
                                ensureSessionHydrated(session)
                                evalAgentJsOnSession(session, code).map { it.take(4_000) }
                            }
                        }

                        "extract_markdown", "markdown" -> {
                            extractMarkdownSessionUnlocked(
                                session = session,
                                maxChars = maxChars.coerceIn(120, 35_000),
                                selector = step.selector,
                                includeInteractive = false,
                                recordAction = false
                            )
                        }

                        "inspect" -> {
                            inspectSessionUnlocked(
                                session = session,
                                maxTextChars = maxChars.coerceIn(120, 25_000),
                                recordAction = false
                            )
                        }

                        "screenshot" -> {
                            val resolver = screenshotFileResolver
                            if (resolver == null) {
                                Result.failure(IllegalStateException("Screenshot resolver unavailable"))
                            } else {
                                val targetFile = resolver(BrowserParallelWork.screenshotName(session.id, step.filename))
                                captureScreenshotSessionUnlocked(session, targetFile).map { saved ->
                                    captured += saved to step.attachToChat
                                    "screenshot saved: ${saved.name} (${saved.length()} bytes)"
                                }
                            }
                        }

                        "type" -> {
                            val typeRes = actSessionUnlocked(
                                session = session,
                                action = "type",
                                selector = step.selector,
                                elementIndex = step.index,
                                textMatch = step.text,
                                value = step.value,
                                autoInspect = false,
                                settleMs = if (_turboModeEnabled.value) 15L else 35L
                            )
                            if (typeRes.isSuccess && step.submit) {
                                val enterRes = actSessionUnlocked(
                                    session = session,
                                    action = "press_enter",
                                    selector = step.selector,
                                    elementIndex = step.index,
                                    textMatch = step.text,
                                    autoInspect = false,
                                    settleMs = if (_turboModeEnabled.value) 35L else 70L
                                )
                                runCatching { evalJsOnSession(session, buildReindexSummaryScript(maxElements = 80)) }
                                enterRes.map { "${typeRes.getOrThrow()} + submit ($it)" }
                            } else {
                                typeRes
                            }
                        }

                        else -> {
                            val r = actSessionUnlocked(
                                session = session,
                                action = actName,
                                selector = step.selector,
                                elementIndex = step.index,
                                textMatch = step.text,
                                value = step.value,
                                autoInspect = false,
                                settleMs = if (_turboModeEnabled.value) {
                                    if (actName == "click" || actName == "press_enter") 30L else 20L
                                } else {
                                    if (actName == "click" || actName == "press_enter") 75L else 45L
                                }
                            )
                            if (actName in setOf("click", "press_enter", "select", "reload", "back", "forward")) {
                                runCatching { evalJsOnSession(session, buildReindexSummaryScript(maxElements = 80)) }
                            }
                            r
                        }
                    }
                }

                coroutineContext.ensureActive()
                BrowserParallelWork.propagateCancellation(stepRes)
                val stepMs = System.currentTimeMillis() - tStep
                stepRes.fold(
                    onSuccess = { msg ->
                        succeededCount++
                        stepLogs += "$stepNum [${session.id}] OK $actName (${stepMs}ms): $msg"
                    },
                    onFailure = { err ->
                        hadErr = true
                        failedCount++
                        if (stoppedAt == null) stoppedAt = stepOrdinal
                        stepLogs += "$stepNum [${session.id}] ERR $actName (${stepMs}ms): ${err.message}"
                    }
                )
                if (hadErr && stopOnError) {
                    break
                }
            }

            val totalMs = System.currentTimeMillis() - batchStart
            val finalSession = currentBatchSession
            val summary = buildString {
                appendLine(
                    "Browser batch finished in ${totalMs}ms (${stepLogs.size}/${bounded.size} steps, " +
                        "⚡ Turbo=${if (_turboModeEnabled.value) "ON" else "off"}, finalTab=[${finalSession.id}]):"
                )
                stepLogs.forEach { appendLine(it) }
                if (returnMarkdown) {
                    val md = withSerializedAgentOp(finalSession.opMutex) {
                        extractMarkdownSessionUnlocked(
                            session = finalSession,
                            maxChars = maxChars.coerceIn(120, 35_000),
                            selector = null,
                            includeInteractive = returnInspect,
                            recordAction = false
                        ).let { BrowserParallelWork.propagateCancellation(it).getOrNull() }
                    }
                    if (!md.isNullOrBlank()) {
                        appendLine()
                        appendLine("=== LIVE PAGE MARKDOWN [${finalSession.id}] ===")
                        appendLine(md)
                    }
                } else if (returnInspect) {
                    val snap = withSerializedAgentOp(finalSession.opMutex) {
                        inspectSessionUnlocked(
                            session = finalSession,
                            maxTextChars = maxChars.coerceIn(120, 25_000),
                            recordAction = false
                        ).let { BrowserParallelWork.propagateCancellation(it).getOrNull() }
                    }
                    if (!snap.isNullOrBlank()) {
                        appendLine()
                        appendLine("=== LIVE PAGE INSPECT [${finalSession.id}] ===")
                        appendLine(snap)
                    }
                }
            }.trim()

            BrowserBatchOutcome(
                summaryText = summary,
                capturedFiles = captured,
                hadError = hadErr,
                executedSteps = executedCount,
                succeededSteps = succeededCount,
                failedSteps = failedCount,
                stoppedAtStep = if (hadErr && stopOnError) stoppedAt else null
            )
        } finally {
            if (hasScreenshotStep) {
                activeScreenshotCaptures.decrementAndGet()
                applyImageGateToAllAgentWebViews()
            }
            flushCookiesBestEffort()
        }
    }

    private suspend fun pollDomCondition(
        session: AgentTabSession,
        timeoutMs: Long,
        description: String,
        checkJs: String
    ): Result<String> = BrowserParallelWork.attempt {
        val deadline = System.currentTimeMillis() + timeoutMs
        val t0 = System.currentTimeMillis()
        while (System.currentTimeMillis() < deadline) {
            val matched = evalJsOnSession(session, checkJs).getOrNull()
            if (matched != null && matched.startsWith("FOUND:")) {
                val waited = System.currentTimeMillis() - t0
                return@attempt "matched $description in ${waited}ms (${matched.removePrefix("FOUND:")})"
            }
            delay(50L)
        }
        error("Timeout (${timeoutMs}ms) waiting for $description")
    }

    internal data class CredentialBrowserTarget(val tabId: String,val origin: String,val sessionToken: Any)

    internal suspend fun credentialTarget(tabId: String?): CredentialBrowserTarget {
        val session=resolveSessionForOp(tabId)
        return withSerializedAgentOp(session.opMutex) {
            ensureSessionHydrated(session)
            withContext(Dispatchers.Main) { CredentialBrowserTarget(session.id,CredentialPolicy.pageOrigin(ensureSessionWebViewOnMain(session).url.orEmpty()),session) }
        }
    }

    internal suspend fun fillCredential(target: CredentialBrowserTarget, selector: String, value: String, password: Boolean) {
        val session=resolveSessionForOp(target.tabId)
        check(session === target.sessionToken) { "Credential tab changed" }
        val origin=target.origin
        withSerializedAgentOp(session.opMutex) {
            ensureSessionHydrated(session)
            withContext(Dispatchers.Main) {
                val wv=ensureSessionWebViewOnMain(session)
                check(CredentialPolicy.pageOrigin(wv.url.orEmpty())==origin) { "Credential page changed" }
                CredentialPrivacy.protect(CredentialPrivacy.web(origin),value)
                CredentialPrivacy.protect(CredentialPrivacy.app(appContext.packageName),value)
                val script=CredentialBrowserScripts.fill(origin,selector,value,password)
                val result=evalJsOnSession(session,script,protectOutput=false).getOrThrow()
                check(result=="credential_filled") { "Credential field unavailable or page changed" }
            }
        }
    }

    private suspend fun evalAgentJsOnSession(session: AgentTabSession, script: String): Result<String> = BrowserParallelWork.attempt {
        val protected=evalJsOnSession(session,CredentialBrowserScripts.hasProtectedFields,protectOutput=false).getOrThrow()
        check(protected!="true") { "Arbitrary JavaScript is unavailable while credential fields are present; use normal browser actions" }
        evalJsOnSession(session,script).getOrThrow()
    }

    suspend fun evalJs(script: String, tabId: String? = null): Result<String> = BrowserParallelWork.attempt {
        val session = resolveSessionForOp(tabId)
        withSerializedAgentOp(session.opMutex) {
            ensureSessionHydrated(session)
            evalAgentJsOnSession(session, script).getOrThrow()
        }
    }

    private suspend fun evalJsOnSession(session: AgentTabSession, script: String, protectOutput: Boolean = true): Result<String> = BrowserParallelWork.attempt {
        withContext(Dispatchers.Main) {
            val wv = ensureSessionWebViewOnMain(session)
            layoutIfDetached(wv)
            val raw = withTimeoutOrNull(10_000L) {
                suspendCancellableCoroutine<String> { cont ->
                    wv.evaluateJavascript(script) { value ->
                        if (cont.isActive) cont.resume(value ?: "null")
                    }
                }
            } ?: error("evaluateJavascript timeout")
            val decoded=decodeJsResultString(raw)
            val origin=runCatching { CredentialPolicy.pageOrigin(wv.url.orEmpty()) }.getOrNull()
            if(origin==null || !protectOutput) decoded else CredentialPrivacy.observation(CredentialPrivacy.web(origin),decoded)
        }
    }

    suspend fun captureScreenshot(outFile: File, tabId: String? = null): Result<File> = BrowserParallelWork.attempt {
        val session = resolveSessionForOp(tabId)
        activeScreenshotCaptures.incrementAndGet()
        applyImageGateToAllAgentWebViews()
        try {
            withSerializedAgentOp(session.opMutex) {
                captureScreenshotSessionUnlocked(session, outFile).getOrThrow()
            }
        } finally {
            activeScreenshotCaptures.decrementAndGet()
            applyImageGateToAllAgentWebViews()
        }
    }

    private suspend fun captureScreenshotSessionUnlocked(session: AgentTabSession, outFile: File): Result<File> = BrowserParallelWork.attempt {
        ensureSessionHydrated(session)
        if (session.loadedWithBlockedImages && session.url.value.isNotBlank() && session.url.value != "about:blank") {
            val waiter = CompletableDeferred<String>()
            withContext(Dispatchers.Main) {
                val wv = ensureSessionWebViewOnMain(session)
                wv.settings.blockNetworkImage = false
                wv.settings.loadsImagesAutomatically = true
                session.loadedWithBlockedImages = false
                session.navGeneration.incrementAndGet()
                session.navStartedForGen = -1L
                session.isLoading.value = true
                session.progress.value = 0
                session.loadWaiter?.cancel()
                session.loadWaiter = waiter
                wv.reload()
            }
            withTimeoutOrNull(8_000L) { waiter.await() }
            withContext(Dispatchers.Main) {
                if (session.loadWaiter === waiter) session.loadWaiter = null
            }
        }
        appendAction("[${session.id}] Screenshot: ${outFile.name}")
        delay(60)
        withContext(Dispatchers.Main) {
            val wv = ensureSessionWebViewOnMain(session)
            wv.settings.blockNetworkImage = false
            wv.settings.loadsImagesAutomatically = true
            layoutIfDetached(wv)
            val generation=session.navGeneration.get()
            var captured:Bitmap?=null
            repeat(2) { attempt ->
                if(captured==null) try {
                    captured=BrowserScreenshotRenderer.capture(wv) { bitmap ->
                        if(session.webView!==wv || session.navGeneration.get()!=generation)
                            throw BrowserScreenshotException("BROWSER_SCREENSHOT_INTERRUPTED","The browser tab changed during capture; retry the screenshot.")
                        if(isSolidColorBitmap(bitmap)) {
                            val visible=evalJsOnSession(session,SCREENSHOT_VISIBLE_CONTENT_JS,protectOutput=false).getOrThrow().trim()=="true"
                            if(visible)throw BrowserScreenshotException("BROWSER_SCREENSHOT_EMPTY_FRAME",
                                "The page has visible content but its rendered frame is blank; no screenshot was saved.")
                        }
                        val protectedRects=runCatching {
                            Json.parseToJsonElement(evalJsOnSession(session,CredentialBrowserScripts.protectedRects,protectOutput=false).getOrThrow()).jsonArray
                        }.getOrElse {error("Could not verify screenshot credential masking")}
                        val canvas=Canvas(bitmap)
                        val paint=android.graphics.Paint().apply {color=Color.BLACK}
                        protectedRects.forEach {raw ->
                            val rect=raw.jsonArray.mapNotNull {it.jsonPrimitive.content.toFloatOrNull()}
                            if(rect.size>=5 && rect[4]>0f) {
                                val scale=bitmap.width/rect[4]
                                canvas.drawRect(rect[0]*scale,rect[1]*scale,rect[2]*scale,rect[3]*scale,paint)
                            }
                        }
                    }
                } catch(failure:BrowserScreenshotException) {
                    if(failure.code!="BROWSER_SCREENSHOT_EMPTY_FRAME" || attempt==1)throw failure
                    delay(160L)
                }
            }
            val bmp=checkNotNull(captured)
            try {
                outFile.parentFile?.mkdirs()
                FileOutputStream(outFile).use { fos ->
                    check(bmp.compress(Bitmap.CompressFormat.PNG, 100, fos)) {"Browser PNG encoding failed"}
                    fos.flush()
                }
            } finally {
                bmp.recycle()
            }
            outFile
        }
    }

    internal fun isSolidColorBitmap(bmp: Bitmap): Boolean {
        val w = bmp.width
        val h = bmp.height
        if (w <= 0 || h <= 0) return true
        val first=bmp.getPixel(0,0)
        val row=IntArray(w)
        for(y in 0 until h) {
            bmp.getPixels(row,0,w,0,y,w,1)
            if(row.any {it!=first})return false
        }
        return true
    }

    private fun layoutIfDetached(wv: WebView) {
        if (wv.width <= 0 || wv.height <= 0) {
            val wSpec = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)
            val hSpec = View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY)
            wv.measure(wSpec, hSpec)
            wv.layout(0, 0, 1080, 1920)
        }
    }

    // ---- Tab Preview Thumbnails (for compact square grid switcher) ----

    fun captureTabThumbnail(forAgent: Boolean, tabId: String? = null) {
        val target = if (forAgent) {
            synchronized(tabsLock) {
                val id = sanitizeTabId(tabId) ?: _activeAgentTabId.value
                tabSessions[id]
            }
        } else {
            synchronized(userTabsLock) {
                val id = sanitizeTabId(tabId) ?: _activeUserTabId.value
                userTabSessions[id]
            }
        } ?: return

        val url = target.url.value.trim()
        if (url.isBlank() || url == "about:blank") {
            removeTabThumbnail(forAgent, target.id)
            return
        }
        val wv = target.webView ?: return

        runOnMainBestEffort {
            runCatching {
                val curUrl = wv.url?.trim().orEmpty()
                if (curUrl.isBlank() || curUrl == "about:blank") return@runCatching
                layoutIfDetached(wv)
                val srcW = wv.width.coerceAtLeast(360)
                val srcH = wv.height.coerceAtLeast(360)
                val thumbSize = THUMBNAIL_SIZE_PX
                val scale = thumbSize.toFloat() / srcW.toFloat()
                val bmp = Bitmap.createBitmap(thumbSize, thumbSize, Bitmap.Config.RGB_565)
                val canvas = Canvas(bmp)
                canvas.drawColor(Color.WHITE)
                canvas.save()
                canvas.scale(scale, scale)
                val scrollX = wv.scrollX.toFloat().coerceAtLeast(0f)
                val scrollY = wv.scrollY.toFloat().coerceAtLeast(0f)
                // Capture visible viewport top-left square crop
                if (srcH > 0) {
                    canvas.translate(-scrollX, -scrollY)
                }
                wv.draw(canvas)
                canvas.restore()
                val key = tabThumbnailKey(forAgent, target.id)
                val stillExists = if (forAgent) {
                    synchronized(tabsLock) { tabSessions.containsKey(target.id) && tabSessions[target.id]?.url?.value?.isNotBlank() == true }
                } else {
                    synchronized(userTabsLock) { userTabSessions.containsKey(target.id) && userTabSessions[target.id]?.url?.value?.isNotBlank() == true }
                }
                if (stillExists) {
                    _tabThumbnails.update { it + (key to bmp) }
                } else {
                    bmp.recycle()
                }
            }
        }
    }

    private fun scheduleThumbnailCapture(forAgent: Boolean, tabId: String, delayMs: Long = 220L) {
        runCatching {
            val mainLooper = Looper.getMainLooper() ?: return
            Handler(mainLooper).postDelayed(
                { captureTabThumbnail(forAgent = forAgent, tabId = tabId) },
                delayMs
            )
        }
    }

    private fun removeTabThumbnail(forAgent: Boolean, tabId: String) {
        val key = tabThumbnailKey(forAgent, tabId)
        _tabThumbnails.update { cur -> if (cur.containsKey(key)) cur - key else cur }
    }

    // ---- Cookie Import / Export / Clear API (JSON & Netscape) ----

    private fun cookieMetaKey(domain: String, path: String, name: String): String =
        "${domain.trim().lowercase(Locale.ROOT)}|${path.trim().ifBlank { "/" }}|${name.trim()}"

    private fun restorePersistedCookieMeta() {
        val raw = runCatching { prefs?.getString(KEY_COOKIE_META_JSON, null) }.getOrNull() ?: return
        if (raw.isBlank()) return
        runCatching {
            val parsed = BrowserCookieCodec.parseCookies(raw, format = "json")
            synchronized(cookieMetaLock) {
                cookieMetaMap.clear()
                parsed.takeLast(MAX_COOKIE_META_ENTRIES).forEach { entry ->
                    cookieMetaMap[cookieMetaKey(entry.domain, entry.path, entry.name)] = entry
                }
            }
        }
    }

    private fun persistCookieMetaBestEffort() {
        val p = prefs ?: return
        val snapshot = synchronized(cookieMetaLock) {
            cookieMetaMap.values.toList().takeLast(MAX_COOKIE_META_ENTRIES)
        }
        runCatching {
            // Store structural metadata without duplicating secret values unnecessarily? Keep lightweight metadata only
            val metaOnly = snapshot.map { it.copy(value = "") }
            val json = BrowserCookieCodec.formatAsJson(metaOnly)
            p.edit().putString(KEY_COOKIE_META_JSON, json).apply()
        }
    }

    private fun recordCookieMeta(entries: List<BrowserCookieEntry>) {
        if (entries.isEmpty()) return
        synchronized(cookieMetaLock) {
            for (e in entries) {
                cookieMetaMap[cookieMetaKey(e.domain, e.path, e.name)] = e.copy(value = "")
            }
            while (cookieMetaMap.size > MAX_COOKIE_META_ENTRIES) {
                val firstKey = cookieMetaMap.keys.firstOrNull() ?: break
                cookieMetaMap.remove(firstKey)
            }
        }
        persistCookieMetaBestEffort()
    }

    private fun lookupCookieMeta(name: String, host: String): BrowserCookieEntry? {
        val cleanHost = host.trim().lowercase(Locale.ROOT)
        val cleanName = name.trim()
        return synchronized(cookieMetaLock) {
            cookieMetaMap.values.lastOrNull { entry ->
                if (!entry.name.equals(cleanName, ignoreCase = false)) return@lastOrNull false
                val d = entry.domain.trim().lowercase(Locale.ROOT)
                val bare = d.trimStart('.')
                cleanHost == bare || (d.startsWith(".") && cleanHost.endsWith(".$bare"))
            }
        }
    }

    private fun resolveTabUrlForCookies(
        forAgent: Boolean,
        tabId: String?,
        urlOverride: String?
    ): Pair<String?, String> {
        val overrideClean = urlOverride?.trim().orEmpty()
        val resolvedSession = if (forAgent) {
            synchronized(tabsLock) {
                val id = sanitizeTabId(tabId) ?: _activeAgentTabId.value
                tabSessions[id] ?: tabSessions[_activeAgentTabId.value]
            }
        } else {
            synchronized(userTabsLock) {
                val id = sanitizeTabId(tabId) ?: _activeUserTabId.value
                userTabSessions[id] ?: userTabSessions[_activeUserTabId.value]
            }
        }
        val tabUrl = resolvedSession?.url?.value?.trim().orEmpty()
        val rawTarget = when {
            overrideClean.isNotBlank() -> normalizeUrl(overrideClean)
            tabUrl.isNotBlank() && tabUrl != "about:blank" -> tabUrl
            else -> ""
        }
        return resolvedSession?.id to rawTarget
    }

    suspend fun exportCookies(
        forAgent: Boolean = true,
        tabId: String? = null,
        urlOverride: String? = null,
        format: String = "json"
    ): Result<CookieExportResult> = BrowserParallelWork.attempt {
        val (resolvedTabId, targetUrl) = resolveTabUrlForCookies(forAgent, tabId, urlOverride)
        if (targetUrl.isBlank()) {
            error("Tab [${resolvedTabId ?: "?"}] has no active URL. Navigate first or pass explicit 'url'.")
        }
        val host = BrowserCookieCodec.extractHost(targetUrl)
        if (host.isBlank()) {
            error("Cannot determine domain from URL: $targetUrl")
        }
        val secureDefault = BrowserCookieCodec.extractScheme(targetUrl) == "https"
        val rawHeader = withContext(Dispatchers.Main) {
            runCatching { CookieManager.getInstance().getCookie(targetUrl) }.getOrNull().orEmpty()
        }
        val entries = BrowserCookieCodec.parseRawCookieString(
            rawCookieHeader = rawHeader,
            domain = host,
            secureDefault = secureDefault,
            metadataLookup = { name, dom -> lookupCookieMeta(name, dom) }
        )
        val normFmt = when (format.trim().lowercase(Locale.ROOT)) {
            "netscape", "cookies.txt", "txt" -> "netscape"
            else -> "json"
        }
        val formatted = if (normFmt == "netscape") {
            BrowserCookieCodec.formatAsNetscape(entries)
        } else {
            BrowserCookieCodec.formatAsJson(entries)
        }
        if (forAgent) {
            appendAction("[${resolvedTabId ?: "cookies"}] Exported ${entries.size} cookies ($normFmt) for $host")
        }
        CookieExportResult(
            tabId = resolvedTabId,
            url = targetUrl,
            domain = host,
            format = normFmt,
            count = entries.size,
            data = formatted,
            sharedJarNote = "Android WebView shares one CookieManager store per domain across tabs in this app."
        )
    }

    suspend fun importCookies(
        rawData: String,
        forAgent: Boolean = true,
        tabId: String? = null,
        urlOverride: String? = null,
        format: String = "auto",
        reloadTab: Boolean = false
    ): Result<CookieImportResult> = BrowserParallelWork.attempt {
        val (resolvedTabId, fallbackUrl) = resolveTabUrlForCookies(forAgent, tabId, urlOverride)
        val parsed = BrowserCookieCodec.parseCookies(
            rawData = rawData,
            format = format,
            fallbackUrl = fallbackUrl.ifBlank { null }
        )
        if (parsed.isEmpty()) {
            error("No valid cookies parsed (supported: JSON array/object, Netscape cookies.txt, or Cookie header; provide 'url' if cookies omit domain).")
        }

        val domains = linkedSetOf<String>()
        withContext(Dispatchers.Main) {
            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            for (entry in parsed) {
                val target = BrowserCookieCodec.resolveTargetUrl(entry, fallbackUrl.ifBlank { null })
                val header = BrowserCookieCodec.toSetCookieHeader(entry)
                cm.setCookie(target, header)
                domains += entry.domain.trimStart('.').lowercase(Locale.ROOT)
            }
            cm.flush()
        }
        recordCookieMeta(parsed)

        var didReload = false
        if (reloadTab && fallbackUrl.isNotBlank()) {
            reload(forAgent = forAgent, waitFinishMs = 10_000L, tabId = resolvedTabId).onSuccess {
                didReload = true
            }
        }
        if (forAgent) {
            appendAction("[${resolvedTabId ?: "cookies"}] Imported ${parsed.size} cookies (${domains.joinToString(", ")})")
        }
        CookieImportResult(
            tabId = resolvedTabId,
            url = fallbackUrl,
            importedCount = parsed.size,
            domains = domains.toList(),
            reloaded = didReload
        )
    }

    suspend fun clearCookies(
        forAgent: Boolean = true,
        tabId: String? = null,
        urlOverride: String? = null,
        clearAllDomains: Boolean = false
    ): Result<String> = BrowserParallelWork.attempt {
        if (clearAllDomains) {
            withContext(Dispatchers.Main) {
                val cm = CookieManager.getInstance()
                suspendCancellableCoroutine<Unit> { cont ->
                    cm.removeAllCookies {
                        cm.flush()
                        if (cont.isActive) cont.resume(Unit)
                    }
                }
            }
            synchronized(cookieMetaLock) { cookieMetaMap.clear() }
            persistCookieMetaBestEffort()
            if (forAgent) appendAction("[cookies] Cleared all browser cookies")
            return@attempt "Cleared all cookies across all domains."
        }

        val (resolvedTabId, targetUrl) = resolveTabUrlForCookies(forAgent, tabId, urlOverride)
        if (targetUrl.isBlank()) {
            error("Tab [${resolvedTabId ?: "?"}] has no active URL. Pass 'url' or set all_domains=true.")
        }
        val host = BrowserCookieCodec.extractHost(targetUrl)
        val clearedCount = withContext(Dispatchers.Main) {
            val cm = CookieManager.getInstance()
            val raw = cm.getCookie(targetUrl).orEmpty()
            val names = raw.split(';')
                .map { it.trim().substringBefore('=').trim() }
                .filter { it.isNotEmpty() }
                .distinct()
            val scheme = BrowserCookieCodec.extractScheme(targetUrl)
            val baseHostUrl = "$scheme://$host/"
            val isHttps = scheme.equals("https", ignoreCase = true)
            val hostParts = host.split('.').filter { it.isNotBlank() }
            val parentDomains = buildList {
                if (hostParts.size >= 2) {
                    for (i in 0..(hostParts.size - 2)) {
                        add("." + hostParts.drop(i).joinToString("."))
                    }
                }
            }.distinct()
            for (name in names) {
                val meta = lookupCookieMeta(name, host)
                val path = meta?.path?.ifBlank { "/" } ?: "/"
                val needsSecure = isHttps || meta?.secure == true ||
                    name.startsWith("__Host-") || name.startsWith("__Secure-")
                val secureSuffix = if (needsSecure) "; Secure" else ""
                val hostOnly = name.startsWith("__Host-")
                cm.setCookie(baseHostUrl, "$name=; Path=$path; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT$secureSuffix")
                cm.setCookie(baseHostUrl, "$name=; Path=/; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT$secureSuffix")
                if (!hostOnly) {
                    for (dom in parentDomains) {
                        cm.setCookie(baseHostUrl, "$name=; Domain=$dom; Path=$path; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT$secureSuffix")
                        cm.setCookie(baseHostUrl, "$name=; Domain=$dom; Path=/; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT$secureSuffix")
                    }
                }
            }
            cm.flush()
            names.size
        }
        synchronized(cookieMetaLock) {
            val it = cookieMetaMap.entries.iterator()
            while (it.hasNext()) {
                val bare = it.next().value.domain.trim().trimStart('.').lowercase(Locale.ROOT)
                if (host == bare || host.endsWith(".$bare")) it.remove()
            }
        }
        persistCookieMetaBestEffort()
        if (forAgent) appendAction("[${resolvedTabId ?: "cookies"}] Cleared $clearedCount cookies for $host")
        "Cleared $clearedCount cookie(s) for $host."
    }

    private fun appendAction(msg: String) {
        val safe=CredentialPrivacy.redactEverywhere(msg)
        _lastActionBanner.value = safe
        val stamped = "[${synchronized(timeFmt) { timeFmt.format(Date()) }}] $safe"
        _actionLog.update { (it + stamped).takeLast(140) }
    }

    fun currentTabOrigin(tabId: String? = null): String {
        val url = synchronized(tabsLock) {
            val targetId = tabId?.trim()?.takeIf { it.isNotEmpty() } ?: _activeAgentTabId.value
            tabSessions[targetId]?.url?.value ?: _currentUrl.value
        }
        return normalizeOrigin(url)
    }

    companion object {
        const val MAX_AGENT_TABS = BrowserParallelWork.TAB_LIMIT
        const val BATCH_STEP_LIMIT = BrowserParallelWork.STEP_LIMIT
        const val MAX_USER_TABS = 24
        const val MAX_NETWORK_LOG_PER_TAB = 250

        fun normalizeOrigin(rawUrl: String?): String {
            val clean = rawUrl?.trim().orEmpty()
            if (clean.isEmpty()) return "about:blank"
            if (clean.equals("about:blank", ignoreCase = true)) return "about:blank"
            return runCatching {
                val uri = java.net.URI(clean)
                val scheme = uri.scheme?.lowercase() ?: return@runCatching clean.lowercase().trimEnd('/')
                val host = uri.host?.lowercase() ?: return@runCatching clean.lowercase().trimEnd('/')
                val port = uri.port
                val defaultPort = (scheme == "http" && port == 80) || (scheme == "https" && port == 443)
                if (port > 0 && !defaultPort) "$scheme://$host:$port" else "$scheme://$host"
            }.getOrDefault(clean.lowercase().trimEnd('/'))
        }

        fun formatNetworkEntries(
            entries: List<BrowserNetworkEntry>,
            tabLabel: String,
            filter: String? = null,
            limit: Int = 60,
            onlyErrorsOrBlocked: Boolean = false,
            cleared: Boolean = false
        ): String {
            val safeLimit = limit.coerceIn(1, 200)
            val needle = filter?.trim()?.takeIf { it.isNotEmpty() }
            val filtered = entries.filter { e ->
                val matchesErr = !onlyErrorsOrBlocked || e.blockedByTurbo || e.error != null || (e.statusCode != null && e.statusCode >= 400)
                val matchesText = needle == null ||
                    e.url.contains(needle, ignoreCase = true) ||
                    e.method.contains(needle, ignoreCase = true) ||
                    (e.error?.contains(needle, ignoreCase = true) == true)
                matchesErr && matchesText
            }
            val shown = filtered.takeLast(safeLimit)
            val blockedCount = entries.count { it.blockedByTurbo }
            val errorCount = entries.count { it.error != null || (it.statusCode != null && it.statusCode >= 400) }
            if (shown.isEmpty()) {
                val clearedNote = if (cleared) " (buffer cleared)" else ""
                return "Agent Browser [$tabLabel] network log has no matching entries (total captured=${entries.size}, blockedByTurbo=$blockedCount, errors=$errorCount)$clearedNote."
            }
            val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
            return buildString {
                appendLine(
                    "Agent Browser [$tabLabel] network log: showing ${shown.size}/${filtered.size} matching " +
                        "(total=${entries.size}, blockedByTurbo=$blockedCount, errors=$errorCount)" +
                        (if (cleared) " [cleared]" else "") + ":"
                )
                shown.forEach { e ->
                    val flags = buildList {
                        if (e.isMainFrame) add("MAIN")
                        if (e.blockedByTurbo) add("TURBO_BLOCKED")
                        if (e.statusCode != null) add("HTTP_${e.statusCode}")
                        if (!e.error.isNullOrBlank()) add(e.error.take(60))
                    }.joinToString(",")
                    val tag = if (flags.isNotEmpty()) " [$flags]" else ""
                    appendLine("- ${fmt.format(Date(e.timestampMs))} ${e.method}$tag ${e.url.take(260)}")
                }
            }.trimEnd()
        }
        private const val THUMBNAIL_SIZE_PX = 280
        private const val MAX_COOKIE_META_ENTRIES = 500

        private const val PREFS_NAME = "forgemind_browser_state"
        private const val KEY_AGENT_MODE = "agent_mode_enabled"
        private const val KEY_TURBO_MODE = "turbo_mode_enabled"
        private const val KEY_LAST_AGENT_URL = "last_agent_url"
        private const val KEY_AGENT_TABS_JSON = "agent_tabs_json"
        private const val KEY_ACTIVE_AGENT_TAB = "active_agent_tab_id"
        private const val KEY_USER_TABS_JSON = "user_tabs_json"
        private const val KEY_ACTIVE_USER_TAB = "active_user_tab_id"
        private const val KEY_COOKIE_META_JSON = "browser_cookie_meta_json"

        fun tabThumbnailKey(forAgent: Boolean, tabId: String): String =
            "${if (forAgent) "agent" else "user"}:$tabId"

        internal fun extractIntentFallbackUrl(intentUri: String): String? {
            val marker = "S.browser_fallback_url="
            val idx = intentUri.indexOf(marker)
            if (idx < 0) return null
            val raw = intentUri.substring(idx + marker.length).substringBefore(';')
            if (raw.isBlank()) return null
            val decoded = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrNull()?.trim().orEmpty()
            return decoded.takeIf { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) }
        }

        /**
         * Detects when a page is gated by a human verification / anti-bot screen so the agent can
         * politely hand off to the user in the visible Agent Live tab instead of stalling or retrying.
         */
        fun detectHumanVerificationGate(
            url: String,
            title: String,
            bodySample: String,
            bodyLength: Int = bodySample.length
        ): String? {
            val lowerTitle = title.trim().lowercase(Locale.ROOT)
            val lowerBody = bodySample.trim().lowercase(Locale.ROOT)
            val lowerUrl = url.trim().lowercase(Locale.ROOT)
            val compactPage = bodyLength < 2200

            val titleSignals = listOf(
                "just a moment" to "Cloudflare / browser check",
                "attention required" to "Security check",
                "checking your browser" to "Browser verification",
                "one moment, please" to "Security check",
                "ddos-guard" to "DDoS-Guard verification",
                "verify you are human" to "Human verification",
                "human verification" to "Human verification",
                "robot check" to "Robot check",
                "are you a robot" to "CAPTCHA check",
                "подтвердите, что вы человек" to "Проверка человека",
                "вы не робот" to "Проверка капчи"
            )
            for ((needle, label) in titleSignals) {
                if (lowerTitle.contains(needle)) return label
            }
            if (lowerUrl.contains("/cdn-cgi/challenge") || lowerUrl.contains("__cf_chl")) {
                return "Cloudflare verification"
            }
            if (compactPage) {
                val bodySignals = listOf(
                    "verify you are human" to "Human verification",
                    "verifying you are human" to "Human verification",
                    "checking if the site connection is secure" to "Cloudflare security check",
                    "enable javascript and cookies to continue" to "Browser security gate",
                    "please stand by, while we are checking your browser" to "Browser verification",
                    "подтвердите, что вы человек" to "Проверка человека",
                    "подтвердите, что вы не робот" to "Проверка капчи",
                    "i'm not a robot" to "CAPTCHA check",
                    "turnstile" to "Turnstile verification",
                    "hcaptcha" to "hCaptcha verification",
                    "recaptcha" to "reCAPTCHA verification"
                )
                for ((needle, label) in bodySignals) {
                    if (lowerBody.contains(needle)) return label
                }
            }
            return null
        }

        fun formatHumanActionPrompt(tabId: String, url: String, reason: String): String =
            "[HUMAN_ACTION_REQUIRED]\n" +
                "Tab [$tabId] reached a human verification gate ($reason) on $url.\n" +
                "Do NOT attempt to bypass, click through, or wait out this verification automatically.\n" +
                "Ask the user to tap \"Open tab\" (or open Browser -> Agent Live -> tab [$tabId]) to complete it manually, " +
                "or check official RSS/Atom/JSON feeds via web_scrape, or import an authenticated session via browser_agent_cookies."

        private val TAB_ID_CLEAN_REGEX = Regex("[^A-Za-z0-9_-]")

        private val TURBO_BLOCKED_HOST_SNIPPETS = listOf(
            "google-analytics.com",
            "googletagmanager.com",
            "doubleclick.net",
            "googlesyndication.com",
            "googleadservices.com",
            "adservice.google.",
            "mc.yandex.ru",
            "yandex.ru/ads",
            "connect.facebook.net",
            "hotjar.com",
            "clarity.ms",
            "criteo.com",
            "criteo.net",
            "taboola.com",
            "outbrain.com",
            "pubmatic.com",
            "rubiconproject.com",
            "openx.net",
            "adnxs.com",
            "amazon-adsystem.com",
            "adsafeprotected.com",
            "doubleverify.com",
            "scorecardresearch.com",
            "quantserve.com",
            "permutive.com",
            "sourcepoint.mgr.",
            "privacy-mgmt.com",
            "tinypass.com",
            "ophan.co.uk",
            "chartbeat.com",
            "optimizely.com",
            "segment.io",
            "amplitude.com",
            "mixpanel.com",
            "sentry.io",
            "bugsnag.com",
            "nr-data.net",
            "newrelic.com"
        )

        private const val TURBO_EARLY_DOM_CHECK_JS = """
            (function(){
              try {
                if (!location.href || location.href === 'about:blank') return '0';
                var rs = document.readyState;
                if (rs === 'complete') return '1';
                if (rs !== 'interactive') return '0';
                if (document.querySelector('meta[http-equiv="refresh" i]')) return '0';
                var b = document.body;
                if (!b) return '0';
                var len = (b.innerText || '').trim().length;
                return len >= 420 ? '1' : '0';
              } catch (_) { return '0'; }
            })();
        """

        private const val TURBO_DISABLE_ANIMATIONS_JS = """
            (function(){
              try {
                if (!document.getElementById('fm-turbo-style')) {
                  var st = document.createElement('style');
                  st.id = 'fm-turbo-style';
                  st.textContent = '*,*::before,*::after{transition-duration:0s!important;animation-duration:0s!important;scroll-behavior:auto!important;}';
                  (document.head || document.documentElement).appendChild(st);
                }
              } catch (_) {}
            })();
        """

        private val wholeDocumentDrawEnabled = AtomicBoolean(false)

        fun sanitizeTabId(raw: String?): String? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val cleaned = TAB_ID_CLEAN_REGEX.replace(trimmed, "_").trim('_').take(24)
            return cleaned.ifEmpty { null }
        }

        internal fun shouldBlockInTurboMode(url: String, blockImagesAndMedia: Boolean): Boolean {
            if (url.isBlank()) return false
            val lower = url.trim().lowercase(Locale.ROOT)
            val parsedUri = runCatching { java.net.URI(lower) }.getOrNull()
            val host = parsedUri?.host?.lowercase(Locale.ROOT)
                ?: lower.substringAfter("://", lower).substringBefore('/').substringBefore('?').substringBefore('#').substringBefore(':')
            val path = (parsedUri?.rawPath ?: lower.substringAfter("://", lower).substringAfter('/', "").let { if (it.isEmpty()) "/" else "/$it" })
                .substringBefore('?')
                .substringBefore('#')
                .lowercase(Locale.ROOT)
            if (host.isNotBlank() && TURBO_BLOCKED_HOST_SNIPPETS.any { snippet ->
                when {
                    snippet.contains('/') -> {
                        val sHost = snippet.substringBefore('/')
                        val sPath = "/" + snippet.substringAfter('/')
                        (host == sHost || host.endsWith(".$sHost")) &&
                            (path == sPath || path.startsWith("$sPath/") || path.startsWith(sPath))
                    }
                    snippet.endsWith('.') -> host.startsWith(snippet) || host.contains(".$snippet")
                    else -> host == snippet || host.endsWith(".$snippet")
                }
            }) {
                return true
            }
            if (blockImagesAndMedia) {
                val pathPart = lower.substringBefore('?').substringBefore('#')
                if (pathPart.endsWith(".woff2") || pathPart.endsWith(".woff") ||
                    pathPart.endsWith(".ttf") || pathPart.endsWith(".otf") ||
                    pathPart.endsWith(".eot") || pathPart.endsWith(".mp4") ||
                    pathPart.endsWith(".webm") || pathPart.endsWith(".mov") ||
                    pathPart.endsWith(".mp3") || pathPart.endsWith(".wav") ||
                    pathPart.endsWith(".ogg") || pathPart.endsWith(".gif")
                ) {
                    return true
                }
            }
            return false
        }

        // Inspect geometry only; no text, field values, credentials or screenshots leave the page in this probe.
        private val SCREENSHOT_VISIBLE_CONTENT_JS = """
            (function(){
              if(!document.body)return false;
              var w=innerWidth,h=innerHeight;
              function onscreen(r){return r.width>0&&r.height>0&&r.right>0&&r.bottom>0&&r.left<w&&r.top<h;}
              var walker=document.createTreeWalker(document.body,NodeFilter.SHOW_TEXT),n,count=0;
              while((n=walker.nextNode())&&count++<500){
                if(!(n.textContent||'').trim())continue;
                var p=n.parentElement,s=p&&getComputedStyle(p);
                if(!s||s.visibility==='hidden'||s.display==='none'||s.opacity==='0')continue;
                var range=document.createRange();range.selectNodeContents(n);
                var rects=range.getClientRects();
                for(var i=0;i<rects.length;i++)if(onscreen(rects[i]))return true;
              }
              var media=document.querySelectorAll('img,canvas,svg,video');
              for(var j=0;j<media.length;j++)if(onscreen(media[j].getBoundingClientRect()))return true;
              return false;
            })()
        """.trimIndent()

        internal fun ensureSlowWholeDocumentDraw() {
            if (wholeDocumentDrawEnabled.compareAndSet(false, true)) {
                runCatching { WebView.enableSlowWholeDocumentDraw() }
            }
        }

        internal suspend fun <T> withSerializedAgentOp(mutex: Mutex, block: suspend () -> T): T =
            mutex.withLock { block() }

        internal fun buildReindexSummaryScript(maxElements: Int = 50): String = """
            (function() {
              try {
                var stale = document.querySelectorAll('[data-fm-agent-idx]');
                for (var s = 0; s < stale.length; s++) stale[s].removeAttribute('data-fm-agent-idx');
                var els = Array.prototype.slice.call(
                  document.querySelectorAll('a,button,input,textarea,select,[role="button"],[onclick],[contenteditable="true"]')
                );
                var visible = [];
                for (var i = 0; i < els.length && visible.length < 80; i++) {
                  var el = els[i];
                  var r = el.getBoundingClientRect();
                  var st = window.getComputedStyle(el);
                  if (st.display === 'none' || st.visibility === 'hidden' || (r.width === 0 && r.height === 0)) continue;
                  var idx = visible.length;
                  el.setAttribute('data-fm-agent-idx', String(idx));
                  if (visible.length < ${maxElements.coerceIn(10, 80)}) {
                    var tag = el.tagName.toLowerCase();
                    var isPriv = ((el.type || '').toLowerCase() === 'password') || (el.hasAttribute && el.hasAttribute('data-fm-private'));
                    var safeVal = isPriv ? '' : (el.value || '');
                    var txt = (el.innerText || safeVal || el.getAttribute('aria-label') || el.getAttribute('placeholder') || el.getAttribute('title') || '').replace(/\s+/g, ' ').trim().slice(0, 50);
                    var id = el.id ? '#' + el.id : '';
                    visible.push('[' + idx + '] <' + tag + id + '> ' + (txt ? '"' + txt + '"' : ''));
                  } else {
                    visible.push('');
                  }
                }
                var shown = visible.filter(function(x){ return x.length > 0; });
                return 'Updated elements (' + visible.length + '): ' + shown.join(' | ');
              } catch (e) {
                return '';
              }
            })();
        """.trimIndent()

        internal fun buildInspectScript(maxTextChars: Int): String {
            val budget = maxTextChars.coerceIn(120, 25_000)
            val maxInteractive = if (budget < 1200) (budget / 45).coerceIn(5, 80) else 80
            return """
            (function() {
              try {
                var budget = $budget;
                var maxEls = $maxInteractive;
                var stale = document.querySelectorAll('[data-fm-agent-idx]');
                for (var s = 0; s < stale.length; s++) {
                  stale[s].removeAttribute('data-fm-agent-idx');
                }
                var els = Array.prototype.slice.call(
                  document.querySelectorAll('a,button,input,textarea,select,[role="button"],[onclick],[contenteditable="true"]')
                );
                var visible = [];
                for (var i = 0; i < els.length && visible.length < maxEls; i++) {
                  var el = els[i];
                  var r = el.getBoundingClientRect();
                  var st = window.getComputedStyle(el);
                  if (st.display === 'none' || st.visibility === 'hidden' || (r.width === 0 && r.height === 0)) continue;
                  var idx = visible.length;
                  el.setAttribute('data-fm-agent-idx', String(idx));
                  var tag = el.tagName.toLowerCase();
                  var isPriv = ((el.type || '').toLowerCase() === 'password') || (el.hasAttribute && el.hasAttribute('data-fm-private'));
                  var safeVal = isPriv ? '' : (el.value || '');
                  var txt = (el.innerText || safeVal || el.getAttribute('aria-label') || el.getAttribute('placeholder') || el.getAttribute('title') || '').replace(/\s+/g, ' ').trim().slice(0, 70);
                  var type = el.getAttribute('type') || '';
                  var href = el.getAttribute('href') || '';
                  var id = el.id ? '#' + el.id : '';
                  visible.push('[' + idx + '] <' + tag + id + (type ? ':' + type : '') + '> ' + (txt ? '"' + txt + '"' : '') + (href ? ' -> ' + href.slice(0, 60) : ''));
                }
                var fullBody = ((document.body ? document.body.innerText : '') || '').replace(/\n{3,}/g, '\n\n').trim();
                var totalCount = visible.length;
                var res = {
                  url: location.href,
                  title: (document.title || '').slice(0, budget < 360 ? 45 : 120),
                  scrollY: Math.round(window.scrollY || 0),
                  scrollHeight: Math.round((document.documentElement && document.documentElement.scrollHeight) || 0),
                  viewportH: Math.round(window.innerHeight || 0),
                  totalElements: totalCount,
                  elements: visible,
                  text: fullBody
                };
                var fullJson = JSON.stringify(res);
                if (fullJson.length <= budget) return fullJson;

                res.elements = [];
                res.text = '';
                var truncSample = 'shown 0/' + totalCount + ' elements (max_chars=' + budget + ')';
                res.truncated = truncSample;
                var baseOverhead = JSON.stringify(res).length;
                var avail = Math.max(0, budget - baseOverhead);
                var textSliceLen = Math.min(fullBody.length, Math.max(0, Math.floor(avail * 0.42)));
                var candidateText = textSliceLen > 0 ? fullBody.slice(0, textSliceLen) : '';
                while (candidateText.length > 0 && JSON.stringify(candidateText).length - 2 > Math.floor(avail * 0.48)) {
                  candidateText = candidateText.slice(0, Math.max(0, candidateText.length - 8));
                }
                res.text = candidateText;
                var remForEls = Math.max(0, budget - JSON.stringify(res).length);
                var kept = [];
                var usedEl = 0;
                for (var k = 0; k < totalCount; k++) {
                  var itemCost = JSON.stringify(visible[k]).length + (kept.length > 0 ? 1 : 0);
                  if (usedEl + itemCost > remForEls) break;
                  kept.push(visible[k]);
                  usedEl += itemCost;
                }
                res.elements = kept;
                if (kept.length < totalCount || res.text.length < fullBody.length) {
                  res.truncated = 'shown ' + kept.length + '/' + totalCount + ' elements (max_chars=' + budget + ')';
                } else {
                  delete res.truncated;
                }
                return JSON.stringify(res);
              } catch (e) {
                return JSON.stringify({ error: String(e) });
              }
            })();
            """.trimIndent()
        }

        internal fun buildMarkdownExtractScript(
            maxChars: Int,
            selectorJsonLiteral: String,
            includeInteractive: Boolean
        ): String {
            val budget = maxChars.coerceIn(120, 45_000)
            val maxInteractive = if (budget < 1200) (budget / 45).coerceIn(5, 80) else 80
            return """
            (function(sel, withInteractive) {
              try {
                var budget = $budget;
                var maxEls = $maxInteractive;
                function isVis(el) {
                  if (!el || el.nodeType !== 1) return true;
                  var st = window.getComputedStyle(el);
                  if (st.display === 'none' || st.visibility === 'hidden') return false;
                  return true;
                }
                var stale = document.querySelectorAll('[data-fm-agent-idx]');
                for (var s = 0; s < stale.length; s++) stale[s].removeAttribute('data-fm-agent-idx');
                var interactive = [];
                if (withInteractive) {
                  var els = document.querySelectorAll('a,button,input,textarea,select,[role="button"],[onclick],[contenteditable="true"]');
                  for (var i = 0; i < els.length && interactive.length < maxEls; i++) {
                    var c = els[i];
                    var r = c.getBoundingClientRect();
                    if (!isVis(c) || (r.width === 0 && r.height === 0)) continue;
                    var idx = interactive.length;
                    c.setAttribute('data-fm-agent-idx', String(idx));
                    var tg = c.tagName.toLowerCase();
                    var isPrivC = ((c.type || '').toLowerCase() === 'password') || (c.hasAttribute && c.hasAttribute('data-fm-private'));
                    var safeValC = isPrivC ? '' : (c.value || '');
                    var lb = (c.innerText || safeValC || c.getAttribute('aria-label') || c.getAttribute('placeholder') || '').replace(/\s+/g, ' ').trim().slice(0, 65);
                    var id = c.id ? '#' + c.id : '';
                    interactive.push('[' + idx + '] <' + tg + id + '> ' + (lb ? '"' + lb + '"' : ''));
                  }
                }
                function inlineMd(node) {
                  if (!node) return '';
                  if (node.nodeType === 3) return (node.nodeValue || '').replace(/[\t\r\n ]+/g, ' ');
                  if (node.nodeType !== 1 || !isVis(node)) return '';
                  var t = node.tagName.toLowerCase();
                  if (t === 'script' || t === 'style' || t === 'svg' || t === 'noscript') return '';
                  if (t === 'br') return '\n';
                  if (t === 'input' || t === 'textarea' || t === 'select') {
                    var ix = node.getAttribute('data-fm-agent-idx');
                    var idStr = node.id ? '#' + node.id : '';
                    var isPrivN = ((node.type || '').toLowerCase() === 'password') || (node.hasAttribute && node.hasAttribute('data-fm-private'));
                    var v = ((isPrivN ? '' : (node.value || '')) || node.getAttribute('placeholder') || '').slice(0, 60);
                    return '[' + (ix !== null ? ix + ':' : '') + t + idStr + '="' + v + '"]';
                  }
                  var inner = '';
                  for (var k = 0; k < node.childNodes.length; k++) inner += inlineMd(node.childNodes[k]);
                  inner = inner.trim();
                  if (t === 'code') return inner ? '`' + inner + '`' : '';
                  if (t === 'strong' || t === 'b') return inner ? '**' + inner + '**' : '';
                  if (t === 'em' || t === 'i') return inner ? '*' + inner + '*' : '';
                  if (t === 'a') {
                    var href = node.href || node.getAttribute('href') || '';
                    if (href && href.indexOf('javascript:') !== 0) return '[' + (inner || href) + '](' + href + ')';
                    return inner;
                  }
                  if (t === 'button') {
                    var bix = node.getAttribute('data-fm-agent-idx');
                    return '[' + (bix !== null ? bix + ':' : '') + 'button "' + inner + '"]';
                  }
                  return inner ? inner + ' ' : '';
                }
                var blockSet = {div:1,section:1,article:1,main:1,header:1,footer:1,aside:1,nav:1,p:1,h1:1,h2:1,h3:1,h4:1,h5:1,h6:1,ul:1,ol:1,li:1,pre:1,blockquote:1,table:1,hr:1};
                function blockMd(el, depth) {
                  if (!el || !isVis(el)) return '';
                  var out = '', inBuf = '';
                  function flush() {
                    var s = inBuf.replace(/ {2,}/g, ' ').trim();
                    if (s) out += s + '\n\n';
                    inBuf = '';
                  }
                  for (var i = 0; i < el.childNodes.length; i++) {
                    var ch = el.childNodes[i];
                    if (ch.nodeType === 3) {
                      inBuf += (ch.nodeValue || '').replace(/[\t\r\n ]+/g, ' ');
                      continue;
                    }
                    if (ch.nodeType !== 1 || !isVis(ch)) continue;
                    var tg = ch.tagName.toLowerCase();
                    if (tg === 'script' || tg === 'style' || tg === 'svg' || tg === 'noscript') continue;
                    if (!blockSet[tg]) {
                      inBuf += inlineMd(ch);
                      continue;
                    }
                    flush();
                    if (/^h[1-6]$/.test(tg)) {
                      var lvl = parseInt(tg.charAt(1), 10);
                      var ht = inlineMd(ch).trim();
                      if (ht) out += '\n' + '#'.repeat(lvl) + ' ' + ht + '\n\n';
                    } else if (tg === 'p') {
                      var pt = inlineMd(ch).trim();
                      if (pt) out += pt + '\n\n';
                    } else if (tg === 'pre') {
                      var cd = (ch.innerText || ch.textContent || '').replace(/\s+$/, '');
                      if (cd) out += '\n```\n' + cd + '\n```\n\n';
                    } else if (tg === 'ul' || tg === 'ol') {
                      var ord = tg === 'ol', n = 1, pad = '  '.repeat(depth || 0);
                      for (var j = 0; j < ch.children.length; j++) {
                        var li = ch.children[j];
                        if (!li || li.tagName.toLowerCase() !== 'li' || !isVis(li)) continue;
                        var lt = inlineMd(li).trim();
                        if (lt) out += pad + (ord ? (n++) + '. ' : '- ') + lt + '\n';
                      }
                      out += '\n';
                    } else if (tg === 'table') {
                      var rows = ch.querySelectorAll('tr');
                      for (var r = 0; r < rows.length; r++) {
                        var cells = rows[r].querySelectorAll('th,td'), vals = [];
                        for (var cIdx = 0; cIdx < cells.length; cIdx++) {
                          vals.push(inlineMd(cells[cIdx]).replace(/\n/g, ' ').replace(/\|/g, '\\|').trim());
                        }
                        if (vals.length) {
                          out += '| ' + vals.join(' | ') + ' |\n';
                          if (r === 0) out += '| ' + vals.map(function(){return '---';}).join(' | ') + ' |\n';
                        }
                      }
                      out += '\n';
                    } else if (tg === 'blockquote') {
                      var qt = blockMd(ch, depth).trim();
                      if (qt) out += '> ' + qt.replace(/\n/g, '\n> ') + '\n\n';
                    } else if (tg === 'hr') {
                      out += '\n---\n\n';
                    } else {
                      out += blockMd(ch, depth || 0);
                    }
                  }
                  flush();
                  return out;
                }
                var root = sel ? document.querySelector(sel) : (document.querySelector('main,article,[role="main"]') || document.body);
                if (!root) return 'ERR: Selector not found: ' + sel;
                var rawMd = ('# ' + (document.title || location.href) + '\nURL: ' + location.href + '\n\n' + blockMd(root, 0))
                  .replace(/\n{3,}/g, '\n\n').trim();
                var totalEl = interactive.length;
                if (!withInteractive || totalEl === 0) {
                  if (rawMd.length <= budget) return rawMd;
                  var plainSuffix = '\n… [truncated at ' + budget + ' chars]';
                  return rawMd.slice(0, Math.max(20, budget - plainSuffix.length)) + plainSuffix;
                }
                var fullInterHeader = '\n\n---\n### Interactive Elements (' + totalEl + ')\n';
                var fullCombined = rawMd + fullInterHeader + interactive.join('\n');
                if (fullCombined.length <= budget) return fullCombined;

                var mdCap = Math.min(rawMd.length, Math.max(60, Math.floor(budget * 0.54)));
                var mdPart = rawMd.length > mdCap ? (rawMd.slice(0, Math.max(30, mdCap - 1)) + '…') : rawMd;
                var rem = budget - mdPart.length;
                var secPrefix = '\n\n---\n### Interactive Elements (';
                if (rem < secPrefix.length + 28) {
                  var compactTail = '\n[Interactive Elements: 0/' + totalEl + ' shown, max_chars=' + budget + ']';
                  var tightMd = rawMd.slice(0, Math.max(20, budget - compactTail.length - 1)) + '…';
                  return (tightMd + compactTail).slice(0, budget);
                }
                var reserveTail = 44;
                var usedChars = secPrefix.length + 12 + reserveTail;
                var keptEl = [];
                for (var m = 0; m < totalEl; m++) {
                  var lineCost = interactive[m].length + (keptEl.length > 0 ? 1 : 0);
                  if (usedChars + lineCost > rem) break;
                  keptEl.push(interactive[m]);
                  usedChars += lineCost;
                }
                var headerStr = secPrefix + keptEl.length + '/' + totalEl + ')\n';
                var moreNote = keptEl.length < totalEl ? ((keptEl.length > 0 ? '\n' : '') + '… (+' + (totalEl - keptEl.length) + ' more, raise max_chars)') : '';
                var combined = mdPart + headerStr + keptEl.join('\n') + moreNote;
                return combined.length <= budget ? combined : combined.slice(0, budget);
              } catch (e) {
                return 'ERR: ' + String(e);
              }
            })($selectorJsonLiteral, $includeInteractive);
            """.trimIndent()
        }

        internal fun buildFillFormScript(fieldsJson: String): String = """
            (function(fields) {
              try {
                function setVal(el, val) {
                  var tagUpper = (el.tagName || '').toUpperCase();
                  if (el.isContentEditable && tagUpper !== 'INPUT' && tagUpper !== 'TEXTAREA') {
                    el.textContent = val;
                  } else {
                    var applied = false;
                    try {
                      var proto = tagUpper === 'TEXTAREA'
                        ? (window.HTMLTextAreaElement && window.HTMLTextAreaElement.prototype)
                        : (tagUpper === 'INPUT' ? (window.HTMLInputElement && window.HTMLInputElement.prototype) : null);
                      var desc = proto ? Object.getOwnPropertyDescriptor(proto, 'value') : null;
                      if (desc && typeof desc.set === 'function') { desc.set.call(el, val); applied = true; }
                    } catch (_) {}
                    if (!applied) el.value = val;
                  }
                  el.dispatchEvent(new Event('input', { bubbles: true }));
                  el.dispatchEvent(new Event('change', { bubbles: true }));
                }
                var filled = [];
                for (var key in fields) {
                  if (!Object.prototype.hasOwnProperty.call(fields, key)) continue;
                  var val = String(fields[key] == null ? '' : fields[key]);
                  var target = null;
                  var idxMatch = /^\[?(\d+)\]?$/.exec(key.trim());
                  if (idxMatch) {
                    var list = document.querySelectorAll('[data-fm-agent-idx="' + idxMatch[1] + '"]');
                    target = list.length ? list[0] : null;
                  }
                  if (!target) {
                    try { target = document.querySelector(key); } catch (_) {}
                  }
                  if (!target) {
                    try { target = document.querySelector('[name="' + key.replace(/\\/g, '\\\\').replace(/"/g, '\\"') + '"]'); } catch (_) {}
                  }
                  if (!target) {
                    var q = key.toLowerCase();
                    var inputs = document.querySelectorAll('input,textarea,select,[contenteditable="true"]');
                    for (var i = 0; i < inputs.length; i++) {
                      var c = inputs[i];
                      var hint = ((c.getAttribute('placeholder') || c.getAttribute('aria-label') || c.id || c.name || '') + '').toLowerCase();
                      if (hint.indexOf(q) >= 0) { target = c; break; }
                    }
                  }
                  if (!target) return 'ERR: Field not found: ' + key;
                  setVal(target, val);
                  filled.push((target.id ? '#' + target.id : target.tagName.toLowerCase()));
                }
                return 'OK: fill_form (' + filled.length + ' fields: ' + filled.join(', ') + ')';
              } catch (e) {
                return 'ERR: ' + String(e);
              }
            })($fieldsJson);
        """.trimIndent()

        internal fun buildCheckSelectorVisibleScript(selectorLiteral: String): String = """
            (function(sel) {
              try {
                var nodes = document.querySelectorAll(sel);
                for (var i = 0; i < nodes.length; i++) {
                  var n = nodes[i], r = n.getBoundingClientRect(), st = window.getComputedStyle(n);
                  if (st.display !== 'none' && st.visibility !== 'hidden' && (r.width > 0 || r.height > 0)) {
                    return 'FOUND:<' + n.tagName.toLowerCase() + (n.id ? '#' + n.id : '') + '>';
                  }
                }
                return 'WAIT';
              } catch (e) { return 'WAIT'; }
            })($selectorLiteral);
        """.trimIndent()

        internal fun buildCheckTextPresentScript(textLiteral: String): String = """
            (function(q) {
              try {
                var body = (document.body ? document.body.innerText : '') || '';
                if (body.toLowerCase().indexOf(String(q).toLowerCase()) >= 0) return 'FOUND:visible';
                return 'WAIT';
              } catch (e) { return 'WAIT'; }
            })($textLiteral);
        """.trimIndent()

        internal fun buildActScript(payloadJson: String): String = """
            (function(cfg) {
              try {
                function isNodeVisible(node) {
                  if (!node || !node.getBoundingClientRect) return false;
                  var r = node.getBoundingClientRect();
                  var st = window.getComputedStyle(node);
                  return st.display !== 'none' && st.visibility !== 'hidden' && (r.width > 0 || r.height > 0);
                }
                function describeEl(node) {
                  if (!node || !node.tagName) return 'unknown';
                  var tag = node.tagName.toLowerCase();
                  var id = node.id ? '#' + node.id : '';
                  var isPriv = ((node.type || '').toLowerCase() === 'password') || (node.hasAttribute && node.hasAttribute('data-fm-private'));
                  var safeVal = isPriv ? '' : (node.value || '');
                  var label = ((node.innerText || safeVal || node.getAttribute('aria-label') || node.getAttribute('placeholder') || '') + '')
                    .replace(/\s+/g, ' ').trim().slice(0, 48);
                  return '<' + tag + id + '>' + (label ? ' "' + label + '"' : '');
                }
                var el = null;
                if (typeof cfg.index === 'number') {
                  var indexedMatches = document.querySelectorAll('[data-fm-agent-idx="' + cfg.index + '"]');
                  for (var m = 0; m < indexedMatches.length; m++) {
                    if (isNodeVisible(indexedMatches[m])) { el = indexedMatches[m]; break; }
                  }
                  if (!el && indexedMatches.length > 0) el = indexedMatches[indexedMatches.length - 1];
                }
                if (!el && cfg.selector) {
                  el = document.querySelector(cfg.selector);
                }
                if (!el && cfg.text) {
                  var q = cfg.text.toLowerCase();
                  var cands = document.querySelectorAll('a,button,input,textarea,select,[role="button"],label,[contenteditable="true"]');
                  var fallbackMatch = null;
                  for (var i = 0; i < cands.length; i++) {
                    var c = cands[i];
                    var isPrivC = ((c.type || '').toLowerCase() === 'password') || (c.hasAttribute && c.hasAttribute('data-fm-private'));
                    var safeValC = isPrivC ? '' : (c.value || '');
                    var txt = ((c.innerText || safeValC || c.getAttribute('aria-label') || c.getAttribute('placeholder') || '') + '').toLowerCase();
                    if (txt.indexOf(q) >= 0) {
                      if (isNodeVisible(c)) { el = c; break; }
                      if (!fallbackMatch) fallbackMatch = c;
                    }
                  }
                  if (!el) el = fallbackMatch;
                }
                if (!el && cfg.action === 'press_enter') {
                  el = document.activeElement;
                }
                if (!el) return 'ERR: ELEMENT_NOT_FOUND action=' + cfg.action + ' index=' + (cfg.index === undefined ? 'unset' : cfg.index) + ' selector_provided=' + Boolean(cfg.selector) + ' text_target_provided=' + Boolean(cfg.text);
                try {
                  el.scrollIntoView({ behavior: 'instant', block: 'center', inline: 'nearest' });
                } catch (_) {
                  try { el.scrollIntoView(true); } catch (_2) {}
                }
                if (cfg.action === 'click') {
                  try { if (typeof el.focus === 'function') el.focus(); } catch (_) {}
                  if (typeof el.click === 'function') {
                    el.click();
                  } else {
                    el.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, view: window }));
                  }
                  return 'OK: click -> ' + describeEl(el);
                }
                if (cfg.action === 'type') {
                  var val = cfg.value || '';
                  var tagUpper = (el.tagName || '').toUpperCase();
                  if (tagUpper !== 'INPUT' && tagUpper !== 'TEXTAREA' && !el.isContentEditable) {
                    var nested = el.querySelector ? el.querySelector('input,textarea,[contenteditable="true"]') : null;
                    if (nested) {
                      el = nested;
                      tagUpper = (el.tagName || '').toUpperCase();
                    }
                  }
                  if (tagUpper !== 'INPUT' && tagUpper !== 'TEXTAREA' && !el.isContentEditable) {
                    return 'ERR: Target element is not editable: ' + describeEl(el);
                  }
                  try { el.focus(); } catch (_) {}
                  if (el.isContentEditable && tagUpper !== 'INPUT' && tagUpper !== 'TEXTAREA') {
                    el.textContent = val;
                  } else {
                    var applied = false;
                    try {
                      var proto = tagUpper === 'TEXTAREA'
                        ? (window.HTMLTextAreaElement && window.HTMLTextAreaElement.prototype)
                        : (tagUpper === 'INPUT' ? (window.HTMLInputElement && window.HTMLInputElement.prototype) : null);
                      var desc = proto ? Object.getOwnPropertyDescriptor(proto, 'value') : null;
                      if (desc && typeof desc.set === 'function') {
                        desc.set.call(el, val);
                        applied = true;
                      }
                    } catch (_) {}
                    if (!applied) {
                      el.value = val;
                    }
                  }
                  el.dispatchEvent(new Event('input', { bubbles: true }));
                  el.dispatchEvent(new Event('change', { bubbles: true }));
                  return 'OK: type (' + val.length + ' chars) -> ' + describeEl(el);
                }
                if (cfg.action === 'select') {
                  var wanted = String(cfg.value == null ? '' : cfg.value);
                  var targetVal = wanted;
                  if (el.options && el.options.length) {
                    var foundOpt = null;
                    for (var oi = 0; oi < el.options.length; oi++) {
                      if (el.options[oi].value === wanted) { foundOpt = el.options[oi]; break; }
                    }
                    if (!foundOpt) {
                      var wantedLow = wanted.trim().toLowerCase();
                      for (var oj = 0; oj < el.options.length; oj++) {
                        if (((el.options[oj].text || '') + '').trim().toLowerCase() === wantedLow) {
                          foundOpt = el.options[oj]; break;
                        }
                      }
                    }
                    if (!foundOpt) return 'ERR: Option not found in select: ' + wanted;
                    targetVal = foundOpt.value;
                  }
                  var appliedSel = false;
                  try {
                    var selProto = window.HTMLSelectElement && window.HTMLSelectElement.prototype;
                    var selDesc = selProto ? Object.getOwnPropertyDescriptor(selProto, 'value') : null;
                    if (selDesc && typeof selDesc.set === 'function') { selDesc.set.call(el, targetVal); appliedSel = true; }
                  } catch (_) {}
                  if (!appliedSel) el.value = targetVal;
                  el.dispatchEvent(new Event('input', { bubbles: true }));
                  el.dispatchEvent(new Event('change', { bubbles: true }));
                  return 'OK: select -> ' + el.value;
                }
                if (cfg.action === 'press_enter') {
                  el.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true }));
                  el.dispatchEvent(new KeyboardEvent('keypress', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true }));
                  el.dispatchEvent(new KeyboardEvent('keyup', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true }));
                  if (el.form) {
                    if (typeof el.form.requestSubmit === 'function') el.form.requestSubmit(); else el.form.submit();
                  }
                  return 'OK: press_enter -> ' + describeEl(el);
                }
                return 'ERR: Unknown action ' + cfg.action;
              } catch (e) {
                return 'ERR: ' + String(e);
              }
            })($payloadJson);
        """.trimIndent()

        private val LOOPBACK_HOST_REGEX = Regex(
            """^(?:localhost|127\.0\.0\.1)(?::\d{1,5})?(?:/.*)?$""",
            RegexOption.IGNORE_CASE
        )

        private val EXPLICIT_SCHEME_REGEX = Regex("""^([a-zA-Z][a-zA-Z0-9+.-]*):(.*)$""")
        private val PORT_SUFFIX_REGEX = Regex("""^\d{1,5}(?:[/?#].*)?$""")
        private val ALLOWED_BROWSER_SCHEMES = setOf("http", "https", "about")
        private val UNSUPPORTED_EXPLICIT_SCHEMES = setOf(
            "data", "javascript", "vbscript", "file", "content", "blob", "filesystem",
            "chrome", "chrome-extension", "edge", "intent", "android-app", "market",
            "ftp", "ftps", "sftp", "ws", "wss", "mailto", "tel", "sms", "geo", "view-source"
        )

        const val ERROR_UNSUPPORTED_URL_SCHEME = "UNSUPPORTED_URL_SCHEME"

        fun unsupportedSchemeReason(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            val match = EXPLICIT_SCHEME_REGEX.matchEntire(trimmed) ?: return null
            val scheme = match.groupValues[1].lowercase()
            val rest = match.groupValues[2]
            if (scheme in ALLOWED_BROWSER_SCHEMES) return null
            // Keep host:port shorthands such as localhost:8080 or example.com:8443/path working.
            if (PORT_SUFFIX_REGEX.matches(rest)) return null
            val isKnownUnsupported = scheme in UNSUPPORTED_EXPLICIT_SCHEMES
            val isOtherExplicitUri = !trimmed.any { it.isWhitespace() } && (rest.startsWith("//") || !scheme.contains('.'))
            if (!isKnownUnsupported && !isOtherExplicitUri) return null
            val previewHint = if (scheme == "data" || scheme == "file" || scheme == "content") {
                " For local HTML testing, write a file and serve it via preview_server_control (http://127.0.0.1:<port>/)."
            } else {
                ""
            }
            return "$ERROR_UNSUPPORTED_URL_SCHEME: '$scheme:' URLs are not supported in Agent Browser (only http://, https://, and about:blank are supported).$previewHint"
        }

        fun normalizeUrl(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isBlank()) return ""
            return when {
                trimmed.startsWith("http://", ignoreCase = true) ||
                    trimmed.startsWith("https://", ignoreCase = true) ||
                    trimmed.startsWith("about:", ignoreCase = true) -> trimmed
                LOOPBACK_HOST_REGEX.matches(trimmed) -> "http://$trimmed"
                trimmed.contains(".") && !trimmed.contains(" ") -> "https://$trimmed"
                else -> "https://duckduckgo.com/?q=${URLEncoder.encode(trimmed, "UTF-8")}"
            }
        }

        fun decodeJsResultString(raw: String): String {
            if (raw.length >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
                return buildString(raw.length) {
                    var i = 1
                    val end = raw.length - 1
                    while (i < end) {
                        val c = raw[i]
                        if (c == '\\' && i + 1 < end) {
                            when (val nxt = raw[i + 1]) {
                                'n' -> { append('\n'); i += 2 }
                                'r' -> { append('\r'); i += 2 }
                                't' -> { append('\t'); i += 2 }
                                'b' -> { append('\b'); i += 2 }
                                'f' -> { append('\u000C'); i += 2 }
                                '\\' -> { append('\\'); i += 2 }
                                '"' -> { append('"'); i += 2 }
                                'u' -> if (i + 5 < end) {
                                    val code = raw.substring(i + 2, i + 6).toIntOrNull(16)
                                    if (code != null) {
                                        append(code.toChar())
                                        i += 6
                                    } else {
                                        append(c); i++
                                    }
                                } else {
                                    append(c); i++
                                }
                                else -> { append(nxt); i += 2 }
                            }
                        } else {
                            append(c)
                            i++
                        }
                    }
                }
            }
            return raw
        }
    }
}
