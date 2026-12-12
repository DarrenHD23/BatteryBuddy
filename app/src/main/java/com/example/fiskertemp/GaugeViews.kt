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

/** Thin gradient bar showing the state of charge. */
class SocBarView(ctx: Context) : View(ctx) {
    private var pct = 0
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(50, 255, 255, 255) }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    fun setPercent(p: Int?) { val n = (p ?: 0).coerceIn(0, 100); if (n != pct) { pct = n; invalidate() } }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val r = h / 2
        rect.set(0f, 0f, w, h)
        c.drawRoundRect(rect, r, r, track)
        if (pct > 0) {
            fill.shader = LinearGradient(0f, 0f, w, 0f, Color.parseColor("#FF3B4E"), Color.parseColor("#2ECC71"), android.graphics.Shader.TileMode.CLAMP)
            rect.set(0f, 0f, w * pct / 100f, h)
            c.drawRoundRect(rect, r, r, fill)
        }
    }
}

/** Segmented arc gauge in the style of a modern instrument cluster: a "(" arc (or ")" when mirrored) with the
 *  readout in the middle. Fills from the zero position, so a regen value fills the other way. */
class ArcGaugeView(ctx: Context, var mirrored: Boolean, private val zeroFrac: Float, private val colorAt: (Float) -> Int) : View(ctx) {
    /** Layout 2: 1 = the battery-chart tile a little smaller and higher, 2 = higher still (50/50 window). */
    var iconLevel = 0
    var topLabel = ""; var topValue = ""
    var topSub = ""; var topSubColor = Color.WHITE          // under the Climate reading: what is heating (heat pump, PTC heater), empty when neither or unknown
    var title = ""; var valueText = "--"; var unit = ""
    /** 0..1: how far over the posted limit the speed is (the number turns red and glows). */
    var overT = 0f
    private fun overInk(base: Int): Int {
        val t = overT; if (t <= 0f) return base
        fun mix(x: Int, y: Int) = (x + (y - x) * t).toInt().coerceIn(0, 255)
        return Color.rgb(mix(Color.red(base), 255), mix(Color.green(base), 40), mix(Color.blue(base), 30))
    }
    var bottomLabel = ""; var bottomValue = ""; var bottomColor: Int? = null
    var day = false
    var hold = false
    /** True once the Hold symbol is its own movable object on the dashboard: the gauge then only tells where its own spot is (holdX, holdY, holdRho in this view's pixels). */
    var holdExternal = false
    var holdX = 0f; var holdY = 0f; var holdRho = 0f
    private val holdPts = FloatArray(2)
    var ready = false
    var barFrac: Float? = null
    private var shown = 0f
    private var target = 0f
    private var has = false
    private var anim: ValueAnimator? = null
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.BUTT }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val rect = RectF()
    private val light = Typeface.create("sans-serif-light", Typeface.NORMAL)
    private val lightItalic = Typeface.create("sans-serif-light", Typeface.ITALIC)
    private val medium = Typeface.create("sans-serif-medium", Typeface.ITALIC)

    fun refresh() = invalidate()

    /** Layout 3: one gauge. Speed in the middle, kW around the rim with a needle and a fading colour sweep behind it. */
    var combo = false
    var kwNow: Float? = null
    var kwText = "--"
    var climText = "--"
    var climSub = ""; var climSubColor = Color.WHITE
    /** Layout 3 option: speed on the ring, kW in the middle. */
    var swap = false
    /** Layout 3 gauge look: 0 flat, 1 raised metal bezel, 2 glass dome, 3 recessed dial with a raised centre, 4 floating layers. */
    var style3d = 0
    fun showKwStatic(v: Float) { kwShown = v; kwNumShown = v; kwLastMs = 0L }
    private fun shadowDisc(c: Canvas, cx: Float, cy: Float, r: Float, a: Int) {
        val pp = cp; pp.style = Paint.Style.FILL
        pp.shader = android.graphics.RadialGradient(cx, cy, r * 1.15f, intArrayOf(Color.argb(a, 0, 0, 0), Color.argb(a, 0, 0, 0), Color.argb(0, 0, 0, 0)), floatArrayOf(0f, 0.78f, 1f), android.graphics.Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, r * 1.15f, pp); pp.shader = null
    }
    var speedNow: Float? = null
    private var kwShown = 0f
    private var kwLastMs = 0L
    private var kwNumShown = 0f
    private val cp = Paint(Paint.ANTI_ALIAS_FLAG)
    private fun cMix(a: Int, b: Int, t: Float): Int =
        Color.rgb((Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(), (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(), (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt())
    private fun comboColor(k: Float): Int {
        if (k < 0f) return Color.rgb(46, 230, 107)
        val st = floatArrayOf(0f, 32f, 64f, 96f, 128f, 160f)
        val co = intArrayOf(Color.rgb(47, 107, 255), Color.rgb(38, 198, 218), Color.rgb(255, 214, 10), Color.rgb(255, 138, 31), Color.rgb(255, 59, 48), Color.rgb(255, 31, 75))
        for (i in 1 until st.size) if (k <= st[i]) return cMix(co[i - 1], co[i], (k - st[i - 1]) / (st[i] - st[i - 1]))
        return co[co.size - 1]
    }
    /** Layout 5: draw the dial a little smaller, up at the top, so the battery and the range have the bottom corners to themselves. */
    var fill = 1f
        set(v) { if (field != v) { field = v; invalidate() } }
    private fun drawCombo(c: Canvas, w: Float, h: Float) {
        val s = minOf(w, h) * fill
        c.save()
        c.translate((w - s) / 2f, if (fill < 1f) minOf(w, h) * 0.03f else (h - s) / 2f)
        c.scale(s / 640f, s / 640f)
        val mphU = unit.contains("mph", true)
        val kmin = if (swap) 0f else -60f; val kmax = if (swap) (if (mphU) 120f else 200f) else 160f; val a0 = -135f; val span = 270f      // zero is exactly horizontal (9 o'clock): 45 degrees of dial for the 60 kW of regen, 225 degrees for 0 to 160 kW
        fun col(k: Float): Int = if (swap) comboColor(k / kmax * 160f) else comboColor(if (k < 0f) -1f else k)
        fun ang(k: Float) = if (swap) a0 + k / kmax * span else if (k < 0f) -90f + k * (45f / 60f) else -90f + k * (225f / 160f)
        fun px(r: Float, d: Float) = 320f + r * Math.sin(Math.toRadians(d.toDouble())).toFloat()
        fun py(r: Float, d: Float) = 320f - r * Math.cos(Math.toRadians(d.toDouble())).toFloat()
        // the kW readings arrive in steps; the needle, sweep and number glide to each new reading instead of jumping
        val srcV = if (swap) speedNow else kwNow
        val tgt = (srcV ?: 0f).coerceIn(kmin, kmax)
        val nowMs = android.os.SystemClock.uptimeMillis()
        val dtS = if (kwLastMs == 0L) 0f else ((nowMs - kwLastMs) / 1000f).coerceIn(0f, 0.2f)
        kwLastMs = nowMs
        if (srcV == null || Math.abs(tgt - kwShown) > 120f) kwShown = tgt
        else kwShown += (tgt - kwShown) * (1f - Math.exp(-dtS / (if (swap) 0.30 else 0.80)).toFloat())      // the kW glides slower than a speed
        if (Math.abs(tgt - kwShown) > 0.15f) postInvalidateOnAnimation() else kwShown = tgt
        // the kW number in the middle (speed outside) glides the same way
        val kwN = kwNow
        if (kwN == null || Math.abs(kwN - kwNumShown) > 120f) kwNumShown = kwN ?: 0f
        else kwNumShown += (kwN - kwNumShown) * (1f - Math.exp(-dtS / 0.80).toFloat())
        if (swap && kwN != null && Math.abs(kwN - kwNumShown) > 0.05f) postInvalidateOnAnimation() else if (kwN != null) kwNumShown = kwN
        val kw = kwShown
        val have = srcV != null
        val glow = col(kw)
        val ink = if (day) Color.parseColor("#14202E") else Color.parseColor("#F2F6FB")
        val p = cp
        p.shader = null; p.style = Paint.Style.FILL; p.strokeCap = Paint.Cap.BUTT; p.pathEffect = null
        val sty = style3d
        if (sty == 1) {
            // raised metal bezel round a sunken dial
            shadowDisc(c, 320f, 324f, 300f, 140)
            p.style = Paint.Style.FILL
            p.shader = android.graphics.LinearGradient(80f, 20f, 560f, 620f, intArrayOf(Color.rgb(241, 245, 250), Color.rgb(141, 154, 170), Color.rgb(47, 58, 71), Color.rgb(158, 171, 185), Color.rgb(223, 230, 238)), floatArrayOf(0f, 0.28f, 0.52f, 0.78f, 1f), android.graphics.Shader.TileMode.CLAMP)
            c.drawCircle(320f, 320f, 316f, p)
            p.shader = android.graphics.LinearGradient(560f, 620f, 80f, 20f, intArrayOf(Color.rgb(207, 216, 226), Color.rgb(38, 50, 63), Color.rgb(135, 148, 163)), floatArrayOf(0f, 0.5f, 1f), android.graphics.Shader.TileMode.CLAMP)
            c.drawCircle(320f, 320f, 296f, p)
            p.shader = android.graphics.RadialGradient(320f, 320f, 288f, intArrayOf(Color.rgb(10, 28, 48), Color.rgb(10, 28, 48), Color.rgb(2, 6, 12)), floatArrayOf(0f, 0.8f, 1f), android.graphics.Shader.TileMode.CLAMP)
            c.drawCircle(320f, 320f, 288f, p); p.shader = null
            p.style = Paint.Style.STROKE; p.strokeWidth = 6f; p.color = Color.argb(178, 0, 0, 0); c.drawCircle(320f, 320f, 288f, p)
            p.strokeWidth = 1.5f; p.color = Color.argb(153, 255, 255, 255); c.drawCircle(320f, 320f, 316f, p)
            p.style = Paint.Style.FILL
        } else if (sty == 3) {
            // a deep well with a raised centre
            p.style = Paint.Style.FILL
            p.shader = android.graphics.LinearGradient(80f, 20f, 560f, 620f, intArrayOf(Color.rgb(1, 4, 9), Color.rgb(11, 22, 38), Color.rgb(58, 80, 104)), floatArrayOf(0f, 0.5f, 1f), android.graphics.Shader.TileMode.CLAMP)
            c.drawCircle(320f, 320f, 316f, p); p.shader = null
            p.color = Color.rgb(7, 18, 31); c.drawCircle(320f, 320f, 304f, p)
            p.style = Paint.Style.STROKE; p.color = Color.argb(110, 0, 0, 0)
            p.strokeWidth = 22f; c.drawCircle(320f, 320f, 298f, p)
            p.strokeWidth = 12f; p.color = Color.argb(150, 0, 0, 0); c.drawCircle(320f, 320f, 301f, p)
            p.style = Paint.Style.FILL
        }
        val dialS = if (sty == 1) 0.9f else if (sty == 3) 0.97f else 1f
        c.save(); c.translate(320f, 320f); c.scale(dialS, dialS); c.translate(-320f, -320f)
        // soft glow behind the dial
        p.shader = android.graphics.RadialGradient(320f, 320f, 300f, intArrayOf(Color.argb(if (have) 56 else 0, Color.red(glow), Color.green(glow), Color.blue(glow)), Color.argb(if (have) 56 else 0, Color.red(glow), Color.green(glow), Color.blue(glow)), Color.argb(0, Color.red(glow), Color.green(glow), Color.blue(glow))), floatArrayOf(0f, 0.45f, 1f), android.graphics.Shader.TileMode.CLAMP)
        c.drawCircle(320f, 320f, 300f, p)
        p.shader = null
        // the track
        p.style = Paint.Style.STROKE; p.strokeWidth = 12f; p.color = if (day) Color.argb(40, 20, 32, 46) else Color.argb(26, 255, 255, 255)
        rect.set(320f - 244f, 320f - 244f, 320f + 244f, 320f + 244f)
        c.drawArc(rect, a0 - 90f, span, false, p)
        // the sweep: one smooth colour wedge from zero to the needle, fading toward the middle (drawn solid, then faded as a whole, so there are no seams)
        if (have) {
            val lo = if (kw >= 0f) 0f else kw
            val hi = if (kw >= 0f) kw else 0f
            rect.set(320f - 250f, 320f - 250f, 320f + 250f, 320f + 250f)
            val rim = RectF(320f - 244f, 320f - 244f, 320f + 244f, 320f + 244f)
            val lay = c.saveLayer(0f, 0f, 640f, 640f, null)
            var k = lo
            p.style = Paint.Style.FILL; p.shader = null
            while (k < hi - 0.01f) {
                val k2 = minOf(hi, k + 2f)
                p.color = col((k + k2) / 2f)
                val d1 = ang(k); val d2 = ang(k2) + (if (k2 < hi) 0.5f else 0f)
                c.drawArc(rect, d1 - 90f, d2 - d1, true, p)
                k = k2
            }
            p.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN)
            p.shader = android.graphics.RadialGradient(320f, 320f, 250f, intArrayOf(Color.argb(0, 0, 0, 0), Color.argb(82, 0, 0, 0), Color.argb(242, 0, 0, 0)), floatArrayOf(0.46f, 0.62f, 0.99f), android.graphics.Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, 640f, 640f, p)
            p.shader = null; p.xfermode = null
            c.restoreToCount(lay)
            // the solid rim
            p.style = Paint.Style.STROKE; p.strokeWidth = 12f
            k = lo
            while (k < hi - 0.01f) {
                val k2 = minOf(hi, k + 2f)
                p.color = col((k + k2) / 2f)
                val d1 = ang(k); val d2 = ang(k2) + (if (k2 < hi) 0.5f else 0f)
                c.drawArc(rim, d1 - 90f, d2 - d1, false, p)
                k = k2
            }
        }
        if (sty == 4 && have) {
            // the sweep glows like a lit tube
            val lo = if (kw >= 0f) 0f else kw; val hi = if (kw >= 0f) kw else 0f
            val rimG = RectF(320f - 244f, 320f - 244f, 320f + 244f, 320f + 244f)
            p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.BUTT
            for ((w, a) in listOf(38f to 22, 28f to 40, 20f to 62)) {
                p.strokeWidth = w; p.color = Color.argb(a, Color.red(glow), Color.green(glow), Color.blue(glow))
                c.drawArc(rimG, ang(lo) - 90f, ang(hi) - ang(lo), false, p)
            }
            p.style = Paint.Style.FILL
        }
        // ticks and numbers
        p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND
        var kt = kmin
        while (kt <= kmax + 0.1f) {
            val lblStep = if (mphU) 20 else 40
            val major = if (swap) Math.round(kt) % lblStep == 0 else (Math.round(kt) % 40 == 0 || Math.round(kt) == -60 || Math.round(kt) == -30)
            val lit = have && (if (kw >= 0f) (kt >= 0f && kt <= kw) else (kt <= 0f && kt >= kw))
            val d = ang(kt)
            p.strokeWidth = if (major) 3f else 1.6f
            p.color = if (lit) col(kt) else if (day) Color.argb(100, 20, 32, 46) else Color.argb(97, 255, 255, 255)
            c.drawLine(px(258f, d), py(258f, d), px(if (major) 276f else 267f, d), py(if (major) 276f else 267f, d), p)
            kt += if (swap && mphU) 5f else 10f
        }
        p.style = Paint.Style.FILL; p.textAlign = Paint.Align.CENTER; p.typeface = uprightMed; p.textSize = 25f; p.letterSpacing = 0f
        val lbls = if (swap) { val st = if (mphU) 20 else 40; FloatArray((kmax / st).toInt() + 1) { it * st.toFloat() } } else floatArrayOf(-60f, -30f, 0f, 40f, 80f, 120f, 160f)
        // the smaller numbers between them (every 10)
        p.textSize = 17f
        var ks = if (swap) 10f else 10f
        while (ks <= kmax - 5f) {
            val big = if (swap) Math.round(ks) % (if (mphU) 20 else 40) == 0 else Math.round(ks) % 40 == 0
            if (!big) {
                val d = ang(ks)
                p.color = if (day) Color.argb(150, 20, 32, 46) else Color.argb(150, 255, 255, 255)
                c.drawText(Math.round(ks).toString(), px(297f, d), py(297f, d) + 6f, p)
            }
            ks += 10f
        }
        p.textSize = 25f
        for (kl in lbls) {
            val d = ang(kl)
            p.color = if (kl < 0f) Color.parseColor("#7EF0A4") else if (day) Color.argb(200, 20, 32, 46) else Color.argb(200, 255, 255, 255)
            c.drawText(Math.round(kl).toString(), px(297f, d), py(297f, d) + 9f, p)
        }
        // the needle: a polished rod, shaded across its width, with a highlight stripe and a shadow (outside the inner circle)
        if (have) {
            c.save()
            c.rotate(ang(kw), 320f, 320f)
            p.style = Paint.Style.FILL; p.shader = null
            p.color = Color.argb(46, 0, 0, 0); c.drawRoundRect(RectF(312f, 66f, 330f, 206f), 9f, 9f, p)
            p.color = Color.argb(96, 0, 0, 0); c.drawRoundRect(RectF(317f, 69f, 328f, 204f), 5.5f, 5.5f, p)
            p.shader = android.graphics.LinearGradient(315.5f, 0f, 324.5f, 0f, intArrayOf(Color.rgb(75, 88, 102), Color.rgb(233, 239, 246), Color.WHITE, Color.rgb(154, 167, 182), Color.rgb(63, 75, 88)), floatArrayOf(0f, 0.3f, 0.5f, 0.78f, 1f), android.graphics.Shader.TileMode.CLAMP)
            c.drawRoundRect(RectF(315.5f, 66f, 324.5f, 202f), 4.5f, 4.5f, p)
            p.shader = null
            p.color = Color.argb(230, 255, 255, 255); c.drawRoundRect(RectF(318.2f, 70f, 320.4f, 194f), 1.1f, 1.1f, p)
            c.restore()
        }
        if (sty == 3) shadowDisc(c, 320f, 332f, 120f, 178)
        else if (sty == 4) shadowDisc(c, 320f, 340f, 120f, 190)
        // the disc in the middle
        p.style = Paint.Style.FILL
        p.shader = android.graphics.RadialGradient(320f, 304f, 128f, if (day) intArrayOf(Color.parseColor("#F4F8FD"), Color.parseColor("#D8E3F0")) else intArrayOf(Color.parseColor("#0D3A66"), Color.parseColor("#071F38")), floatArrayOf(0f, 1f), android.graphics.Shader.TileMode.CLAMP)
        c.drawCircle(320f, 320f, 120f, p)
        p.shader = null
        p.style = Paint.Style.STROKE; p.strokeWidth = 2f; p.color = if (day) Color.argb(60, 20, 32, 46) else Color.argb(41, 255, 255, 255); c.drawCircle(320f, 320f, 120f, p)
        p.strokeWidth = 1.5f; p.color = Color.argb(if (have) 90 else 0, Color.red(glow), Color.green(glow), Color.blue(glow)); c.drawCircle(320f, 320f, 113f, p)
        drawHoldAndReady(c, 320f, 238f, 112f)      // a little way below the top of the smaller circle
        // speed
        p.style = Paint.Style.FILL; p.textAlign = Paint.Align.CENTER; p.typeface = numTf()
        if (overT > 0f) p.setShadowLayer(26f * overT, 0f, 0f, Color.argb((230 * overT).toInt(), 255, 30, 20))
        p.color = overInk(ink); p.textSize = 106f; p.letterSpacing = -0.02f
        val ctrText = if (swap) (kwNow?.let { String.format("%.1f", it) } ?: "--") else valueText      // the kW number in the middle changes only with each new reading, like Layout 1
        val sw = p.measureText(ctrText); if (sw > 200f) p.textSize = 106f * 200f / sw
        val nb = android.graphics.Rect(); p.getTextBounds(ctrText, 0, ctrText.length, nb)
        val nBase = 320f - (nb.top + nb.bottom) / 2f            // the digits' own middle sits on the middle of the disc
        c.drawText(ctrText, 320f, nBase, p)
        p.clearShadowLayer()
        p.typeface = uprightMed; p.textSize = 17f; p.letterSpacing = 0.15f; p.color = if (day) Color.parseColor("#1F6FB0") else Color.parseColor("#8FD8FF")
        c.drawText(if (swap) "KW" else unit.uppercase(), 320f, nBase + 36f, p)
        // power
        p.typeface = numTf(); p.textSize = 68f; p.letterSpacing = 0f; p.color = glow
        // the number changes only when a new reading arrives, one decimal, exactly like the Power gauge of Layout 1 (the needle and sweep still glide)
        c.drawText(if (swap) (if (have) String.format("%.0f", kw) else "--") else (kwNow?.let { String.format("%.1f", it) } ?: "--"), 320f, 548f, p)
        p.typeface = uprightMed; p.textSize = 21f; p.letterSpacing = 0.2f; p.color = if (day) Color.argb(200, 20, 32, 46) else Color.parseColor("#CFE8FF")
        c.drawText(if (swap) unit.uppercase() + "  \u00B7  SPEED" else if (kw < 0f) "KW  \u00B7  REGEN" else "KW  \u00B7  POWER", 320f, 586f, p)
        // the climate system's power, centred under it
        p.textSize = 19f; p.letterSpacing = 0.08f; p.color = if (day) Color.argb(170, 20, 32, 46) else Color.argb(190, 207, 232, 255)
        c.drawText("CLIMATE  $climText", 320f, if (climSub.isEmpty()) 620f else 610f, p)
        if (climSub.isNotEmpty()) { p.textSize = 17f; p.letterSpacing = 0.1f; p.color = climSubColor; c.drawText(climSub, 320f, 634f, p) }
        p.letterSpacing = 0f
        if (sty == 3) {
            p.style = Paint.Style.STROKE; p.strokeWidth = 5f
            p.shader = android.graphics.LinearGradient(0f, 171f, 0f, 469f, intArrayOf(Color.argb(140, 255, 255, 255), Color.argb(0, 255, 255, 255), Color.argb(128, 0, 0, 0)), floatArrayOf(0f, 0.5f, 1f), android.graphics.Shader.TileMode.CLAMP)
            c.drawCircle(320f, 320f, 149f, p); p.shader = null
        } else if (sty == 4) {
            p.style = Paint.Style.STROKE; p.strokeWidth = 3f; p.strokeCap = Paint.Cap.ROUND; p.color = Color.argb(140, 255, 255, 255)
            c.drawArc(RectF(170f, 170f, 470f, 470f), -152.4f, 124.8f, false, p)
        }
        c.restore()      // the dial's own scale
        if (sty == 2) {
            // glass dome over everything: a darker edge, a soft highlight, a reflection across the top and a bright rim
            c.save()
            val clip = android.graphics.Path().apply { addCircle(320f, 320f, 300f, android.graphics.Path.Direction.CW) }
            c.clipPath(clip)
            p.style = Paint.Style.FILL
            p.shader = android.graphics.RadialGradient(320f, 320f, 300f, intArrayOf(Color.argb(0, 0, 0, 0), Color.argb(0, 0, 0, 0), Color.argb(128, 0, 0, 0)), floatArrayOf(0f, 0.7f, 1f), android.graphics.Shader.TileMode.CLAMP)
            c.drawCircle(320f, 320f, 300f, p)
            p.shader = android.graphics.RadialGradient(236f, 200f, 360f, intArrayOf(Color.argb(51, 255, 255, 255), Color.argb(0, 255, 255, 255)), floatArrayOf(0f, 1f), android.graphics.Shader.TileMode.CLAMP)
            c.drawCircle(320f, 320f, 300f, p)
            p.shader = android.graphics.LinearGradient(0f, 45f, 0f, 255f, Color.argb(82, 255, 255, 255), Color.argb(0, 255, 255, 255), android.graphics.Shader.TileMode.CLAMP)
            c.drawOval(RectF(105f, 45f, 535f, 255f), p); p.shader = null
            c.restore()
            p.style = Paint.Style.STROKE; p.strokeWidth = 3f
            p.shader = android.graphics.LinearGradient(0f, 20f, 0f, 620f, intArrayOf(Color.argb(140, 255, 255, 255), Color.argb(0, 255, 255, 255), Color.argb(128, 0, 0, 0)), floatArrayOf(0f, 0.5f, 1f), android.graphics.Shader.TileMode.CLAMP)
            c.drawCircle(320f, 320f, 299f, p); p.shader = null
        }
        p.style = Paint.Style.FILL
        c.restore()
    }

    /** Draw with this skin instead of the current one (used for the previews in the skin picker). */
    var skinOverride: Int? = null
    private val upright = Typeface.create("sans-serif-light", Typeface.NORMAL)
    private val uprightMed = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    /** Numbers to print along the dial (position 0..1 along the sweep, and the text); used by the numbered-scale skin. */
    var scale: List<Pair<Float, String>> = emptyList()
    private val rect2 = RectF()
    private val needle = android.graphics.Path()
    private val look: Skins.Look get() = Skins.lookOf(skinOverride ?: Skins.current)
    private var tfKey = ""
    private var tfNum: Typeface = upright
    /** The skin's font for the big numbers. */
    private fun numTf(): Typeface {
        val k = look.numFont + look.italic
        if (k != tfKey) { tfKey = k; tfNum = Typeface.create(look.numFont, if (look.italic) Typeface.ITALIC else Typeface.NORMAL) }
        return tfNum
    }

    /** Show a fixed value at once, with no animation (previews). */
    fun showStatic(f: Float) {
        anim?.cancel(); sweeping = false
        val v = f.coerceIn(0f, 1f)
        has = true; liveHas = true; liveTarget = v; target = v; shown = v
    }

    private var sweeping = false
    private var liveHas = false
    private var liveTarget = 0f

    fun setFraction(f: Float?) {
        liveHas = f != null
        liveTarget = (f ?: zeroFrac).coerceIn(0f, 1f)
        if (!sweeping) follow()
    }

    /** Move the arc to the live value. */
    private fun follow() {
        has = liveHas
        if (liveTarget == target) return
        target = liveTarget
        anim?.cancel()
        anim = ValueAnimator.ofFloat(shown, liveTarget).apply {
            duration = 250
            addUpdateListener { shown = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    /** Start-up show: sweep the arc all the way up and back down, then settle on the live value. */
    fun intro() {
        anim?.cancel()
        sweeping = true
        has = true
        anim = ValueAnimator.ofFloat(0f, 1f, 0f).apply {
            duration = 2200
            interpolator = android.view.animation.AccelerateDecelerateInterpolator()
            addUpdateListener { shown = it.animatedValue as Float; invalidate() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) {
                    sweeping = false
                    shown = zeroFrac  // nothing is filled here, so there is no jump
                    target = -1f      // force the move to the live value
                    follow()
                }
            })
            start()
        }
    }

    private fun text(s: String, x: Float, y: Float, size: Float, color: Int, tf: Typeface, ls: Float = 0f, limit: Float = 0f) {
        txt.letterSpacing = ls
        txt.textSize = size; txt.color = color; txt.typeface = tf
        // keep long text inside the arc
        val maxW = if (limit > 0f) minOf(limit, width * 0.62f) else width * 0.62f
        val w = txt.measureText(s)
        if (w > maxW) txt.textSize = size * maxW / w
        arcCanvas?.drawText(s, x, y, txt)
    }

    private var arcCanvas: Canvas? = null

    /** The auto-hold symbol (an H in a circle between two arcs) with READY in green under it, in the open side of the gauge. */
    private fun drawHoldAndReady(c: Canvas, x: Float, cy: Float, r: Float) {
        run {
            val m = c.matrix; holdPts[0] = x; holdPts[1] = cy; m.mapPoints(holdPts)
            holdX = holdPts[0]; holdY = holdPts[1]; holdRho = m.mapRadius(r * 0.13f)
        }
        if (!hold || holdExternal) return
        val sym = if (day) Color.parseColor("#3A4656") else Color.WHITE
        val green = if (day) Color.parseColor("#2E9E1F") else Color.parseColor("#7CFF3A")
        val rho = r * 0.13f
        val y = cy
        if (hold) {
            arc.style = Paint.Style.STROKE
            arc.strokeWidth = rho * 0.09f
            arc.color = sym
            c.drawCircle(x, y, rho, arc)
            rect.set(x - rho * 1.45f, y - rho * 1.45f, x + rho * 1.45f, y + rho * 1.45f)
            arc.strokeCap = Paint.Cap.ROUND
            c.drawArc(rect, 145f, 70f, false, arc)    // "(" on the left
            c.drawArc(rect, -35f, 70f, false, arc)    // ")" on the right
            arc.strokeCap = Paint.Cap.BUTT
            txt.typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL)
            txt.textSize = rho * 1.3f
            txt.color = sym
            c.drawText("H", x, y + rho * 0.45f, txt)
        }
    }

    /** Working values shared by the skin drawings. */
    private inner class Geo(w: Float, h: Float, startAt: Float? = null) {
        val cx = w / 2
        val cy = h / 2
        val r = minOf(w, h) / 2 * 0.92f
        val start = startAt ?: if (mirrored) 75f else 105f
        val dir = if (mirrored) -1f else 1f
        val sweep = 210f
        val ink = if (day) Color.parseColor("#14202E") else Color.parseColor("#F2F6FB")
        val dim = if (day) Color.argb(150, 20, 32, 46) else Color.argb(140, 220, 232, 245)
        val faint = if (day) Color.argb(46, 20, 32, 46) else Color.argb(58, 220, 232, 245)
        val accent = look.let { if (day) it.accentDay else it.accent }
        val live = sweeping || has
        val lo = if (sweeping) 0f else if (has) minOf(zeroFrac, shown) else 0f
        val hi = if (sweeping) shown else if (has) maxOf(zeroFrac, shown) else 0f
        fun x(rad: Float, f: Float): Float = cx + Math.cos(Math.toRadians((start + dir * sweep * f).toDouble())).toFloat() * rad
        fun y(rad: Float, f: Float): Float = cy + Math.sin(Math.toRadians((start + dir * sweep * f).toDouble())).toFloat() * rad
    }

    /** Colour of a filled stretch of the arc. [mid] is the position along the sweep; regen (below zero) is green. */
    private fun segColor(mid: Float, lo: Float, hi: Float): Int {
        val rel = if (hi > lo) ((mid - lo) / (hi - lo)).coerceIn(0f, 1f) else 0f
        fun regen(k: Float) = Color.rgb((46 + (31 - 46) * k).toInt(), (204 + (163 - 204) * k).toInt(), (113 + (122 - 113) * k).toInt())
        return if (sweeping && zeroFrac > 0f) {
            if (mid < zeroFrac) regen(1f - mid / zeroFrac) else colorAt(((mid - zeroFrac) / maxOf(hi - zeroFrac, 0.001f)).coerceIn(0f, 1f))
        } else if (shown < zeroFrac) regen(1f - rel) else colorAt(rel)
    }

    /** A soft dial face behind the gauge, tinted with the skin's accent. */
    private fun face(c: Canvas, g: Geo) {
        arc.style = Paint.Style.FILL
        arc.shader = android.graphics.RadialGradient(g.cx, g.cy, g.r * 1.04f,
            intArrayOf(if (day) Color.argb(120, 255, 255, 255) else Color.argb(52, Color.red(g.accent), Color.green(g.accent), Color.blue(g.accent)),
                if (day) Color.argb(50, 190, 205, 228) else Color.argb(70, 8, 14, 26), Color.TRANSPARENT),
            floatArrayOf(0f, 0.8f, 1f), android.graphics.Shader.TileMode.CLAMP)
        c.drawCircle(g.cx, g.cy, g.r * 1.04f, arc)
        arc.shader = null
        arc.style = Paint.Style.STROKE
        arc.strokeCap = Paint.Cap.BUTT
    }

    /** The texts in the middle of the gauge, the same places in every skin. */
    private fun drawReadouts(c: Canvas, g: Geo, valueScale: Float, topIn: Float = 0f, barW: Float = 0.5f, ring: Float = 0f) {
        val r = g.r; val cx = g.cx; val cy = g.cy
        // with [ring] set, a line of text is kept narrower than the chord of that circle where its far edge is
        fun lim(yEdge: Float): Float {
            if (ring <= 0f) return 0f
            val e = yEdge * r
            return maxOf(r * 0.3f, 2f * Math.sqrt(maxOf(0.0, (ring * r * ring * r - e * e).toDouble())).toFloat() * 0.94f)
        }
        text(topLabel, cx, cy - r * (0.60f - topIn), r * 0.080f, g.dim, upright, 0.10f, lim(0.60f - topIn + 0.07f))
        text(topValue, cx, cy - r * (0.48f - topIn * 0.75f), r * 0.12f, g.ink, numTf(), 0f, lim(0.48f - topIn * 0.75f + 0.09f))
        if (topSub.isNotEmpty()) text(topSub, cx, cy - r * (0.395f - topIn * 0.75f), r * 0.068f, topSubColor, uprightMed, 0.06f, lim(0.395f - topIn * 0.75f + 0.05f))
        text(title, cx, cy - r * 0.25f, r * 0.11f, g.dim, upright, 0.16f)
        if (!hold) { if (overT > 0f) txt.setShadowLayer(r * 0.18f * overT, 0f, 0f, Color.argb((230 * overT).toInt(), 255, 30, 20)); text(valueText, cx, cy + r * 0.14f, r * valueScale * 0.84f, overInk(g.ink), numTf()); txt.clearShadowLayer() }
        text(unit, cx, cy + r * 0.34f, r * 0.13f, g.accent, uprightMed, 0.06f)
        text(bottomLabel, cx, cy + r * 0.50f, r * 0.080f, g.dim, upright, 0.10f, lim(0.52f))
        text(bottomValue, cx, cy + r * 0.62f, r * 0.12f, bottomColor ?: g.ink, numTf(), 0f, lim(0.65f))
        drawHoldAndReady(c, cx, cy - r * 0.01f, r)
        val bf = barFrac
        if (bf != null) {
            val bw = r * barW
            val by = cy + r * 0.70f
            arc.style = Paint.Style.FILL
            arc.color = g.faint
            rect.set(cx - bw / 2, by, cx + bw / 2, by + r * 0.04f)
            c.drawRoundRect(rect, 6f, 6f, arc)
            arc.color = g.accent
            rect.set(cx - bw / 2, by, cx - bw / 2 + bw * bf.coerceIn(0f, 1f), by + r * 0.04f)
            c.drawRoundRect(rect, 6f, 6f, arc)
            arc.style = Paint.Style.STROKE
        }
    }

    /** Skin "fine ticks": a dial face, tick marks that light up, a thin glowing arc and a bright pointer. */
    private fun drawCluster(c: Canvas, w: Float, h: Float) {
        val g = Geo(w, h)
        face(c, g)
        for (i in 0..42) {
            val f = i / 42f
            val major = i % 6 == 0
            val r1 = g.r * 0.99f
            val r2 = if (major) g.r * 0.89f else g.r * 0.94f
            val lit = g.live && g.hi > g.lo && f >= g.lo - 0.002f && f <= g.hi + 0.002f
            arc.strokeWidth = maxOf(1.5f, g.r * (if (major) 0.020f else 0.011f))
            arc.color = if (lit) segColor(f, g.lo, g.hi) else if (major) g.dim else g.faint
            c.drawLine(g.x(r1, f), g.y(r1, f), g.x(r2, f), g.y(r2, f), arc)
        }
        val ra = g.r * 0.80f
        val sw = g.r * 0.045f
        rect.set(g.cx - ra, g.cy - ra, g.cx + ra, g.cy + ra)
        arc.strokeWidth = sw; arc.color = g.faint
        c.drawArc(rect, g.start, g.dir * g.sweep, false, arc)
        if (g.live && g.hi > g.lo) {
            val seg = 120
            for (i in (g.lo * seg).toInt() until minOf(seg, Math.ceil((g.hi * seg).toDouble()).toInt())) {
                val f0 = i.toFloat() / seg
                val f1 = (i + 1).toFloat() / seg
                val s0 = maxOf(f0, g.lo)
                val s1 = minOf(f1, g.hi)
                if (s1 <= s0) continue
                val col = segColor((f0 + f1) / 2, g.lo, g.hi)
                arc.strokeWidth = sw * 2.6f
                arc.color = Color.argb(38, Color.red(col), Color.green(col), Color.blue(col))
                c.drawArc(rect, g.start + g.dir * s0 * g.sweep, g.dir * (s1 - s0) * g.sweep, false, arc)
                arc.strokeWidth = sw
                arc.color = col
                c.drawArc(rect, g.start + g.dir * s0 * g.sweep, g.dir * (s1 - s0) * g.sweep, false, arc)
            }
        }
        if (zeroFrac > 0f) {
            arc.strokeWidth = maxOf(2f, g.r * 0.022f); arc.color = g.accent
            c.drawLine(g.x(g.r * 0.70f, zeroFrac), g.y(g.r * 0.70f, zeroFrac), g.x(g.r * 0.88f, zeroFrac), g.y(g.r * 0.88f, zeroFrac), arc)
        }
        if (g.live) {
            val px = g.x(ra, shown); val py = g.y(ra, shown)
            val tip = segColor(shown, g.lo, g.hi)
            arc.style = Paint.Style.FILL
            arc.color = Color.argb(70, Color.red(tip), Color.green(tip), Color.blue(tip))
            c.drawCircle(px, py, sw * 2.3f, arc)
            arc.color = if (day) Color.parseColor("#14202E") else Color.WHITE
            c.drawCircle(px, py, sw * 0.95f, arc)
            arc.style = Paint.Style.STROKE
        }
        drawReadouts(c, g, 0.44f, 0f, 0.5f, 0.76f)
    }

    /** Skin "minimal": one thin arc in a single colour and very large numbers. */
    private fun drawMinimal(c: Canvas, w: Float, h: Float) {
        val g = Geo(w, h)
        val ra = g.r * 0.86f
        val sw = maxOf(2f, g.r * 0.022f)
        rect.set(g.cx - ra, g.cy - ra, g.cx + ra, g.cy + ra)
        arc.style = Paint.Style.STROKE; arc.strokeCap = Paint.Cap.BUTT
        arc.strokeWidth = sw; arc.color = g.faint
        c.drawArc(rect, g.start, g.dir * g.sweep, false, arc)
        if (g.live && g.hi > g.lo) {
            arc.strokeWidth = sw * 1.8f
            arc.strokeCap = Paint.Cap.ROUND
            arc.color = if (!sweeping && shown < zeroFrac) Color.parseColor("#4CD98A") else g.accent
            c.drawArc(rect, g.start + g.dir * g.lo * g.sweep, g.dir * (g.hi - g.lo) * g.sweep, false, arc)
            arc.strokeCap = Paint.Cap.BUTT
        }
        if (zeroFrac > 0f) {
            arc.strokeWidth = maxOf(2f, g.r * 0.018f); arc.color = g.dim
            c.drawLine(g.x(ra - g.r * 0.05f, zeroFrac), g.y(ra - g.r * 0.05f, zeroFrac), g.x(ra + g.r * 0.05f, zeroFrac), g.y(ra + g.r * 0.05f, zeroFrac), arc)
        }
        drawReadouts(c, g, 0.50f, 0f, 0.5f, 0.82f)
    }

    /** Skin "analog": a dial with tick marks and a short pointer blade riding on the outside of the dial. */
    private fun drawAnalog(c: Canvas, w: Float, h: Float) {
        val g = Geo(w, h)
        face(c, g)
        for (i in 0..42) {
            val f = i / 42f
            val major = i % 6 == 0
            val r1 = g.r * 0.99f
            val r2 = if (major) g.r * 0.86f else g.r * 0.93f
            val lit = g.live && g.hi > g.lo && f >= g.lo - 0.002f && f <= g.hi + 0.002f
            arc.strokeWidth = maxOf(1.5f, g.r * (if (major) 0.024f else 0.012f))
            arc.color = if (lit) segColor(f, g.lo, g.hi) else if (major) g.dim else g.faint
            c.drawLine(g.x(r1, f), g.y(r1, f), g.x(r2, f), g.y(r2, f), arc)
        }
        if (g.live) {
            val a = Math.toRadians((g.start + g.dir * g.sweep * shown).toDouble())
            val ux = Math.cos(a).toFloat(); val uy = Math.sin(a).toFloat()
            val r0 = g.r * 0.70f; val r1 = g.r * 0.97f; val hw = g.r * 0.030f
            needle.reset()
            needle.moveTo(g.cx + ux * r0 - uy * hw, g.cy + uy * r0 + ux * hw)
            needle.lineTo(g.cx + ux * r1, g.cy + uy * r1)
            needle.lineTo(g.cx + ux * r0 + uy * hw, g.cy + uy * r0 - ux * hw)
            needle.close()
            arc.style = Paint.Style.STROKE
            arc.strokeWidth = g.r * 0.05f
            arc.strokeJoin = Paint.Join.ROUND
            arc.color = Color.argb(50, Color.red(g.accent), Color.green(g.accent), Color.blue(g.accent))
            c.drawPath(needle, arc)
            arc.style = Paint.Style.FILL
            arc.color = g.accent
            c.drawPath(needle, arc)
            arc.style = Paint.Style.STROKE
            arc.strokeJoin = Paint.Join.MITER
        }
        if (zeroFrac > 0f) {
            arc.strokeWidth = maxOf(2f, g.r * 0.022f); arc.color = g.ink
            c.drawLine(g.x(g.r * 0.80f, zeroFrac), g.y(g.r * 0.80f, zeroFrac), g.x(g.r * 0.99f, zeroFrac), g.y(g.r * 0.99f, zeroFrac), arc)
        }
        drawReadouts(c, g, 0.44f, 0f, 0.5f, 0.68f)
    }

    /** Skin "bold blocks": 28 chunky separate blocks, lit one by one. */
    private fun drawBold(c: Canvas, w: Float, h: Float) {
        val g = Geo(w, h)
        val stroke = g.r * 0.105f
        val rr = g.r * 0.97f - stroke / 2
        rect.set(g.cx - rr, g.cy - rr, g.cx + rr, g.cy + rr)
        rect2.set(g.cx - g.r * 1.02f, g.cy - g.r * 1.02f, g.cx + g.r * 1.02f, g.cy + g.r * 1.02f)
        arc.style = Paint.Style.STROKE; arc.strokeCap = Paint.Cap.BUTT
        arc.strokeWidth = 2f; arc.color = g.faint
        c.drawArc(rect2, g.start - g.dir * 4f, g.dir * (g.sweep + 8f), false, arc)
        val n = 28
        val gap = 2.6f
        for (i in 0 until n) {
            val f0 = i.toFloat() / n
            val f1 = (i + 1).toFloat() / n
            val a0 = f0 * g.sweep + gap / 2
            val a1 = f1 * g.sweep - gap / 2
            arc.strokeWidth = stroke; arc.color = g.faint
            c.drawArc(rect, g.start + g.dir * a0, g.dir * (a1 - a0), false, arc)
            if (g.live) {
                val s0 = maxOf(a0, g.lo * g.sweep)
                val s1 = minOf(a1, g.hi * g.sweep)
                if (s1 > s0) {
                    arc.color = segColor((f0 + f1) / 2, g.lo, g.hi)
                    c.drawArc(rect, g.start + g.dir * s0, g.dir * (s1 - s0), false, arc)
                }
            }
        }
        drawReadouts(c, g, 0.42f, 0f, 0.5f, 0.84f)
    }

    /** Skin "glowing ring": a thick glowing ring with a bead at its tip and fine rings inside and outside. */
    private fun drawRing(c: Canvas, w: Float, h: Float) {
        val g = Geo(w, h)
        face(c, g)
        arc.style = Paint.Style.STROKE; arc.strokeCap = Paint.Cap.BUTT
        rect2.set(g.cx - g.r * 0.995f, g.cy - g.r * 0.995f, g.cx + g.r * 0.995f, g.cy + g.r * 0.995f)
        arc.strokeWidth = 2f; arc.color = g.faint
        c.drawArc(rect2, g.start - g.dir * 5f, g.dir * (g.sweep + 10f), false, arc)
        rect2.set(g.cx - g.r * 0.73f, g.cy - g.r * 0.73f, g.cx + g.r * 0.73f, g.cy + g.r * 0.73f)
        c.drawArc(rect2, g.start, g.dir * g.sweep, false, arc)
        val ra = g.r * 0.88f
        val sw = g.r * 0.070f
        rect.set(g.cx - ra, g.cy - ra, g.cx + ra, g.cy + ra)
        arc.strokeWidth = sw; arc.color = g.faint
        c.drawArc(rect, g.start, g.dir * g.sweep, false, arc)
        if (g.live && g.hi > g.lo) {
            val seg = 140
            for (i in (g.lo * seg).toInt() until minOf(seg, Math.ceil((g.hi * seg).toDouble()).toInt())) {
                val f0 = i.toFloat() / seg
                val f1 = (i + 1).toFloat() / seg
                val s0 = maxOf(f0, g.lo)
                val s1 = minOf(f1, g.hi)
                if (s1 <= s0) continue
                val col = segColor((f0 + f1) / 2, g.lo, g.hi)
                arc.strokeWidth = sw * 2.8f
                arc.color = Color.argb(30, Color.red(col), Color.green(col), Color.blue(col))
                c.drawArc(rect, g.start + g.dir * s0 * g.sweep, g.dir * (s1 - s0) * g.sweep, false, arc)
                arc.strokeWidth = sw
                arc.color = col
                c.drawArc(rect, g.start + g.dir * s0 * g.sweep, g.dir * (s1 - s0) * g.sweep, false, arc)
            }
            val px = g.x(ra, shown); val py = g.y(ra, shown)
            arc.style = Paint.Style.FILL
            arc.color = if (day) Color.parseColor("#14202E") else Color.WHITE
            c.drawCircle(px, py, sw * 0.62f, arc)
            arc.style = Paint.Style.STROKE
        }
        drawReadouts(c, g, 0.46f, 0f, 0.5f, 0.70f)
    }

    /** Skin "numbered scale": ticks round the edge, numbers inside them, a lit band, and a marker riding on the scale. */
    private fun drawScale(c: Canvas, w: Float, h: Float) {
        val g = Geo(w, h)
        face(c, g)
        arc.style = Paint.Style.STROKE; arc.strokeCap = Paint.Cap.BUTT
        for (i in 0..42) {
            val f = i / 42f
            val major = i % 6 == 0
            val r1 = g.r * 0.995f
            val r2 = if (major) g.r * 0.915f else g.r * 0.955f
            val lit = g.live && g.hi > g.lo && f >= g.lo - 0.002f && f <= g.hi + 0.002f
            arc.strokeWidth = maxOf(1.2f, g.r * (if (major) 0.016f else 0.009f))
            arc.color = if (lit) segColor(f, g.lo, g.hi) else if (major) g.dim else g.faint
            c.drawLine(g.x(r1, f), g.y(r1, f), g.x(r2, f), g.y(r2, f), arc)
        }
        // the wide band between the tick marks and an inner circle fills with the value, in a blue gradient
        val ra = g.r * 0.825f
        val sw = g.r * 0.17f
        rect.set(g.cx - ra, g.cy - ra, g.cx + ra, g.cy + ra)
        arc.strokeWidth = sw; arc.color = g.faint
        c.drawArc(rect, g.start, g.dir * g.sweep, false, arc)
        if (g.live && g.hi > g.lo) {
            val seg = 120
            for (i in (g.lo * seg).toInt() until minOf(seg, Math.ceil((g.hi * seg).toDouble()).toInt())) {
                val f0 = i.toFloat() / seg
                val f1 = (i + 1).toFloat() / seg
                val s0 = maxOf(f0, g.lo)
                val s1 = minOf(f1, g.hi)
                if (s1 <= s0) continue
                val col = segColor((f0 + f1) / 2, g.lo, g.hi)
                arc.strokeWidth = sw
                arc.color = Color.argb(205, Color.red(col), Color.green(col), Color.blue(col))
                c.drawArc(rect, g.start + g.dir * s0 * g.sweep, g.dir * (s1 - s0) * g.sweep, false, arc)
            }
        }
        // the inner circle that closes the band
        rect.set(g.cx - g.r * 0.74f, g.cy - g.r * 0.74f, g.cx + g.r * 0.74f, g.cy + g.r * 0.74f)
        arc.strokeWidth = 2f; arc.color = g.dim
        c.drawArc(rect, g.start - g.dir * 3f, g.dir * (g.sweep + 6f), false, arc)
        // the numbers sit on the band
        for ((f, label) in scale) text(label, g.x(g.r * 0.825f, f), g.y(g.r * 0.825f, f) + g.r * 0.032f, g.r * 0.090f, g.ink, numTf())
        // the marker: a small triangle on the scale, pointing in
        if (g.live) {
            val a = Math.toRadians((g.start + g.dir * g.sweep * shown).toDouble())
            val ux = Math.cos(a).toFloat(); val uy = Math.sin(a).toFloat()
            val rt = g.r * 0.895f; val rb = g.r * 1.01f; val hw = g.r * 0.045f
            needle.reset()
            needle.moveTo(g.cx + ux * rt, g.cy + uy * rt)
            needle.lineTo(g.cx + ux * rb - uy * hw, g.cy + uy * rb + ux * hw)
            needle.lineTo(g.cx + ux * rb + uy * hw, g.cy + uy * rb - ux * hw)
            needle.close()
            arc.style = Paint.Style.STROKE
            arc.strokeWidth = g.r * 0.05f
            arc.strokeJoin = Paint.Join.ROUND
            arc.color = Color.argb(60, Color.red(g.accent), Color.green(g.accent), Color.blue(g.accent))
            c.drawPath(needle, arc)
            arc.style = Paint.Style.FILL
            arc.color = g.accent
            c.drawPath(needle, arc)
            arc.style = Paint.Style.STROKE
            arc.strokeJoin = Paint.Join.MITER
        }
        // the labels at the top sit a little lower and the charge bar is narrower, so neither touches the band or its numbers
        drawReadouts(c, g, 0.42f, 0.04f, 0.30f, 0.72f)
    }

    /** Skin "glass": a thick frosted-glass band, tick marks on its outer edge, numbers on the band and a small marker. */
    private fun drawGlass(c: Canvas, w: Float, h: Float) {
        val g = Geo(w, h, if (mirrored) 137f else 43f)
        arc.style = Paint.Style.STROKE; arc.strokeCap = Paint.Cap.BUTT
        // ticks on the outside
        for (i in 0..40) {
            val f = i / 40f
            val major = i % 5 == 0
            val r1 = g.r * 0.995f
            val r2 = if (major) g.r * 0.925f else g.r * 0.96f
            arc.strokeWidth = maxOf(1.2f, g.r * (if (major) 0.016f else 0.009f))
            arc.color = if (major) g.ink else g.dim
            c.drawLine(g.x(r1, f), g.y(r1, f), g.x(r2, f), g.y(r2, f), arc)
        }
        val sw = g.r * 0.21f
        val ra = g.r * 0.80f
        rect.set(g.cx - ra, g.cy - ra, g.cx + ra, g.cy + ra)
        // the glass: a milky band with a bright rim on each edge
        arc.strokeWidth = sw
        arc.color = if (day) Color.argb(70, 255, 255, 255) else Color.argb(55, 235, 244, 255)
        c.drawArc(rect, g.start, g.dir * g.sweep, false, arc)
        // the part showing the value is a little brighter, with a cool tint
        if (g.live && g.hi > g.lo) {
            arc.color = if (day) Color.argb(120, 120, 200, 225) else Color.argb(105, 215, 238, 255)
            c.drawArc(rect, g.start + g.dir * g.lo * g.sweep, g.dir * (g.hi - g.lo) * g.sweep, false, arc)
        }
        arc.strokeWidth = maxOf(1.5f, g.r * 0.012f)
        arc.color = if (day) Color.argb(150, 255, 255, 255) else Color.argb(120, 255, 255, 255)
        val ro = ra + sw / 2
        rect2.set(g.cx - ro, g.cy - ro, g.cx + ro, g.cy + ro)
        c.drawArc(rect2, g.start, g.dir * g.sweep, false, arc)
        val ri = ra - sw / 2
        rect2.set(g.cx - ri, g.cy - ri, g.cx + ri, g.cy + ri)
        arc.color = if (day) Color.argb(90, 255, 255, 255) else Color.argb(70, 255, 255, 255)
        c.drawArc(rect2, g.start, g.dir * g.sweep, false, arc)
        // numbers on the band
        for ((f, label) in scale) text(label, g.x(ra, f), g.y(ra, f) + g.r * 0.032f, g.r * 0.090f, g.ink, numTf())
        // the marker: a small blue triangle outside the ticks, pointing in
        if (g.live) {
            val a = Math.toRadians((g.start + g.dir * g.sweep * shown).toDouble())
            val ux = Math.cos(a).toFloat(); val uy = Math.sin(a).toFloat()
            val rt = g.r * 0.90f; val rb = g.r * 1.03f; val hw = g.r * 0.05f
            needle.reset()
            needle.moveTo(g.cx + ux * rt, g.cy + uy * rt)
            needle.lineTo(g.cx + ux * rb - uy * hw, g.cy + uy * rb + ux * hw)
            needle.lineTo(g.cx + ux * rb + uy * hw, g.cy + uy * rb - ux * hw)
            needle.close()
            arc.style = Paint.Style.FILL
            arc.color = if (day) Color.parseColor("#1F6FE0") else Color.parseColor("#4C9BFF")
            c.drawPath(needle, arc)
            arc.style = Paint.Style.STROKE
        }
        drawReadouts(c, g, 0.42f, 0.04f, 0.30f, 0.66f)
        if (title == "POWER") {
            if (iconLevel == 0) drawBatteryChartIcon(c, g.cx + g.r * 0.12f, g.cy - g.r * 0.86f, g.r * 0.44f)
            else drawBatteryChartIcon(c, g.cx + g.r * 0.12f, g.cy - g.r * (if (iconLevel == 2) 0.98f else 0.91f), g.r * 0.40f)
        }
    }

    /** A rounded glass tile holding a battery with a rising line, above the power gauge in the Glass skin. */
    private fun drawBatteryChartIcon(c: Canvas, cx: Float, cy: Float, s: Float) {
        val line = if (day) Color.parseColor("#0B7C95") else Color.parseColor("#7FE6F5")
        arc.style = Paint.Style.FILL
        arc.color = if (day) Color.argb(90, 255, 255, 255) else Color.argb(60, 200, 235, 245)
        rect.set(cx - s / 2, cy - s / 2, cx + s / 2, cy + s / 2)
        c.drawRoundRect(rect, s * 0.22f, s * 0.22f, arc)
        arc.style = Paint.Style.STROKE
        arc.strokeWidth = maxOf(1.5f, s * 0.03f); arc.color = line
        c.drawRoundRect(rect, s * 0.22f, s * 0.22f, arc)
        arc.strokeWidth = maxOf(1.5f, s * 0.045f); arc.strokeJoin = Paint.Join.ROUND; arc.strokeCap = Paint.Cap.ROUND
        val bl = cx - s * 0.30f; val br = cx + s * 0.30f; val bt = cy - s * 0.18f; val bb = cy + s * 0.28f
        rect2.set(bl, bt, br, bb)
        c.drawRoundRect(rect2, s * 0.06f, s * 0.06f, arc)
        c.drawLine(cx - s * 0.17f, bt - s * 0.07f, cx - s * 0.17f, bt, arc)
        c.drawLine(cx + s * 0.17f, bt - s * 0.07f, cx + s * 0.17f, bt, arc)
        needle.reset()
        needle.moveTo(bl + s * 0.07f, bb - s * 0.10f)
        needle.lineTo(cx - s * 0.10f, cy + s * 0.04f)
        needle.lineTo(cx + s * 0.02f, cy + s * 0.12f)
        needle.lineTo(br - s * 0.06f, bt + s * 0.10f)
        c.drawPath(needle, arc)
        arc.strokeJoin = Paint.Join.MITER; arc.strokeCap = Paint.Cap.BUTT
    }

    /** Skin "wedge bars": radial bars that get taller towards the high end; the lit ones show the value. */
    private fun drawWedge(c: Canvas, w: Float, h: Float) {
        val g = Geo(w, h)
        val nb = 56
        val rIn = g.r * 0.78f
        val len = g.r * 0.20f
        arc.style = Paint.Style.STROKE; arc.strokeCap = Paint.Cap.BUTT
        val rb = rIn - g.r * 0.02f
        rect.set(g.cx - rb, g.cy - rb, g.cx + rb, g.cy + rb)
        arc.strokeWidth = 2f; arc.color = g.faint
        c.drawArc(rect, g.start, g.dir * g.sweep, false, arc)
        for (i in 0 until nb) {
            val f = (i + 0.5f) / nb
            val l = len * (0.32f + 0.68f * f)
            val lit = g.live && g.hi > g.lo && f >= g.lo && f <= g.hi
            arc.strokeWidth = maxOf(2f, g.r * 0.034f)
            arc.color = if (lit) segColor(f, g.lo, g.hi) else g.faint
            c.drawLine(g.x(rIn, f), g.y(rIn, f), g.x(rIn + l, f), g.y(rIn + l, f), arc)
        }
        if (g.live) {
            arc.strokeWidth = maxOf(3f, g.r * 0.05f); arc.color = g.ink
            c.drawLine(g.x(rIn - g.r * 0.03f, shown), g.y(rIn - g.r * 0.03f, shown), g.x(rIn + len + g.r * 0.03f, shown), g.y(rIn + len + g.r * 0.03f, shown), arc)
        }
        drawReadouts(c, g, 0.44f, 0f, 0.5f, 0.70f)
    }

    override fun onDraw(c: Canvas) {
        arcCanvas = c
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        if (combo) { drawCombo(c, w, h); arcCanvas = null; return }
        val gs = look.gauge
        if (gs != 0) {
            when (gs) {
                1 -> drawCluster(c, w, h)
                2 -> drawMinimal(c, w, h)
                3 -> drawAnalog(c, w, h)
                4 -> drawBold(c, w, h)
                5 -> drawRing(c, w, h)
                7 -> drawScale(c, w, h)
                8 -> drawGlass(c, w, h)
                else -> drawWedge(c, w, h)
            }
            arcCanvas = null
            return
        }
        val cx = w / 2
        val cy = h / 2
        val r = minOf(w, h) / 2 * 0.92f
        val stroke = r * 0.13f
        val rr = r - stroke / 2
        val start = if (mirrored) 75f else 105f
        val dir = if (mirrored) -1f else 1f
        val sweep = 210f
        // thin outer ring
        arc.strokeWidth = 2f
        arc.color = if (day) Color.argb(70, 20, 32, 46) else Color.argb(60, 255, 255, 255)
        rect.set(cx - r - stroke * 0.5f, cy - r - stroke * 0.5f, cx + r + stroke * 0.5f, cy + r + stroke * 0.5f)
        c.drawArc(rect, start - dir * 6f, dir * (sweep + 12f), false, arc)
        rect.set(cx - rr, cy - rr, cx + rr, cy + rr)
        val n = 48
        val gap = 1.2f
        // while sweeping, the arc fills from its very start (the whole regen area included) up to the sweep position
        val lo = if (sweeping) 0f else if (has) minOf(zeroFrac, shown) else 0f
        val hi = if (sweeping) shown else if (has) maxOf(zeroFrac, shown) else 0f
        for (i in 0 until n) {
            val f0 = i.toFloat() / n
            val f1 = (i + 1).toFloat() / n
            val a0 = f0 * sweep + gap / 2
            val a1 = f1 * sweep - gap / 2
            arc.strokeWidth = stroke
            arc.color = if (day) Color.argb(34, 20, 32, 46) else Color.argb(46, 255, 255, 255)
            c.drawArc(rect, start + dir * a0, dir * (a1 - a0), false, arc)
            val s0 = maxOf(a0, lo * sweep)
            val s1 = minOf(a1, hi * sweep)
            if (has && s1 > s0) {
                val rel = if (hi > lo) (((f0 + f1) / 2 - lo) / (hi - lo)).coerceIn(0f, 1f) else 0f
                val mid = (f0 + f1) / 2
                val col = if (sweeping && zeroFrac > 0f) {
                    if (mid < zeroFrac) {
                        val k = 1f - mid / zeroFrac
                        Color.rgb((46 + (31 - 46) * k).toInt(), (204 + (163 - 204) * k).toInt(), (113 + (122 - 113) * k).toInt())
                    } else colorAt(((mid - zeroFrac) / maxOf(hi - zeroFrac, 0.001f)).coerceIn(0f, 1f))
                } else if (shown < zeroFrac) {
                    // regen: green fading to teal, away from the zero mark
                    val k = 1f - rel
                    Color.rgb((46 + (31 - 46) * k).toInt(), (204 + (163 - 204) * k).toInt(), (113 + (122 - 113) * k).toInt())
                } else colorAt(rel)
                arc.strokeWidth = stroke * 1.6f
                arc.color = Color.argb(55, Color.red(col), Color.green(col), Color.blue(col))
                c.drawArc(rect, start + dir * s0, dir * (s1 - s0), false, arc)
                arc.strokeWidth = stroke
                arc.color = col
                c.drawArc(rect, start + dir * s0, dir * (s1 - s0), false, arc)
            }
        }
        val grey = if (day) Color.argb(165, 20, 32, 46) else Color.argb(150, 255, 255, 255)
        val ink = if (day) Color.parseColor("#14202E") else Color.WHITE
        text(topLabel, cx, cy - r * 0.60f, r * 0.085f, grey, light)
        text(topValue, cx, cy - r * 0.48f, r * 0.12f, ink, lightItalic)
        if (topSub.isNotEmpty()) text(topSub, cx, cy - r * 0.395f, r * 0.068f, topSubColor, medium)
        text(title, cx, cy - r * 0.25f, r * 0.13f, grey, lightItalic)
        if (!hold) { if (overT > 0f) txt.setShadowLayer(r * 0.18f * overT, 0f, 0f, Color.argb((230 * overT).toInt(), 255, 30, 20)); text(valueText, cx, cy + r * 0.13f, r * 0.40f * 0.84f, overInk(ink), lightItalic); txt.clearShadowLayer() }
        text(unit, cx, cy + r * 0.34f, r * 0.14f, Color.parseColor("#2AA8FF"), medium)
        text(bottomLabel, cx, cy + r * 0.50f, r * 0.085f, grey, light)
        text(bottomValue, cx, cy + r * 0.62f, r * 0.12f, bottomColor ?: ink, lightItalic)
        drawHoldAndReady(c, cx, cy - r * 0.01f, r)
        val bf = barFrac
        if (bf != null) {
            val bw = r * 0.5f
            val by = cy + r * 0.70f
            arc.style = Paint.Style.FILL
            arc.color = if (day) Color.argb(34, 20, 32, 46) else Color.argb(50, 255, 255, 255)
            rect.set(cx - bw / 2, by, cx + bw / 2, by + r * 0.045f)
            c.drawRoundRect(rect, 6f, 6f, arc)
            arc.color = Color.parseColor("#2AA8FF")
            rect.set(cx - bw / 2, by, cx - bw / 2 + bw * bf.coerceIn(0f, 1f), by + r * 0.045f)
            c.drawRoundRect(rect, 6f, 6f, arc)
            arc.style = Paint.Style.STROKE
        }
        arcCanvas = null
    }
}

/** A traffic light: three lamps in a dark housing, with the active one lit. */
class TrafficLightView(ctx: Context) : View(ctx) {
    private var lit = 0     // 1 red, 2 amber, 3 green
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val cols = intArrayOf(Color.parseColor("#FF3B3B"), Color.parseColor("#FFB020"), Color.parseColor("#2ECC71"))

    fun setColor(c: Int) { if (c != lit) { lit = c; invalidate() } }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        p.style = Paint.Style.FILL
        p.color = Color.argb(235, 18, 22, 30)
        rect.set(0f, 0f, w, h)
        c.drawRoundRect(rect, w * 0.3f, w * 0.3f, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 2f
        p.color = Color.argb(90, 255, 255, 255)
        rect.set(1f, 1f, w - 1f, h - 1f)
        c.drawRoundRect(rect, w * 0.3f, w * 0.3f, p)
        p.style = Paint.Style.FILL
        val r = w * 0.30f
        for (i in 0..2) {
            val cy = h * (0.19f + 0.31f * i)
            val on = lit == i + 1
            if (on) {
                p.color = Color.argb(70, Color.red(cols[i]), Color.green(cols[i]), Color.blue(cols[i]))
                c.drawCircle(w / 2, cy, minOf(r * 1.45f, cy - 2f), p)
            }
            p.color = if (on) cols[i] else Color.argb(60, Color.red(cols[i]), Color.green(cols[i]), Color.blue(cols[i]))
            c.drawCircle(w / 2, cy, r, p)
        }
    }
}

/** The auto-hold symbol as its own object (an H in a circle between two arcs); it can be moved and resized like the other small items. */
class HoldSymView(ctx: Context) : View(ctx) {
    var day = false
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    override fun onDraw(c: Canvas) {
        val x = width / 2f; val y = height / 2f
        val rho = minOf(width, height) * 0.30f
        val sym = if (day) Color.parseColor("#3A4656") else Color.WHITE
        p.style = Paint.Style.STROKE; p.strokeWidth = rho * 0.09f; p.color = sym
        c.drawCircle(x, y, rho, p)
        rect.set(x - rho * 1.45f, y - rho * 1.45f, x + rho * 1.45f, y + rho * 1.45f)
        p.strokeCap = Paint.Cap.ROUND
        c.drawArc(rect, 145f, 70f, false, p)
        c.drawArc(rect, -35f, 70f, false, p)
        p.strokeCap = Paint.Cap.BUTT
        p.style = Paint.Style.FILL; p.textAlign = Paint.Align.CENTER
        p.typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL)
        p.textSize = rho * 1.3f
        c.drawText("H", x, y + rho * 0.45f, p)
    }
}

/** The auto-hold symbol: an H in a circle between two arcs. */
class HoldView(ctx: Context) : View(ctx) {
    var day = false
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val x = w / 2
        val y = h / 2
        val rho = minOf(w, h) * 0.30f
        val sym = if (day) Color.parseColor("#B5532F") else Color.parseColor("#F2CBB8")
        p.style = Paint.Style.STROKE
        p.strokeWidth = rho * 0.22f
        p.color = sym
        c.drawCircle(x, y, rho, p)
        rect.set(x - rho * 1.45f, y - rho * 1.45f, x + rho * 1.45f, y + rho * 1.45f)
        p.strokeCap = Paint.Cap.ROUND
        c.drawArc(rect, 145f, 70f, false, p)
        c.drawArc(rect, -35f, 70f, false, p)
        p.style = Paint.Style.FILL
        p.textAlign = Paint.Align.CENTER
        p.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        p.textSize = rho * 1.25f
        c.drawText("H", x, y + rho * 0.43f, p)
    }
}

/** A caution symbol: a rounded amber warning triangle with an exclamation mark. */
class CautionSymbolView(ctx: Context) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = android.graphics.Path()
    private val rect = RectF()
    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val amber = Color.parseColor("#FFB300")
        path.reset()
        path.moveTo(w * 0.5f, h * 0.10f); path.lineTo(w * 0.93f, h * 0.86f); path.lineTo(w * 0.07f, h * 0.86f); path.close()
        p.style = Paint.Style.FILL_AND_STROKE; p.strokeJoin = Paint.Join.ROUND; p.strokeWidth = w * 0.10f; p.color = amber
        c.drawPath(path, p)
        p.style = Paint.Style.FILL; p.color = Color.parseColor("#1B2030")
        rect.set(w * 0.455f, h * 0.36f, w * 0.545f, h * 0.62f)
        c.drawRoundRect(rect, w * 0.045f, w * 0.045f, p)
        c.drawCircle(w * 0.5f, h * 0.73f, w * 0.052f, p)
    }
}

class TurnArrowView(ctx: Context, private val left: Boolean) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val d = if (left) -1f else 1f
        val cx = w / 2f
        // arrow pointing left or right: a head and a short tail
        path.reset()
        path.moveTo(cx + d * w * 0.46f, h * 0.5f)
        path.lineTo(cx + d * w * 0.04f, h * 0.06f)
        path.lineTo(cx + d * w * 0.04f, h * 0.30f)
        path.lineTo(cx - d * w * 0.46f, h * 0.30f)
        path.lineTo(cx - d * w * 0.46f, h * 0.70f)
        path.lineTo(cx + d * w * 0.04f, h * 0.70f)
        path.lineTo(cx + d * w * 0.04f, h * 0.94f)
        path.close()
        p.style = Paint.Style.FILL; p.color = Color.rgb(61, 220, 90); p.setShadowLayer(w * 0.12f, 0f, 0f, Color.argb(220, 61, 220, 90))
        c.drawPath(path, p); p.clearShadowLayer()
        p.style = Paint.Style.STROKE; p.strokeWidth = w * 0.05f; p.strokeJoin = Paint.Join.ROUND; p.color = Color.argb(170, 6, 40, 14)
        c.drawPath(path, p)
    }
}

class CruiseSymbolView(ctx: Context) : View(ctx) {
    var on = false
    var speedText = ""
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        // light blue when cruise is on, a see-through light grey when it is off
        val col = if (on) Color.parseColor("#6EC6FF") else Color.argb(150, 205, 212, 220)
        val cx = w / 2f; val cy = w * 0.64f; val r = w * 0.37f
        // a dark edge under the glyph so it reads on any background (lighter when the glyph is see-through)
        for (pass in 0..1) {
            p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND
            p.color = if (pass == 0) Color.argb(if (on) 150 else 70, 6, 14, 24) else col
            val extra = if (pass == 0) w * 0.07f else 0f
            p.strokeWidth = w * 0.085f + extra
            rect.set(cx - r, cy - r, cx + r, cy + r); c.drawArc(rect, 150f, 240f, false, p)
            p.strokeWidth = w * 0.065f + extra
            val ang = Math.toRadians(292.0)         // a little past straight up, toward the right: about 100 km/h
            c.drawLine(cx, cy, cx + (r * 0.82f * Math.cos(ang)).toFloat(), cy + (r * 0.82f * Math.sin(ang)).toFloat(), p)
            p.style = Paint.Style.FILL; c.drawCircle(cx, cy, w * 0.07f + extra / 2f, p)
        }
        // CC at the top left, just outside the circle
        p.style = Paint.Style.FILL; p.color = col; p.textAlign = Paint.Align.LEFT; p.typeface = Typeface.create("sans-serif", Typeface.BOLD)
        p.textSize = w * 0.24f; p.setShadowLayer(w * 0.04f, 0f, 0f, Color.argb(if (on) 200 else 90, 6, 14, 24))
        c.drawText("CC", 0f, w * 0.21f, p)
        p.clearShadowLayer()
        if (speedText.isNotEmpty()) {
            p.color = col; p.textAlign = Paint.Align.CENTER
            p.textSize = w * 0.50f
            val tw = p.measureText(speedText)
            if (tw > w * 1.1f) p.textSize *= w * 1.1f / tw
            p.setShadowLayer(w * 0.05f, 0f, 0f, Color.argb(200, 6, 14, 24))
            c.drawText(speedText, cx, w * 1.4f, p)
            p.clearShadowLayer()
        }
    }
}

/** A small readout under the Layout 3 gauge: a big value with its unit, and a label beneath. */
class GaugeStatView(ctx: Context) : View(ctx) {
    var sz = 40f
        set(v) { if (field != v) { field = v; invalidate() } }
    private var value = ""; private var unit = ""; private var label = ""; private var day = false
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
    fun set(v: String, u: String, l: String, d: Boolean) { if (v != value || u != unit || l != label || d != day) { value = v; unit = u; label = l; day = d; invalidate() } }
    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        p.textAlign = Paint.Align.LEFT; p.letterSpacing = 0f
        p.textSize = sz; val vw = p.measureText(value)
        p.textSize = sz * 0.52f; val uw = if (unit.isEmpty()) 0f else p.measureText(unit) + sz * 0.09f
        var x = cx - (vw + uw) / 2f
        p.textSize = sz; p.color = if (day) Color.parseColor("#14202E") else Color.parseColor("#F2F6FB"); c.drawText(value, x, sz * 0.95f, p)
        x += vw
        if (uw > 0f) { p.textSize = sz * 0.52f; p.color = if (day) Color.parseColor("#1F6FB5") else Color.parseColor("#8FD8FF"); c.drawText(unit, x + sz * 0.09f, sz * 0.95f, p) }
        p.textAlign = Paint.Align.CENTER; p.textSize = sz * 0.35f; p.letterSpacing = 0.19f
        p.color = if (day) Color.parseColor("#1F6FB5") else Color.parseColor("#8FD8FF"); c.drawText(label, cx, sz * 1.42f, p)
    }
}
