package com.example.core

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipFile

/**
 * TEMPORARY read-only diagnostic inspector for `com.tw.color` on the user's Topway TS10.
 *
 * Strictly read-only:
 * - Never loads or executes external DEX code.
 * - Never invokes TWUtil or sends broadcasts/writes to the MCU.
 * - Only reads public metadata + `classes.dex` string/method/class metadata inside the
 *   installed `com.tw.color` APK so we can verify whether safe button-color sync is possible.
 *
 * Remove this file and its 2 call sites in `SyncEngine.kt` once the report is collected.
 */
object Ts10ColorInspector {

    private const val TARGET_PKG = "com.tw.color"
    private const val MAX_APK_BYTES = 8L * 1024L * 1024L
    private const val MAX_DEX_BYTES = 4 * 1024 * 1024

    private val cachedSection = AtomicReference<String?>(null)

    private val TW_CLASS_CANDIDATES = listOf(
        "android.tw.john.TWUtil",
        "android.tw.TWUtil",
        "com.tw.util.TWUtil",
        "android.tw.john.TWService",
        "com.tw.service.TWUtil",
    )

    private val STRING_KEYWORDS = listOf(
        "tw", "color", "colour", "rgb", "led", "light", "lamp", "panel", "key", "illum",
        "mcu", "action", "intent", "broadcast", "pref", "setting", "sys.", "persist.",
        "/dev/", "/sys/", "tty", "uart", "write", "read", "send", "save", "set_", "get_",
        "open", "service", "receiver", "binder", "aidl", "bright", "hue", "argb",
    )

    fun getCachedReportSection(): String {
        return cachedSection.get() ?: "TS10 Color DeepScan: (escaneando aún... pulsa de nuevo en 2s)"
    }

    fun clearCache() {
        cachedSection.set(null)
    }

    fun scanAndCache(context: Context): String {
        val result = buildString {
            appendLine("--- TS10 COM.TW.COLOR ANALISIS ---")
            runCatching {
                // 1) Check whether Topway's framework TWUtil class is accessible (reflection read-only, no invoke)
                val foundClasses = mutableListOf<String>()
                for (clsName in TW_CLASS_CANDIDATES) {
                    val cls = runCatching { Class.forName(clsName, false, context.classLoader) }.getOrNull()
                    if (cls != null) {
                        val methods = runCatching {
                            cls.declaredMethods
                                .filter { it.name in setOf("open", "start", "close", "stop", "write", "send", "addHandler", "getInstance") }
                                .take(12)
                                .joinToString(",") { m ->
                                    "${m.name}(${m.parameterTypes.joinToString("/") { it.simpleName }})"
                                }
                        }.getOrDefault("-")
                        val ctors = runCatching {
                            cls.declaredConstructors
                                .take(4)
                                .joinToString(",") { c ->
                                    "(${c.parameterTypes.joinToString("/") { it.simpleName }})"
                                }
                        }.getOrDefault("-")
                        foundClasses += "$clsName ctors=[$ctors] methods=[$methods]"
                    }
                }
                if (foundClasses.isEmpty()) {
                    appendLine("TWUtil framework: no accesible via Class.forName")
                } else {
                    foundClasses.forEach { appendLine("TWUtil OK: $it") }
                }

                // 2) Locate com.tw.color APK and read its DEX metadata (strings + classes + method refs + Color* constants)
                val pi = runCatching {
                    @Suppress("DEPRECATION")
                    context.packageManager.getPackageInfo(TARGET_PKG, 0)
                }.getOrNull()
                val apkPath = pi?.applicationInfo?.sourceDir
                if (apkPath.isNullOrBlank()) {
                    appendLine("APK $TARGET_PKG: no encontrado")
                    return@runCatching
                }
                val apkFile = File(apkPath)
                appendLine("APK: $apkPath (${apkFile.length()} bytes, canRead=${apkFile.canRead()})")
                if (!apkFile.canRead()) {
                    appendLine("Sin permiso de lectura del APK")
                    return@runCatching
                }
                if (apkFile.length() > MAX_APK_BYTES) {
                    appendLine("APK demasiado grande (>8MB) para inspeccion rápida")
                    return@runCatching
                }

                ZipFile(apkFile).use { zip ->
                    val entryNames = zip.entries().asSequence().map { it.name }.toList()
                    val dexEntries = entryNames.filter { it.endsWith(".dex") }.sorted()
                    val libEntries = entryNames.filter { it.startsWith("lib/") }
                    appendLine("DEX=${dexEntries.joinToString(",")} | libs=${if (libEntries.isEmpty()) "ninguna" else libEntries.take(8).joinToString(",")}")

                    for (dexName in dexEntries.take(2)) {
                        val entry = zip.getEntry(dexName) ?: continue
                        val dexBytes = readBounded(zip, entry.name, MAX_DEX_BYTES)
                        if (dexBytes == null) {
                            appendLine("  [$dexName] omitido (tamaño)")
                            continue
                        }
                        val summary = parseDexSummary(dexBytes)
                        appendLine("  [$dexName] size=${dexBytes.size} strings=${summary.totalStrings} classes=${summary.totalClasses}")
                        if (summary.ownClasses.isNotEmpty()) {
                            appendLine("    clases=${summary.ownClasses.joinToString(",")}")
                        }
                        if (summary.interestingMethodRefs.isNotEmpty()) {
                            appendLine("    metodos=${summary.interestingMethodRefs.joinToString(" | ")}")
                        }
                        if (summary.interestingStrings.isNotEmpty()) {
                            appendLine("    strings=${summary.interestingStrings.joinToString(" | ")}")
                        }
                        if (summary.twCallsWithConsts.isNotEmpty()) {
                            appendLine("    calls=${summary.twCallsWithConsts.joinToString(" || ")}")
                        }
                    }
                }
            }.onFailure { err ->
                appendLine("Error análisis: ${err.javaClass.simpleName}: ${err.message}")
            }
            appendLine("--- FIN TS10 COLOR ANALISIS ---")
        }.trimEnd()

        cachedSection.set(result)
        return result
    }

    internal data class DexSummary(
        val totalStrings: Int = 0,
        val totalClasses: Int = 0,
        val ownClasses: List<String> = emptyList(),
        val interestingMethodRefs: List<String> = emptyList(),
        val interestingStrings: List<String> = emptyList(),
        val twCallsWithConsts: List<String> = emptyList(),
    )

    private fun readBounded(zip: ZipFile, entryName: String, maxBytes: Int): ByteArray? {
        val entry = zip.getEntry(entryName) ?: return null
        if (entry.size > maxBytes) return null
        return zip.getInputStream(entry).use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                total += n
                if (total > maxBytes) return@use null
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
    }

    internal fun parseDexSummary(bytes: ByteArray): DexSummary {
        if (bytes.size < 112) return DexSummary()
        val magic = String(bytes, 0, 4, Charsets.US_ASCII)
        if (magic != "dex\n") return DexSummary()

        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val stringIdsSize = buf.getInt(56).coerceAtLeast(0)
        val stringIdsOff = buf.getInt(60)
        val typeIdsSize = buf.getInt(64).coerceAtLeast(0)
        val typeIdsOff = buf.getInt(68)
        val methodIdsSize = buf.getInt(88).coerceAtLeast(0)
        val methodIdsOff = buf.getInt(92)
        val classDefsSize = buf.getInt(96).coerceAtLeast(0)
        val classDefsOff = buf.getInt(100)

        if (stringIdsOff < 0 || stringIdsOff + stringIdsSize * 4 > bytes.size) return DexSummary()

        // Read string pool safely
        val strings = Array(stringIdsSize.coerceAtMost(20000)) { idx ->
            val dataOff = buf.getInt(stringIdsOff + idx * 4)
            readMutf8StringAt(bytes, dataOff)
        }

        fun getType(typeIdx: Int): String {
            if (typeIdx < 0 || typeIdx >= typeIdsSize) return ""
            val off = typeIdsOff + typeIdx * 4
            if (off < 0 || off + 4 > bytes.size) return ""
            val strIdx = buf.getInt(off)
            return if (strIdx in strings.indices) strings[strIdx] else ""
        }

        fun getMethodDisplay(methodIdx: Int): String {
            if (methodIdx < 0 || methodIdx >= methodIdsSize) return ""
            val off = methodIdsOff + methodIdx * 8
            if (off < 0 || off + 8 > bytes.size) return ""
            val clsIdx = buf.getShort(off).toInt() and 0xFFFF
            val nameIdx = buf.getInt(off + 4)
            val cls = getType(clsIdx).removePrefix("L").removeSuffix(";").substringAfterLast('/')
            val name = if (nameIdx in strings.indices) strings[nameIdx] else ""
            return "$cls.$name"
        }

        val interestingStrings = LinkedHashSet<String>()
        for (raw in strings) {
            if (isInterestingDexString(raw)) {
                interestingStrings += raw
                if (interestingStrings.size >= 45) break
            }
        }

        val interestingMethods = LinkedHashSet<String>()
        if (methodIdsOff >= 0 && methodIdsOff + methodIdsSize * 8 <= bytes.size) {
            for (i in 0 until methodIdsSize.coerceAtMost(20000)) {
                val off = methodIdsOff + i * 8
                val clsIdx = buf.getShort(off).toInt() and 0xFFFF
                val nameIdx = buf.getInt(off + 4)
                val fullCls = getType(clsIdx)
                val name = if (nameIdx in strings.indices) strings[nameIdx] else ""
                val lowerCls = fullCls.lowercase(Locale.US)
                val lowerName = name.lowercase(Locale.US)
                val match = lowerCls.contains("twutil") ||
                    lowerCls.contains("com/tw/") ||
                    lowerCls.contains("android/tw/") ||
                    lowerCls.contains("systemproperties") ||
                    lowerCls.contains("settings$") ||
                    lowerCls.contains("sharedpreferences") ||
                    lowerCls.contains("fileoutputstream") ||
                    lowerCls.contains("serialport") ||
                    (lowerCls.contains("context") && (lowerName.contains("broadcast") || lowerName.contains("service")))
                if (match) {
                    val shortCls = fullCls.removePrefix("L").removeSuffix(";").replace('/', '.')
                    if (!shortCls.startsWith("com.tw.color.R$") && name != "<init>" && name != "<clinit>") {
                        interestingMethods += "$shortCls.$name"
                        if (interestingMethods.size >= 40) break
                    }
                }
            }
        }

        val ownClasses = mutableListOf<String>()
        val twCallsWithConsts = mutableListOf<String>()
        if (classDefsOff >= 0 && classDefsOff + classDefsSize * 32 <= bytes.size) {
            for (i in 0 until classDefsSize.coerceAtMost(2000)) {
                val off = classDefsOff + i * 32
                val clsIdx = buf.getInt(off)
                val clsDesc = getType(clsIdx)
                if (clsDesc.startsWith("Lcom/tw/")) {
                    val simple = clsDesc.removePrefix("Lcom/tw/").removeSuffix(";")
                    if (!simple.contains("/R$") && !simple.endsWith("/R") && !simple.endsWith("/BuildConfig")) {
                        if (ownClasses.size < 25) ownClasses += simple
                    }
                    val classDataOff = buf.getInt(off + 24)
                    if (classDataOff > 0 && classDataOff < bytes.size && twCallsWithConsts.size < 24) {
                        inspectClassMethodsForTwConsts(
                            bytes = bytes,
                            buf = buf,
                            classDataOff = classDataOff,
                            ownerLabel = simple.substringAfterLast('/'),
                            getMethodDisplay = ::getMethodDisplay,
                            getString = { sIdx -> if (sIdx in strings.indices) strings[sIdx] else "" },
                            out = twCallsWithConsts,
                        )
                    }
                }
            }
        }

        return DexSummary(
            totalStrings = stringIdsSize,
            totalClasses = classDefsSize,
            ownClasses = ownClasses,
            interestingMethodRefs = interestingMethods.toList(),
            interestingStrings = interestingStrings.toList(),
            twCallsWithConsts = twCallsWithConsts,
        )
    }

    /**
     * Reads class_data_item methods and extracts integer/string constants passed near
     * `TWUtil.*`, `open`, `write`, `sendBroadcast`, `putInt`, or `Settings.*` invokes.
     * Strictly read-only bytecode scan with full bounds checks.
     */
    private fun inspectClassMethodsForTwConsts(
        bytes: ByteArray,
        buf: ByteBuffer,
        classDataOff: Int,
        ownerLabel: String,
        getMethodDisplay: (Int) -> String,
        getString: (Int) -> String,
        out: MutableList<String>,
    ) {
        var pos = classDataOff
        val staticFieldsSize = readUleb128(bytes, pos).also { pos = it.second }.first
        val instanceFieldsSize = readUleb128(bytes, pos).also { pos = it.second }.first
        val directMethodsSize = readUleb128(bytes, pos).also { pos = it.second }.first
        val virtualMethodsSize = readUleb128(bytes, pos).also { pos = it.second }.first

        // Skip field entries (field_idx_diff, access_flags)
        repeat((staticFieldsSize + instanceFieldsSize).coerceIn(0, 1000)) {
            if (pos >= bytes.size) return
            pos = readUleb128(bytes, pos).second
            pos = readUleb128(bytes, pos).second
        }

        val scanList: (Int) -> Unit = { count ->
            var methodIdx = 0
            repeat(count.coerceIn(0, 500)) {
                if (pos >= bytes.size) return@repeat
                val idxDiff = readUleb128(bytes, pos).also { pos = it.second }.first
                readUleb128(bytes, pos).also { pos = it.second } // access_flags
                val codeOff = readUleb128(bytes, pos).also { pos = it.second }.first
                methodIdx += idxDiff
                if (codeOff > 0 && codeOff + 16 < bytes.size && out.size < 24) {
                    val mName = getMethodDisplay(methodIdx).substringAfterLast('.')
                    val hits = scanCodeItemForConstsAndCalls(bytes, buf, codeOff, getMethodDisplay, getString)
                    if (hits.isNotEmpty()) {
                        out += "$ownerLabel.$mName:{${hits.joinToString(",")}}"
                    }
                }
            }
        }
        scanList(directMethodsSize)
        scanList(virtualMethodsSize)
    }

    private fun scanCodeItemForConstsAndCalls(
        bytes: ByteArray,
        buf: ByteBuffer,
        codeOff: Int,
        getMethodDisplay: (Int) -> String,
        getString: (Int) -> String,
    ): List<String> {
        val insnsSize = buf.getInt(codeOff + 12)
        if (insnsSize <= 0 || insnsSize > 4096) return emptyList()
        val insnsStart = codeOff + 16
        val insnsEnd = insnsStart + insnsSize * 2
        if (insnsEnd > bytes.size) return emptyList()

        val foundCalls = LinkedHashSet<String>()
        val recentNums = ArrayDeque<String>()
        val recentStrs = ArrayDeque<String>()
        var hasInterestingCall = false

        var pc = insnsStart
        while (pc + 1 < insnsEnd) {
            val unit0 = buf.getShort(pc).toInt() and 0xFFFF
            val op = unit0 and 0xFF
            when (op) {
                // const/4 vA, #+B (11n, 1 unit)
                0x12 -> {
                    val rawB = (unit0 shr 12) and 0xF
                    val signed = if (rawB >= 8) rawB - 16 else rawB
                    if (signed != 0 && recentNums.size < 14) recentNums.addLast("$signed")
                    pc += 2
                }
                // const/16 vAA, #+BBBB (21s, 2 units)
                0x13 -> {
                    if (pc + 4 <= insnsEnd) {
                        val v = buf.getShort(pc + 2).toInt()
                        if (v != 0) recentNums.addLast("0x${(v and 0xFFFF).toString(16)}")
                        if (recentNums.size > 14) recentNums.removeFirst()
                    }
                    pc += 4
                }
                // const vAA, #+BBBBBBBB (31i, 3 units)
                0x14 -> {
                    if (pc + 6 <= insnsEnd) {
                        val v = buf.getInt(pc + 2)
                        if (v != 0) recentNums.addLast("0x${Integer.toHexString(v)}")
                        if (recentNums.size > 14) recentNums.removeFirst()
                    }
                    pc += 6
                }
                // const/high16 (21h, 2 units)
                0x15 -> { pc += 4 }
                // const-string vAA, string@BBBB (21c, 2 units)
                0x1A -> {
                    if (pc + 4 <= insnsEnd) {
                        val sIdx = buf.getShort(pc + 2).toInt() and 0xFFFF
                        val s = getString(sIdx)
                        if (isInterestingDexString(s) && recentStrs.size < 8) {
                            recentStrs.addLast("'$s'")
                        }
                    }
                    pc += 4
                }
                // invoke-virtual / super / direct / static / interface (35c, 3 units)
                0x6E, 0x6F, 0x70, 0x71, 0x72,
                0x74, 0x75, 0x76, 0x77, 0x78 -> {
                    if (pc + 6 <= insnsEnd) {
                        val mIdx = buf.getShort(pc + 2).toInt() and 0xFFFF
                        val disp = getMethodDisplay(mIdx)
                        val lower = disp.lowercase(Locale.US)
                        if (lower.contains("twutil") ||
                            lower.contains("write") ||
                            lower.contains("open") ||
                            lower.contains("broadcast") ||
                            lower.contains("sharedpreferences") ||
                            lower.contains("putint") ||
                            lower.contains("getint") ||
                            lower.contains("color") && !lower.contains("color.r") && !lower.contains("settextcolor") && !lower.contains("backgroundcolor")
                        ) {
                            hasInterestingCall = true
                            foundCalls += disp
                        }
                    }
                    pc += 6
                }
                // Standard quick opcode width skip (fallback safe step = 2 bytes)
                0x00, 0x01, 0x04, 0x07, 0x0A, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F, 0x10, 0x11, 0x1D, 0x1E -> pc += 2
                0x02, 0x05, 0x08, 0x16, 0x19, 0x1C, 0x1F, 0x20, 0x22, 0x23, 0x29, in 0x32..0x3D, in 0x52..0x6D -> pc += 4
                0x03, 0x06, 0x09, 0x17, 0x1B, 0x24, 0x25, 0x26, 0x2A, 0x2B, 0x2C -> pc += 6
                0x18 -> pc += 10
                else -> pc += 2
            }
        }

        if (!hasInterestingCall) return emptyList()
        val out = mutableListOf<String>()
        out += foundCalls.take(6)
        if (recentNums.isNotEmpty()) out += "n=[${recentNums.distinct().take(10).joinToString(",")}]"
        if (recentStrs.isNotEmpty()) out += "s=[${recentStrs.distinct().take(5).joinToString(",")}]"
        return out
    }

    internal fun isInterestingDexString(raw: String): Boolean {
        val s = raw.trim()
        if (s.length !in 4..80) return false
        if (!s.all { it.code in 32..126 }) return false
        val lower = s.lowercase(Locale.US)
        if (lower.startsWith("landroidx/") || lower.startsWith("landroid/support/")) return false
        if (lower.startsWith("http://schemas.android.com")) return false
        if (lower.startsWith("lcom/tw/color/r$")) return false
        if (lower.contains("twutil")) return true
        val looksLikeIdentifier = s.contains('.') || s.contains('_') || s.contains('/') || s.startsWith("0x")
        return looksLikeIdentifier && STRING_KEYWORDS.any { lower.contains(it) }
    }

    private fun readMutf8StringAt(bytes: ByteArray, offset: Int): String {
        if (offset <= 0 || offset >= bytes.size) return ""
        return runCatching {
            val (_, dataStart) = readUleb128(bytes, offset)
            var end = dataStart
            val limit = (dataStart + 256).coerceAtMost(bytes.size)
            while (end < limit && bytes[end].toInt() != 0) end++
            String(bytes, dataStart, end - dataStart, Charsets.UTF_8)
        }.getOrDefault("")
    }

    private fun readUleb128(bytes: ByteArray, start: Int): Pair<Int, Int> {
        var result = 0
        var shift = 0
        var pos = start
        var count = 0
        while (pos < bytes.size && count < 5) {
            val b = bytes[pos++].toInt() and 0xFF
            result = result or ((b and 0x7F) shl shift)
            if ((b and 0x80) == 0) break
            shift += 7
            count++
        }
        return result to pos
    }
}
