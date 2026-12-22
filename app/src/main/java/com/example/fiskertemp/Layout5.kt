package com.example.fiskertemp

import android.content.Context
import android.graphics.*
import android.view.View

/**
 * Layout 5: a gunmetal dashboard of separate plates. It is Layout 3 underneath (the same gauge, road, trip, media and climate cards,
 * the same moving and resizing); this view sits behind them and draws the skeuomorphic chrome: a recessed status bar along the top,
 * a raised brushed plate with a striped label behind every card (following the card wherever it is moved or resized), and a recessed
 * strip behind the buttons at the bottom.
 */
class Layout5Chrome(ctx: Context) : View(ctx) {
    class Plate(val v: View, val title: String, val tag: String?)
    /** What the status bar along the top shows. */
    class Status(val mode: String?, val ready: Boolean, val gear: Int, val adasOn: Boolean, val clock: String, val ampm: String, val heading: String?, val outside: String? = null)
    var status: () -> Status? = { null }
    /** Where the real ADAS button sits (window pixels relative to this view), so the bar can put its recessed box behind it; null = none. */
    var adasBox: () -> RectF? = { null }

    /** The cards to put a plate behind, in any order; asked for on every frame, so it must be cheap. */
    var plates: () -> List<Plate> = { emptyList() }
    var accent: Int = Color.parseColor("#F5A623")
    var barH = 46          // dp, the status bar along the top
    var stripH = 66        // dp, the recessed strip along the bottom
    var showBar = true
    /** S26 test look: on a screen narrower than the 540 dp the bar is designed for, the whole bar is drawn smaller so its parts do not overlap. */
    var narrowFit = false
    var showStrip = true
    var showLabels = false      // the raised striped label strips over the windows (off: the windows sit directly in the metal)
    /** Extra windows that are not a view (boxes in window pixels), e.g. the one between the gauge and the road. */
    var extras: () -> List<RectF> = { emptyList() }

    private val d = ctx.resources.displayMetrics.density
    private fun dp(x: Float) = x * d
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val condTf = arrayOf(Typeface.create("sans-serif-condensed", Typeface.NORMAL), Typeface.create("sans-serif-condensed", Typeface.BOLD), Typeface.create("sans-serif-condensed", Typeface.ITALIC), Typeface.create("sans-serif-condensed", Typeface.BOLD_ITALIC))
    private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD_ITALIC); letterSpacing = 0.05f }
    private val rects = ArrayList<RectF>()
    private var sig = 0L
    private val loc = IntArray(2)

    init { setWillNotDraw(false) }

    // cards move by translation while being dragged: redraw whenever any plate's box (or the size of this view) changed. Only while this layout is
    // showing (the window's frame callback runs for every layout), and at most about 16 times a second.
    private var lastCheck = 0L
    private val pre = android.view.ViewTreeObserver.OnPreDrawListener {
        if (isShown) {
            val now = android.os.SystemClock.uptimeMillis()
            if (now - lastCheck >= 60L) {
                lastCheck = now
                val s = signature()
                if (s != sig) { sig = s; invalidate() }
            }
        }
        true
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); viewTreeObserver.addOnPreDrawListener(pre) }
    override fun onDetachedFromWindow() { viewTreeObserver.removeOnPreDrawListener(pre); super.onDetachedFromWindow() }

    private fun signature(): Long {
        var h = 17L
        getLocationInWindow(loc); val ox = loc[0]; val oy = loc[1]
        for (pl in plates()) {
            val v = pl.v
            if (!v.isShown || v.width <= 0 || v.height <= 0) continue
            v.getLocationInWindow(loc)
            h = h * 31 + (loc[0] - ox); h = h * 31 + (loc[1] - oy)
            h = h * 31 + (v.width * v.scaleX).toInt(); h = h * 31 + (v.height * v.scaleY).toInt()
        }
        status()?.let { st -> h = h * 31 + (st.mode?.hashCode() ?: 0); h = h * 31 + (if (st.ready) 1 else 0); h = h * 31 + st.gear; h = h * 31 + (if (st.adasOn) 1 else 0); h = h * 31 + st.clock.hashCode(); h = h * 31 + st.ampm.hashCode(); h = h * 31 + (st.heading?.hashCode() ?: 0); h = h * 31 + (st.outside?.hashCode() ?: 0) }      // the bar's own readings: a gear change has to repaint it
        for (r in extras()) { h = h * 31 + r.left.toInt(); h = h * 31 + r.top.toInt(); h = h * 31 + r.width().toInt(); h = h * 31 + r.height().toInt() }
        return h * 31 + width * 7 + height + (if (showBar) 1 else 0) + (if (showStrip) 2 else 0)
    }

    private fun brushed(c: Canvas, r: RectF, rad: Float, top: Int, bottom: Int) {
        p.style = Paint.Style.FILL; p.shader = LinearGradient(0f, r.top, 0f, r.bottom, top, bottom, Shader.TileMode.CLAMP)
        c.drawRoundRect(r, rad, rad, p); p.shader = null
    }

    /** A card's window: cut into the metal. A dark inset with a shadow along the top and left edges and a light bevel along the bottom and right. */
    private fun window(c: Canvas, r: RectF, rad: Float) {
        p.style = Paint.Style.FILL; p.shader = null
        p.color = Color.argb(150, 255, 255, 255); c.drawRoundRect(RectF(r.left, r.top + dp(1.5f), r.right, r.bottom + dp(1.5f)), rad, rad, p)      // the lit lower lip
        p.shader = LinearGradient(0f, r.top, 0f, r.bottom, Color.parseColor("#171A1E"), Color.parseColor("#20252A"), Shader.TileMode.CLAMP)
        c.drawRoundRect(r, rad, rad, p); p.shader = null
        c.save(); c.clipPath(Path().apply { addRoundRect(r, rad, rad, Path.Direction.CW) })
        p.shader = LinearGradient(0f, r.top, 0f, r.top + dp(14f), Color.argb(200, 0, 0, 0), Color.TRANSPARENT, Shader.TileMode.CLAMP); c.drawRect(r.left, r.top, r.right, r.top + dp(14f), p)
        p.shader = LinearGradient(r.left, 0f, r.left + dp(10f), 0f, Color.argb(150, 0, 0, 0), Color.TRANSPARENT, Shader.TileMode.CLAMP); c.drawRect(r.left, r.top, r.left + dp(10f), r.bottom, p)
        p.shader = null; c.restore()
        p.style = Paint.Style.STROKE; p.strokeWidth = dp(1.2f); p.color = Color.argb(210, 0, 0, 0); c.drawRoundRect(r, rad, rad, p)
    }

    private fun raised(c: Canvas, r: RectF, rad: Float) {
        p.style = Paint.Style.FILL; p.color = Color.argb(110, 0, 0, 0)
        c.drawRoundRect(RectF(r.left, r.top + dp(3f), r.right, r.bottom + dp(4f)), rad, rad, p)
        brushed(c, r, rad, Color.parseColor("#3A424C"), Color.parseColor("#2C333B"))
        p.style = Paint.Style.STROKE; p.strokeWidth = dp(1f); p.color = Color.parseColor("#4B5560")
        c.drawRoundRect(r, rad, rad, p)
        p.color = Color.argb(34, 255, 255, 255)
        c.drawLine(r.left + rad, r.top + dp(1.5f), r.right - rad, r.top + dp(1.5f), p)
    }

    private fun recessed(c: Canvas, r: RectF, rad: Float) {
        p.style = Paint.Style.FILL; p.color = Color.parseColor("#1B1F24")
        c.drawRoundRect(r, rad, rad, p)
        // the inner shadow: dark along the top edge and fading down, a light line under the lower edge
        p.shader = LinearGradient(0f, r.top, 0f, r.top + dp(10f), Color.argb(190, 0, 0, 0), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        c.save(); c.clipRect(r.left, r.top, r.right, r.top + dp(10f)); c.drawRoundRect(r, rad, rad, p); c.restore(); p.shader = null
        p.style = Paint.Style.STROKE; p.strokeWidth = dp(1f); p.color = Color.argb(46, 255, 255, 255)
        c.drawLine(r.left + rad, r.bottom + dp(1f), r.right - rad, r.bottom + dp(1f), p)
    }

    /** The striped label strip over a plate's top edge: dark metal stripes, the title in italic capitals, an amber tag with a slanted edge. */
    private fun label(c: Canvas, r: RectF, title: String, tag: String?, h: Float) {
        val top = r.top; val bot = r.top + h
        c.save()
        p.style = Paint.Style.FILL; p.color = Color.argb(120, 0, 0, 0); c.drawRoundRect(RectF(r.left, top + dp(2f), r.right, bot + dp(3f)), dp(8f), dp(8f), p)
        c.clipPath(Path().apply { addRoundRect(RectF(r.left, top, r.right, bot), dp(8f), dp(8f), Path.Direction.CW) })
        p.style = Paint.Style.FILL
        p.shader = LinearGradient(r.left, 0f, r.right, 0f, Color.parseColor("#56606C"), Color.parseColor("#2F363E"), Shader.TileMode.CLAMP)
        c.drawRect(r.left, top, r.right, bot, p); p.shader = null
        p.color = Color.argb(40, 0, 0, 0); p.strokeWidth = dp(2f); p.style = Paint.Style.STROKE
        var x = r.left - h; while (x < r.right) { c.drawLine(x, bot, x + h, top, p); x += dp(7f) }      // the stripes
        c.restore()
        tp.textSize = h * 0.66f; tp.color = Color.parseColor("#EEF1F4"); tp.textAlign = Paint.Align.LEFT
        val ty = top + h * 0.5f - (tp.descent() + tp.ascent()) / 2f
        c.drawText(title.uppercase(), r.left + dp(14f), ty, tp)
        if (tag != null) {
            tp.textSize = h * 0.58f
            val tw = tp.measureText(tag) + dp(26f)
            val path = Path().apply { moveTo(r.right - tw + dp(10f), top + dp(3f)); lineTo(r.right - dp(8f), top + dp(3f)); lineTo(r.right - dp(8f), bot - dp(3f)); lineTo(r.right - tw, bot - dp(3f)); close() }
            p.style = Paint.Style.FILL; p.color = accent; c.drawPath(path, p)
            tp.color = Color.parseColor("#1B1F24"); tp.textAlign = Paint.Align.RIGHT
            c.drawText(tag, r.right - dp(16f), ty, tp)
        }
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f) return
        // the brushed gunmetal ground
        p.style = Paint.Style.FILL
        p.shader = LinearGradient(0f, 0f, 0f, h, Color.parseColor("#454D56"), Color.parseColor("#353C43"), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, p); p.shader = null
        p.color = Color.argb(14, 255, 255, 255); p.strokeWidth = 1f
        var x = 0f; while (x < w) { c.drawLine(x, 0f, x, h, p); x += dp(3f) }
        if (showBar) { recessed(c, RectF(dp(6f), dp(3f), w - dp(6f), dp(3f + barH)), dp(14f)); status()?.let { drawStatus(c, w, it) } }
        if (showStrip) recessed(c, RectF(dp(6f), h - dp(stripH.toFloat()), w - dp(6f), h - dp(6f)), dp(20f))
        getLocationInWindow(loc); val ox = loc[0]; val oy = loc[1]
        val list = plates().filter { it.v.isShown && it.v.width > 0 && it.v.height > 0 }
        rects.clear()
        for (pl in list) {
            val v = pl.v; v.getLocationInWindow(loc)
            val l = (loc[0] - ox).toFloat(); val t = (loc[1] - oy).toFloat()
            rects.add(RectF(l, t, l + v.width * v.scaleX, t + v.height * v.scaleY))
        }
        val pad = dp(6f); val lh = dp(20f)
        for ((i, pl) in list.withIndex()) {
            val r = RectF(rects[i]); r.inset(-pad, -pad)
            // a label strip goes above the plate only when nothing else is within its reach
            var room = true
            for ((j, o) in rects.withIndex()) {
                if (j == i) continue
                if (o.bottom > r.top - lh - dp(7f) && o.bottom <= r.top + dp(1f) && o.right > r.left && o.left < r.right) room = false
                if (barVisibleOverlap(r.top - lh - dp(5f))) room = false
            }
            window(c, r, dp(14f))
            if (room && showLabels) label(c, RectF(r.left, r.top - lh - dp(5f), r.right, r.top - dp(5f)).let { RectF(it.left, it.top, it.right, it.bottom) }, pl.title, pl.tag, lh)
        }
        for (e in extras()) { val r = RectF(e.left - ox, e.top - oy, e.right - ox, e.bottom - oy); r.inset(-pad, -pad); window(c, r, dp(14f)) }
    }

    private val fp = Paint(Paint.ANTI_ALIAS_FLAG)
    private fun box(c: Canvas, l: Float, t: Float, r: Float, b: Float) {
        fp.style = Paint.Style.FILL; fp.color = Color.parseColor("#14171B"); c.drawRoundRect(RectF(l, t, r, b), dp(9f), dp(9f), fp)
        fp.shader = LinearGradient(0f, t, 0f, t + dp(7f), Color.argb(170, 0, 0, 0), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        c.save(); c.clipRect(l, t, r, t + dp(7f)); c.drawRoundRect(RectF(l, t, r, b), dp(9f), dp(9f), fp); c.restore(); fp.shader = null
    }
    private fun txt(c: Canvas, s: String, x: Float, y: Float, sizeDp: Float, color: Int, bold: Boolean = true, italic: Boolean = false, align: Paint.Align = Paint.Align.LEFT, spacing: Float = 0.04f) {
        tp.typeface = condTf[(if (bold) 1 else 0) + (if (italic) 2 else 0)]
        tp.textSize = dp(sizeDp); tp.color = color; tp.textAlign = align; tp.letterSpacing = spacing; c.drawText(s, x, y, tp)
    }

    /** Status bar: drive mode, READY, P R N D, (the ADAS button's box), the clock. */
    private fun drawStatus(c: Canvas, w: Float, st: Status) {
        val t = dp(8f); val b = dp(3f + barH - 5f); val mid = (t + b) / 2f
        val dim = Color.parseColor("#8A95A1"); val ink = Color.parseColor("#F1F4F7"); val green = Color.parseColor("#3FD29A")
        val k = if (narrowFit && w < dp(540f)) w / dp(540f) else 1f
        val w2 = w / k
        if (k < 1f) { c.save(); c.translate(0f, mid * (1f - k)); c.scale(k, k) }
        var x = dp(12f)
        // drive mode
        box(c, x, t, x + dp(104f), b)
        txt(c, "DRIVE MODE", x + dp(10f), t + dp(11f), 8.5f, dim, false, false, spacing = 0.1f)
        txt(c, (st.mode ?: "--").uppercase(), x + dp(10f), b - dp(5f), 17f, accent, true, false)
        x += dp(110f)
        // ready
        box(c, x, t, x + dp(98f), b)
        fp.style = Paint.Style.FILL; fp.color = if (st.ready) green else Color.parseColor("#3A424B"); c.drawCircle(x + dp(16f), mid, dp(5f), fp)
        txt(c, "READY", x + dp(28f), mid + dp(6f), 17f, if (st.ready) green else dim)
        x += dp(104f)
        // P R N D
        box(c, x, t, x + dp(132f), b)
        for ((i, ch) in "PRND".withIndex()) {
            val cx = x + dp(18f) + i * dp(32f)
            if (i == st.gear) {
                fp.style = Paint.Style.FILL; fp.color = accent; c.drawRoundRect(RectF(cx - dp(13f), mid - dp(14f), cx + dp(13f), mid + dp(14f)), dp(7f), dp(7f), fp)
                txt(c, ch.toString(), cx, mid + dp(7f), 21f, Color.parseColor("#1B1F24"), true, false, Paint.Align.CENTER)
            } else txt(c, ch.toString(), cx, mid + dp(7f), 21f, dim, true, false, Paint.Align.CENTER)
        }
        x += dp(138f)
        // the clock, right
        val cx = w2 - dp(14f)
        txt(c, st.ampm, cx, b - dp(5f), 12f, dim, true, false, Paint.Align.RIGHT, 0.06f)
        val aw = if (st.ampm.isEmpty()) 0f else { tp.textSize = dp(12f); tp.measureText(st.ampm) + dp(6f) }
        txt(c, st.clock, cx - aw, b - dp(4f), 25f, ink, true, false, Paint.Align.RIGHT, 0.02f)
        tp.textSize = dp(25f); tp.typeface = condTf[1]; val cw = tp.measureText(st.clock) + dp(18f)
        var lx = cx - aw - cw
        st.outside?.let { txt(c, it, lx, b - dp(4f), 25f, ink, true, false, Paint.Align.RIGHT); tp.textSize = dp(25f); lx -= tp.measureText(it) + dp(6f); txt(c, "OUTSIDE", lx, b - dp(4f), 12f, dim, true, false, Paint.Align.RIGHT, 0.06f); tp.textSize = dp(12f); lx -= tp.measureText("OUTSIDE") + dp(20f) }
        st.heading?.let { txt(c, it, lx, b - dp(7f), 15f, dim, false, false, Paint.Align.RIGHT) }
        postInvalidateDelayed(1000L)      // the clock shows seconds
        if (k < 1f) c.restore()
        // the box behind the real ADAS button (the button itself is not scaled)
        adasBox()?.let { r -> box(c, r.left, r.top, r.right, r.bottom) }
    }

    private fun barVisibleOverlap(y: Float) = showBar && y < dp(3f + barH + 2f)
}

/** Shared drawing for Layout 5's recessed readout cells (trip and statistics): a dark inset box, a small grey caption, a big white value and a small unit. */
object L5Draw {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    // made once: creating typefaces and shaders for every cell on every redraw is wasteful
    private val tfMedium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val tfCond: Typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    val condBold: Typeface get() = tfCond
    val condNormal: Typeface = Typeface.create("sans-serif-condensed", Typeface.NORMAL)
    private val cInk = Color.parseColor("#A9B3BE")
    private val cFill = Color.parseColor("#2B3239")
    private var shade: LinearGradient? = null
    private var shadeH = 0f
    fun cell(c: Canvas, r: RectF, label: String, value: String, unit: String, d: Float, valueColor: Int = Color.parseColor("#F1F4F7")) {
        val rad = 10f * d
        p.style = Paint.Style.FILL; p.shader = null; p.color = cFill; c.drawRoundRect(r, rad, rad, p)
        if (shade == null || shadeH != 8f * d) { shadeH = 8f * d; shade = LinearGradient(0f, 0f, 0f, shadeH, Color.argb(190, 0, 0, 0), Color.TRANSPARENT, Shader.TileMode.CLAMP) }
        p.shader = shade
        c.save(); c.clipRect(r.left, r.top, r.right, r.top + 8f * d); c.translate(0f, r.top)
        c.drawRoundRect(RectF(r.left, 0f, r.right, r.height()), rad, rad, p); c.restore(); p.shader = null
        p.style = Paint.Style.STROKE; p.strokeWidth = d; p.color = Color.argb(40, 255, 255, 255)
        c.drawLine(r.left + rad, r.bottom + d, r.right - rad, r.bottom + d, p)
        p.style = Paint.Style.FILL
        val pad = 9f * d; val maxW = r.width() - 2 * pad
        // caption, shrunk to fit
        p.typeface = tfMedium; p.textAlign = Paint.Align.LEFT; p.letterSpacing = 0.06f
        var cs = minOf(10.5f * d, r.height() * 0.2f); p.textSize = cs
        val cap = label.uppercase(); val cw = p.measureText(cap); if (cw > maxW) { cs *= maxW / cw; p.textSize = cs }
        p.color = cInk; c.drawText(cap, r.left + pad, r.top + pad * 0.4f + cs, p)
        // value then unit on the baseline
        p.letterSpacing = 0f
        var vs = minOf(r.height() * 0.46f, 30f * d)
        p.typeface = tfCond; p.textSize = vs
        var vw = p.measureText(value)
        val us = vs * 0.42f
        p.typeface = tfMedium; p.textSize = us
        val uw = if (unit.isEmpty()) 0f else p.measureText(unit) + 4f * d
        if (vw + uw > maxW) { val k = maxW / (vw + uw); vs *= k; vw *= k }
        val base = r.bottom - pad * 0.8f
        p.typeface = tfCond; p.textSize = vs; p.color = valueColor
        c.drawText(value, r.left + pad, base, p)
        if (unit.isNotEmpty()) { p.typeface = tfMedium; p.textSize = us * (if (vw + uw > maxW) maxW / (vw + uw) else 1f); p.color = Color.parseColor("#A9B3BE"); c.drawText(unit, r.left + pad + vw + 4f * d, base, p) }
    }
}

/**
 * Layout 5's climate panel: driver and passenger temperature with seat heating, the fan segments, and six function buttons.
 * It only shows and asks: every action goes to the same callbacks the Climate screen uses.
 */
class L5Climate(ctx: Context) : View(ctx) {
    var snap: CanSnapshot = CanSnapshot()
    var fahrenheit = false
    var accent = Color.parseColor("#F5A623")
    var enabled: () -> Boolean = { true }
    var blocked: () -> Unit = {}
    var onTemp: (Boolean, Int) -> Unit = { _, _ -> }
    var onButton: (Int) -> Unit = {}
    var onFan: (Int) -> Unit = {}
    var onSeat: (Int, Int) -> Unit = { _, _ -> }
    var onRear: (Boolean) -> Unit = {}
    var onWheel: () -> Unit = {}
    private val d = ctx.resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private class Hit(val r: RectF, val act: () -> Unit)
    private val hits = ArrayList<Hit>()
    private val seatOver = IntArray(2) { -1 }
    private val seatAt = LongArray(2)
    private var fanOver = -1; private var fanAt = 0L

    private fun lvl(who: Int): Int {
        if (seatOver[who] >= 0 && System.currentTimeMillis() - seatAt[who] < 3500) return seatOver[who]
        return (if (who == 0) snap.seatDrv else snap.seatPass) ?: 0
    }
    private fun tempText(t: Double?): String = if (t == null) "--" else if (fahrenheit) String.format("%.0f°", t * 9.0 / 5.0 + 32.0) else String.format("%.1f°", t)

    /** The glass inset: a bevelled metal rim round a deep dark well, with a shadow at the top of the well (the gloss goes over the contents: see gloss). */
    private fun recess(c: Canvas, r: RectF, rad: Float) {
        val rim = 3f * d
        p.style = Paint.Style.FILL; p.shader = null; p.color = Color.argb(120, 0, 0, 0)
        c.drawRoundRect(RectF(r.left, r.top + 2f * d, r.right, r.bottom + 2f * d), rad, rad, p)       // the drop shadow under the rim
        p.shader = LinearGradient(0f, r.top, 0f, r.bottom, intArrayOf(Color.rgb(154, 158, 163), Color.rgb(69, 74, 80), Color.rgb(42, 45, 49)), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        c.drawRoundRect(r, rad, rad, p); p.shader = null
        p.style = Paint.Style.STROKE; p.strokeWidth = d; p.color = Color.argb(120, 255, 255, 255)
        c.drawRoundRect(RectF(r.left + d * 0.5f, r.top + d * 0.5f, r.right - d * 0.5f, r.bottom - d * 0.5f), rad, rad, p)
        val w = RectF(r.left + rim, r.top + rim, r.right - rim, r.bottom - rim); val wr = maxOf(rad - 2f * d, 2f * d)
        p.style = Paint.Style.FILL; p.shader = LinearGradient(0f, w.top, 0f, w.bottom, Color.rgb(11, 16, 22), Color.rgb(4, 6, 10), Shader.TileMode.CLAMP)
        c.drawRoundRect(w, wr, wr, p)
        p.shader = LinearGradient(0f, w.top, 0f, w.top + 12f * d, Color.argb(240, 0, 0, 0), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        c.save(); c.clipRect(w.left, w.top, w.right, w.top + 12f * d); c.drawRoundRect(w, wr, wr, p); c.restore(); p.shader = null
        p.style = Paint.Style.STROKE; p.strokeWidth = d; p.color = Color.argb(46, 120, 150, 190); c.drawRoundRect(w, wr, wr, p)
    }
    /** The glass sheen over the top part of a well (after its contents are drawn). */
    private fun gloss(c: Canvas, r: RectF, rad: Float) {
        val rim = 3f * d
        val w = RectF(r.left + rim, r.top + rim, r.right - rim, r.bottom - rim); val wr = maxOf(rad - 2f * d, 2f * d)
        val gh = w.height() * 0.42f
        p.style = Paint.Style.FILL; p.shader = LinearGradient(0f, w.top, 0f, w.top + gh, Color.argb(34, 255, 255, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        c.save(); c.clipRect(w.left, w.top, w.right, w.top + gh); c.drawRoundRect(w, wr, wr, p); c.restore(); p.shader = null
    }
    private fun text(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int, align: Paint.Align) {
        p.style = Paint.Style.FILL; p.shader = null; p.typeface = L5Draw.condBold; p.textAlign = align; p.color = color; p.letterSpacing = 0.05f; p.textSize = size
        c.drawText(s, x, y, p)
    }
    /** The gauge's gradient from zero (cyan) up to full power, over the height of a rectangle that spans -60 .. 160 kW. */
    private fun powerShader(r: Rect2): Shader {
        val zeroY = r.bottom - (0f - kMin) / (kMax - kMin) * (r.bottom - r.top)
        val zf = ((zeroY - r.top) / (r.bottom - r.top)).coerceIn(0.02f, 0.98f)
        return LinearGradient(0f, r.top, 0f, r.bottom, intArrayOf(Skins.grad(1f), Skins.grad(0.6f), Skins.grad(0.25f), Skins.grad(0f), regen),
            floatArrayOf(0f, zf * 0.35f, zf * 0.7f, zf, 1f), Shader.TileMode.CLAMP)
    }
    private class Rect2(val top: Float, val bottom: Float)

    override fun onDraw(c: Canvas) {
        gauge?.let { drawUnderGauge(c, it) }
        bar?.let { drawBar(c, it) }
    }

    private fun drawUnderGauge(c: Canvas, g: RectF) {
        val x0 = g.left + 12f * d; val x1 = g.right - 12f * d
        val y00 = ringBottom + 8f * d
        val avail = g.bottom - 10f * d - y00
        if (avail < 48f * d || x1 - x0 < 80f * d) return
        // the battery bar: with no room for the graph it sits at the bottom of its box
        val bh = minOf(46f * d, avail)
        val y0 = if (avail < 116f * d) g.bottom - 10f * d - bh else y00
        val track = RectF(x0, y0, x1, y0 + bh)
        recess(c, track, 11f * d)
        val s = soc
        if (s != null) {
            val f = (s / 100f).coerceIn(0f, 1f)
            val fr = RectF(track.left + 6f * d, track.top + 6f * d, track.left + 6f * d + (track.width() - 12f * d) * f, track.bottom - 6f * d)
            if (fr.width() > 4f * d) {
                val inL = track.left + 6f * d; val inR = track.right - 6f * d
                p.color = Color.WHITE; p.style = Paint.Style.FILL; p.shader = LinearGradient(inL, 0f, inR, 0f, intArrayOf(Color.parseColor("#E5484D"), Color.parseColor("#F5A623"), Color.parseColor("#3FD29A")), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
                val gl = RectF(fr.left - 2f * d, fr.top - 2f * d, fr.right + 2f * d, fr.bottom + 2f * d)
                p.alpha = 70; c.save(); c.clipRect(track.left + 6f * d, track.top + 6f * d, track.right - 6f * d, track.bottom - 6f * d); c.drawRoundRect(gl, 9f * d, 9f * d, p); c.restore(); p.alpha = 255      // a soft glow round the fill
                c.drawRoundRect(fr, 6f * d, 6f * d, p); p.shader = null
                p.style = Paint.Style.STROKE; p.strokeWidth = d; p.color = Color.argb(110, 255, 255, 255); c.drawLine(fr.left + 5f * d, fr.top + d * 0.5f, fr.right - 5f * d, fr.top + d * 0.5f, p)      // the lit top edge
            }
        }
        gloss(c, track, 11f * d)
        val ts = bh * 0.56f
        text(c, if (s != null) "$s%" else "--", track.left + 12f * d, track.centerY() + ts * 0.36f, ts, Color.WHITE, Paint.Align.LEFT)
        text(c, rangeText, track.right - 12f * d, track.centerY() + ts * 0.36f, ts, Color.WHITE, Paint.Align.RIGHT)
        // the last minute of power
        val ly = track.bottom + 8f * d
        if (g.bottom - 10f * d - ly < 62f * d) return
        text(c, "POWER, LAST 60 S", x0, ly + 12f * d, 12f * d, Color.parseColor("#9AA5B4"), Paint.Align.LEFT)
        val r = RectF(x0, ly + 18f * d, x1, g.bottom - 10f * d)
        recess(c, r, 10f * d)
        gloss(c, r, 10f * d)
        val ir = RectF(r.left + 8f * d, r.top + 10f * d, r.right - 8f * d, r.bottom - 10f * d)
        val rr = Rect2(ir.top, ir.bottom)
        val zeroY = ir.bottom - (0f - kMin) / (kMax - kMin) * ir.height()
        p.style = Paint.Style.STROKE; p.shader = null; p.strokeWidth = d; p.color = Color.argb(70, 255, 255, 255)
        c.drawLine(ir.left, zeroY, ir.right, zeroY, p)
        path.reset(); var started = false
        val n = hist.size; val dx = ir.width() / (n - 1)
        for (i in 0 until n) {
            val v = hist[i]; if (v.isNaN()) { started = false; continue }
            val yy = ir.bottom - (v.coerceIn(kMin, kMax) - kMin) / (kMax - kMin) * ir.height()
            if (!started) { path.moveTo(ir.left + i * dx, yy); started = true } else path.lineTo(ir.left + i * dx, yy)
        }
        p.color = Color.WHITE; p.shader = powerShader(rr); p.style = Paint.Style.STROKE; p.strokeWidth = 2.6f * d; p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND
        c.drawPath(path, p); p.shader = null
    }

    private fun drawBar(c: Canvas, b: RectF) {
        recess(c, b, 10f * d)
        val ir = RectF(b.left + 6f * d, b.top + 6f * d, b.right - 6f * d, b.bottom - 6f * d)
        val zeroY = ir.bottom - (0f - kMin) / (kMax - kMin) * ir.height()
        val v = kw
        if (v != null) {
            val yy = ir.bottom - (v.coerceIn(kMin, kMax) - kMin) / (kMax - kMin) * ir.height()
            p.color = Color.WHITE; p.style = Paint.Style.FILL; p.shader = powerShader(Rect2(ir.top, ir.bottom))
            c.save(); c.clipRect(ir.left, minOf(yy, zeroY), ir.right, maxOf(yy, zeroY)); c.drawRoundRect(ir, 5f * d, 5f * d, p); c.restore(); p.shader = null
        }
        gloss(c, b, 10f * d)
        p.style = Paint.Style.STROKE; p.strokeWidth = d; p.color = Color.argb(110, 255, 255, 255); c.drawLine(b.left - 3f * d, zeroY, b.right + 3f * d, zeroY, p)
        text(c, "KW", b.centerX(), b.top - 8f * d, 13f * d, Color.parseColor("#9AA5B4"), Paint.Align.CENTER)
        text(c, if (v != null) String.format("%.1f", v) else "--", b.centerX(), b.bottom + 24f * d, 20f * d, Color.WHITE, Paint.Align.CENTER)
    }
}
