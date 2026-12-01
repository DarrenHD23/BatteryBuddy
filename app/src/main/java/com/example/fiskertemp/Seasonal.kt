package com.example.fiskertemp

// ---------------------------------------------------------------------------
// Seasonal extras (drawn here).
// ---------------------------------------------------------------------------

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import java.util.Calendar
import kotlin.math.cos
import kotlin.math.sin

object Seasonal {
    /** On for one drive (or until the app stops). */
    @Volatile var active = false
    /** Which extra the tap turned on (0 or 1), and which one the next small picture will be. */
    @Volatile var mode = 0
    @Volatile var pending = 0

    fun season(): Boolean {
        val c = Calendar.getInstance()
        val m = c.get(Calendar.MONTH)
        val d = c.get(Calendar.DAY_OF_MONTH)
        return (m == Calendar.NOVEMBER && d >= 30) || m == Calendar.DECEMBER || (m == Calendar.JANUARY && d <= 6)
    }

    private val COL = intArrayOf(Color.rgb(255, 77, 77), Color.rgb(255, 216, 74), Color.rgb(77, 210, 255), Color.rgb(109, 255, 138), Color.rgb(255, 141, 225))
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val LIGHTS = floatArrayOf(-12f, -6f, 10f, -14f, -4f, 8f, 14f, 16f, -18f, 26f, 6f, 28f, 0f, -26f, -8f, -20f, 16f, 2f, -22f, 14f, -10f, 34f, 20f, 30f, 2f, 18f, -14f, 6f, 8f, -4f)

    /** A blinking bulb of colour [i] (each one blinks on its own beat). */
    fun bulb(c: Canvas, x: Float, y: Float, r: Float, i: Int) {
        val t = SystemClock.uptimeMillis() / 1000f
        val a = (0.35f + 0.65f * (0.5f + 0.5f * sin(t * 5f + i * 1.3f))).coerceIn(0f, 1f)
        p.style = Paint.Style.FILL
        p.color = COL[i % COL.size]
        p.alpha = (90 * a).toInt()
        c.drawCircle(x, y, r * 2f, p)
        p.color = COL[i % COL.size]
        p.alpha = (255 * a).toInt()
        c.drawCircle(x, y, r, p)
        p.alpha = 255
    }

    /** A tree with a star and [nLights] blinking bulbs, centred at x on its middle (about 92 units tall at scale 1). */
    fun tree(c: Canvas, x: Float, y: Float, s: Float, nLights: Int) {
        c.save(); c.translate(x, y); c.scale(s, s)
        p.style = Paint.Style.FILL; p.color = Color.rgb(107, 68, 35); c.drawRect(-4f, 34f, 4f, 44f, p)
        path.reset()
        path.moveTo(0f, -40f); path.lineTo(20f, -8f); path.lineTo(8f, -8f); path.lineTo(26f, 20f); path.lineTo(10f, 20f); path.lineTo(30f, 38f)
        path.lineTo(-30f, 38f); path.lineTo(-10f, 20f); path.lineTo(-26f, 20f); path.lineTo(-8f, -8f); path.lineTo(-20f, -8f); path.close()
        p.color = Color.rgb(31, 138, 76); c.drawPath(path, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 1.5f; p.color = Color.rgb(20, 106, 56); c.drawPath(path, p)
        p.style = Paint.Style.FILL
        for (i in 0 until nLights) { val k = (i % (LIGHTS.size / 2)) * 2; bulb(c, LIGHTS[k], LIGHTS[k + 1], 2.5f, i) }
        path.reset()
        for (i in 0 until 10) {
            val r = if (i % 2 == 0) 7.5f else 3.3f
            val a = -Math.PI / 2 + i * Math.PI / 5
            val px = (r * cos(a)).toFloat(); val py = -46f + (r * sin(a)).toFloat()
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        path.close()
        p.color = Color.rgb(255, 216, 74); c.drawPath(path, p)
        c.restore()
    }

    private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }

    /** A wrapped present sitting on the ground at (x, y). */
    fun gift(c: Canvas, x: Float, y: Float, s: Float, col: Int) {
        c.save(); c.translate(x, y); c.scale(s, s)
        p.style = Paint.Style.FILL; p.color = col; c.drawRoundRect(-10f, -20f, 10f, 0f, 2f, 2f, p)
        p.color = Color.rgb(255, 233, 168); c.drawRect(-2f, -20f, 2f, 0f, p); c.drawRect(-10f, -12f, 10f, -8f, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 2f; p.strokeCap = Paint.Cap.ROUND
        c.drawLine(0f, -20f, -6f, -26f, p); c.drawLine(0f, -20f, 6f, -26f, p)
        p.style = Paint.Style.FILL
        c.restore()
    }

    /**
     * A little elf facing us, feet at (x, y), about 130 units tall (about 160 wide with the sign) at scale [f]; [t] is the time in seconds
     * (the sign waves). With [sign] it holds up a board and has two presents at its feet.
     */
    fun elf(c: Canvas, x: Float, y: Float, f: Float, t: Float, sign: Boolean) {
        c.save(); c.translate(x, y); c.scale(f, f)
        val skin = Color.rgb(244, 207, 164); val green = Color.rgb(47, 158, 86); val red = Color.rgb(216, 50, 59)
        if (sign) { gift(c, -52f, 0f, 0.9f, Color.rgb(216, 50, 59)); gift(c, 54f, 0f, 0.8f, Color.rgb(58, 141, 222)) }
        p.style = Paint.Style.FILL; p.color = Color.rgb(122, 74, 34)
        path.reset(); path.moveTo(-16f, 0f); path.quadTo(-26f, -4f, -30f, -14f); path.quadTo(-22f, -12f, -14f, -16f); path.close(); c.drawPath(path, p)
        path.reset(); path.moveTo(16f, 0f); path.quadTo(26f, -4f, 30f, -14f); path.quadTo(22f, -12f, 14f, -16f); path.close(); c.drawPath(path, p)
        p.color = Color.WHITE; c.drawRect(-13f, -50f, -3f, -10f, p); c.drawRect(3f, -50f, 13f, -10f, p)
        p.color = red
        for (yy in intArrayOf(-42, -28, -14)) { c.drawRect(-13f, yy.toFloat(), -3f, yy + 6f, p); c.drawRect(3f, yy.toFloat(), 13f, yy + 6f, p) }
        path.reset(); path.moveTo(-20f, -48f); path.lineTo(20f, -48f); path.lineTo(24f, -84f); path.lineTo(-24f, -84f); path.close()
        p.color = green; c.drawPath(path, p)
        p.color = Color.rgb(255, 216, 74); c.drawRect(-22f, -62f, 22f, -56f, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 7f; p.strokeCap = Paint.Cap.ROUND; p.color = green
        c.drawLine(-22f, -80f, -38f, -62f, p)
        p.style = Paint.Style.FILL; p.color = skin; c.drawCircle(-38f, -62f, 4f, p)
        if (sign) {
            c.save(); c.rotate(14f * sin(t * 5f), 24f, -80f)
            p.style = Paint.Style.STROKE; p.strokeWidth = 7f; p.color = green; c.drawLine(24f, -80f, 40f, -104f, p)
            p.strokeWidth = 3f; p.color = Color.rgb(122, 74, 34); c.drawLine(40f, -104f, 70f, -136f, p)
            p.style = Paint.Style.FILL; p.color = Color.WHITE; c.drawRoundRect(22f, -178f, 118f, -136f, 5f, 5f, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = 3f; p.color = red; c.drawRoundRect(25f, -175f, 115f, -139f, 4f, 4f, p)
            p.style = Paint.Style.FILL
            tp.color = red; tp.textSize = 15f; c.drawText("SLOW DOWN", 70f, -158f, tp)
            tp.textSize = 10.5f; c.drawText("MERRY CHRISTMAS", 70f, -145f, tp)
            p.color = skin; c.drawCircle(40f, -104f, 4f, p)
            c.restore()
        } else {
            p.style = Paint.Style.STROKE; p.strokeWidth = 7f; p.color = green; c.drawLine(22f, -80f, 38f, -62f, p)
            p.style = Paint.Style.FILL; p.color = skin; c.drawCircle(38f, -62f, 4f, p)
        }
        p.style = Paint.Style.FILL; p.color = skin; c.drawCircle(0f, -98f, 15f, p)
        path.reset(); path.moveTo(-15f, -100f); path.lineTo(-25f, -106f); path.lineTo(-20f, -94f); path.close(); c.drawPath(path, p)
        path.reset(); path.moveTo(15f, -100f); path.lineTo(25f, -106f); path.lineTo(20f, -94f); path.close(); c.drawPath(path, p)
        path.reset(); path.moveTo(-17f, -104f); path.quadTo(0f, -128f, 17f, -104f); path.quadTo(0f, -112f, -17f, -104f); path.close()
        p.color = red; c.drawPath(path, p)
        path.reset(); path.moveTo(0f, -122f); path.quadTo(18f, -140f, 30f, -120f)
        p.style = Paint.Style.STROKE; p.strokeWidth = 8f; c.drawPath(path, p)
        p.style = Paint.Style.FILL; p.color = Color.rgb(255, 216, 74); c.drawCircle(31f, -118f, 4f, p)
        p.color = Color.rgb(34, 34, 34); c.drawCircle(-5f, -99f, 2f, p); c.drawCircle(5f, -99f, 2f, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 1.8f
        path.reset(); path.moveTo(-7f, -92f); path.quadTo(0f, -85f, 7f, -92f); c.drawPath(path, p)
        p.strokeWidth = 1.6f; c.drawLine(-9f, -104f, -4f, -102f, p); c.drawLine(9f, -104f, 4f, -102f, p)
        p.style = Paint.Style.FILL
        c.restore()
    }

    /** An animal seen from behind, centred on its middle. */
    private fun deer(c: Canvas, x: Float, y: Float, s: Float) {
        c.save(); c.translate(x, y); c.scale(s, s)
        p.style = Paint.Style.FILL; p.color = Color.rgb(107, 68, 35)
        c.drawRect(-6f, 8f, -3f, 16f, p); c.drawRect(3f, 8f, 6f, 16f, p)
        p.color = Color.rgb(138, 90, 53)
        c.drawOval(-9f, -11f, 9f, 11f, p)
        c.drawCircle(0f, -12f, 5.5f, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 2f; p.strokeCap = Paint.Cap.ROUND; p.color = Color.rgb(201, 162, 122)
        c.drawLine(-3f, -16f, -10f, -28f, p); c.drawLine(-7f, -23f, -13f, -24f, p)
        c.drawLine(3f, -16f, 10f, -28f, p); c.drawLine(7f, -23f, 13f, -24f, p)
        p.style = Paint.Style.FILL
        c.restore()
    }

    /**
     * A sleigh seen from behind, with four animals ahead of it (further up the screen). The sleigh's rear edge is at (x, y);
     * the whole thing is about 68 units wide and 100 tall at scale [f].
     */
    fun sleigh(c: Canvas, x: Float, y: Float, f: Float) {
        c.save(); c.translate(x, y); c.scale(f, f)
        // the far pair first
        deer(c, -24f, -58f, 0.95f); deer(c, 24f, -58f, 0.95f)
        deer(c, -24f, -28f, 1f); deer(c, 24f, -28f, 1f)
        // harness lines
        p.style = Paint.Style.STROKE; p.strokeWidth = 1.5f; p.strokeCap = Paint.Cap.ROUND; p.color = Color.rgb(217, 180, 90)
        c.drawLine(-24f, -46f, -24f, -38f, p); c.drawLine(24f, -46f, 24f, -38f, p)
        c.drawLine(-24f, -18f, -14f, 2f, p); c.drawLine(24f, -18f, 14f, 2f, p)
        p.style = Paint.Style.FILL
        // the sleigh
        path.reset()
        path.moveTo(-30f, 0f); path.lineTo(30f, 0f); path.lineTo(30f, 22f); path.quadTo(30f, 32f, 18f, 32f); path.lineTo(-18f, 32f); path.quadTo(-30f, 32f, -30f, 22f); path.close()
        p.color = Color.rgb(200, 37, 45); c.drawPath(path, p)
        // the driver from behind
        p.color = Color.rgb(163, 29, 36); c.drawRoundRect(-12f, -4f, 12f, 8f, 5f, 5f, p)
        p.color = Color.rgb(244, 244, 244); c.drawCircle(0f, -9f, 9f, p)
        path.reset(); path.moveTo(-10f, -11f); path.quadTo(0f, -34f, 10f, -11f); path.close()
        p.color = Color.rgb(200, 37, 45); c.drawPath(path, p)
        p.color = Color.WHITE; c.drawCircle(0f, -27f, 3.2f, p)
        // gold runner and blinking bulbs
        p.style = Paint.Style.STROKE; p.strokeWidth = 3.5f; p.strokeCap = Paint.Cap.ROUND; p.color = Color.rgb(217, 180, 90)
        c.drawLine(-34f, 38f, 34f, 38f, p)
        p.style = Paint.Style.FILL
        for (i in 0 until 5) bulb(c, -24f + i * 12f, 34f, 2.2f, i)
        c.restore()
    }
}

/** Falling snow over a rectangle: [n] flakes of different sizes and speeds, drifting a little from side to side. */
class Snow(private val n: Int) {
    private val x = FloatArray(n) { (it * 0.6180339f) % 1f }
    private val y = FloatArray(n) { (it * 2.6737f) % 1f }
    private val sz = FloatArray(n) { 1.2f + (it % 4) * 0.7f }
    private val sp = FloatArray(n) { 0.07f + (it % 5) * 0.03f }
    private var last = 0L
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }

    fun draw(c: Canvas, w: Float, h: Float, top: Float, density: Float) {
        val now = SystemClock.uptimeMillis()
        val dt = if (last == 0L) 0f else ((now - last) / 1000f).coerceIn(0f, 0.1f)
        last = now
        val t = now / 1000f
        val hh = h - top
        if (hh <= 0f) return
        for (i in 0 until n) {
            y[i] += sp[i] * dt
            if (y[i] > 1f) y[i] -= 1f
            val cx = (x[i] + 0.012f * sin(t * 0.8f + i)) * w
            val cy = top + y[i] * hh
            p.alpha = 110 + (i % 3) * 45
            c.drawCircle(cx, cy, sz[i] * density * 0.8f, p)
        }
    }
}

/** A small tappable picture the host shows now and then. */
class SeasonalTreeView(ctx: Context) : View(ctx) {
    override fun onDraw(c: Canvas) {
        val s = minOf(width, height) / 96f
        if (Seasonal.pending == 1) Seasonal.elf(c, width / 2f, height * 0.92f, minOf(width, height) / 175f, SystemClock.uptimeMillis() / 1000f, false)
        else Seasonal.tree(c, width / 2f, height * 0.5f, s, 12)
        if (isShown) postInvalidateDelayed(60)
    }
}

/** A scene behind the 3D car in the full-screen view. */
class SeasonalSceneView(ctx: Context) : View(ctx) {
    private val snow = Snow(70)
    private val ground = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(30, 207, 227, 255) }
    private val trees = floatArrayOf(0.08f, 0.78f, 1.3f, 0.17f, 0.92f, 1.1f, 0.90f, 0.78f, 1.3f, 0.82f, 0.92f, 1.1f, 0.06f, 0.45f, 1.0f, 0.94f, 0.45f, 1.0f, 0.27f, 0.83f, 0.8f, 0.72f, 0.84f, 0.8f)

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val k = h / 400f
        val t = SystemClock.uptimeMillis() / 1000f
        c.drawOval(w * 0.04f, h * 0.65f, w * 0.96f, h * 0.91f, ground)
        if (Seasonal.mode == 1) {
            val cols = intArrayOf(Color.rgb(216, 50, 59), Color.rgb(58, 141, 222), Color.rgb(47, 158, 86), Color.rgb(255, 216, 74))
            val gp = floatArrayOf(0.09f, 0.78f, 0.09f, 0.93f, 0.91f, 0.78f, 0.91f, 0.93f, 0.06f, 0.46f, 0.94f, 0.46f, 0.27f, 0.88f, 0.73f, 0.89f)
            var q = 0
            while (q < gp.size) { Seasonal.gift(c, gp[q] * w, gp[q + 1] * h, 2.2f * k, cols[(q / 2) % cols.size]); q += 2 }
        } else {
            var i = 0
            while (i < trees.size) { Seasonal.tree(c, trees[i] * w, trees[i + 1] * h, trees[i + 2] * k, 8); i += 3 }
        }
        // the ring of lights on the ground round the car
        val n = 40
        for (j in 0 until n) {
            val a = j * 2.0 * Math.PI / n
            Seasonal.bulb(c, w * 0.5f + (w * 0.25f * cos(a)).toFloat(), h * 0.60f + (h * 0.19f * sin(a)).toFloat(), 4.2f * k, j)
        }
        if (Seasonal.mode == 1) {
            // hops from side to side, waving the sign
            val hop = Math.abs(sin(t * 4.4f)) * 7f * k
            Seasonal.elf(c, w * 0.5f - 40f * k + w * 0.07f * sin(t * 2.2f), h * 0.40f - hop, k * 0.95f, t, true)
        } else Seasonal.sleigh(c, w * 0.5f, h * 0.26f, 1.3f * k)
        snow.draw(c, w, h, 0f, resources.displayMetrics.density)
        postInvalidateDelayed(40)
    }
}
