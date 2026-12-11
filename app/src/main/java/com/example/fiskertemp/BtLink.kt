package com.example.fiskertemp

// ---------------------------------------------------------------------------
// Looks, in the background, at whether the Bluetooth audio link the media card depends on ("FiskerOcean") is connected.
// It asks Android's audio service for the connected Bluetooth outputs: one read, no connections to the Bluetooth service,
// no reconnect attempts. It runs at most once a minute and writes one line to the log.
// ---------------------------------------------------------------------------

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler

class BtLink(private val ctx: Context, private val ui: Handler, private val log: (String) -> Unit) {
    private val target = "fiskerocean"
    @Volatile private var lastRun = 0L

    /** Runs the check (at most once a minute; otherwise [done] gets null). [done] is called on the main thread: true connected, false not, null could not tell. */
    fun check(reason: String, done: ((Boolean?) -> Unit)? = null) {
        val now = System.currentTimeMillis()
        if (now - lastRun < 60_000L) { if (done != null) ui.post { done(null) }; return }
        lastRun = now
        var ok: Boolean? = null
        try {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val outs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == 26 /* BLE headset */ || it.type == 27 /* BLE speaker */
            }
            val names = outs.map { (it.productName?.toString() ?: "").ifEmpty { "?" } }
            ok = names.any { it.replace(" ", "").lowercase().contains(target) }
            log("bluetooth ($reason): audio outputs: " + names.joinToString(", ").ifEmpty { "none" })
        } catch (e: Throwable) { log("bluetooth: check failed: " + e.message) }
        if (done != null) ui.post { done(ok) }
    }
}
