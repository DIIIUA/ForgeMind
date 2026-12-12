package com.forgemind.app

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.forgemind.app.data.model.EdgeAnchor
import com.forgemind.app.data.model.EdgeTriggerConfig
import com.forgemind.app.data.model.MediaApiProtocol
import com.forgemind.app.data.model.MediaEndpointConfig
import com.forgemind.app.data.model.MediaEndpointKind
import com.forgemind.app.data.model.ProviderAuthMode
import com.forgemind.app.data.model.TriggerShape
import com.forgemind.app.data.prefs.ConversationFeatureStore
import com.forgemind.app.edge.EdgeTriggerLayoutMath
import com.forgemind.app.edge.EdgeWorkspaceService
import com.forgemind.app.media.MediaGenerationEngine
import com.forgemind.app.media.MediaModelScanner
import com.forgemind.app.scheduling.SchedulePolicy
import com.forgemind.app.scheduling.ScheduledRun
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class Release0228PolishTests {

    @Test
    fun `landscape overlay insets ignore top status bar so ticker and buttons reach y=0`() {
        val cutout = EdgeTriggerLayoutMath.SafeInsets(left = 96, top = 0, right = 0, bottom = 0)
        val visibleBars = EdgeTriggerLayoutMath.SafeInsets(left = 0, top = 72, right = 0, bottom = 48)

        val landscapeInsets = EdgeTriggerLayoutMath.resolveOverlaySafeInsets(
            isLandscape = true,
            cutout = cutout,
            visibleSystemBars = visibleBars
        )
        assertEquals(0, landscapeInsets.top)
        assertEquals(96, landscapeInsets.left)
        assertEquals(48, landscapeInsets.bottom)

        val tickerY = EdgeTriggerLayoutMath.computeTickerYForFraction(
            fraction = 0f,
            screenH = 1080,
            stripHeightPx = 100,
            insetTop = landscapeInsets.top,
            insetBottom = landscapeInsets.bottom
        )
        assertEquals(0, tickerY)

        val btn = EdgeTriggerConfig(
            id = "chat",
            anchor = EdgeAnchor.RIGHT,
            shape = TriggerShape.ROUNDED_SQUARE,
            widthDp = 36,
            heightDp = 36,
            edgeOffsetFraction = 0f
        )
        val placed = EdgeTriggerLayoutMath.resolveSingle(
            box = EdgeTriggerLayoutMath.TriggerBox(btn, viewW = 100, viewH = 100, visualW = 100, visualH = 100),
            screenW = 2392,
            screenH = 1080,
            insets = landscapeInsets,
            nonFlushSidePadPx = 0
        )
        assertEquals(0, placed.y)
        assertEquals(0, placed.visualTop)

        val droppedTop = EdgeWorkspaceService.computeDraggedTriggerUpdate(
            trig = btn,
            posX = 2292,
            posY = 0,
            viewW = 100,
            viewH = 100,
            screenW = 2392,
            screenH = 1080,
            edgeSnapBandPx = 80,
            freeResnapBandPx = 48,
            safeTop = landscapeInsets.top,
            safeBottom = landscapeInsets.bottom,
            safeLeft = landscapeInsets.left,
            safeRight = landscapeInsets.right,
            nonFlushSidePadPx = 0
        )
        assertEquals(EdgeAnchor.RIGHT, droppedTop.anchor)
        assertEquals(0f, droppedTop.edgeOffsetFraction, 0.0001f)
    }

    @Test
    fun `portrait overlay insets still protect visible status bar and top cutout`() {
        val portrait = EdgeTriggerLayoutMath.resolveOverlaySafeInsets(
            isLandscape = false,
            cutout = EdgeTriggerLayoutMath.SafeInsets(top = 110),
            visibleSystemBars = EdgeTriggerLayoutMath.SafeInsets(top = 96, bottom = 84)
        )
        assertEquals(110, portrait.top)
        assertEquals(84, portrait.bottom)
    }

    @Test
    fun `claimOrPromoteQueuedRun atomically promotes QUEUED once and rejects concurrent duplicate`() {
        val dir = Files.createTempDirectory("fm_sched_race").toFile()
        try {
            val storeMap = mutableMapOf<String, Any?>()
            val prefs = object : SharedPreferences {
                override fun getAll(): MutableMap<String, *> = storeMap.toMutableMap()
                override fun getString(key: String?, defValue: String?): String? = storeMap[key] as? String ?: defValue
                override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
                override fun getInt(key: String?, defValue: Int): Int = storeMap[key] as? Int ?: defValue
                override fun getLong(key: String?, defValue: Long): Long = storeMap[key] as? Long ?: defValue
                override fun getFloat(key: String?, defValue: Float): Float = storeMap[key] as? Float ?: defValue
                override fun getBoolean(key: String?, defValue: Boolean): Boolean = storeMap[key] as? Boolean ?: defValue
                override fun contains(key: String?): Boolean = storeMap.containsKey(key)
                override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
                    override fun putString(key: String?, value: String?) = apply { if (key != null) storeMap[key] = value }
                    override fun putStringSet(key: String?, values: MutableSet<String>?) = this
                    override fun putInt(key: String?, value: Int) = apply { if (key != null) storeMap[key] = value }
                    override fun putLong(key: String?, value: Long) = apply { if (key != null) storeMap[key] = value }
                    override fun putFloat(key: String?, value: Float) = apply { if (key != null) storeMap[key] = value }
                    override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) storeMap[key] = value }
                    override fun remove(key: String?) = apply { storeMap.remove(key) }
                    override fun clear() = apply { storeMap.clear() }
                    override fun commit(): Boolean = true
                    override fun apply() = Unit
                }
                override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
                override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
            }
            val ctx = object : ContextWrapper(null) {
                override fun getFilesDir(): File = dir
                override fun getCacheDir(): File = File(dir, "cache").apply { mkdirs() }
                override fun getApplicationContext(): Context = this
                override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs
            }
            val store = ConversationFeatureStore(ctx)
            val occ = "task1:1700000000000"
            store.upsertRunMeta(ScheduledRun(occ, "task1", status = SchedulePolicy.STATUS_QUEUED))

            assertTrue(store.claimOrPromoteQueuedRun(ScheduledRun(occ, "task1", status = "STARTED")))
            assertEquals("STARTED", store.runStatus(occ))
            // Second concurrent claim must fail instead of overwriting STARTED
            assertFalse(store.claimOrPromoteQueuedRun(ScheduledRun(occ, "task1", status = "STARTED")))
            // releaseQueuedRun must never delete an already-STARTED run
            store.releaseQueuedRun(occ)
            assertEquals("STARTED", store.runStatus(occ))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `video polling and retrieve URL builders preserve query parameters`() {
        val polled = MediaGenerationEngine.appendPathSegmentsPreservingQuery(
            "https://proxy.example.com/v1/videos?api-version=2026-01",
            "vid_123"
        )
        assertEquals("https://proxy.example.com/v1/videos/vid_123?api-version=2026-01", polled)

        val content = MediaGenerationEngine.appendPathSegmentsPreservingQuery(polled, "content")
        assertEquals("https://proxy.example.com/v1/videos/vid_123/content?api-version=2026-01", content)

        val veniceRetrieve = MediaGenerationEngine.replaceOrAppendVeniceRetrieve(
            "https://api.venice.ai/api/v1/video/queue?token=abc"
        )
        assertEquals("https://api.venice.ai/api/v1/video/retrieve?token=abc", veniceRetrieve)
    }

    @Test
    fun `media scanner marks HTTP 200 HTML portal as non_json with ok=false and encodes QUERY_KEY`() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody("<html><body>Login required</body></html>"))
        server.start()
        try {
            val baseUrl = server.url("/v1/models").toString()
            val ep = MediaEndpointConfig(
                id = "ep_html",
                name = "HTML Portal",
                kind = MediaEndpointKind.IMAGE,
                protocol = MediaApiProtocol.CUSTOM_IMAGE_HTTP,
                baseUrl = baseUrl,
                modelsEndpointUrl = baseUrl,
                apiKey = "secret+key/with&chars",
                authMode = ProviderAuthMode.QUERY_KEY
            )
            val scanner = MediaModelScanner(OkHttpClient())
            val res = scanner.discoverModels(
                endpoint = ep,
                providers = emptyMap(),
                localOnlyMode = false
            )
            assertFalse("HTML 200 login page must NOT report ok=true", res.ok)
            assertEquals("non_json", res.trace.first().status)
            val reqPath = server.takeRequest().path.orEmpty()
            assertTrue("QUERY_KEY must be URL-encoded, got $reqPath", reqPath.contains("key=secret%2Bkey%2Fwith%26chars"))
        } finally {
            server.shutdown()
        }
    }
}
