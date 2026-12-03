package com.example.luminanceraw

import java.nio.ShortBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/*
 * Todo o processamento de pixels deste app fica aqui, sem nenhuma classe do Android,
 * para poder ser testado no computador (veja app/src/test).
 *
 * Princípio: o dado é LINEAR. Cada valor do sensor, depois de subtrair o nível de preto,
 * é proporcional à quantidade de luz que chegou naquele pixel. Nenhuma curva, nenhum
 * balanço de branco, nenhuma nitidez é aplicada aos NÚMEROS. Os modos de exibição só
 * mudam como o resultado é desenhado na tela.
 */

enum class DisplayMode(val label: String) {
    GRAY_LINEAR("Cinza linear (canal verde)"),
    GRAY_GAMMA("Cinza com gama (aparência natural)"),
    FALSE_COLOR("Falsa cor (mapa de calor linear)"),
    MOSAIC("Mosaico bruto (pixels reais do sensor)");

    fun next(): DisplayMode = values()[(ordinal + 1) % values().size]
}

/**
 * Descrição do quadro RAW: tamanho, região ativa, cor de cada posição do mosaico 2x2,
 * nível de preto por posição e nível de branco.
 *
 * posColor/black são indexados por posição no bloco 2x2: (y and 1) * 2 + (x and 1).
 * Cores: 0 = vermelho, 1 = verde, 2 = azul.
 */
class RawLayout(
    val width: Int,
    val height: Int,
    val rowStrideShorts: Int,
    val activeLeft: Int,
    val activeTop: Int,
    val activeRight: Int,
    val activeBottom: Int,
    val posColor: IntArray,
    val black: FloatArray,
    val white: Int,
) {
    /** Faixa útil do sensor: do preto ao branco, em unidades digitais (DN). */
    val fullScale: Float = white - black.sum() / 4f
    val activeWidth: Int get() = activeRight - activeLeft
    val activeHeight: Int get() = activeBottom - activeTop
}

class Preview(val width: Int, val height: Int, val pixels: IntArray)

/** Estatísticas dentro da região de interesse (ROI), em DN já sem o nível de preto. */
class RoiStats(
    val n: Int,
    val meanR: Double,
    val meanG: Double,
    val meanB: Double,
    val stdG: Double,
    val satFrac: Double,
    val clipFrac: Double,
)

object RawProcessing {
    const val HIST_BINS = 64
    private const val TARGET_PREVIEW_W = 480
    private const val SAT_FRACTION = 0.98f

    private fun px(buf: ShortBuffer, l: RawLayout, x: Int, y: Int): Int =
        buf.get(y * l.rowStrideShorts + x).toInt() and 0xFFFF

    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    private fun gray(v: Float): Int {
        val c = (v.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        return rgb(c, c, c)
    }

    private val STOPS = arrayOf(
        intArrayOf(0, 0, 96), intArrayOf(0, 110, 255), intArrayOf(0, 200, 60),
        intArrayOf(255, 225, 0), intArrayOf(255, 40, 0),
    )

    fun palette(t: Float): Int {
        val x = t.coerceIn(0f, 1f) * 4f
        val i = min(3, x.toInt())
        val f = x - i
        val a = STOPS[i]
        val b = STOPS[i + 1]
        return rgb(
            (a[0] + (b[0] - a[0]) * f).toInt(),
            (a[1] + (b[1] - a[1]) * f).toInt(),
            (a[2] + (b[2] - a[2]) * f).toInt(),
        )
    }

    /**
     * Miniatura de visualização. Para cada ponto amostrado usa um bloco 2x2 real do mosaico
     * (R, G1, G2, B): o valor mostrado é a média dos dois verdes, linear, menos o preto.
     * Também preenche o histograma (distribuição linear do verde, [HIST_BINS] faixas).
     */
    fun renderPreview(
        buf: ShortBuffer, l: RawLayout, mode: DisplayMode,
        evGain: Float, zebra: Boolean, hist: IntArray,
    ): Preview {
        val qw = l.activeWidth / 2
        val qh = l.activeHeight / 2
        val step = max(1, qw / TARGET_PREVIEW_W)
        val ow = qw / step
        val oh = qh / step
        val out = IntArray(ow * oh)
        val gain = 2f.pow(evGain)
        val fs = l.fullScale
        hist.fill(0)
        val satLimit = l.white * SAT_FRACTION

        for (oy in 0 until oh) {
            val y0 = (l.activeTop + oy * step * 2) and 1.inv()
            for (ox in 0 until ow) {
                val x0 = (l.activeLeft + ox * step * 2) and 1.inv()
                var g = 0f
                var anySat = false
                for (dy in 0..1) for (dx in 0..1) {
                    val raw = px(buf, l, x0 + dx, y0 + dy)
                    val pos = dy * 2 + dx
                    if (raw >= satLimit) anySat = true
                    if (l.posColor[pos] == 1) g += raw - l.black[pos]
                }
                g *= 0.5f
                val vn = g / fs
                hist[(vn * HIST_BINS).toInt().coerceIn(0, HIST_BINS - 1)]++
                val d = (vn * gain).coerceIn(0f, 1f)
                var c = when (mode) {
                    DisplayMode.GRAY_GAMMA -> gray(d.pow(1f / 2.2f))
                    DisplayMode.FALSE_COLOR -> palette(d)
                    else -> gray(d)
                }
                if (zebra) {
                    if (anySat) c = rgb(255, 0, 255)            // magenta = saturado
                    else if (g <= 0f) c = rgb(0, 0, 255)        // azul puro = abaixo do preto
                }
                out[oy * ow + ox] = c
            }
        }
        return Preview(ow, oh, out)
    }

    /**
     * Mostra pixels REAIS do sensor, sem demosaico: cada pixel é pintado só com a cor do
     * filtro que fica na frente dele (vermelho, verde ou azul). Serve para ver o mosaico de Bayer.
     */
    fun renderMosaic(
        buf: ShortBuffer, l: RawLayout, centerX: Int, centerY: Int, evGain: Float,
        cw: Int = 96, ch: Int = 72,
    ): Preview {
        val gain = 2f.pow(evGain)
        val fs = l.fullScale
        val xs = (centerX - cw / 2).coerceIn(l.activeLeft, max(l.activeLeft, l.activeRight - cw)) and 1.inv()
        val ys = (centerY - ch / 2).coerceIn(l.activeTop, max(l.activeTop, l.activeBottom - ch)) and 1.inv()
        val out = IntArray(cw * ch)
        for (y in 0 until ch) for (x in 0 until cw) {
            val ax = xs + x
            val ay = ys + y
            val pos = (ay and 1) * 2 + (ax and 1)
            val v = ((px(buf, l, ax, ay) - l.black[pos]) / fs * gain).coerceIn(0f, 1f)
            val a = (v * 255f + 0.5f).toInt()
            out[y * cw + x] = when (l.posColor[pos]) {
                0 -> rgb(a, 0, 0)
                2 -> rgb(0, 0, a)
                else -> rgb(0, a, 0)
            }
        }
        return Preview(cw, ch, out)
    }

    /** Retângulo (x0, y0, x1, y1) da ROI em coordenadas do sensor, alinhado ao bloco 2x2. */
    fun roiRect(l: RawLayout, cx: Float, cy: Float, sideFrac: Float): IntArray {
        val aw = l.activeWidth
        val ah = l.activeHeight
        val side = ((sideFrac * min(aw, ah)).toInt().coerceIn(8, 400)) and 1.inv()
        val x0 = ((l.activeLeft + cx * aw - side / 2f).toInt()
            .coerceIn(l.activeLeft, max(l.activeLeft, l.activeRight - side))) and 1.inv()
        val y0 = ((l.activeTop + cy * ah - side / 2f).toInt()
            .coerceIn(l.activeTop, max(l.activeTop, l.activeBottom - side))) and 1.inv()
        return intArrayOf(x0, y0, x0 + side, y0 + side)
    }

    /** Média/desvio por canal usando TODOS os pixels da ROI (resolução total, sem amostragem). */
    fun roiStats(buf: ShortBuffer, l: RawLayout, r: IntArray): RoiStats {
        val sum = DoubleArray(3)
        val sumSq = DoubleArray(3)
        val n = IntArray(3)
        var sat = 0
        var clip = 0
        val satLimit = l.white * SAT_FRACTION
        for (y in r[1] until r[3]) for (x in r[0] until r[2]) {
            val raw = px(buf, l, x, y)
            val pos = (y and 1) * 2 + (x and 1)
            val v = raw - l.black[pos]
            val c = l.posColor[pos]
            sum[c] += v.toDouble()
            sumSq[c] += v.toDouble() * v
            n[c]++
            if (raw >= satLimit) sat++
            if (v <= 0f) clip++
        }
        val total = n[0] + n[1] + n[2]
        fun mean(c: Int) = if (n[c] > 0) sum[c] / n[c] else 0.0
        val mg = mean(1)
        val varG = if (n[1] > 1) max(0.0, sumSq[1] / n[1] - mg * mg) else 0.0
        return RoiStats(
            total, mean(0), mg, mean(2), sqrt(varG),
            if (total > 0) sat.toDouble() / total else 0.0,
            if (total > 0) clip.toDouble() / total else 0.0,
        )
    }
}

class LinPoint(
    val tSec: Double, val mean: Double, val std: Double,
    val satFrac: Double, val usable: Boolean,
)

class LinFit(
    val slope: Double, val intercept: Double, val r2: Double,
    val maxRelDevPct: Double, val used: Int,
)

object Linearity {
    /** Um ponto só vale se não estiver saturado nem enterrado no ruído. */
    fun isUsable(mean: Double, satFrac: Double, fullScale: Double) =
        satFrac < 0.001 && mean < 0.9 * fullScale && mean > 8.0

    /** Regressão linear sinal = a·t + b com os pontos utilizáveis. */
    fun fit(points: List<LinPoint>): LinFit? {
        val p = points.filter { it.usable }
        if (p.size < 3) return null
        val n = p.size.toDouble()
        val mx = p.sumOf { it.tSec } / n
        val my = p.sumOf { it.mean } / n
        var sxx = 0.0
        var sxy = 0.0
        var syy = 0.0
        for (q in p) {
            sxx += (q.tSec - mx) * (q.tSec - mx)
            sxy += (q.tSec - mx) * (q.mean - my)
            syy += (q.mean - my) * (q.mean - my)
        }
        if (sxx == 0.0 || syy == 0.0) return null
        val a = sxy / sxx
        val b = my - a * mx
        var ssRes = 0.0
        var maxDev = 0.0
        for (q in p) {
            val pred = a * q.tSec + b
            ssRes += (q.mean - pred) * (q.mean - pred)
            maxDev = max(maxDev, abs(q.mean - pred) / q.mean * 100.0)
        }
        return LinFit(a, b, 1.0 - ssRes / syy, maxDev, p.size)
    }
}
