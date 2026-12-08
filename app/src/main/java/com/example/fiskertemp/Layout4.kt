package com.example.fiskertemp

import android.content.Context
import android.graphics.*
import android.view.View

/** What Layout 4 shows. Everything is already in the unit the dashboard uses. */
class L4State {
    var speedText = "--"; var unit = "km/h"
    var speedFrac = 0f                       // 0..1 along the speed arc
    var kw: Float? = null                    // battery power, kW (positive = drawing)
    var soc: Int? = null
    var rangeText = "--"; var rangeUnit = "km"
    var outsideText = "--"
    var consText = "--"; var consUnit = "kWh/100km"
    var tripText = "--"; var tripUnit = "km"
    var gear: Int? = null                    // 1 P, 2 N, 3 R, 4 D (6 E, 7 S count as D)
    var ready = false
    var limitText: String? = null; var limitMetric = true
    var driveName: String? = null
    var day = false
    var accent = Color.parseColor("#1F7FC4")
}

/**
 * Layout 4: a digital instrument cluster. The picture is drawn in a 1480 x 560 design space and scaled to fit
 * (kept at its shape, centred), light by day and dark by night.
 */
object Layout4Art {
    const val DW = 1480f; const val DH = 560f
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    private fun wingPath(): Path {
        val w = Path()
        w.moveTo(0f, 274f); w.lineTo(0f, 458f); w.quadTo(0f, 476f, 30f, 476f); w.lineTo(636f, 484f); w.quadTo(668f, 484f, 666f, 452f)
        w.lineTo(660f, 378f); w.quadTo(654f, 334f, 606f, 318f); w.lineTo(44f, 268f); w.quadTo(0f, 264f, 0f, 274f); w.close()
        return w
    }

    fun draw(c: Canvas, W: Float, H: Float, s: L4State) {
        val k = minOf(W / DW, H / DH)
        c.save(); c.translate((W - DW * k) / 2f, 0f); c.scale(k, k)      // centred across, kept at the top
        val day = s.day
        val ink = if (day) Color.parseColor("#26313D") else Color.parseColor("#E8EEF5")
        val sub = if (day) Color.parseColor("#5B6876") else Color.parseColor("#9FB0C1")
        val wingTop = if (day) Color.parseColor("#F6F8F9") else Color.parseColor("#1B2733")
        val wingBot = if (day) Color.parseColor("#DBE1E6") else Color.parseColor("#101922")
        val wingLine = if (day) Color.parseColor("#C9D2D9") else Color.parseColor("#2A3A4A")
        val dot = if (day) Color.parseColor("#C3CCD4") else Color.parseColor("#2C3C4C")
        val faint = if (day) Color.parseColor("#CDD5DC") else Color.parseColor("#233140")
        val red = Color.parseColor("#D33A30")
        val green = if (day) Color.parseColor("#2E9E1F") else Color.parseColor("#7CFF3A")

        // side wings, with a fine dotted texture
        for (mirror in listOf(false, true)) {
            c.save(); if (mirror) { c.translate(DW, 0f); c.scale(-1f, 1f) }
            val w = wingPath()
            p.reset(); p.isAntiAlias = true; p.shader = LinearGradient(0f, 268f, 0f, 484f, wingTop, wingBot, Shader.TileMode.CLAMP); p.style = Paint.Style.FILL
            c.drawPath(w, p); p.shader = null
            c.save(); c.clipPath(w)
            p.color = dot; for (yy in 270 until 486 step 12) for (xx in 2 until 670 step 12) c.drawCircle(xx.toFloat() + (if ((yy / 12) % 2 == 0) 0f else 6f), yy.toFloat(), 1.3f, p)
            c.restore()
            p.style = Paint.Style.STROKE; p.strokeWidth = 2f; p.color = wingLine; c.drawPath(w, p)
            c.restore()
        }

        // power sweep on the right wing: from the centre line, drawing to the right, regen to the left, 0 at the middle
        run {
            val kw = s.kw
            p.reset(); p.isAntiAlias = true; p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND; p.strokeWidth = 6f
            p.color = faint
            path.reset(); path.moveTo(820f, 404f); path.quadTo(1000f, 396f, 1230f, 330f); path.lineTo(1330f, 300f)
            c.drawPath(path, p)
            if (kw != null) {
                val f = if (kw >= 0f) Math.sqrt((kw / 250.0).coerceIn(0.0, 1.0)).toFloat() else Math.sqrt((-kw / 80.0).coerceIn(0.0, 1.0)).toFloat()
                if (f > 0.01f) {
                    p.color = if (kw >= 0f) s.accent else Color.parseColor("#3FD29A")
                    val pm = PathMeasure(path, false); val seg = Path(); pm.getSegment(0f, pm.length * f, seg, true); c.drawPath(seg, p)
                }
            }
        }

        // the road: faded at the horizon, lane edges, our lane
        p.reset(); p.isAntiAlias = true; p.style = Paint.Style.FILL
        p.shader = LinearGradient(0f, 262f, 0f, 484f, intArrayOf(Color.argb(0, 214, 221, 227), if (day) Color.parseColor("#D6DDE3") else Color.parseColor("#1A2530"), if (day) Color.parseColor("#C3CCD4") else Color.parseColor("#121B24")), floatArrayOf(0f, .25f, 1f), Shader.TileMode.CLAMP)
        path.reset(); path.moveTo(712f, 262f); path.lineTo(768f, 262f); path.lineTo(984f, 484f); path.lineTo(496f, 484f); path.close(); c.drawPath(path, p); p.shader = null
        p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND
        p.strokeWidth = 3f; p.color = if (day) Color.parseColor("#B5C0CA") else Color.parseColor("#33465A")
        c.drawLine(714f, 262f, 548f, 484f, p); c.drawLine(766f, 262f, 932f, 484f, p)
        p.strokeWidth = 5f; p.color = if (day) Color.parseColor("#34506B") else s.accent
        c.drawLine(728f, 262f, 636f, 484f, p); c.drawLine(752f, 262f, 844f, 484f, p)
        p.strokeWidth = 3f; p.strokeCap = Paint.Cap.BUTT; p.color = if (day) Color.parseColor("#A9B5C0") else Color.parseColor("#3A4C5E")
        p.pathEffect = DashPathEffect(floatArrayOf(16f, 22f), 0f); c.drawLine(740f, 262f, 740f, 484f, p); p.pathEffect = null

        // the car, from behind
        p.reset(); p.isAntiAlias = true; p.style = Paint.Style.FILL
        p.color = Color.argb(if (day) 46 else 120, 0, 0, 0); c.drawOval(RectF(649f, 414f, 805f, 438f), p)
        val car = Path(); car.moveTo(668f, 420f); car.lineTo(666f, 372f); car.quadTo(668f, 350f, 690f, 344f); car.lineTo(764f, 344f); car.quadTo(786f, 350f, 788f, 372f); car.lineTo(786f, 420f); car.quadTo(786f, 428f, 778f, 428f); car.lineTo(676f, 428f); car.quadTo(668f, 428f, 668f, 420f); car.close()
        p.color = if (day) Color.parseColor("#F7F9FA") else Color.parseColor("#D8E1EA"); c.drawPath(car, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 2f; p.color = if (day) Color.parseColor("#B9C3CC") else Color.parseColor("#8CA0B3"); c.drawPath(car, p)
        p.style = Paint.Style.FILL; p.color = Color.parseColor("#26323F")
        val glass = Path(); glass.moveTo(684f, 350f); glass.lineTo(770f, 350f); glass.quadTo(778f, 352f, 780f, 368f); glass.lineTo(676f, 368f); glass.quadTo(678f, 352f, 684f, 350f); glass.close(); c.drawPath(glass, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 5f; p.strokeCap = Paint.Cap.ROUND
        p.color = if (s.ready || s.gear == 3) Color.parseColor("#E8473B") else Color.parseColor("#9B3A34"); c.drawLine(674f, 386f, 782f, 386f, p)
        p.style = Paint.Style.FILL; p.color = if (day) Color.parseColor("#CFD7DE") else Color.parseColor("#6E7F90")
        c.drawRoundRect(RectF(676f, 406f, 702f, 415f), 4f, 4f, p); c.drawRoundRect(RectF(752f, 406f, 778f, 415f), 4f, 4f, p)

        // top: speed limit, gear, telltales
        run {
            p.reset(); p.isAntiAlias = true
            val lim = s.limitText
            p.style = Paint.Style.FILL; p.color = Color.WHITE; c.drawCircle(453f, 47f, 33f, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = 6f; p.color = red; c.drawCircle(453f, 47f, 30f, p)
            p.style = Paint.Style.FILL; p.color = Color.parseColor("#26313D"); p.textAlign = Paint.Align.CENTER; p.typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
            p.textSize = if (lim != null && lim.length > 2) 26f else 32f
            c.drawText(lim ?: "--", 453f, 47f + (if (lim != null && lim.length > 2) 9f else 11f), p)
            // gear column: D N R above, P beside
            p.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD); p.textAlign = Paint.Align.LEFT
            val g = when (s.gear) { 1 -> 'P'; 2 -> 'N'; 3 -> 'R'; 4, 6, 7 -> 'D'; else -> ' ' }
            p.textSize = 17f
            for ((i, ch) in listOf('D', 'N', 'R').withIndex()) { p.color = if (ch == g) ink else sub; p.alpha = if (ch == g) 255 else 150; c.drawText(ch.toString(), 502f, 44f + i * 21f, p) }
            p.textSize = 36f; p.alpha = 255; p.color = if (g == 'P') ink else sub; if (g != 'P') p.alpha = 150
            c.drawText("P", 528f, 86f, p); p.alpha = 255
            // telltales: lane lines, car, turn arrow, info
            p.style = Paint.Style.STROKE; p.strokeWidth = 4f; p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND; p.color = s.accent; p.typeface = Typeface.DEFAULT
            val t = Path()
            t.moveTo(596f, 76f); t.lineTo(604f, 42f); t.lineTo(628f, 42f); t.lineTo(636f, 76f); t.close(); c.drawPath(t, p); c.drawLine(606f, 56f, 626f, 56f, p)
            t.reset(); t.moveTo(672f, 76f); t.lineTo(672f, 58f); t.quadTo(672f, 50f, 680f, 50f); t.lineTo(700f, 50f); t.quadTo(708f, 50f, 708f, 58f); t.lineTo(708f, 76f); t.close(); c.drawPath(t, p)
            c.drawCircle(681f, 68f, 3f, p); c.drawCircle(699f, 68f, 3f, p)
            t.reset(); t.moveTo(744f, 78f); t.lineTo(744f, 56f); t.lineTo(766f, 56f); c.drawPath(t, p); c.drawLine(758f, 46f, 770f, 56f, p); c.drawLine(758f, 66f, 770f, 56f, p)
            c.drawCircle(804f, 62f, 16f, p); c.drawLine(804f, 58f, 804f, 72f, p)
            // lights
            p.color = green; c.drawLine(848f, 54f, 864f, 54f, p); c.drawLine(848f, 62f, 864f, 62f, p); c.drawLine(848f, 70f, 864f, 70f, p)
            t.reset(); t.moveTo(848f, 48f); t.quadTo(836f, 62f, 848f, 76f); c.drawPath(t, p)
        }

        // speed (left) and range (right)
        run {
            p.reset(); p.isAntiAlias = true; p.style = Paint.Style.FILL; p.textAlign = Paint.Align.LEFT
            p.typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD); p.color = s.accent; p.textSize = 150f
            val sw = p.measureText(s.speedText)
            c.drawText(s.speedText, 176f, 268f, p)
            p.typeface = Typeface.create("sans-serif", Typeface.NORMAL); p.color = sub; p.textSize = 28f
            c.drawText(s.unit, 176f + sw + 16f, 268f, p)

            // range with a plug
            p.typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD); p.color = ink; p.textSize = 104f
            val rw = p.measureText(s.rangeText)
            p.typeface = Typeface.create("sans-serif", Typeface.NORMAL); p.textSize = 36f
            val uw = p.measureText(s.rangeUnit)
            val right = DW - 160f
            val x0 = right - uw - 12f - rw
            p.typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD); p.color = ink; p.textSize = 104f; c.drawText(s.rangeText, x0, 262f, p)
            p.typeface = Typeface.create("sans-serif", Typeface.NORMAL); p.color = sub; p.textSize = 36f; c.drawText(s.rangeUnit, x0 + rw + 12f, 262f, p)
            // plug
            p.style = Paint.Style.STROKE; p.strokeWidth = 5f; p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND; p.color = s.accent
            val px = x0 - 64f; val py = 190f
            path.reset(); path.moveTo(px, py); path.lineTo(px, py + 22f); path.quadTo(px, py + 34f, px + 12f, py + 34f); path.quadTo(px + 24f, py + 34f, px + 24f, py + 22f); path.lineTo(px + 24f, py)
            path.moveTo(px + 12f, py + 34f); path.lineTo(px + 12f, py + 56f); c.drawPath(path, p)
            p.style = Paint.Style.FILL; p.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); p.color = sub; p.textSize = 20f; p.letterSpacing = 0.06f
            c.drawText("PWR", 1034f, 214f, p)
            p.textAlign = Paint.Align.RIGHT
            val kw = s.kw
            c.drawText(if (kw != null && kw < -0.5f) "REGEN" else "", 1424f, 306f, p)
            p.letterSpacing = 0f
        }

        // bottom strip
        run {
            p.reset(); p.isAntiAlias = true; p.style = Paint.Style.FILL; p.textAlign = Paint.Align.LEFT
            val by = 530f
            var x = 36f
            if (s.ready) { p.color = red; p.typeface = Typeface.create("sans-serif-black", Typeface.BOLD); p.textSize = 17f; p.letterSpacing = 0.1f; c.drawText("READY", x + 40f, by, p); p.letterSpacing = 0f
                p.style = Paint.Style.STROKE; p.strokeWidth = 3.5f; p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND
                val cr = Path(); cr.moveTo(x + 4f, by); cr.lineTo(x + 4f, by - 7f); cr.lineTo(x + 10f, by - 16f); cr.lineTo(x + 26f, by - 16f); cr.lineTo(x + 32f, by - 7f); cr.lineTo(x + 32f, by); cr.close(); c.drawPath(cr, p)
                p.style = Paint.Style.FILL }
            x += 152f
            p.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD); p.color = ink; p.textSize = 24f
            val soc = s.soc?.toString() ?: "--"; c.drawText(soc, x, by, p); val sw = p.measureText(soc)
            p.typeface = Typeface.DEFAULT; p.color = sub; p.textSize = 16f; c.drawText("%", x + sw + 3f, by, p)
            val bx = x + sw + 30f
            p.style = Paint.Style.STROKE; p.strokeWidth = 2.5f; p.color = sub; c.drawRoundRect(RectF(bx, by - 18f, bx + 66f, by - 2f), 4f, 4f, p)
            p.style = Paint.Style.FILL; p.color = if ((s.soc ?: 100) <= 15) red else s.accent
            c.drawRect(bx + 3f, by - 15f, bx + 3f + 60f * ((s.soc ?: 0) / 100f), by - 5f, p)
            // drive mode and outside temperature
            p.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); p.color = sub; p.textSize = 18f
            if (s.driveName != null) c.drawText(s.driveName!!, 430f, by, p)
            p.color = ink; p.textSize = 24f; c.drawText(s.outsideText, 560f, by, p)
            // consumption scale
            val sx = 700f
            p.color = faint; c.drawRoundRect(RectF(sx, by - 19f, sx + 300f, by - 13f), 3f, 3f, p)
            val cons = s.consText.toFloatOrNull()
            if (cons != null) { p.color = s.accent; c.drawRoundRect(RectF(sx, by - 19f, sx + 300f * (cons / 40f).coerceIn(0f, 1f), by - 13f), 3f, 3f, p) }
            p.color = sub; p.textSize = 14f; p.typeface = Typeface.DEFAULT
            for ((i, t) in listOf("0", "10", "20", "30", "40").withIndex()) c.drawText(t, sx + i * 75f - (if (i == 0) 0f else 5f), by + 12f, p)
            p.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); p.color = ink; p.textSize = 22f
            c.drawText(s.consText, 1030f, by, p)
            val cw = p.measureText(s.consText); p.color = sub; p.textSize = 14f; c.drawText(s.consUnit, 1030f + cw + 6f, by, p)
            p.textAlign = Paint.Align.RIGHT; p.color = ink; p.textSize = 24f; p.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            val tu = " " + s.tripUnit
            p.textSize = 14f; val tw = p.measureText(tu); p.textSize = 24f
            c.drawText(s.tripText, DW - 36f - tw - 2f, by, p)
            p.textSize = 14f; p.color = sub; p.typeface = Typeface.DEFAULT; c.drawText(tu, DW - 36f, by, p)
        }
        c.restore()
    }
}

class Layout4View(ctx: Context) : View(ctx) {
    val st = L4State()
    override fun onDraw(c: Canvas) { Layout4Art.draw(c, width.toFloat(), height.toFloat(), st) }
}
