package com.forgemind.app.edge

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.TypedValue
import android.view.Choreographer
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.graphics.ColorUtils
import kotlin.math.roundToInt

/**
 * Glitch-free, Choreographer-driven translucent AI streaming marquee ticker.
 *
 * Keeps a fixed comfortable strip height ([FIXED_STRIP_HEIGHT_DP]):
 * - At 1 line (20sp): classic smooth horizontal right-to-left running marquee.
 * - Tapping shrinks the font (15sp -> 12sp -> 9.5sp) so 2, 3, or 4 cleanly word-wrapped lines
 *   fit inside the EXACT SAME strip height, smoothly teleprompter-scrolling vertically when the
 *   message is longer than the visible lines (zero broken words, live streaming tail-follow).
 */
class AiMarqueeTickerView(context: Context) : View(context) {

    companion object {
        const val FIXED_STRIP_HEIGHT_DP = 56
        val FONT_SIZE_STEPS_SP = floatArrayOf(20f, 15f, 12f, 9.5f)

        fun nextSmallerFontSizeSp(currentSp: Float): Float {
            val next = FONT_SIZE_STEPS_SP.firstOrNull { it < currentSp - 0.5f }
            return next ?: FONT_SIZE_STEPS_SP.first()
        }

        /**
         * Fixed translucent strip height: tapping shrinks the font size so 1 -> 2 -> 3 -> 4 lines
         * fit cleanly inside the SAME strip height instead of collapsing the strip itself.
         */
        @Suppress("UNUSED_PARAMETER")
        fun stripHeightDpForFont(fontSizeSp: Float): Int = FIXED_STRIP_HEIGHT_DP

        fun linesForFontSizeSp(fontSizeSp: Float): Int = when {
            fontSizeSp >= 17.5f -> 1
            fontSizeSp >= 13.5f -> 2
            fontSizeSp >= 10.8f -> 3
            else -> 4
        }

        /** Cleans markdown formatting and collapses line breaks into a calm readable stream. */
        fun sanitizeForTicker(raw: String): String {
            if (raw.isBlank()) return ""
            return raw
                .replace(Regex("```[a-zA-Z0-9_-]*"), " ")
                .replace("```", " ")
                .replace(Regex("(?m)^#{1,6}\\s+"), "")
                .replace(Regex("\\*\\*|__|~~|`"), "")
                .replace(Regex("\\[([^\\]]+)]\\([^)]+\\)"), "$1")
                .replace(Regex("[\\r\\n]+"), "  ·  ")
                .replace(Regex("\\s{2,}"), " ")
                .trim()
        }
    }

    private val density: Float
        get() = resources.displayMetrics.density
    private val scaledDensity: Float
        get() = resources.displayMetrics.scaledDensity

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = (1f * resources.displayMetrics.density).coerceAtLeast(1f)
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F3F6FC")
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textSize = 18f * resources.displayMetrics.scaledDensity
        setShadowLayer(
            3.5f * resources.displayMetrics.density,
            0f,
            1f * resources.displayMetrics.density,
            Color.argb(180, 0, 0, 0)
        )
    }
    private val badgePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(160, 220, 232, 255)
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        textSize = 9.5f * resources.displayMetrics.scaledDensity
    }
    private val fadePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }

    private var leftFadeShader: LinearGradient? = null
    private var rightFadeShader: LinearGradient? = null
    private var topFadeShader: LinearGradient? = null
    private var bottomFadeShader: LinearGradient? = null
    private var fadeWidthPx: Float = 24f * resources.displayMetrics.density
    private var verticalFadePx: Float = 8f * resources.displayMetrics.density

    private var backdropBaseColor: Int = Color.parseColor("#11141B")
    private var accentColor: Int = Color.parseColor("#7AA7FF")
    private var streamingDotColor: Int = Color.parseColor("#43D18C")
    private var backdropAlpha: Float = 0.52f
    private var speedDpPerSec: Float = 44f
    private var currentFontSizeSp: Float = 20f

    private var streamKey: String = ""
    private var displayText: String = ""
    private var queuedText: String? = null
    private var textWidthPx: Float = 0f
    private var isStreamingLive: Boolean = false

    // Single-line horizontal marquee offset
    private var scrollOffsetPx: Float = 0f
    // Multi-line vertical teleprompter offset; no visible reset at the last line.
    private var verticalScrollPx: Float = 0f
    private var cachedMultiLayout: StaticLayout? = null
    private var cachedLayoutKey: String = ""

    private var lastFrameNanos: Long = 0L
    private var pulsePhase: Float = 0f
    private var isRunningFrames: Boolean = false
    private var fontAnimator: ValueAnimator? = null
    private var animatingTargetFontSp: Float? = null

    fun applyStyle(
        backdropHexOrColor: Int,
        textColor: Int,
        accentColor: Int,
        backdropAlpha: Float,
        speedDpPerSec: Float,
        fontSizeSp: Float
    ) {
        this.backdropBaseColor = backdropHexOrColor
        this.accentColor = accentColor
        this.backdropAlpha = backdropAlpha.coerceIn(0.15f, 0.90f)
        this.speedDpPerSec = speedDpPerSec.coerceIn(18f, 120f)
        this.textPaint.color = textColor
        this.linePaint.strokeWidth = (1f * density).coerceAtLeast(1f)
        this.badgePaint.textSize = 9.5f * scaledDensity
        // Re-measuring the text resets the cached layout and the scroll mapping; only do it when the
        // font really changed and is not currently animating toward the same target.
        val clamped = fontSizeSp.coerceIn(9f, 26f)
        val activeTarget = animatingTargetFontSp
        if (clamped != currentFontSizeSp && (activeTarget == null || kotlin.math.abs(activeTarget - clamped) >= 0.2f)) {
            setFontSizeSpImmediate(clamped)
        }
        syncFrameLoop()
        invalidate()
    }

    private fun applyEffectiveTextSize(sp: Float) {
        val targetLines = linesForFontSizeSp(sp)
        val rawPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)
        val effectivePx = if (targetLines > 1 && height > 0) {
            // Guarantee targetLines fit cleanly inside the fixed 56dp strip even with >100% OS font scaling
            val usableH = (height.toFloat() - 6f * density).coerceAtLeast(24f * density)
            val maxFontForLines = (usableH / (targetLines * 1.22f)).coerceAtLeast(7.5f * density)
            minOf(rawPx, maxFontForLines)
        } else {
            rawPx
        }
        textPaint.textSize = effectivePx
    }

    fun setFontSizeSpImmediate(sp: Float) {
        fontAnimator?.cancel()
        fontAnimator = null
        animatingTargetFontSp = null
        applyFontSizeSpInternal(sp)
        syncFrameLoop()
    }

    private fun applyFontSizeSpInternal(sp: Float) {
        val clamped = sp.coerceIn(9f, 26f)
        val oldLines = linesForFontSizeSp(currentFontSizeSp)
        val oldWidth = textWidthPx
        currentFontSizeSp = clamped
        applyEffectiveTextSize(clamped)
        textWidthPx = if (displayText.isEmpty()) 0f else textPaint.measureText(displayText)
        cachedMultiLayout = null
        cachedLayoutKey = ""
        val newLines = linesForFontSizeSp(clamped)
        if (oldLines == 1 && newLines == 1 && oldWidth > 1f && textWidthPx > 1f) {
            if(scrollOffsetPx>=0f) scrollOffsetPx=scrollOffsetPx/oldWidth*textWidthPx
        } else if (oldLines != newLines) {
            verticalScrollPx = 0f
            if(newLines==1) scrollOffsetPx=-width.toFloat()
        }
        invalidate()
    }

    fun animateFontSizeTo(targetSp: Float) {
        val clamped = targetSp.coerceIn(9f, 26f)
        val start = currentFontSizeSp
        if (kotlin.math.abs(start - clamped) < 0.2f) return
        fontAnimator?.cancel()
        animatingTargetFontSp = clamped
        fontAnimator = ValueAnimator.ofFloat(start, clamped).apply {
            duration = 170L
            interpolator = DecelerateInterpolator()
            addUpdateListener { va ->
                applyFontSizeSpInternal(va.animatedValue as Float)
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (animatingTargetFontSp == clamped) animatingTargetFontSp = null
                    syncFrameLoop()
                }
                override fun onAnimationCancel(animation: android.animation.Animator) {
                    if (animatingTargetFontSp == clamped) animatingTargetFontSp = null
                }
            })
            start()
        }
    }

    fun currentFontSizeSp(): Float = currentFontSizeSp

    /**
     * Updates live AI text without resetting scroll position while the same message streams.
     */
    fun updateLiveText(messageKey: String, rawText: String, isStreaming: Boolean) {
        val cleaned = sanitizeForTicker(rawText)
        isStreamingLive = isStreaming
        if (messageKey != streamKey) {
            streamKey = messageKey
            displayText = cleaned
            applyEffectiveTextSize(currentFontSizeSp)
            textWidthPx = if (cleaned.isEmpty()) 0f else textPaint.measureText(cleaned)
            scrollOffsetPx = -width.toFloat()
            verticalScrollPx = 0f
            queuedText = null
            cachedMultiLayout = null
            cachedLayoutKey = ""
        } else if (cleaned != displayText) {
            val multi=linesForFontSizeSp(currentFontSizeSp)>1
            val content=if(multi) cachedMultiLayout?.height?.toFloat() ?: 0f else textWidthPx
            val viewport=if(multi) (height-6f*density).coerceAtLeast(1f) else width.toFloat()
            val offset=if(multi) verticalScrollPx else scrollOffsetPx
            // Appending to the end must not push an already visible repeated beginning away.
            if(cleaned.startsWith(displayText) && displayText.isNotEmpty() && content > 1f &&
                MarqueeMotion.appendWouldMoveVisibleRepeat(offset,content,viewport)) {
                queuedText=cleaned
                syncFrameLoop()
                invalidate()
                return
            }
            queuedText=null
            val prevEmpty = displayText.isEmpty()
            displayText = cleaned
            applyEffectiveTextSize(currentFontSizeSp)
            textWidthPx = if (cleaned.isEmpty()) 0f else textPaint.measureText(cleaned)
            cachedMultiLayout = null
            cachedLayoutKey = ""
            if (prevEmpty) {
                scrollOffsetPx = -width.toFloat()
                verticalScrollPx = 0f
            }
        } else {
            queuedText=null
        }
        syncFrameLoop()
        invalidate()
    }

    private fun applyQueuedTextAtSeam() {
        val next=queuedText ?: return
        queuedText=null
        displayText=next
        textWidthPx=if(next.isEmpty()) 0f else textPaint.measureText(next)
        cachedMultiLayout=null
        cachedLayoutKey=""
    }

    private fun ensureMultiLineLayout(availWidthPx: Int): StaticLayout? {
        if (displayText.isEmpty() || availWidthPx <= 8) return null
        val key = "$streamKey|${displayText.length}|$availWidthPx|${textPaint.textSize.roundToInt()}"
        val existing = cachedMultiLayout
        if (existing != null && cachedLayoutKey == key) return existing
        val layout = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            StaticLayout.Builder.obtain(displayText, 0, displayText.length, textPaint, availWidthPx)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(0f, 1.04f)
                .setIncludePad(false)
                .build()
        } else {
            @Suppress("DEPRECATION")
            StaticLayout(displayText, textPaint, availWidthPx, Layout.Alignment.ALIGN_NORMAL, 1.04f, 0f, false)
        }
        cachedMultiLayout = layout
        cachedLayoutKey = key
        return layout
    }

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!isRunningFrames) return
            if (lastFrameNanos != 0L) {
                val dt = ((frameTimeNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                pulsePhase = (pulsePhase + dt * 3.2f) % (Math.PI.toFloat() * 2f)

                if (displayText.isNotEmpty() && width > 0 && height > 0) {
                    val lineCount = linesForFontSizeSp(currentFontSizeSp)
                    if (lineCount == 1) {
                        val stepPx = speedDpPerSec * density * dt
                        val totalTravel = MarqueeMotion.period(textWidthPx,width.toFloat(),64f*density)
                        val previous=scrollOffsetPx
                        scrollOffsetPx=MarqueeMotion.advance(previous,stepPx,totalTravel)
                        if(scrollOffsetPx<previous) applyQueuedTextAtSeam()
                        invalidate()
                    } else {
                        val padStart = (18f * density).roundToInt()
                        val padEnd = (26f * density).roundToInt()
                        val availW = (width - padStart - padEnd).coerceAtLeast(32)
                        val usableH = (height.toFloat() - 6f * density).coerceAtLeast(16f)
                        val layout = ensureMultiLineLayout(availW)
                        val totalH = layout?.height?.toFloat() ?: 0f
                        val maxScroll = (totalH - usableH).coerceAtLeast(0f)

                        if (maxScroll <= 1f) {
                            verticalScrollPx = 0f
                            if (queuedText != null) {
                                applyQueuedTextAtSeam()
                                invalidate()
                            } else if (isStreamingLive) {
                                invalidate()
                            } else {
                                stopFrameLoop()
                                return
                            }
                        } else {
                            val vSpeed=(speedDpPerSec*0.34f*density).coerceIn(10f*density,38f*density)
                            val period=MarqueeMotion.period(totalH,usableH,layout?.getLineBottom(0)?.toFloat() ?: 8f*density)
                            val previous=verticalScrollPx
                            verticalScrollPx=MarqueeMotion.advance(previous,vSpeed*dt,period)
                            if(verticalScrollPx<previous) applyQueuedTextAtSeam()
                            invalidate()
                        }
                    }
                } else if (isStreamingLive) {
                    invalidate()
                } else {
                    stopFrameLoop()
                    return
                }
            }
            lastFrameNanos = frameTimeNanos
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private fun shouldRunFrames(): Boolean {
        if (!isAttachedToWindow || visibility != VISIBLE) return false
        if (isStreamingLive) return true
        return displayText.isNotEmpty()
    }

    private fun syncFrameLoop() {
        if (shouldRunFrames()) {
            if (!isRunningFrames) {
                isRunningFrames = true
                lastFrameNanos = 0L
                Choreographer.getInstance().postFrameCallback(frameCallback)
            }
        } else {
            stopFrameLoop()
        }
    }

    private fun stopFrameLoop() {
        if (isRunningFrames) {
            isRunningFrames = false
            lastFrameNanos = 0L
            Choreographer.getInstance().removeFrameCallback(frameCallback)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncFrameLoop()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        syncFrameLoop()
    }

    override fun onDetachedFromWindow() {
        stopFrameLoop()
        fontAnimator?.cancel()
        fontAnimator = null
        animatingTargetFontSp = null
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        applyEffectiveTextSize(currentFontSizeSp)
        if(oldw==0 && linesForFontSizeSp(currentFontSizeSp)==1) scrollOffsetPx=-w.toFloat()
        cachedMultiLayout = null
        cachedLayoutKey = ""
        fadeWidthPx = (24f * density).coerceAtMost(w * 0.14f)
        verticalFadePx = (8f * density).coerceAtMost(h * 0.18f)
        leftFadeShader = LinearGradient(
            0f, 0f, fadeWidthPx, 0f,
            Color.TRANSPARENT, Color.BLACK, Shader.TileMode.CLAMP
        )
        rightFadeShader = LinearGradient(
            w - fadeWidthPx, 0f, w.toFloat(), 0f,
            Color.BLACK, Color.TRANSPARENT, Shader.TileMode.CLAMP
        )
        topFadeShader = LinearGradient(
            0f, 0f, 0f, verticalFadePx,
            Color.TRANSPARENT, Color.BLACK, Shader.TileMode.CLAMP
        )
        bottomFadeShader = LinearGradient(
            0f, h - verticalFadePx, 0f, h.toFloat(),
            Color.BLACK, Color.TRANSPARENT, Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // 1. Translucent frosted strip from left edge to right edge (fixed comfortable height)
        val bgAlphaInt = (backdropAlpha * 255f).roundToInt().coerceIn(28, 235)
        bgPaint.color = ColorUtils.setAlphaComponent(backdropBaseColor, bgAlphaInt)
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        // Subtle hairline border top & bottom matching theme accent
        linePaint.color = ColorUtils.setAlphaComponent(accentColor, (backdropAlpha * 115f).roundToInt().coerceIn(25, 110))
        canvas.drawLine(0f, 0.5f, w, 0.5f, linePaint)
        canvas.drawLine(0f, h - 0.5f, w, h - 0.5f, linePaint)

        val lineCount = linesForFontSizeSp(currentFontSizeSp)

        // 2. Single-line smooth horizontal marquee OR multi-line word-wrapped teleprompter inside the same fixed strip
        if (displayText.isNotEmpty()) {
            if (lineCount == 1) {
                val saveCount = canvas.saveLayer(0f, 0f, w, h, null)
                val fm = textPaint.fontMetrics
                val baseline = (h - fm.ascent - fm.descent) * 0.5f
                val drawX = -scrollOffsetPx
                canvas.drawText(displayText, drawX, baseline, textPaint)
                if (scrollOffsetPx>=0f) {
                    val secondX = drawX+MarqueeMotion.period(textWidthPx,w,64f*density)
                    if (secondX < w) {
                        canvas.drawText(displayText, secondX, baseline, textPaint)
                    }
                }
                leftFadeShader?.let {
                    fadePaint.shader = it
                    canvas.drawRect(0f, 0f, fadeWidthPx, h, fadePaint)
                }
                rightFadeShader?.let {
                    fadePaint.shader = it
                    canvas.drawRect(w - fadeWidthPx, 0f, w, h, fadePaint)
                }
                canvas.restoreToCount(saveCount)
            } else {
                val padStart = (18f * density).roundToInt()
                val padEnd = (26f * density).roundToInt()
                val padVert = 3f * density
                val availW = (width - padStart - padEnd).coerceAtLeast(32)
                val usableH = (h - 2f * padVert).coerceAtLeast(16f)
                val layout = ensureMultiLineLayout(availW)
                if (layout != null) {
                    val saveCount = canvas.saveLayer(0f, 0f, w, h, null)
                    val contentH = layout.height.toFloat()
                    val topOffset = if (contentH < usableH) {
                        padVert + (usableH - contentH) * 0.5f
                    } else {
                        padVert - verticalScrollPx
                    }
                    canvas.save()
                    canvas.clipRect(0f, padVert * 0.5f, w, h - padVert * 0.5f)
                    canvas.save()
                    canvas.translate(padStart.toFloat(),topOffset)
                    layout.draw(canvas)
                    canvas.restore()
                    if(contentH>usableH) {
                        val period=MarqueeMotion.period(contentH,usableH,layout.getLineBottom(0).toFloat())
                        val nextTop=topOffset+period
                        if(nextTop<h) {
                            canvas.save()
                            canvas.translate(padStart.toFloat(),nextTop)
                            layout.draw(canvas)
                            canvas.restore()
                        }
                    }
                    canvas.restore()

                    if (contentH > usableH) {
                        if (verticalScrollPx > 1f) {
                            topFadeShader?.let {
                                fadePaint.shader = it
                                canvas.drawRect(0f, 0f, w, verticalFadePx, fadePaint)
                            }
                        }
                        bottomFadeShader?.let {
                            fadePaint.shader = it
                            canvas.drawRect(0f, h - verticalFadePx, w, h, fadePaint)
                        }
                    }
                    canvas.restoreToCount(saveCount)
                }
            }
        }

        // 3. Tiny live streaming pulse indicator on the left edge while AI generates tokens
        if (isStreamingLive) {
            val pulse = 0.45f + 0.55f * ((kotlin.math.sin(pulsePhase.toDouble()).toFloat() + 1f) * 0.5f)
            dotPaint.color = ColorUtils.setAlphaComponent(streamingDotColor, (pulse * 245f).roundToInt())
            val r = (3.2f * density).coerceAtLeast(2.5f)
            canvas.drawCircle(9f * density, h * 0.5f, r, dotPaint)
        }

        // 4. Subtle line-count badge (`2×`, `3×`, `4×`) on the top-right corner when >1 line active
        if (lineCount > 1) {
            val label = "${lineCount}×"
            val tw = badgePaint.measureText(label)
            canvas.drawText(label, w - tw - 6f * density, 11f * density, badgePaint)
        }
    }
}
