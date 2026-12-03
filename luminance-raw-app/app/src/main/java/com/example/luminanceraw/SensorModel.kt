package com.example.luminanceraw

import android.graphics.Rect
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureResult

/** Lê das características da câmera tudo que é preciso para interpretar os números do RAW. */
class SensorModel(val c: CameraCharacteristics) {

    val cfa: Int = c.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT) ?: -1
    val whiteLevel: Int = c.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL) ?: 1023
    val isBayer: Boolean get() = cfa in 0..3

    /** Cor de cada posição do bloco 2x2: 0 = R, 1 = G, 2 = B (posição = (y&1)*2 + (x&1)). */
    val posColor: IntArray = when (cfa) {
        CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGGB -> intArrayOf(0, 1, 1, 2)
        CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GRBG -> intArrayOf(1, 0, 2, 1)
        CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GBRG -> intArrayOf(1, 2, 0, 1)
        CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_BGGR -> intArrayOf(2, 1, 1, 0)
        else -> intArrayOf(1, 1, 1, 1)   // sensor não-Bayer: trata tudo como "verde"/luminância
    }

    val cfaName: String = when (cfa) {
        0 -> "RGGB"; 1 -> "GRBG"; 2 -> "GBRG"; 3 -> "BGGR"; 4 -> "RGB (3 camadas)"; 5 -> "monocromático/NIR"
        else -> "desconhecido"
    }

    /** Nível de preto estático, por posição no bloco 2x2. */
    val staticBlack: FloatArray = FloatArray(4).also { out ->
        val bl = c.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)
        for (y in 0..1) for (x in 0..1) {
            out[y * 2 + x] = bl?.getOffsetForIndex(x, y)?.toFloat() ?: 0f
        }
    }

    val activeRect: Rect = c.get(CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE)
        ?: c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        ?: Rect(0, 0, 0, 0)

    /** Usa o preto dinâmico do quadro (se o aparelho informar) ou o estático. */
    fun blackFor(r: CaptureResult): FloatArray {
        val dyn = r.get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL)
        return if (dyn != null && dyn.size >= 4) floatArrayOf(dyn[0], dyn[1], dyn[2], dyn[3]) else staticBlack
    }

    fun whiteFor(r: CaptureResult): Int = r.get(CaptureResult.SENSOR_DYNAMIC_WHITE_LEVEL) ?: whiteLevel

    fun layout(width: Int, height: Int, rowStrideShorts: Int, r: CaptureResult): RawLayout {
        val rect = if (activeRect.width() > 0 && activeRect.right <= width && activeRect.bottom <= height)
            activeRect else Rect(0, 0, width, height)
        return RawLayout(
            width, height, rowStrideShorts,
            rect.left, rect.top, rect.right, rect.bottom,
            posColor, blackFor(r), whiteFor(r),
        )
    }
}
