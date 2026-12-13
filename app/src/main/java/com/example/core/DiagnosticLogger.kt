package com.example.core

import android.os.Build
import com.example.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class DiagnosticStats(
    val eventCount: Int = 0,
    val txCount: Int = 0,
    val errorCount: Int = 0,
    val lastLine: String = "Sin eventos registrados aún",
)

object DiagnosticLogger {

    private const val MAX_ENTRIES = 220
    private val lock = Any()
    private val entries = ArrayDeque<String>(MAX_ENTRIES + 4)
    private var lastEventWallMs: Long = 0L
    private var totalTxCount: Int = 0
    private var totalErrorCount: Int = 0
    private var totalGattDisconnects: Int = 0
    private var totalBootTriggers: Int = 0
    private var lastStatsEmitWallMs: Long = 0L

    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    private val _stats = MutableStateFlow(DiagnosticStats())
    val stats: StateFlow<DiagnosticStats> = _stats.asStateFlow()

    fun log(category: String, message: String, isError: Boolean = false) {
        val nowMs = System.currentTimeMillis()
        val line: String
        val shouldEmitStats: Boolean
        val snapshotStats: DiagnosticStats
        synchronized(lock) {
            val delta = if (lastEventWallMs == 0L) 0L else (nowMs - lastEventWallMs).coerceAtLeast(0L)
            lastEventWallMs = nowMs
            val stamp = timeFormat.format(Date(nowMs))
            line = "$stamp (+${delta}ms) [$category] $message"
            if (entries.size >= MAX_ENTRIES) {
                entries.removeFirst()
            }
            entries.addLast(line)

            when (category) {
                "TX" -> totalTxCount++
                "BOOT" -> totalBootTriggers++
                "GATT" -> if (message.contains("DISCONNECTED", ignoreCase = true)) totalGattDisconnects++
            }
            if (isError) totalErrorCount++

            shouldEmitStats = isError || category != "TX" || (nowMs - lastStatsEmitWallMs) >= 420L
            if (shouldEmitStats) {
                lastStatsEmitWallMs = nowMs
            }

            snapshotStats = DiagnosticStats(
                eventCount = entries.size,
                txCount = totalTxCount,
                errorCount = totalErrorCount,
                lastLine = line,
            )
        }
        if (shouldEmitStats) {
            _stats.value = snapshotStats
        }
    }

    fun logTx(
        deviceName: String,
        address: String,
        charShortUuid: String,
        writeTypeLabel: String,
        hex: String,
        latencyMs: Long,
        statusOk: Boolean,
        note: String = "",
    ) {
        val tail = if (note.isNotBlank()) " | $note" else ""
        val statusStr = if (statusOk) "OK ${latencyMs}ms" else "FAIL ${latencyMs}ms"
        log(
            category = "TX",
            message = "$deviceName($address/$charShortUuid/$writeTypeLabel) -> $hex | $statusStr$tail",
            isError = !statusOk,
        )
    }

    fun getRecentLines(limit: Int = 120): List<String> {
        synchronized(lock) {
            val start = (entries.size - limit).coerceAtLeast(0)
            return entries.drop(start)
        }
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
            lastEventWallMs = 0L
            lastStatsEmitWallMs = 0L
            totalTxCount = 0
            totalErrorCount = 0
            totalGattDisconnects = 0
            totalBootTriggers = 0
        }
        _stats.value = DiagnosticStats()
    }

    fun buildFullReport(
        headerLines: List<String>,
        maxLines: Int = 180,
    ): String {
        val sb = StringBuilder()
        sb.appendLine("=== SYMPHONYSYNC REPORTE DIAGNOSTICO ===")
        sb.appendLine("App: v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})")
        val model = runCatching { "${Build.MANUFACTURER} ${Build.MODEL}" }.getOrDefault("Unknown")
        val androidVer = runCatching { "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})" }.getOrDefault("Android")
        sb.appendLine("Dispositivo: $model | $androidVer")
        headerLines.forEach { sb.appendLine(it) }

        val copiedEntries: List<String>
        val txCnt: Int
        val errCnt: Int
        val discCnt: Int
        val bootCnt: Int
        synchronized(lock) {
            txCnt = totalTxCount
            errCnt = totalErrorCount
            discCnt = totalGattDisconnects
            bootCnt = totalBootTriggers
            val start = (entries.size - maxLines).coerceAtLeast(0)
            copiedEntries = entries.drop(start)
        }
        sb.appendLine("Contadores: TX=$txCnt | Errores=$errCnt | GATT_Desc=$discCnt | Arranques=$bootCnt")
        sb.appendLine("--- REGISTRO DE EVENTOS (${copiedEntries.size}) ---")
        if (copiedEntries.isEmpty()) {
            sb.appendLine("(Sin eventos todavía)")
        } else {
            copiedEntries.forEach { sb.appendLine(it) }
        }
        sb.appendLine("=== FIN REPORTE ===")
        return sb.toString()
    }
}
