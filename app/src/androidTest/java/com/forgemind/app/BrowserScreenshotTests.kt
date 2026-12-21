package com.forgemind.app

import android.content.Context
import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.hardware.display.DisplayManager
import android.webkit.WebView
import android.widget.FrameLayout
import com.forgemind.app.web.AgentBrowserController
import kotlinx.coroutines.*
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/** Only synthetic pages in an isolated QA package. No external sites, user chats or provider settings. */
class BrowserScreenshotTests:Instrumentation() {
    override fun onCreate(arguments:Bundle?) {super.onCreate(arguments);start()}
    override fun onStart() {
        val result=Bundle()
        try {scenario();result.putString("result","PASS");finish(Activity.RESULT_OK,result)}
        catch(failure:Throwable) {
            result.putString("result","FAIL");result.putString("error",failure.javaClass.simpleName+": "+failure.message)
            result.putString("location",failure.stackTrace.firstOrNull {it.className.startsWith("com.forgemind.app")}?.toString().orEmpty())
            finish(Activity.RESULT_CANCELED,result)
        }
    }
    private fun scenario() = runBlocking {
        val test=this@BrowserScreenshotTests;val context=test.targetContext
        check(context.packageName=="com.forgemind.app.screenshotqa") {"Run this scenario only in the isolated screenshot QA application"}
        val prefix="screenshot_${UUID.randomUUID()}_"
        val isolated=object:ContextWrapper(context) {
            override fun getSharedPreferences(name:String,mode:Int)=context.getSharedPreferences(prefix+name,mode)
        }
        val controller=AgentBrowserController(isolated)
        val dir=File(context.filesDir,"browser-screenshot-results").apply {mkdirs()}
        val tab="tab_1"
        val view=withContext(Dispatchers.Main) {controller.ensureAgentWebView(tab).also {it.isVerticalScrollBarEnabled=false}}
        suspend fun page(color:String,password:Boolean=false,lower:String=color) {
            val marker="fixture_"+UUID.randomUUID().toString()
            val html="""<!doctype html><title>$marker</title><meta name="viewport" content="width=device-width, initial-scale=1"><style>html,body{margin:0}section{height:100vh}input{position:fixed;left:25vw;top:25vh;width:50vw;height:50vh;box-sizing:border-box}</style><body><section style="background:$color"><h1 style="margin:0">Synthetic capture fixture</h1></section><section style="background:$lower">Scrolled fixture</section>${if(password) "<input type='password' value='SYNTHETIC_TEST_ONLY'>" else ""}</body>"""
            withContext(Dispatchers.Main) {view.scrollTo(0,0);view.loadDataWithBaseURL("https://capture-fixture.invalid/",html,"text/html","UTF-8",null)}
            withTimeout(10_000) {while(!withContext(Dispatchers.Main) {view.progress==100 && view.title==marker})delay(25)}
            delay(150)
        }
        fun near(actual:Int,expected:Int) {check(kotlin.math.abs(Color.red(actual)-Color.red(expected))<10 && kotlin.math.abs(Color.green(actual)-Color.green(expected))<10 && kotlin.math.abs(Color.blue(actual)-Color.blue(expected))<10)}
        fun bitmap(file:File,body:(Bitmap)->Unit) {val b=BitmapFactory.decodeFile(file.path);checkNotNull(b);try {body(b)}finally {b.recycle()}}
        suspend fun capture(name:String):File = controller.captureScreenshot(File(dir,name),tab).getOrThrow()
        fun hash(file:File)=MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") {"%02x".format(it)}
        try {
            page("#ff0000",password=true)
            check(withContext(Dispatchers.Main) {view.parent}==null)
            val red=capture("detached-red-masked.png")
            bitmap(red) {b->near(b.getPixel(b.width/10,b.height*4/5),Color.RED);near(b.getPixel(b.width/2,b.height/2),Color.BLACK)}
            check(withContext(Dispatchers.Main) {view.parent}==null)
            page("#0000ff",lower="#00ff00")
            val blue=capture("detached-blue.png")
            bitmap(blue) {b->near(b.getPixel(b.width/2,b.height/2),Color.BLUE)}
            check(hash(red)!=hash(blue))
            withContext(Dispatchers.Main) {view.scrollTo(0,view.height)}
            val green=capture("detached-scrolled-green.png")
            bitmap(green) {b->near(b.getPixel(b.width/2,b.height/2),Color.GREEN)}
            check(hash(blue)!=hash(green))
            val manager=context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            check(manager.displays.none {it.name=="ForgeMind Browser Capture"})
            val activity=test.startActivitySync(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            try {
                val parent=withContext(Dispatchers.Main) {FrameLayout(activity).also {root->root.addView(view);activity.setContentView(root)}}
                withTimeout(5_000) {while(!withContext(Dispatchers.Main) {view.isAttachedToWindow && view.width>0 && view.height>0})delay(20)}
                page("#0000ff",lower="#00ff00")
                withContext(Dispatchers.Main) {view.scrollTo(0,view.height)}
                val attached=capture("attached-scrolled-green.png")
                bitmap(attached) {b->near(b.getPixel(b.width/2,b.height/2),Color.GREEN)}
                check(parent===withContext(Dispatchers.Main) {view.parent})
                page("#ff0000",password=true,lower="#00ff00")
                withContext(Dispatchers.Main) {view.scrollTo(0,view.height)}
                val masked=capture("attached-scrolled-masked.png")
                bitmap(masked) {b->near(b.getPixel(b.width/10,b.height*4/5),Color.GREEN);near(b.getPixel(b.width/2,b.height/2),Color.BLACK)}

            } finally {withContext(Dispatchers.Main) {(view.parent as? android.view.ViewGroup)?.removeView(view);activity.finish()}}
            File(dir,"PASS.txt").writeText("detached_red_masked=PASS\ndifferent_page_pixels=PASS\nbackground_scroll=PASS\nattached_scroll_and_parent=PASS\nprivate_display_cleanup=PASS\nattached_credential_mask=PASS\n")
        } finally {withContext(Dispatchers.Main) {view.destroy()}}
    }
}
