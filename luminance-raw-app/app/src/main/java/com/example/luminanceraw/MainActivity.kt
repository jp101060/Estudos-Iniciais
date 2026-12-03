package com.example.luminanceraw

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow

class MainActivity : Activity(), RawCamera.Callbacks {

    private lateinit var camera: RawCamera
    private lateinit var rawView: RawView
    private lateinit var histView: HistogramView
    private lateinit var statusTv: TextView
    private lateinit var statsTv: TextView
    private lateinit var modeBtn: Button
    private lateinit var isoTv: TextView
    private lateinit var expTv: TextView
    private lateinit var focusTv: TextView
    private lateinit var evTv: TextView
    private lateinit var roiTv: TextView
    private lateinit var isoBar: SeekBar
    private lateinit var expBar: SeekBar
    private lateinit var focusBar: SeekBar
    private lateinit var framesSpinner: Spinner
    private lateinit var camSpinner: Spinner
    private lateinit var zebraSw: Switch
    private lateinit var progressTv: TextView

    private var info: CameraInfo? = null
    private var last: FrameData? = null
    private var candidates: List<Pair<String, String>> = emptyList()
    private var mode = DisplayMode.GRAY_LINEAR
    private var evGain = 0f
    private var roiFrac = 0.08f
    private var busy = false          // gravando ou testando linearidade
    private var liveExpMaxNs = 100_000_000L

    private val prefs by lazy { getSharedPreferences("rawlux", MODE_PRIVATE) }
    private var kFactor: Float
        get() = prefs.getFloat("K", 0f)
        set(v) { prefs.edit().putFloat("K", v).apply() }

    // ------------------------------------------------------------------ construção da tela

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun text(s: String, sp: Float = 14f, mono: Boolean = false, bold: Boolean = false): TextView =
        TextView(this).apply {
            this.text = s
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            setTextColor(Color.rgb(30, 30, 30))
            if (mono) typeface = Typeface.MONOSPACE
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun btn(s: String, onClick: () -> Unit) = Button(this).apply {
        text = s; isAllCaps = false; setOnClickListener { onClick() }
    }

    private fun seek(onChange: (Int) -> Unit) = SeekBar(this).apply {
        max = 1000
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) { if (fromUser) onChange(p) }
            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) {}
        })
    }

    private fun lp(top: Int = 0) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(top) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        camera = RawCamera(applicationContext, this)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(10), dp(12), dp(24)) }
        val scroll = ScrollView(this).apply { addView(root); setBackgroundColor(Color.WHITE) }
        setContentView(scroll)

        root.addView(text("Luminância RAW", 22f, bold = true))
        statusTv = text("Iniciando…", 11f, mono = true)
        root.addView(statusTv, lp(2))

        rawView = RawView(this).apply {
            onRoiMoved = { cx, cy ->
                camera.display = DisplayOptions(mode, evGain, zebraSw.isChecked, cx, cy, roiFrac)
            }
        }
        root.addView(rawView, lp(8))

        statsTv = text("—", 12f, mono = true)
        root.addView(statsTv, lp(6))
        histView = HistogramView(this)
        root.addView(histView, lp(6))

        // --- exibição
        root.addView(text("Exibição (não altera os dados medidos)", 15f, bold = true), lp(14))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        modeBtn = btn(mode.label) {
            mode = mode.next(); modeBtn.text = mode.label; pushDisplay()
        }
        row.addView(modeBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        zebraSw = Switch(this).apply { text = "Zebra "; isChecked = true; setOnCheckedChangeListener { _, _ -> pushDisplay() } }
        row.addView(zebraSw)
        root.addView(row, lp(2))
        evTv = text("Brilho de exibição: +0,0 EV", 13f)
        root.addView(evTv, lp(4))
        root.addView(seek { p -> evGain = p / 1000f * 8f; pushDisplay() }, lp())
        roiTv = text("", 13f)
        root.addView(roiTv, lp(4))
        root.addView(seek { p -> roiFrac = 0.02f + p / 1000f * 0.28f; pushDisplay() }.apply { progress = ((0.08f - 0.02f) / 0.28f * 1000).toInt() }, lp())

        // --- sensor
        root.addView(text("Sensor (tudo manual)", 15f, bold = true), lp(14))
        camSpinner = Spinner(this)
        root.addView(camSpinner, lp())
        isoTv = text("ISO", 13f); root.addView(isoTv, lp(4))
        isoBar = seek { p -> pushSensor(isoP = p) }; root.addView(isoBar, lp())
        expTv = text("Exposição", 13f); root.addView(expTv, lp(4))
        expBar = seek { p -> pushSensor(expP = p) }; root.addView(expBar, lp())
        focusTv = text("Foco", 13f); root.addView(focusTv, lp(4))
        focusBar = seek { p -> pushSensor(focP = p) }; root.addView(focusBar, lp())

        // --- gravação
        root.addView(text("Gravar RAW (DNG + JSON)", 15f, bold = true), lp(14))
        val fr = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
        fr.addView(text("Quadros por gravação: ", 13f))
        framesSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, listOf("1", "4", "8", "16"))
            setSelection(2)
        }
        fr.addView(framesSpinner)
        root.addView(fr, lp(2))
        val cap = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        cap.addView(btn("Cena") { askCapture("scene", "Mantenha o celular imóvel e a cena estável durante a gravação.") }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        cap.addView(btn("Dark") { askCapture("dark", "Tampe a lente por completo com algo opaco (tampa, fita preta grossa). Use o MESMO ISO e a MESMA exposição da cena. Serve para medir o ruído do próprio sensor no escuro.") }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        cap.addView(btn("Flat") { askCapture("flat", "Aponte para uma superfície uniforme e iluminada por igual (papel branco difuso, tela de luz), sem foco nítido. Ajuste a exposição para o histograma ficar no meio, sem saturar. Serve para medir a vinheta/sombreamento da lente.") }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(cap, lp())
        progressTv = text("", 12f); root.addView(progressTv, lp(2))

        // --- ferramentas
        root.addView(text("Ferramentas", 15f, bold = true), lp(14))
        root.addView(btn("Teste de linearidade (automático)") { askLinearity() }, lp())
        root.addView(btn("Calibrar luminância absoluta (K)") { askCalibrate() }, lp())
        root.addView(btn("Diagnóstico deste celular") { startActivity(Intent(this, DiagnosticsActivity::class.java)) }, lp())
        root.addView(btn("Como funciona (a ciência, para leigos)") { startActivity(Intent(this, HelpActivity::class.java)) }, lp())
        root.addView(text("Arquivos gravados em: Download/LuminanceRAW/", 11f), lp(10))

        candidates = DeviceReport.candidates(this)
        if (candidates.isEmpty()) {
            statusTv.text = "Nenhuma câmera traseira com RAW + controle manual acessível a apps de terceiros neste aparelho."
            statsTv.text = "Abra “Diagnóstico” para ver o que o celular oferece, ou “Como funciona” para entender os requisitos."
        } else {
            camSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, candidates.map { it.second })
            camSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    if (candidates[pos].first != info?.id) startCamera(candidates[pos].first)
                }
                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
        }
        pushDisplay()
    }

    override fun onResume() {
        super.onResume()
        if (candidates.isEmpty()) return
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera(candidates[camSpinner.selectedItemPosition.coerceAtLeast(0)].first)
        } else requestPermissions(arrayOf(Manifest.permission.CAMERA), 1)
    }

    override fun onPause() {
        camera.stop()
        info = null
        super.onPause()
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        if (res.isNotEmpty() && res[0] == PackageManager.PERMISSION_GRANTED) onResume()
        else statusTv.text = "Sem permissão de câmera: o app não consegue funcionar."
    }

    private fun startCamera(id: String) {
        statusTv.text = "Abrindo câmera $id…"
        camera.start(id)
    }

    // ------------------------------------------------------------------ controles

    private fun pushDisplay() {
        camera.display = DisplayOptions(mode, evGain, zebraSw.isChecked, rawView.roiCx, rawView.roiCy, roiFrac)
        rawView.roiFrac = roiFrac
        rawView.showRoi = mode != DisplayMode.MOSAIC
        rawView.caption = if (mode == DisplayMode.MOSAIC) "pixels reais do sensor (R/G/B) — sem demosaico" else ""
        evTv.text = "Brilho de exibição: +%.1f EV".format(Locale.US, evGain).replace('.', ',')
        roiTv.text = "Tamanho da ROI: %.0f%% do lado menor (toque na imagem para mover)".format(roiFrac * 100)
    }

    private fun logMap(p: Int, lo: Double, hi: Double) = lo * (hi / lo).pow(p / 1000.0)
    private fun logInv(v: Double, lo: Double, hi: Double) = (1000 * ln(v / lo) / ln(hi / lo)).toInt().coerceIn(0, 1000)

    private fun pushSensor(isoP: Int? = null, expP: Int? = null, focP: Int? = null) {
        val i = info ?: return
        if (busy) return
        if (isoP != null) camera.iso = logMap(isoP, i.isoMin.toDouble(), i.isoMax.toDouble().coerceAtLeast(i.isoMin + 1.0)).toInt()
        if (expP != null) camera.exposureNs = logMap(expP, i.expMinNs.toDouble(), liveExpMaxNs.toDouble()).toLong()
        if (focP != null) camera.focusDiopters = focP / 1000f * i.minFocusDiopters
        labels()
        camera.updateRepeating()
        prefs.edit().putInt("iso", camera.iso).putLong("exp", camera.exposureNs).putFloat("foc", camera.focusDiopters).apply()
    }

    private fun labels() {
        val i = info ?: return
        isoTv.text = "ISO ${camera.iso}  (menor = menos ruído e mais faixa de luz)"
        expTv.text = "Exposição %.3f ms  (1/%.0f s)".format(camera.exposureNs / 1e6, 1e9 / camera.exposureNs)
        focusTv.text = if (i.minFocusDiopters > 0f) {
            if (camera.focusDiopters < 0.05f) "Foco: infinito" else "Foco: %.1f cm (%.2f dioptrias)".format(100f / camera.focusDiopters, camera.focusDiopters)
        } else "Foco fixo neste sensor"
    }

    // ------------------------------------------------------------------ gravação

    private fun framesChosen() = framesSpinner.selectedItem.toString().toInt()

    private fun askCapture(label: String, advice: String) {
        if (info == null || busy) return
        AlertDialog.Builder(this)
            .setTitle("Gravar “$label” (${framesChosen()} quadros)")
            .setMessage(advice + "\n\nISO ${camera.iso}, exposição %.2f ms.".format(camera.exposureNs / 1e6))
            .setPositiveButton("Gravar") { _, _ -> busy = true; camera.startCapture(label, framesChosen()) }
            .setNegativeButton("Cancelar", null).show()
    }

    // ------------------------------------------------------------------ linearidade

    private fun askLinearity() {
        val i = info ?: return
        if (busy) return
        AlertDialog.Builder(this)
            .setTitle("Teste de linearidade")
            .setMessage(
                "Aponte para uma fonte de luz ESTÁVEL e uniforme (ex.: papel branco sob lâmpada fixa, ou uma tela branca desfocada) e deixe o celular imóvel.\n\n" +
                    "O app vai dobrar o tempo de exposição passo a passo (de 0,5 ms até 100 ms) e medir a média da ROI. " +
                    "Num sensor que entrega dado realmente linear, dobrar o tempo dobra o sinal.\n\n" +
                    "Dica: se a luz for muito forte, os primeiros passos já saturam — reduza a luz ou use o ISO mais baixo. " +
                    "Evite luz pulsante (LED com PWM, tela): use uma lâmpada incandescente ou um LED sem cintilação."
            )
            .setPositiveButton("Iniciar") { _, _ ->
                val list = ArrayList<Long>()
                var t = maxOf(i.expMinNs, 500_000L)
                while (t <= minOf(i.expMaxNs, liveExpMaxNs)) { list.add(t); t *= 2 }
                if (list.size < 4) { toast("Faixa de exposição insuficiente."); return@setPositiveButton }
                busy = true
                camera.startLinearity(list.toLongArray())
            }
            .setNegativeButton("Cancelar", null).show()
    }

    // ------------------------------------------------------------------ calibração absoluta

    private fun normalizedSignal(f: FrameData): Double = f.roi.meanG / ((f.expNs / 1e9) * (f.iso / 100.0))

    private fun askCalibrate() {
        val f = last ?: return
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            hint = "luminância de referência (cd/m²)"
        }
        AlertDialog.Builder(this)
            .setTitle("Calibrar luminância (K)")
            .setMessage(
                "Aponte a ROI para um alvo cuja luminância você mediu com um luminancímetro de referência e digite o valor em cd/m².\n\n" +
                    "O app calcula K = referência ÷ sinal normalizado (DN por segundo, por ISO/100). " +
                    "K só vale para este celular, esta câmera, o mesmo foco e fonte de luz do mesmo tipo espectral. " +
                    "Mantenha o ISO que usou na calibração.\n\n" +
                    "Sinal normalizado atual: %.4g\nK atual: %s".format(normalizedSignal(f), if (kFactor > 0) "%.5g".format(kFactor) else "não calibrado")
            )
            .setView(input)
            .setPositiveButton("Calibrar") { _, _ ->
                val ref = input.text.toString().replace(',', '.').toDoubleOrNull()
                val n = normalizedSignal(f)
                if (ref == null || ref <= 0 || n <= 0) toast("Valor inválido ou sinal nulo.")
                else { kFactor = (ref / n).toFloat(); toast("K = %.5g cd/m² por unidade".format(kFactor)) }
            }
            .setNeutralButton("Apagar K") { _, _ -> kFactor = 0f }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    // ------------------------------------------------------------------ callbacks da câmera (outra thread)

    override fun onReady(info: CameraInfo) = runOnUiThread {
        this.info = info
        liveExpMaxNs = minOf(info.expMaxNs, 100_000_000L)
        val iso = prefs.getInt("iso", info.isoMin).coerceIn(info.isoMin, maxOf(info.isoMin, info.isoMax))
        val exp = prefs.getLong("exp", 10_000_000L).coerceIn(info.expMinNs, liveExpMaxNs)
        val foc = prefs.getFloat("foc", 0f).coerceIn(0f, info.minFocusDiopters)
        camera.iso = iso; camera.exposureNs = exp; camera.focusDiopters = foc
        isoBar.progress = logInv(iso.toDouble(), info.isoMin.toDouble(), info.isoMax.toDouble().coerceAtLeast(info.isoMin + 1.0))
        expBar.progress = logInv(exp.toDouble(), info.expMinNs.toDouble(), liveExpMaxNs.toDouble())
        focusBar.progress = if (info.minFocusDiopters > 0f) (foc / info.minFocusDiopters * 1000).toInt() else 0
        focusBar.isEnabled = info.minFocusDiopters > 0f
        labels()
        camera.updateRepeating()
        statusTv.text = "Câmera ${info.id} · ${info.width}×${info.height} · CFA ${info.cfaName} · branco ${info.whiteLevel} DN"
        if (!info.isBayer) toast("Sensor não-Bayer: tratado como monocromático (canal único).")
    }

    override fun onFrame(f: FrameData) {
        runOnUiThread {
            last = f
            rawView.setBitmap(f.bitmap)
            histView.set(f.hist)
            val r = f.roi
            val fs = f.fullScale.toDouble()
            val snr = if (r.stdG > 0) 20 * log10(r.meanG / r.stdG) else Double.NaN
            val norm = normalizedSignal(f)
            val sb = StringBuilder()
            sb.append("ROI   G %8.1f DN (%5.1f%% da escala)  σ %.1f  SNR %.1f dB\n".format(r.meanG, r.meanG / fs * 100, r.stdG, snr))
            sb.append("      R %8.1f DN   B %8.1f DN   (lineares, sem balanço de branco)\n".format(r.meanR, r.meanB))
            sb.append("Saturado %.2f%%   abaixo do preto %.2f%%   pixels %d\n".format(r.satFrac * 100, r.clipFrac * 100, r.n))
            sb.append("Sinal normalizado: %.4g DN/(s·ISO/100)\n".format(norm))
            if (kFactor > 0f) sb.append("LUMINÂNCIA ≈ %.4g cd/m²  (K=%.4g)\n".format(norm * kFactor, kFactor))
            else sb.append("Luminância absoluta: faça a calibração (K) para obter cd/m².\n")
            if (r.satFrac > 0.001) sb.append("⚠ ROI saturada: o valor NÃO é confiável. Reduza exposição/ISO.\n")
            statsTv.text = sb.toString()
            statusTv.text = "Câmera ${info?.id ?: "?"} · %.0f fps · ISO %d · %.2f ms\n%s".format(f.fps, f.iso, f.expNs / 1e6, f.modes)
        }
    }

    override fun onCaptureProgress(done: Int, total: Int, label: String) = runOnUiThread {
        progressTv.text = "Gravando “$label”: $done/$total"
    }

    override fun onCaptureFinished(dir: String, error: String?) = runOnUiThread {
        busy = false
        progressTv.text = if (error == null) "Salvo em $dir" else "Concluído com erro: $error\n(pasta $dir)"
    }

    override fun onLinearityProgress(step: Int, total: Int) = runOnUiThread {
        progressTv.text = "Teste de linearidade: passo ${step + 1}/$total (exposição %.2f ms)".format(camera.exposureNs / 1e6)
    }

    override fun onLinearityDone(points: List<LinPoint>, fit: LinFit?, fullScale: Float, error: String?) = runOnUiThread {
        busy = false
        progressTv.text = ""
        val sb = StringBuilder()
        sb.append("ISO %d · escala %.0f DN\n\n".format(camera.iso, fullScale))
        sb.append("  t (ms)    média G (DN)   σ     sat%   uso\n")
        for (p in points) {
            sb.append("%8.2f  %12.1f  %6.1f  %5.2f   %s\n".format(p.tSec * 1000, p.mean, p.std, p.satFrac * 100, if (p.usable) "sim" else "não"))
        }
        sb.append("\n")
        if (error != null) sb.append("Erro: $error\n")
        if (fit == null) {
            sb.append("Pontos utilizáveis insuficientes (menos de 3). Ajuste a luz: nenhum ponto deve saturar nem ficar escuro demais.")
        } else {
            sb.append("Ajuste: sinal = %.4g × t + %.2f DN\n".format(fit.slope, fit.intercept))
            sb.append("R² = %.5f   desvio máx. = %.2f%%   (%d pontos)\n\n".format(fit.r2, fit.maxRelDevPct, fit.used))
            sb.append(
                when {
                    fit.r2 > 0.9995 && fit.maxRelDevPct < 2 -> "✔ Resposta muito linear."
                    fit.r2 > 0.99 -> "✔ Linear, com pequenos desvios. Aceitável para medição relativa."
                    else -> "✖ Não linear: o aparelho provavelmente processa o RAW (curva, HDR, redução de ruído) ou a luz variou/cintilou. Não confie em valores absolutos."
                }
            )
            if (Math.abs(fit.intercept) > 0.02 * fullScale) sb.append("\n⚠ Intercepto alto: o nível de preto informado pode estar errado — faça dark frames.")
        }
        val report = sb.toString()
        try {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            Thread { try { Storage.writeText(applicationContext, "${stamp}_linearity", "linearidade.txt", report) } catch (_: Exception) {} }.start()
        } catch (_: Exception) {}
        val tv = text(report, 12f, mono = true).apply { setPadding(dp(16), dp(8), dp(16), dp(8)) }
        AlertDialog.Builder(this).setTitle("Resultado da linearidade")
            .setView(ScrollView(this).apply { addView(tv) })
            .setPositiveButton("OK", null).show()
    }

    override fun onError(msg: String) = runOnUiThread {
        busy = false
        statusTv.text = "Erro: $msg"
    }
}
