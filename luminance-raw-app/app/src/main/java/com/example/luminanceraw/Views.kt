package com.example.luminanceraw

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/** Mostra a imagem desenhada a partir do RAW e a caixa da ROI (toque para mover). */
class RawView(ctx: Context) : View(ctx) {
    private var bmp: Bitmap? = null
    private val dst = RectF()
    private val paint = Paint().apply { isFilterBitmap = false }   // sem suavização: pixels reais
    private val roiPaint = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 3f; color = Color.WHITE }
    private val roiShadow = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 6f; color = Color.BLACK }
    private val txt = Paint().apply { color = Color.WHITE; textSize = 30f; setShadowLayer(4f, 0f, 0f, Color.BLACK) }

    var roiCx = 0.5f
    var roiCy = 0.5f
    var roiFrac = 0.08f
    var showRoi = true
    var caption = ""
    var onRoiMoved: ((Float, Float) -> Unit)? = null

    fun setBitmap(b: Bitmap) { bmp = b; invalidate() }

    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w)
        setMeasuredDimension(width, width * 3 / 4)
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(Color.BLACK)
        val b = bmp ?: return
        val s = min(width.toFloat() / b.width, height.toFloat() / b.height)
        val dw = b.width * s
        val dh = b.height * s
        dst.set((width - dw) / 2f, (height - dh) / 2f, (width + dw) / 2f, (height + dh) / 2f)
        c.drawBitmap(b, null, dst, paint)
        if (showRoi) {
            val cx = dst.left + roiCx * dst.width()
            val cy = dst.top + roiCy * dst.height()
            val half = roiFrac * 0.5f * min(dst.width(), dst.height())
            val r = RectF(cx - half, cy - half, cx + half, cy + half)
            c.drawRect(r, roiShadow)
            c.drawRect(r, roiPaint)
        }
        if (caption.isNotEmpty()) c.drawText(caption, 12f, height - 14f, txt)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!showRoi || dst.width() <= 0f) return false
        if (e.action == MotionEvent.ACTION_DOWN || e.action == MotionEvent.ACTION_MOVE) {
            parent?.requestDisallowInterceptTouchEvent(true)
            roiCx = ((e.x - dst.left) / dst.width()).coerceIn(0f, 1f)
            roiCy = ((e.y - dst.top) / dst.height()).coerceIn(0f, 1f)
            onRoiMoved?.invoke(roiCx, roiCy)
            invalidate()
        }
        return true
    }
}

/** Histograma linear do canal verde. Eixo vertical em escala logarítmica para ver as pontas. */
class HistogramView(ctx: Context) : View(ctx) {
    private var hist = IntArray(RawProcessing.HIST_BINS)
    private val bar = Paint().apply { color = Color.rgb(46, 160, 67) }
    private val axis = Paint().apply { color = Color.GRAY; textSize = 24f }
    private val warn = Paint().apply { color = Color.rgb(255, 0, 255) }

    fun set(h: IntArray) { hist = h; invalidate() }

    override fun onMeasure(w: Int, h: Int) {
        setMeasuredDimension(MeasureSpec.getSize(w), (resources.displayMetrics.density * 90).toInt())
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(Color.rgb(240, 240, 240))
        val n = hist.size
        val top = 4f
        val bottom = height - 28f
        val bw = width.toFloat() / n
        val maxV = max(1, hist.max())
        val lm = ln(1.0 + maxV)
        for (i in 0 until n) {
            val hgt = (ln(1.0 + hist[i]) / lm * (bottom - top)).toFloat()
            c.drawRect(i * bw, bottom - hgt, (i + 1) * bw - 1f, bottom, if (i == n - 1 && hist[i] > 0) warn else bar)
        }
        c.drawText("0 (preto)", 4f, height - 6f, axis)
        val t = "escala máx. (saturação) →"
        c.drawText(t, width - axis.measureText(t) - 4f, height - 6f, axis)
    }
}

/** Desenha o mosaico de Bayer (RGGB): cada "pixel" do sensor enxerga só uma cor. */
class BayerDiagramView(ctx: Context) : View(ctx) {
    private val p = Paint()
    private val t = Paint().apply { color = Color.WHITE; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }

    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w)
        setMeasuredDimension(width, (width * 0.55f).toInt())
    }

    override fun onDraw(c: Canvas) {
        val cols = 8
        val rows = 4
        val cell = min(width / (cols + 0.0f), height / (rows + 0.0f))
        val ox = (width - cell * cols) / 2f
        t.textSize = cell * 0.5f
        for (y in 0 until rows) for (x in 0 until cols) {
            val k = (y and 1) * 2 + (x and 1)
            val (color, letter) = when (k) {
                0 -> Color.rgb(211, 47, 47) to "R"
                3 -> Color.rgb(25, 118, 210) to "B"
                else -> Color.rgb(56, 142, 60) to "G"
            }
            p.color = color
            val l = ox + x * cell
            val tp = y * cell
            c.drawRect(l + 1, tp + 1, l + cell - 1, tp + cell - 1, p)
            c.drawText(letter, l + cell / 2f, tp + cell * 0.68f, t)
        }
    }
}
