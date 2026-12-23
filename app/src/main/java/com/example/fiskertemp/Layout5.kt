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
        val mw = (st.mode ?: "--").uppercase()
        val mcol = when (mw) { "FUN" -> Color.parseColor("#8B4DFF"); "EARTH" -> Color.parseColor("#7CCBFF"); "HYPER" -> Color.parseColor("#F5A623"); else -> dim }
        txt(c, mw, x + dp(10f), mid + dp(6f), 17f, mcol, true, false)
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

    private fun recess(c: Canvas, r: RectF, rad: Float) {
        p.style = Paint.Style.FILL; p.shader = null; p.color = Color.parseColor("#2B3239"); c.drawRoundRect(r, rad, rad, p)
        p.shader = LinearGradient(0f, r.top, 0f, r.top + 9f * d, Color.argb(190, 0, 0, 0), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        c.save(); c.clipRect(r.left, r.top, r.right, r.top + 9f * d); c.drawRoundRect(r, rad, rad, p); c.restore(); p.shader = null
    }
    private fun round(c: Canvas, cx: Float, cy: Float, rad: Float, glyph: Int) {
        p.style = Paint.Style.FILL; p.color = Color.argb(110, 0, 0, 0); c.drawCircle(cx, cy + 3f * d, rad, p)
        p.shader = RadialGradient(cx - rad * 0.3f, cy - rad * 0.4f, rad * 1.5f, Color.parseColor("#566069"), Color.parseColor("#2A3037"), Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, rad, p); p.shader = null
        p.style = Paint.Style.STROKE; p.strokeWidth = d; p.color = Color.argb(60, 255, 255, 255); c.drawCircle(cx, cy, rad - d, p)
        p.strokeWidth = 3f * d; p.strokeCap = Paint.Cap.ROUND; p.color = Color.parseColor("#E3E8EE")
        val g = rad * 0.38f
        c.drawLine(cx - g, cy, cx + g, cy, p)
        if (glyph > 0) c.drawLine(cx, cy - g, cx, cy + g, p)
    }
    private fun text(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int, align: Paint.Align, bold: Boolean = true, maxW: Float = 0f) {
        p.style = Paint.Style.FILL; p.typeface = if (bold) L5Draw.condBold else L5Draw.condNormal
        p.textAlign = align; p.color = color; p.letterSpacing = 0.04f; p.textSize = size
        if (maxW > 0f) { val w = p.measureText(s); if (w > maxW) p.textSize = size * maxW / w }
        c.drawText(s, x, y, p)
    }

    var rhd = false
    var btnMode = 0      // the Minimal screen's Settings choice: 0 icon + text, 1 icon only (larger), 2 text only
    var onMode: (Int) -> Unit = {}
    var onSeats: () -> Unit = {}
    private var downX = -1f; private var downY = -1f; private var isDown = false
    private val ico = HashMap<String, Path>()
    private val tmpP = Path(); private val mx = Matrix()

    /** Icons drawn on a 24 x 24 grid: M L H V Z (absolute), q (relative), C cx cy r (circle), A cx cy r start sweep (arc). */
    private fun iconPath(def: String): Path = ico.getOrPut(def) {
        val path = Path()
        val tok = Regex("[A-Za-z]|-?\\d*\\.?\\d+").findAll(def).map { it.value }.toList()
        var i = 0; var cx = 0f; var cy = 0f
        fun n() = tok[i++].toFloat()
        while (i < tok.size) {
            when (tok[i++]) {
                "M" -> { cx = n(); cy = n(); path.moveTo(cx, cy) }
                "L" -> { cx = n(); cy = n(); path.lineTo(cx, cy) }
                "H" -> { cx = n(); path.lineTo(cx, cy) }
                "V" -> { cy = n(); path.lineTo(cx, cy) }
                "q" -> { val a = n(); val b = n(); val e = n(); val f = n(); path.rQuadTo(a, b, e, f); cx += e; cy += f }
                "Z" -> path.close()
                "C" -> { val x = n(); val y = n(); val r = n(); path.addCircle(x, y, r, Path.Direction.CW) }
                "A" -> { val x = n(); val y = n(); val r = n(); val s = n(); val w = n(); path.addArc(RectF(x - r, y - r, x + r, y + r), s, w) }
            }
        }
        path
    }
    private fun icon(c: Canvas, def: String, cx: Float, cy: Float, size: Float, color: Int, glow: Boolean) {
        val k = size / 24f
        mx.reset(); mx.postScale(k, k); mx.postTranslate(cx - size / 2f, cy - size / 2f)
        iconPath(def).transform(mx, tmpP)
        p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND; p.shader = null
        if (glow) { p.strokeWidth = 4.6f * k; p.color = Color.argb(70, Color.red(color), Color.green(color), Color.blue(color)); c.drawPath(tmpP, p) }
        p.strokeWidth = 1.8f * k; p.color = color; c.drawPath(tmpP, p)
    }
    private val I_WHEEL = "C 12 12 9 C 12 12 2.4 M 3.2 12 H 9.6 M 14.4 12 H 20.8 M 12 14.4 V 21"
    private val I_FACE = "C 7 4.5 2 M 7 8 V 14 H 13 V 20 M 11 5 H 20 M 17.5 2.5 L 20 5 L 17.5 7.5"
    private val I_FACEFEET = "C 7 4.5 2 M 7 8 V 14 H 13 V 17 M 11 5 H 20 M 17.5 2.5 L 20 5 L 17.5 7.5 M 16 14 V 21 M 13.8 18.8 L 16 21 L 18.2 18.8"
    private val I_FEET = "C 7 4.5 2 M 7 8 V 14 H 13 V 17 M 16 11 V 21 M 13.8 18.8 L 16 21 L 18.2 18.8"
    private val I_FEETSCREEN = "M 3 20 L 6 8 H 18 L 21 20 M 9 16 V 11 M 7 13 L 9 11 L 11 13 M 15 16 V 11 M 13 13 L 15 11 L 17 13"
    private val I_SCREEN = "M 3 20 L 6 8 H 18 L 21 20 Z M 12 17 V 11 M 9.5 13.5 L 12 11 L 14.5 13.5"
    private val I_SEAT = "M 8 3 L 10 13 H 17 M 10 13 L 9 20 M 17 13 V 20 M 14 2 q 1 1 0 2 q -1 1 0 2"
    private val I_AC = "M 12 3 V 21 M 4.2 7.5 L 19.8 16.5 M 4.2 16.5 L 19.8 7.5 M 9.5 4.5 L 12 7 L 14.5 4.5 M 9.5 19.5 L 12 17 L 14.5 19.5"
    private val I_DEFROST = "M 3 20 L 6 8 H 18 L 21 20 Z M 9 17 q 1.5 -1.5 0 -3 q -1.5 -1.5 0 -3 M 12 17 q 1.5 -1.5 0 -3 q -1.5 -1.5 0 -3 M 15 17 q 1.5 -1.5 0 -3 q -1.5 -1.5 0 -3"
    private val I_REAR = "M 5 8 H 19 L 21 17 H 3 Z M 8 14 q 1 -1.5 0 -3 M 12 14 q 1 -1.5 0 -3 M 16 14 q 1 -1.5 0 -3"
    private val I_RECIRC = "A 12 12 8 0 309 M 20 4 V 8 H 16 M 9 14 H 15 M 9.6 14 L 10.4 11.8 H 13.6 L 14.4 14"
    private val I_SYNC = "M 4 8 H 18 M 15 5 L 18 8 L 15 11 M 20 16 H 6 M 9 13 L 6 16 L 9 19"
    private val I_AUTO = "M 6 19 L 12 5 L 18 19 M 8.5 14 H 15.5"
    private val I_MINUS = "M 6 12 H 18"
    private val I_PLUS = "M 6 12 H 18 M 12 6 V 18"

    private val cRed = Color.parseColor("#FF5A52"); private val cBlue = Color.parseColor("#2AA8FF")
    private val cOff = Color.parseColor("#B7C0CD"); private val cOn = Color.parseColor("#F2F5F9")

    /** A gunmetal key: raised when off; when it is on (or held) it sinks a little into the plate. Returns the rectangle its content sits in. */
    private fun key(c: Canvas, r0: RectF, rad: Float, on: Boolean): RectF {
        val held = isDown && r0.contains(downX, downY)
        val pressed = on || held
        val r = if (pressed) RectF(r0.left, r0.top + 3f * d, r0.right, r0.bottom + 3f * d) else RectF(r0)
        p.style = Paint.Style.FILL; p.shader = null
        if (!pressed) {
            p.color = Color.parseColor("#0A0C10"); c.drawRoundRect(RectF(r.left, r.top + 3f * d, r.right, r.bottom + 3f * d), rad, rad, p)
            p.color = Color.argb(90, 0, 0, 0); c.drawRoundRect(RectF(r.left - d, r.top + 5f * d, r.right + d, r.bottom + 7f * d), rad, rad, p)
            p.color = Color.parseColor("#454D59"); c.drawRoundRect(r, rad, rad, p)      // solid gunmetal first, the gradient over it
            p.shader = LinearGradient(0f, r.top, 0f, r.bottom, intArrayOf(Color.parseColor("#6B7482"), Color.parseColor("#47505C"), Color.parseColor("#363D47")), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
            c.drawRoundRect(r, rad, rad, p); p.shader = null
            p.style = Paint.Style.STROKE; p.strokeWidth = d; p.color = Color.argb(55, 255, 255, 255)
            c.save(); c.clipRect(r.left, r.top, r.right, r.top + 3f * d); c.drawRoundRect(RectF(r.left + d / 2, r.top + d / 2, r.right - d / 2, r.bottom - d / 2), rad, rad, p); c.restore()
        } else {
            p.shader = LinearGradient(0f, r.top, 0f, r.bottom, Color.parseColor("#171B21"), Color.parseColor("#21262E"), Shader.TileMode.CLAMP)
            c.drawRoundRect(r, rad, rad, p)
            p.shader = LinearGradient(0f, r.top, 0f, r.top + 10f * d, Color.argb(200, 0, 0, 0), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            c.save(); c.clipRect(r.left, r.top, r.right, r.top + 10f * d); c.drawRoundRect(r, rad, rad, p); c.restore(); p.shader = null
            p.style = Paint.Style.STROKE; p.strokeWidth = d; p.color = Color.argb(22, 255, 255, 255)
            c.save(); c.clipRect(r.left, r.bottom - 3f * d, r.right, r.bottom); c.drawRoundRect(RectF(r.left + d / 2, r.top + d / 2, r.right - d / 2, r.bottom - d / 2), rad, rad, p); c.restore()
        }
        return r
    }
    /** The Minimal screen's own icons (the bitmaps it draws), set by the activity; the vector drawings above are only the fallback. */
    var glyph: ((Canvas, String, RectF, Float, Float, Float, Int, Boolean) -> Unit)? = null
    private val vec = mapOf("wheel" to I_WHEEL, "face" to I_FACE, "facefeet" to I_FACEFEET, "feet" to I_FEET, "feetscreen" to I_FEETSCREEN, "seats" to I_SEAT, "ac" to I_AC,
        "defrost" to I_DEFROST, "rear" to I_REAR, "recirc" to I_RECIRC, "sync" to I_SYNC, "auto" to I_AUTO)
    private fun drawGlyph(c: Canvas, name: String, r: RectF, cx: Float, cy: Float, bw: Float, bh: Float, color: Int, glow: Boolean, tag: Boolean) {
        val g = glyph
        if (g != null) g(c, name, r, cy, bw, bh, color, tag) else icon(c, vec[name] ?: I_AUTO, cx, cy, minOf(bw, bh), color, glow)
    }
    private fun labelled(c: Canvas, r0: RectF, name: String, label: String, on: Boolean, tint: Int, tag: Boolean = true, act: () -> Unit) {
        val r = key(c, r0, 12f * d, on)
        val col = if (on) tint else cOff
        val gs = if (name == "recirc") 1.28f else if (name == "sync") 1.15f else 1f
        val label = if (name == "rear" && btnMode == 0) "Defrost" else label
        if (btnMode == 1) { drawGlyph(c, name, r, r.centerX(), r.centerY(), minOf(r.width() * 0.62f * gs, r.width() * 0.86f), r.height() * 0.58f, col, on, tag); hits.add(Hit(RectF(r0)) { if (enabled()) act() else blocked() }); return }
        if (btnMode == 2) { text(c, label.uppercase(), r.centerX(), r.centerY() + minOf(r.height() * 0.3f, 20f * d) * 0.35f, minOf(r.height() * 0.3f, 20f * d), if (on) tint else cOff, Paint.Align.CENTER, true, r.width() - 10f * d); hits.add(Hit(RectF(r0)) { if (enabled()) act() else blocked() }); return }
        val ls = minOf(r.height() * 0.22f, 17f * d)
        val iconBox = r.height() - ls - 14f * d
        val cyI = r.top + 5f * d + iconBox / 2f
        drawGlyph(c, name, r, r.centerX(), cyI, minOf(r.width() * 0.56f * gs, r.width() * 0.84f), iconBox * 0.9f, col, on, tag)
        text(c, label.uppercase(), r.centerX(), r.bottom - 8f * d, ls, if (on) cOn else cOff, Paint.Align.CENTER, true, r.width() - 10f * d)
        hits.add(Hit(RectF(r0)) { if (enabled()) act() else blocked() })
    }
    private fun glyphKey(c: Canvas, r0: RectF, def: String, act: () -> Unit) {
        val r = key(c, r0, 12f * d, false)
        icon(c, def, r.centerX(), r.centerY(), minOf(r.height() * 0.5f, 28f * d), cOn, false)
        hits.add(Hit(RectF(r0)) { if (enabled()) act() else blocked() })
    }

    private fun temps(c: Canvas, r: RectF, who: Int) {
        val dim = Color.parseColor("#9AA5B4"); val ink = Color.parseColor("#E8EDF4")
        val t = if (who == 0) snap.climDrvT else (snap.climPassT ?: snap.climDrvT)
        val lh = minOf(r.height() * 0.2f, 16f * d)
        text(c, if (who == 0) "DRIVER" else "PASSENGER", r.centerX(), r.top + lh, lh, dim, Paint.Align.CENTER, true)
        val bs = minOf(r.height() - lh - 8f * d, 64f * d, r.width() * 0.24f); val top = r.top + lh + 6f * d + ((r.height() - lh - 6f * d) - bs) / 2f
        val minus = RectF(r.left, top, r.left + bs, top + bs); val plus = RectF(r.right - bs, top, r.right, top + bs)
        glyphKey(c, minus, I_MINUS) { onTemp(who == 0, -1) }
        glyphKey(c, plus, I_PLUS) { onTemp(who == 0, 1) }
        text(c, tempText(t), r.centerX(), top + bs * 0.5f + bs * 0.3f, bs * 1.02f, ink, Paint.Align.CENTER, true, r.width() - 2 * bs - 10f * d)
    }

    override fun onDraw(c: Canvas) {
        hits.clear()
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        // the plate's own dark recess: the keys stand on it
        p.style = Paint.Style.FILL; p.shader = null; p.color = Color.parseColor("#14171C"); c.drawRoundRect(RectF(0f, 0f, w, h), 14f * d, 14f * d, p)
        p.shader = LinearGradient(0f, 0f, 0f, 12f * d, Color.argb(200, 0, 0, 0), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        c.save(); c.clipRect(0f, 0f, w, 12f * d); c.drawRoundRect(RectF(0f, 0f, w, h), 14f * d, 14f * d, p); c.restore(); p.shader = null
        val pad = 10f * d; val g = 8f * d
        val iw = w - 2 * pad; val ih = h - 2 * pad
        val rowA = (ih - 2 * g) * 0.38f; val rowB = (ih - 2 * g) * 0.26f; val rowC = (ih - 2 * g) - rowA - rowB
        val y1 = pad; val y2 = y1 + rowA + g; val y3 = y2 + rowB + g
        // row 1: driver, fan, passenger
        val gc = 14f * d; val unit = (iw - 2 * gc) / 3.3f
        val drvLeft = !rhd
        temps(c, RectF(pad, y1, pad + unit, y1 + rowA), if (drvLeft) 0 else 1)
        temps(c, RectF(w - pad - unit, y1, w - pad, y1 + rowA), if (drvLeft) 1 else 0)
        val fl = pad + unit + gc; val fr = w - pad - unit - gc
        val dim = Color.parseColor("#9AA5B4")
        val lh = minOf(rowA * 0.2f, 16f * d)
        text(c, "FAN", (fl + fr) / 2f, y1 + lh, lh, dim, Paint.Align.CENTER, true)
        val fan = if (fanOver >= 0 && System.currentTimeMillis() - fanAt < 2500) fanOver else snap.climFan
        val bs = minOf(rowA - lh - 8f * d, 64f * d); val ft = y1 + lh + 6f * d + ((rowA - lh - 6f * d) - bs) / 2f
        fun setFan(t: Int) { fanOver = t; fanAt = System.currentTimeMillis(); onFan(t); postInvalidateDelayed(2600); invalidate() }
        glyphKey(c, RectF(fl, ft, fl + bs, ft + bs), I_MINUS) { if (fan > 1) setFan(fan - 1) }
        glyphKey(c, RectF(fr - bs, ft, fr, ft + bs), I_PLUS) { if (fan < 7) setFan(fan + 1) }
        val bl = fl + bs + 14f * d; val br = fr - bs - 14f * d; val bgap = 8f * d; val bw = ((br - bl) - 6 * bgap) / 7f
        for (i in 0 until 7) {
            val bh = bs * (0.28f + 0.72f * (i + 1) / 7f); val x = bl + i * (bw + bgap); val rr = RectF(x, ft + bs - bh, x + bw, ft + bs)
            p.style = Paint.Style.FILL; p.shader = null
            if (i < fan) { p.shader = LinearGradient(0f, rr.top, 0f, rr.bottom, Color.parseColor("#F5A623"), Color.parseColor("#D98A0C"), Shader.TileMode.CLAMP); c.drawRoundRect(rr, 3f * d, 3f * d, p); p.shader = null }
            else { p.color = Color.parseColor("#12151A"); c.drawRoundRect(rr, 3f * d, 3f * d, p); p.style = Paint.Style.STROKE; p.strokeWidth = d; p.color = Color.argb(28, 255, 255, 255); c.drawRoundRect(rr, 3f * d, 3f * d, p) }
        }
        // row 2: heated wheel, the five air directions
        val wf = (iw - 5 * g)
        val sw = minOf(wf / 7f, 160f * d); val mw = (iw - 2 * sw - 5 * g) / 4f
        val md = if (snap.climSeen) snap.climDrvMode else -1
        labelled(c, RectF(pad, y2, pad + sw, y2 + rowB), "wheel", "Heated wheel", WheelPending.on(snap.wheelHeat), cRed) { onWheel() }
        val modeDef = arrayOf("face", "facefeet", "feet", "feetscreen")
        val modeName = arrayOf("Face", "Face + Feet", "Feet", "Feet + Screen")
        for (i in 0 until 4) {
            val x = pad + sw + g + i * (mw + g)
            labelled(c, RectF(x, y2, x + mw, y2 + rowB), modeDef[i], modeName[i], md == i + 1, Color.parseColor("#F5A623"), false) { onMode(i + 1) }
        }
        labelled(c, RectF(w - pad - sw, y2, w - pad, y2 + rowB), "defrost", "Screen", md == 5, Color.parseColor("#F5A623"), false) { onMode(5) }
        // row 3: seats, A/C, defrost, rear defrost, recirc, sync, auto
        val cw = (iw - 6 * g) / 7f
        val amber = Color.parseColor("#F5A623")
        val seatsOn = lvl(0) > 0 || lvl(1) > 0 || (snap.seatRL ?: 0) > 0 || (snap.seatRR ?: 0) > 0
        val defs = arrayOf("seats", "ac", "defrost", "rear", "recirc", "sync", "auto")
        val names = arrayOf("Seats", "A/C", "Defrost", "Rear defrost", "Recirc", "Sync", "Auto")
        val on = booleanArrayOf(seatsOn, snap.climAc, snap.climMaxDefrost, snap.rearDefrost == true, !snap.climOuterAir && snap.climSeen, snap.climSync, snap.climAuto)
        // the snowflake is red while the car asks for hot air (fan running, advice 3), otherwise blue, as on the Climate screen
        val acTint = if (snap.climSeen && snap.climFan > 0 && snap.climAdvice == 3) Color.parseColor("#FF5A52") else cBlue
        val tint = intArrayOf(cRed, acTint, amber, amber, amber, amber, amber)
        val acts = arrayOf<() -> Unit>({ onSeats() }, { onButton(0) }, { onButton(1) }, { onRear(snap.rearDefrost != true) }, { onButton(2) }, { onButton(3) }, { onButton(4) })
        for (i in 0 until 7) {
            val x = pad + i * (cw + g)
            labelled(c, RectF(x, y3, x + cw, y3 + rowC), defs[i], names[i], on[i], tint[i], true, acts[i])
        }
    }

    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; isDown = true; invalidate(); return true }
            android.view.MotionEvent.ACTION_UP -> {
                isDown = false
                for (h in hits) if (h.r.contains(e.x, e.y)) { h.act(); break }
                invalidate()
            }
            android.view.MotionEvent.ACTION_CANCEL -> { isDown = false; invalidate() }
        }
        return true
    }
}

/**
 * Layout 5: what fills the room under the gauge and in the middle column. Under the gauge: the battery as a bar (percentage, range) and the last minute of
 * power as a line; in the middle column: a vertical power bar. All of it uses the gauge's own colour gradient. It only draws (it takes no touches).
 */
class L5Extras(ctx: Context) : View(ctx) {
    var gauge: RectF? = null          // the gauge's box, in this view's coordinates
    var ringBottom = 0f               // where the gauge's ring ends
    var bar: RectF? = null            // the vertical power bar in the middle column
    private var soc: Int? = null
    private var rangeText = "--"
    private var kw: Float? = null
    private val hist = FloatArray(60) { Float.NaN }
    private var lastPush = 0L
    private val d = ctx.resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val kMin = -60f; private val kMax = 160f
    private val regen = Color.parseColor("#34D399")

    fun feed(soc: Int?, range: String, kw: Float?) {
        val now = android.os.SystemClock.uptimeMillis()
        var ch = soc != this.soc || range != rangeText || kw != this.kw
        this.soc = soc; rangeText = range; this.kw = kw
        if (now - lastPush >= 1000L) {
            lastPush = now
            System.arraycopy(hist, 1, hist, 0, hist.size - 1); hist[hist.size - 1] = kw ?: Float.NaN; ch = true
        }
        if (ch) invalidate()
    }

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
