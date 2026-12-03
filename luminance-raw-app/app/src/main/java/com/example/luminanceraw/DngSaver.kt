package com.example.luminanceraw

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.DngCreator
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/**
 * Salva cada RawFrame como .dng e escreve um .json ao lado com os metadados
 * necessários para o processamento linear (black level, white level, CFA, etc.).
 */
object DngSaver {

    fun save(
        dir: File,
        baseName: String,
        frame: RawFrame,
        characteristics: CameraCharacteristics,
        params: ManualParams,
        label: String,                 // "scene", "dark" ou "flat"
    ) {
        dir.mkdirs()
        val dng = File(dir, "$baseName.dng")
        FileOutputStream(dng).use { out ->
            DngCreator(characteristics, frame.result).use { creator ->
                creator.writeImage(out, frame.image)
            }
        }
        File(dir, "$baseName.json").writeText(
            metadata(characteristics, frame.result, params, label).toString(2)
        )
        frame.image.close()
    }

    private fun metadata(
        c: CameraCharacteristics,
        r: CaptureResult,
        p: ManualParams,
        label: String,
    ): JSONObject {
        val o = JSONObject()
        o.put("label", label)
        o.put("requested_iso", p.iso)
        o.put("requested_exposure_ns", p.exposureNs)
        o.put("requested_focus_diopters", p.focusDiopters)

        // O que o sensor realmente usou
        o.put("result_iso", r.get(CaptureResult.SENSOR_SENSITIVITY))
        o.put("result_exposure_ns", r.get(CaptureResult.SENSOR_EXPOSURE_TIME))
        o.put("timestamp_ns", r.get(CaptureResult.SENSOR_TIMESTAMP))
        o.put("focus_distance", r.get(CaptureResult.LENS_FOCUS_DISTANCE))
        o.put("aperture", r.get(CaptureResult.LENS_APERTURE))
        o.put("focal_length", r.get(CaptureResult.LENS_FOCAL_LENGTH))
        // Temperatura do sensor (nem todo aparelho informa)
        o.put("sensor_temperature_c", r.get(CaptureResult.SENSOR_TEMPERATURE))

        // Dados do sensor
        o.put("white_level", c.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL))
        o.put("color_filter_arrangement",
            c.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT))
        val bl = r.get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL)
        if (bl != null) o.put("dynamic_black_level", JSONArray(bl.toList()))
        val blStatic = c.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)
        if (blStatic != null) {
            val arr = IntArray(4)
            blStatic.copyTo(arr, 0)
            o.put("black_level_pattern", JSONArray(arr.toList()))
        }
        val dynWhite = r.get(CaptureResult.SENSOR_DYNAMIC_WHITE_LEVEL)
        if (dynWhite != null) o.put("dynamic_white_level", dynWhite)
        return o
    }
}
