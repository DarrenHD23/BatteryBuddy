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

/** Follows the active media session (the phone over Bluetooth, Spotify, ...): title, artist, album art, play state, and transport controls. */
class MediaWatcher(private val ctx: Context, private val ui: Handler, private val grant: () -> Unit, private val log: (String) -> Unit) {
    var title: String? = null
    var artist: String? = null
    var art: Bitmap? = null
    var playing = false
    var hasSession = false
    var onChange: (() -> Unit)? = null
    /** The app whose media session the card follows. */
    val pkg: String? get() = ctl?.packageName
    /** Android Auto / CarPlay (CarLink) is the session being followed: the Bluetooth link is not what carries that audio. */
    val carLinkActive: Boolean get() = ctl?.packageName?.contains("carlink", true) == true
    /** An app other than ours has just started playing. */
    var onExternalPlay: (() -> Unit)? = null

    private val msm = ctx.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
    private val comp = ComponentName(ctx, MainActivity::class.java)
    private var ctl: MediaController? = null
    private var started = false
    private var grantTried = false
    private var gaveUp = false

    private val cb = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) { readMeta(metadata); push() }
        override fun onPlaybackStateChanged(state: PlaybackState?) {
            val was = playing
            playing = state?.state == PlaybackState.STATE_PLAYING
            if (playing && !was) ui.post { onExternalPlay?.invoke() }
            push()
        }
        override fun onSessionDestroyed() { ui.post { refresh() } }
    }
    private val listener = MediaSessionManager.OnActiveSessionsChangedListener { list -> ui.post { pick(list ?: emptyList()) } }

    private fun push() { ui.post { onChange?.invoke() } }

    fun start() {
        if (started || gaveUp) return
        try {
            msm.addOnActiveSessionsChangedListener(listener, comp, ui)
            started = true
            refresh()
            ui.removeCallbacks(ticker); ui.postDelayed(ticker, 3000)
        } catch (e: SecurityException) {
            if (!grantTried) {
                grantTried = true
                log("media: asking for notification access (root) so the active session can be read")
                grant()
                ui.postDelayed({ start() }, 1500)
            } else { gaveUp = true; log("media: no access to media sessions; the buttons still send media keys") }
        } catch (e: Exception) { log("media: " + e.message) }
    }

    fun stop() {
        ui.removeCallbacks(ticker)
        try { msm.removeOnActiveSessionsChangedListener(listener) } catch (e: Exception) {}
        try { ctl?.unregisterCallback(cb) } catch (e: Exception) {}
        started = false
    }

    private fun refresh() {
        try { pick(msm.getActiveSessions(comp)) } catch (e: Exception) { }
    }

    /** Which session to show: whatever is playing, then one with a real title (a Bluetooth one first), and never a "Not connected" placeholder first. */
    private fun score(c: MediaController): Int {
        var sc = 0
        when (c.playbackState?.state) {
            PlaybackState.STATE_PLAYING -> sc += 100
            PlaybackState.STATE_PAUSED, PlaybackState.STATE_BUFFERING -> sc += 20
        }
        val t = c.metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) ?: c.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
        val real = !t.isNullOrBlank() && !t.equals("Not connected", true)
        if (real) sc += 30
        if (c.packageName.contains("bluetooth", true)) sc += 15
        if (c.packageName.contains("carlink", true) && !real) sc -= 60
        return sc
    }

    private var lastSig = ""

    private fun pick(list: List<MediaController>) {
        var c: MediaController? = null
        var best = Int.MIN_VALUE
        for (x in list) { val sc = score(x); if (sc > best) { best = sc; c = x } }
        if (c?.sessionToken != ctl?.sessionToken) {
            try { ctl?.unregisterCallback(cb) } catch (e: Exception) {}
            ctl = c
            c?.registerCallback(cb, ui)
        }
        hasSession = c != null
        val was = playing
        playing = c?.playbackState?.state == PlaybackState.STATE_PLAYING
        if (playing && !was) ui.post { onExternalPlay?.invoke() }
        readMeta(c?.metadata)
        push()
    }

    /** Looks at the media sessions again from scratch (the listener is attached again, then the best session is picked). */
    fun resync() {
        ui.post {
            if (started) {
                try { msm.removeOnActiveSessionsChangedListener(listener) } catch (e: Exception) { }
                try { msm.addOnActiveSessionsChangedListener(listener, comp, ui) } catch (e: Exception) { }
            }
            refresh()
        }
    }

    // look again every few seconds: a Bluetooth session can start playing without any signal reaching the one being followed
    private val ticker = object : Runnable { override fun run() { if (started) { refresh(); ui.postDelayed(this, 3000) } } }

    private fun readMeta(md: MediaMetadata?) {
        title = md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) ?: md?.getString(MediaMetadata.METADATA_KEY_TITLE)
        artist = md?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) ?: md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
        val bmp = md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ART) ?: md?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        if (bmp != null) { art = bmp; artUri = null; return }
        // some apps only publish a link to the picture: load it in the background
        val uri = md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI) ?: md?.getString(MediaMetadata.METADATA_KEY_ART_URI) ?: md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI)
        if (uri.isNullOrEmpty()) { art = null; artUri = null; return }
        if (uri == artUri) return                       // already loaded (or loading) this one
        artUri = uri
        art = null
        Thread {
            val b = loadArt(uri)
            ui.post { if (artUri == uri) { art = b; if (b == null) log("media: could not load the art from $uri"); onChange?.invoke() } }
        }.start()
    }

    private var artUri: String? = null

    private fun loadArt(uri: String): Bitmap? = try {
        val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = 1 }
        val stream = if (uri.startsWith("http://") || uri.startsWith("https://")) {
            val conn = java.net.URL(uri).openConnection() as java.net.HttpURLConnection
            conn.connectTimeout = 6000; conn.readTimeout = 8000; conn.instanceFollowRedirects = true
            conn.inputStream
        } else ctx.contentResolver.openInputStream(Uri.parse(uri))
        val bytes = stream?.use { it.readBytes() }
        if (bytes == null) null else {
            // keep memory small: the card is only a few hundred pixels
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var ss = 1
            while (bounds.outWidth / (ss * 2) >= 1000 && bounds.outHeight / (ss * 2) >= 1000) ss *= 2
            opts.inSampleSize = ss
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        }
    } catch (e: Exception) { null }

    private fun key(code: Int) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }
    fun prev() { val t = ctl?.transportControls; if (t != null) t.skipToPrevious() else key(KeyEvent.KEYCODE_MEDIA_PREVIOUS) }
    fun next() { val t = ctl?.transportControls; if (t != null) t.skipToNext() else key(KeyEvent.KEYCODE_MEDIA_NEXT) }
    fun toggle() {
        val t = ctl?.transportControls
        if (t != null) { if (playing) t.pause() else t.play() } else key(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
    }
}

/** The media card: album art behind, title and artist, and drawn previous / play-pause / next buttons. */
class MediaCardView(ctx: Context) : View(ctx) {
    var onPrev: (() -> Unit)? = null
    var onToggle: (() -> Unit)? = null
    var onNext: (() -> Unit)? = null
    var onTap: (() -> Unit)? = null                  // a tap anywhere on the card that is not one of the three buttons
    var onSources: (() -> Unit)? = null              // the Sources button (wide card)
    var onFavs: (() -> Unit)? = null                 // the yellow favourites star beside it
    var srcMode = 0                                  // 0 external player / Bluetooth, 1 local file, 2 internet radio
    var rhd = false                                   // right-hand drive: controls on the right
    var l2 = false                                    // Layout 2: the button column and star sit clear of the transport buttons
    var fullBleed = false                             // Layout 2: the art fills the card, the text sits centred over its lower part
    var onClose: (() -> Unit)? = null                 // when set, a small X sits in a top corner of the card and closes it
    var xSel = true                                   // the X shows only while the card is selected (the main media card in every layout)
    var l3 = false                                    // Layout 3: the X shows only while the card is selected, and the four buttons are bigger and sit up along the right edge
        set(v) { if (field != v) { field = v; invalidate() } }
    var cardSelected = false
        set(v) { if (field != v) { field = v; invalidate() } }
    private val closeBtn = RectF()
    private var title: String? = null
    private var artist: String? = null
    private var art: Bitmap? = null
    private var playing = false
    private var hasSession = false
    private val d = ctx.resources.displayMetrics.density
    private fun dp(v: Float) = v * d
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val rPrev = RectF(); private val rPlay = RectF(); private val rNext = RectF()

    // ---- visualizer (wide card only): on the right, tap it for the next style; the small button turns it on / off
    private val vizRect = RectF(); private val vizBtn = RectF(); private val vizColBtn = RectF(); private val srcBtn = RectF(); private val favBtn = RectF()
    private var palNameAt = 0L
    private val painter = VizPainter(ctx.resources.displayMetrics.density)
    private val sp = ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE)
    private var vizOn = true; private var vizStyle = 0; private var vizPal = 0; private var vizRead = 0L
    private var vizLive = false
    private var vizToast: String? = null                 // the name of the style or colour set just chosen, shown for a moment
    /** A medium card (300 to 520 dp wide, at least 110 dp tall, not a swipe card): the text and buttons on one side, the visualizer beside them, a column of four small buttons at the far edge. */
    private fun isSide(w: Float, h: Float) = !fullBleed && w >= dp(300f) && w < dp(520f) && h >= dp(110f)
    private fun readViz() {
        val now = System.currentTimeMillis()
        if (now - vizRead < 500) return
        vizRead = now
        vizOn = sp.getBoolean("vizOn", true); vizStyle = sp.getInt("vizStyle", 0).coerceIn(0, VizInfo.styles.size - 1); vizPal = sp.getInt("vizPal", 0).coerceIn(0, VizInfo.palettes.size - 1)
    }
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); AudioViz.stop() }
    override fun onVisibilityChanged(v: View, vis: Int) { super.onVisibilityChanged(v, vis); if (vis != View.VISIBLE) AudioViz.stop() }

    fun update(t: String?, a: String?, b: Bitmap?, pl: Boolean, has: Boolean) {
        title = t; artist = a; art = b; playing = pl; hasSession = has; invalidate()
    }

    private fun fitText(s: String, x: Float, y: Float, sizeDp: Float, color: Int, bold: Boolean, maxW: Float, center: Boolean = false) {
        p.style = Paint.Style.FILL; p.color = color; p.textAlign = Paint.Align.LEFT
        p.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        p.textSize = dp(sizeDp)
        var out = s
        if (p.measureText(out) > maxW) {
            while (out.length > 1 && p.measureText("$out\u2026") > maxW) out = out.dropLast(1)
            out = "$out\u2026"
        }
        canvas0.drawText(out, if (center) x + (maxW - p.measureText(out)) / 2 else x, y + p.textSize * 0.35f, p)
    }
    private lateinit var canvas0: Canvas

    override fun onDraw(c: Canvas) {
        canvas0 = c
        val w = width.toFloat(); val h = height.toFloat()
        val rad = dp(22f)
        val card = RectF(0f, 0f, w, h)
        c.save()
        path.reset(); path.addRoundRect(card, rad, rad, Path.Direction.CW); c.clipPath(path)
        p.style = Paint.Style.FILL; p.color = Color.parseColor("#141C2C"); c.drawRect(card, p)
        val bmp = art
        if (bmp != null && bmp.width > 0 && bmp.height > 0) {
            // album art as the background, centre-cropped to the card
            val sc = maxOf(w / bmp.width, h / bmp.height)
            val dw = bmp.width * sc; val dh = bmp.height * sc
            c.drawBitmap(bmp, null, RectF((w - dw) / 2, (h - dh) / 2, (w + dw) / 2, (h + dh) / 2), p)
            if (fullBleed) {
                p.shader = LinearGradient(0f, h * 0.32f, 0f, h, Color.argb(0, 0, 0, 0), Color.argb(215, 0, 0, 0), Shader.TileMode.CLAMP)
                c.drawRect(card, p); p.shader = null
            } else { p.color = Color.argb(150, 0, 0, 0); c.drawRect(card, p) }
        } else {
            p.shader = LinearGradient(0f, 0f, w, h, Color.parseColor("#26334D"), Color.parseColor("#111827"), Shader.TileMode.CLAMP)
            c.drawRect(card, p); p.shader = null
        }
        c.restore()
        p.style = Paint.Style.STROKE; p.strokeWidth = dp(1.2f); p.color = Color.argb(70, 255, 255, 255)
        c.drawRoundRect(RectF(1f, 1f, w - 1f, h - 1f), rad, rad, p)

        // a narrow card: the visualizer (when it is on) plays faintly behind the text and buttons
        readViz()
        if (w < dp(380f) && !isSide(w, h) && vizOn) {
            var bands: FloatArray? = null
            if (playing && AudioViz.start(context)) { vizLive = true; if (AudioViz.hasSignal()) bands = AudioViz.bands } else { vizLive = false; if (!playing) AudioViz.stop() }
            val animating = painter.step(System.currentTimeMillis(), playing, bands)
            c.saveLayerAlpha(card, 105)
            painter.draw(c, RectF(dp(10f), dp(10f), w - dp(10f), h - dp(10f)), vizStyle, vizPal, Skins.look.accent)
            c.restore()
            if (animating) postInvalidateDelayed(50)
            val since = System.currentTimeMillis() - palNameAt
            if (since < 1600) postInvalidateDelayed(50)
        }

        // controls on the driver's side: previous, play / pause, next, three identical round glass buttons
        val side = isSide(w, h)
        val small = w < dp(380f) && !side              // a narrow card: the text on top, the three buttons in a row underneath
        readViz()
        val wide = w >= dp(520f) && !small
        // the close X: the top right corner (top left in right-hand drive on a wide card, where everything is mirrored)
        closeBtn.setEmpty()
        if (onClose != null && (!(l3 || xSel) || cardSelected)) {
            val xs = dp(if (small || h < dp(130f)) 24f else 28f); val inset = dp(6f)
            if (wide && rhd) closeBtn.set(inset, inset, inset + xs, inset + xs) else closeBtn.set(w - inset - xs, inset, w - inset, inset + xs)
        }
        val xRight = onClose != null && !closeBtn.isEmpty && closeBtn.left > w / 2
        val vz = wide || side                          // wide card: text and small buttons on one side, the visualizer area on the other (the layout stays the same when the visualizer is off)
        val vizDraw = (wide || side) && vizOn
        val colW = if (side) w * 0.44f - dp(16f) else minOf(dp(250f), w * 0.38f)
        val colX = if (rhd) w - dp(16f) - colW else dp(16f)
        val gap = dp(if (small) 10f else if (vz) 8f else 16f)
        val bsz = if (small) minOf(h * 0.40f, (w - dp(28f) - 2 * gap) / 3) else if (side) minOf(h * 0.34f, dp(40f), (colW - 2 * gap) / 3f) else if (vz) minOf(h * 0.34f, dp(40f)) else h * 0.58f
        val cy = if (small) h - dp(8f) - bsz / 2 else if (vz) h * 0.76f else h / 2
        val total = bsz * 3 + gap * 2
        val left = if (small) (w - total) / 2 else if (vz) colX else if (rhd) w - dp(20f) - total else dp(20f)
        rPrev.set(left, cy - bsz / 2, left + bsz, cy + bsz / 2)
        rPlay.set(rPrev.right + gap, cy - bsz / 2, rPrev.right + gap + bsz, cy + bsz / 2)
        rNext.set(rPlay.right + gap, cy - bsz / 2, rPlay.right + gap + bsz, cy + bsz / 2)
        glass(c, rPrev); glass(c, rPlay); glass(c, rNext)
        icon(c, rPrev, 0); icon(c, rPlay, if (playing) 3 else 2); icon(c, rNext, 1)
        // a swipe card too narrow to hold the four small buttons beside the round ones: they go in a row along the top instead
        val topRow = small && fullBleed && onClose == null && (w - rNext.right) < dp(26f) + dp(16f)

        // title and artist on the other side
        val tx = if (small) dp(14f) else if (vz) colX else if (rhd) dp(20f) else rNext.right + dp(24f)
        val maxW = (if (small) w - dp(28f) else if (side) colW - dp(4f) else if (vz) colW - dp(26f) else if (rhd) rPrev.left - tx - dp(24f) else w - tx - dp(20f)) - (if (xRight && (small || (!vz && !rhd))) dp(30f) else 0f)
        val bleed = fullBleed && small && hasSession && !title.isNullOrEmpty()
        var y1 = if (bleed) h * 0.52f else if (small) h * 0.17f else if (vz) h * 0.25f else h * 0.38f; var y2 = if (bleed) h * 0.64f else if (small) h * 0.35f else if (vz) h * 0.45f else h * 0.64f
        val s1 = if (small) 15f else if (vz) 17f else 20f; val s2 = if (small) 12f else if (vz) 13f else 14f
        if (topRow && !bleed) { y1 = maxOf(y1, dp(46f)); y2 = maxOf(y2, y1 + dp(20f)) }
        if (small) {
            // the text must stay above the three round buttons, whatever the card height (full-bleed art or a very short card)
            val artistRoom = !artist.isNullOrEmpty() && hasSession && !title.isNullOrEmpty()
            val bottomEdge = rPrev.top - dp(4f)
            if (artistRoom) {
                y2 = minOf(y2, bottomEdge - dp(s2) * 0.65f)
                y1 = minOf(y1, y2 - dp(s1) * 0.5f - dp(s2) * 0.65f - dp(2f))
            } else y1 = minOf(y1, bottomEdge - dp(s1) * 0.65f)
            y1 = maxOf(y1, dp(s1) * 0.65f)
        }
        if (hasSession && !title.isNullOrEmpty()) {
            fitText(title!!, tx, y1, s1, Color.WHITE, true, maxW, bleed)
            if (!artist.isNullOrEmpty()) fitText(artist!!, tx, y2, s2, Color.argb(210, 255, 255, 255), false, maxW, bleed)
        } else {
            fitText("Nothing playing", tx, y1, if (small) 14f else 18f, Color.argb(220, 255, 255, 255), true, maxW)
            val hint = when (srcMode) {
                1 -> "Choose a music file with the Sources button"
                2 -> "Choose a radio station with the Sources button"
                else -> if (small) "Bluetooth music shows here" else "Music from the phone over Bluetooth shows here"
            }
            fitText(hint, tx, y2, 12f, Color.argb(150, 255, 255, 255), false, maxW)
        }

        vizRect.setEmpty(); vizBtn.setEmpty(); vizColBtn.setEmpty(); srcBtn.setEmpty(); favBtn.setEmpty()
        if (side) {
            // text and the three round buttons on the driver's side, the visualizer beside them, the four small buttons in a column on the outer edge
            var bs = dp(32f); val g3 = dp(3f); val pad = dp(6f)
            val topRoom = if (xRight) closeBtn.bottom + dp(4f) else pad
            val availH = h - topRoom - pad
            if (4 * bs + 3 * g3 > availH) bs = ((availH - 3 * g3) / 4f).coerceAtLeast(dp(18f))
            val bx = if (rhd) dp(8f) else w - dp(8f) - bs
            if (rhd) vizRect.set(bx + bs + dp(8f), dp(12f), colX - dp(10f), h - dp(12f)) else vizRect.set(colX + colW + dp(10f), dp(12f), bx - dp(8f), h - dp(12f))
            var y = topRoom
            favBtn.set(bx, y, bx + bs, y + bs); y += bs + g3
            vizBtn.set(bx, y, bx + bs, y + bs); y += bs + g3
            vizColBtn.set(bx, y, bx + bs, y + bs); y += bs + g3
            srcBtn.set(bx, y, bx + bs, y + bs)
            if (vizDraw) {
                var bands: FloatArray? = null
                if (playing && AudioViz.start(context)) { vizLive = true; if (AudioViz.hasSignal()) bands = AudioViz.bands } else { vizLive = false; if (!playing) AudioViz.stop() }
                val animating = painter.step(System.currentTimeMillis(), playing, bands)
                painter.draw(c, vizRect, vizStyle, vizPal, Skins.look.accent)
                if (animating) postInvalidateDelayed(50)
            }
            drawVizBtns(c, bs)
            drawSrcFav(c, bs)
        } else if (wide) {
            val bs = dp(26f)
            val compact = l2 && h < dp(130f)       // Layout 2, short card (50/50 window): two columns of buttons, so none is cut off
            val clear = if (compact) dp(92f) else if (l2) dp(60f) else 0f
            if (rhd) vizRect.set(dp(12f), dp(12f), colX - dp(14f) - maxOf(clear, dp(72f)), h - dp(12f)) else vizRect.set(colX + colW + dp(14f) + clear, dp(12f), w - dp(12f), h - dp(12f))
            // the on / off button sits outside the visualizer window, just beside its top corner (and stays there when the visualizer is off)
            val bcx = if (rhd) vizRect.right + dp(23f) else vizRect.left - dp(23f); val bcy = vizRect.top + dp(15f)
            vizBtn.set(bcx - bs / 2, bcy - bs / 2, bcx + bs / 2, bcy + bs / 2)
            if (vizDraw) vizColBtn.set(vizBtn.left, vizBtn.bottom + dp(8f), vizBtn.right, vizBtn.bottom + dp(8f) + bs)
            // the Sources button is always in the third place, just below where the colour button is
            if (compact) {
                // the favourites star and Sources button make a second column beside the visualizer and colour buttons
                val sx = if (rhd) vizBtn.right + dp(6f) else vizBtn.left - dp(6f) - bs
                favBtn.set(sx, vizBtn.top, sx + bs, vizBtn.bottom)
                srcBtn.set(sx, vizBtn.bottom + dp(8f), sx + bs, vizBtn.bottom + dp(8f) + bs)
            } else {
            srcBtn.set(vizBtn.left, vizBtn.bottom + dp(16f) + bs, vizBtn.right, vizBtn.bottom + dp(16f) + 2 * bs)
            // the favourites star sits beside it, on the text side (left of the Sources button; mirrored for right-hand drive)
            if (rhd) favBtn.set(srcBtn.right + dp(6f), srcBtn.top, srcBtn.right + dp(6f) + bs, srcBtn.bottom) else favBtn.set(srcBtn.left - dp(6f) - bs, srcBtn.top, srcBtn.left - dp(6f), srcBtn.bottom)
            }
            if (vizDraw) {
                // real audio when the device allows it and sound is actually coming through, otherwise a simulated beat
                var bands: FloatArray? = null
                if (playing && AudioViz.start(context)) { vizLive = true; if (AudioViz.hasSignal()) bands = AudioViz.bands } else { vizLive = false; if (!playing) AudioViz.stop() }
                val animating = painter.step(System.currentTimeMillis(), playing, bands)
                painter.draw(c, vizRect, vizStyle, vizPal, Skins.look.accent)
                // the name of the colour set, shown for a moment after it is changed
                val since = System.currentTimeMillis() - palNameAt
                if (since < 1600) {
                    p.style = Paint.Style.FILL; p.shader = null; p.color = Color.WHITE; p.alpha = (255 * (1f - (since / 1600f) * (since / 1600f) * (since / 1600f))).toInt().coerceIn(0, 255)
                    p.textSize = dp(13f); p.typeface = Typeface.DEFAULT_BOLD; p.textAlign = Paint.Align.CENTER; p.setShadowLayer(dp(3f), 0f, dp(1f), Color.BLACK)
                    c.drawText(vizToast ?: VizInfo.palettes[vizPal], vizRect.centerX(), vizRect.bottom - dp(10f), p)
                    p.clearShadowLayer(); p.textAlign = Paint.Align.LEFT; p.alpha = 255
                    postInvalidateDelayed(50)
                }
                if (animating) postInvalidateDelayed(50)
            }
            // the on / off button: three little equalizer bars on a glass circle, a little see-through
            c.saveLayerAlpha(RectF(vizBtn.left - dp(8f), vizBtn.top - dp(8f), vizBtn.right + dp(8f), vizBtn.bottom + dp(10f)), 165)
            drawLiquidGlass(c, p, vizBtn, bs / 2, dp(1f), if (vizDraw) Skins.look.accent else null)
            p.style = Paint.Style.FILL; p.shader = null; p.color = Color.WHITE; p.alpha = if (vizDraw) 255 else 190
            val bw = bs * 0.12f; val bx = vizBtn.centerX() - bw * 2.1f; val bb = vizBtn.centerY() + bs * 0.2f
            val hs = floatArrayOf(0.34f, 0.5f, 0.26f)
            for (i in 0..2) c.drawRoundRect(RectF(bx + i * bw * 2.1f, bb - bs * hs[i], bx + i * bw * 2.1f + bw, bb), bw / 2, bw / 2, p)
            p.alpha = 255
            c.restore()
            if (vizDraw) {
                // the colour button: three dots in the colours of the current set; each tap goes to the next set
                c.saveLayerAlpha(RectF(vizColBtn.left - dp(8f), vizColBtn.top - dp(8f), vizColBtn.right + dp(8f), vizColBtn.bottom + dp(10f)), 165)
                drawLiquidGlass(c, p, vizColBtn, bs / 2, dp(1f), null)
                val pl = VizInfo.pal.getOrNull(vizPal)
                val dots = if (pl == null) intArrayOf(Skins.look.accent, Skins.look.accent2, Color.WHITE) else intArrayOf(pl.first(), pl[pl.size / 2], pl.last())
                p.style = Paint.Style.FILL; p.shader = null
                val dr = bs * 0.1f
                for (i in 0..2) { p.color = dots[i]; c.drawCircle(vizColBtn.centerX() + (i - 1) * dr * 2.5f, vizColBtn.centerY(), dr, p) }
                p.alpha = 255
                c.restore()
            }
            drawSrcFav(c, bs)
        } else if (topRow) {
            val bs = dp(24f); val g = dp(6f)
            val x0 = (w - (4 * bs + 3 * g)) / 2; val y0 = dp(8f)
            favBtn.set(x0, y0, x0 + bs, y0 + bs)
            vizBtn.set(x0 + (bs + g), y0, x0 + (bs + g) + bs, y0 + bs)
            vizColBtn.set(x0 + 2 * (bs + g), y0, x0 + 2 * (bs + g) + bs, y0 + bs)
            srcBtn.set(x0 + 3 * (bs + g), y0, x0 + 3 * (bs + g) + bs, y0 + bs)
            drawVizBtns(c, bs)
            drawSrcFav(c, bs)
        } else if (small) {
            // a narrow card (split screen): the two buttons go on the right, in the free space beside the three round buttons; nothing else moves
            val free = w - rNext.right
            var bs = dp(if (l3) 32f else 26f)
            val g3 = dp(if (l3) 2f else 3f); val pad = dp(if (l3) 4f else 6f)
            val topRoom = if (xRight) closeBtn.bottom + dp(4f) else pad       // the column starts below the close X
            val availH = h - topRoom - pad
            if (4 * bs + 3 * g3 > availH) bs = ((availH - 3 * g3) / 4f).coerceAtLeast(dp(18f))
            if (free >= bs + dp(16f) && 4 * bs + 3 * g3 <= (if (xRight) availH else h - dp(4f))) {
                // four buttons in one column beside the round ones: the favourites star on top, then the visualizer on / off, its colour, and Sources
                val bx = if (l3) w - dp(8f) - bs else rNext.right + free / 2 - bs / 2
                var y = if (l3) topRoom else maxOf(topRoom, (h - (4 * bs + 3 * g3)) / 2)
                favBtn.set(bx, y, bx + bs, y + bs); y += bs + g3
                vizBtn.set(bx, y, bx + bs, y + bs); y += bs + g3
                vizColBtn.set(bx, y, bx + bs, y + bs); y += bs + g3
                srcBtn.set(bx, y, bx + bs, y + bs)
                drawVizBtns(c, bs)
                drawSrcFav(c, bs)
            } else if (free >= bs + dp(16f)) {
                val mid = rNext.right + free / 2
                if (free >= 2 * bs + dp(22f)) {
                    favBtn.set(mid - dp(3f) - bs, cy - bs / 2, mid - dp(3f), cy + bs / 2)
                    srcBtn.set(mid + dp(3f), cy - bs / 2, mid + dp(3f) + bs, cy + bs / 2)
                } else {
                    favBtn.set(mid - bs / 2, cy - bs - dp(2f), mid + bs / 2, cy - dp(2f))
                    srcBtn.set(mid - bs / 2, cy + dp(2f), mid + bs / 2, cy + bs + dp(2f))
                }
                drawSrcFav(c, bs)
            }
        }
        // the name of the style or colour set just chosen (a card without its own visualizer window shows it over the top)
        if (vizRect.isEmpty || side) {
            val since = System.currentTimeMillis() - palNameAt
            val tn = vizToast
            if (tn != null && since < 1600) {
                p.style = Paint.Style.FILL; p.shader = null; p.color = Color.WHITE; p.alpha = (255 * (1f - (since / 1600f) * (since / 1600f) * (since / 1600f))).toInt().coerceIn(0, 255)
                p.textSize = dp(13f); p.typeface = Typeface.DEFAULT_BOLD; p.textAlign = Paint.Align.CENTER; p.setShadowLayer(dp(3f), 0f, dp(1f), Color.BLACK)
                c.drawText(tn, if (side && !vizRect.isEmpty) vizRect.centerX() else w / 2, if (side && !vizRect.isEmpty) vizRect.bottom - dp(10f) else dp(20f), p)
                p.clearShadowLayer(); p.textAlign = Paint.Align.LEFT; p.alpha = 255
                postInvalidateDelayed(50)
            }
        }
        drawCloseX(c)
    }

    /** The small X that closes the card. */
    private fun drawCloseX(c: Canvas) {
        if (closeBtn.isEmpty) return
        val r = closeBtn
        // softer than the other buttons: a dark see-through disc keeps it readable over bright art and in the day or night skin, the X itself is about 60% white
        p.shader = null; p.pathEffect = null; p.style = Paint.Style.FILL; p.color = Color.argb(105, 12, 18, 30); c.drawCircle(r.centerX(), r.centerY(), r.width() / 2, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = dp(1.2f); p.color = Color.argb(110, 255, 255, 255); c.drawCircle(r.centerX(), r.centerY(), r.width() / 2 - dp(0.6f), p)
        p.strokeWidth = dp(2.0f); p.strokeCap = Paint.Cap.ROUND; p.color = Color.argb(160, 255, 255, 255)
        val a = r.width() * 0.22f
        c.drawLine(r.centerX() - a, r.centerY() - a, r.centerX() + a, r.centerY() + a, p)
        c.drawLine(r.centerX() + a, r.centerY() - a, r.centerX() - a, r.centerY() + a, p)
        p.strokeCap = Paint.Cap.BUTT; p.style = Paint.Style.FILL
    }

    /** The visualizer on / off and colour buttons of a narrow card, drawn on their rectangles. */
    private fun drawVizBtns(c: Canvas, bs: Float) {
        val on = vizOn
        c.saveLayerAlpha(RectF(vizBtn.left - dp(8f), vizBtn.top - dp(8f), vizBtn.right + dp(8f), vizBtn.bottom + dp(10f)), 165)
        drawLiquidGlass(c, p, vizBtn, bs / 2, dp(1f), if (on) Skins.look.accent else null)
        p.style = Paint.Style.FILL; p.shader = null; p.color = Color.WHITE; p.alpha = if (on) 255 else 190
        val bw = bs * 0.12f; val bx = vizBtn.centerX() - bw * 2.1f; val bb = vizBtn.centerY() + bs * 0.2f
        val hs = floatArrayOf(0.34f, 0.5f, 0.26f)
        for (i in 0..2) c.drawRoundRect(RectF(bx + i * bw * 2.1f, bb - bs * hs[i], bx + i * bw * 2.1f + bw, bb), bw / 2, bw / 2, p)
        p.alpha = 255
        c.restore()
        c.saveLayerAlpha(RectF(vizColBtn.left - dp(8f), vizColBtn.top - dp(8f), vizColBtn.right + dp(8f), vizColBtn.bottom + dp(10f)), 165)
        drawLiquidGlass(c, p, vizColBtn, bs / 2, dp(1f), null)
        val pl = VizInfo.pal.getOrNull(vizPal)
        val dots = if (pl == null) intArrayOf(Skins.look.accent, Skins.look.accent2, Color.WHITE) else intArrayOf(pl.first(), pl[pl.size / 2], pl.last())
        p.style = Paint.Style.FILL; p.shader = null
        val dr = bs * 0.1f
        for (i in 0..2) { p.color = dots[i]; c.drawCircle(vizColBtn.centerX() + (i - 1) * dr * 2.5f, vizColBtn.centerY(), dr, p) }
        p.alpha = 255
        c.restore()
    }

    /** The Sources button and the favourites star, drawn on their rectangles. [bs] is the button size. */
    private fun drawSrcFav(c: Canvas, bs: Float) {
        // the Sources button: a music note on a glass circle, lit when our own player is the source
        c.saveLayerAlpha(RectF(srcBtn.left - dp(8f), srcBtn.top - dp(8f), srcBtn.right + dp(8f), srcBtn.bottom + dp(10f)), 165)
        drawLiquidGlass(c, p, srcBtn, bs / 2, dp(1f), if (srcMode != 0) Skins.look.accent else null)
        p.style = Paint.Style.FILL; p.shader = null; p.color = Color.WHITE
        val nx = srcBtn.centerX(); val ny = srcBtn.centerY()
        c.drawOval(RectF(nx - bs * 0.22f, ny + bs * 0.06f, nx - bs * 0.02f, ny + bs * 0.22f), p)
        c.drawRect(RectF(nx - bs * 0.06f, ny - bs * 0.24f, nx - bs * 0.02f, ny + bs * 0.14f), p)
        path.reset(); path.moveTo(nx - bs * 0.02f, ny - bs * 0.24f); path.lineTo(nx + bs * 0.2f, ny - bs * 0.1f); path.lineTo(nx + bs * 0.2f, ny - bs * 0.02f); path.lineTo(nx - bs * 0.02f, ny - bs * 0.14f); path.close()
        c.drawPath(path, p)
        c.restore()
        // the favourites button: a yellow star on a glass circle
        c.saveLayerAlpha(RectF(favBtn.left - dp(8f), favBtn.top - dp(8f), favBtn.right + dp(8f), favBtn.bottom + dp(10f)), 190)
        drawLiquidGlass(c, p, favBtn, bs / 2, dp(1f), null)
        p.style = Paint.Style.FILL; p.shader = null; p.color = Color.parseColor("#FFC83D")
        path.reset()
        val sx = favBtn.centerX(); val sy = favBtn.centerY() + bs * 0.02f
        for (k in 0 until 10) {
            val ang = -Math.PI / 2 + k * Math.PI / 5
            val rr = if (k % 2 == 0) bs * 0.31f else bs * 0.13f
            val px = sx + (rr * Math.cos(ang)).toFloat(); val py = sy + (rr * Math.sin(ang)).toFloat()
            if (k == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        path.close(); c.drawPath(path, p)
        c.restore()
    }

    /** A transparent round glass button: soft drop shadow, a lit curved face, a bright top gloss and a rim lit from above. */
    private fun glass(c: Canvas, r: RectF) { drawLiquidGlass(c, p, r, r.width() / 2f, dp(1f), null) }

    /** kind: 0 previous, 1 next, 2 play, 3 pause. All four fit the same box, so the three buttons look the same size. */
    private fun icon(c: Canvas, r: RectF, kind: Int) {
        val cx = r.centerX(); val cy = r.centerY(); val u = r.width() * 0.17f
        p.style = Paint.Style.FILL; p.color = Color.WHITE; p.shader = null
        p.setShadowLayer(dp(3f), 0f, dp(2f), Color.argb(150, 0, 0, 0))
        when (kind) {
            0, 1 -> {
                val s = if (kind == 0) -1f else 1f
                path.reset()
                path.moveTo(cx + s * u * 1.0f, cy); path.lineTo(cx - s * u * 0.6f, cy - u * 1.25f); path.lineTo(cx - s * u * 0.6f, cy + u * 1.25f); path.close()
                c.drawPath(path, p)
                c.drawRoundRect(RectF(cx + s * u * 1.1f - u * 0.2f, cy - u * 1.25f, cx + s * u * 1.1f + u * 0.2f, cy + u * 1.25f), u * 0.12f, u * 0.12f, p)
            }
            2 -> {
                path.reset(); path.moveTo(cx - u * 0.8f, cy - u * 1.4f); path.lineTo(cx + u * 1.3f, cy); path.lineTo(cx - u * 0.8f, cy + u * 1.4f); path.close()
                c.drawPath(path, p)
            }
            else -> {
                c.drawRoundRect(RectF(cx - u * 1.0f, cy - u * 1.3f, cx - u * 0.25f, cy + u * 1.3f), u * 0.18f, u * 0.18f, p)
                c.drawRoundRect(RectF(cx + u * 0.25f, cy - u * 1.3f, cx + u * 1.0f, cy + u * 1.3f), u * 0.18f, u * 0.18f, p)
            }
        }
        p.clearShadowLayer()
    }

    private var downBtn = 0; private var downX = 0f; private var downY = 0f

    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        val bs0 = dp(10f)
        fun near(r: RectF) = e.x >= r.left - bs0 && e.x <= r.right + bs0 && e.y >= r.top - bs0 && e.y <= r.bottom + bs0
        if (e.action == android.view.MotionEvent.ACTION_DOWN) {
            downX = e.x; downY = e.y
            downBtn = if (near(rPlay)) 2 else if (near(rPrev)) 1 else if (near(rNext)) 3 else 0
            // a press that starts on a transport button stays with this card: the swipe pager does not take it over
            if (downBtn != 0) parent?.requestDisallowInterceptTouchEvent(true)
        }
        if (e.action == android.view.MotionEvent.ACTION_CANCEL) {
            downBtn = 0
        }
        if (e.action == android.view.MotionEvent.ACTION_UP) {
            val s = dp(8f)
            // started on a transport button and lifted within a finger's width of where it landed: that button, even if the finger slid a little
            val db = downBtn; downBtn = 0
            if (db != 0 && Math.hypot((e.x - downX).toDouble(), (e.y - downY).toDouble()) < dp(30f)) {
                when (db) { 1 -> onPrev?.invoke(); 2 -> onToggle?.invoke(); else -> onNext?.invoke() }
                return true
            }
            fun hit(r: RectF) = e.x >= r.left - s && e.x <= r.right + s && e.y >= r.top - s && e.y <= r.bottom + s
            when {
                !closeBtn.isEmpty && e.x >= closeBtn.left - dp(10f) && e.x <= closeBtn.right + dp(10f) && e.y >= closeBtn.top - dp(10f) && e.y <= closeBtn.bottom + dp(10f) -> onClose?.invoke()
                hit(rPlay) -> onToggle?.invoke(); hit(rPrev) -> onPrev?.invoke(); hit(rNext) -> onNext?.invoke()
                !favBtn.isEmpty && favBtn.contains(e.x, e.y) -> onFavs?.invoke()
                !srcBtn.isEmpty && srcBtn.contains(e.x, e.y) -> onSources?.invoke()
                !vizColBtn.isEmpty && hit(vizColBtn) -> { vizPal = (vizPal + 1) % VizInfo.palettes.size; sp.edit().putInt("vizPal", vizPal).apply(); vizToast = VizInfo.palettes[vizPal]; palNameAt = System.currentTimeMillis(); invalidate() }
                !srcBtn.isEmpty && hit(srcBtn) -> onSources?.invoke()
                !favBtn.isEmpty && hit(favBtn) -> onFavs?.invoke()
                !vizBtn.isEmpty && hit(vizBtn) -> {
                    if (vizRect.isEmpty) {
                        // a narrow card has no visualizer window to tap, so this button steps through the styles, with "Off" after the last one
                        if (!vizOn) { vizOn = true; vizStyle = 0 } else if (vizStyle + 1 >= VizInfo.styles.size) { vizOn = false } else vizStyle++
                        sp.edit().putBoolean("vizOn", vizOn).putInt("vizStyle", vizStyle).apply()
                        vizToast = if (vizOn) VizInfo.styles[vizStyle] else "Visualizer off"; palNameAt = System.currentTimeMillis()
                    } else { vizOn = !vizOn; sp.edit().putBoolean("vizOn", vizOn).apply() }
                    if (!vizOn) AudioViz.stop(); invalidate()
                }
                !vizRect.isEmpty && vizOn && vizRect.contains(e.x, e.y) -> { vizStyle = (vizStyle + 1) % VizInfo.styles.size; sp.edit().putInt("vizStyle", vizStyle).apply(); vizToast = VizInfo.styles[vizStyle]; palNameAt = System.currentTimeMillis(); invalidate() }
                else -> onTap?.invoke()
            }
        }
        return true
    }
}
