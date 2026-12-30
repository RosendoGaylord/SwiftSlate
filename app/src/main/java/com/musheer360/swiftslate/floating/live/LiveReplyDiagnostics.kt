package com.musheer360.swiftslate.floating.live

import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Privacy-safe diagnostic ring buffer for the Live Reply pipeline.
 *
 * Strictly records stage names, flags, counts, durations, view IDs and direction ratios.
 * Never log chat messages, contact names, OCR text, API keys, or generated replies here.
 */
internal object LiveReplyDiagnostics {
    private const val TAG = "LiveReply"
    private const val MAX_ENTRIES = 80
    private val entries = ArrayDeque<String>(MAX_ENTRIES)
    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    private var lastPollSignature: String? = null
    private var lastPollAt = 0L

    fun info(stage: String, detail: String) = record(Log.INFO, stage, detail)

    fun warn(stage: String, detail: String) = record(Log.WARN, stage, detail)

    /**
     * Logs polling state immediately when it changes, otherwise throttles identical entries
     * to once every [throttleMs] so the buffer stays informative during idle waits.
     */
    fun poll(signature: String, detail: String, throttleMs: Long = 10_000L) {
        val now = System.currentTimeMillis()
        val emit = synchronized(entries) {
            if (signature != lastPollSignature || now - lastPollAt >= throttleMs) {
                lastPollSignature = signature
                lastPollAt = now
                true
            } else {
                false
            }
        }
        if (emit) info("POLL", detail)
    }

    fun resetPollThrottle() {
        synchronized(entries) {
            lastPollSignature = null
            lastPollAt = 0L
        }
    }

    private fun record(level: Int, stage: String, detail: String) {
        val safeDetail = detail.replace('\n', ' ').take(400)
        val line = synchronized(entries) {
            val ts = timeFormat.format(Date())
            val formatted = "$ts [$stage] $safeDetail"
            if (entries.size >= MAX_ENTRIES) entries.removeFirst()
            entries.addLast(formatted)
            formatted
        }
        runCatching {
            if (level >= Log.WARN) Log.w(TAG, line) else Log.i(TAG, line)
        }
    }

    fun snapshot(): String = synchronized(entries) {
        if (entries.isEmpty()) "No Live Reply diagnostic events recorded yet."
        else entries.joinToString("\n")
    }

    fun latest(count: Int = 18): String = synchronized(entries) {
        if (entries.isEmpty()) "No Live Reply diagnostic events recorded yet."
        else entries.takeLast(count).joinToString("\n")
    }

    fun clear() {
        synchronized(entries) {
            entries.clear()
            lastPollSignature = null
            lastPollAt = 0L
        }
    }
}
