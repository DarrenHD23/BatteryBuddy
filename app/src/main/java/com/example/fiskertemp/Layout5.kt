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

    /** The cards to put a plate behind, in any order; asked for on every frame, so it must be cheap. */
    var plates: () -> List<Plate> = { emptyList() }
    var accent: Int = Color.parseColor("#F5A623")
    var barH = 46          // dp, the status bar along the top
    var stripH = 66        // dp, the recessed strip along the bottom
    var showBar = true
    var showStrip = true

    private val d = ctx.resources.displayMetrics.density
    private fun dp(x: Float) = x * d
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD_ITALIC); letterSpacing = 0.05f }
    private val rects = ArrayList<RectF>()
    private var sig = 0L
    private val loc = IntArray(2)

    init {
        setWillNotDraw(false)
        viewTreeObserver.addOnPreDrawListener {
            // cards move by translation while being dragged: redraw whenever any plate's box (or the size of this view) changed
            val s = signature()
            if (s != sig) { sig = s; invalidate() }
            true
        }
    }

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
        return h * 31 + width * 7 + height + (if (showBar) 1 else 0) + (if (showStrip) 2 else 0)
    }

    private fun brushed(c: Canvas, r: RectF, rad: Float, top: Int, bottom: Int) {
        p.style = Paint.Style.FILL; p.shader = LinearGradient(0f, r.top, 0f, r.bottom, top, bottom, Shader.TileMode.CLAMP)
        c.drawRoundRect(r, rad, rad, p); p.shader = null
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
        val clip = Path().apply { addRoundRect(RectF(r.left, top, r.right, bot + dp(6f)), floatArrayOf(dp(16f), dp(16f), dp(16f), dp(16f), 0f, 0f, 0f, 0f), Path.Direction.CW) }
        c.clipPath(clip)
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
        p.shader = LinearGradient(0f, 0f, 0f, h, Color.parseColor("#2D3339"), Color.parseColor("#22272C"), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, p); p.shader = null
        p.color = Color.argb(10, 255, 255, 255); p.strokeWidth = 1f
        var x = 0f; while (x < w) { c.drawLine(x, 0f, x, h, p); x += dp(3f) }
        if (showBar) recessed(c, RectF(dp(6f), dp(3f), w - dp(6f), dp(3f + barH)), dp(14f))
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
                if (o.bottom > r.top - lh - dp(2f) && o.bottom <= r.top + dp(1f) && o.right > r.left && o.left < r.right) room = false
                if (barVisibleOverlap(r.top - lh)) room = false
            }
            val full = RectF(r); if (room) full.top = r.top - lh
            raised(c, full, dp(16f))
            if (room) label(c, full, pl.title, pl.tag, lh)
        }
    }

    private fun barVisibleOverlap(y: Float) = showBar && y < dp(3f + barH + 2f)
}
