package com.example.core

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipFile

/**
 * Read-only diagnostic inspector for Topway TS10 (and similar Android car head units)
 * to discover the installed "Color" button-illumination app, its exported components,
 * permissions, manifest action hints, and related Settings keys.
 *
 * Strictly read-only: never sends broadcasts, writes settings, or launches components.
 */
object Ts10ColorInspector {

    private val cachedSection = AtomicReference<String?>(null)

    private val LABEL_KEYWORDS = listOf(
        "color", "colour", "luz", "luces", "light", "lamp", "led", "rgb", "ambient", "ilumin", "panel", "keylight",
    )

    private val PKG_STRONG_KEYWORDS = listOf(
        "color", "colour", "ambient", "lamp", "panelled", "keylight", "backlight",
        "light", "led", "rgb", "tw.color", "topway.color", "carsetting", "mainui",
    )

    private val PKG_VENDOR_PREFIXES = listOf(
        "com.tw.", "com.topway.", "com.ts.", "com.autochips.", "com.syu.", "com.fyt.", "com.xyauto.", "com.qf.",
    )

    private val SETTING_KEYWORDS = listOf(
        "color", "colour", "rgb", "led", "light", "lamp", "panel", "illum", "backlight",
        "key_light", "button_light", "tw_", "topway", "ts10", "mcu_", "car_led", "ambient",
    )

    private val MANIFEST_STRING_KEYWORDS = listOf(
        "color", "colour", "light", "lamp", "led", "rgb", "panel", "illum", "ambient",
        "backlight", "keylight", "tw.", "topway", "ts.", "mcu", "bright", "action", "intent", "set_", "save_",
    )

    private val KNOWN_PROBE_ACTIONS = listOf(
        "com.tw.color.ACTION_SET_COLOR",
        "com.tw.color.SET_COLOR",
        "com.topway.color.SET_COLOR",
        "com.topway.action.SET_COLOR",
        "com.topway.action.PANEL_LIGHT",
        "com.ts.MainUI.SET_COLOR",
        "com.ts.action.SET_COLOR",
        "com.ts.main.color",
        "com.ts.main.action.COLOR",
        "com.syu.ms.color",
        "com.autochips.carsetting.COLOR",
    )

    fun getCachedReportSection(): String {
        return cachedSection.get() ?: "TS10 Color App: (escaneando aún... pulsa de nuevo en 2s)"
    }

    fun clearCache() {
        cachedSection.set(null)
    }

    /**
     * Runs the full read-only scan and caches the formatted text block.
     * Call from a background dispatcher (Dispatchers.IO).
     */
    fun scanAndCache(context: Context): String {
        val result = buildString {
            appendLine("--- TS10 COLOR / ILUMINACION BOTONES ---")
            runCatching {
                val pm = context.packageManager
                val packages = queryInstalledPackagesSafely(pm)
                appendLine("Paquetes visibles: ${packages.size}")

                val matched = packages
                    .mapNotNull { pi ->
                        val ai = pi.applicationInfo ?: return@mapNotNull null
                        val label = runCatching { pm.getApplicationLabel(ai)?.toString().orEmpty() }.getOrDefault("")
                        val score = scoreCandidatePackage(pi.packageName.orEmpty(), label)
                        if (score <= 0) null else Triple(score, label, pi)
                    }
                    .sortedWith(compareByDescending<Triple<Int, String, PackageInfo>> { it.first }.thenBy { it.third.packageName })
                    .take(12)

                if (matched.isEmpty()) {
                    appendLine("Apps Color/Topway detectadas: 0")
                } else {
                    appendLine("Apps Color/Topway detectadas (${matched.size}):")
                    var manifestInspected = 0
                    for ((score, label, pi) in matched) {
                        val ai = pi.applicationInfo
                        val isSys = ai != null && ((ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0)
                        val isUpd = ai != null && ((ai.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0)
                        val uid = pi.sharedUserId ?: "-"
                        val src = ai?.sourceDir ?: "-"
                        val ver = pi.versionName ?: "-"
                        appendLine("  * [s=$score] '$label' pkg=${pi.packageName} v=$ver sys=$isSys/$isUpd uid=$uid src=$src")

                        val detailed = getDetailedPackageInfoSafely(pm, pi.packageName)
                        if (detailed != null) {
                            formatComponents(detailed)?.let { compLine ->
                                appendLine("    $compLine")
                            }
                            if (detailed.applicationInfo?.metaData != null) {
                                val metaKeys = detailed.applicationInfo?.metaData?.keySet()?.take(10).orEmpty()
                                if (metaKeys.isNotEmpty()) {
                                    appendLine("    meta=${metaKeys.joinToString(",")}")
                                }
                            }
                        }

                        // Extract readable action/key hints from the top Color candidates' binary AndroidManifest.xml
                        val isTopColorCandidate = score >= 6 ||
                            pi.packageName.lowercase(Locale.US).contains("color") ||
                            label.lowercase(Locale.US).contains("color")
                        if (isTopColorCandidate && manifestInspected < 3 && ai?.sourceDir != null) {
                            manifestInspected++
                            val hints = extractManifestHintsFromApk(ai.sourceDir)
                            if (hints.isNotEmpty()) {
                                appendLine("    manifestHints=${hints.joinToString(" | ")}")
                            }
                        }
                    }
                }

                // Probe a handful of known broadcast receiver actions
                val probeHits = mutableListOf<String>()
                for (action in KNOWN_PROBE_ACTIONS) {
                    val receivers = runCatching {
                        @Suppress("DEPRECATION")
                        pm.queryBroadcastReceivers(Intent(action), 0)
                    }.getOrDefault(emptyList())
                    if (receivers.isNotEmpty()) {
                        val target = receivers.joinToString(",") { "${it.activityInfo.packageName}/${it.activityInfo.name.substringAfterLast('.')}" }
                        probeHits += "$action->$target"
                    }
                }
                if (probeHits.isNotEmpty()) {
                    appendLine("Probe Broadcasts OK: ${probeHits.joinToString(" ; ")}")
                } else {
                    appendLine("Probe Broadcasts conocidos: ninguno registrado")
                }

                // Inspect read-only Settings.System and Settings.Global keys matching LED/color terms
                appendLine(readMatchingSettings(context, Settings.System.CONTENT_URI, "Settings.System"))
                appendLine(readMatchingSettings(context, Settings.Global.CONTENT_URI, "Settings.Global"))
            }.onFailure { err ->
                appendLine("Error inspección TS10: ${err.javaClass.simpleName}: ${err.message}")
            }
            appendLine("--- FIN TS10 COLOR ---")
        }.trimEnd()

        cachedSection.set(result)
        return result
    }

    internal fun scoreCandidatePackage(packageName: String, label: String): Int {
        val pkgLower = packageName.lowercase(Locale.US)
        val lblLower = label.lowercase(Locale.US)
        if (pkgLower == "com.aistudio.symphonysync.kvrxmp") return 0

        var score = 0
        if (lblLower == "color" || lblLower == "colour") score += 10
        else if (LABEL_KEYWORDS.any { lblLower.contains(it) }) score += 5

        if (pkgLower.contains("tw.color") || pkgLower.contains("topway.color") || pkgLower.contains("ts.color")) {
            score += 10
        } else if (PKG_STRONG_KEYWORDS.any { pkgLower.contains(it) }) {
            score += 4
        }

        if (PKG_VENDOR_PREFIXES.any { pkgLower.startsWith(it) }) {
            score += 3
        }
        return score
    }

    internal fun isInterestingSettingKey(key: String): Boolean {
        val lower = key.lowercase(Locale.US)
        return SETTING_KEYWORDS.any { lower.contains(it) }
    }

    internal fun filterManifestHintStrings(rawStrings: Iterable<String>, maxCount: Int = 28): List<String> {
        val seen = LinkedHashSet<String>()
        for (raw in rawStrings) {
            val s = raw.trim()
            if (s.length !in 6..96) continue
            if (s.startsWith("http://schemas.android.com")) continue
            if (s.startsWith("androidx.")) continue
            if (s.startsWith("android.intent.category.")) continue
            if (s.startsWith("android.permission.")) continue
            if (!s.all { it.code in 32..126 }) continue
            val lower = s.lowercase(Locale.US)
            val looksStructured = s.contains('.') || s.contains('_') || s.contains('/')
            val matchesKeyword = MANIFEST_STRING_KEYWORDS.any { lower.contains(it) }
            if (looksStructured && matchesKeyword) {
                seen += s
                if (seen.size >= maxCount) break
            }
        }
        return seen.toList()
    }

    /**
     * Extracts readable ASCII / UTF-16LE strings from AndroidManifest.xml inside a system APK.
     * Capped at 15 MB APK size and 512 KB manifest size to stay fast and memory-safe.
     */
    internal fun extractManifestHintsFromApk(apkPath: String): List<String> {
        return runCatching {
            val apkFile = java.io.File(apkPath)
            if (!apkFile.exists() || !apkFile.canRead() || apkFile.length() > 15L * 1024L * 1024L) {
                return@runCatching emptyList()
            }
            ZipFile(apkFile).use { zip ->
                val entry = zip.getEntry("AndroidManifest.xml") ?: return@use emptyList()
                if (entry.size > 512L * 1024L) return@use emptyList()
                val bytes = zip.getInputStream(entry).use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(4096)
                    var total = 0
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > 512 * 1024) break
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                }
                val extracted = mutableListOf<String>()
                // Android binary XML (AXML) string pools typically use UTF-16LE, sometimes UTF-8.
                extractUtf16LePrintableRuns(bytes, extracted)
                extractAsciiPrintableRuns(bytes, extracted)
                filterManifestHintStrings(extracted)
            }
        }.getOrDefault(emptyList())
    }

    private fun extractUtf16LePrintableRuns(bytes: ByteArray, out: MutableList<String>) {
        val sb = StringBuilder()
        var i = 0
        while (i + 1 < bytes.size) {
            val lo = bytes[i].toInt() and 0xFF
            val hi = bytes[i + 1].toInt() and 0xFF
            if (hi == 0 && lo in 32..126) {
                sb.append(lo.toChar())
                i += 2
            } else {
                if (sb.length >= 6) out += sb.toString()
                sb.setLength(0)
                i += if (hi == 0 && lo == 0) 2 else 1
            }
        }
        if (sb.length >= 6) out += sb.toString()
    }

    private fun extractAsciiPrintableRuns(bytes: ByteArray, out: MutableList<String>) {
        val sb = StringBuilder()
        for (b in bytes) {
            val c = b.toInt() and 0xFF
            if (c in 32..126) {
                sb.append(c.toChar())
            } else {
                if (sb.length >= 6) out += sb.toString()
                sb.setLength(0)
            }
        }
        if (sb.length >= 6) out += sb.toString()
    }

    @Suppress("DEPRECATION")
    private fun queryInstalledPackagesSafely(pm: PackageManager): List<PackageInfo> {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0))
            } else {
                pm.getInstalledPackages(0)
            }
        }.getOrDefault(emptyList())
    }

    @Suppress("DEPRECATION")
    private fun getDetailedPackageInfoSafely(pm: PackageManager, pkg: String): PackageInfo? {
        val flags = PackageManager.GET_ACTIVITIES or
            PackageManager.GET_RECEIVERS or
            PackageManager.GET_SERVICES or
            PackageManager.GET_PROVIDERS or
            PackageManager.GET_META_DATA
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                pm.getPackageInfo(pkg, flags)
            }
        }.getOrNull()
    }

    private fun formatComponents(pi: PackageInfo): String? {
        val parts = mutableListOf<String>()
        val acts = pi.activities?.filter { it.exported }.orEmpty()
        if (acts.isNotEmpty()) {
            parts += "act=" + acts.take(6).joinToString(",") {
                "${it.name.substringAfterLast('.')}(perm=${it.permission ?: "NONE"})"
            }
        }
        val rcvs = pi.receivers?.filter { it.exported }.orEmpty()
        if (rcvs.isNotEmpty()) {
            parts += "rcv=" + rcvs.take(8).joinToString(",") {
                "${it.name.substringAfterLast('.')}(perm=${it.permission ?: "NONE"})"
            }
        }
        val svcs = pi.services?.filter { it.exported }.orEmpty()
        if (svcs.isNotEmpty()) {
            parts += "svc=" + svcs.take(8).joinToString(",") {
                "${it.name.substringAfterLast('.')}(perm=${it.permission ?: "NONE"})"
            }
        }
        val provs = pi.providers?.filter { it.exported }.orEmpty()
        if (provs.isNotEmpty()) {
            parts += "prv=" + provs.take(4).joinToString(",") {
                "${it.authority}(r=${it.readPermission ?: "NONE"},w=${it.writePermission ?: "NONE"})"
            }
        }
        return if (parts.isEmpty()) "exported=ninguno" else parts.joinToString(" ; ")
    }

    private fun readMatchingSettings(context: Context, uri: Uri, label: String): String {
        return runCatching {
            val hits = mutableListOf<String>()
            context.contentResolver.query(uri, arrayOf("name", "value"), null, null, null)?.use { cursor ->
                val nameIdx = cursor.getColumnIndex("name")
                val valIdx = cursor.getColumnIndex("value")
                if (nameIdx < 0 || valIdx < 0) return@use
                while (cursor.moveToNext()) {
                    val name = cursor.getString(nameIdx) ?: continue
                    if (isInterestingSettingKey(name)) {
                        val value = cursor.getString(valIdx)?.take(64) ?: "null"
                        hits += "$name=$value"
                        if (hits.size >= 25) break
                    }
                }
            }
            if (hits.isEmpty()) {
                "$label (color/led): ninguno"
            } else {
                "$label (${hits.size}): ${hits.joinToString(" ; ")}"
            }
        }.getOrElse { err ->
            "$label: error(${err.javaClass.simpleName})"
        }
    }
}
