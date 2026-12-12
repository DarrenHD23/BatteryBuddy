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

/** The skins. A skin is a Look: which gauge drawing to use, its colours and fonts, and how the strip and buttons are
 *  styled. To add one: add a Look to [list] (and, for a new gauge drawing, a function in ArcGaugeView). The picker and
 *  its thumbnails are made from the list, and each thumbnail is the real gauge drawn with that skin. */
object Skins {
    class Look(
        val id: Int, val name: String, val note: String,
        val gauge: Int,              // 0 segmented arc, 1 fine ticks, 2 minimal, 3 analog pointer, 4 bold blocks, 5 glowing ring, 6 wedge bars, 7 numbered scale, 8 frosted glass
        val accent: Int,             // units, strip line, selected button
        val accentDay: Int,          // the same on the light (day) background
        val accent2: Int,            // second colour in the strip line
        val bgTop: Int, val bgBottom: Int,   // dashboard background at night
        val ramp: IntArray,          // gauge colours, low to high
        val numFont: String, val italic: Boolean,
        val stripFlat: Boolean,      // strip is a single hairline instead of the tapered outline
        val chip: Int, val chipStroke: Int,  // buttons and tabs
    )

    private fun c(s: String) = Color.parseColor(s)

    val list = listOf(
        Look(7, "Modern 1", "A numbered scale with a marker riding on it and a lit band, in steel blues", 7,
            c("#5BB8FF"), c("#1F6FB8"), c("#3D7BFF"), c("#050A14"), c("#0C1830"),
            intArrayOf(c("#86E4FF"), c("#3DB0FF"), c("#2A7BFF"), c("#2457E6")),
            "sans-serif-condensed", false, false, Color.argb(160, 10, 20, 40), Color.argb(120, 91, 184, 255)),
        Look(1, "Modern 2", "A fine dial with tick marks, upright numbers and a glowing pointer", 1,
            c("#8FD8FF"), c("#0B6FD6"), c("#4C7DFF"), c("#03060B"), c("#0A1424"),
            intArrayOf(c("#22D3EE"), c("#1E90FF"), c("#8E5CFF"), c("#FF4FA3"), c("#FF3B4E")),
            "sans-serif-light", false, false, Color.argb(150, 12, 20, 36), Color.argb(120, 143, 216, 255)),
        Look(2, "Modern 3", "Minimal: one thin arc, very large numbers, nothing else", 2,
            c("#EEF2F7"), c("#2A3340"), c("#9AA7B8"), c("#050506"), c("#0C0D10"),
            intArrayOf(c("#FFFFFF"), c("#E8EDF2")),
            "sans-serif-light", false, true, Color.argb(160, 18, 18, 20), Color.argb(90, 255, 255, 255)),
        Look(3, "Modern 4", "An analog dial with tick marks and an amber pointer", 3,
            c("#FF9F1C"), c("#C26A00"), c("#FF5A36"), c("#07090C"), c("#14171D"),
            intArrayOf(c("#FFC53D"), c("#FF9F1C"), c("#FF5A36")),
            "sans-serif-condensed", false, false, Color.argb(170, 22, 18, 12), Color.argb(130, 255, 159, 28)),
        Look(4, "Modern 5", "Bold separate blocks in teal", 4,
            c("#3DE0C8"), c("#0E9C8A"), c("#2AA8FF"), c("#04090B"), c("#0A171C"),
            intArrayOf(c("#3DE0C8"), c("#2AD0F0"), c("#2AA8FF"), c("#6C8CFF")),
            "sans-serif-medium", false, false, Color.argb(160, 8, 22, 26), Color.argb(120, 61, 224, 200)),
        Look(5, "Modern 6", "A thick glowing ring in rose gold with fine inner lines", 5,
            c("#FFB48A"), c("#C0583A"), c("#FF6B8A"), c("#08060C"), c("#15111D"),
            intArrayOf(c("#FFD7A8"), c("#FFB48A"), c("#FF7A6B"), c("#FF4F8A")),
            "sans-serif-light", false, false, Color.argb(165, 22, 14, 24), Color.argb(120, 255, 180, 138)),
        Look(6, "Modern 7", "Radial bars that grow taller as the value rises, in red", 6,
            c("#FF3B3B"), c("#C41E1E"), c("#D9DEE5"), c("#050505"), c("#101113"),
            intArrayOf(c("#EDEFF2"), c("#FF8A5B"), c("#FF3B3B")),
            "sans-serif-medium", false, true, Color.argb(170, 16, 16, 18), Color.argb(120, 255, 59, 59)),
        Look(0, "Modern 8", "Segmented arcs with italic numbers (the original look)", 0,
            c("#2AA8FF"), c("#2A78C8"), c("#8E5CFF"), c("#04070D"), c("#0B1626"),
            intArrayOf(c("#22D3EE"), c("#1E90FF"), c("#8E5CFF"), c("#FF4FA3"), c("#FF3B4E")),
            "sans-serif-light", true, false, Color.argb(150, 20, 20, 40), Color.argb(120, 255, 255, 255)),
        Look(8, "Glass", "A thick frosted-glass band with outer tick marks, scale numbers and a small blue marker", 8,
            c("#6FD8F0"), c("#0B7C95"), c("#4C8DFF"), c("#070B12"), c("#121A26"),
            intArrayOf(c("#FFFFFF"), c("#E6F0FA")),
            "sans-serif-light", false, true, Color.argb(120, 40, 52, 70), Color.argb(110, 255, 255, 255)),
    )

    @Volatile var current = 7
    fun lookOf(id: Int): Look = list.firstOrNull { it.id == id } ?: list[0]
    val look: Look get() = lookOf(current)
    fun name(id: Int) = lookOf(id).name

    /** A colour on a skin's ramp, t from 0 (low) to 1 (high). */
    fun gradFor(id: Int, t: Float): Int {
        val stops = lookOf(id).ramp
        if (stops.size == 1) return stops[0]
        val k = t.coerceIn(0f, 1f) * (stops.size - 1)
        val i = minOf(k.toInt(), stops.size - 2)
        val f = k - i
        val a = stops[i]; val b = stops[i + 1]
        return Color.rgb((Color.red(a) + (Color.red(b) - Color.red(a)) * f).toInt(), (Color.green(a) + (Color.green(b) - Color.green(a)) * f).toInt(), (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * f).toInt())
    }
    fun grad(t: Float) = gradFor(current, t)
}
