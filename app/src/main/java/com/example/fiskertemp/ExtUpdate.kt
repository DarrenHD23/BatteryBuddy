package com.example.fiskertemp

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import java.io.File
import java.security.MessageDigest

/**
 * Lets a companion app (CoastPilot) update Battery Buddy: it reads the installed build, the channel and the manifest address
 * (UPDATE_INFO), downloads the APK itself, and hands the file over (INSTALL). Off unless the user turns it on in Settings.
 * Nothing here uses the network. An installed file must be this app, newer than this build, signed with the same key (checked
 * here, and Android checks it again), and match the sha256 that was given.
 */
object ExtUpdate {
    const val ACTION_INFO = "com.example.fiskertemp.action.UPDATE_INFO"
    const val ACTION_INSTALL = "com.example.fiskertemp.action.INSTALL"
    const val ACTION_INFO_REPLY = "com.example.fiskertemp.action.UPDATE_INFO_REPLY"
    const val ACTION_RESULT = "com.example.fiskertemp.action.UPDATE_RESULT"
    const val BASE = "https://github.com/DarrenHD23/BatteryBuddy/releases/download/manifest/"

    /** Set by the dashboard from the car's speed; used only to say "not now" while driving. */
    @Volatile var speedKmh = 0f
    @Volatile var speedAt = 0L
    @Volatile var busy = false

    fun enabled(ctx: Context) = ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE).getBoolean("extUpdate", false)
    fun channel(ctx: Context) = if (ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE).getBoolean("betaOn", false)) "beta" else "stable"
    fun manifestUrl(ctx: Context) = BASE + "latest-" + channel(ctx) + ".json"

    fun reply(ctx: Context, pkg: String, action: String, extras: Bundle) {
        if (pkg.isEmpty()) return
        try { ctx.sendBroadcast(Intent(action).setPackage(pkg).putExtras(extras)) } catch (e: Exception) { EventLog.add("update reply failed: ${e.message}") }
    }

    private fun result(ctx: Context, pkg: String, req: String, status: String, reason: String = "") {
        EventLog.add("external update: $status" + (if (reason.isNotEmpty()) " ($reason)" else ""))
        reply(ctx, pkg, ACTION_RESULT, Bundle().apply {
            putString("status", status); putString("reason", reason); putString("request_id", req)
            putInt("installed_build", Updater.installedBuild(ctx))
        })
    }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256"); val buf = ByteArray(64 * 1024)
        f.inputStream().use { i -> while (true) { val n = i.read(buf); if (n < 0) break; md.update(buf, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    @Suppress("DEPRECATION")
    private fun signers(ctx: Context, apkPath: String?): Set<String> {
        val pm = ctx.packageManager
        val pi = if (apkPath == null) pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                 else pm.getPackageArchiveInfo(apkPath, PackageManager.GET_SIGNING_CERTIFICATES)
        val si = pi?.signingInfo ?: return emptySet()
        val arr = if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory
        return arr?.map { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { b -> "%02x".format(b) } }?.toSet() ?: emptySet()
    }

    /** Runs the INSTALL request; replies as it goes. Call off the main thread. */
    fun install(ctx: Context, apkPath: String, sha: String, replyPkg: String, req: String) {
        fun fail(why: String) { busy = false; result(ctx, replyPkg, req, "failed", why) }
        try {
            if (!enabled(ctx)) { result(ctx, replyPkg, req, "failed", "updates from other apps are off in Battery Buddy Settings"); return }
            if (busy) { result(ctx, replyPkg, req, "not_now", "an update is already being installed"); return }
            if (System.currentTimeMillis() - speedAt < 15000 && speedKmh >= 1f) { result(ctx, replyPkg, req, "not_now", "the car is moving"); return }
            busy = true
            if (Build.VERSION.SDK_INT < 28) { fail("Android is too old"); return }
            val src = File(apkPath)
            val dest = File(ctx.cacheDir, "ext_update.apk")
            dest.delete()
            // copy the file into our own folder first (so what is checked is what is installed): directly, or as root where Android does not let this app read it
            var copied = false
            try { if (src.isFile) { src.inputStream().use { i -> dest.outputStream().use { o -> i.copyTo(o) } }; copied = dest.length() > 0 } } catch (e: Exception) { }
            if (!copied && Updater.rootAvailable()) {
                val q = "'" + apkPath.replace("'", "'\\''") + "'"
                if (Root.exec("cat $q > ${dest.absolutePath} && chmod 644 ${dest.absolutePath}", 60).ok) copied = dest.length() > 0
            }
            if (!copied) { fail("could not read the file"); return }
            if (dest.length() > 250L * 1024 * 1024) { dest.delete(); fail("the file is too large"); return }
            if (!sha256(dest).equals(sha.trim(), true)) { dest.delete(); fail("sha256 does not match"); return }
            val pi = ctx.packageManager.getPackageArchiveInfo(dest.absolutePath, 0)
            if (pi == null || pi.packageName != ctx.packageName) { dest.delete(); fail("not a Battery Buddy file"); return }
            val build = if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode.toInt() else @Suppress("DEPRECATION") pi.versionCode
            val have = Updater.installedBuild(ctx)
            if (build <= have) { dest.delete(); fail("build $build is not newer than the installed build $have"); return }
            val mine = signers(ctx, null); val theirs = signers(ctx, dest.absolutePath)
            if (mine.isEmpty() || theirs.isEmpty() || mine.intersect(theirs).isEmpty()) { dest.delete(); fail("the file is signed with a different key"); return }
            if (!Updater.rootAvailable()) { dest.delete(); fail("root is not available on this device"); return }
            EventLog.add("external update: installing build $build")
            result(ctx, replyPkg, req, "started")
            if (!Updater.installRootExternal(ctx, dest, replyPkg, req, build)) fail("could not start the installer")
            // on success Android replaces this app and the script sends "done"; busy resets when the process restarts
        } catch (e: Exception) { fail(e.javaClass.simpleName + ": " + (e.message ?: "").take(80)) }
    }
}

/** The two entry points for the companion app. Both reply with an explicit broadcast to reply_package (and, for UPDATE_INFO, also as the ordered result). */
class ExtUpdateReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val replyPkg = intent.getStringExtra("reply_package")?.take(120) ?: ""
        val req = intent.getStringExtra("request_id")?.take(64) ?: ""
        when (intent.action) {
            ExtUpdate.ACTION_INFO -> {
                val b = Bundle().apply {
                    putString("package", ctx.packageName); putInt("build", Updater.installedBuild(ctx))
                    putString("channel", ExtUpdate.channel(ctx)); putString("manifest_url", ExtUpdate.manifestUrl(ctx))
                    putBoolean("enabled", ExtUpdate.enabled(ctx)); putString("request_id", req)
                }
                ExtUpdate.reply(ctx, replyPkg, ExtUpdate.ACTION_INFO_REPLY, b)
                if (isOrderedBroadcast) { resultCode = 1; setResultExtras(b) }
            }
            ExtUpdate.ACTION_INSTALL -> {
                val path = intent.getStringExtra("apk_path") ?: ""; val sha = intent.getStringExtra("sha256") ?: ""
                if (path.isEmpty() || sha.length != 64) { ExtUpdate.reply(ctx, replyPkg, ExtUpdate.ACTION_RESULT, Bundle().apply { putString("status", "failed"); putString("reason", "apk_path and a 64 character sha256 are needed"); putString("request_id", req) }); return }
                val pr = goAsync()
                Thread { try { ExtUpdate.install(ctx.applicationContext, path, sha, replyPkg, req) } finally { pr.finish() } }.start()
            }
        }
    }
}
