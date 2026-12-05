package com.example.fiskertemp

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Finds the newest build on GitHub, downloads it and installs it (as root where possible, keeping the app's settings). */
object Updater {
    private const val API = "https://api.github.com/repos/DarrenHD23/BatteryBuddy/releases?per_page=100"
    const val ACTION_STATUS = "com.example.fiskertemp.INSTALL_STATUS"

    class Release(val build: Int, val title: String, val notes: String, val apkUrl: String, val size: Long, val token: String = "")

    fun installedBuild(ctx: Context): Int = try {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode.toInt() else @Suppress("DEPRECATION") pi.versionCode
    } catch (e: Exception) { 0 }

    private fun open(url: String, token: String = ""): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 30000; c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "FiskerBatteryBuddy")
        c.setRequestProperty("Accept", "application/vnd.github+json")
        if (token.isNotEmpty()) c.setRequestProperty("Authorization", "Bearer $token")
        return c
    }

    /** Why the last check or download failed, in plain words (for the message and the event log). */
    @Volatile var lastError = ""
    private fun why(e: Exception): String = when (e) {
        is java.net.UnknownHostException -> "this device cannot look up github.com (no internet or DNS)"
        is java.net.SocketTimeoutException -> "GitHub did not answer in time (slow or no connection)"
        is javax.net.ssl.SSLException -> "a secure connection to GitHub could not be made (" + (e.message ?: "TLS error").take(80) + "); check the device's date and time"
        is java.net.ConnectException -> "could not connect to GitHub (no internet?)"
        else -> e.javaClass.simpleName + ": " + (e.message ?: "").take(80)
    }
    private fun whyHttp(c: HttpURLConnection): String {
        val code = c.responseCode
        val left = c.getHeaderField("X-RateLimit-Remaining")
        return if ((code == 403 || code == 429) && left == "0") "GitHub's hourly limit for this internet connection is used up (HTTP $code); try again in a while"
        else "GitHub answered HTTP $code"
    }

    /** The newest release (by build number) that has an APK attached, or null if none / offline. Call off the main thread. */
    fun latest(beta: Boolean = false, installed: Int = 0, token: String = ""): Release? = try {
        val dev = token.isNotEmpty()    // with the owner's token GitHub also lists the draft developer builds, and the APKs download through the API
        lastError = ""
        val c = open(API, token)
        if (c.responseCode != 200) { lastError = whyHttp(c); null } else {
            val arr = JSONArray(c.inputStream.bufferedReader().readText())
            var best: Release? = null
            val notesBy = HashMap<Int, Pair<String, String>>()    // build -> (title, notes) for every release, tests included
            for (i in 0 until arr.length()) {
                val r = arr.getJSONObject(i)
                if (r.optBoolean("draft") && !dev) continue
                val tag = r.optString("tag_name")
                val n = tag.removePrefix("build-").toIntOrNull() ?: continue
                notesBy[n] = Pair(r.optString("name", "Build $n"), cleanNotes(r.optString("body")))
                val assets = r.optJSONArray("assets") ?: continue
                var url = ""; var size = 0L
                for (j in 0 until assets.length()) {
                    val a = assets.getJSONObject(j)
                    if (a.optString("name").endsWith(".apk")) { url = if (dev) a.optString("url") else a.optString("browser_download_url"); size = a.optLong("size"); break }
                }
                if (url.isEmpty()) continue
                if (r.optBoolean("prerelease") && !beta && !dev) continue   // test builds are only offered to people who joined the beta
                if (best == null || n > best.build) best = Release(n, r.optString("name", "Build $n"), cleanNotes(r.optString("body")), url, size, if (dev) token else "")
            }
            // one list of everything that changed since the installed build, newest first (test builds' notes included)
            best?.let { b ->
                val builds = notesBy.keys.filter { it > installed && it <= b.build }.sortedDescending()
                if (builds.size > 1) {
                    val text = builds.joinToString("\n\n") { k -> "Build $k\n" + (notesBy[k]?.second ?: "") }
                    best = Release(b.build, b.title, text, b.apkUrl, b.size, b.token)
                }
            }
            best
        }
    } catch (e: Exception) { lastError = why(e); null }

    /** Every release's notes from the first build to the newest, newest first, as (title, notes). Pre-releases only if [beta]; drafts only with the owner's [token]. Null if offline. Call off the main thread. */
    fun allNotes(beta: Boolean = false, token: String = ""): List<Pair<String, String>>? = try {
        val dev = token.isNotEmpty()
        val found = HashMap<Int, Pair<String, String>>()
        var page = 1
        while (page <= 20) {
            val c = open(API + "&page=" + page, token)
            if (c.responseCode != 200) { if (page == 1) throw RuntimeException("http " + c.responseCode) else break }
            val arr = JSONArray(c.inputStream.bufferedReader().readText())
            if (arr.length() == 0) break
            for (i in 0 until arr.length()) {
                val r = arr.getJSONObject(i)
                if (r.optBoolean("draft") && !dev) continue
                if (r.optBoolean("prerelease") && !beta && !dev) continue
                val n = r.optString("tag_name").removePrefix("build-").toIntOrNull() ?: continue
                found[n] = Pair(r.optString("name", "Build $n"), cleanNotes(r.optString("body")))
            }
            if (arr.length() < 100) break
            page++
        }
        found.keys.sortedDescending().map { found[it]!! }
    } catch (e: Exception) { null }

    /** Release notes without the commit trailers. */
    fun cleanNotes(raw: String): String =
        raw.lines().filterNot { it.startsWith("Co-Authored-By", true) || it.startsWith("Claude-Session", true) }.joinToString("\n").trim()
            .ifEmpty { "No release notes." }

    /** Downloads to [dest]; reports 0..100. Throws on failure. */
    fun download(r: Release, dest: File, onProgress: (Int) -> Unit) {
        var c = open(r.apkUrl, r.token)
        c.setRequestProperty("Accept", "application/octet-stream")
        if (r.token.isNotEmpty()) {
            // GitHub answers the API asset address with a redirect to a signed address: follow it by hand, without the token
            c.instanceFollowRedirects = false
            var hops = 0
            while (c.responseCode in 301..308 && hops++ < 5) {
                val loc = c.getHeaderField("Location") ?: break
                c = open(loc); c.setRequestProperty("Accept", "application/octet-stream")
            }
        }
        if (c.responseCode != 200) throw RuntimeException("download failed (${c.responseCode})")
        val total = if (c.contentLengthLong > 0) c.contentLengthLong else r.size
        dest.parentFile?.mkdirs()
        var done = 0L; var last = -1
        c.inputStream.use { inp ->
            dest.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = inp.read(buf); if (n < 0) break
                    out.write(buf, 0, n); done += n
                    if (total > 0) { val p = (done * 100 / total).toInt().coerceIn(0, 100); if (p != last) { last = p; onProgress(p) } }
                }
            }
        }
        if (total > 0 && done < total) throw RuntimeException("download incomplete")
        onProgress(100)
    }

    fun rootAvailable(): Boolean = Root.exec("id").let { it.ok && it.out.contains("uid=0") }

    /**
     * Installs the APK as root. A normal "replace" install keeps every setting. Only if Android refuses it because the old
     * app was signed with a different key does the script copy the settings aside, uninstall, install, put the settings
     * back and fix their owner. It runs detached, because installing kills this app, and starts the new one when done.
     */
    /** Restarts the Pulse as root (Settings > Restart Pulse): the usual reboot commands one after another, the last one is an immediate restart. Runs detached. */
    fun rebootRoot(ctx: Context): Boolean {
        val sh = """
sync; sleep 3
reboot; sleep 12
/system/bin/reboot; sleep 12
svc power reboot; sleep 12
setprop sys.powerctl reboot; sleep 12
reboot -f; sleep 12
echo 1 > /proc/sys/kernel/sysrq; echo b > /proc/sysrq-trigger
""".trim()
        val f = File(ctx.cacheDir, "bb_reboot.sh")
        f.writeText(sh)
        f.setReadable(true, false)
        return Root.exec("nohup setsid sh ${f.absolutePath} >/dev/null 2>&1 &").ok
    }

    // Besides installing, the script records the system log to /data/local/tmp/bb_logcat.txt* for 90 s: if the Pulse restarts during that time
    // the file survives, and the next app start copies the restart-related lines into the event log (MainActivity.readRebootRecorder).
    fun installRoot(ctx: Context, apk: File): Boolean {
        val pkg = ctx.packageName
        val sh = """
PKG=@PKG; A=/data/local/tmp/bb_update.apk; B=/data/local/tmp/bb_backup
cp @SRC §A && chmod 644 §A
sleep 3
rm -f /data/local/tmp/bb_logcat.txt*
nohup logcat -b all -v threadtime -f /data/local/tmp/bb_logcat.txt -r 1024 -n 2 >/dev/null 2>&1 &
LP=§!
R=§(pm install -r §A 2>&1)
case "§R" in
*Success*) ;;
*INCOMPATIBLE*)
  rm -rf §B; mkdir -p §B
  for d in shared_prefs files databases; do [ -d /data/data/§PKG/§d ] && cp -a /data/data/§PKG/§d §B/; done
  pm uninstall §PKG
  R=§(pm install §A 2>&1)
  case "§R" in
  *Success*)
    U=§(stat -c %u /data/data/§PKG)
    for d in shared_prefs files databases; do
      if [ -d §B/§d ]; then rm -rf /data/data/§PKG/§d; cp -a §B/§d /data/data/§PKG/; chown -R §U:§U /data/data/§PKG/§d; fi
    done
    restorecon -R /data/data/§PKG ;;
  esac ;;
esac
# (the app is not started again: the update leaves it closed, the user opens it)
rm -f §A
sleep 90
kill §LP 2>/dev/null
rm -f /data/local/tmp/bb_logcat.txt*
""".trim().replace("§", "$").replace("@PKG", pkg).replace("@SRC", apk.absolutePath)
        val f = File(ctx.cacheDir, "bb_update.sh")
        f.writeText(sh)
        f.setReadable(true, false)
        val r = Root.exec("nohup setsid sh ${f.absolutePath} >/data/local/tmp/bb_update.log 2>&1 &")
        return r.ok
    }

    /**
     * The install for a file handed over by another app (ExtUpdate): a plain replace install only. It never uninstalls and never accepts another
     * signing key (that fallback is only for the app's own updater). When it is done it tells [replyPkg] "done" or "failed" with the reason.
     */
    fun installRootExternal(ctx: Context, apk: File, replyPkg: String, req: String, build: Int): Boolean {
        val ok = Regex("[A-Za-z0-9._-]*")
        val rp = if (ok.matches(replyPkg)) replyPkg else ""; val rq = if (ok.matches(req)) req else ""
        val bc = if (rp.isEmpty()) ":" else "am broadcast --user 0 -a ${ExtUpdate.ACTION_RESULT} -p @RP --es status §S --es reason \"§W\" --es request_id \"@RQ\" --ei installed_build @BUILD"
        val sh = """
A=/data/local/tmp/bb_ext.apk
cp @SRC §A && chmod 644 §A
R=§(pm install -r §A 2>&1)
rm -f §A
case "§R" in
*Success*) S=done; W="" ;;
*) S=failed; W=§(echo "§R" | head -c 120 | tr -c 'A-Za-z0-9 _.:-' ' ') ;;
esac
@BC >/dev/null 2>&1
""".trim().replace("@BC", bc).replace("§", "$").replace("@SRC", apk.absolutePath).replace("@RP", rp).replace("@RQ", rq).replace("@BUILD", build.toString())
        val f = File(ctx.cacheDir, "bb_ext_update.sh")
        f.writeText(sh)
        f.setReadable(true, false)
        return Root.exec("nohup setsid sh ${f.absolutePath} >/data/local/tmp/bb_ext_update.log 2>&1 &").ok
    }

    /** Without root: Android's own installer asks the user to confirm. The old app must have been signed with the same key. */
    fun installSession(ctx: Context, apk: File) {
        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        val id = pi.createSession(params)
        pi.openSession(id).use { s ->
            apk.inputStream().use { inp -> s.openWrite("update.apk", 0, apk.length()).use { out -> inp.copyTo(out); s.fsync(out) } }
            val intent = Intent(ACTION_STATUS).setPackage(ctx.packageName)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            s.commit(PendingIntent.getBroadcast(ctx, id, intent, flags).intentSender)
        }
    }
}
