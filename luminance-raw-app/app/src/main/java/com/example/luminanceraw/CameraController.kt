package com.example.luminanceraw

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.*
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/** Parâmetros fixos de uma sessão de medição. Tudo manual, nada de auto. */
data class ManualParams(
    val iso: Int,
    val exposureNs: Long,
    val focusDiopters: Float,   // 0f = infinito
)

/** Um frame RAW com o resultado da captura (necessário para o DngCreator). */
class RawFrame(val image: Image, val result: TotalCaptureResult)

class CameraController(private val context: Context) {

    private val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val thread = HandlerThread("camera2").apply { start() }
    private val handler = Handler(thread.looper)

    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null

    lateinit var characteristics: CameraCharacteristics
        private set

    /**
     * Escolhe uma câmera traseira com RAW + MANUAL_SENSOR.
     * Prefere IDs físicos (evita a câmera "lógica" que troca de módulo sozinha).
     */
    fun findRawCameraId(): String {
        val candidates = manager.cameraIdList.filter { id ->
            val c = manager.getCameraCharacteristics(id)
            val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
            c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK &&
                CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW in caps &&
                CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in caps
        }
        require(candidates.isNotEmpty()) { "Nenhuma câmera traseira com RAW + MANUAL_SENSOR" }
        return candidates.first()
    }

    @SuppressLint("MissingPermission")
    suspend fun open(cameraId: String) {
        characteristics = manager.getCameraCharacteristics(cameraId)

        val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
        val size = map.getOutputSizes(ImageFormat.RAW_SENSOR).maxByOrNull { it.width * it.height }!!
        // maxImages > 1 para permitir rajada.
        reader = ImageReader.newInstance(size.width, size.height, ImageFormat.RAW_SENSOR, 8)

        device = suspendCancellableCoroutine { cont ->
            manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) = cont.resume(d)
                override fun onDisconnected(d: CameraDevice) { d.close() }
                override fun onError(d: CameraDevice, e: Int) {
                    d.close(); cont.resumeWithException(RuntimeException("Camera error $e"))
                }
            }, handler)
        }

        session = suspendCancellableCoroutine { cont ->
            @Suppress("DEPRECATION")
            device!!.createCaptureSession(
                listOf(reader!!.surface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) = cont.resume(s)
                    override fun onConfigureFailed(s: CameraCaptureSession) =
                        cont.resumeWithException(RuntimeException("Falha ao configurar sessão"))
                },
                handler
            )
        }
    }

    /** Request com TODO o processamento do ISP desligado. */
    private fun buildRequest(p: ManualParams): CaptureRequest {
        val b = device!!.createCaptureRequest(CameraDevice.TEMPLATE_MANUAL)
        b.addTarget(reader!!.surface)

        b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_OFF)
        b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
        b.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_OFF)
        b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)

        b.set(CaptureRequest.SENSOR_SENSITIVITY, p.iso)
        b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, p.exposureNs)
        b.set(CaptureRequest.SENSOR_FRAME_DURATION, maxOf(p.exposureNs, 33_000_000L))
        b.set(CaptureRequest.LENS_FOCUS_DISTANCE, p.focusDiopters)

        // Sem estabilização: a lente não pode se mexer entre frames.
        b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
            CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF)
        b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
            CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF)

        // Nada de nitidez, redução de ruído, correção de distorção, tone map.
        b.set(CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_OFF)
        b.set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_OFF)
        b.set(CaptureRequest.DISTORTION_CORRECTION_MODE,
            CameraMetadata.DISTORTION_CORRECTION_MODE_OFF)
        b.set(CaptureRequest.TONEMAP_MODE, CameraMetadata.TONEMAP_MODE_FAST)
        b.set(CaptureRequest.HOT_PIXEL_MODE, CameraMetadata.HOT_PIXEL_MODE_OFF)

        // Lens shading: OFF no RAW = dado mais cru. Corrigimos depois com flat-field próprio.
        b.set(CaptureRequest.SHADING_MODE, CameraMetadata.SHADING_MODE_OFF)
        // Pede o mapa de shading nos metadados, caso o aparelho o forneça.
        b.set(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE,
            CameraMetadata.STATISTICS_LENS_SHADING_MAP_MODE_ON)
        return b.build()
    }

    /**
     * Captura [count] frames RAW com os mesmos parâmetros.
     * O chamador é responsável por salvar e fechar cada Image.
     */
    suspend fun captureBurst(p: ManualParams, count: Int): List<RawFrame> {
        val req = buildRequest(p)
        val frames = mutableListOf<RawFrame>()
        val results = mutableListOf<TotalCaptureResult>()
        val r = reader!!

        return suspendCancellableCoroutine { cont ->
            fun tryFinish() {
                if (frames.size == count && results.size == count && cont.isActive) {
                    cont.resume(frames.toList())
                }
            }
            r.setOnImageAvailableListener({ ir ->
                val img = ir.acquireNextImage() ?: return@setOnImageAvailableListener
                // Casa imagem com resultado pela ordem de chegada (mesma ordem de disparo).
                val idx = frames.size
                if (idx < results.size) {
                    frames += RawFrame(img, results[idx]); tryFinish()
                } else {
                    // resultado ainda não chegou; guarda placeholder via fila simples
                    pendingImages += img
                }
            }, handler)

            val cb = object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    s: CameraCaptureSession, rq: CaptureRequest, res: TotalCaptureResult
                ) {
                    results += res
                    if (pendingImages.isNotEmpty()) {
                        frames += RawFrame(pendingImages.removeAt(0), res)
                    }
                    tryFinish()
                }
            }
            session!!.captureBurst(List(count) { req }, cb, handler)
        }
    }

    private val pendingImages = mutableListOf<Image>()

    fun close() {
        session?.close(); device?.close(); reader?.close(); thread.quitSafely()
    }
}
