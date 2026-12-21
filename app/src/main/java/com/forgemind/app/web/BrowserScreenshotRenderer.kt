package com.forgemind.app.web

import android.app.Presentation
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.ColorDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.webkit.WebView
import android.widget.FrameLayout
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume

internal class BrowserScreenshotException(val code:String,message:String):IllegalStateException("$code: $message")

/** Gives background tabs a real render target, without opening a window on the user's display. */
internal object BrowserScreenshotRenderer {
    private val captures=Mutex() // At most one temporary display/image queue, even for a parallel batch.
    private val frames=AtomicLong()
    suspend fun capture(view:WebView,protect:suspend (Bitmap)->Unit = {}):Bitmap = captures.withLock {withContext(Dispatchers.Main) {
        val size=BrowserScreenshotPixels.viewport(view.width,view.height)
        val oldRaster=view.settings.offscreenPreRaster
        view.settings.offscreenPreRaster=true
        try {
            if(view.isAttachedToWindow && view.isShown) {
                awaitVisualFrame(view)
                Bitmap.createBitmap(size.width,size.height,Bitmap.Config.ARGB_8888).also {bitmap->
                    try {
                        val canvas=Canvas(bitmap);canvas.drawColor(Color.WHITE)
                        canvas.scale(size.width.toFloat()/view.width,size.height.toFloat()/view.height)
                        // Software WebView.draw uses document coordinates; offset to the current viewport.
                        canvas.translate(-view.scrollX.toFloat(),-view.scrollY.toFloat())
                        view.draw(canvas)
                        protect(bitmap)
                    } catch(failure:Throwable) {bitmap.recycle();throw failure}
                }
            } else captureBackground(view,size,protect)
        } finally {runCatching {view.settings.offscreenPreRaster=oldRaster}}
    }}

    private suspend fun awaitVisualFrame(view:WebView) {
        view.invalidate()
        val ready=withTimeoutOrNull(4_000L) {
            suspendCancellableCoroutine<Boolean> {continuation->
                view.postVisualStateCallback(frames.incrementAndGet(),object:WebView.VisualStateCallback() {
                    override fun onComplete(requestId:Long) {if(continuation.isActive)continuation.resume(true)}
                })
            }
        } ?: false
        if(!ready) throw BrowserScreenshotException("BROWSER_SCREENSHOT_TIMEOUT","The page did not produce a ready visual frame; no screenshot was saved.")
    }

    private suspend fun captureBackground(view:WebView,size:BrowserScreenshotPixels.Size,protect:suspend (Bitmap)->Unit):Bitmap {
        val context=view.context.applicationContext
        val manager=context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            ?: throw BrowserScreenshotException("BROWSER_SCREENSHOT_UNAVAILABLE","A browser render target is unavailable.")
        val originalParent=view.parent as? ViewGroup
        val originalIndex=originalParent?.indexOfChild(view) ?: -1
        val originalParams=view.layoutParams
        val originalVisibility=view.visibility
        val originalScrollX=view.scrollX;val originalScrollY=view.scrollY
        var reader:ImageReader?=null;var display:VirtualDisplay?=null;var presentation:Presentation?=null
        var host:FrameLayout?=null
        val images=Channel<Image>(Channel.CONFLATED,onUndeliveredElement={it.close()})
        var acceptFrames=false
        try {
            val sink=ImageReader.newInstance(size.width,size.height,PixelFormat.RGBA_8888,3);reader=sink
            sink.setOnImageAvailableListener({source->
                val image=runCatching {source.acquireLatestImage()}.getOrNull()
                if(image!=null && (!acceptFrames || !images.trySend(image).isSuccess))image.close()
            },Handler(Looper.getMainLooper()))
            // Private, own content only. No default-display mirroring, overlays, projection or capture permissions.
            val target=manager.createVirtualDisplay("ForgeMind Browser Capture",size.width,size.height,
                context.resources.displayMetrics.densityDpi.coerceAtLeast(1),sink.surface,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY)
                ?: throw BrowserScreenshotException("BROWSER_SCREENSHOT_UNAVAILABLE","A private browser render target could not be created.")
            display=target
            val window=Presentation(context,target.display,android.R.style.Theme_Material_Light_NoActionBar_Fullscreen)
            presentation=window
            window.requestWindowFeature(Window.FEATURE_NO_TITLE)
            window.window?.apply {
                addFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
                setBackgroundDrawable(ColorDrawable(Color.WHITE));decorView.setPadding(0,0,0,0)
            }
            val root=FrameLayout(window.context);host=root
            root.setBackgroundColor(Color.WHITE)
            originalParent?.removeView(view)
            view.visibility=View.VISIBLE
            root.addView(view,FrameLayout.LayoutParams(size.width,size.height))
            window.setContentView(root)
            window.show();window.window?.setLayout(size.width,size.height)
            val attached=withTimeoutOrNull(2_000L) {
                while(!view.isAttachedToWindow || view.width!=size.width || view.height!=size.height)delay(16)
                true
            } ?: false
            if(!attached)throw BrowserScreenshotException("BROWSER_SCREENSHOT_TIMEOUT","The background browser view could not attach to its render target.")
            view.onResume();view.scrollTo(originalScrollX,originalScrollY)
            awaitVisualFrame(view)
            // Discard any surface image submitted before visual readiness.
            sink.acquireLatestImage()?.close()
            acceptFrames=true
            for(attempt in 0..2) {
            view.postInvalidateOnAnimation();root.postInvalidateOnAnimation()
            val image=withTimeoutOrNull(3_000L) {images.receive()}
                ?: throw BrowserScreenshotException("BROWSER_SCREENSHOT_TIMEOUT","No rendered browser pixels arrived; no screenshot was saved.")
            image.use {
                if(view.parent!==root)throw BrowserScreenshotException("BROWSER_SCREENSHOT_INTERRUPTED","The browser tab moved during capture; retry the screenshot.")
                val plane=it.planes.first()
                val packed=BrowserScreenshotPixels.packedRgba(plane.buffer,it.width,it.height,plane.rowStride,plane.pixelStride)
                val bitmap=Bitmap.createBitmap(it.width,it.height,Bitmap.Config.ARGB_8888)
                try {bitmap.copyPixelsFromBuffer(packed);protect(bitmap);return bitmap}
                catch(failure:Throwable) {
                    bitmap.recycle()
                    if(failure !is BrowserScreenshotException || failure.code!="BROWSER_SCREENSHOT_EMPTY_FRAME" || attempt==2)throw failure
                }
            }
            delay(50)
            }
            throw BrowserScreenshotException("BROWSER_SCREENSHOT_EMPTY_FRAME","The browser did not produce a usable frame.")
        } finally {
            withContext(NonCancellable+Dispatchers.Main) {
                acceptFrames=false;reader?.setOnImageAvailableListener(null,null);images.cancel()
                // A user may open the tab during the suspend points. Never detach it from its new UI parent.
                try {
                    if(view.parent===host) {
                        host?.removeView(view);view.visibility=originalVisibility
                        val restoredParams=originalParams ?: ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT)
                        view.layoutParams=restoredParams
                        if(originalParent!=null)originalParent.addView(view,originalIndex.coerceIn(0,originalParent.childCount),restoredParams)
                        view.scrollTo(originalScrollX,originalScrollY)
                    }
                } finally {
                    runCatching {presentation?.dismiss()};runCatching {display?.release()};runCatching {reader?.close()}
                }
            }
        }
    }
}
