package com.example.core

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipFile

/**
 * TEMPORARY read-only diagnostic inspector for `com.tw.color` and `/sys/class/tw/misc/led`.
 * Strictly read-only: never writes to `/sys/class/tw/misc/led`, never calls TWUtil, never loads DEX.
 * Remove this file and its 2 call sites in `SyncEngine.kt` once the report is collected.
 */
object Ts10ColorInspector {

    private const val TARGET_PKG = "com.tw.color"
    private const val LED_SYSFS_PATH = "/sys/class/tw/misc/led"
    private const val MAX_APK_BYTES = 8L * 1024L * 1024L
    private const val MAX_DEX_BYTES = 2 * 1024 * 1024

    private val cachedSection = AtomicReference<String?>(null)

    fun getCachedReportSection(): String {
        return cachedSection.get() ?: "TS10 LED Probe: (escaneando aún... pulsa de nuevo en 2s)"
    }

    fun clearCache() {
        cachedSection.set(null)
    }

    fun scanAndCache(context: Context): String {
        val result = buildString {
            appendLine("--- TS10 LED FORMATO Y PERMISOS ---")
            // 1) Inspect /sys/class/tw/misc/led permissions & current value (strictly read-only!)
            val ledFile = File(LED_SYSFS_PATH)
            runCatching {
                val exists = ledFile.exists()
                val canR = ledFile.canRead()
                val canW = ledFile.canWrite()
                appendLine("SYSFS $LED_SYSFS_PATH: exists=$exists canRead=$canR canWrite=$canW")
                // Also try opening via java.nio/FileInputStream without writing
                if (exists && canR) {
                    val curBytes = runCatching {
                        ledFile.inputStream().use { inp ->
                            val buf = ByteArray(64)
                            val n = inp.read(buf)
                            if (n > 0) buf.copyOf(n) else ByteArray(0)
                        }
                    }.getOrElse { err ->
                        appendLine("  readErr=${err.javaClass.simpleName}: ${err.message}")
                        null
                    }
                    if (curBytes != null) {
                        val hex = curBytes.joinToString(" ") { String.format("%02X", it.toInt() and 0xFF) }
                        val ascii = curBytes.map { b -> val c = b.toInt() and 0xFF; if (c in 32..126) c.toChar() else '.' }.joinToString("")
                        appendLine("  cur(${curBytes.size}B): hex=[$hex] ascii='$ascii'")
                    }
                }
                // Check parent dir permissions if accessible
                val parent = ledFile.parentFile
                if (parent != null) {
                    appendLine("  parent=${parent.absolutePath} exists=${parent.exists()} canR=${parent.canRead()} canW=${parent.canWrite()}")
                }
                // Read-only check using stat/ls -l if available (no root, no writes)
                runCatching {
                    val proc = Runtime.getRuntime().exec(arrayOf("ls", "-la", LED_SYSFS_PATH))
                    val out = proc.inputStream.bufferedReader().readText().trim()
                    val err = proc.errorStream.bufferedReader().readText().trim()
                    proc.waitFor()
                    if (out.isNotBlank()) appendLine("  ls: $out")
                    if (err.isNotBlank()) appendLine("  lsErr: $err")
                }
            }.onFailure { err ->
                appendLine("SYSFS err: ${err.javaClass.simpleName}: ${err.message}")
            }

            // 2) Dump exact bytecode of ColorActivity.m, ColorActivity.onResume, ColorService.onCreate
            runCatching {
                val pi = runCatching {
                    @Suppress("DEPRECATION")
                    context.packageManager.getPackageInfo(TARGET_PKG, 0)
                }.getOrNull()
                val apkPath = pi?.applicationInfo?.sourceDir ?: return@runCatching
                val apkFile = File(apkPath)
                if (!apkFile.canRead() || apkFile.length() > MAX_APK_BYTES) return@runCatching

                ZipFile(apkFile).use { zip ->
                    val entry = zip.getEntry("classes.dex") ?: return@use
                    val dexBytes = readBounded(zip, entry.name, MAX_DEX_BYTES) ?: return@use
                    val dumps = dumpTargetMethods(
                        dexBytes,
                        targets = setOf(
                            "color/ColorActivity.m",
                            "color/ColorActivity.k",
                            "color/ColorActivity.l",
                            "color/ColorActivity.onResume",
                            "color/ColorService.onCreate",
                        ),
                    )
                    dumps.forEach { appendLine(it) }
                }
            }.onFailure { err ->
                appendLine("DEX dump err: ${err.javaClass.simpleName}: ${err.message}")
            }
            appendLine("--- FIN TS10 LED FORMATO ---")
        }.trimEnd()

        cachedSection.set(result)
        return result
    }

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

    internal fun dumpTargetMethods(bytes: ByteArray, targets: Set<String>): List<String> {
        if (bytes.size < 112) return emptyList()
        if (String(bytes, 0, 4, Charsets.US_ASCII) != "dex\n") return emptyList()

        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val stringIdsSize = buf.getInt(56).coerceAtLeast(0)
        val stringIdsOff = buf.getInt(60)
        val typeIdsSize = buf.getInt(64).coerceAtLeast(0)
        val typeIdsOff = buf.getInt(68)
        val fieldIdsSize = buf.getInt(80).coerceAtLeast(0)
        val fieldIdsOff = buf.getInt(84)
        val methodIdsSize = buf.getInt(88).coerceAtLeast(0)
        val methodIdsOff = buf.getInt(92)
        val classDefsSize = buf.getInt(96).coerceAtLeast(0)
        val classDefsOff = buf.getInt(100)

        if (stringIdsOff < 0 || stringIdsOff + stringIdsSize * 4 > bytes.size) return emptyList()

        val strings = Array(stringIdsSize.coerceAtMost(20000)) { idx ->
            readMutf8StringAt(bytes, buf.getInt(stringIdsOff + idx * 4))
        }

        fun getType(idx: Int): String {
            if (idx !in 0 until typeIdsSize) return ""
            val strIdx = buf.getInt(typeIdsOff + idx * 4)
            return if (strIdx in strings.indices) strings[strIdx] else ""
        }

        fun getMethod(idx: Int): String {
            if (idx !in 0 until methodIdsSize) return "m#$idx"
            val off = methodIdsOff + idx * 8
            val cls = getType(buf.getShort(off).toInt() and 0xFFFF).removePrefix("L").removeSuffix(";").substringAfterLast('/')
            val nameIdx = buf.getInt(off + 4)
            val name = if (nameIdx in strings.indices) strings[nameIdx] else "?"
            return "$cls.$name"
        }

        fun getField(idx: Int): String {
            if (idx !in 0 until fieldIdsSize) return "f#$idx"
            val off = fieldIdsOff + idx * 8
            val cls = getType(buf.getShort(off).toInt() and 0xFFFF).removePrefix("L").removeSuffix(";").substringAfterLast('/')
            val nameIdx = buf.getInt(off + 4)
            val name = if (nameIdx in strings.indices) strings[nameIdx] else "?"
            return "$cls.$name"
        }

        val out = mutableListOf<String>()
        if (classDefsOff < 0 || classDefsOff + classDefsSize * 32 > bytes.size) return emptyList()

        for (i in 0 until classDefsSize.coerceAtMost(2000)) {
            val off = classDefsOff + i * 32
            val clsDesc = getType(buf.getInt(off))
            if (!clsDesc.startsWith("Lcom/tw/")) continue
            val simpleCls = clsDesc.removePrefix("Lcom/tw/").removeSuffix(";")
            val classDataOff = buf.getInt(off + 24)
            if (classDataOff <= 0 || classDataOff >= bytes.size) continue

            var pos = classDataOff
            val sf = readUleb128(bytes, pos).also { pos = it.second }.first
            val inf = readUleb128(bytes, pos).also { pos = it.second }.first
            val dm = readUleb128(bytes, pos).also { pos = it.second }.first
            val vm = readUleb128(bytes, pos).also { pos = it.second }.first
            repeat((sf + inf).coerceIn(0, 1000)) {
                pos = readUleb128(bytes, pos).second
                pos = readUleb128(bytes, pos).second
            }

            val walkMethods: (Int) -> Unit = { count ->
                var mIdx = 0
                repeat(count.coerceIn(0, 500)) {
                    mIdx += readUleb128(bytes, pos).also { pos = it.second }.first
                    readUleb128(bytes, pos).also { pos = it.second }
                    val codeOff = readUleb128(bytes, pos).also { pos = it.second }.first
                    val mName = getMethod(mIdx).substringAfterLast('.')
                    val key = "$simpleCls.$mName"
                    if (key in targets && codeOff > 0 && codeOff + 16 < bytes.size) {
                        val insnsSize = buf.getInt(codeOff + 12)
                        val start = codeOff + 16
                        val end = (start + insnsSize * 2).coerceAtMost(bytes.size)
                        val hexUnits = StringBuilder()
                        val syms = mutableListOf<String>()
                        var pc = start
                        var idxStep = 0
                        while (pc + 1 < end && idxStep < 140) {
                            idxStep++
                            val u0 = buf.getShort(pc).toInt() and 0xFFFF
                            val op = u0 and 0xFF
                            val uOff = (pc - start) / 2
                            if (op == 0x1A && pc + 4 <= end) {
                                val sIdx = buf.getShort(pc + 2).toInt() and 0xFFFF
                                val sVal = if (sIdx in strings.indices) strings[sIdx] else ""
                                syms += "@$uOff:str('$sVal')"
                                pc += 4
                            } else if (op in 0x6E..0x78 && op != 0x73 && pc + 6 <= end) {
                                val invIdx = buf.getShort(pc + 2).toInt() and 0xFFFF
                                syms += "@$uOff:call(${getMethod(invIdx)})"
                                pc += 6
                            } else if (op in 0x52..0x6D && pc + 4 <= end) {
                                val fIdx = buf.getShort(pc + 2).toInt() and 0xFFFF
                                syms += "@$uOff:fld(${getField(fIdx)})"
                                pc += 4
                            } else {
                                if (op == 0x13 && pc + 4 <= end) {
                                    syms += "@$uOff:c16(0x${(buf.getShort(pc + 2).toInt() and 0xFFFF).toString(16)})"
                                    pc += 4
                                } else if (op == 0x14 && pc + 6 <= end) {
                                    syms += "@$uOff:c32(0x${Integer.toHexString(buf.getInt(pc + 2))})"
                                    pc += 6
                                } else if (op == 0x12) {
                                    val reg = (u0 shr 8) and 0xF
                                    val v = ((u0 shr 12) and 0xF).let { if (it >= 8) it - 16 else it }
                                    syms += "@$uOff:c4(r$reg=$v)"
                                    pc += 2
                                } else if (op == 0x22 && pc + 4 <= end) {
                                    val tIdx = buf.getShort(pc + 2).toInt() and 0xFFFF
                                    syms += "@$uOff:new(${getType(tIdx).substringAfterLast('/').removeSuffix(";")})"
                                    pc += 4
                                } else {
                                    pc += when (op) {
                                        0x00, 0x01, 0x04, 0x07, 0x0A, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F, 0x10, 0x11, 0x1D, 0x1E -> 2
                                        0x02, 0x05, 0x08, 0x15, 0x16, 0x19, 0x1C, 0x1F, 0x20, 0x23, 0x29, in 0x32..0x3D -> 4
                                        0x03, 0x06, 0x09, 0x17, 0x1B, 0x24, 0x25, 0x26, 0x2A, 0x2B, 0x2C -> 6
                                        0x18 -> 10
                                        else -> 2
                                    }
                                }
                            }
                        }
                        // Also dump raw hex of ColorActivity.m (it's very small) so byte ops like shr/and/bastore are 100% unambiguous
                        if (key == "color/ColorActivity.m") {
                            var hpc = start
                            while (hpc + 1 < end && hexUnits.length < 700) {
                                hexUnits.append(String.format("%04X ", buf.getShort(hpc).toInt() and 0xFFFF))
                                hpc += 2
                            }
                            out += "[$key] units=$insnsSize HEX=${hexUnits.toString().trim()}"
                        }
                        out += "[$key] syms=${syms.joinToString(" ")}"
                    }
                }
            }
            walkMethods(dm)
            walkMethods(vm)
        }
        return out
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
