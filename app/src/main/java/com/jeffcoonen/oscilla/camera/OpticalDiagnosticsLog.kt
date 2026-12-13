package com.jeffcoonen.oscilla.camera

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Lightweight thread-safe in-memory ring buffer capturing Camera2, stabilization,
 * 1-second cadence detection, and offline OCR diagnostics so the user can copy
 * and share device logs directly from the Measure screen without needing ADB.
 */
object OpticalDiagnosticsLog {

    private const val MAX_ENTRIES = 180
    private val lock = Any()
    private val entries = ArrayDeque<String>(MAX_ENTRIES + 4)
    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    fun record(tag: String, message: String) {
        val ts = synchronized(timeFmt) { timeFmt.format(Date()) }
        val line = "$ts [$tag] $message"
        synchronized(lock) {
            if (entries.size >= MAX_ENTRIES) {
                entries.removeFirst()
            }
            entries.addLast(line)
        }
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
        }
    }

    fun formatReport(): String {
        val snapshot = synchronized(lock) { entries.toList() }
        val header = buildString {
            appendLine("=== Oscilla Optical Diagnostics ===")
            appendLine("Device: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} (Android ${android.os.Build.VERSION.RELEASE}, API ${android.os.Build.VERSION.SDK_INT})")
            appendLine("Entries: ${snapshot.size}")
            appendLine("--------------------------------------")
        }
        return if (snapshot.isEmpty()) {
            header + "(No camera events recorded yet — open Measure screen and aim at a watch first.)"
        } else {
            header + snapshot.joinToString("\n")
        }
    }
}
