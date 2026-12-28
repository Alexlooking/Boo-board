package com.tinyime.android

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.materialswitch.MaterialSwitch
import com.tinyime.android.engine.ImeEngine
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Onboarding, preferences, live performance diagnostics, and WeChat-style test pad.
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var engine: ImeEngine
    private lateinit var tvDiagnostics: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        engine = ImeEngine.getInstance(this)
        val prefs = getSharedPreferences("tinyime_prefs", MODE_PRIVATE)
        tvDiagnostics = findViewById(R.id.tvDiagnostics)

        findViewById<Button>(R.id.btnEnableIme).setOnClickListener {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        }
        findViewById<Button>(R.id.btnSelectIme).setOnClickListener {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showInputMethodPicker()
        }

        bindSwitch(R.id.switchNeuralRerank, prefs, "neural_rerank", true)
        bindSwitch(R.id.switchTradDefault, prefs, "trad_default", false)
        bindSwitch(R.id.switchHaptic, prefs, "haptic_enabled", true)
        bindSwitch(R.id.switchPopup, prefs, "popup_enabled", true)

        findViewById<Button>(R.id.btnClearUserDict).setOnClickListener {
            engine.userDb.clearAll()
            Toast.makeText(this, "已清空本地个人词频记忆", Toast.LENGTH_SHORT).show()
            renderMetrics()
        }

        lifecycleScope.launch {
            engine.initAsync()
            while (isActive) {
                renderMetrics()
                delay(1200L)
            }
        }
    }

    private fun bindSwitch(
        viewId: Int,
        prefs: android.content.SharedPreferences,
        key: String,
        defaultVal: Boolean
    ) {
        val sw = findViewById<MaterialSwitch>(viewId)
        sw.isChecked = prefs.getBoolean(key, defaultVal)
        sw.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(key, checked).apply()
        }
    }

    private fun renderMetrics() {
        val m = engine.getMetrics()
        val statusText = buildString {
            appendLine("引擎初始化: ${if (engine.isInitialized) "完成" else "加载中..."}")
            appendLine("词库资产:   ${if (m.assetsLoaded) "✅ 已挂载 V2 词库" else "⚠️ 仅内置精简词库 (未打入资产zip)"}")
            appendLine("12.6M ONNX: ${if (m.neuralReady) "✅ INT8 就绪" else "⚠️ 未就绪"}")
            appendLine("OpenCC繁简: ${if (m.openCcReady) "✅ s2tw 就绪" else "⚠️ 未就绪"}")
            appendLine("个人词条数: ${m.userWordCount}")
            appendLine("平均延迟:   ${"%.2f".format(m.avgLatencyMs)} ms | P95: ${"%.2f".format(m.p95LatencyMs)} ms")
            appendLine("进程内存:   ${"%.1f".format(m.rssMb)} MB")
            append("异常日志:   ${m.lastError}")
        }
        tvDiagnostics.text = statusText
    }
}
