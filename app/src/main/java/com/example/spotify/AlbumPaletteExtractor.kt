package com.example.spotify

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.InputStream
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class CoverPalette(
    val primaryArgb: Int,
    val secondaryArgb: Int,
    val accentArgb: Int = secondaryArgb,
) {
    companion object {
        val Default = CoverPalette(
            primaryArgb = 0xFF00E5FF.toInt(),
            secondaryArgb = 0xFFFF3D8B.toInt(),
            accentArgb = 0xFF8C52FF.toInt(),
        )
    }
}

object AlbumPaletteExtractor {

    private data class ColorCluster(
        var sumR: Float,
        var sumG: Float,
        var sumB: Float,
        var weight: Float,
        var count: Int,
    ) {
        val meanR: Float get() = sumR / weight.coerceAtLeast(0.001f)
        val meanG: Float get() = sumG / weight.coerceAtLeast(0.001f)
        val meanB: Float get() = sumB / weight.coerceAtLeast(0.001f)
    }

    /**
     * Decodes <= 128x128 ARGB_8888 artwork and extracts the 3 most faithful predominant cover colors.
     */
    fun extractFromBytes(bytes: ByteArray): CoverPalette {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val maxDim = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
        var sample = 1
        while (maxDim / sample > 128) {
            sample *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
            ?: return CoverPalette.Default

        return try {
            val w = bitmap.width
            val h = bitmap.height
            if (w <= 0 || h <= 0) return CoverPalette.Default
            val pixels = IntArray(w * h)
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            extractFromPixels(pixels, w, h)
        } finally {
            bitmap.recycle()
        }
    }

    fun extractFromStream(stream: InputStream): CoverPalette =
        extractFromBytes(stream.readBytes())

    /**
     * Pure pixel-array clustering (5-bit RGB quantization + tight hue/RGB merge + dominance-first
     * scoring without S^2 saturation distortion or artificial pastel/neon over-boosting).
     */
    fun extractFromPixels(pixels: IntArray, width: Int, height: Int): CoverPalette {
        if (width <= 0 || height <= 0 || pixels.isEmpty()) return CoverPalette.Default

        val cells = HashMap<Int, ColorCluster>(512)
        val neutralCells = HashMap<Int, ColorCluster>(128)

        val hsv = FloatArray(3)
        val cx = width * 0.5f
        val cy = height * 0.5f
        val maxDist = (width + height) * 0.45f
        val totalPixels = (width * height).coerceAtLeast(1)

        var chromaticCount = 0
        var nonBlackCount = 0

        for (y in 0 until height) {
            val rowOffset = y * width
            for (x in 0 until width) {
                val idx = rowOffset + x
                if (idx >= pixels.size) break
                val px = pixels[idx]
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                val maxC = maxOf(r, g, b)
                if (maxC < 16) continue

                nonBlackCount++
                rgbToHsv(r, g, b, hsv)
                val sat = hsv[1]
                val valBright = hsv[2]

                val distNorm = ((abs(x - cx) + abs(y - cy)) / maxDist.coerceAtLeast(1f)).coerceIn(0f, 1f)
                val centerWeight = 1.18f - (0.28f * distNorm)
                val key = ((r shr 3) shl 10) or ((g shr 3) shl 5) or (b shr 3)

                if (sat < 0.14f) {
                    val nw = centerWeight * (0.45f + valBright * 0.55f)
                    addPixelToClusterMap(neutralCells, key, r, g, b, nw)
                    continue
                }

                chromaticCount++
                // Area-faithful weight with balanced single-power chroma & brightness preference
                val weight = centerWeight * (0.88f + sat * 0.42f) * (0.62f + valBright * 0.38f)
                addPixelToClusterMap(cells, key, r, g, b, weight)
            }
        }

        if (nonBlackCount == 0) return CoverPalette.Default

        // If >94% of visible pixels are neutral (white/grey/silver) and chromatic pixels are just tiny
        // logos or JPEG edge fringes (<6%), treat the cover's true neutral tone as dominant.
        val chromaticCoverage = chromaticCount.toFloat() / nonBlackCount.toFloat()
        val activePool = if (cells.isEmpty() || (chromaticCoverage < 0.055f && neutralCells.isNotEmpty())) {
            if (neutralCells.isEmpty()) cells else neutralCells
        } else {
            cells
        }

        if (activePool.isEmpty()) return CoverPalette.Default

        val merged = mergeSimilarClusters(activePool)
        val minPixels = (totalPixels / 160).coerceAtLeast(2)
        val filtered = merged.filter { it.count >= minPixels }.ifEmpty { merged }

        val scored = filtered.map { cluster ->
            val cr = cluster.meanR.roundToInt().coerceIn(0, 255)
            val cg = cluster.meanG.roundToInt().coerceIn(0, 255)
            val cb = cluster.meanB.roundToInt().coerceIn(0, 255)
            rgbToHsv(cr, cg, cb, hsv)
            val visualScore = cluster.weight * (0.90f + hsv[1] * 0.35f)
            Triple(cluster, hsv[0], visualScore)
        }.sortedByDescending { it.third }

        val top = scored.first()
        val primary = normalizeClusterForLed(top.first)
        val topScore = top.third

        val secondEntry = scored.firstOrNull { entry ->
            entry !== top &&
                entry.third >= topScore * 0.14f &&
                isDistinctColor(top.first, top.second, entry.first, entry.second)
        }
        val secondary = if (secondEntry != null) {
            normalizeClusterForLed(secondEntry.first)
        } else {
            // Pull a supporting neutral/tinted highlight if available, otherwise subtle harmonic shift
            val support = scored.firstOrNull { entry ->
                entry !== top &&
                    rgbDistance(
                        top.first.meanR, top.first.meanG, top.first.meanB,
                        entry.first.meanR, entry.first.meanG, entry.first.meanB,
                    ) >= 42f
            }
            if (support != null) normalizeClusterForLed(support.first) else shiftHue(primary, 32f)
        }

        val thirdEntry = scored.firstOrNull { entry ->
            entry !== top &&
                entry !== secondEntry &&
                entry.third >= topScore * 0.09f &&
                isDistinctColor(top.first, top.second, entry.first, entry.second) &&
                (secondEntry == null || isDistinctColor(secondEntry.first, secondEntry.second, entry.first, entry.second))
        }
        val accent = if (thirdEntry != null) {
            normalizeClusterForLed(thirdEntry.first)
        } else {
            shiftHue(secondary, 40f)
        }

        return CoverPalette(
            primaryArgb = primary,
            secondaryArgb = secondary,
            accentArgb = accent,
        )
    }

    private fun addPixelToClusterMap(
        map: HashMap<Int, ColorCluster>,
        key: Int,
        r: Int,
        g: Int,
        b: Int,
        weight: Float,
    ) {
        val existing = map[key]
        if (existing == null) {
            map[key] = ColorCluster(r * weight, g * weight, b * weight, weight, 1)
        } else {
            existing.sumR += r * weight
            existing.sumG += g * weight
            existing.sumB += b * weight
            existing.weight += weight
            existing.count += 1
        }
    }

    private fun mergeSimilarClusters(cells: Map<Int, ColorCluster>): List<ColorCluster> {
        val rawSorted = cells.values.sortedByDescending { it.weight }
        val merged = mutableListOf<ColorCluster>()
        val hsvA = FloatArray(3)
        val hsvB = FloatArray(3)

        for (c in rawSorted) {
            rgbToHsv(
                c.meanR.roundToInt().coerceIn(0, 255),
                c.meanG.roundToInt().coerceIn(0, 255),
                c.meanB.roundToInt().coerceIn(0, 255),
                hsvB,
            )
            val target = merged.firstOrNull { m ->
                val dist = rgbDistance(m.meanR, m.meanG, m.meanB, c.meanR, c.meanG, c.meanB)
                if (dist > 28f) return@firstOrNull false
                rgbToHsv(
                    m.meanR.roundToInt().coerceIn(0, 255),
                    m.meanG.roundToInt().coerceIn(0, 255),
                    m.meanB.roundToInt().coerceIn(0, 255),
                    hsvA,
                )
                (hsvA[1] < 0.20f && hsvB[1] < 0.20f) || hueDistanceDegrees(hsvA[0], hsvB[0]) <= 18f
            }
            if (target == null) {
                merged.add(c.copy())
            } else {
                target.sumR += c.sumR
                target.sumG += c.sumG
                target.sumB += c.sumB
                target.weight += c.weight
                target.count += c.count
            }
        }
        return merged
    }

    private fun isDistinctColor(
        a: ColorCluster,
        hueA: Float,
        b: ColorCluster,
        hueB: Float,
    ): Boolean {
        val rgbDist = rgbDistance(a.meanR, a.meanG, a.meanB, b.meanR, b.meanG, b.meanB)
        val hueDist = hueDistanceDegrees(hueA, hueB)
        return hueDist >= 30f || rgbDist >= 72f
    }

    private fun rgbDistance(r1: Float, g1: Float, b1: Float, r2: Float, g2: Float, b2: Float): Float {
        val dr = r1 - r2
        val dg = g1 - g2
        val db = b1 - b2
        return sqrt(dr * dr + dg * dg + db * db)
    }

    /**
     * Preserves exact hue AND natural pastel/deep saturation without turning soft covers into neon,
     * while gently lifting dark colors so they are clearly visible on car LED strips.
     */
    private fun normalizeClusterForLed(cluster: ColorCluster): Int {
        val r = cluster.meanR.roundToInt().coerceIn(0, 255)
        val g = cluster.meanG.roundToInt().coerceIn(0, 255)
        val b = cluster.meanB.roundToInt().coerceIn(0, 255)
        val hsv = FloatArray(3)
        rgbToHsv(r, g, b, hsv)

        // Keep pastel / muted / vivid saturation faithful; only lift barely-dim brightness slightly
        hsv[1] = if (hsv[1] < 0.14f) {
            hsv[1]
        } else {
            hsv[1].coerceIn(0.20f, 1.0f)
        }
        hsv[2] = hsv[2].coerceAtLeast(0.76f)
        return hsvToRgb(hsv[0], hsv[1], hsv[2])
    }

    private fun shiftHue(argb: Int, deltaDeg: Float): Int {
        val hsv = FloatArray(3)
        rgbToHsv((argb shr 16) and 0xFF, (argb shr 8) and 0xFF, argb and 0xFF, hsv)
        hsv[0] = ((hsv[0] + deltaDeg) % 360f + 360f) % 360f
        hsv[1] = hsv[1].coerceIn(0.45f, 1.0f)
        hsv[2] = hsv[2].coerceIn(0.76f, 1.0f)
        return hsvToRgb(hsv[0], hsv[1], hsv[2])
    }

    private fun hueDistanceDegrees(h1: Float, h2: Float): Float {
        val diff = abs(h1 - h2)
        return minOf(diff, 360f - diff)
    }

    fun lerpRgb(startArgb: Int, endArgb: Int, fraction: Float): Int {
        val t = fraction.coerceIn(0f, 1f)
        val sr = (startArgb shr 16) and 0xFF
        val sg = (startArgb shr 8) and 0xFF
        val sb = startArgb and 0xFF
        val er = (endArgb shr 16) and 0xFF
        val eg = (endArgb shr 8) and 0xFF
        val eb = endArgb and 0xFF
        val r = (sr + ((er - sr) * t)).roundToInt().coerceIn(0, 255)
        val g = (sg + ((eg - sg) * t)).roundToInt().coerceIn(0, 255)
        val b = (sb + ((eb - sb) * t)).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun rgbToHsv(r: Int, g: Int, b: Int, out: FloatArray) {
        val rf = r / 255f
        val gf = g / 255f
        val bf = b / 255f
        val maxC = maxOf(rf, gf, bf)
        val minC = minOf(rf, gf, bf)
        val delta = maxC - minC

        val hue = when {
            delta < 1e-5f -> 0f
            maxC == rf -> 60f * (((gf - bf) / delta) % 6f)
            maxC == gf -> 60f * (((bf - rf) / delta) + 2f)
            else -> 60f * (((rf - gf) / delta) + 4f)
        }.let { if (it < 0f) it + 360f else it }

        val sat = if (maxC <= 1e-5f) 0f else delta / maxC
        out[0] = hue
        out[1] = sat
        out[2] = maxC
    }

    private fun hsvToRgb(hue: Float, sat: Float, value: Float): Int {
        val h = ((hue % 360f) + 360f) % 360f
        val s = sat.coerceIn(0f, 1f)
        val v = value.coerceIn(0f, 1f)
        val c = v * s
        val x = c * (1f - abs((h / 60f) % 2f - 1f))
        val m = v - c
        val (rf, gf, bf) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        val r = ((rf + m) * 255f).roundToInt().coerceIn(0, 255)
        val g = ((gf + m) * 255f).roundToInt().coerceIn(0, 255)
        val b = ((bf + m) * 255f).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}
