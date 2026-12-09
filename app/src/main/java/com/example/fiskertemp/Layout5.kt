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
    class Status(val mode: String?, val ready: Boolean, val gear: Int, val adasOn: Boolean, val clock: String, val ampm: String, val heading: String?)
    var status: () -> Status? = { null }
    /** Where the real ADAS button sits (window pixels relative to this view), so the bar can put its recessed box behind it; null = none. */
    var adasBox: () -> RectF? = { null }

    /** The cards to put a plate behind, in any order; asked for on every frame, so it must be cheap. */
    var plates: () -> List<Plate> = { emptyList() }
    var accent: Int = Color.parseColor("#F5A623")
    var barH = 46          // dp, the status bar along the top
    var stripH = 66        // dp, the recessed strip along the bottom
    var showBar = true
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
        var x = dp(12f)
        // drive mode
        box(c, x, t, x + dp(104f), b)
        txt(c, "DRIVE MODE", x + dp(10f), t + dp(11f), 8.5f, dim, false, false, spacing = 0.1f)
        txt(c, (st.mode ?: "--").uppercase(), x + dp(10f), b - dp(5f), 17f, accent, true, true)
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
        // the box behind the real ADAS button
        adasBox()?.let { r -> box(c, r.left, r.top, r.right, r.bottom) }
        // the clock, right
        val cx = w - dp(14f)
        txt(c, st.ampm, cx, b - dp(5f), 12f, dim, true, false, Paint.Align.RIGHT, 0.06f)
        val aw = if (st.ampm.isEmpty()) 0f else { tp.textSize = dp(12f); tp.measureText(st.ampm) + dp(6f) }
        txt(c, st.clock, cx - aw, b - dp(3f), 30f, ink, true, false, Paint.Align.RIGHT, 0.02f)
        st.heading?.let { txt(c, it, cx - aw - dp(100f), b - dp(7f), 15f, dim, false, false, Paint.Align.RIGHT) }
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

    private fun side(c: Canvas, r: RectF, who: Int) {
        recess(c, r, 14f * d)
        val dim = Color.parseColor("#A9B3BE"); val ink = Color.parseColor("#F1F4F7")
        text(c, if (who == 0) "DRIVER" else "PASSENGER", r.centerX(), r.top + 20f * d, 12f * d, dim, Paint.Align.CENTER, false)
        val t = if (who == 0) snap.climDrvT else (snap.climPassT ?: snap.climDrvT)
        val br = minOf(r.height() * 0.15f, 40f * d); val cy = r.centerY()
        val lx = r.left + br + 10f * d; val rx = r.right - br - 10f * d
        round(c, lx, cy, br, 0); round(c, rx, cy, br, 1)
        text(c, tempText(t), r.centerX(), cy + br * 0.55f, br * 1.9f, ink, Paint.Align.CENTER, true, rx - lx - 2 * br - 8f * d)
        val drv = who == 0
        hits.add(Hit(RectF(lx - br, cy - br, lx + br, cy + br)) { if (enabled()) onTemp(drv, -1) else blocked() })
        hits.add(Hit(RectF(rx - br, cy - br, rx + br, cy + br)) { if (enabled()) onTemp(drv, 1) else blocked() })
        // seat heating: three pips
        val sy = r.bottom - 18f * d; val pw = 34f * d; val ph = 10f * d; val gap = 8f * d
        text(c, "SEAT", r.centerX() - (3 * pw + 2 * gap) / 2f - 10f * d, sy + 4f * d, 11f * d, dim, Paint.Align.RIGHT, false)
        val l = lvl(who); val x0 = r.centerX() - (3 * pw + 2 * gap) / 2f + 22f * d
        for (i in 0 until 3) {
            val pr = RectF(x0 + i * (pw + gap), sy - ph / 2f, x0 + i * (pw + gap) + pw, sy + ph / 2f)
            p.style = Paint.Style.FILL; p.color = if (i < l) accent else Color.parseColor("#3D454F"); c.drawRoundRect(pr, ph / 2f, ph / 2f, p)
        }
        hits.add(Hit(RectF(x0 - 40f * d, sy - 20f * d, x0 + 3 * pw + 2 * gap + 8f * d, sy + 20f * d)) {
            if (!enabled()) blocked() else { val n = if (lvl(who) >= 3) 0 else lvl(who) + 1; seatOver[who] = n; seatAt[who] = System.currentTimeMillis(); onSeat(who, n); postInvalidateDelayed(3600); invalidate() }
        })
    }

    private fun mbtn(c: Canvas, r: RectF, label: String, lit: Boolean, act: () -> Unit) {
        p.style = Paint.Style.FILL; p.color = Color.argb(110, 0, 0, 0); c.drawRoundRect(RectF(r.left, r.top + 3f * d, r.right, r.bottom + 3f * d), 12f * d, 12f * d, p)
        p.shader = LinearGradient(0f, r.top, 0f, r.bottom, Color.parseColor("#46505A"), Color.parseColor("#2D343C"), Shader.TileMode.CLAMP)
        c.drawRoundRect(r, 12f * d, 12f * d, p); p.shader = null
        p.style = Paint.Style.STROKE; p.strokeWidth = d; p.color = Color.argb(45, 255, 255, 255); c.drawRoundRect(r, 12f * d, 12f * d, p)
        text(c, label, r.centerX(), r.centerY() + 6f * d, minOf(r.height() * 0.32f, 17f * d), if (lit) accent else Color.parseColor("#E3E8EE"), Paint.Align.CENTER, true, r.width() - 12f * d)
        hits.add(Hit(RectF(r), act))
    }

    override fun onDraw(c: Canvas) {
        hits.clear()
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val pad = 8f * d
        val sideW = minOf(w * 0.30f, 230f * d)
        side(c, RectF(pad, pad, pad + sideW, h - pad), 0)
        side(c, RectF(w - pad - sideW, pad, w - pad, h - pad), 1)
        val cl = pad + sideW + 12f * d; val cr = w - pad - sideW - 12f * d
        if (cr - cl < 60f * d) return
        // fan
        val dim = Color.parseColor("#A9B3BE")
        val fan = if (fanOver >= 0 && System.currentTimeMillis() - fanAt < 2500) fanOver else snap.climFan
        text(c, "FAN", cl, pad + 16f * d, 12f * d, dim, Paint.Align.LEFT, false)
        text(c, "LEVEL $fan", cr, pad + 16f * d, 12f * d, accent, Paint.Align.RIGHT, false)
        val segH = minOf(h * 0.10f, 30f * d); val segTop = pad + 26f * d; val gap = 6f * d; val segW = (cr - cl - 6 * gap) / 7f
        for (i in 0 until 7) {
            val sr = RectF(cl + i * (segW + gap), segTop, cl + i * (segW + gap) + segW, segTop + segH)
            p.style = Paint.Style.FILL; p.color = if (i < fan) accent else Color.parseColor("#3D454F"); c.drawRoundRect(sr, 5f * d, 5f * d, p)
            val lv = i + 1
            hits.add(Hit(RectF(sr.left - gap / 2f, sr.top - 8f * d, sr.right + gap / 2f, sr.bottom + 8f * d)) {
                if (!enabled()) blocked() else { val t = if (lv == fan) lv - 1 else lv; fanOver = t; fanAt = System.currentTimeMillis(); onFan(t); postInvalidateDelayed(2600); invalidate() }
            })
        }
        // six buttons, 3 x 2
        val bh = minOf(60f * d, (h - pad - (segTop + segH + 14f * d) - 10f * d) / 2f); val bw = (cr - cl - 2 * 10f * d) / 3f
        val free = h - pad - (segTop + segH + 14f * d) - (2 * bh + 10f * d)
        val top = segTop + segH + 14f * d + free / 2f
        val labels = arrayOf("AUTO", "A/C", "RECIRC", "FRONT DEFROST", "REAR DEFROST", "HEATED WHEEL")
        val lit = booleanArrayOf(snap.climAuto, snap.climAc, !snap.climOuterAir && snap.climSeen, snap.climMaxDefrost, snap.rearDefrost == true, WheelPending.on(snap.wheelHeat))
        val acts = arrayOf<() -> Unit>({ onButton(4) }, { onButton(0) }, { onButton(2) }, { onButton(1) }, { onRear(snap.rearDefrost != true) }, { onWheel() })
        for (i in 0 until 6) {
            val col = i % 3; val row = i / 3
            val br = RectF(cl + col * (bw + 10f * d), top + row * (bh + 10f * d), cl + col * (bw + 10f * d) + bw, top + row * (bh + 10f * d) + bh)
            val a = acts[i]
            mbtn(c, br, labels[i], lit[i]) { if (enabled()) a() else blocked() }
        }
    }

    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) return true
        if (e.actionMasked == android.view.MotionEvent.ACTION_UP) {
            for (h in hits) if (h.r.contains(e.x, e.y)) { h.act(); invalidate(); break }
        }
        return true
    }
}
