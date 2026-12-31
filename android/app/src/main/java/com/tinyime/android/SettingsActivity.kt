package com.tinyime.android

import android.app.ActivityManager
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.material.materialswitch.MaterialSwitch
import com.tinyime.android.engine.EngineMetrics
import com.tinyime.android.engine.ImeEngine
import com.tinyime.android.engine.PersonalPackImporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Onboarding, fuzzy/cloud preferences, private WeChat pack importer, and diagnostics.
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var engine: ImeEngine
    private lateinit var tvDiagnostics: TextView
    private lateinit var tvLogPreview: TextView
    private lateinit var tvPersonalModelStatus: TextView
    private lateinit var seekKbHeight: SeekBar
    private lateinit var tvKbHeightLabel: TextView
    private var lastRenderedStatus = ""
    private var lastRenderedLog = ""

    private val openPackLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) importSelectedPack(uri)
    }

    private val exportDictLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/tab-separated-values")
    ) { uri: Uri? ->
        if (uri != null) exportUserDict(uri)
    }

    private val exportLogMdLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/markdown")
    ) { uri: Uri? ->
        if (uri != null) writeMarkdownLogToUri(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TinyLog.init(this)
        setContentView(R.layout.activity_settings)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setTaskDescription(
                ActivityManager.TaskDescription.Builder()
                    .setLabel(getString(R.string.app_name))
                    .setIcon(R.mipmap.ic_launcher)
                    .build()
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            @Suppress("DEPRECATION")
            setTaskDescription(ActivityManager.TaskDescription(getString(R.string.app_name), R.mipmap.ic_launcher))
        }

        engine = ImeEngine.getInstance(this)
        val prefs = getSharedPreferences("tinyime_prefs", MODE_PRIVATE)
        tvDiagnostics = findViewById(R.id.tvDiagnostics)
        tvLogPreview = findViewById(R.id.tvLogPreview)
        tvPersonalModelStatus = findViewById(R.id.tvPersonalModelStatus)
        findViewById<TextView>(R.id.tvAppTitle).text = "Boo-board ${TinyLog.getVersionString(this)}"

        findViewById<Button>(R.id.btnEnableIme).setOnClickListener {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        }
        findViewById<Button>(R.id.btnSelectIme).setOnClickListener {
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
        }

        bindSwitch(R.id.switchNeuralRerank, prefs, "neural_rerank", true)
        bindSwitch(R.id.switchCloudSearch, prefs, "cloud_search", true)
        bindSwitch(R.id.switchFuzzyPinyin, prefs, "fuzzy_pinyin", true)
        bindSwitch(R.id.switchFuzzyLnFh, prefs, "fuzzy_ln_fh", false)
        bindSwitch(R.id.switchTypoCorrect, prefs, "typo_correct", true)
        bindSwitch(R.id.switchTradDefault, prefs, "trad_default", false)
        bindSwitch(R.id.switchHaptic, prefs, "haptic_enabled", true)
        bindSwitch(R.id.switchPopup, prefs, "popup_enabled", true)

        tvKbHeightLabel = findViewById(R.id.tvKbHeightLabel)
        seekKbHeight = findViewById(R.id.seekKbHeight)
        syncHeightSlider(prefs)
        seekKbHeight.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val dp = (220 + progress).coerceIn(220, 360)
                tvKbHeightLabel.text = "键盘高度: $dp dp"
                if (fromUser) prefs.edit().putInt("kb_height_dp", dp).apply()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) = Unit
            override fun onStopTrackingTouch(sb: SeekBar?) = Unit
        })

        findViewById<Button>(R.id.btnClearUserDict).setOnClickListener {
            engine.userDb.clearAll(); engine.decoder.invalidateCache(); engine.telemetry.reset()
            Toast.makeText(this, "已清空本地个人词频记忆与统计", Toast.LENGTH_SHORT).show()
            refreshDiagnosticsOnce()
        }
        findViewById<Button>(R.id.btnImportPersonalPack).setOnClickListener { openPackLauncher.launch(arrayOf("*/*")) }
        findViewById<Button>(R.id.btnExportUserDict).setOnClickListener {
            exportDictLauncher.launch("booboard_user_dict_backup.tsv")
        }
        findViewById<Button>(R.id.btnResetPersonalModel).setOnClickListener {
            lifecycleScope.launch {
                withContext(Dispatchers.IO) { engine.scorer.clearPersonalModel(this@SettingsActivity) }
                Toast.makeText(this@SettingsActivity, "已恢复内置通用 12.6M 模型", Toast.LENGTH_SHORT).show()
                refreshDiagnosticsOnce()
            }
        }
        findViewById<Button>(R.id.btnExportLogMd).setOnClickListener {
            exportLogMdLauncher.launch(TinyLog.suggestedMarkdownFileName())
        }
        findViewById<Button>(R.id.btnShareLogMd).setOnClickListener { shareMarkdownLogFile() }
        findViewById<Button>(R.id.btnClearLog).setOnClickListener {
            TinyLog.clearAll(this); engine.telemetry.reset()
            Toast.makeText(this, "已清空日志、统计与崩溃记录", Toast.LENGTH_SHORT).show()
            refreshDiagnosticsOnce()
        }

        lifecycleScope.launch {
            engine.initAsync()
            while (isActive) { pullAndRenderDiagnostics(); delay(1500L) }
        }
    }

    private fun importSelectedPack(uri: Uri) {
        Toast.makeText(this, "正在离线导入私有微调包...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) { PersonalPackImporter.importFromUri(this@SettingsActivity, engine, uri) }
            Toast.makeText(this@SettingsActivity, res.summary, Toast.LENGTH_LONG).show()
            refreshDiagnosticsOnce()
        }
    }

    private fun exportUserDict(uri: Uri) {
        Toast.makeText(this, "正在导出个人词库备份...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val msg = withContext(Dispatchers.IO) { PersonalPackImporter.exportUserDictToUri(this@SettingsActivity, engine, uri) }
            Toast.makeText(this@SettingsActivity, msg, Toast.LENGTH_LONG).show()
            refreshDiagnosticsOnce()
        }
    }

    override fun onResume() {
        super.onResume()
        if (::seekKbHeight.isInitialized) syncHeightSlider(getSharedPreferences("tinyime_prefs", MODE_PRIVATE))
    }

    private fun syncHeightSlider(prefs: android.content.SharedPreferences) {
        val h = prefs.getInt("kb_height_dp", 284).coerceIn(220, 360)
        seekKbHeight.progress = h - 220; tvKbHeightLabel.text = "键盘高度: $h dp"
    }

    private fun refreshDiagnosticsOnce() { lifecycleScope.launch { pullAndRenderDiagnostics() } }

    private suspend fun pullAndRenderDiagnostics() {
        val triple = withContext(Dispatchers.IO) {
            val m = engine.getMetrics()
            val crash = TinyLog.readLastCrash(this@SettingsActivity)
            val tail = TinyLog.readRecentLines(this@SettingsActivity, 24).ifEmpty { "(暂无运行日志)" }
            Triple(formatStatusText(m, crash), tail, m.isPersonalModel)
        }
        tvPersonalModelStatus.text = if (triple.third) "当前模型: ✅ 私有微信微调 12.6M" else "当前模型: 内置通用 12.6M"
        if (triple.first != lastRenderedStatus) { lastRenderedStatus = triple.first; tvDiagnostics.text = triple.first }
        if (triple.second != lastRenderedLog) { lastRenderedLog = triple.second; tvLogPreview.text = triple.second }
    }

    private fun writeMarkdownLogToUri(uri: Uri) {
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val md = buildMarkdownOnIo()
                    contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(md.toByteArray(Charsets.UTF_8))
                    } ?: error("无法打开目标文件")
                }
            }
            val msg = res.fold(
                onSuccess = { "已导出 Markdown 诊断报告 (.md)" },
                onFailure = { "导出失败: ${it.message}" }
            )
            Toast.makeText(this@SettingsActivity, msg, Toast.LENGTH_LONG).show()
        }
    }

    private fun shareMarkdownLogFile() {
        lifecycleScope.launch {
            val uri = withContext(Dispatchers.IO) {
                val md = buildMarkdownOnIo()
                val file = TinyLog.writeMarkdownCacheFile(this@SettingsActivity, md)
                FileProvider.getUriForFile(this@SettingsActivity, "$packageName.fileprovider", file)
            }
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/markdown"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, uri.lastPathSegment ?: "booboard_log.md")
                clipData = ClipData.newRawUri("Boo-board Log", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runCatching { startActivity(Intent.createChooser(send, "分享 Boo-board 诊断日志 (.md)")) }
                .onFailure { Toast.makeText(this@SettingsActivity, "未找到可接收 .md 文件的应用", Toast.LENGTH_SHORT).show() }
        }
    }

    private fun buildMarkdownOnIo(): String {
        val m = engine.getMetrics()
        return TinyLog.buildMarkdownReport(this@SettingsActivity, formatStatusText(m, TinyLog.readLastCrash(this@SettingsActivity)))
    }

    private fun formatStatusText(m: EngineMetrics, crash: String): String = buildString {
        appendLine("应用版本:   ${TinyLog.getVersionString(this@SettingsActivity)}")
        appendLine("引擎初始化: ${if (engine.isInitialized) "完成 (${m.initElapsedMs} ms)" else "加载中..."}")
        appendLine("资产目录:   ${m.assetFiles.joinToString(", ").ifEmpty { "(空)" }}")
        appendLine("词库资产:   ${if (m.assetsLoaded) "✅ ${m.zhWordCount}词 / ${m.bigramCount}二元组 / ${m.enWordCount}英文" else "⚠️ 仅内置精简词库"}")
        val extLine = when {
            m.extDbUnpacking -> "⏳ 后台首次解压挂载中..."
            m.extDbReady -> "✅ ${m.extWordCount}词 / 模糊${m.extFuzzyCount}" +
                (if (m.extPrivateCount > 0) " (+私有${m.extPrivateCount})" else "") +
                " | mmap=${m.extMmapMb}MB avg=${"%.2f".format(m.extAvgMs)}ms P95=${"%.2f".format(m.extP95Ms)}ms"
            else -> "未启用"
        }
        appendLine("百万扩展库: $extLine")
        val modelTag = if (m.isPersonalModel) "✅ 私有微调 12.6M INT8" else "✅ 内置通用 12.6M INT8"
        appendLine("12.6M ONNX: ${if (m.neuralReady) modelTag else "⚠️ 未就绪"}")
        appendLine("OpenCC繁简: ${when { m.openCcReady -> "✅ s2tw ${m.openCcCount}条"; m.lastError.contains("OpenCC") -> "⚠️ 加载失败"; else -> "按需加载（切繁体时载入）" }}")
        appendLine("个人词条数: ${m.userWordCount}")
        appendLine("首拍召回:   avg=${"%.2f".format(m.fastAvgMs)} ms | P95=${"%.2f".format(m.fastP95Ms)} ms")
        appendLine("神经重排:   avg=${"%.1f".format(m.nnAvgMs)} ms | P95=${"%.1f".format(m.nnP95Ms)} ms | 超时=${m.nnTimeoutCount} | 跳过=${m.nnSkipCount}")
        val cloudErr = if (m.lastCloudError.isNotEmpty()) " (${m.lastCloudError})" else ""
        appendLine("云端搜词:   命中=${m.cloudHits} | 失败=${m.cloudFails} | 源=${m.lastCloudProvider}$cloudErr")
        appendLine("选词命中:   ${InputHostHelper.formatSelectionStats(m)}")
        appendLine("触控峰值:   ${"%.2f".format(m.maxTouchMs)} ms | 内存=${"%.1f".format(m.rssMb)} MB")
        appendLine("最近错误:   ${m.lastError}")
        append("最近崩溃:   ${if (crash.isEmpty()) "无" else crash.lineSequence().take(4).joinToString(" | ")}")
    }

    private fun bindSwitch(viewId: Int, prefs: android.content.SharedPreferences, key: String, defaultVal: Boolean) {
        val sw = findViewById<MaterialSwitch>(viewId)
        sw.isChecked = prefs.getBoolean(key, defaultVal)
        sw.setOnCheckedChangeListener { _, checked -> prefs.edit().putBoolean(key, checked).apply() }
    }
}
