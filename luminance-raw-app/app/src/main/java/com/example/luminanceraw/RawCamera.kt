package com.example.luminanceraw

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Size
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

class CameraInfo(
    val id: String, val width: Int, val height: Int, val cfaName: String,
    val whiteLevel: Int, val isoMin: Int, val isoMax: Int,
    val expMinNs: Long, val expMaxNs: Long, val minFocusDiopters: Float,
    val isBayer: Boolean,
)

class FrameData(
    val bitmap: Bitmap, val hist: IntArray, val roi: RoiStats, val fullScale: Float,
    val expNs: Long, val iso: Int, val fps: Float, val modes: String, val mosaic: Boolean,
    val roiRect: IntArray,
)

/** Opções de exibição e ROI. Trocadas atomicamente (objeto imutável). */
class DisplayOptions(
    val mode: DisplayMode, val evGain: Float, val zebra: Boolean,
    val roiCx: Float, val roiCy: Float, val roiFrac: Float,
)

/**
 * Câmera RAW contínua.
 *
 * Fluxo: pedimos ao celular um stream repetido de RAW_SENSOR (16 bits por pixel) com
 * TODOS os processamentos opcionais desligados. Cada imagem é casada com seu resultado
 * (pelo timestamp), desenhada pelo próprio app a partir dos números do sensor e, se o
 * usuário pediu, copiada e gravada como DNG.
 */
class RawCamera(private val ctx: Context, private val cb: Callbacks) {

    interface Callbacks {
        fun onReady(info: CameraInfo)
        fun onFrame(f: FrameData)
        fun onCaptureProgress(done: Int, total: Int, label: String)
        fun onCaptureFinished(dir: String, error: String?)
        fun onLinearityProgress(step: Int, total: Int)
        fun onLinearityDone(points: List<LinPoint>, fit: LinFit?, fullScale: Float, error: String?)
        fun onError(msg: String)
    }

    @Volatile var iso: Int = 100
    @Volatile var exposureNs: Long = 10_000_000L
    @Volatile var focusDiopters: Float = 0f
    @Volatile var display = DisplayOptions(DisplayMode.GRAY_LINEAR, 0f, true, 0.5f, 0.5f, 0.08f)

    private val manager = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var cameraId = ""
    private lateinit var characteristics: CameraCharacteristics
    private lateinit var sensor: SensorModel
    @Volatile private var closed = true

    private val pendingImages = LinkedHashMap<Long, Image>()
    private val pendingResults = LinkedHashMap<Long, TotalCaptureResult>()
    private val hist = IntArray(RawProcessing.HIST_BINS)

    // fps
    private var lastTs = 0L
    private var fpsEma = 0f

    // gravação
    private class CapturePlan(val label: String, val total: Int, val dir: String) {
        var requested = 0
        var finished = 0
        var error: String? = null
    }
    @Volatile private var plan: CapturePlan? = null
    private val saveExecutor = Executors.newSingleThreadExecutor()
    private val outstanding = AtomicInteger(0)

    private var lin: LinRun? = null

    // ---------------------------------------------------------------- abertura

    @SuppressLint("MissingPermission")
    fun start(id: String) {
        stop()
        closed = false
        cameraId = id
        val t = HandlerThread("raw-camera").also { it.start() }
        thread = t
        val h = Handler(t.looper)
        handler = h
        try {
            characteristics = manager.getCameraCharacteristics(id)
            sensor = SensorModel(characteristics)
            val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val sizes = map?.getOutputSizes(ImageFormat.RAW_SENSOR)
            if (sizes == null || sizes.isEmpty()) { cb.onError("Esta câmera não oferece RAW_SENSOR."); return }
            val size = sizes.maxByOrNull { it.width.toLong() * it.height }!!
            val r = ImageReader.newInstance(size.width, size.height, ImageFormat.RAW_SENSOR, 8)
            reader = r
            r.setOnImageAvailableListener({ ir ->
                val img = try { ir.acquireNextImage() } catch (e: IllegalStateException) { null }
                if (img != null) onImage(img)
            }, h)

            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) {
                    if (closed) { d.close(); return }
                    device = d
                    createSession(d, r, size)
                }
                override fun onDisconnected(d: CameraDevice) { d.close(); if (!closed) cb.onError("Câmera desconectada.") }
                override fun onError(d: CameraDevice, error: Int) { d.close(); if (!closed) cb.onError("Erro da câmera: $error") }
            }, h)
        } catch (e: Exception) {
            cb.onError("Falha ao abrir a câmera: ${e.message}")
        }
    }

    @Suppress("DEPRECATION")
    private fun createSession(d: CameraDevice, r: ImageReader, size: Size) {
        try {
            d.createCaptureSession(listOf(r.surface), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    if (closed) { s.close(); return }
                    session = s
                    val iso = characteristics.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
                    val exp = characteristics.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
                    cb.onReady(
                        CameraInfo(
                            cameraId, size.width, size.height, sensor.cfaName, sensor.whiteLevel,
                            iso?.lower ?: 100, iso?.upper ?: 100,
                            exp?.lower ?: 1_000_000L, exp?.upper ?: 100_000_000L,
                            characteristics.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f,
                            sensor.isBayer,
                        )
                    )
                    updateRepeating()
                }
                override fun onConfigureFailed(s: CameraCaptureSession) { cb.onError("Falha ao configurar a sessão RAW.") }
            }, handler)
        } catch (e: Exception) {
            cb.onError("Falha ao criar a sessão: ${e.message}")
        }
    }

    fun stop() {
        closed = true
        try { session?.stopRepeating() } catch (_: Exception) {}
        try { session?.close() } catch (_: Exception) {}
        try { device?.close() } catch (_: Exception) {}
        try { reader?.close() } catch (_: Exception) {}
        session = null; device = null; reader = null
        handler?.post {
            pendingImages.values.forEach { try { it.close() } catch (_: Exception) {} }
            pendingImages.clear(); pendingResults.clear()
        }
        thread?.quitSafely()
        thread = null; handler = null
        lin = null
    }

    // ---------------------------------------------------------------- request

    /** Escolhe o modo "desligado" se existir; senão o mais leve disponível; senão não mexe. */
    private fun pickOff(avail: IntArray?, vararg preferred: Int): Int? {
        if (avail == null) return null
        return preferred.firstOrNull { it in avail }
    }

    private fun buildRequest(): CaptureRequest? {
        val d = device ?: return null
        val r = reader ?: return null
        val c = characteristics
        val b = d.createCaptureRequest(CameraDevice.TEMPLATE_MANUAL)
        b.addTarget(r.surface)

        // 1) Tudo manual: nenhum algoritmo "automático" mexe na imagem.
        b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_OFF)
        b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
        b.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_OFF)
        b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
        b.set(CaptureRequest.SENSOR_SENSITIVITY, iso)
        b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, exposureNs)
        b.set(CaptureRequest.SENSOR_FRAME_DURATION, maxOf(exposureNs, 33_333_333L))
        if ((c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f) > 0f) {
            b.set(CaptureRequest.LENS_FOCUS_DISTANCE, focusDiopters)
        }

        // 2) Desliga o que o ISP faria (só pede o que o aparelho declara suportar).
        pickOff(c.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES),
            CameraMetadata.NOISE_REDUCTION_MODE_OFF, CameraMetadata.NOISE_REDUCTION_MODE_MINIMAL)
            ?.let { b.set(CaptureRequest.NOISE_REDUCTION_MODE, it) }
        pickOff(c.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES), CameraMetadata.EDGE_MODE_OFF)
            ?.let { b.set(CaptureRequest.EDGE_MODE, it) }
        pickOff(c.get(CameraCharacteristics.SHADING_AVAILABLE_MODES), CameraMetadata.SHADING_MODE_OFF)
            ?.let { b.set(CaptureRequest.SHADING_MODE, it) }
        pickOff(c.get(CameraCharacteristics.HOT_PIXEL_AVAILABLE_HOT_PIXEL_MODES), CameraMetadata.HOT_PIXEL_MODE_OFF)
            ?.let { b.set(CaptureRequest.HOT_PIXEL_MODE, it) }
        pickOff(c.get(CameraCharacteristics.DISTORTION_CORRECTION_AVAILABLE_MODES),
            CameraMetadata.DISTORTION_CORRECTION_MODE_OFF)
            ?.let { b.set(CaptureRequest.DISTORTION_CORRECTION_MODE, it) }
        pickOff(c.get(CameraCharacteristics.COLOR_CORRECTION_AVAILABLE_ABERRATION_MODES),
            CameraMetadata.COLOR_CORRECTION_ABERRATION_MODE_OFF)
            ?.let { b.set(CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE, it) }
        pickOff(c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION),
            CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF)
            ?.let { b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, it) }
        b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
        b.set(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE, CameraMetadata.STATISTICS_LENS_SHADING_MAP_MODE_ON)
        return b.build()
    }

    fun updateRepeating() {
        val s = session ?: return
        val h = handler ?: return
        try {
            val req = buildRequest() ?: return
            s.setRepeatingRequest(req, captureCallback, h)
        } catch (e: Exception) {
            if (!closed) cb.onError("Falha ao atualizar a captura: ${e.message}")
        }
    }

    private val captureCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, req: CaptureRequest, res: TotalCaptureResult) {
            val ts = res.get(CaptureResult.SENSOR_TIMESTAMP) ?: return
            val img = pendingImages.remove(ts)
            if (img != null) handleFrame(img, res)
            else { pendingResults[ts] = res; trimPending() }
        }
    }

    private fun onImage(img: Image) {
        val ts = img.timestamp
        val res = pendingResults.remove(ts)
        if (res != null) handleFrame(img, res) else { pendingImages[ts] = img; trimPending() }
    }

    private fun trimPending() {
        while (pendingImages.size > 4) {
            val k = pendingImages.keys.first()
            try { pendingImages.remove(k)?.close() } catch (_: Exception) {}
        }
        while (pendingResults.size > 8) pendingResults.remove(pendingResults.keys.first())
    }

    // ---------------------------------------------------------------- quadro

    private fun handleFrame(img: Image, res: TotalCaptureResult) {
        try {
            if (closed) return
            val plane = img.planes[0]
            val buf = plane.buffer.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            val l = sensor.layout(img.width, img.height, plane.rowStride / 2, res)
            val d = display
            val expNs = res.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: exposureNs
            val isoNow = res.get(CaptureResult.SENSOR_SENSITIVITY) ?: iso

            val roiR = RawProcessing.roiRect(l, d.roiCx, d.roiCy, d.roiFrac)
            val roi = RawProcessing.roiStats(buf, l, roiR)

            val mosaic = d.mode == DisplayMode.MOSAIC
            val pv = if (mosaic) {
                RawProcessing.renderMosaic(buf, l, (roiR[0] + roiR[2]) / 2, (roiR[1] + roiR[3]) / 2, d.evGain)
                    .also { hist.fill(0) }
            } else RawProcessing.renderPreview(buf, l, d.mode, d.evGain, d.zebra, hist)
            if (mosaic) {
                // histograma também no modo mosaico: reutiliza a ROI inteira via preview "cinza"
                RawProcessing.renderPreview(buf, l, DisplayMode.GRAY_LINEAR, 0f, false, hist)
            }
            val bmp = Bitmap.createBitmap(pv.pixels, pv.width, pv.height, Bitmap.Config.ARGB_8888)

            val ts = img.timestamp
            if (lastTs != 0L) {
                val inst = 1e9f / (ts - lastTs).coerceAtLeast(1)
                fpsEma = if (fpsEma == 0f) inst else fpsEma * 0.8f + inst * 0.2f
            }
            lastTs = ts
            val modes = DeviceReport.reportedModes(res)
            cb.onFrame(FrameData(bmp, hist.copyOf(), roi, l.fullScale, expNs, isoNow, fpsEma, modes, mosaic, roiR))

            maybeSave(plane, img, res, l, roi, modes)
            lin?.onFrame(expNs, roi, l.fullScale)
        } catch (e: Exception) {
            if (!closed) cb.onError("Erro ao processar quadro: ${e.message}")
        } finally {
            try { img.close() } catch (_: Exception) {}
        }
    }

    // ---------------------------------------------------------------- gravação

    fun startCapture(label: String, count: Int) {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        plan = CapturePlan(label, count, "${stamp}_$label")
        cb.onCaptureProgress(0, count, label)
    }

    private fun maybeSave(
        plane: Image.Plane, img: Image, res: TotalCaptureResult, l: RawLayout, roi: RoiStats, modes: String,
    ) {
        val p = plan ?: return
        if (p.requested >= p.total || outstanding.get() >= 3) return
        val idx = p.requested++
        val w = img.width
        val h = img.height
        // Copia as linhas sem o preenchimento (stride) para um array compacto de 16 bits.
        val src = plane.buffer
        val tight = ByteArray(w * h * 2)
        val rowBytes = w * 2
        for (y in 0 until h) {
            src.position(y * plane.rowStride)
            src.get(tight, y * rowBytes, rowBytes)
        }
        val isoReq = iso
        val expReq = exposureNs
        val focReq = focusDiopters
        val camId = cameraId
        val chars = characteristics
        outstanding.incrementAndGet()
        saveExecutor.execute {
            try {
                val json = Storage.frameJson(ctx, camId, chars, res, p.label, idx, l, roi, isoReq, expReq, focReq, modes)
                Storage.saveFrame(ctx, p.dir, "${p.label}_%03d".format(idx), chars, res, Size(w, h), tight, json)
            } catch (e: Exception) {
                if (p.error == null) p.error = e.message ?: e.toString()
            } finally {
                outstanding.decrementAndGet()
                val done = synchronized(p) { ++p.finished }
                cb.onCaptureProgress(done, p.total, p.label)
                if (done >= p.total) {
                    if (plan === p) plan = null
                    cb.onCaptureFinished("Download/LuminanceRAW/${p.dir}", p.error)
                }
            }
        }
    }

    // ---------------------------------------------------------------- teste de linearidade

    /** Varre tempos de exposição que dobram e mede a média da ROI em cada um. */
    fun startLinearity(exposures: LongArray, framesPer: Int = 6) {
        val run = LinRun(exposures, framesPer)
        handler?.post { lin = run; run.begin() }
    }

    private inner class LinRun(val exposures: LongArray, val framesPer: Int) {
        private var idx = 0
        private var settle = 0
        private val acc = ArrayList<RoiStats>()
        private val points = ArrayList<LinPoint>()
        private val origExp = exposureNs
        private val started = SystemClock.elapsedRealtime()

        fun begin() {
            exposureNs = exposures[0]
            updateRepeating()
            cb.onLinearityProgress(0, exposures.size)
        }

        fun onFrame(expActual: Long, roi: RoiStats, fullScale: Float) {
            if (SystemClock.elapsedRealtime() - started > 90_000) { finish(fullScale, "Tempo esgotado."); return }
            val target = exposures[idx]
            if (abs(expActual - target) > target * 0.02) return      // ainda é um quadro com a exposição antiga
            if (settle++ < 3) return                                    // descarta quadros de acomodação
            acc.add(roi)
            if (acc.size < framesPer) return
            val mean = acc.map { it.meanG }.average()
            val std = acc.map { it.stdG }.average()
            val sat = acc.maxOf { it.satFrac }
            points.add(LinPoint(expActual / 1e9, mean, std, sat, Linearity.isUsable(mean, sat, fullScale.toDouble())))
            acc.clear(); settle = 0; idx++
            if (idx >= exposures.size) { finish(fullScale, null); return }
            exposureNs = exposures[idx]
            updateRepeating()
            cb.onLinearityProgress(idx, exposures.size)
        }

        private fun finish(fullScale: Float, error: String?) {
            lin = null
            exposureNs = origExp
            updateRepeating()
            cb.onLinearityDone(points.toList(), Linearity.fit(points), fullScale, error)
        }
    }
}
