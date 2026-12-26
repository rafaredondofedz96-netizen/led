package com.example.core

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/**
 * Controls Topway TS10 physical/touch button RGB backlighting via `/sys/class/tw/misc/led`.
 *
 * Protocol verified directly from `com.tw.color` (`ColorActivity.m`) on the user's TS10:
 * - Sysfs path: `/sys/class/tw/misc/led` (`-rw-rw-rw-`)
 * - Payload: 10-byte lowercase ASCII hex `"0x%08x"` (no trailing newline), e.g. `"0x00ff006e"`.
 * - Byte layout: `0x00RRGGBB`.
 * - Special case: `ColorActivity.m` treats `0x00FFFFFF` as unset and replaces it with `0x0078B4D2`,
 *   so pure white is nudged to `0x00FEFEFE`.
 *
 * Safe on non-TS10 devices: silently becomes a no-op if `/sys/class/tw/misc/led` is missing or
 * not writable. All writes are throttled and executed strictly on `Dispatchers.IO`.
 */
object Ts10PanelLedController {

    const val SYSFS_LED_PATH = "/sys/class/tw/misc/led"
    private const val MIN_SMOOTH_INTERVAL_MS = 700L
    private const val MIN_FORCE_INTERVAL_MS = 180L
    private const val TOPWAY_DEFAULT_SENTINEL = 0x00FFFFFF
    private const val SAFE_PURE_WHITE = 0x00FEFEFE

    private val writeLock = Any()
    private val lastWrittenRgb = AtomicInteger(-1)
    private val lastWriteElapsedMs = AtomicLong(0L)
    private val writeInFlight = AtomicBoolean(false)
    private val lastErrorLoggedElapsedMs = AtomicLong(0L)
    private val supportedCache = AtomicReference<Boolean?>(null)

    fun isSupported(forceRecheck: Boolean = false): Boolean {
        if (!forceRecheck) {
            supportedCache.get()?.let { return it }
        }
        val ok = runCatching {
            val f = File(SYSFS_LED_PATH)
            f.exists() && f.canWrite()
        }.getOrDefault(false)
        supportedCache.set(ok)
        return ok
    }

    /**
     * Converts any ARGB color into Topway's exact 10-byte `"0x00rrggbb"` sysfs payload.
     */
    fun formatSysfsColor(argb: Int): String {
        val rgb24 = sanitizeRgb24(argb)
        return String.format(Locale.US, "0x%08x", rgb24)
    }

    internal fun sanitizeRgb24(argb: Int): Int {
        val rgb24 = argb and 0x00FFFFFF
        return if (rgb24 == TOPWAY_DEFAULT_SENTINEL) SAFE_PURE_WHITE else rgb24
    }

    internal fun shouldWriteColor(
        targetRgb24: Int,
        previousRgb24: Int,
        elapsedSinceLastMs: Long,
        force: Boolean,
        minSmoothIntervalMs: Long = MIN_SMOOTH_INTERVAL_MS,
        minForceIntervalMs: Long = MIN_FORCE_INTERVAL_MS,
    ): Boolean {
        if (targetRgb24 == previousRgb24) return false
        if (previousRgb24 == -1) return true
        val minInterval = if (force) minForceIntervalMs else minSmoothIntervalMs
        if (elapsedSinceLastMs < minInterval) return false
        if (force) return true
        val dr = abs(((targetRgb24 shr 16) and 0xFF) - ((previousRgb24 shr 16) and 0xFF))
        val dg = abs(((targetRgb24 shr 8) and 0xFF) - ((previousRgb24 shr 8) and 0xFF))
        val db = abs((targetRgb24 and 0xFF) - (previousRgb24 and 0xFF))
        val maxDelta = maxOf(dr, dg, db)
        // Allow small final-settle updates after >= 2x the smooth interval so we always land
        // on the exact target color of a song even if the final delta is < 8.
        return maxDelta >= 8 || elapsedSinceLastMs >= (minSmoothIntervalMs * 2L)
    }

    fun applyColorAsync(
        scope: CoroutineScope,
        argb: Int,
        force: Boolean = false,
        note: String = "SYNC",
    ) {
        if (!isSupported()) return
        val rgb24 = sanitizeRgb24(argb)
        val nowMs = SystemClock.elapsedRealtime()
        val prev = lastWrittenRgb.get()
        val elapsed = (nowMs - lastWriteElapsedMs.get()).coerceAtLeast(0L)
        if (!shouldWriteColor(rgb24, prev, elapsed, force)) return
        if (!writeInFlight.compareAndSet(false, true)) return

        scope.launch(Dispatchers.IO) {
            try {
                writeSysfsNow(rgb24, note)
            } finally {
                writeInFlight.set(false)
            }
        }
    }

    private fun writeSysfsNow(rgb24: Int, note: String) {
        val payload = String.format(Locale.US, "0x%08x", rgb24)
        synchronized(writeLock) {
            runCatching {
                FileOutputStream(SYSFS_LED_PATH).use { fos ->
                    fos.write(payload.toByteArray(Charsets.US_ASCII))
                }
                lastWrittenRgb.set(rgb24)
                lastWriteElapsedMs.set(SystemClock.elapsedRealtime())
                DiagnosticLogger.log("TS10-LED", "$payload ($note)")
            }.onFailure { err ->
                val nowMs = SystemClock.elapsedRealtime()
                if ((nowMs - lastErrorLoggedElapsedMs.get()) >= 10_000L) {
                    lastErrorLoggedElapsedMs.set(nowMs)
                    DiagnosticLogger.log(
                        "TS10-LED",
                        "Error escribiendo $payload: ${err.javaClass.simpleName}: ${err.message}",
                        isError = true,
                    )
                }
            }
        }
    }

    fun diagnosticSummary(enabled: Boolean): String {
        if (!isSupported()) return "N/A"
        if (!enabled) return "OFF"
        val last = lastWrittenRgb.get()
        return if (last < 0) "ON(-)" else String.format(Locale.US, "ON(0x%08x)", last)
    }
}
