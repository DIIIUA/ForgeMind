package com.forgemind.app.ui.screens.preview

import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.viewinterop.AndroidView
import com.forgemind.app.web.AgentBrowserController

/** The controller owns persistent tabs; each composition owns only its host. */
@Composable
internal fun BrowserPage(
    controller: AgentBrowserController,
    forAgent: Boolean,
    tabId: String,
    modifier: Modifier = Modifier
) {
    val rendererGen by controller.rendererGeneration.collectAsState()
    key(controller, forAgent, tabId, rendererGen) {
        AndroidView(
            modifier = modifier.clipToBounds(),
            factory = { context ->
                FrameLayout(context).apply {
                    clipChildren = true
                    clipToPadding = true
                    val wv = controller.acquireAttachedWebView(forAgent = forAgent, tabId = tabId)
                    addView(
                        wv,
                        FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    )
                    wv.requestLayout()
                    wv.invalidate()
                }
            },
            onRelease = { host ->
                // Capture a fresh thumbnail while the WebView is still attached and laid out,
                // then detach cleanly without destroying persistent pages.
                controller.captureTabThumbnail(forAgent = forAgent, tabId = tabId)
                host.removeAllViews()
            },
            update = { host ->
                val child = host.getChildAt(0)
                if (child == null) {
                    val wv = controller.acquireAttachedWebView(forAgent = forAgent, tabId = tabId)
                    host.addView(
                        wv,
                        FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    )
                    wv.requestLayout()
                    wv.invalidate()
                } else if (child.width <= 0 || child.height <= 0) {
                    child.requestLayout()
                }
            }
        )
    }
}
