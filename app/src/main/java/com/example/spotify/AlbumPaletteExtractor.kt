package com.example.spotify

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import java.io.InputStream
import kotlin.math.abs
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
     * Decodes a crisp <= 96x96 ARGB_8888 thumbnail and extracts the 3 most faithful
     * cover colors using 3D quantized RGB clustering + area-balanced chroma scoring.
     * Avoids hue twisting, cross-hue graying, and false orange on beige/cream covers.
     */
    fun extractFromBytes(bytes: ByteArray): CoverPalette {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val maxDim = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
        var sample = 1
        while (maxDim / sample > 96) {
            sample *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
            ?: return CoverPalette.Default

        return try {
            extractFromBitmap(bitmap)
        } finally {
            bitmap.recycle()
        }
    }

    fun extractFromStream(stream: InputStream): CoverPalette =
        extractFromBytes(stream.readBytes())

    private fun extractFromBitmap(bitmap: Bitmap): CoverPalette {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return CoverPalette.Default

        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)

        val cells = HashMap<Int, ColorCluster>(256)
        var fallbackWeight = 0f
        var fallbackR = 0f
        var fallbackG = 0f
        var fallbackB = 0f

        val hsv = FloatArray(3)
        val cx = w * 0.5f
        val cy = h * 0.5f
        val maxDist = (w + h) * 0.42f
        val totalPixels = (w * h).coerceAtLeast(1)

        for (y in 0 until h) {
            for (x in 0 until w) {
                val px = pixels[y * w + x]
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                val maxC = maxOf(r, g, b)
                if (maxC < 20) continue

                Color.RGBToHSV(r, g, b, hsv)
                val sat = hsv[1]
                val valBright = hsv[2]

                val distNorm = ((abs(x - cx) + abs(y - cy)) / maxDist.coerceAtLeast(1f)).coerceIn(0f, 1f)
                val centerWeight = 1.20f - (0.30f * distNorm)

                val isNeutralOrCream = sat < 0.22f || (valBright > 0.93f && sat < 0.26f)
                if (isNeutralOrCream) {
                    val fw = valBright * centerWeight * 0.35f
                    fallbackWeight += fw
                    fallbackR += r * fw
                    fallbackG += g * fw
                    fallbackB += b * fw
                    continue
                }

                // Area-faithful weight with balanced saturation/luminance preference
                val weight = centerWeight * (0.75f + sat * 1.10f) * (0.55f + valBright * 0.45f)
                val key = ((r shr 4) shl 8) or ((g shr 4) shl 4) or (b shr 4)
                val existing = cells[key]
                if (existing == null) {
                    cells[key] = ColorCluster(r * weight, g * weight, b * weight, weight, 1)
                } else {
                    existing.sumR += r * weight
                    existing.sumG += g * weight
                    existing.sumB += b * weight
                    existing.weight += weight
                    existing.count += 1
                }
            }
        }

        if (cells.isEmpty()) {
            if (fallbackWeight > 0f) {
                val avg = Color.rgb(
                    (fallbackR / fallbackWeight).toInt().coerceIn(0, 255),
                    (fallbackG / fallbackWeight).toInt().coerceIn(0, 255),
                    (fallbackB / fallbackWeight).toInt().coerceIn(0, 255),
                )
                val normalized = normalizeMonochromeForLed(avg)
                return CoverPalette(
                    primaryArgb = normalized,
                    secondaryArgb = shiftHue(normalized, 120f, minSat = 0.22f),
                    accentArgb = shiftHue(normalized, 220f, minSat = 0.22f),
                )
            }
            return CoverPalette.Default
        }

        // Greedy merge of close RGB clusters (distance <= 40) from heaviest down
        val rawSorted = cells.values.sortedByDescending { it.weight }
        val merged = mutableListOf<ColorCluster>()
        for (c in rawSorted) {
            val target = merged.firstOrNull { m ->
                rgbDistance(m.meanR, m.meanG, m.meanB, c.meanR, c.meanG, c.meanB) <= 40f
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

        val minPixels = (totalPixels / 140).coerceAtLeast(3)
        val scored = merged
            .filter { it.count >= minPixels }
            .ifEmpty { merged }
            .map { cluster ->
                val cr = cluster.meanR.toInt().coerceIn(0, 255)
                val cg = cluster.meanG.toInt().coerceIn(0, 255)
                val cb = cluster.meanB.toInt().coerceIn(0, 255)
                Color.RGBToHSV(cr, cg, cb, hsv)
                val visualScore = cluster.weight * (0.72f + hsv[1] * 1.15f)
                Triple(cluster, hsv[0], visualScore)
            }
            .sortedByDescending { it.third }

        val top = scored.first()
        val primary = normalizeClusterForLed(top.first)
        val topScore = top.third

        val secondEntry = scored.firstOrNull { entry ->
            entry !== top &&
                entry.third >= topScore * 0.12f &&
                isDistinctColor(top.first, top.second, entry.first, entry.second)
        }
        val secondary = if (secondEntry != null) {
            normalizeClusterForLed(secondEntry.first)
        } else {
            shiftHue(primary, 36f)
        }

        val thirdEntry = scored.firstOrNull { entry ->
            entry !== top &&
                entry !== secondEntry &&
                entry.third >= topScore * 0.08f &&
                isDistinctColor(top.first, top.second, entry.first, entry.second) &&
                (secondEntry == null || isDistinctColor(secondEntry.first, secondEntry.second, entry.first, entry.second))
        }
        val accent = if (thirdEntry != null) {
            normalizeClusterForLed(thirdEntry.first)
        } else {
            shiftHue(secondary, 44f)
        }

        return CoverPalette(
            primaryArgb = primary,
            secondaryArgb = secondary,
            accentArgb = accent,
        )
    }

    private fun isDistinctColor(
        a: ColorCluster,
        hueA: Float,
        b: ColorCluster,
        hueB: Float,
    ): Boolean {
        val rgbDist = rgbDistance(a.meanR, a.meanG, a.meanB, b.meanR, b.meanG, b.meanB)
        val hueDist = hueDistanceDegrees(hueA, hueB)
        return hueDist >= 34f || rgbDist >= 78f
    }

    private fun rgbDistance(r1: Float, g1: Float, b1: Float, r2: Float, g2: Float, b2: Float): Float {
        val dr = r1 - r2
        val dg = g1 - g2
        val db = b1 - b2
        return sqrt(dr * dr + dg * dg + db * db)
    }

    private fun normalizeClusterForLed(cluster: ColorCluster): Int {
        val r = cluster.meanR.toInt().coerceIn(0, 255)
        val g = cluster.meanG.toInt().coerceIn(0, 255)
        val b = cluster.meanB.toInt().coerceIn(0, 255)
        val hsv = FloatArray(3)
        Color.RGBToHSV(r, g, b, hsv)
        // Preserve exact hue; keep dark covers bright enough on car strips without distorting pastel vs vivid
        hsv[1] = if (hsv[1] >= 0.42f) {
            hsv[1].coerceAtLeast(0.76f)
        } else {
            (hsv[1] * 1.25f).coerceIn(0.32f, 0.65f)
        }
        hsv[2] = hsv[2].coerceAtLeast(0.86f)
        return Color.HSVToColor(hsv)
    }

    private fun normalizeMonochromeForLed(argb: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(argb, hsv)
        hsv[1] = hsv[1].coerceAtMost(0.16f)
        hsv[2] = hsv[2].coerceAtLeast(0.86f)
        return Color.HSVToColor(hsv)
    }

    private fun shiftHue(argb: Int, deltaDeg: Float, minSat: Float = 0.74f): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(argb, hsv)
        hsv[0] = ((hsv[0] + deltaDeg) % 360f + 360f) % 360f
        hsv[1] = hsv[1].coerceIn(minSat, 1.0f)
        hsv[2] = hsv[2].coerceIn(0.86f, 1.0f)
        return Color.HSVToColor(hsv)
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
        val r = (sr + ((er - sr) * t)).toInt().coerceIn(0, 255)
        val g = (sg + ((eg - sg) * t)).toInt().coerceIn(0, 255)
        val b = (sb + ((eb - sb) * t)).toInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }
}
