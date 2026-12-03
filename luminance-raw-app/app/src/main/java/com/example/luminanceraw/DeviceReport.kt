package com.example.luminanceraw

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureResult
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ln

/** Diagnóstico: o que este celular realmente oferece para medição com RAW. */
object DeviceReport {

    private const val CAP_RAW = CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW
    private const val CAP_MANUAL = CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR
    private const val CAP_LOGICAL = CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA

    private fun caps(c: CameraCharacteristics) = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()

    fun hasRawAndManual(c: CameraCharacteristics): Boolean {
        val cp = caps(c)
        return c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK &&
            CAP_RAW in cp && CAP_MANUAL in cp
    }

    /** Câmeras traseiras com RAW + controle manual. Câmeras "lógicas" (multi-lente) vão por último. */
    fun candidates(ctx: Context): List<Pair<String, String>> {
        val m = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val list = m.cameraIdList.mapNotNull { id ->
            val c = m.getCameraCharacteristics(id)
            if (!hasRawAndManual(c)) return@mapNotNull null
            val f = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
            val logical = CAP_LOGICAL in caps(c)
            val label = "Câmera $id · f=${f?.let { "%.1f".format(it) } ?: "?"} mm" + if (logical) " (multi-lente)" else ""
            Triple(id, label, logical)
        }
        return list.sortedBy { it.third }.map { it.first to it.second }
    }

    private fun modeName(v: Int?, names: Map<Int, String>) = if (v == null) "?" else names[v] ?: v.toString()
    private val onOff = mapOf(0 to "DESLIGADO", 1 to "RÁPIDO", 2 to "ALTA QUALIDADE", 3 to "MÍNIMO", 4 to "ZERO-SHUTTER-LAG")

    fun reportedModes(r: CaptureResult): String =
        "ruído=${modeName(r.get(CaptureResult.NOISE_REDUCTION_MODE), onOff)}, " +
            "nitidez=${modeName(r.get(CaptureResult.EDGE_MODE), onOff)}, " +
            "sombreamento=${modeName(r.get(CaptureResult.SHADING_MODE), onOff)}, " +
            "pixel quente=${modeName(r.get(CaptureResult.HOT_PIXEL_MODE), onOff)}, " +
            "distorção=${modeName(r.get(CaptureResult.DISTORTION_CORRECTION_MODE), onOff)}"

    private fun hwLevel(c: CameraCharacteristics) = when (c.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)) {
        0 -> "LIMITED"; 1 -> "FULL"; 2 -> "LEGACY"; 3 -> "LEVEL_3"; 4 -> "EXTERNAL"; else -> "?"
    }

    private fun has(arr: IntArray?, v: Int) = arr != null && v in arr

    /** Texto completo, para a tela de diagnóstico. */
    fun fullReport(ctx: Context): String {
        val m = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val sb = StringBuilder()
        sb.append("Aparelho: ${Build.MANUFACTURER} ${Build.MODEL}  (Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT})\n\n")
        for (id in m.cameraIdList) {
            val c = m.getCameraCharacteristics(id)
            val back = c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            val cp = caps(c)
            val ok = hasRawAndManual(c)
            sb.append("━━ Câmera $id (${if (back) "traseira" else "frontal/externa"}) ━━\n")
            sb.append("Nível de hardware: ${hwLevel(c)}\n")
            sb.append("RAW: ${if (CAP_RAW in cp) "SIM ✓" else "NÃO ✗"}   Controle manual do sensor: ${if (CAP_MANUAL in cp) "SIM ✓" else "NÃO ✗"}\n")
            if (!ok) {
                sb.append("→ Não utilizável por este app (precisa ser traseira, com RAW e controle manual).\n\n")
                continue
            }
            val sm = SensorModel(c)
            val bits = (ln(sm.whiteLevel + 1.0) / ln(2.0))
            val iso = c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
            val exp = c.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
            val pix = c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
            val phys = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
            sb.append("Mosaico de cores (CFA): ${sm.cfaName}\n")
            sb.append("Nível de branco: ${sm.whiteLevel} DN  (~${"%.1f".format(bits)} bits úteis)\n")
            sb.append("Nível de preto estático (2x2): ${sm.staticBlack.joinToString(" ") { "%.0f".format(it) }}\n")
            if (pix != null) sb.append("Pixels do sensor: ${pix.width} × ${pix.height}\n")
            if (phys != null && pix != null) {
                val pitch = phys.width / pix.width * 1000.0
                sb.append("Tamanho físico: ${"%.2f".format(phys.width)} × ${"%.2f".format(phys.height)} mm → pixel de ~${"%.2f".format(pitch)} µm\n")
            }
            if (iso != null) sb.append("ISO: ${iso.lower} a ${iso.upper}\n")
            if (exp != null) sb.append("Exposição: ${"%.3f".format(exp.lower / 1e6)} ms a ${"%.1f".format(exp.upper / 1e6)} ms\n")
            val ap = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)
            sb.append("Abertura (f/): ${ap?.joinToString(", ") { "%.2f".format(it) } ?: "?"}  ${if (ap != null && ap.size == 1) "(fixa — bom para medição)" else ""}\n")
            val mf = c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
            sb.append("Foco: ${if (mf > 0f) "manual até ${"%.1f".format(100f / mf)} cm" else "foco fixo"}\n")
            sb.append("Câmera lógica (multi-lente): ${if (CAP_LOGICAL in cp) "SIM (o sistema pode trocar de lente)" else "não"}\n")
            sb.append("\nProcessamentos que o app consegue DESLIGAR neste aparelho:\n")
            fun line(name: String, avail: IntArray?, off: Int) =
                sb.append("  ${if (has(avail, off)) "✓" else "✗"} $name\n")
            line("Redução de ruído", c.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES), 0)
            line("Nitidez (realce de bordas)", c.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES), 0)
            line("Correção de sombreamento da lente", c.get(CameraCharacteristics.SHADING_AVAILABLE_MODES), 0)
            line("Correção de pixels quentes", c.get(CameraCharacteristics.HOT_PIXEL_AVAILABLE_HOT_PIXEL_MODES), 0)
            line("Correção de distorção", c.get(CameraCharacteristics.DISTORTION_CORRECTION_AVAILABLE_MODES), 0)
            line("Estabilização óptica (OIS)", c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION), 0)
            sb.append("\n")
        }
        sb.append(
            "IMPORTANTE: ✓ significa que o app PEDIU o modo desligado e o celular aceitou. " +
                "Não prova que o sensor entrega dado 100% cru: alguns fabricantes aplicam correções " +
                "dentro do próprio sensor. Por isso use o Teste de linearidade e os dark frames.\n"
        )
        return sb.toString()
    }

    /** Resumo estático da câmera para dentro de cada JSON salvo. */
    fun staticJson(c: CameraCharacteristics): JSONObject {
        val o = JSONObject()
        val sm = SensorModel(c)
        o.put("hardware_level", hwLevel(c))
        o.put("cfa", sm.cfaName)
        o.put("white_level", sm.whiteLevel)
        o.put("black_level_static_2x2", JSONArray(sm.staticBlack.map { it.toDouble() }))
        c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)?.let {
            o.put("pixel_array", JSONArray(listOf(it.width, it.height)))
        }
        c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.let {
            o.put("physical_size_mm", JSONArray(listOf(it.width.toDouble(), it.height.toDouble())))
        }
        c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)?.let {
            o.put("iso_range", JSONArray(listOf(it.lower, it.upper)))
        }
        c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.let {
            o.put("apertures", JSONArray(it.map { v -> v.toDouble() }))
        }
        return o
    }
}
