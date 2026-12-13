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

/** A row of titled readouts under a line that runs across the top and tapers down at both ends.
 *  Press and hold a readout, then drag it sideways to move it. The + at the left opens the list of extra readouts;
 *  while it is open each readout has a minus that removes it, and readouts can be dropped in from the list.
 *  The number of slots stays fixed ([maxCount]). */
class StatusStripView(ctx: Context) : View(ctx) {
    var day = false
    var plain = false     // no outline or panel, just the readouts and dividers
    var l5 = false        // Layout 5: each readout is a recessed cell
        set(v) { if (field != v) { field = v; invalidate() } }
    var maxCount = 7
    /** Layout 5: the readouts to show (all of them, in one row that scrolls sideways); null = the usual list. */
    var l5Titles: List<String>? = null
    private var l5Off = 0f
    private val l5Scroller = android.widget.OverScroller(ctx)
    private var l5Vel: android.view.VelocityTracker? = null
    private var l5Drag = false
    private var l5LastX = 0f
    var showPlus = false
    var onChange: ((List<String>) -> Unit)? = null
    var onDoubleTap: ((String) -> Unit)? = null
    var onPlus: (() -> Unit)? = null
    var editMode = false
        set(v) { field = v; invalidate() }
    private var items: List<Pair<String, String>> = emptyList()     // every readout that exists
    private var order = mutableListOf<String>()                     // the ones that are showing, in order
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val div = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1f }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val path = android.graphics.Path()
    private val rect = RectF()
    private val light = Typeface.create("sans-serif-light", Typeface.NORMAL)
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    private var dragTitle: String? = null
    private var dragX = 0f
    private var downX = 0f
    private var downY = 0f
    private var moved = false
    private var lastTapAt = 0L
    private var lastTapTitle: String? = null
    private var dropCol = -1
    private val longPress = Runnable { startDrag() }

    companion object {
        /** True while a readout is being dragged (the dashboard's swipe gesture stays out of the way). */
        @Volatile var dragging = false
    }

    init {
        // readouts dragged in from the list of extras
        setOnDragListener { _, e ->
            when (e.action) {
                android.view.DragEvent.ACTION_DRAG_STARTED ->
                    e.clipDescription?.label?.toString() == "stat" && editMode
                android.view.DragEvent.ACTION_DRAG_ENTERED, android.view.DragEvent.ACTION_DRAG_LOCATION -> { dropCol = colAt(e.x); invalidate(); true }
                android.view.DragEvent.ACTION_DRAG_EXITED -> { dropCol = -1; invalidate(); true }
                android.view.DragEvent.ACTION_DROP -> {
                    dropCol = -1
                    val t = e.clipData?.getItemAt(0)?.text?.toString()
                    invalidate()
                    t != null && accept(t, e.x)
                }
                android.view.DragEvent.ACTION_DRAG_ENDED -> { dropCol = -1; invalidate(); true }
                else -> true
            }
        }
    }

    /** [saved] is the user's choice (null if they never changed it); [defaults] is what shows otherwise. */
    fun setShown(saved: List<String>?, defaults: List<String>) { order = (saved ?: defaults).distinct().take(maxCount).toMutableList(); invalidate() }

    fun setItems(list: List<Pair<String, String>>) {
        if (list != items) { items = list; invalidate() }
    }

    fun allTitles(): List<String> = items.map { it.first }
    fun shownTitles(): List<String> = shown().map { it.first }

    private fun l5Items(): List<Pair<String, String>> {
        val by = items.associateBy { it.first }
        return (l5Titles ?: order).distinct().mapNotNull { by[it] }
    }
    /** cell width, gap, the farthest the row can scroll */
    private fun l5Metrics(n: Int): FloatArray {
        val d = resources.displayMetrics.density; val gap = 6f * d; val w = width.toFloat()
        val cw = if (n <= 4) (w - gap * (maxOf(n, 1) - 1)) / maxOf(n, 1) else (w - 4f * gap) / 4.3f      // four whole cells and a bit of the next: it shows there is more
        val content = n * cw + (n - 1) * gap
        return floatArrayOf(cw, gap, maxOf(0f, content - w))
    }
    override fun computeScroll() {
        if (l5 && l5Scroller.computeScrollOffset()) { l5Off = l5Scroller.currX.toFloat(); postInvalidateOnAnimation() }
    }
    private fun l5Touch(e: android.view.MotionEvent): Boolean {
        val d = resources.displayMetrics.density
        val list = l5Items(); val m = l5Metrics(list.size)
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                l5Scroller.forceFinished(true)
                l5Vel?.recycle(); l5Vel = android.view.VelocityTracker.obtain(); l5Vel?.addMovement(e)
                downX = e.x; l5LastX = e.x; moved = false; l5Drag = false
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                l5Vel?.addMovement(e)
                if (!l5Drag && Math.abs(e.x - downX) > 8f * d) { l5Drag = true; moved = true }
                if (l5Drag) { l5Off = (l5Off - (e.x - l5LastX)).coerceIn(0f, m[2]); invalidate() }
                l5LastX = e.x
            }
            android.view.MotionEvent.ACTION_UP -> {
                if (l5Drag) {
                    l5Vel?.computeCurrentVelocity(1000)
                    val vx = l5Vel?.xVelocity ?: 0f
                    l5Scroller.fling(l5Off.toInt(), 0, (-vx).toInt(), 0, 0, m[2].toInt(), 0, 0)
                    postInvalidateOnAnimation()
                } else if (list.isNotEmpty()) {
                    val i = ((e.x + l5Off) / (m[0] + m[1])).toInt()
                    if (i in list.indices) {
                        val title = list[i].first
                        val now = System.currentTimeMillis()
                        if (title == lastTapTitle && now - lastTapAt < 450) { lastTapTitle = null; onDoubleTap?.invoke(title) }
                        else { lastTapTitle = title; lastTapAt = now }
                    }
                }
                l5Vel?.recycle(); l5Vel = null
            }
            android.view.MotionEvent.ACTION_CANCEL -> { l5Vel?.recycle(); l5Vel = null }
        }
        return true
    }

    private fun shown(): List<Pair<String, String>> {
        val byTitle = items.associateBy { it.first }
        return order.mapNotNull { byTitle[it] }.take(maxCount)
    }

    private fun commit(list: List<String>) { order = list.toMutableList(); onChange?.invoke(list); invalidate() }

    /** Put [title] in at the end if there is a free slot. */
    fun addFirstFree(title: String): Boolean {
        val cur = shownTitles()
        if (cur.size >= maxCount || title in cur || items.none { it.first == title }) return false
        commit(cur + title)
        return true
    }

    /** Dropped at x: insert there when there is room, otherwise replace the readout under the finger. */
    private fun accept(title: String, x: Float): Boolean {
        val cur = shownTitles().toMutableList()
        if (title in cur || items.none { it.first == title }) return false
        val col = colAt(x)
        if (cur.size < maxCount) cur.add(col.coerceAtMost(cur.size), title)
        else cur[col.coerceIn(0, cur.size - 1)] = title
        commit(cur)
        return true
    }

    private fun remove(title: String) { commit(shownTitles().filter { it != title }) }

    private fun geometry(): FloatArray {            // x0, column width, taper
        val w = width.toFloat()
        val h = height.toFloat()
        val taper = if (plain) 0f else minOf(h * 0.55f, w * 0.06f)
        val plusW = if (showPlus && !plain) h * 0.5f else 0f
        val x0 = (if (plain) 0f else taper * 0.6f) + plusW
        val right = if (plain) w else w - taper * 0.6f
        return floatArrayOf(x0, (right - x0) / maxOf(maxCount, 1), taper)
    }

    private fun colAt(x: Float): Int {
        val g = geometry()
        return ((x - g[0]) / g[1]).toInt().coerceIn(0, maxOf(maxCount - 1, 0))
    }

    private fun startDrag() {
        val list = shown()
        if (list.isEmpty() || downX < geometry()[0]) return
        val col = colAt(downX)
        if (col >= list.size) return
        order = list.map { it.first }.toMutableList()
        dragTitle = order[col]
        dragX = downX
        dragging = true
        parent?.requestDisallowInterceptTouchEvent(true)
        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        invalidate()
    }

    private fun endDrag() {
        dragTitle = null
        dragging = false
        commit(order.toList())
    }

    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        if (l5) return l5Touch(e)
        val slop = 10f * resources.displayMetrics.density
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; moved = false
                postDelayed(longPress, 450)
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                if (dragTitle != null) {
                    dragX = e.x
                    val cur = order.indexOf(dragTitle)
                    val tgt = colAt(dragX).coerceIn(0, order.size - 1)
                    if (cur >= 0 && tgt != cur) { order.removeAt(cur); order.add(tgt, dragTitle!!) }
                    invalidate()
                } else if (Math.abs(e.x - downX) > slop || Math.abs(e.y - downY) > slop) {
                    moved = true
                    removeCallbacks(longPress)
                }
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPress)
                if (dragTitle != null) endDrag()
                else if (e.actionMasked == android.view.MotionEvent.ACTION_UP && !moved) {
                    val g = geometry()
                    val list = shown()
                    if (showPlus && !plain && e.x < g[0]) { onPlus?.invoke(); return true }
                    val i = colAt(e.x)
                    if (i in list.indices) {
                        val title = list[i].first
                        val inRight = e.x > g[0] + g[1] * (i + 0.55f)
                        if (editMode && inRight) { remove(title); return true }
                        val now = System.currentTimeMillis()
                        if (title == lastTapTitle && now - lastTapAt < 450) { lastTapTitle = null; onDoubleTap?.invoke(title) }
                        else { lastTapTitle = title; lastTapAt = now }
                    }
                }
            }
        }
        return true
    }

    private fun fit(s: String, size: Float, maxW: Float, tf: Typeface, color: Int, x: Float, y: Float, c: Canvas) {
        txt.typeface = tf; txt.color = color; txt.textSize = size
        val w = txt.measureText(s)
        if (w > maxW) txt.textSize = size * maxW / w
        c.drawText(s, x, y, txt)
    }

    private val ico = Paint(Paint.ANTI_ALIAS_FLAG)
    private val icoPath = android.graphics.Path()
    private val icoCut = android.graphics.Path()

    /** A soft cloud with its flat base on [base], [sz] wide, centred on [cx]. */
    private fun cloud(c: Canvas, cx: Float, base: Float, sz: Float, top: Int, bottom: Int) {
        val ch = sz * 0.52f
        ico.shader = LinearGradient(0f, base - ch, 0f, base, top, bottom, android.graphics.Shader.TileMode.CLAMP)
        ico.style = Paint.Style.FILL
        rect.set(cx - sz * 0.5f, base - ch * 0.46f, cx + sz * 0.5f, base)
        c.drawRoundRect(rect, ch * 0.23f, ch * 0.23f, ico)
        c.drawCircle(cx - sz * 0.17f, base - ch * 0.52f, ch * 0.36f, ico)
        c.drawCircle(cx + sz * 0.12f, base - ch * 0.62f, ch * 0.46f, ico)
        c.drawCircle(cx + sz * 0.33f, base - ch * 0.36f, ch * 0.26f, ico)
        ico.shader = null
    }

    /** Stands in for the solar reading when there is no sun: a crescent moon at night, clouds otherwise. */
    private fun drawSkyIcon(c: Canvas, cx: Float, h: Float) {
        val cy = h * 0.66f
        val sz = h * 0.44f
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        if (hour >= 20 || hour < 6) {
            // a full moon: halo, a warm pale disc, the dark seas of the near side (soft edged) and a bright crater with rays
            val r = sz * 0.40f
            val my = cy + sz * 0.04f
            ico.style = Paint.Style.FILL
            ico.shader = android.graphics.RadialGradient(cx, my, r * 2.2f, Color.argb(if (day) 0 else 110, 255, 244, 200), Color.argb(0, 255, 244, 200), android.graphics.Shader.TileMode.CLAMP)
            c.drawCircle(cx, my, r * 2.2f, ico)
            ico.shader = android.graphics.RadialGradient(cx - r * 0.30f, my - r * 0.30f, r * 1.6f,
                intArrayOf(if (day) Color.parseColor("#F7E3A0") else Color.parseColor("#FFF9DC"), if (day) Color.parseColor("#E8CF86") else Color.parseColor("#F4E8B8"), if (day) Color.parseColor("#C9AE63") else Color.parseColor("#D8C98F")),
                floatArrayOf(0f, 0.6f, 1f), android.graphics.Shader.TileMode.CLAMP)
            c.drawCircle(cx, my, r, ico)
            c.save()
            icoPath.reset(); icoPath.addCircle(cx, my, r, android.graphics.Path.Direction.CW)
            c.clipPath(icoPath)
            fun sea(x: Float, y: Float, rad: Float, a: Int) {
                ico.shader = android.graphics.RadialGradient(cx + x * r, my + y * r, rad * r,
                    intArrayOf(Color.argb(a, 92, 96, 112), Color.argb(a * 2 / 3, 92, 96, 112), Color.argb(0, 92, 96, 112)),
                    floatArrayOf(0f, 0.65f, 1f), android.graphics.Shader.TileMode.CLAMP)
                c.drawCircle(cx + x * r, my + y * r, rad * r, ico)
            }
            sea(-0.38f, -0.38f, 0.34f, 190)   // Imbrium
            sea(0.08f, -0.42f, 0.24f, 185)    // Serenitatis
            sea(0.30f, -0.05f, 0.28f, 190)    // Tranquillitatis
            sea(0.66f, -0.30f, 0.15f, 170)    // Crisium
            sea(-0.62f, 0.05f, 0.30f, 170)    // Procellarum
            sea(-0.22f, 0.42f, 0.22f, 175)    // Nubium
            sea(0.10f, 0.15f, 0.16f, 150)     // Vapors / Medii
            // a bright crater with rays near the south
            ico.shader = android.graphics.RadialGradient(cx - r * 0.10f, my + r * 0.66f, r * 0.30f, Color.argb(255, 255, 255, 245), Color.argb(0, 255, 255, 245), android.graphics.Shader.TileMode.CLAMP)
            c.drawCircle(cx - r * 0.10f, my + r * 0.66f, r * 0.30f, ico)
            // gentle shading toward the rim so it reads as a sphere
            ico.shader = android.graphics.RadialGradient(cx, my, r, intArrayOf(Color.argb(0, 0, 0, 0), Color.argb(0, 0, 0, 0), Color.argb(if (day) 70 else 90, 60, 52, 30)), floatArrayOf(0f, 0.7f, 1f), android.graphics.Shader.TileMode.CLAMP)
            c.drawCircle(cx, my, r, ico)
            ico.shader = null
            c.restore()
        } else {
            // a darker cloud behind and to the right, a lighter one in front
            cloud(c, cx + sz * 0.22f, cy + sz * 0.10f, sz * 0.80f,
                if (day) Color.parseColor("#8FA3B8") else Color.parseColor("#8197AE"), if (day) Color.parseColor("#6F859C") else Color.parseColor("#5F7690"))
            cloud(c, cx - sz * 0.10f, cy + sz * 0.34f, sz * 0.92f,
                if (day) Color.parseColor("#FFFFFF") else Color.parseColor("#F4F8FC"), if (day) Color.parseColor("#C9D6E4") else Color.parseColor("#B9C9DB"))
        }
    }

    private fun drawItem(c: Canvas, p: Pair<String, String>, cx: Float, colW: Float, h: Float, ink: Int, grey: Int) {
        fit((if (p.first == "HV Cap") "HV Cap Rem" else p.first).uppercase(), h * 0.19f, colW * 0.92f, light, grey, cx, h * 0.40f, c)
        if (p.first == "Solar now" && (p.second == "--" || Regex("0(\\.0+)? W").matches(p.second))) drawSkyIcon(c, cx, h)
        else fit(p.second, h * 0.36f, colW * 0.92f, medium, ink, cx, h * 0.82f, c)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        if (l5) {
            // one row of recessed cells that scrolls sideways, with a thin position bar under it
            val list = l5Items()
            if (list.isEmpty()) return
            val d = resources.displayMetrics.density; val m = l5Metrics(list.size); val cw = m[0]; val gap = m[1]
            l5Off = l5Off.coerceIn(0f, m[2])
            val ch = h - (if (m[2] > 0f) 9f else 2f) * d
            c.save(); c.clipRect(0f, 0f, w, h)
            c.translate(-l5Off, 0f)
            for ((i, it) in list.withIndex()) {
                val x = i * (cw + gap)
                if (x + cw < l5Off || x > l5Off + w) continue
                val sp = it.second.indexOf(' ')
                val v = if (sp > 0) it.second.substring(0, sp) else it.second; val u = if (sp > 0) it.second.substring(sp + 1) else ""
                L5Draw.cell(c, RectF(x, 0f, x + cw, ch), if (it.first == "HV Cap") "HV Cap Rem" else it.first, v, u, d)
            }
            c.restore()
            if (m[2] > 0f) {
                val ty = h - 4f * d; val tl = w * 0.25f; val tr = w * 0.75f
                fill.shader = null; fill.style = Paint.Style.FILL
                fill.color = Color.parseColor("#1B1F24"); c.drawRoundRect(RectF(tl, ty - 1.5f * d, tr, ty + 1.5f * d), 2f * d, 2f * d, fill)
                val tw = (tr - tl) * w / (w + m[2]); val tx = tl + (tr - tl - tw) * (l5Off / m[2])
                fill.color = Color.parseColor("#8A95A1"); c.drawRoundRect(RectF(tx, ty - 1.5f * d, tx + tw, ty + 1.5f * d), 2f * d, 2f * d, fill)
            }
            return
        }
        val list = shown()
        val g = geometry()
        val x0 = g[0]
        val colW = g[1]
        val taper = g[2]
        val ink = if (day) Color.parseColor("#14202E") else Color.WHITE
        val grey = if (day) Color.argb(160, 20, 32, 46) else Color.argb(150, 255, 255, 255)
        val look = Skins.look
        val accent = look.accent
        val flat = look.stripFlat
        // outline: down the left side, across the top, down the right side; fading towards the ends
        path.reset()
        path.moveTo(0f, h - 2f)
        path.lineTo(taper, 3f)
        path.lineTo(w - taper, 3f)
        path.lineTo(w, h - 2f)
        if (flat) { path.reset(); path.moveTo(0f, 3f); path.lineTo(w, 3f) }
        line.strokeWidth = if (flat) 2f else 3f
        line.shader = LinearGradient(0f, 0f, w, 0f,
            intArrayOf(Color.argb(0, Color.red(accent), Color.green(accent), Color.blue(accent)), accent, look.accent2, accent, Color.argb(0, Color.red(accent), Color.green(accent), Color.blue(accent))),
            floatArrayOf(0f, 0.2f, 0.5f, 0.8f, 1f), android.graphics.Shader.TileMode.CLAMP)
        val panel = android.graphics.Path(path).apply { lineTo(0f, h - 2f); close() }
        fill.shader = LinearGradient(0f, 0f, 0f, h,
            if (day) intArrayOf(Color.argb(28, Color.red(look.accentDay), Color.green(look.accentDay), Color.blue(look.accentDay)), Color.argb(0, Color.red(look.accentDay), Color.green(look.accentDay), Color.blue(look.accentDay)))
            else intArrayOf(Color.argb(40, Color.red(accent), Color.green(accent), Color.blue(accent)), Color.argb(0, Color.red(accent), Color.green(accent), Color.blue(accent))),
            null, android.graphics.Shader.TileMode.CLAMP)
        if (!plain) { if (!flat) c.drawPath(panel, fill); c.drawPath(path, line) }
        line.shader = null
        // the + that opens the list of extra readouts (turns into an x while it is open)
        if (showPlus && !plain) {
            val cx = taper * 0.6f + (x0 - taper * 0.6f) * 0.5f
            val cy = h * 0.6f
            val r = h * 0.11f
            line.color = accent
            line.strokeWidth = 2.5f
            c.drawCircle(cx, cy, r * 1.6f, line)
            c.save()
            c.rotate(if (editMode) 45f else 0f, cx, cy)
            c.drawLine(cx - r, cy, cx + r, cy, line)
            c.drawLine(cx, cy - r, cx, cy + r, line)
            c.restore()
        }
        div.color = if (day) Color.argb(40, 20, 32, 46) else Color.argb(45, 255, 255, 255)
        var dragged: Pair<String, String>? = null
        for ((i, p) in list.withIndex()) {
            if (p.first == dragTitle) { dragged = p; continue }
            drawItem(c, p, x0 + colW * (i + 0.5f), colW, h, ink, grey)
            if (i > 0) c.drawLine(x0 + colW * i, h * 0.28f, x0 + colW * i, h * 0.90f, div)
        }
        if (editMode) {
            // empty slots, and a minus on each readout to remove it
            line.color = if (day) Color.argb(110, 20, 60, 120) else Color.argb(120, 42, 168, 255)
            line.strokeWidth = 1.5f
            for (i in list.size until maxCount) {
                rect.set(x0 + colW * i + colW * 0.08f, h * 0.18f, x0 + colW * (i + 1) - colW * 0.08f, h * 0.94f)
                c.drawRoundRect(rect, 12f, 12f, line)
            }
            val br = minOf(h * 0.13f, colW * 0.14f)
            for ((i, p) in list.withIndex()) {
                if (p.first == dragTitle) continue
                val bx = x0 + colW * (i + 1) - br * 1.6f
                val by = h * 0.24f
                fill.shader = null
                fill.color = Color.parseColor("#E53935")
                c.drawCircle(bx, by, br, fill)
                line.color = Color.WHITE
                line.strokeWidth = 2f
                c.drawLine(bx - br * 0.55f, by, bx + br * 0.55f, by, line)
            }
        }
        if (dropCol >= 0) {
            fill.shader = null
            fill.color = if (day) Color.argb(50, 42, 120, 200) else Color.argb(70, 42, 168, 255)
            rect.set(x0 + colW * dropCol + colW * 0.04f, h * 0.12f, x0 + colW * (dropCol + 1) - colW * 0.04f, h * 0.96f)
            c.drawRoundRect(rect, 12f, 12f, fill)
        }
        // the readout being dragged follows the finger, lifted on a highlight
        dragged?.let { p ->
            val cx = dragX.coerceIn(x0 + colW * 0.5f, x0 + colW * (list.size - 0.5f))
            fill.shader = null
            fill.color = if (day) Color.argb(40, 42, 120, 200) else Color.argb(60, 42, 168, 255)
            rect.set(cx - colW * 0.48f, h * 0.12f, cx + colW * 0.48f, h * 0.96f)
            c.drawRoundRect(rect, 12f, 12f, fill)
            drawItem(c, p, cx, colW, h, ink, grey)
        }
    }
}

/** The battery charge level: a square-ended bar, red at 0 % to green at 100 %, with "BATTERY" centred in it and the percentage beside it. */
class ChargeBarView(ctx: Context) : View(ctx) {
    var day = false
    var frac: Float? = null
        set(v) { if (field != v) { field = v; invalidate() } }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.RIGHT; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
    private val cap = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); letterSpacing = 0.14f }
    private val rect = RectF()
    private val line3 = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    // red at 0 %, through amber and yellow, to green at 100 %
    private val stopPos = floatArrayOf(0f, 0.25f, 0.55f, 1f)
    private val stopCol = intArrayOf(Color.parseColor("#FF3B4E"), Color.parseColor("#FFB020"), Color.parseColor("#E3D43A"), Color.parseColor("#2ECC71"))

    private fun colorAt(f: Float): Int {
        val x = f.coerceIn(0f, 1f)
        for (i in 1 until stopPos.size) if (x <= stopPos[i]) {
            val k = (x - stopPos[i - 1]) / (stopPos[i] - stopPos[i - 1])
            val a = stopCol[i - 1]; val b = stopCol[i]
            return Color.rgb(
                (Color.red(a) + (Color.red(b) - Color.red(a)) * k).toInt(),
                (Color.green(a) + (Color.green(b) - Color.green(a)) * k).toInt(),
                (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * k).toInt())
        }
        return stopCol.last()
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val f = frac
        // the bar runs the full width, so it lines up with the trip readouts above it
        val barW = w
        val bh = h * 0.76f
        val top = h * 0.05f
        val bot = top + bh
        val capW = minOf(bh * 0.5f, barW * 0.2f)
        val clamp = android.graphics.Shader.TileMode.CLAMP
        // soft shadow on the "floor" under the cylinder
        for (k in 0 until 5) {
            val gr = (k + 1) * h * 0.03f
            p.shader = null
            p.color = Color.argb(if (day) 18 else 30, 0, 0, 0)
            rect.set(barW * 0.05f + gr, bot + h * 0.01f, barW * 0.95f - gr, bot + h * 0.01f + gr * 0.9f)
            c.drawOval(rect, p)
        }
        // the cylinder's outline: a body with an elliptical cap at each end
        val body = android.graphics.Path()
        body.addRect(capW, top, barW - capW, bot, android.graphics.Path.Direction.CW)
        rect.set(0f, top, capW * 2f, bot); body.addOval(rect, android.graphics.Path.Direction.CW)
        rect.set(barW - capW * 2f, top, barW, bot); body.addOval(rect, android.graphics.Path.Direction.CW)
        c.save()
        c.clipPath(body)
        // empty glass
        p.shader = null
        p.color = if (day) Color.argb(40, 20, 32, 46) else Color.argb(48, 190, 210, 255)
        rect.set(0f, top, barW, bot)
        c.drawRect(rect, p)
        if (f != null && f > 0f) {
            val fw = barW * f.coerceIn(0f, 1f)
            val tr = IntArray(stopCol.size) { Color.argb(185, Color.red(stopCol[it]), Color.green(stopCol[it]), Color.blue(stopCol[it])) }
            p.shader = LinearGradient(0f, 0f, barW, 0f, tr, stopPos, clamp)
            rect.set(0f, top, fw, bot)
            c.drawRect(rect, p)
            p.shader = null
        }
        // round shading over the whole tube: dark edge, bright highlight a third of the way down, dark underside
        p.shader = LinearGradient(0f, top, 0f, bot,
            intArrayOf(Color.argb(150, 0, 0, 0), Color.argb(10, 0, 0, 0), Color.argb(110, 255, 255, 255), Color.argb(22, 255, 255, 255),
                Color.argb(0, 0, 0, 0), Color.argb(95, 0, 0, 0), Color.argb(170, 0, 0, 0)),
            floatArrayOf(0f, 0.10f, 0.24f, 0.36f, 0.55f, 0.85f, 1f), clamp)
        rect.set(0f, top, barW, bot)
        c.drawRect(rect, p)
        // darken the two ends so they curve away
        p.shader = LinearGradient(0f, 0f, capW * 1.2f, 0f, Color.argb(95, 0, 0, 0), Color.argb(0, 0, 0, 0), clamp)
        rect.set(0f, top, capW * 1.2f, bot); c.drawRect(rect, p)
        p.shader = LinearGradient(barW - capW * 1.2f, 0f, barW, 0f, Color.argb(0, 0, 0, 0), Color.argb(95, 0, 0, 0), clamp)
        rect.set(barW - capW * 1.2f, top, barW, bot); c.drawRect(rect, p)
        p.shader = null
        c.restore()
        // the end of the charge, drawn as a cut across the tube
        if (f != null && f > 0.02f && f < 0.995f) {
            val fw = barW * f.coerceIn(0f, 1f)
            line3.color = Color.argb(110, 0, 0, 0); line3.strokeWidth = 1.5f
            rect.set(fw - capW * 0.5f, top, fw + capW * 0.5f, bot)
            c.drawArc(rect, -90f, 180f, false, line3)
        }
        // faint marks inside the bar at 30 % and 20 %
        p.color = if (day) Color.argb(55, 20, 32, 46) else Color.argb(75, 255, 255, 255)
        for (m in floatArrayOf(0.20f, 0.30f)) {
            rect.set(barW * m - 0.75f, top, barW * m + 0.75f, bot)
            c.drawRect(rect, p)
        }
        // "BATTERY" and the percentage, together, centred in the bar
        val label = if (f == null) "--" else "${Math.round(f.coerceIn(0f, 1f) * 100)}%"
        cap.textAlign = Paint.Align.LEFT
        t.textAlign = Paint.Align.LEFT
        cap.textSize = bh * 0.46f
        t.textSize = bh * 0.58f
        var gap = bh * 0.40f
        var total = cap.measureText("BATTERY") + gap + t.measureText(label)
        if (total > barW * 0.92f) {
            val k = barW * 0.92f / total
            cap.textSize *= k; t.textSize *= k; gap *= k
            total = cap.measureText("BATTERY") + gap + t.measureText(label)
        }
        val ink = if (day && (f ?: 0f) < 0.5f) Color.argb(235, 20, 32, 46) else Color.argb(248, 255, 255, 255)
        cap.color = ink; t.color = ink
        val shadow = Color.argb(if (day) 70 else 150, 0, 0, 0)
        cap.setShadowLayer(bh * 0.12f, 0f, 0f, shadow)
        t.setShadowLayer(bh * 0.12f, 0f, 0f, shadow)
        val x0 = (barW - total) / 2f
        val my = top + bh / 2f
        val base = my - (cap.descent() + cap.ascent()) / 2f
        c.drawText("BATTERY", x0, base, cap)
        c.drawText(label, x0 + cap.measureText("BATTERY") + gap, my - (t.descent() + t.ascent()) / 2f, t)
    }
}

/** The time with seconds, and the date under it when there is room. */
class DashClockView(ctx: Context) : View(ctx) {
    var day = false
    var alignRight = false
    var textW = 0f                                    // how wide the time text is drawn (the Update Available button sits beside it)
    private val is24 = android.text.format.DateFormat.is24HourFormat(ctx)
    private val tf = java.text.SimpleDateFormat(if (is24) "HH:mm:ss" else "h:mm:ss", java.util.Locale.getDefault())
    private val af = java.text.SimpleDateFormat("a", java.util.Locale.getDefault())
    private val df = java.text.SimpleDateFormat("EEE, MMM d", java.util.Locale.getDefault())
    private val tp = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dp2 = Paint(Paint.ANTI_ALIAS_FLAG)
    private var lastSec = -1L

    /** Called often; redraws once a second. */
    fun tick() {
        val sec = System.currentTimeMillis() / 1000
        if (sec != lastSec) { lastSec = sec; invalidate() }
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val now = java.util.Date()
        val look = Skins.look
        val ink = if (day) Color.parseColor("#14202E") else Color.WHITE
        val grey = if (day) Color.argb(170, 20, 32, 46) else Color.argb(165, 255, 255, 255)
        val tfc = Typeface.create("sans-serif-light", if (look.italic) Typeface.ITALIC else Typeface.NORMAL)
        val withDate = h >= 52f * resources.displayMetrics.density
        val timeH = if (withDate) h * 0.70f else h
        tp.typeface = tfc; tp.color = ink
        var size = timeH * 0.64f
        tp.textSize = size
        val timeStr = tf.format(now)
        val ap = if (is24) "" else af.format(now)
        var tw = tp.measureText(timeStr)
        val apGap = size * 0.12f
        var aw = if (is24) 0f else tp.measureText(ap) * 0.38f
        val total = tw + (if (is24) 0f else apGap + aw)
        if (total > w) { size *= w / total; tp.textSize = size; tw = tp.measureText(timeStr); aw = if (is24) 0f else tp.measureText(ap) * 0.38f }
        val base = timeH * 0.80f
        textW = tw + (if (is24) 0f else size * 0.12f + aw)
        val tx = if (alignRight) w - (tw + (if (is24) 0f else size * 0.12f + aw)) else 0f
        c.drawText(timeStr, tx, base, tp)
        if (!is24) {
            tp.textSize = size * 0.38f; tp.color = grey
            c.drawText(ap, tx + tw + size * 0.12f, base, tp)
        }
        if (withDate) {
            dp2.typeface = tfc; dp2.color = grey
            dp2.textSize = minOf(h * 0.26f, size * 0.45f)
            val ds = df.format(now)
            val dw = dp2.measureText(ds)
            if (dw > w) dp2.textSize = dp2.textSize * w / dw
            c.drawText(ds, if (alignRight) w - minOf(dw, w) else 0f, h * 0.96f, dp2)
        }
    }
}

/** One readout of the trip panel: an icon, a caption, the value and its unit. */
data class TripCell(val icon: Int, val label: String, val value: String, val unit: String = "", val tint: Int? = null)

/**
 * The trip readouts as a card: a title, then a grid ([cols] columns) of readouts, each with a small icon and caption
 * above a large value and a smaller unit. Double-tap resets the trip.
 */
class TripPanelView(ctx: Context) : View(ctx) {
    var day = false
    var cols = 2
    var title: String? = null
    var onReset: (() -> Unit)? = null
    var cornerDp = 10f                                // Layout 2's swipe cards all use 22 dp corners
    var l5 = false                                    // Layout 5: a row of recessed cells
        set(v) { if (field != v) { field = v; invalidate() } }
    var bevel = false                                 // Layout 3: a bevelled, raised edge like the media card
        set(v) { if (field != v) { field = v; invalidate() } }
    private var cells: List<TripCell> = emptyList()
    /** Layout 5: pages of cells (the trip, then the other statistics); the row slides up to the next page every five seconds, or on a tap. */
    var l5Pages: List<List<TripCell>> = emptyList()
        set(v) { if (v != field) { field = v; if (l5Page >= v.size) l5Page = 0; invalidate() } }
    private var l5Page = 0
    private var l5Prev = -1
    private var l5Start = 0L
    /** Layout 5: the sliding stops while this is on (the pause key at the left of the row); the cells can still be tapped to go to the next set. */
    var l5Paused = false
        set(v) { if (field != v) { field = v; invalidate() } }
    var onL5Pause: ((Boolean) -> Unit)? = null
    var onL5Edit: (() -> Unit)? = null
    private fun l5CtlW() = 30f * resources.displayMetrics.density
    private val l5Flip: Runnable = object : Runnable {
        override fun run() { if (l5 && !l5Paused && isShown && l5Pages.size > 1) l5Advance(); postDelayed(this, 5000L) }
    }
    private fun l5Advance() {
        l5Prev = l5Page; l5Page = (l5Page + 1) % l5Pages.size; l5Start = android.os.SystemClock.uptimeMillis(); postInvalidateOnAnimation()
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); removeCallbacks(l5Flip); postDelayed(l5Flip, 5000L) }
    override fun onDetachedFromWindow() { removeCallbacks(l5Flip); super.onDetachedFromWindow() }
    private fun l5DrawPage(c: Canvas, page: List<TripCell>) {
        if (page.isEmpty() || width <= 0) return
        val d = resources.displayMetrics.density; val gap = 6f * d; val n = page.size; val x0 = l5CtlW() + gap; val cw = (width - x0 - gap * (n - 1)) / n
        for ((i, cl) in page.withIndex()) L5Draw.cell(c, RectF(x0 + i * (cw + gap), 0f, x0 + i * (cw + gap) + cw, height - 2f * d), cl.label, cl.value, cl.unit, d, if (cl.label.lowercase().startsWith("regen")) Color.parseColor("#3FD29A") else Color.parseColor("#F1F4F7"))
    }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val glassMask = Paint().apply { xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN) }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.LEFT }
    private val rect = RectF()
    private val path = android.graphics.Path()
    private val light = Typeface.create("sans-serif-light", Typeface.NORMAL)
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val taps = android.view.GestureDetector(ctx, object : android.view.GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: android.view.MotionEvent) = true
        override fun onDoubleTap(e: android.view.MotionEvent): Boolean { if (l5 && l5Pages.isNotEmpty() && e.x < l5CtlW()) return true; onReset?.invoke(); return true }
        override fun onSingleTapUp(e: android.view.MotionEvent): Boolean {
            if (l5 && l5Pages.isNotEmpty() && e.x < l5CtlW()) {
                if (e.y < height / 2f) { l5Paused = !l5Paused; onL5Pause?.invoke(l5Paused) } else onL5Edit?.invoke()
                return true
            }
            return false
        }
        override fun onSingleTapConfirmed(e: android.view.MotionEvent): Boolean {
            if (l5 && l5Pages.isNotEmpty() && e.x < l5CtlW()) return true
            if (l5 && l5Pages.size > 1) { l5Advance(); removeCallbacks(l5Flip); postDelayed(l5Flip, 5000L) }
            return true
        }
    })

    fun setCells(list: List<TripCell>) { if (list != cells) { cells = list; invalidate() } }

    override fun onTouchEvent(e: android.view.MotionEvent): Boolean = taps.onTouchEvent(e)

    /** Text from x, shrunk to fit [maxW]; returns its width. */
    private fun put(s: String, size: Float, maxW: Float, tf: Typeface, color: Int, x: Float, y: Float, c: Canvas): Float {
        txt.typeface = tf; txt.color = color; txt.textSize = size
        val w = txt.measureText(s)
        if (w > maxW) txt.textSize = size * maxW / w
        c.drawText(s, x, y, txt)
        return minOf(w, maxW)
    }

    /** Small line icons drawn in a box of size [s] with its top left at ([x], [y]). */
    private fun icon(c: Canvas, kind: Int, x: Float, y: Float, s: Float, color: Int) {
        line.color = color; fill.color = color
        line.strokeWidth = maxOf(1.5f, s * 0.09f)
        val cx = x + s / 2; val cy = y + s / 2
        when (kind) {
            0 -> { // road
                c.drawLine(x + 0.26f * s, y + s, x + 0.42f * s, y, line)
                c.drawLine(x + 0.74f * s, y + s, x + 0.58f * s, y, line)
                c.drawLine(cx, y + 0.12f * s, cx, y + 0.30f * s, line)
                c.drawLine(cx, y + 0.46f * s, cx, y + 0.64f * s, line)
                c.drawLine(cx, y + 0.80f * s, cx, y + 0.96f * s, line)
            }
            1 -> { // clock
                c.drawCircle(cx, cy, 0.44f * s, line)
                c.drawLine(cx, cy, cx, cy - 0.26f * s, line)
                c.drawLine(cx, cy, cx + 0.20f * s, cy + 0.10f * s, line)
            }
            2 -> { // stopwatch
                c.drawCircle(cx, cy + 0.08f * s, 0.38f * s, line)
                c.drawLine(cx - 0.12f * s, y + 0.03f * s, cx + 0.12f * s, y + 0.03f * s, line)
                c.drawLine(cx, y + 0.03f * s, cx, y + 0.14f * s, line)
                c.drawLine(cx, cy + 0.08f * s, cx + 0.16f * s, cy - 0.08f * s, line)
            }
            3 -> { // speedometer
                rect.set(x + 0.04f * s, y + 0.10f * s, x + 0.96f * s, y + 1.02f * s)
                c.drawArc(rect, 160f, 220f, false, line)
                c.drawLine(cx, y + 0.56f * s, cx + 0.22f * s, y + 0.30f * s, line)
            }
            4 -> { // bolt
                path.reset()
                path.moveTo(x + 0.58f * s, y); path.lineTo(x + 0.20f * s, y + 0.56f * s); path.lineTo(x + 0.48f * s, y + 0.56f * s)
                path.lineTo(x + 0.40f * s, y + s); path.lineTo(x + 0.80f * s, y + 0.42f * s); path.lineTo(x + 0.52f * s, y + 0.42f * s); path.close()
                c.drawPath(path, fill)
            }
            5 -> { // leaf
                path.reset()
                path.moveTo(x + 0.14f * s, y + 0.86f * s)
                path.quadTo(x + 0.04f * s, y + 0.22f * s, x + 0.86f * s, y + 0.10f * s)
                path.quadTo(x + 0.96f * s, y + 0.76f * s, x + 0.14f * s, y + 0.86f * s)
                c.drawPath(path, line)
                c.drawLine(x + 0.14f * s, y + 0.86f * s, x + 0.56f * s, y + 0.44f * s, line)
            }
            7 -> { // regen: a circular arrow
                rect.set(x + 0.08f * s, y + 0.08f * s, x + 0.92f * s, y + 0.92f * s)
                c.drawArc(rect, 40f, 280f, false, line)
                path.reset()
                path.moveTo(x + 0.60f * s, y + 0.02f * s); path.lineTo(x + 0.92f * s, y + 0.30f * s); path.lineTo(x + 0.52f * s, y + 0.34f * s); path.close()
                c.drawPath(path, fill)
            }
            else -> { // car
                rect.set(x, y + 0.36f * s, x + s, y + 0.76f * s)
                c.drawRoundRect(rect, 0.12f * s, 0.12f * s, line)
                path.reset()
                path.moveTo(x + 0.20f * s, y + 0.36f * s); path.lineTo(x + 0.32f * s, y + 0.12f * s)
                path.lineTo(x + 0.68f * s, y + 0.12f * s); path.lineTo(x + 0.80f * s, y + 0.36f * s)
                c.drawPath(path, line)
                c.drawCircle(x + 0.26f * s, y + 0.80f * s, 0.10f * s, fill)
                c.drawCircle(x + 0.74f * s, y + 0.80f * s, 0.10f * s, fill)
            }
        }
    }

    /** Layout 1 lets this card be stretched to any width and height without moving its neighbours: the view keeps its layout box and is scaled by
     *  ([vsx], [vsy]), and the card draws itself at the stretched size with the opposite scale, so nothing is distorted. */
    var vsx = 1f
    var vsy = 1f
    /** When stretched, the card shows as many of its figures as fit (up to six) and picks the number of columns itself. */
    var autoFit = false

    private fun pick(w: Float, h: Float, d: Float): Pair<List<TripCell>, Int> {
        val all = cells
        val titleRes = if (title != null) 24f * d else 0f
        for (n in listOf(6, 4)) {
            if (n > all.size) continue
            for (cc in if (n == 6) listOf(6, 3, 2) else listOf(4, 2)) {
                val rr = (n + cc - 1) / cc
                if (w / cc >= 108f * d && (h - titleRes) / rr >= 50f * d) return all.take(n) to cc
            }
        }
        return all.take(4) to (if (w / 4 >= 80f * d) 4 else 2)
    }

    private fun l5KeyRect(top: Boolean): RectF {
        val d = resources.displayMetrics.density; val h = height.toFloat(); val w = l5CtlW()
        return if (top) RectF(0f, 0f, w, h / 2f - 2f * d) else RectF(0f, h / 2f + 1f * d, w, h - 2f * d)
    }
    /** The two small keys at the left of Layout 5's row: pause / play the sliding, and choose the statistics. */
    private fun l5DrawKeys(c: Canvas) {
        val d = resources.displayMetrics.density
        for (top in listOf(true, false)) {
            val r = l5KeyRect(top)
            fill.shader = null; fill.color = Color.parseColor("#2C333B"); c.drawRoundRect(r, 8f * d, 8f * d, fill)
            line.color = Color.parseColor("#4B5560"); line.strokeWidth = 1f * d; c.drawRoundRect(r, 8f * d, 8f * d, line)
            val cx = r.centerX(); val cy = r.centerY(); val u = minOf(r.width(), r.height()) * 0.26f
            val on = Color.parseColor("#F1F4F7"); val amber = Color.parseColor("#FFB020")
            if (top) {
                if (l5Paused) {      // stopped: a play triangle in amber
                    fill.color = amber; path.reset(); path.moveTo(cx - u * 0.7f, cy - u); path.lineTo(cx + u * 1.0f, cy); path.lineTo(cx - u * 0.7f, cy + u); path.close(); c.drawPath(path, fill)
                } else {             // sliding: two bars
                    fill.color = on; c.drawRoundRect(RectF(cx - u * 0.9f, cy - u, cx - u * 0.25f, cy + u), 1.5f * d, 1.5f * d, fill); c.drawRoundRect(RectF(cx + u * 0.25f, cy - u, cx + u * 0.9f, cy + u), 1.5f * d, 1.5f * d, fill)
                }
            } else {                 // choose the statistics: three lines
                line.color = on; line.strokeWidth = 2f * d
                for (k in -1..1) c.drawLine(cx - u, cy + k * u * 0.8f, cx + u, cy + k * u * 0.8f, line)
                line.strokeWidth = 1f * d
            }
        }
    }

    override fun onDraw(c: Canvas) {
        if (l5 && l5Pages.isNotEmpty()) {
            val h = height.toFloat()
            val raw = if (l5Prev >= 0) ((android.os.SystemClock.uptimeMillis() - l5Start) / 450f).coerceIn(0f, 1f) else 1f
            val t = raw * raw * (3f - 2f * raw)
            c.save(); c.clipRect(0f, 0f, width.toFloat(), h)
            if (raw < 1f && l5Prev in l5Pages.indices) {
                c.save(); c.translate(0f, -h * t); l5DrawPage(c, l5Pages[l5Prev]); c.restore()
                c.save(); c.translate(0f, h * (1f - t)); l5DrawPage(c, l5Pages[l5Page.coerceIn(0, l5Pages.size - 1)]); c.restore()
                postInvalidateOnAnimation()
            } else l5DrawPage(c, l5Pages[l5Page.coerceIn(0, l5Pages.size - 1)])
            c.restore()
            l5DrawKeys(c)
            return
        }
        if (l5) {
            if (cells.isEmpty() || width <= 0) return
            val d = resources.displayMetrics.density; val gap = 6f * d; val n = cells.size; val cw = (width - gap * (n - 1)) / n
            for ((i, cl) in cells.withIndex()) L5Draw.cell(c, RectF(i * (cw + gap), 0f, i * (cw + gap) + cw, height - 2f * d), cl.label, cl.value, cl.unit, d, if (cl.label.lowercase().startsWith("regen")) Color.parseColor("#3FD29A") else Color.parseColor("#F1F4F7"))
            return
        }
        val kx = if (vsx > 0.05f) vsx else 1f; val ky = if (vsy > 0.05f) vsy else 1f
        if (kx == 1f && ky == 1f) { drawCard(c, width.toFloat(), height.toFloat()); return }
        c.save(); c.scale(1f / kx, 1f / ky)
        drawCard(c, width * kx, height * ky)
        c.restore()
    }

    private fun drawCard(c: Canvas, w: Float, h: Float) {
        if (w <= 0f || h <= 0f || cells.isEmpty()) return
        val d = resources.displayMetrics.density
        val picked = if (autoFit) pick(w, h, d) else null
        val cells = picked?.first ?: this.cells
        val cols = picked?.second ?: this.cols
        val look = Skins.look
        val accent = if (day) look.accentDay else look.accent
        val ink = if (day) Color.parseColor("#14202E") else Color.WHITE
        val grey = if (day) Color.argb(160, 20, 32, 46) else Color.argb(160, 255, 255, 255)
        val rows = (cells.size + cols - 1) / cols
        // the card
        val rad = cornerDp * d
        fill.color = if (day) Color.argb(170, (Color.red(accent) * 0.4f + 255 * 0.6f).toInt(), (Color.green(accent) * 0.4f + 255 * 0.6f).toInt(), (Color.blue(accent) * 0.4f + 255 * 0.6f).toInt()) else Color.argb(100, 8, 14, 34)   // Day mode: tinted with the skin colour
        rect.set(1f, 1f, w - 1f, h - 1f)
        c.drawRoundRect(rect, rad, rad, fill)
        if (bevel) {
            // deep glass pane: a hairline edge, and a lit inner lip (light inside the top and left, shade inside the bottom and right)
            val lip = 6f * d
            val inner = RectF(1.5f * d, 1.5f * d, w - 1.5f * d, h - 1.5f * d)
            val cp = android.graphics.Path(); cp.addRoundRect(inner, rad, rad, android.graphics.Path.Direction.CW)
            val sv = c.save(); c.clipPath(cp)
            fun lipEdge(x0: Float, y0: Float, x1: Float, y1: Float, col: Int, r: RectF) {
                fill.shader = LinearGradient(x0, y0, x1, y1, col, col and 0x00FFFFFF, Shader.TileMode.CLAMP); c.drawRect(r, fill); fill.shader = null
            }
            lipEdge(0f, inner.top, 0f, inner.top + lip, Color.argb(72, 255, 255, 255), RectF(inner.left, inner.top, inner.right, inner.top + lip))
            lipEdge(inner.left, 0f, inner.left + lip, 0f, Color.argb(26, 255, 255, 255), RectF(inner.left, inner.top, inner.left + lip, inner.bottom))
            lipEdge(0f, inner.bottom, 0f, inner.bottom - lip, Color.argb(77, 0, 25, 60), RectF(inner.left, inner.bottom - lip, inner.right, inner.bottom))
            lipEdge(inner.right, 0f, inner.right - lip, 0f, Color.argb(36, 0, 25, 60), RectF(inner.right - lip, inner.top, inner.right, inner.bottom))
            c.restoreToCount(sv)
            line.strokeWidth = 1.5f * d
            line.shader = LinearGradient(0f, 0f, w, h, intArrayOf(Color.argb(230, 255, 255, 255), Color.argb(56, 255, 255, 255), Color.argb(77, 255, 255, 255)), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
            c.drawRoundRect(RectF(0.75f * d + 0.5f, 0.75f * d + 0.5f, w - 0.75f * d - 0.5f, h - 0.75f * d - 0.5f), rad, rad, line)
            line.shader = null
        } else {
            line.color = Color.argb(if (day) 120 else 130, Color.red(accent), Color.green(accent), Color.blue(accent))
            line.strokeWidth = 1.5f * d
            c.drawRoundRect(rect, rad, rad, line)
        }
        // title
        val titleH = if (title != null) minOf(h * 0.20f, 24f * d) else 0f
        val padX = w * 0.045f
        title?.let {
            txt.typeface = medium; txt.textSize = titleH * 0.66f
            val tw = minOf(txt.measureText(it), w - 2 * padX)
            put(it, titleH * 0.66f, w - 2 * padX, medium, ink, (w - tw) / 2f, titleH * 0.86f, c)
        }
        val cw = w / cols
        val ch = (h - titleH - 4f) / rows
        val div = if (day) Color.argb(40, 20, 32, 46) else Color.argb(50, 255, 255, 255)
        line.color = div; line.strokeWidth = 1f
        for (k in 1 until cols) c.drawLine(cw * k, titleH + ch * 0.10f, cw * k, h - ch * 0.10f, line)
        for (r in 1 until rows) c.drawLine(w * 0.04f, titleH + ch * r, w * 0.96f, titleH + ch * r, line)
        // one label size and one value size for every cell: the largest that lets the longest of each fit
        val inner = cw * 0.84f
        val isz = minOf(ch * 0.30f, 22f * d)
        var ls = isz * 0.66f
        for (cell in cells) {
            txt.typeface = light; txt.textSize = ls
            val lw = txt.measureText(cell.label.uppercase())
            val room = inner - isz * 1.4f
            if (lw > room) ls *= room / lw
        }
        var vs = ch * 0.40f
        for (cell in cells) {
            txt.typeface = medium; txt.textSize = vs
            val vw = txt.measureText(cell.value)
            txt.typeface = light; txt.textSize = vs * 0.48f
            val uw = if (cell.unit.isEmpty()) 0f else txt.measureText(cell.unit)
            val total = vw + (if (cell.unit.isEmpty()) 0f else vs * 0.14f) + uw
            if (total > inner) vs *= inner / total
        }
        for ((i, cell) in cells.withIndex()) {
            val r = i / cols
            val k = i % cols
            val mid = cw * k + cw / 2f
            val top = titleH + ch * r
            // icon and caption, left aligned
            txt.typeface = light; txt.textSize = ls
            val lw = txt.measureText(cell.label.uppercase())
            val gw = isz * 1.35f + lw
            val lx = cw * k + cw * 0.10f   // icons line up on the left of every cell
            icon(c, cell.icon, lx, top + ch * 0.10f, isz, cell.tint ?: accent)
            put(cell.label.uppercase(), ls, 1e6f, light, grey, lx + isz * 1.35f, top + ch * 0.10f + isz * 0.78f, c)
            // value and unit, centred together
            val base = top + ch * 0.90f
            txt.typeface = medium; txt.textSize = vs
            val vw2 = txt.measureText(cell.value)
            txt.typeface = light; txt.textSize = vs * 0.48f
            val uw2 = if (cell.unit.isEmpty()) 0f else txt.measureText(cell.unit)
            val g2 = if (cell.unit.isEmpty()) 0f else vs * 0.14f
            val vx = mid - (vw2 + g2 + uw2) / 2f
            txt.typeface = medium; txt.textSize = vs; txt.color = ink
            c.drawText(cell.value, vx, base, txt)
            if (cell.unit.isNotEmpty()) {
                txt.typeface = light; txt.textSize = vs * 0.48f; txt.color = grey
                c.drawText(cell.unit, vx + vw2 + g2, base, txt)
            }
        }
    }
}

/** A speed limit sign: a US/Canada rectangle, or a Euro/UK round sign with a red ring. */
class SpeedSignView(ctx: Context) : View(ctx) {
    var number = ""
    var euro = false
    var metric = true      // Canada says MAXIMUM (km/h); the US says SPEED LIMIT (mph)
    var glass = false      // Layout 3: the same glossy glass look as the drive-mode buttons
        set(v) { if (field != v) { field = v; invalidate() } }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    private fun fitText(c: Canvas, s: String, cx: Float, base: Float, size: Float, maxW: Float, tf: Typeface) {
        p.style = Paint.Style.FILL; p.textAlign = Paint.Align.CENTER; p.typeface = tf; p.color = Color.BLACK
        p.textSize = size
        val w = p.measureText(s)
        if (w > maxW) p.textSize = size * maxW / w
        if (glass) p.shader = LinearGradient(0f, base - p.textSize, 0f, base, Color.parseColor("#454B55"), Color.BLACK, Shader.TileMode.CLAMP)
        c.drawText(s, cx, base, p)
        p.shader = null
    }

    /** The glass look: a soft shadow, a graded face, a pale rim and a gloss across the top half. [oval] draws the round (EU) sign. */
    private fun glassSign(c: Canvas, w: Float, h: Float) {
        val bold = Typeface.create("sans-serif", Typeface.BOLD)
        val cond = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        val faceH = h * 0.95f
        if (euro) {
            val d = minOf(w, faceH)
            val cx = w / 2; val cy = d / 2
            p.style = Paint.Style.FILL
            for (i in 0..2) { p.color = Color.argb(34, 0, 0, 0); c.drawCircle(cx, cy + d * (0.012f + 0.012f * i), d / 2, p) }
            p.color = Color.WHITE      // (a gradient is drawn at the paint's own alpha: back to fully opaque)
            p.shader = RadialGradient(cx, cy - d * 0.25f, d * 0.95f, Color.WHITE, Color.parseColor("#B4BDCA"), Shader.TileMode.CLAMP)
            c.drawCircle(cx, cy, d / 2, p); p.shader = null
            val rw = d * 0.13f
            p.style = Paint.Style.STROKE; p.strokeWidth = rw; p.color = Color.WHITE
            p.shader = LinearGradient(0f, cy - d / 2, 0f, cy + d / 2, intArrayOf(Color.parseColor("#FF6A72"), Color.parseColor("#D8202A"), Color.parseColor("#9A1018")), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
            c.drawCircle(cx, cy, d / 2 - rw / 2, p); p.shader = null
            p.strokeWidth = d * 0.012f; p.color = Color.argb(205, 255, 224, 226)
            c.drawCircle(cx, cy, d / 2 - d * 0.006f, p)
            p.style = Paint.Style.FILL
            rect.set(cx - d * 0.38f, cy - d * 0.46f, cx + d * 0.38f, cy - d * 0.04f)
            p.color = Color.WHITE
            p.shader = LinearGradient(0f, rect.top, 0f, rect.bottom, Color.argb(190, 255, 255, 255), Color.argb(6, 255, 255, 255), Shader.TileMode.CLAMP)
            c.drawOval(rect, p); p.shader = null
            val size = if (number.length >= 3) d * 0.34f else d * 0.46f
            fitText(c, number, cx, cy + size * 0.35f, size, d * 0.66f, cond)
        } else {
            val sw = faceH * 0.80f
            val x0 = (w - sw) / 2
            val r = sw * 0.12f
            p.style = Paint.Style.FILL
            for (i in 0..2) { rect.set(x0, h * (0.012f + 0.012f * i), x0 + sw, faceH + h * (0.012f + 0.012f * i)); p.color = Color.argb(34, 0, 0, 0); c.drawRoundRect(rect, r, r, p) }
            rect.set(x0, 0f, x0 + sw, faceH)
            p.color = Color.WHITE      // (a gradient is drawn at the paint's own alpha: back to fully opaque)
            p.shader = LinearGradient(0f, 0f, 0f, faceH, Color.WHITE, Color.parseColor("#AEB8C6"), Shader.TileMode.CLAMP)
            c.drawRoundRect(rect, r, r, p); p.shader = null
            p.style = Paint.Style.STROKE; p.strokeWidth = sw * 0.014f; p.color = Color.argb(230, 220, 230, 245)
            rect.set(x0 + sw * 0.007f, sw * 0.007f, x0 + sw - sw * 0.007f, faceH - sw * 0.007f)
            c.drawRoundRect(rect, r, r, p)
            p.style = Paint.Style.FILL
            rect.set(x0 + sw * 0.05f, faceH * 0.02f, x0 + sw * 0.95f, faceH * 0.47f)
            p.color = Color.WHITE
            p.shader = LinearGradient(0f, rect.top, 0f, rect.bottom, Color.argb(165, 255, 255, 255), Color.argb(10, 255, 255, 255), Shader.TileMode.CLAMP)
            c.drawRoundRect(rect, r * 0.9f, r * 0.9f, p); p.shader = null
            p.style = Paint.Style.STROKE; p.strokeWidth = sw * 0.055f
            p.color = Color.WHITE
            p.shader = LinearGradient(0f, 0f, 0f, faceH, Color.parseColor("#454B55"), Color.BLACK, Shader.TileMode.CLAMP)
            rect.set(x0 + sw * 0.07f, faceH * 0.05f, x0 + sw * 0.93f, faceH * 0.95f)
            c.drawRoundRect(rect, sw * 0.08f, sw * 0.08f, p); p.shader = null
            val cx = w / 2
            if (metric) {
                fitText(c, "MAXIMUM", cx, faceH * 0.27f, faceH * 0.13f, sw * 0.64f, bold)
            } else {
                fitText(c, "SPEED", cx, faceH * 0.25f, faceH * 0.15f, sw * 0.78f, bold)
                fitText(c, "LIMIT", cx, faceH * 0.40f, faceH * 0.15f, sw * 0.78f, bold)
            }
            fitText(c, number, cx, faceH * 0.84f, faceH * 0.38f, sw * 0.78f, bold)
        }
    }

    override fun onDraw(c: Canvas) {
        if (number.isEmpty()) return
        val w = width.toFloat()
        val h = height.toFloat()
        if (glass) { glassSign(c, w, h); return }
        val bold = Typeface.create("sans-serif", Typeface.BOLD)
        val cond = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        if (euro) {
            val d = minOf(w, h)
            val cx = w / 2
            val cy = h / 2
            p.style = Paint.Style.FILL; p.color = Color.WHITE
            c.drawCircle(cx, cy, d / 2, p)
            p.style = Paint.Style.STROKE; p.color = Color.parseColor("#D8202A"); p.strokeWidth = d * 0.13f
            c.drawCircle(cx, cy, d / 2 - d * 0.065f, p)
            val size = if (number.length >= 3) d * 0.34f else d * 0.46f
            fitText(c, number, cx, cy + size * 0.35f, size, d * 0.66f, cond)
        } else {
            val sw = h * 0.80f
            val x0 = (w - sw) / 2
            p.style = Paint.Style.FILL; p.color = Color.WHITE
            rect.set(x0, 0f, x0 + sw, h)
            c.drawRoundRect(rect, sw * 0.12f, sw * 0.12f, p)
            p.style = Paint.Style.STROKE; p.color = Color.BLACK; p.strokeWidth = sw * 0.05f
            rect.set(x0 + sw * 0.07f, h * 0.05f, x0 + sw * 0.93f, h * 0.95f)
            c.drawRoundRect(rect, sw * 0.08f, sw * 0.08f, p)
            val cx = w / 2
            if (metric) {
                fitText(c, "MAXIMUM", cx, h * 0.27f, h * 0.13f, sw * 0.64f, bold)
            } else {
                fitText(c, "SPEED", cx, h * 0.25f, h * 0.15f, sw * 0.78f, bold)
                fitText(c, "LIMIT", cx, h * 0.40f, h * 0.15f, sw * 0.78f, bold)
            }
            fitText(c, number, cx, h * 0.84f, h * 0.38f, sw * 0.78f, bold)
        }
    }
}

/** TEMPORARY charging test window: what the car says about charging, in plain lines. */
class ChargeTestView(ctx: Context) : DragView(ctx) {
    var lines: List<String> = emptyList()
    var pick = 0                       // the level chosen with the - and + buttons (0 = not chosen yet)
    var msg = ""
    var onSend: ((Int) -> String)? = null
    var onClose: (() -> Unit)? = null
    private var armedAt = 0L
    private var hit = 0
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    // button rows, as fractions of the window: minus, plus, set
    private fun box(i: Int): RectF {
        val w = width.toFloat(); val h = height.toFloat()
        if (i == 4) return RectF(w - 0.125f * h, 0.015f * h, w - 0.015f * h, 0.125f * h)          // the close button, top right
        val (a, b) = when (i) { 1 -> 0.03f to 0.15f; 2 -> 0.43f to 0.55f; else -> 0.58f to 0.76f }
        return RectF(a * w, 0.83f * h, b * w, 0.97f * h)
    }
    private fun hitTest(x: Float, y: Float): Int { for (i in 1..4) if (box(i).contains(x, y)) return i; return 0 }

    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> { hit = hitTest(e.x, e.y); if (hit != 0) { parent?.requestDisallowInterceptTouchEvent(true); return true } }
            android.view.MotionEvent.ACTION_UP -> if (hit != 0) {
                val same = hitTest(e.x, e.y) == hit; val which = hit; hit = 0
                if (same) press(which)
                return true
            }
            android.view.MotionEvent.ACTION_CANCEL -> if (hit != 0) { hit = 0; return true }
            else -> if (hit != 0) return true
        }
        return super.onTouchEvent(e)
    }

    private fun press(which: Int) {
        when (which) {
            4 -> { onClose?.invoke(); return }
            1 -> { pick = if (pick == 0) 80 else (pick - 5).coerceAtLeast(50); armedAt = 0L; msg = "" }
            2 -> { pick = if (pick == 0) 80 else (pick + 5).coerceAtMost(100); armedAt = 0L; msg = "" }
            else -> {
                if (pick == 0) { msg = "Choose a level first" }
                else if (android.os.SystemClock.uptimeMillis() - armedAt < 3000L) { armedAt = 0L; msg = onSend?.invoke(pick) ?: "not ready" }
                else { armedAt = android.os.SystemClock.uptimeMillis(); msg = "Press SET again within 3 s to send $pick %"; postDelayed({ armedAt = 0L; invalidate() }, 3100) }
            }
        }
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        p.style = Paint.Style.FILL; p.color = Color.argb(240, 14, 30, 46)
        rect.set(0f, 0f, w, h); c.drawRoundRect(rect, h * 0.05f, h * 0.05f, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = h * 0.008f; p.color = Color.parseColor("#6EC6FF")
        rect.set(h * 0.005f, h * 0.005f, w - h * 0.005f, h - h * 0.005f); c.drawRoundRect(rect, h * 0.05f, h * 0.05f, p)
        p.strokeWidth = h * 0.012f; p.color = Color.argb(150, 255, 255, 255)
        c.drawLine(w - h * 0.06f, h - h * 0.02f, w - h * 0.02f, h - h * 0.06f, p); c.drawLine(w - h * 0.035f, h - h * 0.02f, w - h * 0.02f, h - h * 0.035f, p)
        p.style = Paint.Style.FILL; p.typeface = Typeface.MONOSPACE; p.textAlign = Paint.Align.LEFT
        val n = lines.size.coerceAtLeast(1)
        val lh = h * 0.72f / (n + 0.5f)
        var size = lh * 0.78f
        p.textSize = size
        val longest = lines.maxOfOrNull { p.measureText(it) } ?: 1f
        val maxW = w - h * 0.08f
        if (longest > maxW) { size *= maxW / longest; p.textSize = size }
        var y = h * 0.03f + lh
        for ((i, l) in lines.withIndex()) { p.color = if (i == 0) Color.parseColor("#6EC6FF") else Color.WHITE; p.typeface = if (i == 0) Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) else Typeface.MONOSPACE; c.drawText(l, h * 0.04f, y, p); y += lh }
        // message line, then the cut-off level chooser
        p.typeface = Typeface.MONOSPACE; p.color = Color.parseColor("#FFB020"); p.textSize = size * 0.9f
        val mt = if (msg.length > 0) msg else "cut-off level for the car (50-100 %)"
        if (p.measureText(mt) > maxW) p.textSize = p.textSize * maxW / p.measureText(mt)
        c.drawText(mt, h * 0.04f, h * 0.80f, p)
        val armed = android.os.SystemClock.uptimeMillis() - armedAt < 3000L
        p.textAlign = Paint.Align.CENTER
        for (i in 1..3) {
            val r = box(i)
            p.style = Paint.Style.FILL; p.color = if (i == 3 && armed) Color.parseColor("#FFB020") else Color.argb(255, 30, 56, 80)
            c.drawRoundRect(r, r.height() * 0.3f, r.height() * 0.3f, p)
            p.color = if (i == 3 && armed) Color.BLACK else Color.WHITE; p.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD); p.textSize = r.height() * 0.55f
            c.drawText(when (i) { 1 -> "-5"; 2 -> "+5"; else -> if (armed) "SURE?" else "SET" }, r.centerX(), r.centerY() + p.textSize * 0.35f, p)
        }
        // close button: a round button with a cross
        val cb = box(4)
        p.style = Paint.Style.FILL; p.color = Color.argb(255, 30, 56, 80); c.drawCircle(cb.centerX(), cb.centerY(), cb.width() / 2f, p)
        p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND; p.strokeWidth = cb.width() * 0.09f; p.color = Color.WHITE
        val d = cb.width() * 0.22f
        c.drawLine(cb.centerX() - d, cb.centerY() - d, cb.centerX() + d, cb.centerY() + d, p); c.drawLine(cb.centerX() - d, cb.centerY() + d, cb.centerX() + d, cb.centerY() - d, p)
        p.style = Paint.Style.FILL; p.strokeCap = Paint.Cap.BUTT
        p.color = Color.WHITE; p.textSize = box(1).height() * 0.7f
        c.drawText(if (pick == 0) "--" else "$pick %", w * 0.29f, box(1).centerY() + p.textSize * 0.35f, p)
    }
}
