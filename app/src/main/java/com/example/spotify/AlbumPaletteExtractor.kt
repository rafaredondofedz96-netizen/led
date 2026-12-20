package com.example.spotify

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.InputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class CoverPalette(
    val primaryArgb: Int,
    val secondaryArgb: Int,
    val accentArgb: Int = secondaryArgb,
) {
    fun colorForSlot(slot: Int): Int = when (slot) {
        1 -> secondaryArgb
        2 -> accentArgb
        else -> primaryArgb
    }

    companion object {
        val Default = CoverPalette(
            primaryArgb = 0xFF00E1FF.toInt(),
            secondaryArgb = 0xFFFF006E.toInt(),
            accentArgb = 0xFF8C00FF.toInt(),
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

    private data class NeonAnchor(
        val hueDeg: Float,
        val argb: Int,
    )

    /**
     * Curated 10-color Neon LED palette: zero white-diode bleed (at least one RGB channel = 0)
     * so greens, pinks, and blues stay vivid neon instead of washed-out pastels, and match tightly
     * between 0x7B addressable strips and 0x7E door footwells.
     */
    private val neonPalette = listOf(
        NeonAnchor(0f, 0xFFFF000C.toInt()),     // Rojo Neón
        NeonAnchor(22f, 0xFFFF6200.toInt()),    // Naranja Neón (canal verde nítido para transición suave desde rojo)
        NeonAnchor(42f, 0xFFFFA500.toInt()),    // Ámbar Neón
        NeonAnchor(58f, 0xFFFFE100.toInt()),    // Amarillo Neón
        NeonAnchor(120f, 0xFF00FF00.toInt()),   // Verde Neón puro (cero fuga azul/roja)
        NeonAnchor(165f, 0xFF00FFA0.toInt()),   // Turquesa Neón
        NeonAnchor(190f, 0xFF00E1FF.toInt()),   // Cian Neón
        NeonAnchor(232f, 0xFF001EFF.toInt()),   // Azul Eléctrico puro (sin tinte verde/cian en tiras)
        NeonAnchor(275f, 0xFF8C00FF.toInt()),   // Violeta Neón
        NeonAnchor(325f, 0xFFFF006E.toInt()),   // Magenta / Fucsia Neón
    )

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

    fun extractFromPixels(pixels: IntArray, width: Int, height: Int): CoverPalette {
        if (width <= 0 || height <= 0 || pixels.isEmpty()) return CoverPalette.Default

        val cells = HashMap<Int, ColorCluster>(512)
        val centerCells = HashMap<Int, ColorCluster>(256)
        val bgCells = HashMap<Int, ColorCluster>(256)
        val neutralCells = HashMap<Int, ColorCluster>(128)

        val hsv = FloatArray(3)
        val cx = width * 0.5f
        val cy = height * 0.5f
        val maxDist = (width + height) * 0.45f
        val totalPixels = (width * height).coerceAtLeast(1)

        val centerMinX = (width * 0.24f).toInt()
        val centerMaxX = (width * 0.76f).toInt()
        val centerMinY = (height * 0.24f).toInt()
        val centerMaxY = (height * 0.76f).toInt()

        val bgMarginX = (width * 0.22f).toInt().coerceAtLeast(1)
        val bgMarginY = (height * 0.22f).toInt().coerceAtLeast(1)

        var chromaticCount = 0
        var centerChromaticCount = 0
        var bgChromaticCount = 0
        var nonBlackCount = 0

        for (y in 0 until height) {
            val rowOffset = y * width
            val inCenterY = y in centerMinY..centerMaxY
            val inBgY = y < bgMarginY || y >= (height - bgMarginY)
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
                val baseWeight = (0.86f + sat * 0.48f) * (0.62f + valBright * 0.38f)
                addPixelToClusterMap(cells, key, r, g, b, centerWeight * baseWeight)

                val inCenter = inCenterY && x in centerMinX..centerMaxX
                if (inCenter) {
                    centerChromaticCount++
                    addPixelToClusterMap(centerCells, key, r, g, b, baseWeight * 1.15f)
                }

                val inBg = inBgY || x < bgMarginX || x >= (width - bgMarginX)
                if (inBg) {
                    bgChromaticCount++
                    addPixelToClusterMap(bgCells, key, r, g, b, baseWeight)
                }
            }
        }

        if (nonBlackCount == 0) return CoverPalette.Default

        val chromaticCoverage = chromaticCount.toFloat() / nonBlackCount.toFloat()
        val isMonochrome = cells.isEmpty() || (chromaticCoverage < 0.055f && neutralCells.isNotEmpty())
        val activePool = if (isMonochrome) {
            if (neutralCells.isEmpty()) cells else neutralCells
        } else {
            cells
        }

        if (activePool.isEmpty()) return CoverPalette.Default

        val scored = scorePool(activePool, totalPixels, hsv)
        val top = scored.first()
        val primary = normalizeClusterToNeon(top.first)
        val topScore = top.third

        val minZonePixels = (totalPixels / 180).coerceAtLeast(3)
        val centerNeon: Int? = if (!isMonochrome && centerChromaticCount >= minZonePixels && centerCells.isNotEmpty()) {
            val topCenter = scorePool(centerCells, centerChromaticCount, hsv).firstOrNull()
            topCenter?.let { normalizeClusterToNeon(it.first) }
        } else null

        val bgNeon: Int? = if (!isMonochrome && bgChromaticCount >= minZonePixels && bgCells.isNotEmpty()) {
            val topBg = scorePool(bgCells, bgChromaticCount, hsv).firstOrNull()
            topBg?.let { normalizeClusterToNeon(it.first) }
        } else null

        // Prefer contrasting opposite zone (Center vs Background) for Secondary so covers yield both
        val zoneSecondaryCandidate = when {
            primary == bgNeon && centerNeon != null && centerNeon != primary -> centerNeon
            primary == centerNeon && bgNeon != null && bgNeon != primary -> bgNeon
            centerNeon != null && centerNeon != primary -> centerNeon
            bgNeon != null && bgNeon != primary -> bgNeon
            else -> null
        }

        val secondEntry = scored.firstOrNull { entry ->
            entry !== top &&
                entry.third >= topScore * 0.14f &&
                isDistinctColor(top.first, top.second, entry.first, entry.second) &&
                normalizeClusterToNeon(entry.first) != primary
        }
        val secondary = when {
            zoneSecondaryCandidate != null -> zoneSecondaryCandidate
            secondEntry != null -> normalizeClusterToNeon(secondEntry.first)
            else -> {
                val support = scored.firstOrNull { entry ->
                    entry !== top &&
                        normalizeClusterToNeon(entry.first) != primary &&
                        rgbDistance(
                            top.first.meanR, top.first.meanG, top.first.meanB,
                            entry.first.meanR, entry.first.meanG, entry.first.meanB,
                        ) >= 48f
                }
                if (support != null) normalizeClusterToNeon(support.first) else shiftNeonHue(primary, 45f)
            }
        }

        val zoneAccentCandidate = listOfNotNull(centerNeon, bgNeon)
            .firstOrNull { it != primary && it != secondary }

        val thirdEntry = scored.firstOrNull { entry ->
            if (entry === top || entry === secondEntry || entry.third < topScore * 0.08f) {
                return@firstOrNull false
            }
            val candidate = normalizeClusterToNeon(entry.first)
            candidate != primary &&
                candidate != secondary &&
                isDistinctColor(top.first, top.second, entry.first, entry.second) &&
                (secondEntry == null || isDistinctColor(secondEntry.first, secondEntry.second, entry.first, entry.second))
        }
        val accent = when {
            zoneAccentCandidate != null -> zoneAccentCandidate
            thirdEntry != null -> normalizeClusterToNeon(thirdEntry.first)
            else -> {
                val cand = shiftNeonHue(secondary, 55f)
                if (cand != primary && cand != secondary) cand else shiftNeonHue(primary, -65f)
            }
        }

        return CoverPalette(
            primaryArgb = primary,
            secondaryArgb = secondary,
            accentArgb = accent,
        )
    }

    private fun scorePool(
        pool: Map<Int, ColorCluster>,
        referencePixels: Int,
        hsvScratch: FloatArray,
    ): List<Triple<ColorCluster, Float, Float>> {
        val merged = mergeSimilarClusters(pool)
        val minPixels = (referencePixels / 160).coerceAtLeast(2)
        val filtered = merged.filter { it.count >= minPixels }.ifEmpty { merged }
        return filtered.map { cluster ->
            val cr = cluster.meanR.roundToInt().coerceIn(0, 255)
            val cg = cluster.meanG.roundToInt().coerceIn(0, 255)
            val cb = cluster.meanB.roundToInt().coerceIn(0, 255)
            rgbToHsv(cr, cg, cb, hsvScratch)
            val visualScore = cluster.weight * (0.90f + hsvScratch[1] * 0.35f)
            Triple(cluster, hsvScratch[0], visualScore)
        }.sortedByDescending { it.third }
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
                if (dist > 34f) return@firstOrNull false
                rgbToHsv(
                    m.meanR.roundToInt().coerceIn(0, 255),
                    m.meanG.roundToInt().coerceIn(0, 255),
                    m.meanB.roundToInt().coerceIn(0, 255),
                    hsvA,
                )
                (hsvA[1] < 0.20f && hsvB[1] < 0.20f) || hueDistanceDegrees(hsvA[0], hsvB[0]) <= 22f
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
        return hueDist >= 34f || rgbDist >= 78f
    }

    private fun rgbDistance(r1: Float, g1: Float, b1: Float, r2: Float, g2: Float, b2: Float): Float {
        val dr = r1 - r2
        val dg = g1 - g2
        val db = b1 - b2
        return sqrt(dr * dr + dg * dg + db * db)
    }

    /**
     * Converts extracted cover clusters into curated vivid Neon colors (zero pastel white bleed),
     * while preserving neutral whites/greys only when the entire cover is monochromatic.
     */
    private fun normalizeClusterToNeon(cluster: ColorCluster): Int {
        val r = cluster.meanR.roundToInt().coerceIn(0, 255)
        val g = cluster.meanG.roundToInt().coerceIn(0, 255)
        val b = cluster.meanB.roundToInt().coerceIn(0, 255)
        val hsv = FloatArray(3)
        rgbToHsv(r, g, b, hsv)

        if (hsv[1] < 0.14f) {
            return hsvToRgb(hsv[0], hsv[1].coerceAtMost(0.10f), hsv[2].coerceAtLeast(0.82f))
        }
        return nearestNeonAnchor(hsv[0])
    }

    fun nearestNeonAnchor(hueDeg: Float): Int {
        val h = ((hueDeg % 360f) + 360f) % 360f
        return neonPalette.minByOrNull { anchor -> hueDistanceDegrees(h, anchor.hueDeg) }?.argb
            ?: 0xFF00E1FF.toInt()
    }

    private fun shiftNeonHue(argb: Int, deltaDeg: Float): Int {
        val hsv = FloatArray(3)
        rgbToHsv((argb shr 16) and 0xFF, (argb shr 8) and 0xFF, argb and 0xFF, hsv)
        return nearestNeonAnchor(hsv[0] + deltaDeg)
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

    /**
     * Direct RGB crossfade with gentle peak luminance boost so Flujo Suave strictly blends
     * between ONLY the selected 2 or 3 colors (never detouring through extra rainbow hues)
     * while keeping midpoints vivid neon and Red <-> Orange silky monotonic.
     */
    fun lerpRgbVibrant(startArgb: Int, endArgb: Int, fraction: Float): Int {
        val t = fraction.coerceIn(0f, 1f)
        if (t <= 0f) return startArgb
        if (t >= 1f) return endArgb
        if (startArgb == endArgb) return startArgb

        val sr = (startArgb shr 16) and 0xFF
        val sg = (startArgb shr 8) and 0xFF
        val sb = startArgb and 0xFF
        val er = (endArgb shr 16) and 0xFF
        val eg = (endArgb shr 8) and 0xFF
        val eb = endArgb and 0xFF

        var rf = sr + (er - sr) * t
        var gf = sg + (eg - sg) * t
        var bf = sb + (eb - sb) * t

        val startMax = maxOf(sr, sg, sb).toFloat()
        val endMax = maxOf(er, eg, eb).toFloat()
        val targetPeak = startMax + (endMax - startMax) * t
        val midMax = maxOf(rf, gf, bf)
        if (midMax > 1f && targetPeak > midMax) {
            // Preserve 72% of peak brightness without inventing channels that were 0 in both colors
            val fullGain = targetPeak / midMax
            val gain = 1f + (fullGain - 1f) * 0.72f
            rf *= gain
            gf *= gain
            bf *= gain
        }

        val r = rf.roundToInt().coerceIn(0, 255)
        val g = gf.roundToInt().coerceIn(0, 255)
        val b = bf.roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    /**
     * Perceptual shortest-path HSV glide so Red -> Orange -> Yellow or Cyan -> Blue -> Violet
     * transitions silky-smoothly at vivid Neon saturation without dark muddy midpoints.
     */
    fun lerpHsvSmooth(startArgb: Int, endArgb: Int, fraction: Float): Int {
        val t = fraction.coerceIn(0f, 1f)
        if (t <= 0f) return startArgb
        if (t >= 1f) return endArgb

        val hsvA = FloatArray(3)
        val hsvB = FloatArray(3)
        rgbToHsv((startArgb shr 16) and 0xFF, (startArgb shr 8) and 0xFF, startArgb and 0xFF, hsvA)
        rgbToHsv((endArgb shr 16) and 0xFF, (endArgb shr 8) and 0xFF, endArgb and 0xFF, hsvB)

        // If either endpoint is near-achromatic, fall back to clean RGB interpolation
        if (hsvA[1] < 0.15f || hsvB[1] < 0.15f) {
            return lerpRgb(startArgb, endArgb, t)
        }

        var deltaH = hsvB[0] - hsvA[0]
        if (deltaH > 180f) deltaH -= 360f
        if (deltaH < -180f) deltaH += 360f
        val h = ((hsvA[0] + deltaH * t) % 360f + 360f) % 360f
        val s = (hsvA[1] + (hsvB[1] - hsvA[1]) * t).coerceIn(0f, 1f)
        val v = (hsvA[2] + (hsvB[2] - hsvA[2]) * t).coerceIn(0f, 1f)
        return hsvToRgb(h, s, v)
    }

    /**
     * Clean perceptual transition tailored for vivid RGB car LEDs:
     * - Close hues (<= 98°, e.g. Red <-> Orange, Cyan <-> Blue, Blue <-> Violet) glide smoothly in HSV.
     * - Opposite / wide hues (> 98°, e.g. Blue <-> Red, Green <-> Magenta) perform a velvet
     *   dip crossfade (keeping exact endpoint hues & high saturation) so washed-out whites,
     *   muddy yellows, or unrelated intermediate colors never intrude in the middle.
     */
    fun lerpNeonClean(startArgb: Int, endArgb: Int, fraction: Float): Int {
        val t = fraction.coerceIn(0f, 1f)
        if (t <= 0f) return startArgb
        if (t >= 1f) return endArgb
        if (startArgb == endArgb) return startArgb

        val hsvA = FloatArray(3)
        val hsvB = FloatArray(3)
        rgbToHsv((startArgb shr 16) and 0xFF, (startArgb shr 8) and 0xFF, startArgb and 0xFF, hsvA)
        rgbToHsv((endArgb shr 16) and 0xFF, (endArgb shr 8) and 0xFF, endArgb and 0xFF, hsvB)

        if (hsvA[1] < 0.16f || hsvB[1] < 0.16f || hsvA[2] < 0.08f || hsvB[2] < 0.08f) {
            return lerpRgb(startArgb, endArgb, t)
        }

        val hueDist = hueDistanceDegrees(hsvA[0], hsvB[0])
        if (hueDist <= 48f) {
            var deltaH = hsvB[0] - hsvA[0]
            if (deltaH > 180f) deltaH -= 360f
            if (deltaH < -180f) deltaH += 360f
            val h = ((hsvA[0] + deltaH * t) % 360f + 360f) % 360f
            val s = (hsvA[1] + (hsvB[1] - hsvA[1]) * t).coerceIn(0f, 1f)
            val v = (hsvA[2] + (hsvB[2] - hsvA[2]) * t).coerceIn(0f, 1f)
            return hsvToRgb(h, s, v)
        }

        // Distant / opposite hues (> 48 deg): velvet breath down to 28% (safely above RGB LED
        // diode forward-voltage cutoff) and smooth subtle crossover at 0.44..0.56.
        val minDipFraction = 0.28f
        if (t <= 0.44f) {
            val u = (t / 0.44f).coerceIn(0f, 1f)
            val curve = ((1.0 + cos(u * PI)) * 0.5).toFloat()
            val v = hsvA[2] * (minDipFraction + (1f - minDipFraction) * curve)
            return hsvToRgb(hsvA[0], hsvA[1], v)
        }
        if (t >= 0.56f) {
            val u = ((t - 0.56f) / 0.44f).coerceIn(0f, 1f)
            val curve = ((1.0 - cos(u * PI)) * 0.5).toFloat()
            val v = hsvB[2] * (minDipFraction + (1f - minDipFraction) * curve)
            return hsvToRgb(hsvB[0], hsvB[1], v)
        }
        val crossU = ((t - 0.44f) / 0.12f).coerceIn(0f, 1f)
        val lowA = hsvToRgb(hsvA[0], hsvA[1], hsvA[2] * minDipFraction)
        val lowB = hsvToRgb(hsvB[0], hsvB[1], hsvB[2] * minDipFraction)
        return lerpRgb(lowA, lowB, crossU)
    }

    data class VelvetBlendResult(
        val pureColorArgb: Int,
        val brightnessFactor: Float,
    )

    /**
     * Single-envelope velvet fade for car LED transitions (zero double-dimming and zero flashing):
     * - Gently dims brightness DOWN while holding the outgoing hue,
     * - Crossfades smoothly through the dim valley (40%..60% for distant hues, HSV glide for close hues),
     * - Gently blooms brightness UP in the incoming hue.
     */
    fun blendWithVelvetFade(
        startArgb: Int,
        endArgb: Int,
        fraction: Float,
        closeMinBrightness: Float = 0.50f,
        distantMinBrightness: Float = 0.16f,
    ): VelvetBlendResult {
        val t = fraction.coerceIn(0f, 1f)
        if (t <= 0f) return VelvetBlendResult(startArgb, 1f)
        if (t >= 1f) return VelvetBlendResult(endArgb, 1f)
        if (startArgb == endArgb) return VelvetBlendResult(endArgb, 1f)

        val hsvA = FloatArray(3)
        val hsvB = FloatArray(3)
        rgbToHsv((startArgb shr 16) and 0xFF, (startArgb shr 8) and 0xFF, startArgb and 0xFF, hsvA)
        rgbToHsv((endArgb shr 16) and 0xFF, (endArgb shr 8) and 0xFF, endArgb and 0xFF, hsvB)

        val isAchromatic = hsvA[1] < 0.16f || hsvB[1] < 0.16f || hsvA[2] < 0.08f || hsvB[2] < 0.08f
        val hueDist = if (isAchromatic) 180f else hueDistanceDegrees(hsvA[0], hsvB[0])
        val isCloseHue = !isAchromatic && hueDist <= 48f

        // Raised-cosine dip bell widened slightly around the trough so the LED spends multiple
        // BLE frames calmly dimmed during the color crossover instead of snapping.
        val rawBell = ((1.0 - cos(t * 2.0 * PI)) * 0.5).toFloat().coerceIn(0f, 1f)
        val shapedBell = rawBell.pow(0.75f)
        val minBright = (if (isCloseHue) closeMinBrightness else distantMinBrightness).coerceIn(0.08f, 1f)
        val brightnessFactor = (1f - (1f - minBright) * shapedBell).coerceIn(minBright, 1f)

        val pureColor = when {
            isAchromatic -> lerpRgb(startArgb, endArgb, t)
            isCloseHue -> {
                val eased = ((1.0 - cos(t * PI)) * 0.5).toFloat().coerceIn(0f, 1f)
                var deltaH = hsvB[0] - hsvA[0]
                if (deltaH > 180f) deltaH -= 360f
                if (deltaH < -180f) deltaH += 360f
                val h = ((hsvA[0] + deltaH * eased) % 360f + 360f) % 360f
                val s = (hsvA[1] + (hsvB[1] - hsvA[1]) * eased).coerceIn(0f, 1f)
                val v = (hsvA[2] + (hsvB[2] - hsvA[2]) * eased).coerceIn(0f, 1f)
                hsvToRgb(h, s, v)
            }
            t <= 0.40f -> startArgb
            t >= 0.60f -> endArgb
            else -> {
                val crossU = ((t - 0.40f) / 0.20f).coerceIn(0f, 1f)
                val crossEased = ((1.0 - cos(crossU * PI)) * 0.5).toFloat().coerceIn(0f, 1f)
                lerpRgb(startArgb, endArgb, crossEased)
            }
        }
        return VelvetBlendResult(pureColorArgb = pureColor, brightnessFactor = brightnessFactor)
    }

    fun rgbToHsv(r: Int, g: Int, b: Int, out: FloatArray) {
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
