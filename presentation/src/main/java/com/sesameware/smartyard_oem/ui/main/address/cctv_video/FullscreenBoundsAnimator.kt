package com.sesameware.smartyard_oem.ui.main.address.cctv_video

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.FrameLayout
import kotlin.math.min
import kotlin.math.sqrt

/** A single video-only snapshot covers the endpoint switch. Never reparents the live player. */
internal class FullscreenBoundsAnimator {
    private val handler = Handler(Looper.getMainLooper())
    private var generation = 0
    private var copyInFlight = false
    private var cleanup: (() -> Unit)? = null

    fun finish() {
        generation++
        val release = cleanup
        cleanup = null
        release?.invoke()
    }

    fun animate(
        root: FrameLayout,
        video: View,
        surface: SurfaceView?,
        window: Window?,
        enabled: Boolean,
        destination: () -> View = { video },
        layoutReady: () -> Boolean = { true },
        awaitFrame: (() -> Unit) -> (() -> Unit),
        changeLayout: () -> Unit,
        onFinished: () -> Unit = {},
    ) {
        finish()
        val id = generation
        val start = bounds(root, video)
        // PixelCopy of the video Surface only: never includes debug logs, tokens or other UI.
        if (!enabled || copyInFlight ||
            window == null || (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0 ||
            !root.isAttachedToWindow || start.isEmpty || surface == null ||
            !surface.isShown || !surface.holder.surface.isValid
        ) {
            changeLayout()
            onFinished()
            return
        }
        // At most 1 MP / 4 MB, independent of screen size. No disk persistence.
        val scale = min(1.0, sqrt(1_000_000.0 / (surface.width.toDouble() * surface.height).coerceAtLeast(1.0)))
        val bitmap = try {
            Bitmap.createBitmap((surface.width * scale).toInt().coerceAtLeast(1),
                (surface.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        } catch (_: OutOfMemoryError) {
            changeLayout()
            onFinished()
            return
        }
        // PixelCopy cannot be cancelled. Its callback alone owns the bitmap until it completes.
        // A cancelled/timed-out request must not retain fragment/view closures in that callback.
        var copied: ((Int) -> Unit)? = null
        val captureTimeout = Runnable {
            if (generation == id) finish()
        }
        cleanup = {
            copied = null
            handler.removeCallbacks(captureTimeout)
            // A lifecycle cancellation still applies the requested endpoint exactly once.
            changeLayout()
            onFinished()
        }
        copied = capture@{ result ->
            handler.removeCallbacks(captureTimeout)
            copied = null
            if (result != PixelCopy.SUCCESS || generation != id || !root.isAttachedToWindow) {
                bitmap.recycle()
                if (generation == id) {
                    cleanup = null
                    changeLayout()
                    onFinished()
                }
                return@capture
            }
            var frameBitmap: Bitmap? = bitmap
            val displayedBounds = RectF(start)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            val fittedBounds = RectF()
            val image = object : View(root.context) {
                override fun onDraw(canvas: Canvas) {
                    val frame = frameBitmap ?: return
                    val fit = min(displayedBounds.width() / frame.width, displayedBounds.height() / frame.height)
                    val cx = displayedBounds.centerX()
                    val cy = displayedBounds.centerY()
                    fittedBounds.set(cx - frame.width * fit / 2,
                        cy - frame.height * fit / 2, cx + frame.width * fit / 2,
                        cy + frame.height * fit / 2)
                    canvas.drawBitmap(frame, null, fittedBounds, paint)
                }
            }.apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
            val cover = FrameLayout(root.context).apply {
                setBackgroundColor(Color.BLACK)
                isClickable = true
                addView(image, FrameLayout.LayoutParams(-1, -1))
            }
            root.addView(cover, FrameLayout.LayoutParams(-1, -1))
            fun place(rect: Rect) {
                displayedBounds.set(rect)
                image.invalidate()
            }
            place(start)
            var animator: ValueAnimator? = null
            var observer: ViewTreeObserver? = null
            var listener: ViewTreeObserver.OnPreDrawListener? = null
            var cancelFrame: (() -> Unit)? = null
            var animated = false
            var rendered = false
            var surfaceRecreated = false
            val surfaceCallback = object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) = Unit
                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
                override fun surfaceDestroyed(holder: SurfaceHolder) {
                    surfaceRecreated = true
                    rendered = false
                }
            }
            surface.holder.addCallback(surfaceCallback)
            fun reveal() {
                if (generation == id && animated && rendered) finish()
            }
            val timeout = Runnable { if (generation == id) finish() }
            val detached = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit
                override fun onViewDetachedFromWindow(v: View) { if (generation == id) finish() }
            }
            cleanup = {
                animator?.removeAllListeners()
                animator?.cancel()
                listener?.let { if (observer?.isAlive == true) observer?.removeOnPreDrawListener(it) }
                surface.holder.removeCallback(surfaceCallback)
                cancelFrame?.invoke()
                cancelFrame = null
                handler.removeCallbacks(timeout)
                root.removeOnAttachStateChangeListener(detached)
                frameBitmap = null
                root.removeView(cover)
                // Do not recycle a bitmap that may still be referenced by a RenderThread display list.
                onFinished()
            }
            root.addOnAttachStateChangeListener(detached)
            // Also bounds waiting for layout or a stalled/paused renderer. Never block pre-draw.
            handler.postDelayed(timeout, 1000L)
            cancelFrame = awaitFrame {
                if (generation == id) {
                    rendered = true
                    reveal()
                }
            }
            changeLayout()
            val preDraw = ViewTreeObserver.OnPreDrawListener {
                if (layoutReady() && !root.isLayoutRequested) {
                    listener?.let { if (observer?.isAlive == true) observer?.removeOnPreDrawListener(it) }
                    listener = null
                    val end = bounds(root, destination())
                    // A geometry-only resize retains the last rendered buffer and does not emit
                    // ExoPlayer's first-frame event. Only a recreated surface needs a new frame.
                    if (surface.holder.surface.isValid && !surfaceRecreated) rendered = true
                    if (end.isEmpty) {
                        finish()
                    } else {
                        animator = ValueAnimator.ofFloat(0f, 1f).apply {
                            duration = 220L
                            interpolator = AccelerateDecelerateInterpolator()
                            addUpdateListener {
                                val f = it.animatedValue as Float
                                fun lerp(a: Int, b: Int) = (a + (b - a) * f).toInt()
                                place(Rect(lerp(start.left, end.left), lerp(start.top, end.top),
                                    lerp(start.right, end.right), lerp(start.bottom, end.bottom)))
                            }
                            addListener(object : AnimatorListenerAdapter() {
                                override fun onAnimationEnd(animation: Animator) {
                                    animated = true
                                    reveal()
                                }
                            })
                            start()
                        }
                    }
                }
                true
            }
            listener = preDraw
            observer = root.viewTreeObserver
            observer?.addOnPreDrawListener(preDraw)
            root.invalidate()
        }
        handler.postDelayed(captureTimeout, 250L)
        copyInFlight = true
        try {
            PixelCopy.request(surface, bitmap, { result ->
                copyInFlight = false
                val callback = copied
                if (callback == null) bitmap.recycle() else callback(result)
            }, handler)
        } catch (_: IllegalArgumentException) {
            copyInFlight = false
            copied?.invoke(PixelCopy.ERROR_SOURCE_INVALID)
        } catch (_: SecurityException) {
            copyInFlight = false
            copied?.invoke(PixelCopy.ERROR_SOURCE_INVALID)
        }
    }

    private fun bounds(root: View, view: View): Rect {
        val origin = IntArray(2)
        val position = IntArray(2)
        root.getLocationInWindow(origin)
        view.getLocationInWindow(position)
        return Rect(position[0] - origin[0], position[1] - origin[1],
            position[0] - origin[0] + view.width, position[1] - origin[1] + view.height)
    }
}
