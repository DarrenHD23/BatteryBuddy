package com.example.fiskertemp

// ---------------------------------------------------------------------------
// Android app: read battery values from the Fisker Ocean BMS through a
// vLinker FD+ (ELM327/STN-compatible, dual-mode Bluetooth 3.0 + BLE 4.0).
//
// The FD+ advertises two ways:
//   "vLinker FD-Android"  -> Bluetooth Classic (SPP)   <- tried first
//   "vLinker FD-iOS"      -> Bluetooth LE (GATT)       <- used as fallback / when selected
// Pair "vLinker FD-Android" in Android's Bluetooth settings (PIN 1234 or 0000 if asked).
// If it doesn't show up, use "Scan BLE" in the app to find the BLE one.
//
// AndroidManifest.xml needs:
//   <uses-permission android:name="android.permission.BLUETOOTH" android:maxSdkVersion="30"/>
//   <uses-permission android:name="android.permission.BLUETOOTH_ADMIN" android:maxSdkVersion="30"/>
//   <uses-permission android:name="android.permission.BLUETOOTH_CONNECT"/>
//   <uses-permission android:name="android.permission.BLUETOOTH_SCAN"
//                    android:usesPermissionFlags="neverForLocation"/>
//   <uses-permission android:name="android.permission.ACCESS_FINE_LOCATION" android:maxSdkVersion="30"/>
//
// The BMS address (ATSH7E1 / ATCRA7E9) and the DIDs in PRESETS come from the
// Fisker-Ocean-Apps community repo and have not been verified by me against a
// car. Check each reading against the car's own display before trusting it.
// This app only sends read requests (service 01 / 22).
//
// NOTE: I could not test this with a physical FD+, so the transport code
// (especially the BLE fallback) is untested on real hardware.
// ---------------------------------------------------------------------------

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.*
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.app.AlertDialog
import android.content.res.ColorStateList
import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import android.net.Uri
import android.content.Intent
import android.content.IntentFilter
import java.io.File
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.util.TypedValue
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RadialGradient
import android.graphics.Shader
import android.content.ComponentName
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.view.KeyEvent
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.*
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/** A picture drawn to fill its bounds (cropped, never stretched), with a dark layer on top so text stays readable. */
/** Shows a picture under a fixed 9:16 frame; drag and pinch move it. [render] gives exactly the framed part as 1080 x 1920. */
class CropView(ctx: Context, private val bmp: Bitmap) : View(ctx) {
    private val frame = RectF()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dim = Paint().apply { color = Color.argb(170, 0, 0, 0) }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.WHITE; strokeWidth = 3f }
    private var minS = 1f; private var s = 1f; private var tx = 0f; private var ty = 0f
    private var lx = 0f; private var ly = 0f; private var dragging = false
    private val scaler = android.view.ScaleGestureDetector(ctx, object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: android.view.ScaleGestureDetector): Boolean {
            val ns = (s * d.scaleFactor).coerceIn(minS, minS * 6f)
            val k = ns / s
            tx = d.focusX - (d.focusX - tx) * k; ty = d.focusY - (d.focusY - ty) * k
            s = ns; clamp(); invalidate(); return true
        }
    })

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        val m = 16f * resources.displayMetrics.density
        val aw = w - 2 * m; val ah = h - 2 * m
        val fw: Float; val fh: Float
        if (aw / ah > 1080f / 1920f) { fh = ah; fw = ah * 1080f / 1920f } else { fw = aw; fh = aw * 1920f / 1080f }
        frame.set((w - fw) / 2f, (h - fh) / 2f, (w + fw) / 2f, (h + fh) / 2f)
        minS = maxOf(frame.width() / bmp.width, frame.height() / bmp.height)
        reset()
    }

    fun reset() {
        s = minS
        tx = frame.centerX() - bmp.width * s / 2f; ty = frame.centerY() - bmp.height * s / 2f
        clamp(); invalidate()
    }

    private fun clamp() {
        tx = tx.coerceIn(frame.right - bmp.width * s, frame.left)
        ty = ty.coerceIn(frame.bottom - bmp.height * s, frame.top)
    }

    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        scaler.onTouchEvent(e)
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> { lx = e.x; ly = e.y; dragging = true }
            android.view.MotionEvent.ACTION_POINTER_DOWN -> dragging = false
            android.view.MotionEvent.ACTION_POINTER_UP -> { dragging = false }
            android.view.MotionEvent.ACTION_MOVE -> if (dragging && e.pointerCount == 1 && !scaler.isInProgress) {
                tx += e.x - lx; ty += e.y - ly; lx = e.x; ly = e.y; clamp(); invalidate()
            } else if (e.pointerCount == 1 && !scaler.isInProgress) { lx = e.x; ly = e.y; dragging = true }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> dragging = false
        }
        return true
    }

    override fun onDraw(c: Canvas) {
        c.save(); c.translate(tx, ty); c.scale(s, s); c.drawBitmap(bmp, 0f, 0f, paint); c.restore()
        val w = width.toFloat(); val h = height.toFloat()
        c.drawRect(0f, 0f, w, frame.top, dim); c.drawRect(0f, frame.bottom, w, h, dim)
        c.drawRect(0f, frame.top, frame.left, frame.bottom, dim); c.drawRect(frame.right, frame.top, w, frame.bottom, dim)
        c.drawRect(frame, line)
    }

    fun render(): Bitmap {
        val l = (frame.left - tx) / s; val t = (frame.top - ty) / s
        val src = android.graphics.Rect(l.toInt().coerceAtLeast(0), t.toInt().coerceAtLeast(0),
            (l + frame.width() / s).toInt().coerceAtMost(bmp.width), (t + frame.height() / s).toInt().coerceAtMost(bmp.height))
        val out = Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(bmp, src, android.graphics.Rect(0, 0, 1080, 1920), paint)
        return out
    }
}

class CoverDrawable(private val bmp: android.graphics.Bitmap, private val scrim: Int, private val owner: View? = null) : android.graphics.drawable.Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val src = android.graphics.Rect()

    override fun draw(c: Canvas) {
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0) return
        val bw = bmp.width.toFloat()
        val bh = bmp.height.toFloat()
        // In split screen the window is only a part of the screen: show that part of the picture as it looks full screen (not the picture re-fitted to the small window)
        var fw = 0; var fh = 0; var ox = 0; var oy = 0
        val act = owner?.context as? android.app.Activity
        if (owner != null && act != null && act.isInMultiWindowMode && android.os.Build.VERSION.SDK_INT >= 30) try {
            val fb = act.windowManager.maximumWindowMetrics.bounds
            val loc = IntArray(2); owner.getLocationOnScreen(loc)
            if (fb.width() > 0 && fb.height() > 0) { fw = fb.width(); fh = fb.height(); ox = loc[0] - fb.left; oy = loc[1] - fb.top }
        } catch (e: Exception) { fw = 0 }
        val refW = if (fw > 0) fw else b.width()
        val refH = if (fw > 0) fh else b.height()
        val boundsRatio = refW.toFloat() / refH
        val cropW: Float
        val cropH: Float
        if (boundsRatio > bw / bh) { cropW = bw; cropH = bw / boundsRatio } else { cropH = bh; cropW = bh * boundsRatio }
        val l0 = (bw - cropW) / 2f
        val t0 = (bh - cropH) / 2f
        if (fw > 0) {
            val k = cropW / fw                                  // bitmap pixels per screen pixel
            val l = (l0 + ox * k).coerceIn(0f, bw - 1f); val t = (t0 + oy * k).coerceIn(0f, bh - 1f)
            val r = (l + b.width() * k).coerceIn(l + 1f, bw); val bt = (t + b.height() * k).coerceIn(t + 1f, bh)
            src.set(l.toInt(), t.toInt(), r.toInt(), bt.toInt())
        } else {
            src.set(l0.toInt(), t0.toInt(), (l0 + cropW).toInt(), (t0 + cropH).toInt())
        }
        c.drawBitmap(bmp, src, b, paint)
        c.drawColor(scrim)
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(cf: android.graphics.ColorFilter?) { paint.colorFilter = cf }
    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity(): Int = android.graphics.PixelFormat.OPAQUE
}

/** Liquid-glass button: soft drop shadow, a frosted translucent fill (tinted when [tint] is given, with a glow), a bright
 *  specular highlight across the top and a rim that is brightest at the upper left and lower right. [u] is one dp in pixels. */
fun drawLiquidGlass(c: Canvas, p: Paint, r: RectF, cr: Float, u: Float, tint: Int?, base: Int = Color.WHITE) {
    p.shader = null; p.style = Paint.Style.FILL; p.pathEffect = null
    p.color = Color.argb(70, 0, 0, 0)
    c.drawRoundRect(RectF(r.left, r.top + 3f * u, r.right, r.bottom + 3f * u), cr, cr, p)
    if (tint != null) {
        val tr = Color.red(tint); val tg = Color.green(tint); val tb = Color.blue(tint)
        p.color = Color.argb(34, tr, tg, tb); c.drawRoundRect(RectF(r.left - 5f * u, r.top - 5f * u, r.right + 5f * u, r.bottom + 5f * u), cr + 4f * u, cr + 4f * u, p)
        p.color = Color.argb(50, tr, tg, tb); c.drawRoundRect(RectF(r.left - 2f * u, r.top - 2f * u, r.right + 2f * u, r.bottom + 2f * u), cr + 2f * u, cr + 2f * u, p)
    }
    val cols = if (tint != null) intArrayOf(Color.argb(150, Color.red(tint), Color.green(tint), Color.blue(tint)), Color.argb(70, Color.red(tint), Color.green(tint), Color.blue(tint)), Color.argb(105, Color.red(tint), Color.green(tint), Color.blue(tint)))
        else intArrayOf(Color.argb(78, Color.red(base), Color.green(base), Color.blue(base)), Color.argb(20, Color.red(base), Color.green(base), Color.blue(base)), Color.argb(42, Color.red(base), Color.green(base), Color.blue(base)))
    p.shader = LinearGradient(r.left, r.top, r.right, r.bottom, cols, floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
    c.drawRoundRect(r, cr, cr, p); p.shader = null
    // specular highlight across the top
    val hl = RectF(r.left + r.width() * 0.09f, r.top + 1.6f * u, r.right - r.width() * 0.09f, r.top + r.height() * 0.46f)
    p.shader = LinearGradient(0f, hl.top, 0f, hl.bottom, Color.argb(120, 255, 255, 255), Color.argb(0, 255, 255, 255), Shader.TileMode.CLAMP)
    c.drawRoundRect(hl, cr * 0.8f, cr * 0.8f, p); p.shader = null
    // rim
    p.style = Paint.Style.STROKE; p.strokeWidth = 1.3f * u
    p.shader = LinearGradient(r.left, r.top, r.right, r.bottom,
        intArrayOf(Color.argb(235, 255, 255, 255), Color.argb(26, 255, 255, 255), Color.argb(26, 255, 255, 255), Color.argb(170, 255, 255, 255)),
        floatArrayOf(0f, 0.4f, 0.6f, 1f), Shader.TileMode.CLAMP)
    c.drawRoundRect(RectF(r.left + 0.65f * u, r.top + 0.65f * u, r.right - 0.65f * u, r.bottom - 0.65f * u), cr, cr, p)
    p.shader = null; p.style = Paint.Style.FILL
}

// heated-seat icon geometry (unit square), traced from the chosen design
val SEAT_OUTLINE = floatArrayOf(
    0.118f, 0.083f, 0.107f, 0.096f, 0.100f, 0.132f, 0.106f, 0.198f, 0.111f, 0.213f, 0.112f, 0.229f, 0.225f, 0.637f, 0.231f, 0.651f, 0.237f, 0.677f, 0.256f, 0.726f, 0.288f, 0.777f, 0.325f, 0.808f, 0.350f, 0.820f, 0.361f, 0.821f, 0.371f, 0.827f, 0.767f, 0.827f, 0.794f, 0.812f, 0.820f, 0.780f, 0.837f, 0.741f, 0.851f, 0.699f, 0.859f, 0.655f, 0.858f, 0.637f, 0.853f, 0.628f, 0.837f, 0.616f, 0.818f, 0.610f, 0.750f, 0.610f, 0.593f, 0.636f, 0.579f, 0.641f, 0.562f, 0.641f, 0.544f, 0.647f, 0.526f, 0.647f, 0.506f, 0.654f, 0.422f, 0.654f, 0.400f, 0.639f, 0.396f, 0.628f, 0.395f, 0.591f, 0.385f, 0.526f, 0.359f, 0.453f, 0.340f, 0.418f, 0.315f, 0.380f, 0.236f, 0.285f, 0.239f, 0.231f, 0.235f, 0.201f, 0.223f, 0.165f, 0.211f, 0.139f, 0.194f, 0.116f, 0.162f, 0.088f, 0.141f, 0.080f, 0.124f, 0.080f
)
val SEAT_WAVES = arrayOf(
    floatArrayOf(0.518f, 0.205f, 0.516f, 0.218f, 0.512f, 0.230f, 0.506f, 0.243f, 0.500f, 0.255f, 0.495f, 0.267f, 0.490f, 0.280f, 0.488f, 0.292f, 0.488f, 0.305f, 0.490f, 0.317f, 0.494f, 0.330f, 0.498f, 0.342f, 0.503f, 0.354f, 0.507f, 0.367f, 0.508f, 0.379f, 0.508f, 0.392f, 0.505f, 0.404f, 0.500f, 0.417f, 0.494f, 0.429f, 0.488f, 0.441f, 0.483f, 0.454f, 0.479f, 0.466f, 0.478f, 0.479f, 0.479f, 0.491f, 0.482f, 0.503f, 0.486f, 0.516f, 0.491f, 0.528f, 0.495f, 0.541f, 0.498f, 0.553f, 0.499f, 0.566f, 0.497f, 0.578f),
    floatArrayOf(0.629f, 0.187f, 0.627f, 0.199f, 0.623f, 0.211f, 0.618f, 0.224f, 0.612f, 0.236f, 0.606f, 0.249f, 0.602f, 0.261f, 0.599f, 0.274f, 0.599f, 0.286f, 0.601f, 0.298f, 0.605f, 0.311f, 0.609f, 0.323f, 0.614f, 0.336f, 0.618f, 0.348f, 0.620f, 0.361f, 0.619f, 0.373f, 0.617f, 0.385f, 0.612f, 0.398f, 0.606f, 0.410f, 0.600f, 0.423f, 0.595f, 0.435f, 0.591f, 0.448f, 0.589f, 0.460f, 0.590f, 0.472f, 0.593f, 0.485f, 0.597f, 0.497f, 0.602f, 0.510f, 0.607f, 0.522f, 0.610f, 0.535f, 0.611f, 0.547f, 0.609f, 0.559f),
    floatArrayOf(0.741f, 0.169f, 0.739f, 0.181f, 0.735f, 0.194f, 0.729f, 0.206f, 0.723f, 0.219f, 0.718f, 0.231f, 0.713f, 0.244f, 0.711f, 0.256f, 0.711f, 0.268f, 0.713f, 0.281f, 0.716f, 0.293f, 0.721f, 0.306f, 0.726f, 0.318f, 0.729f, 0.331f, 0.731f, 0.343f, 0.731f, 0.355f, 0.728f, 0.368f, 0.723f, 0.380f, 0.718f, 0.393f, 0.711f, 0.405f, 0.706f, 0.418f, 0.702f, 0.430f, 0.701f, 0.442f, 0.702f, 0.455f, 0.705f, 0.467f, 0.709f, 0.480f, 0.714f, 0.492f, 0.718f, 0.505f, 0.721f, 0.517f, 0.722f, 0.529f, 0.721f, 0.542f)
)

/** Fisker's 14 paint colours: name and the colour the car drawings use. */
/** Swatch colours for the 14 paints, as the 3D car shows them (same order as CAR_PAINTS). */
val CAR_PAINT_SWATCH = listOf("#4b627b","#121a25","#245c99","#e7e8e3","#69747d","#202e40","#d7e0e9","#10151b","#a51e2c","#4d5c50","#a5adb6","#d36529","#485247","#a28368").map { Color.parseColor(it) }

/** The 3D car's wheel designs (ids as in the model): id and name. */
val CAR_WHEELS = listOf("F3A_22" to "22 in F3a SlipStream", "F3B_22" to "22 in F3b SlipStream Black", "F5A_22" to "22 in F5a AirGlider", "F5B_22" to "22 in F5b AirGlider Black", "F6_22" to "22 in F6 Vortex", "F7_20" to "20 in F7 AeroStealth")

val CAR_PAINTS = listOf(
        "Big Sur Blue" to 0xFF1A2130.toInt(), "Black Pearl" to 0xFF17181D.toInt(), "Blue Planet" to 0xFF2A4163.toInt(), "Great White" to 0xFFE6E8EA.toInt(),
        "Horizon Grey" to 0xFF2F3038.toInt(), "Mariana" to 0xFF1D4F7E.toInt(), "Marine Layer" to 0xFFE0E1DA.toInt(), "Night Drive" to 0xFF1A1A1A.toInt(),
        "Red Planet" to 0xFF7F1510.toInt(), "Sea Grass" to 0xFF222B27.toInt(), "Silver Lining" to 0xFF9DB1C9.toInt(), "Solar Orange" to 0xFFC4502A.toInt(),
        "Stealth Green" to 0xFF161F1B.toInt(), "Sun Soaked" to 0xFFC9B0A3.toInt())

/** Process-wide: the startup preset has been put in place for this run of the app. */
object StartupFlag { @Volatile var done = false }


/** TEMPORARY test card for the cruise control: a speedometer glyph, the event, the set speed and the raw values the car sent. */
/** A view that is moved by dragging it and resized by dragging its bottom right corner (scaled around its centre). */
open class DragView(ctx: Context) : View(ctx) {
    var onTouching: ((Boolean) -> Unit)? = null
    var onMoved: (() -> Unit)? = null
    private var downX = 0f; private var downY = 0f; private var startTx = 0f; private var startTy = 0f; private var startScale = 1f
    private var resizing = false

    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                downX = e.rawX; downY = e.rawY; startTx = translationX; startTy = translationY; startScale = scaleX
                resizing = e.x > width * 0.78f && e.y > height * 0.55f
                onTouching?.invoke(true); parent?.requestDisallowInterceptTouchEvent(true)
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                val dx = e.rawX - downX; val dy = e.rawY - downY
                if (resizing) { val sc = (startScale + dx / width).coerceIn(0.4f, 3f); scaleX = sc; scaleY = sc }
                else { translationX = startTx + dx; translationY = startTy + dy }
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> { onMoved?.invoke(); onTouching?.invoke(false) }
        }
        return true
    }
}

/** When the dashboard first appeared after the app started (for the staged start). */
object StartStage { @JvmField var t0 = 0L; @JvmField var seen = -1 }
