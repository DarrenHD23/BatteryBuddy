package com.example.fiskertemp

import android.graphics.*
import android.graphics.drawable.Drawable

/** Layout 4 backgrounds: dusk blues with a soft glow, black carbon weave with a red glow at the foot, or a pale daytime sky. */
class L4Bg(private val theme: Int) : Drawable() {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val carbon: BitmapShader? = if (theme == 1) {
        val b = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888)
        val c = Canvas(b); val q = Paint()
        q.color = Color.parseColor("#0B0E12"); c.drawRect(0f, 0f, 20f, 20f, q)
        q.color = Color.parseColor("#1B212A"); c.drawRect(0f, 0f, 10f, 10f, q); c.drawRect(10f, 10f, 20f, 20f, q)
        BitmapShader(b, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).also { sh -> sh.setLocalMatrix(Matrix().apply { setRotate(45f); postScale(1.6f, 1.6f) }) }
    } else null

    private fun glow(c: Canvas, cx: Float, cy: Float, rx: Float, ry: Float, col: Int, a: Int) {
        c.save(); c.translate(cx, cy); c.scale(rx, ry)
        p.shader = RadialGradient(0f, 0f, 1f, intArrayOf(Color.argb(a, Color.red(col), Color.green(col), Color.blue(col)), Color.argb(0, Color.red(col), Color.green(col), Color.blue(col))), floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(0f, 0f, 1f, p); c.restore(); p.shader = null
    }

    override fun draw(c: Canvas) {
        val w = bounds.width().toFloat(); val h = bounds.height().toFloat()
        if (w <= 0f || h <= 0f) return
        val cols: IntArray; val pos: FloatArray
        when (theme) {
            0 -> { cols = intArrayOf(Color.parseColor("#0A1A30"), Color.parseColor("#16406A"), Color.parseColor("#2B5F86"), Color.parseColor("#08121F")); pos = floatArrayOf(0f, 0.45f, 0.7f, 1f) }
            1 -> { cols = intArrayOf(Color.parseColor("#0D0F13"), Color.parseColor("#171A20"), Color.parseColor("#2A0F10")); pos = floatArrayOf(0f, 0.6f, 1f) }
            else -> { cols = intArrayOf(Color.parseColor("#BCD9F2"), Color.parseColor("#E3EEF8"), Color.parseColor("#F4E9DC")); pos = floatArrayOf(0f, 0.55f, 1f) }
        }
        p.style = Paint.Style.FILL
        p.shader = LinearGradient(0f, 0f, 0f, h, cols, pos, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, p); p.shader = null
        when (theme) {
            0 -> glow(c, w * 0.5f, h * 0.5f, w * 0.55f, h * 0.22f, Color.parseColor("#4FB3FF"), 46)
            1 -> {
                p.shader = carbon; p.alpha = 90; c.drawRect(0f, 0f, w, h, p); p.shader = null; p.alpha = 255
                glow(c, w * 0.5f, h, w * 0.6f, h * 0.35f, Color.parseColor("#FF3B30"), 70)
            }
            else -> glow(c, w * 0.84f, h * 0.08f, w * 0.28f, h * 0.3f, Color.WHITE, 180)
        }
    }
    override fun setAlpha(a: Int) {}
    override fun setColorFilter(f: ColorFilter?) {}
    @Suppress("OVERRIDE_DEPRECATION") override fun getOpacity() = PixelFormat.OPAQUE
}
