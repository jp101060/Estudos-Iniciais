package com.example.luminanceraw

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class DiagnosticsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = resources.displayMetrics.density
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((14 * d).toInt(), (14 * d).toInt(), (14 * d).toInt(), (24 * d).toInt())
        }
        col.addView(TextView(this).apply {
            text = "Diagnóstico deste celular"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.rgb(30, 30, 30))
        })
        col.addView(TextView(this).apply {
            text = try { DeviceReport.fullReport(this@DiagnosticsActivity) } catch (e: Exception) { "Erro ao ler as câmeras: ${e.message}" }
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(Color.rgb(30, 30, 30))
            setPadding(0, (10 * d).toInt(), 0, 0)
        })
        setContentView(ScrollView(this).apply { addView(col); setBackgroundColor(Color.WHITE) })
    }
}
