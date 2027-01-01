package com.example

import com.example.ble.ColorOrder
import com.example.ble.LedProtocol
import com.example.ble.ProtocolProfile
import com.example.core.CarWakePolicy
import com.example.data.CoverSyncStyle
import com.example.spotify.AlbumPaletteExtractor
import com.example.spotify.TrackBeatAnalyzer
import com.example.spotify.TrackBeatData
import com.example.update.GitHubUpdateChecker
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleUnitTest {

    @Test
    fun `ledcar 01 rgb frame matches 7B FF 07 specification`() {
        val packet = LedProtocol.buildColorPacket(
            profile = ProtocolProfile.LEDCAR_01,
            argb = 0xFFFF0000.toInt(),
            brightnessPercent = 100,
            colorOrder = ColorOrder.RGB,
            pureLedCalibration = true,
        )
        assertArrayEquals(
            byteArrayOf(0x7B, 0xFF.toByte(), 0x07, 0xFF.toByte(), 0x00, 0x00, 0x00, 0xFF.toByte(), 0xBF.toByte()),
            packet,
        )
    }

    @Test
    fun `ledcar 01 dual color packets emit both 7B strip and 7E footwell frames`() {
        val packets = LedProtocol.buildColorPackets(
            profile = ProtocolProfile.LEDCAR_01,
            stripArgb = 0xFFFF0000.toInt(),
            footwellArgb = 0xFF0000FF.toInt(),
            brightnessPercent = 100,
            colorOrder = ColorOrder.RGB,
            pureLedCalibration = false,
        )
        assertEquals(2, packets.size)
        assertEquals(0x7B.toByte(), packets[0][0])
        assertEquals(0xFF.toByte(), packets[0][3]) // Red on 7B strip
        assertEquals(0x7E.toByte(), packets[1][0])
        assertEquals(0xFF.toByte(), packets[1][6]) // Blue on 7E footwell
    }

    @Test
    fun `ledcar 01 power packets send 7B and non-locking 7E wake and off frames`() {
        val onPackets = LedProtocol.buildPowerPackets(ProtocolProfile.LEDCAR_01, on = true)
        val offPackets = LedProtocol.buildPowerPackets(ProtocolProfile.LEDCAR_01, on = false)
        assertEquals(2, onPackets.size)
        assertEquals(0x03.toByte(), onPackets[0][3]) // 7B ON
        assertEquals(0x7E.toByte(), onPackets[1][0])
        assertEquals(0xF0.toByte(), onPackets[1][3]) // 7E wake F0

        assertEquals(4, offPackets.size)
        assertEquals(0x7B.toByte(), offPackets[0][0])
        assertEquals(0x07.toByte(), offPackets[0][2]) // 7B black
        assertEquals(0x7B.toByte(), offPackets[1][0])
        assertEquals(0x00.toByte(), offPackets[1][3]) // 7B off
        assertEquals(0x7E.toByte(), offPackets[2][0])
        assertEquals(0x07.toByte(), offPackets[2][1]) // 7E black (RGB=0,0,0), never 0x04 0x04 0x00 lockout
        assertEquals(0x05.toByte(), offPackets[2][2])
        assertEquals(0, offPackets[2][4].toInt())
        assertEquals(0, offPackets[2][5].toInt())
        assertEquals(0, offPackets[2][6].toInt())
    }

    @Test
    fun `pure led calibration strips minor green and blue bleed on red and respects GRB order`() {
        val rgbClean = LedProtocol.mapRgbForStrip(
            argb = 0xFFFA140F.toInt(),
            brightnessPercent = 100,
            colorOrder = ColorOrder.GRB,
            pureLedCalibration = true,
        )
        assertEquals(0, rgbClean.first)
        assertTrue(rgbClean.second > 220)
        assertEquals(0, rgbClean.third)

        // Soft-knee region (G=40 = 16% of 250) transitions smoothly without hard jump
        val rgbSoftKnee = LedProtocol.mapRgbForStrip(
            argb = 0xFFFA281E.toInt(),
            brightnessPercent = 100,
            colorOrder = ColorOrder.GRB,
            pureLedCalibration = true,
        )
        assertTrue(rgbSoftKnee.first in 1..10)
        assertTrue(rgbSoftKnee.second > 220)
    }

    @Test
    fun `elk led lamp rgb frame matches 9-byte symphony specification`() {
        val packet = LedProtocol.buildColorPacket(
            profile = ProtocolProfile.ELK_LED_LAMP,
            argb = 0xFFFF0080.toInt(),
            brightnessPercent = 100,
            pureLedCalibration = false,
        )
        assertArrayEquals(
            byteArrayOf(0x7E, 0x07, 0x05, 0x03, 0xFF.toByte(), 0x00, 0x80.toByte(), 0x10, 0xEF.toByte()),
            packet,
        )
    }

    @Test
    fun `bj led rgb frame uses 69 96 header and brightness scaling`() {
        val packet = LedProtocol.buildColorPacket(
            profile = ProtocolProfile.BJ_LED,
            argb = 0xFFFF0000.toInt(),
            brightnessPercent = 50,
            pureLedCalibration = false,
        )
        assertArrayEquals(
            byteArrayOf(0x69, 0x96.toByte(), 0x05, 0x02, 0x80.toByte(), 0x00, 0x00),
            packet,
        )
    }

    @Test
    fun `auto detect prioritizes characteristic uuid for dual LEDCAR controllers`() {
        assertEquals(
            ProtocolProfile.LEDCAR_01,
            LedProtocol.detectProfile("LEDCAR-01-0BE6", "0000ffe1-0000-1000-8000-00805f9b34fb"),
        )
        assertEquals(
            ProtocolProfile.ELK_LED_LAMP,
            LedProtocol.detectProfile("LEDCAR-01-007E", "0000fff3-0000-1000-8000-00805f9b34fb"),
        )
        assertEquals(
            ProtocolProfile.LEDCAR_01,
            LedProtocol.detectProfile("LEDCAR-01-007E", null),
        )
        assertEquals(
            ProtocolProfile.BJ_LED,
            LedProtocol.detectProfile("BJ_LED_CAR", "0000ee01-0000-1000-8000-00805f9b34fb"),
        )
        assertEquals(
            ProtocolProfile.TRIONES,
            LedProtocol.detectProfile("QHM-1234", "0000ffd9-0000-1000-8000-00805f9b34fb"),
        )
    }

    @Test
    fun `ledcar 01 brightness packets emit both 7B and 7E restore frames`() {
        val brightnessPkts = LedProtocol.buildBrightnessPackets(ProtocolProfile.LEDCAR_01, 50)
        assertEquals(2, brightnessPkts.size)
        assertEquals(0x7B.toByte(), brightnessPkts[0][0])
        assertEquals(0x01.toByte(), brightnessPkts[0][2])
        assertEquals(16.toByte(), brightnessPkts[0][3])
        assertEquals(50.toByte(), brightnessPkts[0][4])
        assertEquals(0x7E.toByte(), brightnessPkts[1][0])
        assertEquals(50.toByte(), brightnessPkts[1][3])

        val fullBrightPkts = LedProtocol.buildBrightnessPackets(ProtocolProfile.LEDCAR_01, 100)
        assertEquals(0x20.toByte(), fullBrightPkts[0][3])
        assertEquals(0x64.toByte(), fullBrightPkts[0][4])
        assertEquals(0x64.toByte(), fullBrightPkts[1][3])
    }

    @Test
    fun `hardware 7E color order packet emits expected pin mapping`() {
        val rgbPkt = LedProtocol.buildHardwareColorOrderPacket(ProtocolProfile.LEDCAR_01, ColorOrder.RGB)
        assertNotNull(rgbPkt)
        assertEquals("7E 00 08 01 00 00 00 00 EF", LedProtocol.toHexString(rgbPkt!!))

        val grbPkt = LedProtocol.buildHardwareColorOrderPacket(ProtocolProfile.ELK_LED_LAMP, ColorOrder.GRB)
        assertNotNull(grbPkt)
        assertEquals("7E 00 08 03 00 00 00 00 EF", LedProtocol.toHexString(grbPkt!!))

        assertNull(LedProtocol.buildHardwareColorOrderPacket(ProtocolProfile.LEDCAR_01_ONLY_7B, ColorOrder.RGB))

        val dualGrb = LedProtocol.buildHardwareColorOrderPackets(ProtocolProfile.LEDCAR_01, ColorOrder.GRB)
        assertEquals(2, dualGrb.size)
        assertEquals("7E 00 08 03 00 00 00 00 EF", LedProtocol.toHexString(dualGrb[0]))
        assertEquals("7E 00 81 02 01 03 00 00 EF", LedProtocol.toHexString(dualGrb[1]))

        val splitOrders = LedProtocol.buildColorPackets(
            profile = ProtocolProfile.LEDCAR_01,
            stripArgb = 0xFFFF0000.toInt(),
            footwellArgb = 0xFFFF0000.toInt(),
            brightnessPercent = 100,
            colorOrder = ColorOrder.RGB,
            pureLedCalibration = false,
            stripBalancePercent = 0,
            strip7bColorOrder = ColorOrder.RGB,
            footwell7eColorOrder = ColorOrder.GRB,
        )
        // 7B stays RGB (FF 00 00) while 7E swaps R<->G (00 FF 00)
        assertEquals(0xFF.toByte(), splitOrders[0][3])
        assertEquals(0x00.toByte(), splitOrders[0][4])
        assertEquals(0x00.toByte(), splitOrders[1][4])
        assertEquals(0xFF.toByte(), splitOrders[1][5])
    }

    @Test
    fun `saved app prefs defaults and auto minimize are configured`() {
        val defaults = com.example.data.SavedAppPrefs()
        assertTrue(defaults.autoConnectBle)
        assertTrue(defaults.autoOpenOnCarStart)
        assertTrue(defaults.autoMinimizeAfterCarConnect)
        assertTrue(defaults.autoEnableBluetooth)
        assertFalse(defaults.manualEffectActive)
        assertEquals(0, defaults.stripBalancePercent)
        assertTrue(defaults.ultraStableLongStrips)
        assertEquals(12, defaults.pulseMinBrightness)
        assertTrue(defaults.syncBeatToMusic)
        assertTrue(defaults.beatHalfTime)
        assertEquals(CoverSyncStyle.LATIDO, defaults.coverSyncStyle)
        assertEquals(3, CoverSyncStyle.entries.size)
        assertEquals(CoverSyncStyle.LATIDO, CoverSyncStyle.fromId("primary_pulse"))
        assertEquals(CoverSyncStyle.FLUJO_SUAVE, CoverSyncStyle.fromId("tri_flow"))
        assertEquals(CoverSyncStyle.FIJO, CoverSyncStyle.fromId("solid"))

        val matched = LedProtocol.buildColorPackets(
            profile = ProtocolProfile.LEDCAR_01,
            stripArgb = 0xFFFF0055.toInt(),
            footwellArgb = 0xFFFF0055.toInt(),
            brightnessPercent = 100,
            colorOrder = ColorOrder.RGB,
            pureLedCalibration = false,
            stripBalancePercent = 0,
        )
        assertEquals(2, matched.size)
        // 0x7B RGB bytes (indices 3,4,5) must exactly match 0x7E RGB bytes (indices 4,5,6)
        assertEquals(matched[0][3], matched[1][4])
        assertEquals(matched[0][4], matched[1][5])
        assertEquals(matched[0][5], matched[1][6])
    }

    @Test
    fun `track color slot encode decode preserves per-song selection`() {
        val encoded = com.example.data.PrefsStore.encodeTrackColorSlots(
            mapOf("track_abc" to 2, "track_xyz" to 1)
        )
        val decoded = com.example.data.PrefsStore.decodeTrackColorSlots(encoded)
        assertEquals(2, decoded["track_abc"])
        assertEquals(1, decoded["track_xyz"])
    }

    @Test
    fun `lerpHsvSmooth transitions red to orange smoothly at high saturation without dark dips`() {
        val neonRed = 0xFFFF000C.toInt()
        val neonOrange = 0xFFFF4400.toInt()
        val mid = AlbumPaletteExtractor.lerpHsvSmooth(neonRed, neonOrange, 0.5f)
        val midR = (mid shr 16) and 0xFF
        val midG = (mid shr 8) and 0xFF
        val midB = mid and 0xFF
        assertEquals(255, midR)
        assertTrue("Midpoint green ($midG) should glide cleanly between 0 and 68", midG in 20..50)
        assertTrue("Midpoint blue ($midB) should remain near zero for vivid neon", midB <= 8)
    }

    @Test
    fun `lerpRgbVibrant stays strictly between two colors without inventing rainbow hues`() {
        val red = 0xFFFF0000.toInt()
        val blue = 0xFF0000FF.toInt()
        val mid = AlbumPaletteExtractor.lerpRgbVibrant(red, blue, 0.5f)
        assertEquals("Green must stay 0 between pure Red and pure Blue", 0, (mid shr 8) and 0xFF)
        assertTrue("Red midpoint should stay vivid", ((mid shr 16) and 0xFF) > 190)
        assertTrue("Blue midpoint should stay vivid", (mid and 0xFF) > 190)

        // Red -> Orange glides monotonically
        val neonRed = 0xFFFF000C.toInt()
        val neonOrange = 0xFFFF6200.toInt()
        val midRO = AlbumPaletteExtractor.lerpRgbVibrant(neonRed, neonOrange, 0.5f)
        assertEquals(255, (midRO shr 16) and 0xFF)
        assertTrue(((midRO shr 8) and 0xFF) in 40..58)
    }

    @Test
    fun `album palette extractor captures both center subject and background perimeter`() {
        val w = 40
        val h = 40
        val pixels = IntArray(w * h) { 0xFF00CC44.toInt() } // Green background perimeter
        for (y in 12..27) {
            for (x in 12..27) {
                pixels[y * w + x] = 0xFFFF0088.toInt() // Magenta center subject (~16% area)
            }
        }
        val pal = AlbumPaletteExtractor.extractFromPixels(pixels, w, h)
        val hasGreen = listOf(pal.primaryArgb, pal.secondaryArgb).any { ((it shr 8) and 0xFF) > 200 && ((it shr 16) and 0xFF) == 0 }
        val hasMagenta = listOf(pal.primaryArgb, pal.secondaryArgb).any { ((it shr 16) and 0xFF) > 200 && (it and 0xFF) > 80 }
        assertTrue("Palette should include background green: $pal", hasGreen)
        assertTrue("Palette should include center magenta: $pal", hasMagenta)
    }

    @Test
    fun `red orange transition keeps identical green channel on 7B strips and 7E footwells`() {
        val orangeMid = 0xFFFF4800.toInt()
        val pkts = LedProtocol.buildColorPackets(
            profile = ProtocolProfile.LEDCAR_01,
            stripArgb = orangeMid,
            footwellArgb = orangeMid,
            brightnessPercent = 100,
            colorOrder = ColorOrder.RGB,
            pureLedCalibration = true,
            stripBalancePercent = 65,
        )
        assertEquals(pkts[0][3], pkts[1][4]) // R identical
        assertEquals(pkts[0][4], pkts[1][5]) // G identical (no sudden jump on 7B)
        assertEquals(pkts[0][5], pkts[1][6]) // B identical
    }

    @Test
    fun `diagnostic logger captures events and renders report`() {
        com.example.core.DiagnosticLogger.clear()
        com.example.core.DiagnosticLogger.log("BOOT", "Test boot")
        com.example.core.DiagnosticLogger.logTx(
            deviceName = "LEDCAR-01",
            address = "0BE6",
            charShortUuid = "FFE1",
            writeTypeLabel = "NR",
            hex = "7B FF 07 00 00 FF 00 FF BF",
            latencyMs = 5L,
            statusOk = true,
            note = "LIVE-P1",
        )
        val report = com.example.core.DiagnosticLogger.buildFullReport(listOf("Header: OK"))
        assertTrue(report.contains("SYMPHONYSYNC REPORTE DIAGNOSTICO"))
        assertTrue(report.contains("7B FF 07 00 00 FF 00 FF BF"))
        assertTrue(report.contains("TX=1"))
    }

    @Test
    fun `ledcar and elk packets never emit 7B 7E BF EF markers inside rgb payload`() {
        val sentinelArgb = (0xFF shl 24) or (0x7B shl 16) or (0xBF shl 8) or 0xEF
        val packets = LedProtocol.buildColorPackets(
            profile = ProtocolProfile.LEDCAR_01,
            stripArgb = sentinelArgb,
            footwellArgb = sentinelArgb,
            brightnessPercent = 100,
            colorOrder = ColorOrder.RGB,
            pureLedCalibration = false,
            stripBalancePercent = 0,
        )
        val forbidden = setOf(0x7B, 0x7E, 0xBF, 0xEF)
        for (idx in 3..5) {
            assertFalse(forbidden.contains(packets[0][idx].toInt() and 0xFF))
        }
        for (idx in 4..6) {
            assertFalse(forbidden.contains(packets[1][idx].toInt() and 0xFF))
        }
    }

    @Test
    fun `album palette extractor produces vivid neon colors with zero pastel bleed`() {
        val w = 40
        val h = 40
        val pixels = IntArray(w * h)

        // 97% neutral light-grey cover + 3% tiny red badge
        for (i in pixels.indices) {
            pixels[i] = 0xFFD8D8DC.toInt()
        }
        for (i in 0 until 45) {
            pixels[i] = 0xFFFF1020.toInt()
        }
        val neutralCover = AlbumPaletteExtractor.extractFromPixels(pixels, w, h)
        val pR = (neutralCover.primaryArgb shr 16) and 0xFF
        val pG = (neutralCover.primaryArgb shr 8) and 0xFF
        val pB = neutralCover.primaryArgb and 0xFF
        assertTrue("Neutral cover should not jump to saturated red ($pR,$pG,$pB)", pB > 170 && pG > 170)

        // Pastel pale green & pastel pink cover -> snapped into vivid Neon colors (zero pastel white wash)
        for (i in pixels.indices) {
            pixels[i] = if (i < (pixels.size * 0.65f).toInt()) 0xFF9AF0AE.toInt() else 0xFFFFA8CC.toInt()
        }
        val pastelToNeon = AlbumPaletteExtractor.extractFromPixels(pixels, w, h)
        val gPriR = (pastelToNeon.primaryArgb shr 16) and 0xFF
        val gPriG = (pastelToNeon.primaryArgb shr 8) and 0xFF
        val gPriB = pastelToNeon.primaryArgb and 0xFF
        assertTrue("Pastel green should become saturated Neon green ($gPriR,$gPriG,$gPriB)", gPriG == 255 && gPriR == 0)

        // 70% royal blue + 30% warm coral-orange
        for (i in pixels.indices) {
            pixels[i] = if (i < (pixels.size * 0.70f).toInt()) 0xFF1A4FD6.toInt() else 0xFFFF7A33.toInt()
        }
        val dualCover = AlbumPaletteExtractor.extractFromPixels(pixels, w, h)
        val bluePrimaryB = dualCover.primaryArgb and 0xFF
        val bluePrimaryR = (dualCover.primaryArgb shr 16) and 0xFF
        assertTrue("Primary should stay blue-dominant ($bluePrimaryR vs $bluePrimaryB)", bluePrimaryB > bluePrimaryR + 80)
        val secR = (dualCover.secondaryArgb shr 16) and 0xFF
        val secB = dualCover.secondaryArgb and 0xFF
        assertTrue("Secondary should pick orange-coral ($secR vs $secB)", secR > secB + 80)
    }

    @Test
    fun `strip diode balance preserves identical white and green between 7B and 7E while trimming crimson blue bleed`() {
        val warmWhitePackets = LedProtocol.buildColorPackets(
            profile = ProtocolProfile.LEDCAR_01,
            stripArgb = 0xFFDCD2B4.toInt(),
            footwellArgb = 0xFFDCD2B4.toInt(),
            brightnessPercent = 100,
            colorOrder = ColorOrder.RGB,
            pureLedCalibration = true,
            stripBalancePercent = 65,
        )
        assertEquals(warmWhitePackets[0][3], warmWhitePackets[1][4])
        assertEquals(warmWhitePackets[0][4], warmWhitePackets[1][5])
        assertEquals(warmWhitePackets[0][5], warmWhitePackets[1][6])

        val greenPackets = LedProtocol.buildColorPackets(
            profile = ProtocolProfile.LEDCAR_01,
            stripArgb = 0xFF40D050.toInt(),
            footwellArgb = 0xFF40D050.toInt(),
            brightnessPercent = 100,
            colorOrder = ColorOrder.RGB,
            pureLedCalibration = true,
            stripBalancePercent = 65,
        )
        assertEquals(greenPackets[0][3], greenPackets[1][4])
        assertEquals(greenPackets[0][4], greenPackets[1][5])
        assertEquals(greenPackets[0][5], greenPackets[1][6])

        val crimsonPackets = LedProtocol.buildColorPackets(
            profile = ProtocolProfile.LEDCAR_01,
            stripArgb = 0xFFE62855.toInt(),
            footwellArgb = 0xFFE62855.toInt(),
            brightnessPercent = 100,
            colorOrder = ColorOrder.RGB,
            pureLedCalibration = true,
            stripBalancePercent = 65,
        )
        assertEquals(2, crimsonPackets.size)
        val stripBlue7B = crimsonPackets[0][5].toInt() and 0xFF
        val footwellBlue7E = crimsonPackets[1][6].toInt() and 0xFF
        assertTrue("7B strip blue ($stripBlue7B) should be lower than 7E ($footwellBlue7E)", stripBlue7B < footwellBlue7E)

        val bluePackets = LedProtocol.buildColorPackets(
            profile = ProtocolProfile.LEDCAR_01,
            stripArgb = 0xFF0000FF.toInt(),
            footwellArgb = 0xFF0000FF.toInt(),
            brightnessPercent = 100,
            colorOrder = ColorOrder.RGB,
            pureLedCalibration = true,
            stripBalancePercent = 65,
        )
        assertEquals(0, bluePackets[0][3].toInt() and 0xFF)
        assertEquals(0, bluePackets[0][4].toInt() and 0xFF)
        assertEquals(255, bluePackets[0][5].toInt() and 0xFF)
    }

    @Test
    fun `github update checker normalizes url and compares semver`() {
        assertEquals(
            "rafa/SymphonySync",
            GitHubUpdateChecker.normalizeRepoInput("https://github.com/rafa/SymphonySync.git"),
        )
        assertTrue(GitHubUpdateChecker.isNewerVersion("2.0.0", "1.9.0"))
        assertFalse(GitHubUpdateChecker.isNewerVersion("2.0.0", "2.0.0"))
        assertFalse(GitHubUpdateChecker.isNewerVersion("1.9.0", "2.0.0"))
    }

    @Test
    fun `track beat analyzer locks phase to beat timestamps and bpm without microphone`() {
        val beatGrid = TrackBeatData(
            trackId = "song_1",
            bpm = 120f,
            beatStartsMs = longArrayOf(0L, 500L, 1000L, 1500L, 2000L),
        )
        assertEquals(0f, TrackBeatAnalyzer.computeBeatPhase(500L, beatGrid, halfTime = false), 0.01f)
        assertEquals(0.5f, TrackBeatAnalyzer.computeBeatPhase(750L, beatGrid, halfTime = false), 0.01f)
        assertEquals(0.25f, TrackBeatAnalyzer.computeBeatPhase(1250L, beatGrid, halfTime = true), 0.01f)

        val bpmOnly = TrackBeatData(trackId = "song_2", bpm = 120f)
        assertEquals(0f, TrackBeatAnalyzer.computeBeatPhase(1000L, bpmOnly, halfTime = false), 0.01f)
        assertEquals(0.5f, TrackBeatAnalyzer.computeBeatPhase(1250L, bpmOnly, halfTime = false), 0.01f)
    }

    @Test
    fun `pure neon green emits zero blue bleed and allows 0 percent beat trough`() {
        val troughRgb = LedProtocol.mapRgbForStrip(
            argb = 0xFF00FF00.toInt(),
            brightnessPercent = 0,
            colorOrder = ColorOrder.RGB,
            pureLedCalibration = true,
        )
        assertEquals(0, troughRgb.first)
        assertEquals(0, troughRgb.second)
        assertEquals(0, troughRgb.third)

        val pkts = LedProtocol.buildColorPackets(
            profile = ProtocolProfile.LEDCAR_01,
            stripArgb = 0xFF00FF00.toInt(),
            footwellArgb = 0xFF00FF00.toInt(),
            brightnessPercent = 100,
            colorOrder = ColorOrder.RGB,
            pureLedCalibration = true,
            stripBalancePercent = 65,
        )
        assertEquals(0, pkts[0][3].toInt() and 0xFF)
        assertEquals(255, pkts[0][4].toInt() and 0xFF)
        assertEquals(0, pkts[0][5].toInt() and 0xFF)
        assertEquals(pkts[0][4], pkts[1][5])
    }

    @Test
    fun `music beat phase stays continuous across downbeat and half-time cadence`() {
        val trackBeats = TrackBeatData(trackId = "t1", bpm = 128f)
        val p0 = TrackBeatAnalyzer.computeBeatPhase(0L, trackBeats, halfTime = true)
        val pMid = TrackBeatAnalyzer.computeBeatPhase(468L, trackBeats, halfTime = true)
        assertEquals(0f, p0, 0.02f)
        assertTrue("Half-time beat midpoint ($pMid) should hit ~0.5 trough smoothly", pMid in 0.45f..0.55f)
    }

    @Test
    fun `lerpNeonClean prevents alien muddy colors on opposite hues while gliding smoothly on close hues`() {
        val red = 0xFFFF000C.toInt()
        val blue = 0xFF001EFF.toInt()
        val earlyFade = AlbumPaletteExtractor.lerpNeonClean(blue, red, 0.25f)
        assertTrue("First half should remain pure blue without red/green mud", (earlyFade and 0xFF) > 100 && ((earlyFade shr 8) and 0xFF) < 25)
        val lateFade = AlbumPaletteExtractor.lerpNeonClean(blue, red, 0.75f)
        assertTrue("Second half should bloom pure red without alien hues", ((lateFade shr 16) and 0xFF) > 100 && ((lateFade shr 8) and 0xFF) < 10)

        val green = 0xFF00FF00.toInt()
        val magenta = 0xFFFF006E.toInt()
        val midDip = AlbumPaletteExtractor.lerpNeonClean(green, magenta, 0.48f)
        assertTrue("Opposite midpoint should never produce bright washed yellow/white", ((midDip shr 16) and 0xFF) < 60)

        val orange = 0xFFFF6200.toInt()
        val roMid = AlbumPaletteExtractor.lerpNeonClean(red, orange, 0.5f)
        assertEquals(255, (roMid shr 16) and 0xFF)
        assertTrue("Close red->orange should stay pure neon amber without blue bleed", (roMid and 0xFF) <= 8)
    }

    @Test
    fun `blue strip balance trims green overdrive on 7B strips while preserving cyan`() {
        val electricBlue = 0xFF0030FF.toInt()
        val bluePackets = LedProtocol.buildColorPackets(
            profile = ProtocolProfile.LEDCAR_01,
            stripArgb = electricBlue,
            footwellArgb = electricBlue,
            brightnessPercent = 100,
            colorOrder = ColorOrder.RGB,
            pureLedCalibration = true,
            stripBalancePercent = 65,
        )
        val strip7BGreen = bluePackets[0][4].toInt() and 0xFF
        val footwell7EGreen = bluePackets[1][5].toInt() and 0xFF
        assertTrue("7B blue should trim stray green ($strip7BGreen <= $footwell7EGreen)", strip7BGreen < footwell7EGreen)
        assertEquals(255, bluePackets[0][5].toInt() and 0xFF)

        val cyan = 0xFF00E1FF.toInt()
        val cyanPackets = LedProtocol.buildColorPackets(
            profile = ProtocolProfile.LEDCAR_01,
            stripArgb = cyan,
            footwellArgb = cyan,
            brightnessPercent = 100,
            colorOrder = ColorOrder.RGB,
            pureLedCalibration = true,
            stripBalancePercent = 65,
        )
        assertEquals("Cyan green channel should match between 7B and 7E", cyanPackets[0][4], cyanPackets[1][5])
    }

    @Test
    fun `lerpNeonClean uses 48 degree threshold and 28 percent diode-safe velvet floor`() {
        val yellow = 0xFFFFE100.toInt()
        val magenta = 0xFFFF006E.toInt()
        val ymDip = AlbumPaletteExtractor.lerpNeonClean(yellow, magenta, 0.5f)
        val ymPeak = maxOf((ymDip shr 16) and 0xFF, (ymDip shr 8) and 0xFF, ymDip and 0xFF)
        // Must dip cleanly (>= 28% = ~71/255) rather than cutting across bright pure orange/red
        assertTrue("Yellow->Magenta midpoint should sit cleanly around 28% floor ($ymPeak)", ymPeak in 65..82)

        val red = 0xFFFF000C.toInt()
        val blue = 0xFF001EFF.toInt()
        val rbMid = AlbumPaletteExtractor.lerpNeonClean(red, blue, 0.5f)
        val rbPeak = maxOf((rbMid shr 16) and 0xFF, (rbMid shr 8) and 0xFF, rbMid and 0xFF)
        assertTrue("Red->Blue crossover should never dip below 28% diode turn-on ($rbPeak)", rbPeak >= 34)
    }

    @Test
    fun `car wake policy blocks spurious mid-drive bt on and saved ble reconnect popups while allowing real wakes`() {
        // Spurious BT STATE_ON while already awake in background (no STATE_OFF, no sleep, not cold boot)
        assertFalse(
            CarWakePolicy.shouldOpenForBluetoothOn(
                wasBluetoothOff = false,
                sleptWall = false,
                downtimeWake = false,
                freshBoot = false,
                isActivityVisible = false,
                autoOpenHandledForCurrentWake = false,
            )
        )

        // Genuine BT OFF -> ON wake in background
        assertTrue(
            CarWakePolicy.shouldOpenForBluetoothOn(
                wasBluetoothOff = true,
                sleptWall = false,
                downtimeWake = false,
                freshBoot = false,
                isActivityVisible = false,
                autoOpenHandledForCurrentWake = false,
            )
        )

        // Saved BLE LED controller reconnecting after sleep must never pop UI
        assertFalse(
            CarWakePolicy.shouldOpenForScreenOrDeviceWake(
                wasBluetoothOff = false,
                sleptElapsed = true,
                sleptWall = true,
                downtimeWake = true,
                freshBoot = false,
                isSavedBleDevice = true,
                isActivityVisible = false,
                autoOpenHandledForCurrentWake = false,
            )
        )

        // Real car head-unit resume (downtime >= 5s or screen slept >= 5s) when not our BLE device
        assertTrue(
            CarWakePolicy.shouldOpenForScreenOrDeviceWake(
                wasBluetoothOff = false,
                sleptElapsed = false,
                sleptWall = false,
                downtimeWake = true,
                freshBoot = false,
                isSavedBleDevice = false,
                isActivityVisible = false,
                autoOpenHandledForCurrentWake = false,
            )
        )
    }

    @Test
    fun `blendWithVelvetFade dims smoothly on distant and close hues without alien jumps`() {
        val blue = 0xFF001EFF.toInt()
        val red = 0xFFFF000C.toInt()

        val early = AlbumPaletteExtractor.blendWithVelvetFade(blue, red, 0.25f)
        assertEquals("Early phase holds pure outgoing blue", blue, early.pureColorArgb)
        assertTrue("Early phase begins dimming gently (${early.brightnessFactor})", early.brightnessFactor < 0.70f)

        val mid = AlbumPaletteExtractor.blendWithVelvetFade(blue, red, 0.50f)
        assertTrue("Midpoint dips deeply to hide crossover (${mid.brightnessFactor})", mid.brightnessFactor <= 0.18f)

        val late = AlbumPaletteExtractor.blendWithVelvetFade(blue, red, 0.75f)
        assertEquals("Late phase blooms pure incoming red", red, late.pureColorArgb)
        assertTrue("Late phase rises cleanly back up (${late.brightnessFactor})", late.brightnessFactor in 0.45f..0.75f)

        // Close hues still glide gently with a mild velvet brightness dip
        val orange = 0xFFFF6200.toInt()
        val closeMid = AlbumPaletteExtractor.blendWithVelvetFade(red, orange, 0.50f)
        assertTrue("Close hue midpoint dips gently (${closeMid.brightnessFactor})", closeMid.brightnessFactor in 0.48f..0.52f)
        assertEquals(255, (closeMid.pureColorArgb shr 16) and 0xFF)
        assertTrue("Close red->orange glides green cleanly", ((closeMid.pureColorArgb shr 8) and 0xFF) in 35..65)

        // Achromatic target (white/grey) holds pure endpoints outside the dim valley (no salmon/brown intermediates)
        val neutralWhite = 0xFFD1D1D1.toInt()
        val toWhiteEarly = AlbumPaletteExtractor.blendWithVelvetFade(blue, neutralWhite, 0.25f)
        val toWhiteLate = AlbumPaletteExtractor.blendWithVelvetFade(blue, neutralWhite, 0.75f)
        assertEquals("Early blue->white holds pure blue", blue, toWhiteEarly.pureColorArgb)
        assertEquals("Late blue->white blooms pure white", neutralWhite, toWhiteLate.pureColorArgb)
    }

    @Test
    fun `computeTransitionDurationMs enforces 3s minimum for smooth dual controller fades`() {
        val fastest = com.example.core.SyncEngine.computeTransitionDurationMs(100)
        val mid = com.example.core.SyncEngine.computeTransitionDurationMs(50)
        val slowest = com.example.core.SyncEngine.computeTransitionDurationMs(5)
        assertEquals(3000f, fastest, 1f)
        assertTrue("Midpoint smoothing should be calm (~5.6s): $mid", mid in 5300f..6000f)
        assertEquals(8200f, slowest, 1f)
    }

    @Test
    fun `ts10 panel led controller formats exact 0x00rrggbb payload and throttles safely`() {
        assertEquals("0x00ff006e", com.example.core.Ts10PanelLedController.formatSysfsColor(0xFFFF006E.toInt()))
        assertEquals("0x0000aeff", com.example.core.Ts10PanelLedController.formatSysfsColor(0xFF00AEFF.toInt()))
        // Avoid Topway's 0x00FFFFFF -> 0x0078B4D2 sky-blue sentinel
        assertEquals("0x00fefefe", com.example.core.Ts10PanelLedController.formatSysfsColor(0xFFFFFFFF.toInt()))

        // First write always allowed
        assertTrue(com.example.core.Ts10PanelLedController.shouldWriteColor(0x00FF0000, -1, 0L, force = false))
        // Identical color never re-written
        assertFalse(com.example.core.Ts10PanelLedController.shouldWriteColor(0x00FF0000, 0x00FF0000, 5000L, force = true))
        // Smooth updates throttled under 700ms
        assertFalse(com.example.core.Ts10PanelLedController.shouldWriteColor(0x0000FF00, 0x00FF0000, 300L, force = false))
        assertTrue(com.example.core.Ts10PanelLedController.shouldWriteColor(0x0000FF00, 0x00FF0000, 750L, force = false))
        // Tiny delta skipped until final-settle window (2x interval)
        assertFalse(com.example.core.Ts10PanelLedController.shouldWriteColor(0x00FE0000, 0x00FF0000, 750L, force = false))
        assertTrue(com.example.core.Ts10PanelLedController.shouldWriteColor(0x00FE0000, 0x00FF0000, 1500L, force = false))
        // Explicit user tap (force=true) allowed after 180ms
        assertTrue(com.example.core.Ts10PanelLedController.shouldWriteColor(0x000000FF, 0x00FF0000, 200L, force = true))
    }
}
