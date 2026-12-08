package com.example.fiskertemp

import android.content.Context
import android.graphics.*
import android.view.Gravity
import android.view.View

/** One other road user, already smoothed, ready to draw. gap = metres ahead of our front bumper, lat = metres right of our centre line. */
class L4Obj(var gap: Float, var lat: Float, var w: Float, var cls: Int, var brake: Boolean, var onc: Boolean, var alpha: Float = 0f, var on: Boolean = true, var gapS: Float = gap, var latS: Float = lat)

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
    var speedKmh = 0f
    var dashOff = 0f                         // how far the road markings have scrolled, in metres (0..period)
    val objs = ArrayList<L4Obj>()            // the car ahead and the others around, smoothed
    var day = false
    var accent = Color.parseColor("#1F7FC4")
    var bend = 0f                            // the road ahead: degrees, + = bends right (about +-30 at most)
    var rhd = false                          // right-hand drive: the speed sign sits right of the road
    var lightColor = 0                       // traffic light ahead: 1 red, 2 amber, 3 green, 0 none
    var lightDist: String? = null
    var car3d = false                        // the real 3D car is drawn over the picture (so the drawn car is left out)
}

/**
 * Layout 4: a digital instrument cluster. The picture is drawn in a 1480 x 560 design space and scaled to fit
 * (kept at its shape, centred), light by day and dark by night.
 */
object Layout4Art {
    const val DW = 1480f; const val DH = 560f
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    const val PERIOD = 9f                                      // metres from one dash to the next
    /** Screen row of a ground point z metres from the camera (z = 0 is the bottom of the road). */
    fun rowAt(z: Float): Float = 262f + 222f / (1f + z / 6f)
    /** Our own front bumper is about 10.2 m from the camera, which puts it at row 344, the top of our car. */
    private fun rowOfGap(gap: Float): Float = rowAt(gap + 10.2f)
    const val CAR_Y = 428f
    private fun blendC(a: Int, b: Int, f: Float): Int { val g = f.coerceIn(0f, 1f); return Color.rgb((Color.red(a) + (Color.red(b) - Color.red(a)) * g).toInt(), (Color.green(a) + (Color.green(b) - Color.green(a)) * g).toInt(), (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * g).toInt()) }
    private fun withA(c: Int, a: Int) = Color.argb(a, Color.red(c), Color.green(c), Color.blue(c))
    /** How far the road ahead is pushed sideways at screen row y: nothing at and below our car, most at the horizon. */
    fun shiftAt(y: Float, bend: Float): Float { val u = ((CAR_Y - y) / (CAR_Y - 262f)).coerceAtLeast(0f); return bend / 30f * 190f * u * u }
    /** A line down the road, from x0 at the horizon (row 262) to x1 at the bottom (row 484), following the bend. */
    private fun bentLine(c: Canvas, x0: Float, x1: Float, bend: Float) {
        path.reset()
        val n = 14
        for (i in 0..n) { val tt = i / n.toFloat(); val y = 262f + 222f * tt; val x = x0 + (x1 - x0) * tt + shiftAt(y, bend); if (i == 0) path.moveTo(x, y) else path.lineTo(x, y) }
        c.drawPath(path, p)
    }

    private fun drawOther(c: Canvas, o: L4Obj, day: Boolean, bend: Float) {
        val gap = o.gapS.coerceIn(-4f, 60f)
        val y = rowOfGap(gap)
        val t = ((y - 262f) / 222f).coerceIn(0f, 1f)
        val laneW = 2f * (12f + 92f * t)                      // our lane's width on screen at that row
        val rel = when (o.cls) { 1, 8 -> if (o.w in 1.4f..3.2f) o.w / 1.85f else 1.35f; 2 -> 0.4f; 3, 4, 5 -> 0.3f; else -> if (o.w in 1.4f..3.2f) o.w / 1.85f else 1f }
        val w = laneW * 0.62f * rel
        val x = 740f + o.latS / 3.5f * laneW + shiftAt(y, bend)
        val ends = minOf(((60f - gap) / 14f).coerceIn(0f, 1f), ((gap + 4f) / 2f).coerceIn(0f, 1f))
        val a = (o.alpha * ends * 255f).toInt().coerceIn(0, 255)
        if (a < 6 || w < 1.5f) return
        p.reset(); p.isAntiAlias = true; p.style = Paint.Style.FILL
        val body = if (o.onc) (if (day) Color.parseColor("#C9D2DA") else Color.parseColor("#4A5967")) else (if (day) Color.parseColor("#E9EEF2") else Color.parseColor("#B9C6D2"))
        val h = w * when (o.cls) { 1, 8 -> 1.05f; 2 -> 1.2f; 3, 4, 5 -> 1.6f; else -> 0.78f }
        when (o.cls) {
            3, 4, 5 -> {        // a person: a head and a body
                p.color = body; p.alpha = a
                c.drawCircle(x, y - h, w * 0.32f, p); c.drawRoundRect(RectF(x - w * 0.34f, y - h * 0.72f, x + w * 0.34f, y), w * 0.2f, w * 0.2f, p)
            }
            else -> {
                p.color = Color.argb(a * (if (day) 40 else 110) / 255, 0, 0, 0); c.drawOval(RectF(x - w * 0.55f, y - h * 0.10f, x + w * 0.55f, y + h * 0.10f), p)
                p.color = body; p.alpha = a
                c.drawRoundRect(RectF(x - w / 2f, y - h, x + w / 2f, y), w * 0.16f, w * 0.16f, p)
                p.color = Color.parseColor("#26323F"); p.alpha = a
                c.drawRoundRect(RectF(x - w * 0.40f, y - h * 0.90f, x + w * 0.40f, y - h * 0.52f), w * 0.10f, w * 0.10f, p)
                // the rear lights, bright when braking (a car coming toward us shows its headlights instead)
                p.color = if (o.onc) Color.parseColor("#FFF2B0") else if (o.brake) Color.parseColor("#FF3B30") else Color.parseColor("#8E2B27"); p.alpha = a
                val ly = y - h * 0.30f; val lw = w * 0.22f; val lh = maxOf(h * 0.10f, 1.5f)
                c.drawRoundRect(RectF(x - w * 0.44f, ly, x - w * 0.44f + lw, ly + lh), 1.5f, 1.5f, p)
                c.drawRoundRect(RectF(x + w * 0.44f - lw, ly, x + w * 0.44f, ly + lh), 1.5f, 1.5f, p)
            }
        }
    }

    private fun wingPath(): Path {
        val w = Path()
        w.moveTo(0f, 274f); w.lineTo(0f, 458f); w.quadTo(0f, 476f, 30f, 476f); w.lineTo(636f, 484f); w.quadTo(668f, 484f, 666f, 452f)
        w.lineTo(660f, 378f); w.quadTo(654f, 334f, 606f, 318f); w.lineTo(44f, 268f); w.quadTo(0f, 264f, 0f, 274f); w.close()
        return w
    }

    const val M_WINGS = 1; const val M_ROAD = 2; const val M_GEAR = 4; const val M_TELL = 8; const val M_LIGHT = 16; const val M_SIGN = 32; const val M_SPEED = 64; const val M_RANGE = 128
    const val M_READY = 256; const val M_SOC = 512; const val M_DRIVE = 1024; const val M_TEMP = 2048; const val M_SCALE = 4096; const val M_CONS = 8192; const val M_TRIP = 16384
    const val M_ALL = 32767
    /** The part of the design space each separately movable object takes. */
    fun partRect(m: Int, rhd: Boolean): RectF = when (m) {
        M_WINGS -> RectF(0f, 262f, DW, 490f)
        M_ROAD -> RectF(440f, 250f, 1040f, 490f)
        M_GEAR -> RectF(494f, 22f, 548f, 98f)
        M_TELL -> RectF(812f, 30f, 1096f, 92f)
        M_LIGHT -> RectF(696f, 0f, 784f, 130f)
        M_SIGN -> if (rhd) RectF(DW - 610f, 304f, DW - 510f, 400f) else RectF(510f, 304f, 610f, 400f)
        M_SPEED -> RectF(170f, 118f, 560f, 282f)
        M_RANGE -> RectF(900f, 150f, 1334f, 282f)
        M_READY -> RectF(30f, 506f, 184f, 542f)
        M_SOC -> RectF(184f, 500f, 346f, 542f)
        M_DRIVE -> RectF(352f, 508f, 440f, 542f)
        M_TEMP -> RectF(440f, 500f, 530f, 542f)
        M_SCALE -> RectF(552f, 506f, 930f, 548f)
        M_CONS -> RectF(950f, 504f, 1200f, 542f)
        else -> RectF(1230f, 500f, DW - 30f, 542f)      // M_TRIP
    }
    /** The whole cluster, in a W x H box (the thumbnails and the like). */
    fun draw(c: Canvas, W: Float, H: Float, s: L4State) {
        val k = minOf(W / DW, H / DH)
        c.save(); c.translate((W - DW * k) / 2f, 0f); c.scale(k, k)      // centred across, kept at the top
        drawIn(c, s, M_ALL)
        c.restore()
    }
    /** One object, drawn into a view of its own (the view is as big as the part, scaled by k). */
    fun drawPart(c: Canvas, w: Float, h: Float, s: L4State, m: Int) {
        val r = partRect(m, s.rhd)
        val k = w / r.width()
        c.save(); c.clipRect(0f, 0f, w, h); c.scale(k, k); c.translate(-r.left, -r.top)
        drawIn(c, s, m)
        c.restore()
    }
    /** Draws the objects in [m] in the 1480 x 560 design space. */
    private fun drawIn(c: Canvas, s: L4State, m: Int) {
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

        if (m and M_WINGS != 0) {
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

        // the side panels fill with a gradient as the level rises: speed on the left, power on the right
        run {
            val amber = Color.parseColor("#F5A623"); val hot = Color.parseColor("#E5483B"); val regenC = Color.parseColor("#3FD29A")
            fun lvl(f: Float): Int = if (f < 0.6f) blendC(s.accent, amber, f / 0.6f) else blendC(amber, hot, ((f - 0.6f) / 0.4f).coerceIn(0f, 1f))
            val alpha = if (day) 215 else 235
            // left: speed, filling from the road side outward (0 to 180 km/h, 0 to 112 mph)
            run {
                val f = (s.speedKmh / 180f).coerceIn(0f, 1f)
                if (f > 0.004f) {
                    val x1 = 666f; val x0 = x1 - 666f * f
                    c.save(); c.clipPath(wingPath())
                    p.reset(); p.isAntiAlias = true; p.style = Paint.Style.FILL
                    p.shader = LinearGradient(x1, 0f, x0, 0f, Color.argb(30, Color.red(s.accent), Color.green(s.accent), Color.blue(s.accent)), withA(lvl(f), alpha), Shader.TileMode.CLAMP)
                    c.drawRect(x0, 250f, x1 + 4f, 490f, p); p.shader = null
                    c.restore()
                }
            }
            // right: power drawn fills toward the road side (PWR), power given back fills toward the outer edge (CHG); zero is at x = 1290
            run {
                val kw = s.kw
                if (kw != null && Math.abs(kw) > 0.3f) {
                    c.save(); c.translate(DW, 0f); c.scale(-1f, 1f); c.clipPath(wingPath())      // (mirrored: x' = DW - x, zero at x' = 190)
                    p.reset(); p.isAntiAlias = true; p.style = Paint.Style.FILL
                    if (kw > 0f) {
                        val f = Math.sqrt((kw / 250.0).coerceIn(0.0, 1.0)).toFloat()
                        val a = 190f; val b = 190f + 476f * f
                        p.shader = LinearGradient(a, 0f, b, 0f, Color.argb(30, Color.red(s.accent), Color.green(s.accent), Color.blue(s.accent)), withA(lvl(f), alpha), Shader.TileMode.CLAMP)
                        c.drawRect(a - 2f, 250f, b, 490f, p)
                    } else {
                        val f = Math.sqrt((-kw / 80.0).coerceIn(0.0, 1.0)).toFloat()
                        val a = 190f; val b = 190f - 190f * f
                        p.shader = LinearGradient(a, 0f, b, 0f, Color.argb(30, Color.red(regenC), Color.green(regenC), Color.blue(regenC)), withA(regenC, alpha), Shader.TileMode.CLAMP)
                        c.drawRect(b, 250f, a + 2f, 490f, p)
                    }
                    p.shader = null
                    c.restore()
                }
            }
        }
        }
        if (m and M_ROAD != 0) {
        // the road: faded at the horizon, lane edges, our lane
        p.reset(); p.isAntiAlias = true; p.style = Paint.Style.FILL
        p.shader = LinearGradient(0f, 262f, 0f, 484f, intArrayOf(Color.argb(0, 214, 221, 227), if (day) Color.parseColor("#D6DDE3") else Color.parseColor("#1A2530"), if (day) Color.parseColor("#C3CCD4") else Color.parseColor("#121B24")), floatArrayOf(0f, .25f, 1f), Shader.TileMode.CLAMP)
        path.reset()
        run { val n = 14; for (i in 0..n) { val tt = i / n.toFloat(); val y = 262f + 222f * tt; val x = 712f - 216f * tt + shiftAt(y, s.bend); if (i == 0) path.moveTo(x, y) else path.lineTo(x, y) }
            for (i in n downTo 0) { val tt = i / n.toFloat(); val y = 262f + 222f * tt; path.lineTo(768f + 216f * tt + shiftAt(y, s.bend), y) }; path.close() }
        c.drawPath(path, p); p.shader = null
        p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND
        p.strokeWidth = 3f; p.color = if (day) Color.parseColor("#B5C0CA") else Color.parseColor("#33465A")
        bentLine(c, 714f, 548f, s.bend); bentLine(c, 766f, 932f, s.bend)
        p.strokeWidth = 5f; p.color = if (day) Color.parseColor("#34506B") else s.accent
        bentLine(c, 728f, 636f, s.bend); bentLine(c, 752f, 844f, s.bend)
        // road markings that scroll toward us with the car's speed: ground distance z (metres from the camera) maps to the screen row with 1 / (1 + z / 6)
        run {
            p.reset(); p.isAntiAlias = true; p.style = Paint.Style.FILL
            p.color = if (day) Color.parseColor("#A9B5C0") else Color.parseColor("#3A4C5E")
            val per = PERIOD; var z = -s.dashOff
            while (z < 70f) {
                val z1 = z + 3.2f
                if (z1 > 0.3f) {
                    val za = maxOf(z, 0.3f)
                    val ya = rowAt(za); val yb = rowAt(z1)
                    val ta = (ya - 262f) / 222f; val tb = (yb - 262f) / 222f
                    // centre dash
                    val sa = shiftAt(ya, s.bend); val sb = shiftAt(yb, s.bend)
                    path.reset(); path.moveTo(740f + sa - (1f + 3f * ta), ya); path.lineTo(740f + sa + (1f + 3f * ta), ya); path.lineTo(740f + sb + (1f + 3f * tb), yb); path.lineTo(740f + sb - (1f + 3f * tb), yb); path.close()
                    if (ya > 262f) c.drawPath(path, p)
                    // the two outer lane lines, dashed the same way
                    for (sd in intArrayOf(-1, 1)) {
                        val xa = 740f + sa + sd * (26f + 140f * ta); val xb = 740f + sb + sd * (26f + 140f * tb)
                        path.reset(); path.moveTo(xa - (1.2f + 3f * ta), ya); path.lineTo(xa + (1.2f + 3f * ta), ya); path.lineTo(xb + (1.2f + 3f * tb), yb); path.lineTo(xb - (1.2f + 3f * tb), yb); path.close()
                        if (ya > 262f) c.drawPath(path, p)
                    }
                }
                z += per
            }
        }
        // the other road users, farthest first, behind our own car
        run {
            val list = s.objs.sortedBy { it.gapS }.asReversed()
            for (o in list) drawOther(c, o, day, s.bend)
        }

        // the car, from behind
        p.reset(); p.isAntiAlias = true; p.style = Paint.Style.FILL
        p.color = Color.argb(if (day) 46 else 120, 0, 0, 0); c.drawOval(RectF(649f, 414f, 805f, 438f), p)
        if (!s.car3d) {
        val car = Path(); car.moveTo(668f, 420f); car.lineTo(666f, 372f); car.quadTo(668f, 350f, 690f, 344f); car.lineTo(764f, 344f); car.quadTo(786f, 350f, 788f, 372f); car.lineTo(786f, 420f); car.quadTo(786f, 428f, 778f, 428f); car.lineTo(676f, 428f); car.quadTo(668f, 428f, 668f, 420f); car.close()
        p.color = if (day) Color.parseColor("#F7F9FA") else Color.parseColor("#D8E1EA"); c.drawPath(car, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 2f; p.color = if (day) Color.parseColor("#B9C3CC") else Color.parseColor("#8CA0B3"); c.drawPath(car, p)
        p.style = Paint.Style.FILL; p.color = Color.parseColor("#26323F")
        val glass = Path(); glass.moveTo(684f, 350f); glass.lineTo(770f, 350f); glass.quadTo(778f, 352f, 780f, 368f); glass.lineTo(676f, 368f); glass.quadTo(678f, 352f, 684f, 350f); glass.close(); c.drawPath(glass, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 5f; p.strokeCap = Paint.Cap.ROUND
        p.color = if (s.ready || s.gear == 3) Color.parseColor("#E8473B") else Color.parseColor("#9B3A34"); c.drawLine(674f, 386f, 782f, 386f, p)
        p.style = Paint.Style.FILL; p.color = if (day) Color.parseColor("#CFD7DE") else Color.parseColor("#6E7F90")
        c.drawRoundRect(RectF(676f, 406f, 702f, 415f), 4f, 4f, p); c.drawRoundRect(RectF(752f, 406f, 778f, 415f), 4f, 4f, p)
        }
        }
        // top: speed limit, gear, telltales
        if (m and (M_GEAR or M_TELL) != 0) run {
            p.reset(); p.isAntiAlias = true
            if (m and M_GEAR != 0) {
            // gear column: D N R above, P beside
            p.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD); p.textAlign = Paint.Align.LEFT
            val g = when (s.gear) { 1 -> 'P'; 2 -> 'N'; 3 -> 'R'; 4, 6, 7 -> 'D'; else -> ' ' }
            p.textSize = 17f
            for ((i, ch) in listOf('D', 'N', 'R').withIndex()) { p.color = if (ch == g) ink else sub; p.alpha = if (ch == g) 255 else 150; c.drawText(ch.toString(), 502f, 44f + i * 21f, p) }
            p.textSize = 36f; p.alpha = 255; p.color = if (g == 'P') ink else sub; if (g != 'P') p.alpha = 150
            c.drawText("P", 528f, 86f, p); p.alpha = 255
            }
            if (m and M_TELL != 0) {
            // telltales: lane lines, car, turn arrow, info (right of the traffic light)
            c.save(); c.translate(224f, 0f)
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
            c.restore()
            }
        }
        // traffic light, top centre
        if (m and M_LIGHT != 0 && s.lightColor in 1..3) run {
            p.reset(); p.isAntiAlias = true; p.style = Paint.Style.FILL
            val lx = 722f; val ly = 6f; val lw = 36f; val lh = 92f
            p.color = Color.argb(235, 18, 22, 30); c.drawRoundRect(RectF(lx, ly, lx + lw, ly + lh), 11f, 11f, p)
            val cols = intArrayOf(Color.parseColor("#FF3B3B"), Color.parseColor("#FFB020"), Color.parseColor("#2ECC71"))
            for (i in 0..2) {
                val cy = ly + lh * (0.19f + 0.31f * i); val on = s.lightColor == i + 1
                if (on) { p.color = Color.argb(70, Color.red(cols[i]), Color.green(cols[i]), Color.blue(cols[i])); c.drawCircle(lx + lw / 2f, cy, 16f, p) }
                p.color = if (on) cols[i] else Color.argb(60, Color.red(cols[i]), Color.green(cols[i]), Color.blue(cols[i])); c.drawCircle(lx + lw / 2f, cy, 10.5f, p)
            }
            val d = s.lightDist
            if (!d.isNullOrEmpty()) { p.color = sub; p.textAlign = Paint.Align.CENTER; p.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); p.textSize = 20f; c.drawText(d, 740f, ly + lh + 22f, p) }
        }
        // speed limit sign, beside the road (left; right in right-hand drive)
        if (m and M_SIGN != 0) s.limitText?.let { lim ->
            p.reset(); p.isAntiAlias = true
            val cx = if (s.rhd) DW - 560f else 560f; val cy = 352f
            p.textAlign = Paint.Align.CENTER; p.typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
            if (s.limitMetric) {
                p.style = Paint.Style.FILL; p.color = Color.WHITE; c.drawCircle(cx, cy, 42f, p)
                p.style = Paint.Style.STROKE; p.strokeWidth = 8f; p.color = red; c.drawCircle(cx, cy, 38f, p)
                p.style = Paint.Style.FILL; p.color = Color.parseColor("#26313D"); p.textSize = if (lim.length > 2) 34f else 42f
                c.drawText(lim, cx, cy + (if (lim.length > 2) 12f else 15f), p)
            } else {
                val r = RectF(cx - 34f, cy - 44f, cx + 34f, cy + 44f)
                p.style = Paint.Style.FILL; p.color = Color.WHITE; c.drawRoundRect(r, 8f, 8f, p)
                p.style = Paint.Style.STROKE; p.strokeWidth = 3f; p.color = Color.parseColor("#26313D"); c.drawRoundRect(RectF(r.left + 3f, r.top + 3f, r.right - 3f, r.bottom - 3f), 6f, 6f, p)
                p.style = Paint.Style.FILL; p.color = Color.parseColor("#26313D"); p.textSize = 13f; c.drawText("SPEED", cx, cy - 22f, p); c.drawText("LIMIT", cx, cy - 8f, p)
                p.textSize = 40f; c.drawText(lim, cx, cy + 30f, p)
            }
        }

        if (m and M_SPEED != 0) run {
            p.reset(); p.isAntiAlias = true; p.style = Paint.Style.FILL; p.textAlign = Paint.Align.LEFT
            p.typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD); p.color = s.accent; p.textSize = 150f
            val sw = p.measureText(s.speedText)
            c.drawText(s.speedText, 176f, 268f, p)
            p.typeface = Typeface.create("sans-serif", Typeface.NORMAL); p.color = sub; p.textSize = 28f
            c.drawText(s.unit, 176f + sw + 16f, 268f, p)

        }
        if (m and M_RANGE != 0) run {
            p.reset(); p.isAntiAlias = true; p.style = Paint.Style.FILL; p.textAlign = Paint.Align.LEFT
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
        }
        if (m and M_WINGS != 0) run {
            p.reset(); p.isAntiAlias = true; p.textAlign = Paint.Align.LEFT
            p.style = Paint.Style.FILL; p.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); p.color = sub; p.textSize = 20f; p.letterSpacing = 0.06f
            c.drawText("PWR", 1034f, 214f, p)
            p.textAlign = Paint.Align.RIGHT
            val kw = s.kw
            c.drawText(if (kw != null && kw < -0.5f) "REGEN" else "", 1424f, 306f, p)
            p.letterSpacing = 0f
        }
        val by = 530f
        if (m and M_READY != 0 && s.ready) run {
            p.reset(); p.isAntiAlias = true; p.style = Paint.Style.FILL; p.textAlign = Paint.Align.LEFT
            val x = 36f
            p.color = red; p.typeface = Typeface.create("sans-serif-black", Typeface.BOLD); p.textSize = 17f; p.letterSpacing = 0.1f; c.drawText("READY", x + 40f, by, p); p.letterSpacing = 0f
            p.style = Paint.Style.STROKE; p.strokeWidth = 3.5f; p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND
            val cr = Path(); cr.moveTo(x + 4f, by); cr.lineTo(x + 4f, by - 7f); cr.lineTo(x + 10f, by - 16f); cr.lineTo(x + 26f, by - 16f); cr.lineTo(x + 32f, by - 7f); cr.lineTo(x + 32f, by); cr.close(); c.drawPath(cr, p)
        }
        if (m and M_SOC != 0) run {
            p.reset(); p.isAntiAlias = true; p.style = Paint.Style.FILL; p.textAlign = Paint.Align.LEFT
            val x = 188f
            p.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD); p.color = ink; p.textSize = 24f
            val soc = s.soc?.toString() ?: "--"; c.drawText(soc, x, by, p); val sw = p.measureText(soc)
            p.typeface = Typeface.DEFAULT; p.color = sub; p.textSize = 16f; c.drawText("%", x + sw + 3f, by, p)
            val bx = x + sw + 30f
            p.style = Paint.Style.STROKE; p.strokeWidth = 2.5f; p.color = sub; c.drawRoundRect(RectF(bx, by - 18f, bx + 66f, by - 2f), 4f, 4f, p)
            p.style = Paint.Style.FILL; p.color = if ((s.soc ?: 100) <= 15) red else s.accent
            c.drawRect(bx + 3f, by - 15f, bx + 3f + 60f * ((s.soc ?: 0) / 100f), by - 5f, p)
        }
        if (m and M_DRIVE != 0 && s.driveName != null) run {
            p.reset(); p.isAntiAlias = true; p.style = Paint.Style.FILL; p.textAlign = Paint.Align.LEFT
            p.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); p.color = sub; p.textSize = 18f
            c.drawText(s.driveName!!, 360f, by, p)
        }
        if (m and M_TEMP != 0) run {
            p.reset(); p.isAntiAlias = true; p.style = Paint.Style.FILL
            p.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); p.color = ink; p.textSize = 24f; p.textAlign = Paint.Align.RIGHT; c.drawText(s.outsideText, 520f, by, p)
        }
        if (m and M_SCALE != 0) run {
            p.reset(); p.isAntiAlias = true; p.style = Paint.Style.FILL; p.textAlign = Paint.Align.LEFT
            val sx = 562f
            p.color = faint; c.drawRoundRect(RectF(sx, by - 19f, sx + 356f, by - 13f), 3f, 3f, p)
            val cons = s.consText.toFloatOrNull()
            if (cons != null) { p.color = s.accent; c.drawRoundRect(RectF(sx, by - 19f, sx + 356f * (cons / 60f).coerceIn(0f, 1f), by - 13f), 3f, 3f, p) }
            p.color = sub; p.textSize = 14f; p.typeface = Typeface.DEFAULT
            for ((i, t) in listOf("0", "20", "40", "60").withIndex()) { p.textAlign = if (i == 0) Paint.Align.LEFT else if (i == 3) Paint.Align.RIGHT else Paint.Align.CENTER; c.drawText(t, sx + i * 356f / 3f, by + 12f, p) }
        }
        if (m and M_CONS != 0) run {
            p.reset(); p.isAntiAlias = true; p.style = Paint.Style.FILL; p.textAlign = Paint.Align.LEFT
            p.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); p.color = ink; p.textSize = 22f
            c.drawText(s.consText, 960f, by, p)
            val cw = p.measureText(s.consText); p.color = sub; p.textSize = 14f; c.drawText(s.consUnit, 960f + cw + 6f, by, p)
        }
        if (m and M_TRIP != 0) run {
            p.reset(); p.isAntiAlias = true; p.style = Paint.Style.FILL
            p.textAlign = Paint.Align.RIGHT; p.color = ink; p.textSize = 24f; p.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            val tu = " " + s.tripUnit
            p.textSize = 14f; val tw = p.measureText(tu); p.textSize = 24f
            c.drawText(s.tripText, DW - 36f - tw - 2f, by, p)
            p.textSize = 14f; p.color = sub; p.typeface = Typeface.DEFAULT; c.drawText(tu, DW - 36f, by, p)
        }
    }
}

class Layout4View(ctx: Context) : View(ctx) {
    val st = L4State()
    private val known = HashMap<Int, L4Obj>()
    private var lastMs = 0L
    // the bend of the road: the lane camera's curve when it sees our lane, else the change of the compass / GPS heading over the last 1.6 s (scaled to 3 s)
    private val histT = ArrayList<Long>(); private val histH = ArrayList<Double>()
    private val ch = FloatArray(5); private var chN = 0; private var chI = 0; private var sm = 0f; private var lastNote = 0L; private var target = 0f
    var onBend: ((Float) -> Unit)? = null
    var onTick: (() -> Unit)? = null
    fun noteBend(h: Double?, laneDeg: Float?, kmh: Float, on: Boolean) {
        val now = android.os.SystemClock.uptimeMillis()
        if (h == null) { histT.clear(); histH.clear() } else {
            histT.add(now); histH.add(h)
            while (histT.size > 1 && now - histT[0] > 1600) { histT.removeAt(0); histH.removeAt(0) }
        }
        var d = if (h != null && histH.isNotEmpty()) (h - histH[0]) * (3000.0 / 1600.0) else 0.0
        if (d > 180) d -= 360; if (d < -180) d += 360
        val raw = if (on && kmh >= 5f) (laneDeg ?: d.toFloat()).coerceIn(-30f, 30f) else 0f
        ch[chI] = raw; chI = (chI + 1) % ch.size; if (chN < ch.size) chN++
        val srt = ch.copyOf(chN); java.util.Arrays.sort(srt)
        val dtn = if (lastNote == 0L) 0.2f else ((now - lastNote) / 1000f).coerceIn(0f, 0.5f); lastNote = now
        sm += (srt[chN / 2] - sm) * minOf(1f, dtn / 0.45f)
        target = if (Math.abs(sm) < 0.8f) 0f else sm - Math.signum(sm) * 0.8f
        if (st.bend != target) postInvalidateOnAnimation()
    }
    /** The car ahead and the other objects, as the car reports them (call with empty lists when they are not wanted). */
    fun setTraffic(lead: LeadCar?, others: List<LeadCar>) {
        for (o in known.values) o.on = false
        val all = ArrayList<LeadCar>(); if (lead != null) all.add(lead); all.addAll(others)
        for (l in all) {
            val o = known.getOrPut(l.id) { L4Obj(l.gapM.toFloat(), l.latM.toFloat(), l.widthM.toFloat(), l.cls, l.brake, l.oncoming) }
            o.gap = l.gapM.toFloat(); o.lat = l.latM.toFloat(); o.w = l.widthM.toFloat(); o.cls = l.cls; o.brake = l.brake; o.onc = l.oncoming; o.on = true
        }
        invalidate()
    }
    override fun onDraw(c: Canvas) {
        val now = android.os.SystemClock.uptimeMillis()
        val dt = if (lastMs == 0L) 0f else ((now - lastMs) / 1000f).coerceIn(0f, 0.1f)
        lastMs = now
        // the markings scroll at the car's real speed
        val v = st.speedKmh / 3.6f
        if (v > 0.3f) st.dashOff = (st.dashOff + v * dt) % Layout4Art.PERIOD
        var anim = v > 0.3f
        val it = known.values.iterator()
        st.objs.clear()
        while (it.hasNext()) {
            val o = it.next()
            val k = minOf(1f, dt * 4f)
            o.gapS += (o.gap - o.gapS) * k; o.latS += (o.lat - o.latS) * k
            o.alpha += ((if (o.on) 1f else 0f) - o.alpha) * k
            if (!o.on && o.alpha < 0.02f) { it.remove(); continue }
            if (!o.on || o.alpha < 0.98f || Math.abs(o.gap - o.gapS) > 0.05f || Math.abs(o.lat - o.latS) > 0.01f) anim = true
            st.objs.add(o)
        }
        st.bend += (target - st.bend) * minOf(1f, dt * (if (Math.abs(target) < Math.abs(st.bend)) 8f else 4f))
        if (Math.abs(st.bend - target) < 0.05f) st.bend = target else anim = true
        onBend?.invoke(st.bend)
        Layout4Art.drawPart(c, width.toFloat(), height.toFloat(), st, Layout4Art.M_ROAD)
        onTick?.invoke()
        if (anim) postInvalidateOnAnimation() else lastMs = 0L
    }
}


/** The road object: the road picture with the real 3D car over it. */
class L4Road(ctx: Context) : android.widget.FrameLayout(ctx) {
    val view = Layout4View(ctx)
    var car: Car3dView? = null
    init { clipChildren = false; clipToPadding = false; addView(view, LayoutParams(-1, -1)); view.onBend = { b -> car?.setSteer(b) } }
    fun addCar(v: Car3dView) { car = v; v.visibility = View.INVISIBLE; addView(v, LayoutParams(1, 1)); placeCar() }
    fun dropCar() { car?.let { removeView(it); it.destroy() }; car = null; view.st.car3d = false }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) { super.onLayout(changed, l, t, r, b); placeCar() }
    /** The 3D page draws the car 38.9 u pixels per metre (u = a 150th of the square); 1.45 design pixels per u gives a car about as wide as the picture's own. */
    private fun placeCar() {
        val v = car ?: return
        val w = width; val h = height
        if (w <= 0 || h <= 0) return
        val rc = Layout4Art.partRect(Layout4Art.M_ROAD, false)
        val k = w / rc.width()
        val u = 1.45f * k
        val side = (150f * u).toInt().coerceAtLeast(1)
        val extra = (120f * u).toInt()
        val pad = (side * 0.35f).toInt()
        val cx = (740f - rc.left) * k
        val bottom = (Layout4Art.CAR_Y + 32f * 1.45f - rc.top) * k       // the car's rear wheels stand on row 428
        val lp = v.layoutParams as LayoutParams
        val nl = (cx - side / 2f - pad).toInt(); val nt = (bottom - side - extra).toInt()
        if (lp.width != side + 2 * pad || lp.height != side + extra || lp.leftMargin != nl || lp.topMargin != nt) {
            lp.width = side + 2 * pad; lp.height = side + extra; lp.leftMargin = nl; lp.topMargin = nt; lp.gravity = Gravity.TOP or Gravity.START; v.layoutParams = lp
        }
    }
}

/** One object of the cluster (a number, a sign, a bar ...): its own view, as big as the part it draws, so it moves and resizes alone. */
class L4Part(ctx: Context, val mask: Int, val st: L4State) : View(ctx) {
    override fun onDraw(c: Canvas) { Layout4Art.drawPart(c, width.toFloat(), height.toFloat(), st, mask) }
}

/** Layout 4: the objects of the instrument cluster, each a view of its own, laid out in the 1480 x 560 design space scaled to fit (centred across, at the top). */
class Layout4Box(ctx: Context) : android.view.ViewGroup(ctx) {
    val road = L4Road(ctx)
    val view: Layout4View get() = road.view
    val parts = ArrayList<L4Part>()
    private val order = intArrayOf(Layout4Art.M_WINGS, -1, Layout4Art.M_SPEED, Layout4Art.M_RANGE, Layout4Art.M_GEAR, Layout4Art.M_TELL, Layout4Art.M_LIGHT, Layout4Art.M_SIGN,
        Layout4Art.M_READY, Layout4Art.M_SOC, Layout4Art.M_DRIVE, Layout4Art.M_TEMP, Layout4Art.M_SCALE, Layout4Art.M_CONS, Layout4Art.M_TRIP)
    private var rhdSeen = false
    init {
        clipChildren = false; clipToPadding = false
        for (m in order) if (m < 0) addView(road) else { val v = L4Part(ctx, m, view.st); parts.add(v); addView(v) }
        view.onTick = { refreshParts() }
    }
    fun partOf(m: Int): View = if (m == Layout4Art.M_ROAD) road else parts.first { it.mask == m }
    /** Redraws the objects, and hides the ones with nothing to show (an empty object cannot be picked up by mistake). */
    fun refreshParts() {
        val s = view.st
        if (s.rhd != rhdSeen) { rhdSeen = s.rhd; requestLayout() }
        for (v in parts) {
            val show = when (v.mask) {
                Layout4Art.M_LIGHT -> s.lightColor in 1..3
                Layout4Art.M_SIGN -> s.limitText != null
                Layout4Art.M_READY -> s.ready
                Layout4Art.M_DRIVE -> s.driveName != null
                else -> true
            }
            val vis = if (show) View.VISIBLE else View.INVISIBLE
            if (v.visibility != vis) v.visibility = vis
            if (show) v.invalidate()
        }
    }
    fun refresh() { view.invalidate(); refreshParts() }
    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val w = MeasureSpec.getSize(wSpec); val h = MeasureSpec.getSize(hSpec)
        setMeasuredDimension(w, h)
        val k = minOf(w / Layout4Art.DW, h / Layout4Art.DH)
        for (i in 0 until childCount) {
            val ch = getChildAt(i); val m = if (ch === road) Layout4Art.M_ROAD else (ch as L4Part).mask
            val r = Layout4Art.partRect(m, view.st.rhd)
            ch.measure(MeasureSpec.makeMeasureSpec((r.width() * k).toInt().coerceAtLeast(1), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec((r.height() * k).toInt().coerceAtLeast(1), MeasureSpec.EXACTLY))
        }
    }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l; val h = b - t
        val k = minOf(w / Layout4Art.DW, h / Layout4Art.DH)
        val ox = (w - Layout4Art.DW * k) / 2f
        for (i in 0 until childCount) {
            val ch = getChildAt(i); val m = if (ch === road) Layout4Art.M_ROAD else (ch as L4Part).mask
            val rc = Layout4Art.partRect(m, view.st.rhd)
            val x = (ox + rc.left * k).toInt(); val y = (rc.top * k).toInt()
            ch.layout(x, y, x + ch.measuredWidth, y + ch.measuredHeight)
        }
    }
}
