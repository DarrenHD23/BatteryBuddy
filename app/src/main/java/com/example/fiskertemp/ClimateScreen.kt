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

/**
 * The Climate screen: a full-window, read-only picture of what the car's A/C unit reports (CAN 0x373, steering wheel 0x386).
 * Nothing here sends anything to the car; the controls are state indicators only.
 */
class ClimateScreenView(ctx: Context) : View(ctx) {
    var snap: CanSnapshot = CanSnapshot()
        set(v) { field = v; invalidate() }
    var fahrenheit = false
        set(v) { field = v; invalidate() }
    var onClose: (() -> Unit)? = null
    var fanControl = false                       // test: show - / + for the fan (sends CAN frames)
        set(v) { field = v; invalidate() }
    var onFan: ((Int) -> Unit)? = null
    var onWheel: (() -> Unit)? = null
    var onRearDefrost: ((Boolean) -> Unit)? = null     // true = switch the rear window heater on
    private var fanPend = -1; private var fanPendAt = 0L
    private val wheelRect = RectF()
    private val fanMinus = RectF()
    private val fanPlus = RectF()
    private val fanSegs = ArrayList<RectF>()
    private val tempBtns = ArrayList<RectF>()          // driver -, driver +, passenger -, passenger +
    var onTempTap: (() -> Unit)? = null
    var onTemp: ((Boolean, Int) -> Unit)? = null     // driver?, +1 / -1 (half a degree each)
    var onMode: ((Int) -> Unit)? = null              // air direction 1..5
    var onButton: ((Int) -> Unit)? = null            // 0 A/C, 1 defrost, 2 recirculation, 3 sync, 4 auto
    private val btnRects = ArrayList<RectF>()          // the function tiles that are buttons: A/C (0), defrost (2), recirculation (4), sync (5), auto (6)
    private val modeRects = ArrayList<RectF>()
    // left to right, in every layout: Feet + Screen sits beside Screen, and the whole row mirrors for right-hand drive
    private val modeOrder: IntArray get() = if (rhd) intArrayOf(3, 2, 1, 4, 5) else intArrayOf(5, 4, 1, 2, 3)
    private val tempBtnInfo = ArrayList<Pair<Boolean, Int>>()
    var compact = false                               // Layout 2: a short panel under the cards: the two temperatures and the function tiles only
        set(v) { if (field != v) { field = v; invalidate() } }
    var newIcons = true                               // Settings: the regular Climate screens use the Minimal icon set (off: "Use the original icons"); not used by the Minimal screens
    var btnMode = 0                                   // Settings: the climate buttons show 0 icon + text, 1 icon only (larger), 2 text only
    var inlinePanel = false                           // Layout 2: this is the automatic panel under the cards (no close X)
    private var stage = 0                             // 0 full (dials and car), 1 buttons (- temp +), 2 short version; chosen from the height
    private val closeSmall = RectF(); private val closeSmall2 = RectF()
    var mini = false                                  // Layout 2, a 2/3 split: the whole climate screen drawn smaller (about 390 dp worth of layout) so it fits the short panel
        set(v) { if (field != v) { field = v; invalidate() } }
    var l2 = false                                    // Layout 2: one Close button, dials follow the drive side, seat heating buttons
        set(v) { if (field != v) { field = v; invalidate() } }
    var rhd = false                                   // right-hand drive: the driver's dial is on the right (Layout 2 only)
        set(v) { if (field != v) { field = v; invalidate() } }
    var car3d = true                                  // Settings (Layout 2): the 3D Ocean seen from above instead of the drawn car; the cabin graphic stays
    var l1Car3d = false                               // Settings (Layout 1): the 3D car replaces the Trip Information, and the climate screen uses it too
    private val use3d get() = (l2 && car3d) || l1Car3d
    private val rhdSide get() = rhd && (l2 || l1Car3d)
    private val C3F = minOf(300f / 311.76f, 676f * 0.88f / 695.88f)      // the 3D car's picture squeezed into the same box as the drawn car
    private val c3Dest = RectF(-5.88f, -166.55f, 305.88f, 529.33f)
    private val c3Paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val c3Mask by lazy { android.graphics.BitmapFactory.decodeResource(resources, R.drawable.climate_mask) }
    private val c3Trim by lazy { android.graphics.BitmapFactory.decodeResource(resources, R.drawable.climate_trim) }
    private val c3BodyRaw by lazy { android.graphics.BitmapFactory.decodeResource(resources, R.drawable.climate_body) }
    private var c3Body: Bitmap? = null; private var c3BodyIdx = -1
    private fun c3BodyFor(idx: Int): Bitmap {
        c3Body?.let { if (c3BodyIdx == idx) return it }
        val b0 = c3BodyRaw; val w = b0.width; val h = b0.height
        val px = IntArray(w * h); b0.getPixels(px, 0, w, 0, 0, w, h)
        val pc = paints[idx].second
        val pr = Color.red(pc); val pg = Color.green(pc); val pb = Color.blue(pc)
        for (i in px.indices) {
            val c = px[i]; val a = c ushr 24
            if (a == 0) continue
            val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c)
            val mx = maxOf(r, g, b); val mn = minOf(r, g, b)
            val sat = if (mx == 0) 0f else (mx - mn) / mx.toFloat()
            val lum = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
            if (sat > 0.2f || lum < 0.3f) continue
            val wgt = (((lum - 0.3f) / 0.12f).coerceIn(0f, 1f)) * (1f - ((sat - 0.1f) / 0.1f).coerceIn(0f, 1f))
            val shade = (lum / 0.55f).coerceIn(0.3f, 1.6f)        // a little brighter than before: the paint colour is the same, the shading is lifted
            val nr = (pr * shade).coerceIn(0f, 255f); val ng = (pg * shade).coerceIn(0f, 255f); val nb = (pb * shade).coerceIn(0f, 255f)
            px[i] = (a shl 24) or ((r + (nr - r) * wgt).toInt() shl 16) or ((g + (ng - g) * wgt).toInt() shl 8) or (b + (nb - b) * wgt).toInt()
        }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); out.setPixels(px, 0, w, 0, 0, w, h)
        c3Body = out; c3BodyIdx = idx
        return out
    }
    var sheet = false                                 // split screen + Minimal: shown as a bottom sheet that slides up and is swiped down from the top centre
        set(v) {
            if (field == v) return
            field = v
            if (v) {
                outlineProvider = object : android.view.ViewOutlineProvider() {
                    override fun getOutline(view: View, o: android.graphics.Outline) { val r = dp(26f); o.setRoundRect(0, 0, view.width, (view.height + r).toInt(), r) }
                }
                clipToOutline = false; elevation = dp(20f)       // a shadow around the top and sides: the sheet looks raised above the dashboard
            } else { elevation = 0f; outlineProvider = android.view.ViewOutlineProvider.BACKGROUND }
        }
    var onSwipeDown: (() -> Unit)? = null
    var swipeClose = false                            // Settings (split screen + Minimal only): no close button and no swipe to close; the Climate button closes it
    private val noX: Boolean get() = swipeClose && minimal && splitMin
    var splitMin = false                              // split screen + Minimal (sheet or a moved / resized card): swipe down to close, no maximize / restore, title group beside the close button
    var dragBase = 0f
    /** Layout 5: the Climate screen itself stays hidden; the Seats key brings up only its heated seat pop-up. */
    var seatOnly = false
    fun showSeatsOnly() { seatOnly = true; seatPanelOpen = true; seatPanelTouch = System.currentTimeMillis(); visibility = View.VISIBLE; bringToFront(); invalidate() }
    private fun closeSeatOnly() { seatOnly = false; seatPanelOpen = false; carZones.clear(); allowHide = true; visibility = View.GONE; allowHide = false }
    var allowHide = false                             // set by the paths that really mean to close the sheet; nothing else may hide it
    var onBlockedHide: (() -> Unit)? = null
    var splitWin = false                              // the window is a split-screen size (set when the screen is placed): the original screens are protected there too
    var onVisChange: ((Int) -> Unit)? = null
    override fun setVisibility(v: Int) {
        if (((sheet || splitMin) && minimal || splitWin) && v != View.VISIBLE && visibility == View.VISIBLE && !allowHide) { onBlockedHide?.invoke(); return }
        if (v != visibility) onVisChange?.invoke(v)
        super.setVisibility(v)
    }
    private var dragY0 = 0f; private var dragX0 = 0f; private var dragCand = false; private var dragOn = false
    var minimal = false                               // Settings: "Use Minimal Climate screens" (default off): the icon layout instead of the original screens
    var hideSeatIcons = false                         // Settings: no seat buttons outside the car (the seats in the car drawing still work)
        set(v) { if (field != v) { field = v; invalidate() } }
    var onSeat: ((Int, Int) -> Unit)? = null          // seat heating: which (0 driver, 1 passenger, 2 rear left, 3 rear right), new level 0..3
    private val seatRects = ArrayList<RectF>()
    private val seatWho = ArrayList<Int>()
    private val seatOver = IntArray(4) { -1 }
    private val seatOverAt = LongArray(4)
    var floating = false                              // full-screen mode: a rounded panel instead of the whole window
        set(v) { field = v; invalidate() }
    var bgColor = Color.parseColor("#0B0F1A")          // solid, from the dashboard's current background
    var bgTopColor = Color.parseColor("#050A14")       // the top of that gradient
    var onMax: (() -> Unit)? = null; var onRestore: (() -> Unit)? = null; var maximized = false
    /** The maximize and restore buttons (the full screen version of the header): the left edge of the pair is [left]. */
    private fun maxRestAt(left: Float, cy: Float, bsz: Float) {
        maxRect.set(left, cy - bsz / 2f, left + bsz, cy + bsz / 2f); restRect.set(left + bsz + dp(6f), cy - bsz / 2f, left + 2 * bsz + dp(6f), cy + bsz / 2f)
        for (r in listOf(maxRect, restRect)) {
            p.style = Paint.Style.FILL; p.color = Color.argb(40, 255, 255, 255); canvas.drawRoundRect(r, r.width() * 0.3f, r.width() * 0.3f, p)
            stroke(Color.argb(100, 255, 255, 255), 1.2f); canvas.drawRoundRect(r, r.width() * 0.3f, r.width() * 0.3f, p)
        }
        val ga = bsz * 0.22f
        stroke(if (maximized) ink(110) else ink(), 1.9f)
        canvas.drawRoundRect(maxRect.centerX() - ga, maxRect.centerY() - ga, maxRect.centerX() + ga, maxRect.centerY() + ga, 2f * d, 2f * d, p)
        stroke(if (maximized) ink() else ink(110), 1.9f)
        val rc = restRect.centerX(); val rcy = restRect.centerY(); val sa = ga * 0.78f
        canvas.drawRoundRect(rc - ga, rcy - ga + sa * 0.5f, rc + sa * 0.5f, rcy + ga, 2f * d, 2f * d, p)
        canvas.drawRoundRect(rc - sa * 0.5f, rcy - ga, rc + ga, rcy + sa * 0.5f, 2f * d, 2f * d, p)
    }
    private val maxRect = RectF(); private val restRect = RectF()
    var onPower: ((Boolean) -> Unit)? = null        // true = turn the climate system on, false = shut it down
    private val powerRect = RectF()
    // two fixed gradients of the car drawing, made once instead of on every frame
    private val gradBody3 by lazy { LinearGradient(0f, -10f, 0f, 460f, 0xFF22345A.toInt(), 0xFF172746.toInt(), Shader.TileMode.CLAMP) }     // the brighter cabin of the 3D car
    private val gradRoof3 by lazy { LinearGradient(0f, 64f, 0f, 134f, 0xFF3B5282.toInt(), 0xFF213560.toInt(), Shader.TileMode.CLAMP) }
    private val gradBody by lazy { LinearGradient(0f, -10f, 0f, 460f, 0xFF14213B.toInt(), 0xFF0B1426.toInt(), Shader.TileMode.CLAMP) }
    private val gradRoof by lazy { LinearGradient(0f, 64f, 0f, 134f, 0xFF26375A.toInt(), 0xFF121D35.toInt(), Shader.TileMode.CLAMP) }
    private var lastFanTap = 0L
    private val fanRect = RectF(); private val rearRect = RectF()
    private var noticeText = ""; private var noticeAt = 0L

    /** A short message that stays 3 s, then fades out. */
    private fun showNotice(t: String) { noticeText = t; noticeAt = System.currentTimeMillis(); invalidate() }
    private fun drawNotice(cx: Float, cy: Float, maxW: Float) {
        if (noticeText.isEmpty()) return
        val age = System.currentTimeMillis() - noticeAt
        if (age > 3500) { noticeText = ""; return }
        val a = if (age < 3000) 1f else 1f - (age - 3000) / 500f
        p.typeface = Typeface.DEFAULT_BOLD; p.textSize = dp(14f)
        val tw = minOf(p.measureText(noticeText), maxW - dp(40f))
        val r = RectF(cx - tw / 2 - dp(18f), cy - dp(22f), cx + tw / 2 + dp(18f), cy + dp(22f))
        p.style = Paint.Style.FILL; p.color = Color.argb((235 * a).toInt(), 18, 22, 34); canvas.drawRoundRect(r, dp(22f), dp(22f), p)
        stroke(Color.argb((200 * a).toInt(), Color.red(on), Color.green(on), Color.blue(on)), 1.5f); canvas.drawRoundRect(r, dp(22f), dp(22f), p)
        fitText(noticeText, cx, cy, 14f, Color.argb((255 * a).toInt(), 255, 255, 255), true, tw)
        postInvalidateOnAnimation()
    }

    private val baseD = ctx.resources.displayMetrics.density
    private var d = baseD                              // the drawing scale: baseD, or smaller while [mini] draws the full screen into a short panel
    private fun dp(v: Float) = v * d
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    var accent = Color.parseColor("#3B9DFF")                         // the selected skin's accent: lit buttons, fan level, power button
    private val on get() = accent
    /** Day theme (a light background): the climate readings are drawn near-black instead of white. */
    private val dayBg get() = (0.299f * Color.red(bgColor) + 0.587f * Color.green(bgColor) + 0.114f * Color.blue(bgColor)) > 140f
    private fun ink(a: Int = 255): Int = if (dayBg) Color.argb(a, 14, 18, 24) else Color.argb(a, 255, 255, 255)
    private val glassBase get() = mixC(Color.WHITE, accent, 0.28f)    // unlit glass buttons pick up a little of the skin colour
    private val warm = Color.parseColor("#FF8A3D")
    private val cool = Color.parseColor("#4DA3FF")
    private val off = Color.argb(120, 255, 255, 255)
    private val closeRect = RectF()
    private val closeRect2 = RectF()
    private lateinit var canvas: Canvas
    private val path = Path()

    private fun temp(c: Double?): String = when {
        c == null -> "--"
        fahrenheit -> String.format("%.0f\u00B0", c * 9 / 5 + 32)
        else -> String.format("%.1f\u00B0", c)
    }

    private fun text(s: String, x: Float, y: Float, sizeDp: Float, color: Int, bold: Boolean = false, align: Paint.Align = Paint.Align.CENTER) {
        p.style = Paint.Style.FILL; p.color = color; p.textSize = dp(sizeDp); p.textAlign = align
        p.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        canvas.drawText(s, x, y + p.textSize * 0.35f, p)
    }
    /** Like text(), but shrinks the size so the string never wider than maxW pixels. */
    private fun fitText(s: String, x: Float, y: Float, sizeDp: Float, color: Int, bold: Boolean, maxW: Float) {
        p.textSize = dp(sizeDp); p.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        val wd = p.measureText(s)
        text(s, x, y, if (wd > maxW && wd > 0f) sizeDp * maxW / wd else sizeDp, color, bold)
    }
    private fun stroke(color: Int, w: Float) { p.style = Paint.Style.STROKE; p.color = color; p.strokeWidth = dp(w); p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND }
    private fun line(x1: Float, y1: Float, x2: Float, y2: Float) = canvas.drawLine(x1, y1, x2, y2, p)
    private fun card(r: RectF, title: String) {
        p.style = Paint.Style.FILL; p.color = Color.argb(40, 255, 255, 255)
        canvas.drawRoundRect(r, dp(18f), dp(18f), p)
        text(title, r.left + dp(14f), r.top + dp(16f), 12f, Color.argb(170, 255, 255, 255), true, Paint.Align.LEFT)
    }

    // ---------------------------------------------------------------- icons (all drawn, r = radius)
    private fun wave(x: Float, y: Float, h: Float, up: Boolean = true) {
        path.reset(); val s = if (up) -1f else 1f
        path.moveTo(x, y)
        path.cubicTo(x - h * 0.45f, y + s * h * 0.30f, x + h * 0.45f, y + s * h * 0.70f, x, y + s * h)
        canvas.drawPath(path, p)
    }
    private fun snowflake(cx: Float, cy: Float, r: Float, col: Int) {
        stroke(col, 2f)
        for (k in 0 until 3) {
            val a = Math.toRadians(k * 60.0 + 90).toFloat()
            val dx = Math.cos(a.toDouble()).toFloat() * r; val dy = Math.sin(a.toDouble()).toFloat() * r
            line(cx - dx, cy - dy, cx + dx, cy + dy)
            for (sgn in listOf(-1f, 1f)) {
                val bx = cx + dx * 0.62f * sgn; val by = cy + dy * 0.62f * sgn
                val pa = a + Math.toRadians(90.0).toFloat()
                val px = Math.cos(pa.toDouble()).toFloat() * r * 0.22f; val py = Math.sin(pa.toDouble()).toFloat() * r * 0.22f
                line(bx - px, by - py, bx + px, by + py)
            }
        }
    }
    private fun fan(cx: Float, cy: Float, r: Float, col: Int) {
        stroke(col, 2f); canvas.drawCircle(cx, cy, r * 0.16f, p)
        for (k in 0 until 3) {
            canvas.save(); canvas.rotate(k * 120f, cx, cy)
            path.reset(); path.moveTo(cx, cy - r * 0.16f)
            path.cubicTo(cx - r * 0.7f, cy - r * 0.5f, cx - r * 0.3f, cy - r * 1.0f, cx + r * 0.2f, cy - r * 0.95f)
            path.cubicTo(cx + r * 0.35f, cy - r * 0.6f, cx + r * 0.2f, cy - r * 0.35f, cx, cy - r * 0.16f)
            canvas.drawPath(path, p); canvas.restore()
        }
    }
    private fun carSide(cx: Float, cy: Float, r: Float) {
        path.reset()
        path.moveTo(cx - r, cy + r * 0.35f); path.lineTo(cx - r, cy)
        path.lineTo(cx - r * 0.55f, cy - r * 0.08f); path.lineTo(cx - r * 0.3f, cy - r * 0.5f)
        path.lineTo(cx + r * 0.4f, cy - r * 0.5f); path.lineTo(cx + r * 0.75f, cy - r * 0.05f)
        path.lineTo(cx + r, cy); path.lineTo(cx + r, cy + r * 0.35f); path.close()
        canvas.drawPath(path, p)
    }
    private fun recirc(cx: Float, cy: Float, r: Float, col: Int, outside: Boolean) {
        stroke(col, 2f); carSide(cx, cy + r * 0.15f, r)
        if (outside) { line(cx - r * 0.55f, cy + r * 0.2f, cx + r * 0.5f, cy + r * 0.2f); line(cx + r * 0.25f, cy, cx + r * 0.5f, cy + r * 0.2f); line(cx + r * 0.25f, cy + r * 0.4f, cx + r * 0.5f, cy + r * 0.2f) }
        else {
            canvas.drawArc(RectF(cx - r * 0.45f, cy - r * 0.05f, cx + r * 0.45f, cy + r * 0.45f), 200f, 280f, false, p)
            line(cx + r * 0.38f, cy + r * 0.02f, cx + r * 0.46f, cy + r * 0.2f); line(cx + r * 0.38f, cy + r * 0.02f, cx + r * 0.2f, cy + r * 0.05f)
        }
    }
    private fun airClean(cx: Float, cy: Float, r: Float, col: Int) {
        stroke(col, 2f)
        for (k in -1..1) { canvas.drawArc(RectF(cx - r, cy + k * r * 0.55f - r * 0.18f, cx, cy + k * r * 0.55f + r * 0.18f), 180f, 180f, false, p); canvas.drawArc(RectF(cx, cy + k * r * 0.55f - r * 0.18f, cx + r, cy + k * r * 0.55f + r * 0.18f), 0f, -180f, false, p) }
        // sparkle
        val sx = cx + r * 0.7f; val sy = cy - r * 0.8f; val q = r * 0.3f
        line(sx - q, sy, sx + q, sy); line(sx, sy - q, sx, sy + q)
    }
    private fun defrost(cx: Float, cy: Float, r: Float, col: Int) {
        stroke(col, 2f)
        path.reset(); path.moveTo(cx - r, cy + r * 0.55f); path.lineTo(cx - r * 0.65f, cy - r * 0.15f); path.lineTo(cx + r * 0.65f, cy - r * 0.15f); path.lineTo(cx + r, cy + r * 0.55f); path.close()
        canvas.drawPath(path, p)
        for (k in -1..1) wave(cx + k * r * 0.45f, cy + r * 0.25f, r * 0.9f)
    }
    private fun heat(cx: Float, cy: Float, r: Float, col: Int) {
        stroke(col, 2f)
        for (k in -1..1) wave(cx + k * r * 0.6f, cy + r * 0.8f, r * 1.5f)
    }
    private fun wheel(cx: Float, cy: Float, r: Float, col: Int) {
        stroke(col, 2.6f)
        canvas.drawCircle(cx, cy + r * 0.3f, r * 0.72f, p)
        stroke(col, 2f)
        line(cx - r * 0.72f, cy + r * 0.2f, cx - r * 0.22f, cy + r * 0.3f); line(cx + r * 0.72f, cy + r * 0.2f, cx + r * 0.22f, cy + r * 0.3f)
        line(cx - r * 0.12f, cy + r * 0.45f, cx - r * 0.2f, cy + r * 1.0f); line(cx + r * 0.12f, cy + r * 0.45f, cx + r * 0.2f, cy + r * 1.0f)
        canvas.drawCircle(cx, cy + r * 0.3f, r * 0.22f, p)
        for (k in -1..1) wave(cx + k * r * 0.4f, cy - r * 0.35f, r * 0.55f)
    }
    private fun rearDefrost(cx: Float, cy: Float, r: Float, col: Int) {
        stroke(col, 2f)
        canvas.drawRoundRect(RectF(cx - r, cy - r * 0.6f, cx + r, cy + r * 0.8f), r * 0.2f, r * 0.2f, p)
        for (k in -1..1) wave(cx + k * r * 0.5f, cy + r * 0.45f, r * 0.9f)
    }
    private fun powerIcon(cx: Float, cy: Float, r: Float, col: Int) {
        stroke(col, 2.8f)
        canvas.drawArc(RectF(cx - r, cy - r, cx + r, cy + r), -50f, 280f, false, p)
        line(cx, cy - r * 1.15f, cx, cy - r * 0.1f)
    }
    private fun sync(cx: Float, cy: Float, r: Float, col: Int) {
        stroke(col, 2f)
        line(cx - r, cy - r * 0.35f, cx + r, cy - r * 0.35f); line(cx + r * 0.6f, cy - r * 0.7f, cx + r, cy - r * 0.35f); line(cx + r * 0.6f, cy, cx + r, cy - r * 0.35f)
        line(cx + r, cy + r * 0.45f, cx - r, cy + r * 0.45f); line(cx - r * 0.6f, cy + r * 0.1f, cx - r, cy + r * 0.45f); line(cx - r * 0.6f, cy + r * 0.8f, cx - r, cy + r * 0.45f)
    }
    private fun remote(cx: Float, cy: Float, r: Float, col: Int) {
        stroke(col, 2f)
        canvas.drawRoundRect(RectF(cx - r * 0.45f, cy - r, cx + r * 0.45f, cy + r), r * 0.15f, r * 0.15f, p)
        line(cx - r * 0.15f, cy + r * 0.72f, cx + r * 0.15f, cy + r * 0.72f)
        canvas.drawArc(RectF(cx + r * 0.2f, cy - r * 0.9f, cx + r * 1.1f, cy), 300f, 120f, false, p)
    }
    private fun hwave(x1: Float, x2: Float, y: Float, amp: Float) {
        path.reset(); path.moveTo(x1, y)
        val seg = (x2 - x1) / 4
        for (i in 0 until 4) path.quadTo(x1 + seg * (i + 0.5f), y + (if (i % 2 == 0) -amp else amp), x1 + seg * (i + 1), y)
        canvas.drawPath(path, p)
    }
    private fun thick(x1: Float, y1: Float, x2: Float, y2: Float, wd: Float, col: Int) {
        p.style = Paint.Style.STROKE; p.color = col; p.strokeWidth = wd; p.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(x1, y1, x2, y2, p)
    }
    /** A seated occupant (solid shapes) with wavy air lines: mode 1 face, 2 face+feet, 3 feet, 4 feet+windshield, 5 windshield. */
    private fun modeIcon(cx: Float, cy: Float, r: Float, mode: Int, col: Int) {
        if (AirIcons.draw(canvas, p, mode, cx, cy, r * 2.15f, col)) return
        val soft = Color.argb(Color.alpha(col) * 6 / 10, Color.red(col), Color.green(col), Color.blue(col))
        thick(cx + r * 0.15f, cy - r * 0.35f, cx + r * 0.32f, cy + r * 0.2f, r * 0.36f, soft)          // back
        thick(cx + r * 0.32f, cy + r * 0.25f, cx - r * 0.25f, cy + r * 0.3f, r * 0.3f, soft)           // thigh
        thick(cx - r * 0.25f, cy + r * 0.3f, cx - r * 0.3f, cy + r * 0.78f, r * 0.26f, soft)           // shin
        p.style = Paint.Style.FILL; p.color = col; canvas.drawCircle(cx + r * 0.1f, cy - r * 0.75f, r * 0.22f, p)
        val face = mode == 1 || mode == 2; val feet = mode == 2 || mode == 3 || mode == 4; val win = mode == 4 || mode == 5
        stroke(col, 1.6f)
        if (face) { hwave(cx - r * 1.05f, cx - r * 0.35f, cy - r * 0.85f, r * 0.1f); hwave(cx - r * 1.05f, cx - r * 0.35f, cy - r * 0.6f, r * 0.1f) }
        if (feet) { hwave(cx - r * 1.05f, cx - r * 0.55f, cy + r * 0.62f, r * 0.09f); hwave(cx - r * 1.05f, cx - r * 0.55f, cy + r * 0.9f, r * 0.09f) }
        if (win) {
            thick(cx - r * 0.95f, cy - r * 0.05f, cx - r * 0.5f, cy - r * 1.0f, r * 0.12f, col)
            stroke(col, 1.6f)
            wave(cx - r * 0.78f, cy - r * 0.1f, r * 0.45f); wave(cx - r * 0.58f, cy - r * 0.3f, r * 0.45f)
        }
    }
    private fun autoIcon(cx: Float, cy: Float, r: Float, col: Int) {
        stroke(col, 2f)
        canvas.drawArc(RectF(cx - r, cy - r, cx + r, cy + r), -60f, 300f, false, p)
        line(cx + r * 0.5f, cy - r * 0.87f, cx + r * 0.95f, cy - r * 0.35f); line(cx + r * 0.5f, cy - r * 0.87f, cx + r * 0.02f, cy - r * 0.72f)
        text("AUTO", cx, cy, 7.5f, col, true)
    }

    private fun tileGap(small: Boolean) = dp(if (small) 6f else 8f)

    private fun tile(i: Int, cols: Int, left: Float, top: Float, w: Float, h: Float, label: String, lit: Boolean, col: Int, small: Boolean, icon: (Float, Float, Float, Int) -> Unit) {
        val rr = i / cols; val cc = i % cols
        val gp = tileGap(small)
        val tw = (w - gp * (cols - 1)) / cols
        val x = left + cc * (tw + gp); val y = top + rr * (h + gp)
        val r = RectF(x, y, x + tw, y + h)
        if (i == 3) rearRect.set(r)
        val cr = dp(if (small) 14f else 20f)
        val ngl = if (newIcons && !minimal) tileGlyph(label) else null
        // with the Minimal icon set an active tile is not filled with colour: a pale white outline, and the icon carries the colour (as on the Minimal screens)
        drawLiquidGlass(canvas, p, r, cr, dp(1f), if (lit && ngl == null) col else null, glassBase)
        if (lit && ngl != null) litOutline(r, cr)
        val ic = if (lit) Color.WHITE else Color.argb(150, 255, 255, 255)
        val tc = if (lit) Color.WHITE else Color.argb(160, 255, 255, 255)
        if (ngl != null) { newTile(r, h, tw, ngl, label, lit); return }
        if (btnMode == 1) { icon(r.centerX(), r.centerY(), minOf(h * 0.31f, tw * 0.30f), ic); return }                       // icons only: the icon fills the button
        if (btnMode == 2) { fitText(label, r.centerX(), r.centerY(), (h / d * 0.26f).coerceIn(9f, 18f), tc, true, tw - dp(8f)); return }   // text only
        if (h < dp(52f)) {
            // a half-height tile (the short versions): the icon at the left, the name beside it
            icon(r.left + h * 0.55f, r.centerY(), h * 0.22f, ic)
            val tx0 = r.left + h * 1.0f
            fitText(label, (tx0 + r.right - dp(3f)) / 2f, r.centerY(), (h / d * 0.34f).coerceIn(7f, 12f), tc, true, r.right - dp(4f) - tx0)
            return
        }
        icon(r.centerX(), r.top + h * 0.39f, h * 0.21f, ic)
        fitText(label, r.centerX(), r.bottom - h * 0.19f, (h / d * 0.17f).coerceIn(10f, 14f), tc, true, tw - dp(8f))
    }

    private fun tileGlyph(label: String): String? = when (label) {
        "A/C" -> "ac"; "Heated wheel" -> "wheel"; "Defrost" -> "defrost"; "Rear Defrost" -> "rear"; "Recirc" -> "recirc"; "Sync" -> "sync"; "Auto" -> "auto"; else -> null
    }

    /** A regular-screen tile with the Minimal icon set: the glyph, and its name (the defrost one is just "MAX"). */
    private fun newTile(r: RectF, h: Float, tw: Float, gl: String, label: String, lit: Boolean) {
        // A/C on: the snowflake is red while the car asks for hot air, otherwise blue; heating and defrost icons are red; the rest stay white
        val fg = if (!lit) Color.argb(190, 255, 255, 255) else when (gl) {
            "ac" -> if (snap.climSeen && snap.climFan > 0 && snap.climAdvice == 3) Color.parseColor("#FF5A52") else Color.parseColor("#2AA8FF")
            "wheel", "defrost", "rear" -> Color.parseColor("#FF5A52"); else -> Color.WHITE }
        val gs = if (gl == "recirc") 1.28f else if (gl == "sync") 1.15f else 1f
        val lab = if (gl == "defrost") "MAX" else label
        val lsz = if (gl == "defrost") (h / d * 0.21f).coerceIn(10f, 18f) else (h / d * 0.17f).coerceIn(10f, 14f)
        if (btnMode == 2) { fitText(lab, r.centerX(), r.centerY(), (h / d * 0.26f).coerceIn(9f, 18f), fg, true, tw - dp(8f)); return }
        if (btnMode == 1) {
            val bw = minOf(tw * 0.62f * gs, tw * 0.86f); val bh = h * 0.58f
            val (fw, fh) = dfBox(gl, bw, bh)
            mgGlyph(gl, r.centerX(), r.centerY(), fw, fh, fg); maxTag(r, gl, r.centerY(), fw, fh, fg, minOf(tw * 0.62f, bh))
            return
        }
        if (h < dp(52f)) {
            val box = h * 0.62f
            val (fw, fh) = dfBox(gl, box * gs, box)
            mgGlyph(gl, r.left + h * 0.55f, r.centerY(), fw, fh, fg); if (gl == "sync") maxTag(r, gl, r.centerY(), fw, fh, fg, box)
            val tx0 = r.left + h * 1.0f
            fitText(lab, (tx0 + r.right - dp(3f)) / 2f, r.centerY(), (h / d * 0.34f).coerceIn(7f, 12f), fg, true, r.right - dp(4f) - tx0)
            return
        }
        val ly = r.bottom - h * 0.19f
        val iconBox = (ly - h * 0.16f) - r.top - dp(4f)
        val cyI = r.top + dp(4f) + iconBox / 2f
        val bw = minOf(tw * 0.56f * gs, tw * 0.84f)
        val (fw, fh) = dfBox(gl, bw, iconBox * 0.9f)
        mgGlyph(gl, r.centerX(), cyI, fw, fh, fg); if (gl == "sync") maxTag(r, gl, cyI, fw, fh, fg, minOf(tw * 0.56f, iconBox * 0.9f))
        fitText(lab, r.centerX(), ly, lsz, fg, true, tw - dp(8f))
    }

    /** The active-button look with the Minimal icon set on the regular Climate screens: a pale white line around the button's edge. */
    private fun litOutline(r: RectF, cr: Float) {
        p.shader = null; stroke(ink(230), 2f)
        val i = dp(1f); canvas.drawRoundRect(RectF(r.left + i, r.top + i, r.right - i, r.bottom - i), cr, cr, p)
        p.style = Paint.Style.FILL
    }

    /** The contents of one air direction chip: the icon with its name beside it, the icon alone (larger), or the name alone. */
    private fun chipContent(rr: RectF, md: Int, lit: Boolean, chipH: Float, name: String, size: Float) {
        val ic = if (lit) Color.WHITE else Color.argb(150, 255, 255, 255)
        val tc = if (lit) Color.WHITE else Color.argb(170, 255, 255, 255)
        if (newIcons && !minimal) {
            val gl = arrayOf("", "face", "facefeet", "feet", "feetscreen", "defrost")[md.coerceIn(1, 5)]
            val adv = if (lit && snap.climFan > 0) when (snap.climAdvice) { 3 -> Color.parseColor("#FF5A52"); 2 -> Color.parseColor("#2AA8FF"); else -> 0 } else 0
            val body = if (lit) Color.WHITE else Color.argb(190, 255, 255, 255)
            fun glyphAt(cx: Float, cy: Float, bx: Float, by: Float) { val (fw, fh) = dfBox(gl, bx, by); mgDraw(gl, cx, cy, fw, fh, body, adv, md in 1..4) }
            when (btnMode) {
                1 -> glyphAt(rr.centerX(), rr.centerY(), minOf(chipH * 0.62f, rr.width() * 0.5f), minOf(chipH * 0.62f, rr.width() * 0.5f))
                2 -> fitText(name, rr.centerX(), rr.centerY(), size + 1.5f, tc, true, rr.width() - dp(8f))
                else -> {
                    glyphAt(rr.left + chipH * 0.78f, rr.centerY(), chipH * 0.62f, chipH * 0.62f)
                    val tx0 = rr.left + chipH * 1.18f
                    fitText(name, (tx0 + rr.right - dp(4f)) / 2f, rr.centerY(), size, tc, true, rr.right - dp(6f) - tx0)
                }
            }
            return
        }
        when (btnMode) {
            1 -> modeIcon(rr.centerX(), rr.centerY(), minOf(chipH * 0.40f, rr.width() * 0.17f), md, ic)
            2 -> fitText(name, rr.centerX(), rr.centerY(), size + 1.5f, tc, true, rr.width() - dp(8f))
            else -> {
                modeIcon(rr.left + chipH * 0.78f, rr.centerY(), chipH * 0.30f, md, ic)
                val tx0 = rr.left + chipH * 1.18f
                fitText(name, (tx0 + rr.right - dp(4f)) / 2f, rr.centerY(), size, tc, true, rr.right - dp(6f) - tx0)
            }
        }
    }

    private fun mixC(a: Int, b: Int, t: Float): Int = Color.argb(
        (Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * t).toInt(), (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(), (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt())

    /** A glass rounded-square button with a - or + on it (sym 0 = minus, 1 = plus). */
    private fun glassBtn(r: RectF, sym: Int) {
        val cr = r.width() * 0.28f
        drawLiquidGlass(canvas, p, r, cr, dp(1f), null, glassBase)
        val l = r.width() * 0.22f
        stroke(Color.WHITE, 2.8f)
        line(r.centerX() - l, r.centerY(), r.centerX() + l, r.centerY())
        if (sym == 1) line(r.centerX(), r.centerY() - l, r.centerX(), r.centerY() + l)
    }

    /** One temperature dial: a 270 degree ring open at the bottom that fills from blue to orange, the value inside, - / + at the ring's two ends. */
    private fun dial(x0: Float, areaW: Float, top: Float, areaH: Float, name: String, t: Double?, driver: Boolean) {
        // the ring is sized so the ring and its - / + buttons always fit inside the area given (nothing below it is touched)
        val bs = (areaH * 0.20f).coerceIn(dp(34f), dp(52f))
        // ring + glow + tick marks reach 0.827*dd below the top at the open ends; the buttons go under that
        val dd = minOf(areaH * 0.80f, areaW * 0.88f, (areaH - bs - dp(6f)) / 0.827f)
        val sw = dd * 0.075f
        val r = dd / 2f - sw * 1.6f
        val cx = x0 + areaW / 2f; val cy = top + dd / 2f
        val oval = RectF(cx - r, cy - r, cx + r, cy + r)
        p.shader = null; p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND
        // tick marks just outside the ring
        val ro = r + sw * 1.1f
        p.color = Color.argb(60, 255, 255, 255); p.strokeWidth = dp(1.3f); p.pathEffect = android.graphics.DashPathEffect(floatArrayOf(dp(1.5f), dp(9f)), 0f)
        canvas.drawArc(RectF(cx - ro, cy - ro, cx + ro, cy + ro), 135f, 270f, false, p); p.pathEffect = null
        p.color = Color.argb(28, 255, 255, 255); p.strokeWidth = sw
        canvas.drawArc(oval, 135f, 270f, false, p)
        if (t != null) {
            val f = ((t - 16.0) / 17.0).toFloat().coerceIn(0f, 1f)      // 16 or Lo = blue, 33 = red
            val sweep = 270f * f
            // colour by temperature along the arc (16..33): 16 blue, 17.5 light blue, 19 yellow, 20 orange, 26.5 deep orange, 33 red.
            // the arc covers 0..0.75 of the sweep gradient, so a temperature T sits at (T - 16) / 17 * 0.75
            val sg = SweepGradient(cx, cy,
                intArrayOf(Color.parseColor("#2F6BFF"), Color.parseColor("#4DB8FF"), Color.parseColor("#FFD93D"), Color.parseColor("#FF9A2E"), Color.parseColor("#FF6A2E"), Color.parseColor("#FF2D2D"), Color.parseColor("#FF2D2D"), Color.parseColor("#2F6BFF"), Color.parseColor("#2F6BFF")),
                floatArrayOf(0f, 0.0662f, 0.1324f, 0.1765f, 0.4632f, 0.75f, 0.92f, 0.96f, 1f))   // past the end the gradient comes back to blue, so the round start cap (which wraps around) is blue, not red
            val mtx = android.graphics.Matrix(); mtx.setRotate(135f, cx, cy); sg.setLocalMatrix(mtx)
            p.shader = sg
            p.strokeWidth = sw * 2.0f; p.alpha = 40; canvas.drawArc(oval, 135f, sweep, false, p)
            p.strokeWidth = sw * 1.45f; p.alpha = 70; canvas.drawArc(oval, 135f, sweep, false, p)
            p.strokeWidth = sw; p.alpha = 255; canvas.drawArc(oval, 135f, sweep, false, p)
            p.shader = null
            val ang = Math.toRadians(135.0 + sweep)
            p.style = Paint.Style.FILL; p.color = Color.WHITE
            canvas.drawCircle(cx + r * Math.cos(ang).toFloat(), cy + r * Math.sin(ang).toFloat(), sw * 0.62f, p)
        }
        val dpD = dd / d
        text(name, cx, cy - dd * 0.20f, (dpD * 0.062f).coerceIn(9f, 13f), ink(if (dayBg) 230 else 190), true)
        fitText(temp(t), cx, cy + dd * 0.06f, (dpD * 0.22f).coerceIn(20f, 44f), if (t == null) off else ink(), true, dd * 0.50f)
        // - and + at the two ends of the ring
        val by = top + dd * 0.827f + dp(5f) + bs / 2f
        val minus = RectF(cx - r * 0.7071f - bs / 2, by - bs / 2, cx - r * 0.7071f + bs / 2, by + bs / 2)
        val plus = RectF(cx + r * 0.7071f - bs / 2, by - bs / 2, cx + r * 0.7071f + bs / 2, by + bs / 2)
        glassBtn(minus, 0); glassBtn(plus, 1)
        tempBtns.add(minus); tempBtns.add(plus)
        tempBtnInfo.add(Pair(driver, -1)); tempBtnInfo.add(Pair(driver, 1))
    }

    // ---------------------------------------------------------------- overhead car with animated airflow
    private fun tempColor(t: Double?): Int {
        if (t == null) return Color.parseColor("#7CF0DE")
        val st = doubleArrayOf(16.0, 17.5, 19.0, 20.0, 28.0, 33.0)
        val cs = intArrayOf(0x2F6BFF, 0x4DB8FF, 0xFFD93D, 0xFF9A2E, 0xFF6A2E, 0xFF2D2D)
        if (t <= st[0]) return Color.rgb(Color.red(cs[0]), Color.green(cs[0]), Color.blue(cs[0]))
        for (i in 1 until st.size) if (t <= st[i]) {
            val f = ((t - st[i - 1]) / (st[i] - st[i - 1])).toFloat()
            val a = cs[i - 1]; val b = cs[i]
            return Color.rgb(
                (Color.red(a) + (Color.red(b) - Color.red(a)) * f).toInt(),
                (Color.green(a) + (Color.green(b) - Color.green(a)) * f).toInt(),
                (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * f).toInt())
        }
        return Color.rgb(Color.red(cs[5]), Color.green(cs[5]), Color.blue(cs[5]))
    }

    private val tmpR = RectF()
    // ---- paint colour: tap the car to pick one of Fisker's paints
    private val paints = CAR_PAINTS
    var paintIdx = 3
        set(v) { field = v.coerceIn(0, 13); invalidate() }
    var onPaint: ((Int) -> Unit)? = null
    private var paintOpen = false
    private val carRect = RectF()
    private val carZones = ArrayList<Pair<RectF, Int>>()     // touchable parts of the car: 0..3 a seat, 10 front window, 11 rear window, 12 steering wheel
    private var carZoneTop = 0f; private var carZoneK = 1f
    /** Layout 2 split windows with the outside seat buttons hidden: the car is shown as a close-up of the cabin so the wheel and seats are big enough to tap. */
    private class CloseUp(val k: Float, val top: Float, val bottom: Float, val side: Boolean, val ya: Float = 60f)
    private var cuOn = false
    private var cu12Off = false          // the Minimal seats popup has no wheel, so no wheel tap either
    private val CU_YA = 60f; private val CU_YB = 412f      // the part of the car picture kept: dash to the rear seats
    /** Remembers a touchable part of the car; the numbers are in the car's own cabin drawing units. */
    private fun carZone(x0: Float, y0: Float, x1: Float, y1: Float, id: Int) {
        val sy = 0.88f
        if (use3d) {
            // 3D car: the numbers are in its own drawing units (150 is the middle, 0 the top of the cabin drawing, -166.55 the nose)
            val zr = RectF(carRect.left + (150f + (x0 - 150f) * C3F) * carZoneK, carZoneTop + (y0 + 166.55f) * C3F * carZoneK, carRect.left + (150f + (x1 - 150f) * C3F) * carZoneK, carZoneTop + (y1 + 166.55f) * C3F * carZoneK)
            if (cuOn) {
                if (id == 10 || id == 11 || (id == 12 && cu12Off)) return              // the window taps are cropped away; the Defrost tiles do the same job
                val mw = maxOf(zr.width(), dp(44f)); val mh = maxOf(zr.height(), dp(44f))      // never smaller than a fingertip
                zr.set(zr.centerX() - mw / 2f, zr.centerY() - mh / 2f, zr.centerX() + mw / 2f, zr.centerY() + mh / 2f)
            }
            carZones.add(Pair(zr, id))
            return
        }
        carZones.add(Pair(RectF(carRect.left + x0 * carZoneK, carZoneTop + (y0 + 142f) * carZoneK * sy, carRect.left + x1 * carZoneK, carZoneTop + (y1 + 142f) * carZoneK * sy), id))
    }
    private val paintRects = ArrayList<RectF>()
    private val paintPanel = RectF()
    private fun adj(c: Int, k: Float): Int {
        val t = if (k < 0f) 0 else 255; val f = Math.abs(k)
        return Color.rgb((Color.red(c) + (t - Color.red(c)) * f).toInt(), (Color.green(c) + (t - Color.green(c)) * f).toInt(), (Color.blue(c) + (t - Color.blue(c)) * f).toInt())
    }
    private fun paintPopup() {
        val c = canvas; val w = width.toFloat(); val h = height.toFloat()
        p.shader = null; p.style = Paint.Style.FILL; p.color = Color.argb(170, 0, 0, 0); c.drawRect(0f, 0f, w, h, p)
        val pw = minOf(w - dp(24f), dp(580f)); val pad = dp(16f); val cols = 7
        val cell = (pw - 2 * pad) / cols
        val sw = minOf(cell * 0.66f, dp(58f)); val rowH = sw + dp(32f); val headH = dp(40f)
        val ph = pad + headH + 2 * rowH + pad * 0.5f
        val left = (w - pw) / 2f; val top = (h - ph) / 2f
        paintPanel.set(left, top, left + pw, top + ph)
        p.color = 0xFF18203A.toInt(); c.drawRoundRect(paintPanel, dp(22f), dp(22f), p)
        stroke(Color.argb(90, 255, 255, 255), 1.2f); c.drawRoundRect(paintPanel, dp(22f), dp(22f), p)
        text("Paint colour", left + pad, top + pad + dp(10f), 18f, Color.WHITE, true, Paint.Align.LEFT)
        text(paints[paintIdx].first, left + pw - pad, top + pad + dp(10f), 14f, Color.argb(200, 255, 255, 255), false, Paint.Align.RIGHT)
        paintRects.clear()
        for (i in paints.indices) {
            val r = i / cols; val cc = i % cols
            val cx = left + pad + cell * (cc + 0.5f); val cy = top + pad + headH + rowH * r + sw / 2f
            p.style = Paint.Style.FILL; p.color = paints[i].second; c.drawCircle(cx, cy, sw / 2f, p)
            stroke(Color.argb(70, 255, 255, 255), 1.2f); c.drawCircle(cx, cy, sw / 2f, p)
            if (i == paintIdx) { stroke(on, 3f); c.drawCircle(cx, cy, sw / 2f + dp(5f), p) }
            fitText(paints[i].first, cx, cy + sw / 2f + dp(15f), 10.5f, Color.argb(215, 255, 255, 255), false, cell - dp(4f))
            paintRects.add(RectF(cx - cell / 2f, cy - sw / 2f - dp(6f), cx + cell / 2f, cy + sw / 2f + dp(28f)))
        }
    }
    private val carMat = android.graphics.Matrix()

    /** The car from above (white body, glass, dash, seats) with the air streams, coloured by the set temperatures. Drawn in a 320 x 716 box, squeezed to 88% in height. */
    private fun overheadCar(cx: Float, top: Float, areaW: Float, carH: Float, s: CanSnapshot, flow: Boolean, mode: Int, cu: CloseUp? = null) {
        val sy = 0.88f
        cuOn = cu != null
        val k = if (cu != null) cu.k / C3F else minOf(carH / (676f * sy), areaW / 320f)
        val now = android.os.SystemClock.uptimeMillis()
        val ph = (now % 1600L) / 1600f
        val pulse = (0.65f + 0.35f * Math.sin(ph * 2.0 * Math.PI)).toFloat()
        val dt = s.climDrvT; val pt = s.climPassT
        val cL = tempColor(if (l2 && rhd) pt else dt); val cR = tempColor(if (l2 && rhd) dt else pt)
        val baseCol = paints[paintIdx].second
        val lightPaint = (0.299 * Color.red(baseCol) + 0.587 * Color.green(baseCol) + 0.114 * Color.blue(baseCol)) / 255.0 > 0.6
        val bodyCols = if (paintIdx == 3) intArrayOf(0xFFC9D3E2.toInt(), 0xFFF6F9FD.toInt(), 0xFFFFFFFF.toInt(), 0xFFF6F9FD.toInt(), 0xFFC9D3E2.toInt())
            else intArrayOf(adj(baseCol, -0.28f), adj(baseCol, 0.05f), adj(baseCol, 0.13f), adj(baseCol, 0.05f), adj(baseCol, -0.28f))
        val cC = if (dt != null && pt != null) tempColor((dt + pt) / 2.0) else if (dt != null) cL else cR
        fun sideCol(x: Float) = if (x < 149f) cL else if (x > 151f) cR else cC
        fun withA(col: Int, a: Int) = (col and 0x00FFFFFF) or (a.coerceIn(0, 255) shl 24)
        fun fillP(col: Int) { p.shader = null; p.style = Paint.Style.FILL; p.color = col }
        fun strokeP(col: Int, w: Float) { p.shader = null; p.style = Paint.Style.STROKE; p.color = col; p.strokeWidth = w; p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND }
        fun rr(x: Float, y: Float, w: Float, h: Float, r: Float) { tmpR.set(x, y, x + w, y + h); canvas.drawRoundRect(tmpR, r, r, p) }
        fun both(x: Float, y: Float, w: Float, h: Float, r: Float, f: Int, st: Int, sw: Float) { fillP(f); rr(x, y, w, h, r); strokeP(st, sw); rr(x, y, w, h, r) }
        fun circ(x: Float, y: Float, r: Float) = canvas.drawCircle(x, y, r, p)
        fun flowShader(col: Int, up: Boolean): Shader {
            val sh = LinearGradient(0f, 0f, 0f, 64f, intArrayOf(withA(col, 31), withA(col, 217), withA(col, 31)), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.REPEAT)
            carMat.setTranslate(0f, if (up) -ph * 64f else ph * 64f); sh.setLocalMatrix(carMat); return sh
        }
        fun wedge(x: Float, y: Float, x2: Float, y2: Float, w0: Float, w1: Float, sh: Shader) {
            val l = Math.hypot((x2 - x).toDouble(), (y2 - y).toDouble()).toFloat()
            val dx = (x2 - x) / l; val dy = (y2 - y) / l; val px = -dy; val py = dx
            path.reset()
            path.moveTo(x + px * w0 / 2, y + py * w0 / 2); path.lineTo(x2 + px * w1 / 2, y2 + py * w1 / 2)
            path.quadTo(x2 + dx * 10f, y2 + dy * 10f, x2 - px * w1 / 2, y2 - py * w1 / 2)
            path.lineTo(x - px * w0 / 2, y - py * w0 / 2); path.close()
            p.style = Paint.Style.FILL; p.shader = sh; canvas.drawPath(path, p); p.shader = null
        }
        fun glow(x: Float, y: Float, r: Float, col: Int) {
            p.style = Paint.Style.FILL
            p.shader = RadialGradient(x, y, r, withA(col, (230 * pulse).toInt()), withA(col, 0), Shader.TileMode.CLAMP)
            circ(x, y, r); p.shader = null
        }
        fun mirror() {
            path.reset(); path.moveTo(24f, 190f); path.lineTo(2f, 203f); path.quadTo(-11f, 211f, -11f, 223f); path.quadTo(-9f, 234f, 3f, 233f); path.lineTo(24f, 217f); path.close()
            fillP(0xFF0B101B.toInt()); canvas.drawPath(path, p); strokeP(0xFF6F86AD.toInt(), 1f); canvas.drawPath(path, p)
            path.reset(); path.moveTo(22f, 219f); path.lineTo(4f, 232f); path.quadTo(-6f, 234f, -9f, 224f)
            strokeP(0xFFF2F6FB.toInt(), 2.4f); canvas.drawPath(path, p)
            fillP(0xFF0B101B.toInt()); rr(18f, 198f, 9f, 9f, 2f)
        }

        val carTop0 = if (cu != null) cu.top - (cu.ya + 166.55f) * cu.k else top + (carH - 676f * sy * k) / 2f
        carRect.set(cx - 150f * k, carTop0, cx + 150f * k, carTop0 + 676f * sy * k)
        carZones.clear(); carZoneTop = carTop0; carZoneK = k
        if (use3d) {
            // ---- 3D Ocean from above over the cabin graphic: the seats, wheel and windows sit where they can be tapped
            val cuBox = if (cu != null) RectF(cx - 150f * cu.k - dp(4f), cu.top, cx + 150f * cu.k + dp(4f), cu.bottom) else null
            val cuLay = if (cuBox != null) canvas.saveLayer(cuBox, null) else -1
            canvas.save()
            canvas.translate(cx - 150f * k, carTop0)
            canvas.scale(k, k * sy)
            canvas.translate(150f, 0f); canvas.scale(C3F, C3F / sy); canvas.translate(-150f, 166.55f)
            val d = c3Dest
            val lay = canvas.saveLayer(d.left, d.top, d.right, d.bottom, null)
            p.style = Paint.Style.FILL; p.shader = gradBody3
            canvas.drawRect(d.left, d.top, d.right, d.bottom, p); p.shader = null
            val wsP = Path()
            wsP.moveTo(36f, 64f); wsP.cubicTo(36f, 22f, 62f, -16f, 112f, -22f); wsP.quadTo(150f, -26f, 188f, -22f); wsP.cubicTo(238f, -16f, 264f, 22f, 264f, 64f); wsP.close()
            val rwP = Path(); rwP.moveTo(72f, 440f); rwP.lineTo(228f, 440f); rwP.lineTo(246f, 492f); rwP.lineTo(54f, 492f); rwP.close()
            // dash
            path.reset(); path.moveTo(38f, 64f); path.lineTo(262f, 64f); path.lineTo(262f, 122f); path.quadTo(150f, 136f, 38f, 122f); path.close()
            p.style = Paint.Style.FILL; p.shader = gradRoof3; canvas.drawPath(path, p); p.shader = null
            strokeP(0xFF7189BE.toInt(), 1.4f); canvas.drawPath(path, p)
            both(58f, 78f, 56f, 10f, 3f, 0xFF16233B.toInt(), 0xFF8CA4D2.toInt(), 1f)
            fillP(0xFFA5BADF.toInt()); for (vx in floatArrayOf(38f, 112f, 164f, 238f)) rr(vx, 72f, 24f, 5f, 2f); rr(137f, 62f, 26f, 5f, 2f)
            // steering wheel: round, flat along the bottom, with the Fisker badge in the middle
            val wx = if (rhdSide) 214f else 86f
            val wheelHot = s.climWheelOn()
            fun ring(r: Float, c: Float) {
                val al = Math.toDegrees(Math.asin((c / r).toDouble())).toFloat()
                path.reset(); tmpR.set(wx - r, 116f - r, wx + r, 116f + r); path.arcTo(tmpR, 180f - al, 180f + 2f * al); path.close()
            }
            if (wheelHot) { fillP(Color.argb(70, 255, 60, 60)); ring(29f, 27f); canvas.drawPath(path, p) }
            strokeP(if (wheelHot) Color.argb(235, 255, 80, 80) else 0xFFE3ECFA.toInt(), if (wheelHot) 4.6f else 4f); ring(24f, 22f); canvas.drawPath(path, p)
            strokeP(if (wheelHot) Color.argb(190, 255, 80, 80) else 0xFF8CA4D2.toInt(), 3f)
            canvas.drawLine(wx - 22f, 114f, wx - 9f, 114f, p); canvas.drawLine(wx + 9f, 114f, wx + 22f, 114f, p); canvas.drawLine(wx - 8f, 124f, wx + 8f, 124f, p)
            fillP(0xFF1E2A44.toInt()); circ(wx, 114f, 8.5f)
            strokeP(if (wheelHot) Color.argb(240, 255, 120, 120) else 0xFFF2F6FB.toInt(), 1.4f); circ(wx, 114f, 8.5f)
            tmpR.set(wx - 5.95f, 114f - 5.95f, wx + 5.95f, 114f + 5.95f)
            fillP(0xFF4DB8FF.toInt()); canvas.drawArc(tmpR, 200f, 130f, true, p)
            fillP(0xFFFF9A2E.toInt()); canvas.drawArc(tmpR, 20f, 130f, true, p)
            carZone(wx - 30f, 92f, wx + 30f, 142f, 12)
            both(135f, 83f, 30f, 47f, 5f, 0xFF16233B.toInt(), 0xFFE3ECFA.toInt(), 1.4f)
            // console
            both(132f, 138f, 36f, 128f, 10f, 0xFF26385F.toInt(), 0xFF6F88BC.toInt(), 1.2f)
            fillP(0xFF1A2A48.toInt()); rr(136f, 144f, 13f, 34f, 3f); rr(151f, 144f, 13f, 34f, 3f)
            fillP(0xFF16233B.toInt()); circ(143f, 172f, 8.5f); circ(157f, 172f, 8.5f); strokeP(0xFF7189BE.toInt(), 1f); circ(143f, 172f, 8.5f); circ(157f, 172f, 8.5f)
            both(133f, 208f, 34f, 50f, 10f, 0xFF355283.toInt(), 0xFF7F99CC.toInt(), 1.2f)
            fun seat(x0: Float, y0: Float, w: Float, hh: Float, r: Float) {
                p.style = Paint.Style.FILL; p.shader = LinearGradient(x0, y0, x0 + w, y0 + hh, 0xFF4C679E.toInt(), 0xFF33497A.toInt(), Shader.TileMode.CLAMP); rr(x0, y0, w, hh, r); p.shader = null
                strokeP(0xFF7F99CC.toInt(), 1.2f); rr(x0, y0, w, hh, r)
            }
            for (x0 in floatArrayOf(45f, 169f)) { seat(x0, 158f, 86f, 72f, 14f); seat(x0 + 3f, 230f, 80f, 36f, 12f); seat(x0 + 27f, 266f, 32f, 15f, 6f) }
            strokeP(Color.argb(190, 175, 198, 215), 2f); canvas.drawLine(88f, 162f, 88f, 260f, p); canvas.drawLine(212f, 162f, 212f, 260f, p)
            fillP(Color.argb(245, 112, 137, 190))
            for (hx in floatArrayOf(88f, 212f)) { tmpR.set(hx - 34f, 237f, hx + 34f, 259f); canvas.drawOval(tmpR, p); circ(hx, 270f, 10f) }
            canvas.save(); canvas.translate(0f, -36f)
            seat(46f, 324f, 68f, 66f, 12f); seat(116f, 324f, 68f, 66f, 8f); seat(186f, 324f, 68f, 66f, 12f)
            seat(46f, 390f, 68f, 30f, 10f); seat(116f, 390f, 68f, 30f, 8f); seat(186f, 390f, 68f, 30f, 10f)
            seat(64f, 420f, 32f, 13f, 6f); seat(134f, 420f, 32f, 13f, 6f); seat(204f, 420f, 32f, 13f, 6f)
            strokeP(Color.argb(175, 175, 198, 215), 2f); canvas.drawLine(80f, 328f, 80f, 418f, p); canvas.drawLine(220f, 328f, 220f, 418f, p)
            fillP(Color.argb(245, 112, 137, 190))
            for (hx in floatArrayOf(80f, 220f)) { tmpR.set(hx - 24f, 395f, hx + 24f, 413f); canvas.drawOval(tmpR, p); circ(hx, 426f, 10f) }
            canvas.restore()
            fillP(0xFFA5BADF.toInt()); rr(74f, 216f, 28f, 5f, 2f); rr(198f, 216f, 28f, 5f, 2f)
            // heated seats: a transparent red and three dots; the seat is the touch area
            val drvR = rhdSide
            fun heatDots(cxx: Float, cyy: Float, lvl: Int) {
                for (i in 0 until 3) { fillP(if (i < lvl) Color.argb(255, 255, 110, 110) else Color.argb(130, 255, 255, 255)); circ(cxx + (i - 1) * 13f, cyy, 4.6f) }
            }
            fun levelLabel(cxx: Float, cyy: Float, lvl: Int) {      // Minimal seats pop-up: a small white "Level" above the number
                p.shader = null; p.style = Paint.Style.FILL; p.color = if (dayBg) Color.rgb(27, 35, 48) else Color.WHITE; p.textAlign = Paint.Align.CENTER      // dark number on the pale day shading
                p.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                p.textSize = 24f; canvas.drawText(lvl.toString(), cxx, cyy + 8f, p)
                p.typeface = Typeface.DEFAULT
            }
            fun levelCol(lvl: Int) = when (lvl) { 3 -> Color.argb(168, 255, 38, 38); 2 -> Color.argb(117, 255, 78, 72); else -> Color.argb(66, 255, 130, 124) }
            fun seatHeat3(who: Int, front: Boolean, left: Boolean) {
                val lvl = seatLevel(who, s)
                val x0 = if (front) (if (left) 45f else 169f) else (if (left) 46f else 186f)
                if (lvl > 0) {
                    fillP(if (cu12Off) levelCol(lvl) else Color.argb(55 + 35 * lvl, 255, 50, 50))
                    if (front) { rr(x0, 158f, 86f, 72f, 14f); rr(x0 + 3f, 230f, 80f, 36f, 12f); rr(x0 + 27f, 266f, 32f, 15f, 6f) }
                    else { rr(x0, 288f, 68f, 66f, 12f); rr(x0, 354f, 68f, 30f, 10f); rr(x0 + 18f, 384f, 32f, 13f, 6f) }
                }
                if (cu12Off) { if (lvl > 0) levelLabel(x0 + (if (front) 43f else 34f), if (front) 196f else 322f, lvl) }
                else heatDots(x0 + (if (front) 43f else 34f), if (front) 196f else 322f, lvl)
                if (front) carZone(x0, 158f, x0 + 86f, 284f, who) else carZone(x0, 288f, x0 + 68f, 398f, who)
            }
            seatHeat3(if (drvR) 1 else 0, true, true); seatHeat3(if (drvR) 0 else 1, true, false)
            seatHeat3(2, false, true); seatHeat3(3, false, false)
            if (s.climMaxDefrost) { fillP(Color.argb(95, 255, 50, 50)); canvas.drawPath(wsP, p) }
            if (s.rearDefrost == true) { fillP(Color.argb(110, 255, 50, 50)); canvas.drawPath(rwP, p) }
            carZone(40f, -58f, 260f, 64f, 10); carZone(50f, 410f, 250f, 495f, 11)
            // air streams
            if (flow) {
                val faceOn = mode in 0..2; val feetOn = mode in 2..4; val winOn = mode == 4 || mode == 5
                if (faceOn) {
                    for (x in floatArrayOf(50f, 124f, 176f, 250f)) { glow(x, 78f, 14f, sideCol(x)); wedge(x, 80f, x, 134f, 10f, 44f, flowShader(sideCol(x), false)) }
                    glow(150f, 268f, 12f, cC)
                    wedge(146f, 272f, 114f, 306f, 10f, 38f, flowShader(cC, false)); wedge(154f, 272f, 186f, 306f, 10f, 38f, flowShader(cC, false))
                }
                if (feetOn) {
                    glow(86f, 126f, 16f, cL); glow(214f, 126f, 16f, cR)
                    wedge(86f, 130f, 86f, 168f, 14f, 46f, flowShader(cL, false)); wedge(214f, 130f, 214f, 168f, 14f, 46f, flowShader(cR, false))
                }
                if (winOn) {
                    glow(150f, 64f, 22f, cC)
                    canvas.save(); canvas.clipPath(wsP)
                    p.style = Paint.Style.FILL
                    p.shader = LinearGradient(0f, 64f, 0f, -24f, intArrayOf(withA(cC, (242 * pulse).toInt()), withA(cC, (128 * pulse).toInt()), withA(cC, (38 * pulse).toInt())), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
                    canvas.drawRect(0f, -40f, 300f, 70f, p)
                    val sw = LinearGradient(0f, 0f, 0f, 50f, intArrayOf(withA(cC, 0), withA(cC, 140), withA(cC, 0)), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.REPEAT)
                    carMat.setTranslate(0f, -ph * 50f); sw.setLocalMatrix(carMat); p.shader = sw
                    canvas.drawRect(0f, -40f, 300f, 70f, p); p.shader = null
                    canvas.restore()
                }
                postInvalidateDelayed(40)
            }
            // keep only what is inside the glass, then the 3D body over it
            c3Paint.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN)
            canvas.drawBitmap(c3Mask, null, d, c3Paint); c3Paint.xfermode = null
            canvas.restoreToCount(lay)
            c3Paint.alpha = 77; canvas.drawBitmap(c3Trim, null, d, c3Paint); c3Paint.alpha = 255
            canvas.drawBitmap(c3BodyFor(paintIdx), null, d, c3Paint)
            canvas.restore()
            if (cuBox != null) {
                // close-up: fade the cut edges at the top and bottom of the cabin
                p.style = Paint.Style.FILL
                p.shader = LinearGradient(0f, cuBox.top, 0f, cuBox.bottom, intArrayOf(0x00000000, -0x1000000, -0x1000000, 0x00000000), floatArrayOf(0f, 0.10f, 0.90f, 1f), Shader.TileMode.CLAMP)
                p.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN)
                canvas.drawRect(cuBox, p)
                p.xfermode = null; p.shader = null
                canvas.restoreToCount(cuLay)
            }
            p.shader = null
            return
        }
        canvas.save()
        canvas.translate(cx - 150f * k, carTop0)
        canvas.scale(k, k * sy)

        // ---- exterior: body, hood, cowl, lights, mirrors, rear panel
        path.reset()
        path.moveTo(79f, 8f); path.cubicTo(118f, 1f, 182f, 1f, 221f, 8f); path.cubicTo(252f, 15f, 271f, 44f, 279f, 90f)
        path.cubicTo(285f, 122f, 290f, 152f, 292f, 200f); path.lineTo(294f, 354f); path.lineTo(292f, 604f)
        path.cubicTo(292f, 640f, 270f, 666f, 216f, 670f); path.cubicTo(184f, 674f, 116f, 674f, 84f, 670f)
        path.cubicTo(30f, 666f, 8f, 640f, 8f, 604f); path.lineTo(6f, 354f); path.lineTo(8f, 200f)
        path.cubicTo(10f, 152f, 15f, 122f, 21f, 90f); path.cubicTo(29f, 44f, 48f, 15f, 79f, 8f); path.close()
        p.style = Paint.Style.FILL
        p.shader = LinearGradient(6f, 0f, 294f, 0f, bodyCols, floatArrayOf(0f, 0.18f, 0.5f, 0.82f, 1f), Shader.TileMode.CLAMP)
        canvas.drawPath(path, p)
        p.shader = LinearGradient(0f, 0f, 0f, 676f, if (lightPaint) 0x00FFFFFF else 0x00000000, if (lightPaint) 0x599FB0C8 else 0x44000000, Shader.TileMode.CLAMP); canvas.drawPath(path, p); p.shader = null
        strokeP(if (paintIdx == 3) 0xFF8FA2BF.toInt() else adj(baseCol, -0.4f), 1.4f); canvas.drawPath(path, p)
        strokeP(0x29, 1.3f); p.color = if (lightPaint) Color.argb(41, 30, 45, 80) else Color.argb(50, 255, 255, 255)
        path.reset(); path.moveTo(94f, 14f); path.cubicTo(92f, 54f, 88f, 90f, 86f, 120f); canvas.drawPath(path, p)
        path.reset(); path.moveTo(206f, 14f); path.cubicTo(208f, 54f, 212f, 90f, 214f, 120f); canvas.drawPath(path, p)
        fillP(0xFF0F1A30.toInt())
        path.reset(); path.moveTo(16f, 174f); path.cubicTo(20f, 132f, 68f, 112f, 150f, 112f); path.cubicTo(232f, 112f, 280f, 132f, 284f, 174f); path.close(); canvas.drawPath(path, p)
        fun badge() {
            fillP(0xFF161D30.toInt()); circ(150f, 20f, 10f); strokeP(0xFFC9D3E2.toInt(), 1.2f); circ(150f, 20f, 10f)
            tmpR.set(143f, 13f, 157f, 27f)
            fillP(0xFF4DB8FF.toInt()); canvas.drawArc(tmpR, 200f, 130f, true, p)
            fillP(0xFFFF9A2E.toInt()); canvas.drawArc(tmpR, 20f, 130f, true, p)
        }
        badge()
        canvas.save(); canvas.translate(0f, 637f); badge(); canvas.restore()
        strokeP(0xFF10141F.toInt(), 3.4f)
        path.reset(); path.moveTo(82f, 11f); path.cubicTo(56f, 15f, 40f, 30f, 31f, 60f); canvas.drawPath(path, p)
        path.reset(); path.moveTo(218f, 11f); path.cubicTo(244f, 15f, 260f, 30f, 269f, 60f); canvas.drawPath(path, p)
        path.reset(); path.moveTo(106f, 8f); path.quadTo(150f, 3f, 194f, 8f); canvas.drawPath(path, p)
        canvas.save(); canvas.translate(0f, 12f); mirror()
        canvas.save(); canvas.translate(300f, 0f); canvas.scale(-1f, 1f); mirror(); canvas.restore(); canvas.restore()
        fillP(0xFF0D121C.toInt())
        path.reset(); path.moveTo(28f, 610f); path.lineTo(272f, 610f); path.cubicTo(270f, 628f, 256f, 640f, 220f, 644f); path.lineTo(80f, 644f); path.cubicTo(44f, 640f, 30f, 628f, 28f, 610f); path.close(); canvas.drawPath(path, p)
        strokeP(0xFFE0323C.toInt(), 3f)
        path.reset(); path.moveTo(38f, 638f); path.cubicTo(54f, 656f, 92f, 666f, 126f, 667f); canvas.drawPath(path, p)
        path.reset(); path.moveTo(262f, 638f); path.cubicTo(246f, 656f, 208f, 666f, 174f, 667f); canvas.drawPath(path, p)
        fillP(0xFFFF9A2E.toInt()); rr(8f, 580f, 4f, 14f, 2f); rr(288f, 580f, 4f, 14f, 2f)

        // ---- cabin (everything below sits 130 lower)
        canvas.translate(0f, 142f)
        path.reset()
        path.moveTo(52f, -10f); path.lineTo(248f, -10f); path.quadTo(280f, -10f, 280f, 40f); path.lineTo(280f, 422f); path.quadTo(280f, 460f, 248f, 460f)
        path.lineTo(52f, 460f); path.quadTo(20f, 460f, 20f, 422f); path.lineTo(20f, 40f); path.quadTo(20f, -10f, 52f, -10f); path.close()
        p.style = Paint.Style.FILL; p.shader = gradBody; canvas.drawPath(path, p); p.shader = null
        strokeP(0xFF1B2540.toInt(), 3f); canvas.drawPath(path, p)
        val wsPath = Path()
        wsPath.moveTo(34f, 63f); wsPath.cubicTo(34f, 34f, 48f, 2f, 84f, -5f); wsPath.quadTo(150f, -15f, 216f, -5f); wsPath.cubicTo(252f, 2f, 266f, 34f, 266f, 63f); wsPath.close()
        fillP(Color.argb(26, 120, 180, 255)); canvas.drawPath(wsPath, p); strokeP(Color.argb(90, 160, 200, 255), 1.2f); canvas.drawPath(wsPath, p)
        path.reset(); path.moveTo(44f, 450f); path.lineTo(256f, 450f); path.lineTo(264f, 430f); path.lineTo(36f, 430f); path.close()
        fillP(Color.argb(20, 120, 180, 255)); canvas.drawPath(path, p); strokeP(Color.argb(76, 160, 200, 255), 1.2f); canvas.drawPath(path, p)
        both(46f, 150f, 208f, 234f, 16f, Color.argb(10, 120, 180, 255), Color.argb(50, 160, 200, 255), 1f)
        both(24f, 80f, 12f, 344f, 5f, 0xFF18264A.toInt(), 0xFF2F4270.toInt(), 1f); both(264f, 80f, 12f, 344f, 5f, 0xFF18264A.toInt(), 0xFF2F4270.toInt(), 1f)
        // dash
        path.reset(); path.moveTo(38f, 64f); path.lineTo(262f, 64f); path.lineTo(262f, 122f); path.quadTo(150f, 136f, 38f, 122f); path.close()
        p.style = Paint.Style.FILL; p.shader = gradRoof; canvas.drawPath(path, p); p.shader = null
        strokeP(0xFF4A6190.toInt(), 1.4f); canvas.drawPath(path, p)
        both(58f, 78f, 56f, 10f, 3f, 0xFF0A1220.toInt(), 0xFF5B7299.toInt(), 1f)
        fillP(0xFF6F86AD.toInt()); for (vx in floatArrayOf(38f, 112f, 164f, 238f)) rr(vx, 72f, 24f, 5f, 2f); rr(137f, 62f, 26f, 5f, 2f)
        val wx = if (l2 && rhd) 214f else 86f
        val wheelHot = s.climWheelOn()
        if (wheelHot) { fillP(Color.argb(70, 255, 60, 60)); tmpR.set(wx - 26f, 104f, wx + 26f, 128f); canvas.drawOval(tmpR, p) }
        strokeP(if (wheelHot) Color.argb(235, 255, 80, 80) else 0xFF8AA0C6.toInt(), if (wheelHot) 4.2f else 3.4f); tmpR.set(wx - 22f, 109f, wx + 22f, 123f); canvas.drawOval(tmpR, p)
        fillP(if (wheelHot) Color.argb(235, 255, 80, 80) else 0xFF3D5280.toInt()); circ(wx, 116f, 5f)
        carZone(wx - 28f, 98f, wx + 28f, 134f, 12)
        both(135f, 83f, 30f, 47f, 5f, 0xFF0A1220.toInt(), 0xFF8AA0C6.toInt(), 1.4f)
        // console
        both(132f, 138f, 36f, 166f, 10f, 0xFF16233D.toInt(), 0xFF3D5280.toInt(), 1.2f)
        fillP(0xFF0E182C.toInt()); rr(136f, 144f, 13f, 34f, 3f); rr(151f, 144f, 13f, 34f, 3f)
        fillP(0xFF0A1220.toInt()); circ(143f, 172f, 8.5f); circ(157f, 172f, 8.5f); strokeP(0xFF4A6190.toInt(), 1f); circ(143f, 172f, 8.5f); circ(157f, 172f, 8.5f)
        both(133f, 238f, 34f, 62f, 10f, 0xFF22335A.toInt(), 0xFF44597F.toInt(), 1.2f)
        // seats
        fun seat(x0: Float, y0: Float, w: Float, hh: Float, r: Float) {
            p.style = Paint.Style.FILL; p.shader = LinearGradient(x0, y0, x0 + w, y0 + hh, 0xFF2F4268.toInt(), 0xFF1A2744.toInt(), Shader.TileMode.CLAMP); rr(x0, y0, w, hh, r); p.shader = null
            strokeP(0xFF44597F.toInt(), 1.2f); rr(x0, y0, w, hh, r)
        }
        for (x0 in floatArrayOf(54f, 178f)) { seat(x0, 172f, 68f, 62f, 14f); seat(x0 + 2f, 234f, 64f, 30f, 12f); seat(x0 + 18f, 264f, 32f, 14f, 6f) }
        strokeP(Color.argb(140, 159, 184, 200), 2f); canvas.drawLine(88f, 176f, 88f, 272f, p); canvas.drawLine(212f, 176f, 212f, 272f, p)
        fillP(Color.argb(235, 74, 95, 138))
        for (hx in floatArrayOf(88f, 212f)) { tmpR.set(hx - 28f, 238f, hx + 28f, 258f); canvas.drawOval(tmpR, p); circ(hx, 268f, 11f) }
        seat(46f, 324f, 68f, 66f, 12f); seat(116f, 324f, 68f, 66f, 8f); seat(186f, 324f, 68f, 66f, 12f)
        seat(46f, 390f, 68f, 30f, 10f); seat(116f, 390f, 68f, 30f, 8f); seat(186f, 390f, 68f, 30f, 10f)
        seat(64f, 420f, 32f, 13f, 6f); seat(134f, 420f, 32f, 13f, 6f); seat(204f, 420f, 32f, 13f, 6f)
        strokeP(Color.argb(128, 159, 184, 200), 2f); canvas.drawLine(80f, 328f, 80f, 418f, p); canvas.drawLine(220f, 328f, 220f, 418f, p)
        fillP(Color.argb(235, 74, 95, 138))
        for (hx in floatArrayOf(80f, 220f)) { tmpR.set(hx - 24f, 395f, hx + 24f, 413f); canvas.drawOval(tmpR, p); circ(hx, 426f, 10f) }
        fillP(0xFF6F86AD.toInt()); rr(74f, 226f, 28f, 5f, 2f); rr(198f, 226f, 28f, 5f, 2f)

        // ---- touchable parts of the car: the four heated seats (a transparent red and three small dots), the two windows and the wheel
        val drvR = l2 && rhd
        fun heatDots(cxx: Float, cyy: Float, lvl: Int) {
            for (i in 0 until 3) { fillP(if (i < lvl) Color.argb(255, 255, 110, 110) else Color.argb(90, 255, 255, 255)); circ(cxx + (i - 1) * 13f, cyy, 4.6f) }
        }
        fun levelLabel(cxx: Float, cyy: Float, lvl: Int) {      // Minimal seats pop-up: a small white "Level" above the number
            p.shader = null; p.style = Paint.Style.FILL; p.color = Color.WHITE; p.textAlign = Paint.Align.CENTER
            p.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            p.textSize = 11f; canvas.drawText("Level", cxx, cyy - 6f, p)
            p.textSize = 24f; canvas.drawText(lvl.toString(), cxx, cyy + 16f, p)
            p.typeface = Typeface.DEFAULT
        }
        fun levelCol(lvl: Int) = when (lvl) { 3 -> Color.argb(168, 255, 38, 38); 2 -> Color.argb(117, 255, 78, 72); else -> Color.argb(66, 255, 130, 124) }
        fun seatHeat(who: Int, front: Boolean, left: Boolean) {
            val lvl = seatLevel(who, s)
            val x0 = if (front) (if (left) 54f else 178f) else (if (left) 46f else 186f)
            if (lvl > 0) {
                fillP(if (cu12Off) levelCol(lvl) else Color.argb(55 + 35 * lvl, 255, 50, 50))
                if (front) { rr(x0, 172f, 68f, 62f, 14f); rr(x0 + 2f, 234f, 64f, 30f, 12f); rr(x0 + 18f, 264f, 32f, 14f, 6f) }
                else { rr(x0, 324f, 68f, 66f, 12f); rr(x0, 390f, 68f, 30f, 10f); rr(x0 + 18f, 420f, 32f, 13f, 6f) }
            }
            if (cu12Off) { if (lvl > 0) levelLabel(x0 + 34f, if (front) 208f else 358f, lvl) } else heatDots(x0 + 34f, if (front) 208f else 358f, lvl)
            if (front) carZone(x0, 172f, x0 + 68f, 280f, who) else carZone(x0, 324f, x0 + 68f, 434f, who)
        }
        seatHeat(if (drvR) 1 else 0, true, true); seatHeat(if (drvR) 0 else 1, true, false)
        seatHeat(2, false, true); seatHeat(3, false, false)
        if (s.climMaxDefrost) { fillP(Color.argb(95, 255, 50, 50)); canvas.drawPath(wsPath, p) }
        if (s.rearDefrost == true) {
            path.reset(); path.moveTo(44f, 450f); path.lineTo(256f, 450f); path.lineTo(264f, 430f); path.lineTo(36f, 430f); path.close()
            fillP(Color.argb(110, 255, 50, 50)); canvas.drawPath(path, p)
        }
        carZone(36f, -8f, 264f, 66f, 10); carZone(36f, 430f, 264f, 452f, 11)

        // ---- air streams
        if (flow) {
            val faceOn = mode in 0..2; val feetOn = mode in 2..4; val winOn = mode == 4 || mode == 5
            if (faceOn) {
                for (x in floatArrayOf(50f, 124f, 176f, 250f)) { glow(x, 78f, 14f, sideCol(x)); wedge(x, 80f, x, 134f, 10f, 44f, flowShader(sideCol(x), false)) }
                glow(150f, 306f, 12f, cC)
                wedge(146f, 310f, 114f, 350f, 10f, 38f, flowShader(cC, false)); wedge(154f, 310f, 186f, 350f, 10f, 38f, flowShader(cC, false))
            }
            if (feetOn) {
                glow(86f, 126f, 16f, cL); glow(214f, 126f, 16f, cR)
                wedge(86f, 130f, 86f, 168f, 14f, 46f, flowShader(cL, false)); wedge(214f, 130f, 214f, 168f, 14f, 46f, flowShader(cR, false))
                glow(88f, 276f, 14f, cL); glow(212f, 276f, 14f, cR)
                wedge(88f, 280f, 88f, 326f, 14f, 48f, flowShader(cL, false)); wedge(212f, 280f, 212f, 326f, 14f, 48f, flowShader(cR, false))
            }
            if (winOn) {
                glow(150f, 64f, 22f, cC)
                canvas.save(); canvas.clipPath(wsPath)
                p.style = Paint.Style.FILL
                p.shader = LinearGradient(0f, 64f, 0f, 14f, intArrayOf(withA(cC, (242 * pulse).toInt()), withA(cC, (128 * pulse).toInt()), withA(cC, (38 * pulse).toInt())), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
                canvas.drawRect(0f, 0f, 300f, 70f, p)
                val sw = LinearGradient(0f, 0f, 0f, 50f, intArrayOf(withA(cC, 0), withA(cC, 140), withA(cC, 0)), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.REPEAT)
                carMat.setTranslate(0f, -ph * 50f); sw.setLocalMatrix(carMat); p.shader = sw
                canvas.drawRect(0f, 0f, 300f, 70f, p); p.shader = null
                canvas.restore()
                wedge(42f, 100f, 28f, 84f, 10f, 26f, flowShader(cL, true)); wedge(258f, 100f, 272f, 84f, 10f, 26f, flowShader(cR, true))
            }
            postInvalidateDelayed(40)
        }
        canvas.restore()
        p.shader = null
    }

    /** The cabin from above with the airflow lit by the driver's air direction, and the fan speed bars under it. */
    private fun cabin(cx: Float, top: Float, areaW: Float, areaH: Float, s: CanSnapshot, small: Boolean, btnRef: Float = areaH, cu: CloseUp? = null) {
        val barsH = (areaH * 0.15f).coerceIn(dp(20f), dp(40f))
        val labH = dp(if (small) 16f else 20f)
        val carH = areaH - barsH - labH - dp(10f)
        overheadCar(cx, top - dp(10f), areaW, carH, s, s.climSeen && s.climFan > 0, s.climDrvMode, cu)
        if (!seatsPlaced && !hideSeatIcons && cu == null) seatButtons(cx, areaW, s)
        if (cu != null && cu.side) {
            // a third-height window: the fan speed is a small vertical stepper beside the car (+ on top, the level, then -), so the car gets the whole height
            val bz = minOf(dp(32f), (areaH - dp(48f)) / 2f)
            val half = (150f * cu.k + areaW / 2f) / 2f
            val fx = if (rhdSide) cx + half else cx - half        // left of the car in left-hand drive, right of it in right-hand drive
            val y0 = top + dp(2f)
            val rp = RectF(fx - bz / 2f, y0, fx + bz / 2f, y0 + bz)
            val rm = RectF(fx - bz / 2f, y0 + bz + dp(40f), fx + bz / 2f, y0 + 2 * bz + dp(40f))
            glassBtn(rm, 0); glassBtn(rp, 1)
            val pad = dp(3f)
            fanMinus.set(rm.left - pad, rm.top - pad, rm.right + pad, rm.bottom + pad); fanPlus.set(rp.left - pad, rp.top - pad, rp.right + pad, rp.bottom + pad)
            if (newIcons && !minimal) {
                // the segments stack between + and -, in the temperature colours; the fan turns beside them (outside: left in left-hand drive, right in right-hand drive)
                val adv = if (s.climSeen && s.climFan > 0) s.climAdvice else 0
                val sw = bz * 0.9f; val sg = dp(2.5f); val sh = (dp(40f) - 6 * sg) / 7f
                for (i in 0 until 7) {
                    val bot = y0 + bz + dp(40f) - i * (sh + sg)
                    p.shader = null; p.style = Paint.Style.FILL
                    p.color = if (i < s.climFan) fanTint(i / 6f, adv) else ink(if (dayBg) 40 else 55)
                    canvas.drawRoundRect(RectF(fx - sw / 2f, bot - sh, fx + sw / 2f, bot), dp(2f), dp(2f), p)
                }
                val fz = minOf(dp(22f), bz * 0.7f)
                val fxx = if (rhdSide) fx + sw / 2f + dp(4f) + fz / 2f else fx - sw / 2f - dp(4f) - fz / 2f
                val fyy = y0 + bz + dp(20f)
                if (s.climFan > 0) { mgGlyph("fan_fill", fxx, fyy, fz, fz, ink(), ((System.currentTimeMillis() % 1100L) / 1100f) * 360f); postInvalidateOnAnimation() }
                else mgGlyph("fan_line", fxx, fyy, fz, fz, ink(150))
            } else {
                val lv = if (s.climFan == 0) "Off" else "${s.climFan}"
                text(lv, fx, y0 + bz + dp(15f), 18f, if (s.climFan == 0) ink(150) else on, true)
                text("FAN", fx, y0 + bz + dp(30f), 9f, ink(if (dayBg) 230 else 170), true)
            }
            fanRect.set(fx - bz / 2f, y0 + bz, fx + bz / 2f, y0 + bz + dp(40f))
            return
        }
        // fan speed bars
        val bt = if (cu != null) cu.bottom + dp(10f) else top + carH + dp(10f)
        val bw = minOf(dp(13f), areaW * 0.07f); val bg = dp(5f)
        val x0 = cx - (7 * bw + 6 * bg) / 2f
        val newFan = newIcons && !minimal
        val advF = if (s.climSeen && s.climFan > 0) s.climAdvice else 0
        for (i in 0 until 7) {
            if (newFan) {                       // equal segments in the temperature colours
                val rr = RectF(x0 + i * (bw + bg), bt + barsH * 0.2f, x0 + i * (bw + bg) + bw, bt + barsH * 0.2f + barsH * 0.6f)
                p.shader = null; p.style = Paint.Style.FILL
                p.color = if (i < s.climFan) fanTint(i / 6f, advF) else ink(if (dayBg) 40 else 55)
                canvas.drawRoundRect(rr, dp(2f), dp(2f), p)
                continue
            }
            val bh = barsH * (0.24f + 0.76f * i / 6f)
            val rr = RectF(x0 + i * (bw + bg), bt + barsH - bh, x0 + i * (bw + bg) + bw, bt + barsH)
            p.style = Paint.Style.FILL
            if (i < s.climFan) {
                p.color = Color.argb(60, Color.red(on), Color.green(on), Color.blue(on)); canvas.drawRoundRect(RectF(rr.left - dp(2f), rr.top - dp(2f), rr.right + dp(2f), rr.bottom + dp(2f)), bw * 0.4f, bw * 0.4f, p)
                p.color = on
            } else p.color = Color.argb(36, 255, 255, 255)
            canvas.drawRoundRect(rr, bw * 0.3f, bw * 0.3f, p)
        }
        val label = "FAN  " + (if (s.climFan == 0) "Off" else "${s.climFan}")
        p.textSize = dp(if (small) 13f else 15f); p.typeface = Typeface.DEFAULT_BOLD
        val tw0 = p.measureText(label)
        val ly = bt + barsH + labH * 0.55f
        fanRect.set(x0 - dp(24f), bt - dp(6f), x0 + 7 * bw + 6 * bg + dp(24f), ly + dp(16f))
        // - and + for the fan speed, either side of the bars: the same size and look as the temperature - / + buttons, kept inside the cabin column
        run {
            val bsT = (btnRef * 0.20f).coerceIn(dp(34f), dp(52f))
            val barsW = 7 * bw + 6 * bg
            val gapB = dp(6f)
            val roomH = (areaW - barsW) / 2f + dp(8f) - gapB            // sideways: the column's edge plus a little of the margin before the dial
            val roomV = barsH + labH + dp(8f)                           // up and down: from just under the car to the bottom of the column
            val bs = minOf(bsT, roomH, roomV)
            val fy = minOf(bt + barsH * 0.5f + dp(5f), top + areaH - bs / 2f - dp(1f))
            val mx = x0 - gapB - bs / 2f; val px = x0 + barsW + gapB + bs / 2f
            val rm = RectF(mx - bs / 2f, fy - bs / 2f, mx + bs / 2f, fy + bs / 2f)
            val rp = RectF(px - bs / 2f, fy - bs / 2f, px + bs / 2f, fy + bs / 2f)
            glassBtn(rm, 0); glassBtn(rp, 1)
            val pad = dp(3f)
            fanMinus.set(rm.left - pad, rm.top - pad, rm.right + pad, rm.bottom + pad); fanPlus.set(rp.left - pad, rp.top - pad, rp.right + pad, rp.bottom + pad)
        }
        if (newFan) {                           // the word is a fan icon: bold and turning when the fan is on, thin and still when it is off
            val fz = dp(if (small) 18f else 22f)
            if (s.climFan > 0) { mgGlyph("fan_fill", cx, ly, fz, fz, ink(), ((System.currentTimeMillis() % 1100L) / 1100f) * 360f); postInvalidateOnAnimation() }
            else mgGlyph("fan_line", cx, ly, fz, fz, ink(150))
            return
        }
        fan(cx - tw0 / 2 - dp(14f), ly, dp(if (small) 7f else 9f), ink(if (dayBg) 230 else 190))
        text(label, cx + dp(8f), ly, if (small) 13f else 15f, ink(), true)
    }

    private var seatsPlaced = false
    private val seatBtn = RectF()
    private var seatPanelOpen = false
    private fun seatLevel(who: Int, s: CanSnapshot): Int {
        if (seatOver[who] >= 0 && System.currentTimeMillis() - seatOverAt[who] < 3500) return seatOver[who]
        return (when (who) { 0 -> s.seatDrv; 1 -> s.seatPass; 2 -> s.seatRL; else -> s.seatRR }) ?: 0
    }

    /** Layout 2: four seat heating buttons either side of the car (a seat with 0 to 3 wavy lines). Nothing else moves. */
    private fun seatButtons(cx: Float, areaW: Float, s: CanSnapshot) {
        if (carRect.isEmpty()) return
        val k = carRect.width() / 300f
        val sy = 0.88f
        val side = areaW / 2f - 161f * k
        val gapV = 153f * sy * k
        val isz = minOf(side - dp(3f), dp(46f), gapV - dp(4f)).coerceAtLeast(dp(20f))
        val xl = maxOf(cx - 161f * k - dp(3f) - isz / 2f, cx - areaW / 2f + isz / 2f)
        val xr = minOf(cx + 161f * k + dp(3f) + isz / 2f, cx + areaW / 2f - isz / 2f)
        val yF = if (use3d) carRect.top + (220f + 166.55f) * C3F * k else carRect.top + 225f * sy * k
        val yR = if (use3d) carRect.top + (342f + 166.55f) * C3F * k else carRect.top + 378f * sy * k
        val drvRight = rhdSide
        // left column first: front, rear; then the right column
        val spec = listOf(
            Triple(xl, yF, if (drvRight) 1 else 0), Triple(xl, yR, 2),
            Triple(xr, yF, if (drvRight) 0 else 1), Triple(xr, yR, 3),
        )
        seatRects.clear(); seatWho.clear()
        for ((x, y, who) in spec) drawSeat(RectF(x - isz / 2f, y - isz / 2f, x + isz / 2f, y + isz / 2f), who, s)
    }

    /** One seat heating button: a glass tile with a tall Ocean-style seat (headrest, high back, cushion) and 0 to 3 wavy lines on its back. */
    private fun drawSeat(r: RectF, who: Int, s: CanSnapshot) {
        drawSeatIcon(r, seatLevel(who, s))
        seatRects.add(r); seatWho.add(who)
    }

    private fun drawSeatIcon(r: RectF, lvl: Int) {
        val isz = r.width()
        drawLiquidGlass(canvas, p, r, isz * 0.30f, dp(1f), null, glassBase)
        val x0 = r.left; val y0 = r.top
        fun px(v: Float) = x0 + v * isz
        fun py(v: Float) = y0 + v * isz
        val white = Color.WHITE
        // outlined side view of the seat, facing right
        p.shader = null; p.style = Paint.Style.STROKE; p.color = white
        p.strokeWidth = maxOf(1.5f, isz * 0.022f); p.strokeJoin = Paint.Join.ROUND; p.strokeCap = Paint.Cap.ROUND
        path.reset()
        for (k in 0 until SEAT_OUTLINE.size / 2) {
            val sx = px(SEAT_OUTLINE[2 * k]); val sy = py(SEAT_OUTLINE[2 * k + 1])
            if (k == 0) path.moveTo(sx, sy) else path.lineTo(sx, sy)
        }
        path.close(); canvas.drawPath(path, p)
        // heat waves rising from the cushion: one to three
        if (lvl > 0) {
            p.color = Color.parseColor("#FF7B7B"); p.strokeWidth = maxOf(1.6f, isz * 0.025f)
            for (i in 0 until lvl.coerceAtMost(3)) {
                val w = SEAT_WAVES[i]
                path.reset()
                for (k in 0 until w.size / 2) {
                    val wx = px(w[2 * k]); val wy = py(w[2 * k + 1])
                    if (k == 0) path.moveTo(wx, wy) else path.lineTo(wx, wy)
                }
                canvas.drawPath(path, p)
            }
        }
        // three dots under the seat show the level
        p.style = Paint.Style.FILL; p.strokeCap = Paint.Cap.BUTT
        for (i in 0 until 3) {
            p.color = if (i < lvl) white else Color.argb(90, 255, 255, 255)
            canvas.drawCircle(px(0.34f + 0.16f * i), py(0.935f), isz * 0.036f, p)
        }
    }

    /** A short panel: the two seat buttons of each side in one row under the dial, with the dial made a little smaller to make room. */
    private fun seatRow(dialLeft: Float, dialW: Float, dialRight: Float, rowTop: Float, rowH: Float, s: CanSnapshot): Boolean {
        val isz = minOf(rowH - dp(2f), dp(42f))
        if (isz < dp(26f)) return false
        seatRects.clear(); seatWho.clear()
        val drvRight = rhdSide
        val frontL = if (drvRight) 1 else 0; val frontR = if (drvRight) 0 else 1
        p.typeface = Typeface.DEFAULT_BOLD
        val sp = dp(14f); val lg = dp(6f)
        // one label size for both sides: the largest (13 down to 9) at which the longest name still fits beside the buttons, so the right side is never left without labels
        val allNames = listOf(seatName(frontL), seatName(frontR), seatName(2))
        var ts = 13f
        fun labW(t: Float): Float { p.textSize = dp(t); return allNames.maxOf { p.measureText(it) } }
        while (ts > 9f && 2 * (isz + lg + labW(ts)) + sp > dialW - dp(8f)) ts -= 0.5f
        val withLab = 2 * (isz + lg + labW(ts)) + sp <= dialW - dp(8f)
        val lw = labW(ts)
        fun row(colX: Float, front: Int, rear: Int) {
            val names = listOf(seatName(front), seatName(rear))
            val total = if (withLab) 2 * (isz + lg + lw) + sp else 2 * isz + sp
            var x = colX + dialW / 2f - total / 2f
            val y = rowTop + (rowH - isz) / 2f
            for ((i, who) in listOf(front, rear).withIndex()) {
                drawSeat(RectF(x, y, x + isz, y + isz), who, s)
                x += isz
                if (withLab) { text(names[i], x + lg, y + isz / 2f, ts, Color.argb(220, 255, 255, 255), true, Paint.Align.LEFT); x += lg + lw }
                x += sp
            }
        }
        row(dialLeft, frontL, 2); row(dialRight, frontR, 3)
        return true
    }

    private fun seatName(who: Int) = when (who) { 0 -> "Driver"; 1 -> "Front Pass"; else -> "Rear" }

    /** The full climate screen: the seat buttons go in the empty space under each dial, beside the car. False when that space is too small. */
    private fun seatBesideCar(dialLeft: Float, dialW: Float, dialRight: Float, dialTop: Float, dialH: Float, s: CanSnapshot): Boolean {
        val bs = (dialH * 0.20f).coerceIn(dp(34f), dp(52f))
        val dd = minOf(dialH * 0.80f, dialW * 0.88f, (dialH - bs - dp(6f)) / 0.827f)
        val freeTop = dialTop + dd * 0.827f + dp(6f) + bs + dp(10f)
        val freeH = dialTop + dialH - freeTop
        if (freeH < dp(44f)) return false
        val gap = dp(8f)
        val labW = dp(84f)
        val isz = minOf((freeH - gap) / 2f - dp(2f), dp(72f), dialW - labW - dp(26f))
        if (isz < dp(30f)) return false
        seatRects.clear(); seatWho.clear()
        val drvRight = rhdSide
        val frontL = if (drvRight) 1 else 0; val frontR = if (drvRight) 0 else 1
        val unitW = isz + dp(10f) + labW
        val topY = freeTop + (freeH - (2 * isz + gap)) / 2f
        fun unit(left: Boolean, colX: Float, front: Int, rear: Int) {
            val bx = if (left) colX + dialW / 2f - unitW / 2f else colX + dialW / 2f + unitW / 2f - isz   // left side: button then name; right side: name then button
            for ((i, who) in listOf(front, rear).withIndex()) {
                val y = topY + i * (isz + gap)
                drawSeat(RectF(bx, y, bx + isz, y + isz), who, s)
                if (left) text(seatName(who), bx + isz + dp(10f), y + isz / 2f, 15f, Color.argb(220, 255, 255, 255), true, Paint.Align.LEFT)
                else text(seatName(who), bx - dp(10f), y + isz / 2f, 15f, Color.argb(220, 255, 255, 255), true, Paint.Align.RIGHT)
            }
        }
        unit(true, dialLeft, frontL, 2)
        unit(false, dialRight, frontR, 3)
        return true
    }

    private fun pillW(label: String, value: String, small: Boolean, tight: Boolean): Float {
        p.typeface = Typeface.DEFAULT; p.textSize = dp(if (small) 11f else 12f); val lw = p.measureText(label)
        p.typeface = Typeface.DEFAULT_BOLD; p.textSize = dp(if (small) 13f else 15f); val vw = p.measureText(value)
        return dp(if (tight) 9f else 12f) * 2 + lw + dp(if (tight) 5f else 6f) + vw
    }
    private fun pill(right: Float, cy: Float, ph: Float, label: String, value: String, small: Boolean, tight: Boolean = false): Float {
        p.typeface = Typeface.DEFAULT; p.textSize = dp(if (small) 11f else 12f); val lw = p.measureText(label)
        p.typeface = Typeface.DEFAULT_BOLD; p.textSize = dp(if (small) 13f else 15f); val vw = p.measureText(value)
        val pad = dp(if (tight) 9f else 12f); val gp = dp(if (tight) 5f else 6f)
        val r = RectF(right - (pad * 2 + lw + gp + vw), cy - ph / 2, right, cy + ph / 2)
        p.style = Paint.Style.FILL; p.color = Color.argb(18, 255, 255, 255); canvas.drawRoundRect(r, ph / 2, ph / 2, p)
        stroke(Color.argb(34, 255, 255, 255), 1f); canvas.drawRoundRect(r, ph / 2, ph / 2, p)
        text(label, r.left + pad, cy, if (small) 11f else 12f, ink(if (dayBg) 230 else 190), false, Paint.Align.LEFT)
        text(value, r.left + pad + lw + gp, cy, if (small) 13f else 15f, ink(), true, Paint.Align.LEFT)
        return r.left
    }

    private var drawFailAt = 0L
    /** Draws the Climate screen; a drawing error is written to the event log (with its stack trace) instead of closing the app. */
    override fun onDraw(c: Canvas) {
        try { drawAll(c) } catch (t: Throwable) {
            val now = System.currentTimeMillis()
            if (now - drawFailAt > 10000L) { drawFailAt = now; EventLog.add("climate screen drawing failed: " + android.util.Log.getStackTraceString(t).take(3000)) }
        }
    }

    private fun drawAll(c: Canvas) {
        canvas = c
        val w = width.toFloat(); val h = height.toFloat()
        val s = snap
        d = baseD
        if (seatOnly) {
            stage = 1; seatRects.clear(); seatWho.clear(); carZones.clear(); seatBtn.set(0f, 0f, 1f, 1f)
            if (seatPanelOpen) drawSeatPopup(w, h, s)
            if (!seatPanelOpen) post { closeSeatOnly() }
            return
        }
        // the screen adapts to the height it gets: dials and car, then - temp + buttons, then the short version
        val hdp = h / baseD
        stage = if (hdp >= 340f) 0 else if (hdp >= 150f) 1 else 2
        val hd = h / d
        val small = hd < 470f                          // a third-height window: everything a little tighter
        // background: the dashboard's colour, a touch lighter at the top
        val shT = sheet && minimal                                      // the split-screen sheet: rounded top corners, a raised look
        val rad = if (shT) dp(26f) else if (floating) dp(28f) else 0f
        val bgB = if (shT) h + rad else h                               // (the bottom corners fall below the view and are not seen)
        p.style = Paint.Style.FILL
        // fully opaque: a solid base first, then the skin's top-to-bottom gradient (the same colours as behind the kW and Speed gauges)
        val solid = bgColor or (0xFF shl 24)
        p.color = solid
        c.drawRoundRect(RectF(0f, 0f, w, bgB), rad, rad, p)
        p.shader = LinearGradient(0f, 0f, 0f, h, bgTopColor or (0xFF shl 24), solid, Shader.TileMode.CLAMP)
        c.drawRoundRect(RectF(0f, 0f, w, bgB), rad, rad, p); p.shader = null
        if (shT) {
            // raised, bevelled edges along the top and the sides (nothing along the bottom): lit from the top left
            val lay = c.saveLayer(0f, 0f, w, h, null)
            p.style = Paint.Style.FILL
            val bw = dp(12f)
            c.save(); path.reset(); path.addRoundRect(RectF(0f, 0f, w, bgB), rad, rad, Path.Direction.CW); c.clipPath(path)
            p.shader = LinearGradient(0f, 0f, 0f, dp(20f), Color.argb(95, 255, 255, 255), Color.argb(0, 255, 255, 255), Shader.TileMode.CLAMP); c.drawRect(0f, 0f, w, dp(20f), p)
            p.shader = LinearGradient(0f, 0f, bw, 0f, Color.argb(70, 255, 255, 255), Color.argb(0, 255, 255, 255), Shader.TileMode.CLAMP); c.drawRect(0f, rad, bw, h, p)
            p.shader = LinearGradient(w, 0f, w - bw, 0f, Color.argb(45, 255, 255, 255), Color.argb(0, 255, 255, 255), Shader.TileMode.CLAMP); c.drawRect(w - bw, rad, w, h, p)
            p.shader = null; c.restore()
            stroke(Color.argb(235, 255, 255, 255), 1.2f); c.drawRoundRect(RectF(1f, 1f, w - 1f, bgB), rad, rad, p)                 // the bright rim
            stroke(Color.argb(130, 0, 0, 0), 1.4f); c.drawRoundRect(RectF(dp(3.2f), dp(3.2f), w - dp(3.2f), bgB), rad - dp(2f), rad - dp(2f), p)   // the groove just inside it
            stroke(Color.argb(95, 255, 255, 255), 1f); c.drawRoundRect(RectF(dp(4.8f), dp(4.8f), w - dp(4.8f), bgB), rad - dp(3.6f), rad - dp(3.6f), p)   // and a faint lit edge after the groove
            // the bevel fades out towards the bottom: nothing is drawn along the bottom edge
            p.style = Paint.Style.FILL
            p.shader = LinearGradient(0f, h * 0.55f, 0f, h * 0.97f, Color.argb(0, 0, 0, 0), Color.argb(255, 0, 0, 0), Shader.TileMode.CLAMP)
            p.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_OUT); c.drawRect(0f, h * 0.55f, w, h, p)
            p.xfermode = null; p.shader = null
            c.restoreToCount(lay)
        }
        if (floating && !shT) { stroke(Color.argb(70, 255, 255, 255), 1.5f); c.drawRoundRect(RectF(1f, 1f, w - 1f, h - 1f), rad, rad, p) }
        if (minimal) { stage = 1; drawMinimal(w, h, s); return }
        if (stage >= 1) { drawSmall(w, h, s); return }
        val m = dp(if (small) 12f else 16f)
        val gap = dp(if (small) 6f else 8f)
        val topY = dp(if (small) 8f else 12f)
        val headH = dp(if (small) 40f else 56f)
        val footH = dp(if (small) 40f else 50f)
        val tileH = (h * 0.155f).coerceIn(dp(60f), dp(100f))
        val chipH = (h * 0.104f).coerceIn(dp(40f), dp(62f))
        val tilesTop = h - footH - gap - tileH
        val chipsTop = tilesTop - gap - chipH
        val dialTop = topY + headH
        val dialH = chipsTop - gap - dialTop
        // Layout 1 and 2 with the 3D car, in every climate view: the car is a big close-up of the cabin (see CloseUp)
        val closeUp = use3d
        var hdrL = 0f; var hdrR = w                   // how far the title and the pills reach in from each side (the close-up car must not cover them)

        // ---- header: power, title, cabin and outside readings
        run {
            val ps = headH * 0.80f
            // right-hand drive: the whole header is mirrored (power button on the right, readings on the left)
            val flip = rhdSide
            if (flip) powerRect.set(w - m - ps, topY + (headH - ps) / 2, w - m, topY + (headH + ps) / 2)
            else powerRect.set(m, topY + (headH - ps) / 2, m + ps, topY + (headH + ps) / 2)
            val isOff = s.climSeen && s.climFan == 0
            val pc = if (isOff) Color.parseColor("#FF5A5A") else on
            p.style = Paint.Style.FILL; p.color = Color.argb(22, Color.red(pc), Color.green(pc), Color.blue(pc))
            c.drawRoundRect(RectF(powerRect.left - dp(3f), powerRect.top - dp(3f), powerRect.right + dp(3f), powerRect.bottom + dp(3f)), ps * 0.34f, ps * 0.34f, p)
            p.color = Color.argb(if (isOff) 70 else 40, Color.red(pc), Color.green(pc), Color.blue(pc))
            c.drawRoundRect(powerRect, ps * 0.30f, ps * 0.30f, p)
            stroke(pc, 1.8f); c.drawRoundRect(powerRect, ps * 0.30f, ps * 0.30f, p)
            powerIcon(powerRect.centerX(), powerRect.centerY() + ps * 0.03f, ps * 0.26f, Color.WHITE)
            if (flip) text("Climate", powerRect.left - dp(12f), powerRect.centerY(), if (small) 18f else 22f, ink(), true, Paint.Align.RIGHT)
            else text("Climate", powerRect.right + dp(12f), powerRect.centerY(), if (small) 18f else 22f, ink(), true, Paint.Align.LEFT)
            val ph = dp(if (small) 26f else 32f)
            p.typeface = Typeface.DEFAULT_BOLD; p.textSize = dp(if (small) 18f else 22f); val titleW = p.measureText("Climate")
            val outLab = if (closeUp) "Out" else "Outside"
            maxRect.setEmpty(); restRect.setEmpty()
            val bz = minOf(headH * 0.8f, dp(40f))
            if (flip) maxRestAt(m, powerRect.centerY(), bz) else maxRestAt(w - m - 2 * bz - dp(6f), powerRect.centerY(), bz)
            val pillR = w - m - 2 * bz - dp(16f)
            if (flip) {
                val out = temp(s.outsideC); val cab = temp(s.cabinC)
                val pw = { lab: String, v: String -> p.typeface = Typeface.DEFAULT; p.textSize = dp(if (small) 11f else 12f); val a = p.measureText(lab)
                    p.typeface = Typeface.DEFAULT_BOLD; p.textSize = dp(if (small) 13f else 15f); dp(if (closeUp) 9f else 12f) * 2 + a + dp(if (closeUp) 5f else 6f) + p.measureText(v) }
                val oW = pw(outLab, out)
                pill(m + 2 * bz + dp(16f) + oW, powerRect.centerY(), ph, outLab, out, small, closeUp)
                val rEdge = m + 2 * bz + dp(16f) + oW + dp(8f) + pw("Cabin", cab)
                pill(rEdge, powerRect.centerY(), ph, "Cabin", cab, small, closeUp)
                hdrL = rEdge; hdrR = powerRect.left - dp(12f) - titleW
            } else {
                val l1 = pill(pillR, powerRect.centerY(), ph, outLab, temp(s.outsideC), small, closeUp)
                hdrR = pill(l1 - dp(8f), powerRect.centerY(), ph, "Cabin", temp(s.cabinC), small, closeUp)
                hdrL = powerRect.right + dp(12f) + titleW
            }
        }

        // ---- the two dials and the cabin between them
        tempBtns.clear(); tempBtnInfo.clear(); modeRects.clear(); seatRects.clear(); seatWho.clear()
        val cabinW = if (closeUp) (if (hideSeatIcons) w * (if (small) 0.44f else 0.38f) else w * 0.32f) else w * 0.30f
        val dialW = (w - cabinW - 3 * m) / 2f
        val drvRight = rhdSide
        seatRects.clear(); seatWho.clear()
        seatBtn.setEmpty(); seatPanelOpen = false
        val bs0 = (dialH * 0.20f).coerceIn(dp(34f), dp(52f))
        val dd0 = minOf(dialH * 0.80f, dialW * 0.88f, (dialH - bs0 - dp(6f)) / 0.827f)
        val free0 = dialH - (dd0 * 0.827f + dp(6f) + bs0 + dp(10f))
        var dialH2 = dialH
        if (hideSeatIcons) seatsPlaced = true
        else if (free0 >= dp(44f)) seatsPlaced = seatBesideCar(m, dialW, w - m - dialW, dialTop, dialH, s)
        else {
            // not enough room under the dials (the media card is also showing): shrink the dials a little and put the seat buttons in a row under them
            val rowH = dp(42f)
            val dh2 = dialH - rowH - dp(4f)
            seatsPlaced = dh2 >= dp(130f) && seatRow(m, dialW, w - m - dialW, dialTop + dh2 + dp(4f), rowH, s)
            if (seatsPlaced) dialH2 = dh2
        }
        dial(m, dialW, dialTop, dialH2, if (drvRight) "PASSENGER" else "DRIVER", if (drvRight) s.climPassT else s.climDrvT, !drvRight)
        dial(w - m - dialW, dialW, dialTop, dialH2, if (drvRight) "DRIVER" else "PASSENGER", if (drvRight) s.climDrvT else s.climPassT, drvRight)
        var cu: CloseUp? = null
        if (closeUp) {
            val bH = (dialH * 0.15f).coerceIn(dp(20f), dp(40f)); val lH = dp(if (small) 16f else 20f)
            val cTop = topY
            val cBottom = if (small) dialTop + dialH else dialTop + dialH - bH - lH - dp(10f)
            val room = minOf(w / 2f - hdrL, hdrR - w / 2f) - dp(8f)          // keep clear of the title and the pills
            val kk = minOf((cBottom - cTop) / (CU_YB - CU_YA), (cabinW - (if (small) dp(58f) else 0f)) / 300f, room / 150f).coerceAtLeast(0.05f)
            cu = CloseUp(kk, cTop, cBottom, small)
        }
        cabin(w / 2f, dialTop, cabinW, dialH, s, small, dialH2, cu)

        // ---- air direction (the driver's; the car has no separate passenger airflow)
        run {
            val names = listOf("Face", "Face + Feet", "Feet", "Feet + Screen", "Screen")
            val cg = dp(if (small) 6f else 10f)
            val cw = (w - 2 * m - 4 * cg) / 5f
            for (i in 0 until 5) {
                val rr = RectF(m + i * (cw + cg), chipsTop, m + i * (cw + cg) + cw, chipsTop + chipH)
                val md = modeOrder[i]
                val lit = s.climSeen && s.climDrvMode == md
                val cr = chipH * 0.32f
                drawLiquidGlass(c, p, rr, cr, dp(1f), if (lit && !newIcons) on else null, glassBase)
                if (lit && newIcons) litOutline(rr, cr)
                chipContent(rr, md, lit, chipH, names[md - 1], if (small) 11f else 12f)
                modeRects.add(rr)
            }
        }

        // ---- function tiles
        val cols = 7
        tile(0, cols, m, tilesTop, w - 2 * m, tileH, "A/C", s.climAc, on, small) { x, yy, r, col -> snowflake(x, yy, r, col) }
        tile(1, cols, m, tilesTop, w - 2 * m, tileH, "Heated wheel", s.climWheelOn(), Color.parseColor("#F23A32"), small) { x, yy, r, col -> wheel(x, yy, r, col) }
        tile(2, cols, m, tilesTop, w - 2 * m, tileH, "Defrost", s.climMaxDefrost, Color.parseColor("#F23A32"), small) { x, yy, r, col -> defrost(x, yy, r, col) }
        tile(3, cols, m, tilesTop, w - 2 * m, tileH, "Rear Defrost", s.rearDefrost == true, Color.parseColor("#F23A32"), small) { x, yy, r, col -> rearDefrost(x, yy, r, col) }
        tile(4, cols, m, tilesTop, w - 2 * m, tileH, "Recirc", s.climSeen && !s.climOuterAir, if (newIcons && !minimal) on else cool, small) { x, yy, r, col -> recirc(x, yy, r, col, s.climOuterAir) }
        tile(5, cols, m, tilesTop, w - 2 * m, tileH, "Sync", s.climSync, on, small) { x, yy, r, col -> sync(x, yy, r, col) }
        tile(6, cols, m, tilesTop, w - 2 * m, tileH, "Auto", s.climAuto, on, small) { x, yy, r, col -> autoIcon(x, yy, r, col) }
        wheelRect.setEmpty(); btnRects.clear()
        if (fanControl) {
            val gp = tileGap(small); val tw1 = (w - 2 * m - gp * (cols - 1)) / cols
            val wx = m + 1 * (tw1 + gp); wheelRect.set(wx, tilesTop, wx + tw1, tilesTop + tileH)
            for (ti in listOf(0, 2, 4, 5, 6)) { val xx = m + ti * (tw1 + gp); btnRects.add(RectF(xx, tilesTop, xx + tw1, tilesTop + tileH)) }
        }

        // ---- close buttons at both bottom corners, status between them
        val xs = dp(if (small) 34f else 38f)
        val cw = maxOf(xs, dp(44f))                 // the Close buttons are round X buttons now: the touch area is at least 44 dp
        val bp = dp(if (small) 6f else 10f)
        if (l2) {
            // Layout 2: a single Close, at the driver's side (left in left-hand drive, right in right-hand drive)
            val gripClear = 0f         // the grip is only drawn while the card is selected, so the X sits at the corner like the one on the other side
            if (rhd) closeRect.set(w - m - cw - gripClear, h - bp - xs, w - m - gripClear, h - bp) else closeRect.set(m, h - bp - xs, m + cw, h - bp)
            closeRect2.set(1e4f, 1e4f, 1e4f + 1f, 1e4f + 1f)
        } else {
            closeRect.set(m, h - bp - xs, m + cw, h - bp)
            closeRect2.set(w - m - cw, h - bp - xs, w - m, h - bp)      // (mirrors the left X; the grip only shows while the card is selected)
        }
        for (cr in listOf(closeRect, closeRect2)) {
            if (cr.left > w) continue
            // a round X in the corner the old Close pill was in (the circle hugs the screen edge side of the touch area)
            val cxr = if (cr.centerX() < w / 2) cr.left + xs / 2 else cr.right - xs / 2
            val cyr = cr.centerY()
            p.style = Paint.Style.FILL; p.color = Color.argb(40, 255, 255, 255); c.drawCircle(cxr, cyr, xs / 2, p)
            stroke(Color.argb(100, 255, 255, 255), 1.4f); c.drawCircle(cxr, cyr, xs / 2, p)
            stroke(ink(), if (small) 2.2f else 2.6f); p.strokeCap = Paint.Cap.ROUND
            val xa = xs * 0.2f
            c.drawLine(cxr - xa, cyr - xa, cxr + xa, cyr + xa, p); c.drawLine(cxr + xa, cyr - xa, cxr - xa, cyr + xa, p)
            p.strokeCap = Paint.Cap.BUTT
        }
        val state = when (s.climState) { 0 -> "starting"; 1 -> "low-voltage"; 2 -> "high-voltage on"; 3 -> "charging"; 4 -> "remote"; 5 -> "HV discharge"; 6 -> "delay"; else -> "--" }
        val advice = when (s.climAdvice) { 1 -> "natural air"; 2 -> "cold air"; 3 -> "hot air"; else -> "" }
        val parts = ArrayList<String>()
        if (s.climSeen) parts.add("A/C unit: $state")
        if (s.climRemote == 1) parts.add("remote A/C running")
        if (advice.isNotEmpty()) parts.add(advice)
        val fy0 = h - bp - xs / 2
        val footW = if (l2) w - 2 * (m + cw + dp(16f)) else closeRect2.left - closeRect.right - dp(16f)
        var fy = fy0
        if (!s.climSeen) fitText("Waiting for the A/C unit (no 0x373 frames yet)", w / 2, fy, if (small) 11f else 12f, warm, false, footW)
        else fitText(parts.joinToString("  ·  "), w / 2, fy - (if (s.climFault || s.climLimited || s.wheelHeat == null) dp(9f) else 0f), if (small) 11f else 12f, Color.argb(190, 255, 255, 255), false, footW)
        if (s.climSeen) {
            if (s.climFault) text("Thermal system fault", w / 2, fy + dp(10f), 11f, Color.parseColor("#FF5A5A"), true)
            else if (s.climLimited) text("Thermal functions limited", w / 2, fy + dp(10f), 11f, warm, true)
            else if (s.wheelHeat == null) text("Heated wheel status not received", w / 2, fy + dp(10f), 10f, Color.argb(120, 255, 255, 255))
        }
        drawNotice(w / 2, tilesTop - dp(26f), w - 2 * m)
        if (paintOpen) paintPopup()
    }

    private fun CanSnapshot.climWheelOn() = WheelPending.on(wheelHeat)

    /** The header bar of the smaller and Minimal climate screens: close, outside / cabin readings, power and title, maximize / restore. */
    private fun drawSmallHeader(w: Float, pad: Float, hdrH: Float, m: Float, s: CanSnapshot) {
            val cyh = pad + hdrH / 2f; val ps = hdrH * 0.88f
            val bsz = minOf(hdrH * 0.86f, dp(34f))
            fun hdrBtn(r: RectF) {
                p.style = Paint.Style.FILL; p.color = Color.argb(40, 255, 255, 255); canvas.drawRoundRect(r, r.width() * 0.3f, r.width() * 0.3f, p)
                stroke(Color.argb(100, 255, 255, 255), 1.2f); canvas.drawRoundRect(r, r.width() * 0.3f, r.width() * 0.3f, p)
            }
            // top left: close (not on the automatic panel)
            val lead = splitMin || noX
            val mir = lead && rhd
            if ((!inlinePanel || minimal) && !sheet && !noX) {      // (the Minimal screen keeps its close button even as the Layout 2 automatic panel in full screen)
                if (mir) closeSmall.set(w - m - bsz, cyh - bsz / 2f, w - m, cyh + bsz / 2f) else closeSmall.set(m, cyh - bsz / 2f, m + bsz, cyh + bsz / 2f)
                p.style = Paint.Style.FILL; p.color = Color.argb(40, 255, 255, 255); canvas.drawCircle(closeSmall.centerX(), closeSmall.centerY(), bsz / 2f, p)
                stroke(Color.argb(100, 255, 255, 255), 1.2f); canvas.drawCircle(closeSmall.centerX(), closeSmall.centerY(), bsz / 2f, p)
                stroke(ink(), 2.2f); p.strokeCap = Paint.Cap.ROUND
                val xa = bsz * 0.2f; val cxr = closeSmall.centerX(); val cyr = closeSmall.centerY()
                canvas.drawLine(cxr - xa, cyr - xa, cxr + xa, cyr + xa, p); canvas.drawLine(cxr + xa, cyr - xa, cxr - xa, cyr + xa, p)
                p.strokeCap = Paint.Cap.BUTT
            }
            // top right: maximize and restore
            restRect.set(w - m - bsz, cyh - bsz / 2f, w - m, cyh + bsz / 2f)
            maxRect.set(restRect.left - dp(6f) - bsz, cyh - bsz / 2f, restRect.left - dp(6f), cyh + bsz / 2f)
            if (!splitMin) hdrBtn(maxRect); if (!splitMin) hdrBtn(restRect)
            if (!splitMin) run {
                val ga = bsz * 0.22f
                stroke(if (maximized) ink(110) else ink(), 1.9f)
                canvas.drawRoundRect(maxRect.centerX() - ga, maxRect.centerY() - ga, maxRect.centerX() + ga, maxRect.centerY() + ga, 2f * d, 2f * d, p)
                stroke(if (maximized) ink() else ink(110), 1.9f)
                val rc = restRect.centerX(); val rcy = restRect.centerY(); val sa = ga * 0.78f
                canvas.drawRoundRect(rc - ga, rcy - ga + sa * 0.5f, rc + sa * 0.5f, rcy + ga + sa * 0.5f - sa * 0.5f, 2f * d, 2f * d, p)
                canvas.drawRoundRect(rc - sa * 0.5f, rcy - ga - sa * 0.5f + sa * 0.5f, rc + ga, rcy + sa * 0.5f, 2f * d, 2f * d, p)
            }
            // the outside and cabin temperatures, left of those
            val ph = hdrH * 0.80f
            val rightEdge = if (splitMin) w - m else maxRect.left
            val leftEdge = if (mir && !splitMin) m else m
            if (splitMin) { maxRect.setEmpty(); restRect.setEmpty() }      // no maximize / restore buttons in split screen
            var l2x: Float
            if (mir) {       // right-hand drive: the temperatures go to the left side
                val wC = pillW("Cabin", temp(s.cabinC), true, true); val wO = pillW("Out", temp(s.outsideC), true, true)
                pill(leftEdge + wC, cyh, ph, "Cabin", temp(s.cabinC), true, true); pill(leftEdge + wC + dp(8f) + wO, cyh, ph, "Out", temp(s.outsideC), true, true)
                l2x = w
            } else {
                val l1 = pill(rightEdge - dp(10f), cyh, ph, "Out", temp(s.outsideC), true, true)
                l2x = pill(l1 - dp(8f), cyh, ph, "Cabin", temp(s.cabinC), true, true)
            }
            // the on / off button and the title in the centre, kept clear of the close button and the temperatures
            val tsz = (hdrH / d * 0.52f).coerceIn(12f, 20f)
            p.typeface = Typeface.DEFAULT_BOLD; p.textSize = dp(tsz); val titleW = p.measureText("Climate")
            val gw = ps + dp(10f) + titleW
            val leftLim = (if (closeSmall.isEmpty) m else closeSmall.right) + dp(10f)
            val noBtn = sheet || closeSmall.isEmpty
            val mirR = if (splitMin) w - m else maxRect.left - dp(10f)
            val gx = if (mir) (if (noBtn) mirR else closeSmall.left - dp(10f)) - gw else if (lead) (if (noBtn) m else closeSmall.right + dp(10f)) else maxOf(minOf(w / 2f - gw / 2f, l2x - dp(10f) - gw), leftLim)      // the sheet has no X (swipe it down): the on/off button and title take its place
            powerRect.set(gx, cyh - ps / 2f, gx + ps, cyh + ps / 2f)
            val isOff = s.climSeen && s.climFan == 0
            val pc = if (isOff) Color.parseColor("#FF5A5A") else on
            p.style = Paint.Style.FILL; p.color = Color.argb(if (isOff) 70 else 40, Color.red(pc), Color.green(pc), Color.blue(pc))
            canvas.drawRoundRect(powerRect, ps * 0.30f, ps * 0.30f, p)
            stroke(pc, 1.6f); canvas.drawRoundRect(powerRect, ps * 0.30f, ps * 0.30f, p)
            powerIcon(powerRect.centerX(), powerRect.centerY() + ps * 0.03f, ps * 0.26f, Color.WHITE)
            text("Climate", powerRect.right + dp(10f), cyh, tsz, ink(), true, Paint.Align.LEFT)
    }

    /** The seat window: dims the screen, four seats in a row with names under them. */
    private fun drawSeatWindow(w: Float, h: Float, s: CanSnapshot) {
        val m = dp(10f); val pad = dp(6f); val drvRight = rhdSide
            // the seat window of the short version: dims the screen, four seats in a row with names under them
            p.style = Paint.Style.FILL; p.color = seatSolidBg(); canvas.drawRect(0f, 0f, w, h, p)
            val pw = minOf(w - 2 * m, dp(460f)); val ph = h - 2 * pad
            val pr = RectF(w / 2f - pw / 2f, pad, w / 2f + pw / 2f, pad + ph)
            p.color = seatSolidPanel(); canvas.drawRoundRect(pr, dp(16f), dp(16f), p)
            drawLiquidGlass(canvas, p, pr, dp(16f), dp(1f), null, glassBase)
            val labH = dp(16f)
            val isz = minOf(ph - labH - dp(14f), pw / 4f - dp(14f), dp(64f)).coerceAtLeast(dp(24f))
            val cw = pw / 4f
            val ordL = if (drvRight) 1 else 0; val ordR = if (drvRight) 0 else 1
            val order = intArrayOf(ordL, ordR, 2, 3)
            val names = arrayOf(seatName(ordL), seatName(ordR), "Rear left", "Rear right")
            seatRects.clear(); seatWho.clear()
            val top = pr.top + (ph - isz - labH) / 2f
            for (i in 0 until 4) {
                val cx0 = pr.left + cw * (i + 0.5f)
                drawSeat(RectF(cx0 - isz / 2f, top, cx0 + isz / 2f, top + isz), order[i], s)
                text(names[i], cx0, top + isz + labH * 0.7f, 11f, Color.argb(230, 255, 255, 255), true)
            }
    }

    // ---------------------------------------------------------------- the Minimal climate screens (Settings: "Use Minimal Climate screens")
    private val mgCache = HashMap<String, Bitmap?>()
    private val mgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val mgModes = intArrayOf(1, 2, 3, 4, 5)          // Face, Face + Feet, Feet, Feet + Screen, Screen: always in this order, left to right
    private fun mgBmp(n: String): Bitmap? = mgCache.getOrPut(n) {
        val id = resources.getIdentifier("mg_$n", "drawable", context.packageName)
        if (id == 0) null else android.graphics.BitmapFactory.decodeResource(resources, id)
    }

    /** A white-on-transparent glyph, tinted [col], fitted (keeping its shape) into a box around the centre. */
    private fun mgGlyph(n: String, cx: Float, cy: Float, bw: Float, bh: Float, col: Int, rot: Float = 0f) {
        val b = mgBmp(n) ?: return
        val k = minOf(bw / b.width, bh / b.height)
        val gw = b.width * k; val gh = b.height * k
        mgPaint.colorFilter = android.graphics.PorterDuffColorFilter(col, android.graphics.PorterDuff.Mode.SRC_IN)
        if (rot != 0f) { canvas.save(); canvas.rotate(rot, cx, cy) }
        canvas.drawBitmap(b, null, RectF(cx - gw / 2f, cy - gh / 2f, cx + gw / 2f, cy + gh / 2f), mgPaint)
        if (rot != 0f) canvas.restore()
        mgPaint.colorFilter = null
    }

    private val mgRed = Color.parseColor("#F23A32")
    private val mgRedFg = Color.parseColor("#FF8F89")

    /** One Minimal button: state 0 off, 1 on (the skin colour), 2 on and red (heating and defrost). Icon and name, icon only or name only (Settings). */
    /** A glyph in one colour; or, with [tint], either the whole glyph in the tint, or (layered) its body in [col] and its coloured part (arrows / screen) in the tint. */
    private fun mgDraw(n: String, cx: Float, cy: Float, bw: Float, bh: Float, col: Int, tint: Int, layered: Boolean) {
        if (tint == 0) mgGlyph(n, cx, cy, bw, bh, col)
        else if (layered) { mgGlyph(n + "_r", cx, cy, bw, bh, col); mgGlyph(n + "_c", cx, cy, bw, bh, tint) }
        else mgGlyph(n, cx, cy, bw, bh, tint)
    }

    /** The word MAX under the Defrost windshield (the icon itself keeps its place, in line with the others). */
    /** Layout 5's climate keys draw the Minimal screen's icons through this: the glyph in the box (bw x bh) centred on (r.centerX, cy), plus the MAX / SYNC wording where the Minimal screen has it. */
    fun l5Glyph(c: Canvas, glyph: String, r: RectF, cy: Float, bw: Float, bh: Float, col: Int, tag: Boolean) {
        canvas = c; d = baseD
        val (fw, fh) = dfBox(glyph, bw, bh)
        mgDraw(glyph, r.centerX(), cy, fw, fh, col, 0, false)
        if (tag) maxTag(r, glyph, cy, fw, fh, col, minOf(bw, bh))
    }
    private fun maxTag(r: RectF, glyph: String, cy: Float, bw: Float, bh: Float, fg: Int, autoSide: Float = 0f) {
        if (glyph == "sync") {                                  // the Sync icon is just the ring, the word goes in the middle: the same bold condensed lettering and size as AUTO in the next button
            val sb = mgBmp(glyph) ?: return
            val gw = sb.width * minOf(bw / sb.width, bh / sb.height)
            val ref = if (autoSide > 0f) autoSide else gw / 1.15f
            p.style = Paint.Style.FILL; p.shader = null; p.color = fg; p.textAlign = Paint.Align.CENTER
            p.typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
            p.textSize = ref * 0.338f
            val tw = p.measureText("SYNC"); val lim = gw * 0.72f
            if (tw > lim && tw > 0f) p.textSize = p.textSize * lim / tw
            canvas.drawText("SYNC", r.centerX(), cy + p.textSize * 0.355f, p)
            p.typeface = Typeface.DEFAULT
            return
        }
        if (glyph != "defrost" && glyph != "rear") return
        val b = mgBmp(glyph) ?: return
        val gh = b.height * minOf(bw / b.width, bh / b.height)
        val sz = (r.height() / d * 0.176f).coerceIn(10.4f, 17f)
        fitText(if (glyph == "rear") "REAR" else "MAX", r.centerX(), cy + gh / 2f + dp(sz * 0.85f), sz, fg, true, r.width() * 0.8f)
    }

    /** Defrost and Rear defrost are drawn at one shared height at every size, so their tops and bottoms line up (the windshield is the wider picture, so it sets the limit). */
    private fun dfBox(glyph: String, bw: Float, bh: Float): Pair<Float, Float> {
        if (glyph != "defrost" && glyph != "rear") return Pair(bw, bh)
        val df = mgBmp("defrost") ?: return Pair(bw, bh); val g = mgBmp(glyph) ?: return Pair(bw, bh)
        val hh = minOf(bh, bw * df.height / df.width)
        return Pair(hh * g.width / g.height, hh)
    }

    private fun mgCell(r: RectF, glyph: String, label: String, state: Int, labelLine: Float, tint: Int = 0, layered: Boolean = false, tag: Boolean = true) {
        val cr = minOf(minOf(r.height(), r.width()) * 0.22f, dp(18f))
        val acc = on
        val fill = if (dayBg) Color.argb(22, 0, 0, 0) else Color.argb(30, 255, 255, 255)      // no tint fill in any state: an active button gets a white outline and a coloured icon
        val line = if (state == 0) ink(70) else ink()
        val fg = when (state) { 2 -> Color.parseColor("#FF5A52"); 1 -> Color.parseColor("#2AA8FF"); 3 -> ink(); 4 -> ink(); else -> ink(205) }
        p.shader = null; p.style = Paint.Style.FILL; p.color = fill; canvas.drawRoundRect(r, cr, cr, p)
        stroke(line, if (state == 0) 1f else 2f); canvas.drawRoundRect(r, cr, cr, p)
        val sz = (r.height() / d * 0.17f).coerceIn(8f, 13f)
        val gs = if (glyph == "recirc") 1.28f else if (glyph == "sync") 1.15f else 1f          // the Recirc car is drawn larger, so the arrows inside are larger
        when (btnMode) {
            1 -> { val bw = minOf(r.width() * 0.62f * gs, r.width() * 0.86f); val bh = r.height() * 0.58f
                val (fw, fh) = dfBox(glyph, bw, bh)
                mgDraw(glyph, r.centerX(), r.centerY(), fw, fh, fg, tint, layered); if (tag) maxTag(r, glyph, r.centerY(), fw, fh, fg, minOf(r.width() * 0.62f, bh)) }
            2 -> fitText(label, r.centerX(), r.centerY(), sz + 2f, fg, true, r.width() - dp(8f))
            else -> {
                // the names share one line (the lowest the largest icon needs); the icons are centred above it
                val ly = r.top + labelLine
                val labH = r.bottom - ly
                val iconBox = ly - r.top - dp(4f)
                val bw = minOf(r.width() * 0.56f * gs, r.width() * 0.84f); val cyI = r.top + dp(4f) + iconBox / 2f
                val (fw, fh) = dfBox(glyph, bw, iconBox * 0.9f)
                mgDraw(glyph, r.centerX(), cyI, fw, fh, fg, tint, layered); if (tag) maxTag(r, glyph, cyI, fw, fh, fg, minOf(r.width() * 0.56f, iconBox * 0.9f))
                fitText(label, r.centerX(), ly + labH * 0.45f, sz, fg, true, r.width() - dp(6f))
            }
        }
    }

    private fun fanTint(u: Float, adv: Int): Int = when (adv) {
        3 -> Color.rgb(255, (200 + (70 - 200) * u).toInt(), (140 + (60 - 140) * u).toInt())
        2 -> Color.rgb((170 + (30 - 170) * u).toInt(), (232 + (150 - 232) * u).toInt(), 255)
        else -> ink()
    }

    /** The seats window is solid: nothing of the screen shows through it. */
    private fun seatSolidBg() = if (dayBg) Color.rgb(228, 232, 238) else Color.rgb(12, 15, 22)
    private fun seatSolidPanel() = if (dayBg) Color.rgb(246, 248, 251) else Color.rgb(30, 36, 48)
    private var seatPanelTouch = 0L
    private val seatPanel = RectF()
    private val seatClose = RectF()

    /** The Minimal seats window: the cabin from above (as on the big screen); tap a seat or the wheel. It closes by itself 4 seconds after the last touch. */
    private fun drawSeatPopup(w: Float, h: Float, s: CanSnapshot) {
        // opened from Layout 5's Seats key (seatOnly): a smaller panel in the middle of the screen (about 30% of it) over a dimmed dashboard; otherwise it fills the screen as before
        p.shader = null; p.style = Paint.Style.FILL; p.color = if (seatOnly) Color.argb(150, 0, 0, 0) else seatSolidBg(); canvas.drawRect(0f, 0f, w, h, p)
        val m = dp(8f); val ph = if (seatOnly) minOf(h * 0.44f, h - 2 * m) else h - 2 * m; val pw = minOf(ph * 0.86f, w - 2 * m)
        val top0 = if (seatOnly) (h - ph) / 2f else m
        val pr = RectF(w / 2f - pw / 2f, top0, w / 2f + pw / 2f, top0 + ph)
        seatPanel.set(pr)
        p.color = seatSolidPanel(); canvas.drawRoundRect(pr, dp(16f), dp(16f), p)
        drawLiquidGlass(canvas, p, pr, dp(16f), dp(1f), null, glassBase)
        val foot = 0f; val ins = dp(6f)
        val carH = pr.height() - 2 * ins - foot
        val ya = 148f      // starts below the steering wheel (it ends at about 142), so only the seats show
        val cu = if (use3d) CloseUp(minOf(carH / (CU_YB - ya), (pr.width() - 2 * ins) / 300f).coerceAtLeast(0.05f), pr.top + ins, pr.top + ins + carH, false, ya) else null
        seatRects.clear(); seatWho.clear()
        cu12Off = true
        overheadCar(pr.centerX(), pr.top + ins, pr.width() - 2 * ins, carH, s, false, s.climDrvMode, cu)
        cu12Off = false
        val left = (4000L - (System.currentTimeMillis() - seatPanelTouch)).coerceIn(0L, 4000L)
        // the close X: top left on LHD, top right on RHD
        val cs = dp(38f); val cm = dp(8f)
        val cx0 = if (rhdSide) pr.right - cm - cs else pr.left + cm
        seatClose.set(cx0, pr.top + cm, cx0 + cs, pr.top + cm + cs)
        p.shader = null; p.style = Paint.Style.FILL; p.color = if (dayBg) Color.argb(235, 226, 231, 238) else Color.argb(235, 27, 33, 43)
        canvas.drawCircle(seatClose.centerX(), seatClose.centerY(), cs / 2f, p)
        stroke(ink(70), 1f); canvas.drawCircle(seatClose.centerX(), seatClose.centerY(), cs / 2f, p)
        stroke(ink(), 2.4f); val xl = cs * 0.19f
        line(seatClose.centerX() - xl, seatClose.centerY() - xl, seatClose.centerX() + xl, seatClose.centerY() + xl)
        line(seatClose.centerX() - xl, seatClose.centerY() + xl, seatClose.centerX() + xl, seatClose.centerY() - xl)
        p.strokeCap = Paint.Cap.BUTT
        if (left <= 0L) { seatPanelOpen = false; carZones.clear() } else postInvalidateDelayed(50)
    }

    private fun drawMinimal(w: Float, h: Float, s: CanSnapshot) {
        closeRect.set(-1e4f, -1e4f, -1e4f + 1f, -1e4f + 1f); closeRect2.set(1e4f, 1e4f, 1e4f + 1f, 1e4f + 1f); closeSmall.setEmpty(); closeSmall2.setEmpty(); maxRect.setEmpty(); restRect.setEmpty()
        powerRect.setEmpty(); fanRect.setEmpty(); fanMinus.setEmpty(); fanPlus.setEmpty(); carRect.setEmpty(); wheelRect.setEmpty(); btnRects.clear(); carZones.clear()
        tempBtns.clear(); tempBtnInfo.clear(); modeRects.clear(); seatRects.clear(); seatWho.clear(); seatBtn.setEmpty(); rearRect.setEmpty()
        val m = dp(10f); val gap = dp(7f); val pad = dp(7f)
        val hasHeader = !inlinePanel || h / baseD >= 205f
        val hdrH = if (hasHeader) (h * 0.105f).coerceIn(dp(26f), dp(40f)) else 0f
        val hg = if (hasHeader) gap else 0f
        if (hasHeader) drawSmallHeader(w, pad, hdrH, m, s)
        if (sheet) { p.shader = null; p.style = Paint.Style.FILL; p.color = ink(110); canvas.drawRoundRect(RectF(w / 2f - dp(22f), dp(2f), w / 2f + dp(22f), dp(5f)), dp(2f), dp(2f), p) }      // the grab bar: swipe down from the top centre to put it away
        val avail = (h - 2 * pad - hdrH - hg - 2 * gap).coerceAtLeast(dp(80f))
        val topH = minOf(maxOf(avail * 0.30f, dp(36f)), dp(150f))
        val rowH = ((avail - topH) / 2f).coerceAtLeast(dp(30f))
        val top0 = pad + hdrH + hg
        val midTop = top0 + topH + gap; val botTop = midTop + rowH + gap
        // the names sit on one line per row: below the largest icon's box
        val labelLine = rowH - (rowH * 0.24f).coerceIn(dp(12f), dp(20f))
        val drvRight = rhdSide
        val tw = w - 2 * m
        val bw = (tw - 2 * gap) / 3.2f
        val fw = tw - 2 * gap - 2 * bw
        val bd = minOf(topH * 0.64f, dp(56f), bw * 0.25f)
        val cy = top0 + topH / 2f
        val pale = if (dayBg) Color.argb(22, 0, 0, 0) else Color.argb(30, 255, 255, 255)
        fun round(c: RectF, sym: Int) {
            p.shader = null; p.style = Paint.Style.FILL; p.color = pale; canvas.drawCircle(c.centerX(), c.centerY(), c.width() / 2f, p)
            stroke(ink(70), 1f); canvas.drawCircle(c.centerX(), c.centerY(), c.width() / 2f, p)
            val l = c.width() * 0.26f
            stroke(ink(), 3.4f); p.strokeCap = Paint.Cap.ROUND
            line(c.centerX() - l, c.centerY(), c.centerX() + l, c.centerY())
            if (sym == 1) line(c.centerX(), c.centerY() - l, c.centerX(), c.centerY() + l)
            p.strokeCap = Paint.Cap.BUTT
        }
        fun frame(r: RectF) {
            p.shader = null; p.style = Paint.Style.FILL; p.color = pale; canvas.drawRoundRect(r, minOf(topH * 0.28f, dp(22f)), minOf(topH * 0.28f, dp(22f)), p)
            stroke(ink(55), 1f); canvas.drawRoundRect(r, minOf(topH * 0.28f, dp(22f)), minOf(topH * 0.28f, dp(22f)), p)
        }
        fun tempBlock(x0: Float, name: String, t: Double?, driver: Boolean) {
            val r = RectF(x0, top0, x0 + bw, top0 + topH); frame(r)
            val ip = minOf((topH - bd) / 2f, bw * 0.05f)
            val minus = RectF(r.left + ip, cy - bd / 2f, r.left + ip + bd, cy + bd / 2f)
            val plus = RectF(r.right - ip - bd, cy - bd / 2f, r.right - ip, cy + bd / 2f)
            round(minus, 0); round(plus, 1)
            tempBtns.add(minus); tempBtns.add(plus); tempBtnInfo.add(Pair(driver, -1)); tempBtnInfo.add(Pair(driver, 1))
            val mw = plus.left - minus.right - dp(4f); val mx = (minus.right + plus.left) / 2f
            val lab = (topH / d * 0.17f).coerceIn(9f, 15f)
            fitText(name, mx, top0 + topH * 0.20f, lab, ink(if (dayBg) 235 else 215), true, mw)
            fitText(temp(t).removeSuffix("\u00B0"), mx, cy, (topH / d * 0.40f).coerceIn(14f, 40f), if (t == null) off else ink(), true, mw)
        }
        tempBlock(m, if (drvRight) "Passenger" else "Driver", if (drvRight) s.climPassT else s.climDrvT, !drvRight)
        // the fan block (neutral white; a gradient toward red or blue when the car asks for hot or cold air)
        val advHC = if (s.climSeen && s.climFan > 0) s.climAdvice else 0
        run {
            val x0 = m + bw + gap
            val r = RectF(x0, top0, x0 + fw, top0 + topH); frame(r)
            val ip = minOf((topH - bd) / 2f, bw * 0.05f)
            val minus = RectF(r.left + ip, cy - bd / 2f, r.left + ip + bd, cy + bd / 2f)
            val plus = RectF(r.right - ip - bd, cy - bd / 2f, r.right - ip, cy + bd / 2f)
            round(minus, 0); round(plus, 1)
            fanMinus.set(minus); fanPlus.set(plus)
            val lv = if (s.climFan == 0) "Fan off" else "Fan ${s.climFan}"
            val mw = plus.left - minus.right - dp(4f)
            val fcx = (minus.right + plus.left) / 2f
            if (btnMode == 1) {
                // icons only: the word is a fan icon, bold and spinning when the fan is on, thin and still when it is off
                val fz = minOf(topH * 0.26f, dp(26f)); val fy = top0 + topH * 0.20f
                if (s.climFan > 0) {
                    mgGlyph("fan_fill", fcx, fy, fz, fz, ink(), ((System.currentTimeMillis() % 1100L) / 1100f) * 360f)
                    postInvalidateOnAnimation()
                } else mgGlyph("fan_line", fcx, fy, fz, fz, ink(150))
            } else fitText(lv, fcx, top0 + topH * 0.20f, (topH / d * 0.17f).coerceIn(9f, 15f), if (s.climFan == 0) ink(150) else ink(), true, mw)
            val bars = 7; val bg = dp(3f); val barW = ((mw - bg * (bars - 1)) / bars).coerceAtMost(dp(12f)).coerceAtLeast(dp(2f))
            val bt = barW * bars + bg * (bars - 1); val bh = topH * 0.26f; val bx = (minus.right + plus.left) / 2f - bt / 2f; val by = cy - bh / 2f
            for (i in 0 until bars) {
                p.shader = null; p.style = Paint.Style.FILL
                p.color = if (i < s.climFan) fanTint(i / 6f, advHC) else ink(if (dayBg) 40 else 55)
                canvas.drawRoundRect(RectF(bx + i * (barW + bg), by, bx + i * (barW + bg) + barW, by + bh), dp(2f), dp(2f), p)
            }
        }
        tempBlock(m + bw + gap + fw + gap, if (drvRight) "Driver" else "Passenger", if (drvRight) s.climDrvT else s.climPassT, drvRight)
        // the top button row: heated wheel, then the five air directions
        val narrow = w < dp(560f)
        val mg = gap; val cw7 = (tw - 6 * mg) / 7f; val cw6 = cw7          // the heated wheel button is as wide as the heated seats button
        val cwM = (tw - 2 * cw7 - 5 * mg) / 4f        // the four middle air directions; the Screen button at the end is as wide as Auto below it
        val seatLvl = maxOf(maxOf(seatLevel(0, s), seatLevel(1, s)), maxOf(seatLevel(2, s), seatLevel(3, s)))
        // the car's request for hot or cold air colours the arrows / screen of the selected air direction (and the A/C icon while A/C is on)
        val advTint = if (s.climSeen && s.climFan > 0) when (s.climAdvice) { 2 -> Color.parseColor("#2AA8FF"); 3 -> Color.parseColor("#FF5A52"); else -> 0 } else 0
        run {
            val r = RectF(m, midTop, m + cw6, midTop + rowH)
            mgCell(r, "wheel", if (narrow) "Wheel" else "Heated wheel", if (s.climWheelOn()) 2 else 0, labelLine)
            if (fanControl) wheelRect.set(r)
        }
        val modeG = arrayOf("face", "facefeet", "feet", "feetscreen", "defrost")
        val modeN = if (narrow) arrayOf("Face", "Face+Feet", "Feet", "Feet+Screen", "Screen") else arrayOf("Face", "Face + Feet", "Feet", "Feet + Screen", "Screen")
        for (i in 0 until 5) {
            val x = if (i == 4) m + tw - cw7 else m + cw7 + mg + i * (cwM + mg)
            val r = RectF(x, midTop, x + (if (i == 4) cw7 else cwM), midTop + rowH)
            val md = mgModes[i]
            val sel = s.climSeen && s.climDrvMode == md
            mgCell(r, modeG[i], modeN[i], if (sel) 4 else 0, labelLine, if (sel) advTint else 0, md != 5, false)
            modeRects.add(r)
        }
        // the bottom row: heated seats, A/C, defrost, rear defrost, recirc, sync, auto
        val defs = listOf(
            Triple("seats", "Seats", if (seatLvl > 0) 2 else 0),
            Triple("ac", "A/C", if (s.climAc) 1 else 0),
            Triple("defrost", "Defrost", if (s.climMaxDefrost) 2 else 0),
            Triple("rear", if (narrow) "Rear" else "Rear Defrost", if (s.rearDefrost == true) 2 else 0),
            Triple("recirc", "Recirc", if (s.climSeen && !s.climOuterAir) 3 else 0),
            Triple("sync", "Sync", if (s.climSync) 3 else 0),
            Triple("auto", "Auto", if (s.climAuto) 3 else 0))
        for (i in 0 until 7) {
            val x = m + i * (cw7 + mg)
            val r = RectF(x, botTop, x + cw7, botTop + rowH)
            mgCell(r, defs[i].first, defs[i].second, defs[i].third, labelLine, if (i == 1 && s.climAc) advTint else 0)
            if (i == 0) seatBtn.set(r)
            else if (i == 3) rearRect.set(r)
            else if (fanControl) btnRects.add(r)
        }
        drawNotice(w / 2, botTop - dp(2f), w - 2 * m)
        if (seatPanelOpen && !seatBtn.isEmpty) drawSeatPopup(w, h, s)
    }

    /**
     * The smaller Climate screen, drawn from the size it gets: a header (when there is room), a row with - temp + for each side and,
     * between them, the four seat buttons over the fan - / level / + row (the short version: one seat button that opens the seats, and the fan row),
     * a row of air direction buttons and a row of function tiles. Everything is sized from the height, so it grows and shrinks with the window.
     */
    private fun drawSmall(w: Float, h: Float, s: CanSnapshot) {
        closeRect.set(-1e4f, -1e4f, -1e4f + 1f, -1e4f + 1f); closeRect2.set(1e4f, 1e4f, 1e4f + 1f, 1e4f + 1f); closeSmall.setEmpty(); closeSmall2.setEmpty(); maxRect.setEmpty(); restRect.setEmpty()
        powerRect.setEmpty(); fanRect.setEmpty(); fanMinus.setEmpty(); fanPlus.setEmpty(); carRect.setEmpty(); wheelRect.setEmpty(); btnRects.clear(); carZones.clear()
        tempBtns.clear(); tempBtnInfo.clear(); modeRects.clear(); seatRects.clear(); seatWho.clear(); seatBtn.setEmpty()
        val m = dp(10f); val gap = dp(6f); val pad = dp(6f)
        val hasHeader = stage == 1 && (!inlinePanel || h / baseD >= 205f)
        val hdrH = if (hasHeader) (h * 0.11f).coerceIn(dp(24f), dp(38f)) else 0f
        val hg = if (hasHeader) gap else 0f
        val xs = minOf(dp(34f), maxOf(h * 0.12f, dp(26f)))
        val botExtra = 0f
        val avail = (h - 2 * pad - hdrH - hg - 2 * gap - botExtra).coerceAtLeast(dp(60f))
        // with room, the four seats get a row of their own between the temperatures and the air direction row
        val seatsRow = stage == 1 && !hideSeatIcons && avail >= dp(140f)
        val topH = avail * (if (seatsRow) 0.31f else 0.46f); val seatH = if (seatsRow) avail * 0.25f else 0f
        val chipH = avail * (if (seatsRow) 0.22f else 0.27f); val tileH = chipH
        val top0 = pad + hdrH + hg
        val seatTop = top0 + topH + gap
        val chipTop = top0 + topH + gap + (if (seatsRow) seatH + gap else 0f); val tilesTop = chipTop + chipH + gap
        val drvRight = rhdSide
        if (hasHeader) drawSmallHeader(w, pad, hdrH, m, s)
        // ---- temperatures: - temp + on each side, as large as the row allows
        val blockW = (w - 2 * m) * 0.31f
        val bs = minOf(topH, blockW * 0.30f, dp(84f))
        val cy = top0 + topH / 2f
        val withLabel = topH >= dp(50f)
        fun block(x0: Float, name: String, t: Double?, driver: Boolean) {
            val minus = RectF(x0, cy - bs / 2f, x0 + bs, cy + bs / 2f)
            val plus = RectF(x0 + blockW - bs, cy - bs / 2f, x0 + blockW, cy + bs / 2f)
            glassBtn(minus, 0); glassBtn(plus, 1)
            tempBtns.add(minus); tempBtns.add(plus)
            tempBtnInfo.add(Pair(driver, -1)); tempBtnInfo.add(Pair(driver, 1))
            val mx = x0 + blockW / 2f
            if (withLabel) text(name, mx, top0 + topH * 0.10f, (topH / d * 0.13f).coerceIn(8f, 11f), ink(if (dayBg) 230 else 190), true)
            fitText(temp(t), mx, cy + (if (withLabel) topH * 0.07f else 0f), (topH / d * 0.46f).coerceIn(14f, 46f), if (t == null) off else ink(), true, blockW - 2 * bs - dp(6f))
        }
        block(m, if (drvRight) "PASSENGER" else "DRIVER", if (drvRight) s.climPassT else s.climDrvT, !drvRight)
        block(w - m - blockW, if (drvRight) "DRIVER" else "PASSENGER", if (drvRight) s.climDrvT else s.climPassT, drvRight)
        // ---- the middle: the fan - / level / + row, with the same size buttons as the temperatures (the + is under the left temperature's +)
        val midL = m + blockW + gap; val midR = w - m - blockW - gap; val midW = midR - midL
        val cxm = (midL + midR) / 2f
        val txtW = dp(64f)
        val withSeatBtn = !seatsRow && !hideSeatIcons && midW > 3 * bs + 2 * gap + dp(40f)      // too little height for the seat row: one seat button beside the fan buttons
        val rowW = 2 * bs + txtW + (if (withSeatBtn) bs + gap else 0f)
        val x0 = cxm - minOf(rowW, midW) / 2f
        var xx = x0
        if (withSeatBtn) {
            seatBtn.set(xx, cy - bs / 2f, xx + bs, cy + bs / 2f)
            drawSeatIcon(seatBtn, maxOf(maxOf(seatLevel(0, s), seatLevel(1, s)), maxOf(seatLevel(2, s), seatLevel(3, s))))
            xx += bs + gap
        }
        val rp = RectF(xx, cy - bs / 2f, xx + bs, cy + bs / 2f)                      // + on the left
        val rm = RectF(x0 + minOf(rowW, midW) - bs, cy - bs / 2f, x0 + minOf(rowW, midW), cy + bs / 2f)      // - on the right
        glassBtn(rp, 1); glassBtn(rm, 0)
        fanPlus.set(rp); fanMinus.set(rm)
        run {
            val lv = if (s.climFan == 0) "Fan off" else "Fan ${s.climFan}"
            if (newIcons) {
                // the word is the fan icon: bold and spinning when the fan is on, thin and still when it is off
                val avail = rm.left - rp.right
                val fz = minOf(topH * 0.46f, avail * 0.30f, dp(44f))
                // the fan turns beside seven segments in the temperature colours (fan on the left, or on the right in right-hand drive)
                val sgp = dp(3f); val pad = dp(8f)
                val segArea = avail - fz - 3 * pad
                val barW = ((segArea - 6 * sgp) / 7f).coerceAtMost(dp(12f))
                val showSeg = barW >= dp(2.5f)
                val totW = if (showSeg) fz + pad + 7 * barW + 6 * sgp else fz
                val sx0 = (rp.right + rm.left) / 2f - totW / 2f
                val fx = if (!showSeg) (rp.right + rm.left) / 2f else if (rhd) sx0 + totW - fz / 2f else sx0 + fz / 2f
                if (showSeg) {
                    val adv = if (s.climSeen && s.climFan > 0) s.climAdvice else 0
                    val bx0 = if (rhd) sx0 else sx0 + fz + pad
                    val bh = minOf(topH * 0.34f, dp(30f))
                    for (i in 0 until 7) {
                        p.shader = null; p.style = Paint.Style.FILL
                        p.color = if (i < s.climFan) fanTint(i / 6f, adv) else ink(if (dayBg) 40 else 55)
                        canvas.drawRoundRect(RectF(bx0 + i * (barW + sgp), cy - bh / 2f, bx0 + i * (barW + sgp) + barW, cy + bh / 2f), dp(2f), dp(2f), p)
                    }
                }
                if (s.climFan > 0) { mgGlyph("fan_fill", fx, cy, fz, fz, ink(), ((System.currentTimeMillis() % 1100L) / 1100f) * 360f); postInvalidateOnAnimation() }
                else mgGlyph("fan_line", fx, cy, fz, fz, ink(150))
            } else
            fitText(lv, (rp.right + rm.left) / 2f, cy, (topH / d * 0.40f).coerceIn(11f, 24f), if (s.climFan == 0) ink(150) else ink(), true, rm.left - rp.right - dp(4f))
        }
        if (seatsRow) {
            val isz = minOf(seatH, (w - 2 * m - 3 * dp(8f)) / 4f)
            val sg = dp(8f); val tot = 4 * isz + 3 * sg
            val ordL = if (drvRight) 1 else 0; val ordR = if (drvRight) 0 else 1
            val order = intArrayOf(ordL, ordR, 2, 3)
            for (i in 0 until 4) { val x = w / 2f - tot / 2f + i * (isz + sg); drawSeat(RectF(x, seatTop + (seatH - isz) / 2f, x + isz, seatTop + (seatH + isz) / 2f), order[i], s) }
        }
        // ---- air direction
        run {
            val names = listOf("Face", "Face + Feet", "Feet", "Feet + Screen", "Screen")
            val cg = dp(6f); val cw = (w - 2 * m - 4 * cg) / 5f
            for (i in 0 until 5) {
                val rr = RectF(m + i * (cw + cg), chipTop, m + i * (cw + cg) + cw, chipTop + chipH)
                val md = modeOrder[i]; val lit = s.climSeen && s.climDrvMode == md
                drawLiquidGlass(canvas, p, rr, chipH * 0.32f, dp(1f), if (lit && !newIcons) on else null, glassBase)
                if (lit && newIcons) litOutline(rr, chipH * 0.32f)
                chipContent(rr, md, lit, chipH, names[md - 1], (chipH / d * 0.36f).coerceIn(8f, 12f))
                modeRects.add(rr)
            }
        }
        // ---- function tiles
        val cols = 7
        val tm = m + dp(6f); val tws = w - 2 * tm
        tile(0, cols, tm, tilesTop, tws, tileH, "A/C", s.climAc, on, true) { x, yy, r, col -> snowflake(x, yy, r, col) }
        tile(1, cols, tm, tilesTop, tws, tileH, "Heated wheel", s.climWheelOn(), Color.parseColor("#F23A32"), true) { x, yy, r, col -> wheel(x, yy, r, col) }
        tile(2, cols, tm, tilesTop, tws, tileH, "Defrost", s.climMaxDefrost, Color.parseColor("#F23A32"), true) { x, yy, r, col -> defrost(x, yy, r, col) }
        tile(3, cols, tm, tilesTop, tws, tileH, "Rear Defrost", s.rearDefrost == true, Color.parseColor("#F23A32"), true) { x, yy, r, col -> rearDefrost(x, yy, r, col) }
        tile(4, cols, tm, tilesTop, tws, tileH, "Recirc", s.climSeen && !s.climOuterAir, if (newIcons && !minimal) on else cool, true) { x, yy, r, col -> recirc(x, yy, r, col, s.climOuterAir) }
        tile(5, cols, tm, tilesTop, tws, tileH, "Sync", s.climSync, on, true) { x, yy, r, col -> sync(x, yy, r, col) }
        tile(6, cols, tm, tilesTop, tws, tileH, "Auto", s.climAuto, on, true) { x, yy, r, col -> autoIcon(x, yy, r, col) }
        if (fanControl) {
            val gp = tileGap(true); val tw1 = (tws - gp * (cols - 1)) / cols
            val wx = tm + 1 * (tw1 + gp); wheelRect.set(wx, tilesTop, wx + tw1, tilesTop + tileH)
            for (ti in listOf(0, 2, 4, 5, 6)) { val xx = tm + ti * (tw1 + gp); btnRects.add(RectF(xx, tilesTop, xx + tw1, tilesTop + tileH)) }
        }
        drawNotice(w / 2, tilesTop - dp(2f), w - 2 * m)
        if (seatPanelOpen && !seatBtn.isEmpty) drawSeatWindow(w, h, s)
    }

    /** A tap on a seat heating button: the next level (off, low, medium, high). */
    private fun tapSeat(si: Int) = cycleSeat(seatWho[si])

    /** A tap on part of the car drawing. */
    private fun carZoneTap(id: Int) {
        when (id) {
            in 0..3 -> cycleSeat(id)
            10 -> {
                if (System.currentTimeMillis() - lastFanTap <= 600) return
                lastFanTap = System.currentTimeMillis()
                if (!fanControl) showNotice("Tick the climate control option in Settings to use the front defrost here, or use the button bar below the screen") else onButton?.invoke(1)
            }
            11 -> showNotice("Please use the button bar below the screen to adjust Rear Defrost")
            12 -> {
                if (System.currentTimeMillis() - lastFanTap <= 600) return
                lastFanTap = System.currentTimeMillis()
                if (!fanControl) showNotice("Tick the climate control option in Settings to use the heated steering wheel here") else onWheel?.invoke()
            }
        }
    }

    private fun cycleSeat(who: Int) {
        if (System.currentTimeMillis() - lastFanTap <= 350) return
        lastFanTap = System.currentTimeMillis()
        if (!fanControl) showNotice("Tick the climate control option in Settings to use the seat heating")
        else {
            val next = seatLevel(who, snap).let { if (it >= 3) 0 else it + 1 }     // first tap 1, then 2, 3, off
            seatOver[who] = next; seatOverAt[who] = System.currentTimeMillis(); postInvalidateDelayed(3600)
            onSeat?.invoke(who, next); invalidate()
        }
    }

    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        if (splitMin && !swipeClose && minimal) {
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { dragBase = translationY; dragY0 = e.rawY; dragX0 = e.rawX; dragOn = false; dragCand = e.y < dp(90f) && e.x > width * 0.2f && e.x < width * 0.8f }
                android.view.MotionEvent.ACTION_MOVE -> if (dragCand) {
                    val dy = e.rawY - dragY0
                    if (!dragOn && dy > dp(12f) && dy > Math.abs(e.rawX - dragX0)) dragOn = true
                    if (dragOn) { translationY = dragBase + maxOf(0f, dy); return true }
                }
                android.view.MotionEvent.ACTION_CANCEL, android.view.MotionEvent.ACTION_UP -> if (dragOn) {
                    dragOn = false; dragCand = false
                    if (translationY - dragBase > height * 0.22f) onSwipeDown?.invoke() else animate().translationY(dragBase).setDuration(180).start()
                    return true
                }
            }
        }
        if (e.action != android.view.MotionEvent.ACTION_UP) return true
        if (paintOpen) {
            val pi = paintRects.indexOfFirst { it.contains(e.x, e.y) }
            if (pi >= 0) { paintIdx = pi; onPaint?.invoke(pi); paintOpen = false }
            else if (!paintPanel.contains(e.x, e.y)) paintOpen = false
            invalidate(); return true
        }
        if (seatPanelOpen && (minimal || seatOnly)) {
            seatPanelTouch = System.currentTimeMillis()                      // every touch restarts the 4 second timer
            if (seatClose.contains(e.x, e.y)) { seatPanelOpen = false; carZones.clear(); if (seatOnly) closeSeatOnly(); invalidate(); return true }
            val cz = carZones.indexOfFirst { it.first.contains(e.x, e.y) }
            if (cz >= 0) { val id = carZones[cz].second; if (id in 0..3 || id == 12) carZoneTap(id) }
            else if (!seatPanel.contains(e.x, e.y)) { seatPanelOpen = false; if (seatOnly) closeSeatOnly() }
            invalidate(); return true
        }
        if (seatPanelOpen) {
            val pi = seatRects.indexOfFirst { it.contains(e.x, e.y) }
            if (pi >= 0) tapSeat(pi) else seatPanelOpen = false
            invalidate(); return true
        }
        if (!seatBtn.isEmpty && seatBtn.contains(e.x, e.y)) { seatPanelOpen = true; seatPanelTouch = System.currentTimeMillis(); invalidate(); return true }
        val slop = dp(10f)
        if (!maxRect.isEmpty && e.x > maxRect.left - slop / 2 && e.x < maxRect.right + slop / 2 && e.y > maxRect.top - slop && e.y < maxRect.bottom + slop) { onMax?.invoke(); return true }
        if (!restRect.isEmpty && e.x > restRect.left - slop / 2 && e.x < restRect.right + slop && e.y > restRect.top - slop && e.y < restRect.bottom + slop) { onRestore?.invoke(); return true }
        if (stage >= 1) {
            for (cr in listOf(closeSmall, closeSmall2)) if (!cr.isEmpty && e.x > cr.left - slop && e.x < cr.right + slop && e.y > cr.top - slop && e.y < cr.bottom + slop) { onClose?.invoke(); return true }
            if (!maxRect.isEmpty && e.x > maxRect.left - slop / 2 && e.x < maxRect.right + slop / 2 && e.y > maxRect.top - slop && e.y < maxRect.bottom + slop) { onMax?.invoke(); return true }
            if (!restRect.isEmpty && e.x > restRect.left - slop / 2 && e.x < restRect.right + slop && e.y > restRect.top - slop && e.y < restRect.bottom + slop) { onRestore?.invoke(); return true }
        } else if (l2) {
            if (e.y > closeRect.top - slop && e.x > closeRect.left - slop && e.x < closeRect.right + slop) { onClose?.invoke(); return true }
        } else if (e.y > closeRect.top - slop && (e.x < closeRect.right + slop || e.x > closeRect2.left - slop)) { onClose?.invoke(); return true }
        val si = seatRects.indexOfFirst { it.contains(e.x, e.y) }
        if (si >= 0) { tapSeat(si); return true }
        if (!powerRect.isEmpty() && powerRect.contains(e.x, e.y) && System.currentTimeMillis() - lastFanTap > 800) {
            lastFanTap = System.currentTimeMillis()
            if (fanControl) onPower?.invoke(snap.climSeen && snap.climFan == 0) else onTempTap?.invoke()
            return true
        }
        val ti = tempBtns.indexOfFirst { it.contains(e.x, e.y) }
        if (ti >= 0) {
            if (fanControl && ti < tempBtnInfo.size && System.currentTimeMillis() - lastFanTap > 250) {
                lastFanTap = System.currentTimeMillis(); onTemp?.invoke(tempBtnInfo[ti].first, tempBtnInfo[ti].second)
            } else if (!fanControl) onTempTap?.invoke()
            return true
        }
        if (fanControl && System.currentTimeMillis() - lastFanTap > 400) {
            val mi = modeRects.indexOfFirst { it.contains(e.x, e.y) }
            if (mi >= 0) { lastFanTap = System.currentTimeMillis(); onMode?.invoke(if (minimal) mgModes[mi] else modeOrder[mi]); return true }
        }
        if (fanControl && btnRects.size == 5 && System.currentTimeMillis() - lastFanTap > 600) {
            val bi = btnRects.indexOfFirst { it.contains(e.x, e.y) }
            if (bi >= 0) { lastFanTap = System.currentTimeMillis(); onButton?.invoke(bi); return true }
        }
        if (fanControl && !wheelRect.isEmpty() && wheelRect.contains(e.x, e.y) && System.currentTimeMillis() - lastFanTap > 600) { lastFanTap = System.currentTimeMillis(); onWheel?.invoke(); return true }
        for ((fr, dir) in listOf(fanMinus to -1, fanPlus to 1)) if (!fr.isEmpty && fr.contains(e.x, e.y)) {
            val now = System.currentTimeMillis()
            if (!fanControl) { showNotice("Tick the climate control option in Settings to change the fan speed here"); return true }
            if (now - lastFanTap < 250) return true
            lastFanTap = now
            val base = if (fanPend >= 0 && now - fanPendAt < 2500) fanPend else snap.climFan
            val t = (base + dir).coerceIn(1, 7)
            if (dir < 0 && base <= 1) return true       // below 1 is off: that is the power button
            fanPend = t; fanPendAt = now; onFan?.invoke(t)
            return true
        }
        if (!fanRect.isEmpty() && fanRect.contains(e.x, e.y)) { showNotice("Use the \u2212 and + buttons to change the fan speed"); return true }
        if (!rearRect.isEmpty() && rearRect.contains(e.x, e.y)) {
            if (!fanControl) { showNotice("Tick the climate control option in Settings to use rear defrost here"); return true }
            if (System.currentTimeMillis() - lastFanTap > 600) { lastFanTap = System.currentTimeMillis(); onRearDefrost?.invoke(snap.rearDefrost != true) }
            return true
        }
        val cz = carZones.indexOfFirst { it.first.contains(e.x, e.y) }
        if (cz >= 0) { carZoneTap(carZones[cz].second); invalidate(); return true }
        return true
    }
}
