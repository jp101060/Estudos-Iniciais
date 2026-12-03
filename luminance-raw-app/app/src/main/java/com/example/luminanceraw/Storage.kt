package com.example.luminanceraw

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.DngCreator
import android.hardware.camera2.TotalCaptureResult
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Size
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStream
import java.nio.ByteBuffer

/**
 * Salva arquivos em Download/LuminanceRAW/<sessão>/ usando o MediaStore.
 * No Android 10+ isso não exige nenhuma permissão de armazenamento, e os arquivos
 * aparecem direto no app "Arquivos" do celular.
 */
object Storage {

    fun write(ctx: Context, relDir: String, name: String, mime: String, block: (OutputStream) -> Unit) {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/LuminanceRAW/$relDir")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = ctx.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Não foi possível criar $name em Download/")
        try {
            val out = resolver.openOutputStream(uri) ?: throw IllegalStateException("Sem saída para $name")
            out.use(block)
            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    fun writeText(ctx: Context, relDir: String, name: String, text: String, mime: String = "text/plain") =
        write(ctx, relDir, name, mime) { it.write(text.toByteArray(Charsets.UTF_8)) }

    /** Grava o DNG (pixels 16 bits justificados, sem nenhum processamento) e o JSON com os metadados. */
    fun saveFrame(
        ctx: Context, relDir: String, baseName: String,
        characteristics: CameraCharacteristics, result: TotalCaptureResult,
        size: Size, pixels: ByteArray, json: JSONObject,
    ) {
        write(ctx, relDir, "$baseName.dng", "image/x-adobe-dng") { out ->
            DngCreator(characteristics, result).use { it.writeByteBuffer(out, size, ByteBuffer.wrap(pixels), 0L) }
        }
        writeText(ctx, relDir, "$baseName.json", json.toString(2), "application/json")
    }

    /** O Android não expõe a temperatura do sensor; a bateria serve de termômetro grosseiro do aparelho. */
    fun batteryTempC(ctx: Context): Double? {
        val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val t = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        return if (t == Int.MIN_VALUE) null else t / 10.0
    }

    fun frameJson(
        ctx: Context, cameraId: String, c: CameraCharacteristics, r: TotalCaptureResult,
        label: String, index: Int, layout: RawLayout, roi: RoiStats, requestedIso: Int,
        requestedExpNs: Long, requestedFocus: Float, appliedModes: String,
    ): JSONObject {
        val o = JSONObject()
        o.put("app", "Luminância RAW 1.0")
        o.put("label", label)
        o.put("frame_index", index)
        o.put("camera_id", cameraId)
        o.put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
        o.put("android_sdk", Build.VERSION.SDK_INT)
        o.put("battery_temp_c_proxy", batteryTempC(ctx) ?: JSONObject.NULL)

        o.put("requested_iso", requestedIso)
        o.put("requested_exposure_ns", requestedExpNs)
        o.put("requested_focus_diopters", requestedFocus.toDouble())
        o.put("result_iso", r.get(CaptureResult.SENSOR_SENSITIVITY) ?: JSONObject.NULL)
        o.put("result_exposure_ns", r.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: JSONObject.NULL)
        o.put("result_frame_duration_ns", r.get(CaptureResult.SENSOR_FRAME_DURATION) ?: JSONObject.NULL)
        o.put("result_timestamp_ns", r.get(CaptureResult.SENSOR_TIMESTAMP) ?: JSONObject.NULL)
        o.put("result_focus_diopters", r.get(CaptureResult.LENS_FOCUS_DISTANCE)?.toDouble() ?: JSONObject.NULL)
        o.put("result_aperture", r.get(CaptureResult.LENS_APERTURE)?.toDouble() ?: JSONObject.NULL)
        o.put("result_focal_length_mm", r.get(CaptureResult.LENS_FOCAL_LENGTH)?.toDouble() ?: JSONObject.NULL)
        o.put("rolling_shutter_skew_ns", r.get(CaptureResult.SENSOR_ROLLING_SHUTTER_SKEW) ?: JSONObject.NULL)
        o.put("modes_reported_by_camera", appliedModes)

        o.put("width", layout.width)
        o.put("height", layout.height)
        o.put("row_stride_shorts", layout.rowStrideShorts)
        o.put("active_area", JSONArray(listOf(layout.activeLeft, layout.activeTop, layout.activeRight, layout.activeBottom)))
        o.put("white_level", layout.white)
        o.put("black_level_by_position_2x2", JSONArray(layout.black.map { it.toDouble() }))
        o.put("position_color_2x2_0R_1G_2B", JSONArray(layout.posColor.toList()))
        o.put("full_scale_dn", layout.fullScale.toDouble())

        val np = r.get(CaptureResult.SENSOR_NOISE_PROFILE)
        if (np != null) {
            // Modelo de ruído do fabricante: variância = S * sinal + O, por canal
            o.put("noise_profile_S_O", JSONArray(np.map { JSONArray(listOf(it.first, it.second)) }))
        }
        val neutral = r.get(CaptureResult.SENSOR_NEUTRAL_COLOR_POINT)
        if (neutral != null) o.put("neutral_color_point", JSONArray(neutral.map { it.numerator.toDouble() / it.denominator }))

        val roiJ = JSONObject()
        roiJ.put("pixels", roi.n)
        roiJ.put("mean_R_dn", roi.meanR)
        roiJ.put("mean_G_dn", roi.meanG)
        roiJ.put("mean_B_dn", roi.meanB)
        roiJ.put("std_G_dn", roi.stdG)
        roiJ.put("saturated_fraction", roi.satFrac)
        roiJ.put("black_clipped_fraction", roi.clipFrac)
        o.put("roi_at_capture", roiJ)

        o.put("camera", DeviceReport.staticJson(c))
        return o
    }
}
