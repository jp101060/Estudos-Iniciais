package com.example.luminanceraw

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer

class RawProcessingTest {

    private val w = 64
    private val h = 48

    /** RGGB, preto 64, branco 1023. [value] devolve o DN bruto de cada pixel. */
    private fun layout() = RawLayout(
        w, h, w, 0, 0, w, h,
        intArrayOf(0, 1, 1, 2), floatArrayOf(64f, 64f, 64f, 64f), 1023,
    )

    private fun buffer(value: (x: Int, y: Int) -> Int): ShortBuffer {
        val bb = ByteBuffer.allocateDirect(w * h * 2).order(ByteOrder.LITTLE_ENDIAN)
        val sb = bb.asShortBuffer()
        for (y in 0 until h) for (x in 0 until w) sb.put(y * w + x, value(x, y).toShort())
        return sb
    }

    @Test
    fun fullScaleIsWhiteMinusBlack() {
        assertEquals(959f, layout().fullScale, 1e-3f)
    }

    @Test
    fun roiMeansAreLinearAndBlackSubtracted() {
        // R=164, G=264, B=364 (brutos) -> 100, 200, 300 sem preto.
        val buf = buffer { x, y ->
            when ((y and 1) * 2 + (x and 1)) { 0 -> 164; 3 -> 364; else -> 264 }
        }
        val l = layout()
        val r = RawProcessing.roiRect(l, 0.5f, 0.5f, 0.3f)
        val s = RawProcessing.roiStats(buf, l, r)
        assertEquals(100.0, s.meanR, 1e-9)
        assertEquals(200.0, s.meanG, 1e-9)
        assertEquals(300.0, s.meanB, 1e-9)
        assertEquals(0.0, s.stdG, 1e-9)
        assertEquals(0.0, s.satFrac, 0.0)
    }

    @Test
    fun saturationIsDetected() {
        val buf = buffer { _, _ -> 1023 }
        val l = layout()
        val s = RawProcessing.roiStats(buf, l, RawProcessing.roiRect(l, 0.5f, 0.5f, 0.3f))
        assertEquals(1.0, s.satFrac, 1e-9)
    }

    @Test
    fun doublingLightDoublesDisplayedValue() {
        val l = layout()
        val hist = IntArray(RawProcessing.HIST_BINS)
        val a = RawProcessing.renderPreview(buffer { _, _ -> 64 + 100 }, l, DisplayMode.GRAY_LINEAR, 0f, false, hist)
        val b = RawProcessing.renderPreview(buffer { _, _ -> 64 + 200 }, l, DisplayMode.GRAY_LINEAR, 0f, false, hist)
        val va = a.pixels[0] and 0xFF
        val vb = b.pixels[0] and 0xFF
        assertEquals(vb.toDouble() / va, 2.0, 0.05)       // linear: 2x luz = 2x valor
    }

    @Test
    fun zebraMarksSaturationInMagenta() {
        val l = layout()
        val hist = IntArray(RawProcessing.HIST_BINS)
        val p = RawProcessing.renderPreview(buffer { _, _ -> 1023 }, l, DisplayMode.GRAY_LINEAR, 0f, true, hist)
        assertEquals(0xFFFF00FF.toInt(), p.pixels[0])
        assertEquals(p.width * p.height, hist.sum())
    }

    @Test
    fun mosaicTintsEachPixelByItsFilter() {
        val l = layout()
        val m = RawProcessing.renderMosaic(buffer { _, _ -> 64 + 959 }, l, w / 2, h / 2, 0f, 16, 16)
        // posição (0,0) do mosaico RGGB é vermelha
        assertEquals(0xFFFF0000.toInt(), m.pixels[0])
        assertEquals(0xFF00FF00.toInt(), m.pixels[1])
        assertEquals(0xFF00FF00.toInt(), m.pixels[16])
        assertEquals(0xFF0000FF.toInt(), m.pixels[17])
    }

    @Test
    fun perfectLineGivesR2OfOne() {
        val pts = (1..8).map { LinPoint(it * 0.001, 500.0 * it, 1.0, 0.0, true) }
        val f = Linearity.fit(pts)
        assertNotNull(f)
        assertEquals(1.0, f!!.r2, 1e-9)
        assertEquals(500000.0, f.slope, 1e-3)
        assertEquals(0.0, f.intercept, 1e-6)
    }

    @Test
    fun compressedResponseLowersR2AndSaturatedPointsAreIgnored() {
        val curved = (1..8).map { LinPoint(it * 0.001, 400.0 * Math.sqrt(it.toDouble()), 1.0, 0.0, true) }
        assertTrue(Linearity.fit(curved)!!.r2 < 0.99)
        val withSat = (1..8).map { LinPoint(it * 0.001, 100.0 * it, 1.0, if (it > 5) 0.5 else 0.0, it <= 5) }
        assertEquals(5, Linearity.fit(withSat)!!.used)
        assertNull(Linearity.fit(withSat.take(2)))
    }
}
