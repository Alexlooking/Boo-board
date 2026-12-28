package com.tinyime.android

import android.content.Intent
import android.content.SharedPreferences
import android.inputmethodservice.InputMethodService
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.tinyime.android.engine.CandidateItem
import com.tinyime.android.engine.ImeEngine
import com.tinyime.android.engine.InputLangMode
import com.tinyime.android.ui.*
import kotlinx.coroutines.*

/**
 * Main InputMethodService connecting fixed-height 5-row Gboard UI, same-field composing preservation,
 * debounced 12.6M ONNX neural rescoring, and persistent TinyLog diagnostics.
 */
class TinyImeService : InputMethodService(), GboardKeyboardView.Listener {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var engine: ImeEngine
    private lateinit var prefs: SharedPreferences

    private var keyboardView: GboardKeyboardView? = null
    private var tvComposing: TextView? = null
    private var toolbarRow: View? = null
    private var candidateContainer: View? = null
    private var rvExpanded: RecyclerView? = null
    private var btnTradToggle: TextView? = null
    private var btnLangMode: TextView? = null
    private var tvModelBadge: TextView? = null
    private var btnExpand: TextView? = null

    private lateinit var stripAdapter: CandidateAdapter
    private lateinit var expandedAdapter: CandidateAdapter

    private val composing = StringBuilder()
    private var currentCandidates: List<CandidateItem> = emptyList()
    private var langMode = InputLangMode.ZH_HANS
    private var lastZhMode = InputLangMode.ZH_HANS
    private var page = KeyboardPage.ALPHA
    private var shifted = false
    private var isSecureInput = false
    private var isExpanded = false
    private var enterIcon = KeyIcon.ENTER
    private var rescoreJob: Job? = null
    private var lastPackageName = ""
    private var lastFieldId = -1
    private var lastCommitPinyin = ""
    private var lastCommitCanonical = ""
    private var lastCommitAtMs = 0L

    override fun onCreate() {
        super.onCreate()
        TinyLog.init(this)
        TinyLog.i("IME", "Service onCreate (${TinyLog.getVersionString(this)})")
        prefs = getSharedPreferences("tinyime_prefs", MODE_PRIVATE)
        engine = ImeEngine.getInstance(this)
        if (prefs.getBoolean("trad_default", false)) {
            langMode = InputLangMode.ZH_HANT; lastZhMode = InputLangMode.ZH_HANT
            serviceScope.launch { engine.ensureOpenCcLoaded() }
        }
        serviceScope.launch { engine.initAsync(); updateModelBadge() }
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onCreateInputView(): View {
        val themedCtx = ContextThemeWrapper(this, R.style.Theme_TinyIME)
        val root = LayoutInflater.from(themedCtx).inflate(R.layout.ime_root, null)
        keyboardView = root.findViewById(R.id.keyboardView)
        tvComposing = root.findViewById(R.id.tvComposing)
        toolbarRow = root.findViewById(R.id.toolbarRow)
        candidateContainer = root.findViewById(R.id.candidateContainer)
        rvExpanded = root.findViewById(R.id.rvExpandedCandidates)
        btnTradToggle = root.findViewById(R.id.btnTradToggle)
        btnLangMode = root.findViewById(R.id.btnLangMode)
        tvModelBadge = root.findViewById(R.id.tvModelBadge)
        btnExpand = root.findViewById(R.id.btnExpand)

        stripAdapter = CandidateAdapter { commitCandidate(it) }
        expandedAdapter = CandidateAdapter { commitCandidate(it) }
        root.findViewById<RecyclerView>(R.id.rvCandidates).apply {
            layoutManager = LinearLayoutManager(themedCtx, RecyclerView.HORIZONTAL, false); adapter = stripAdapter
        }
        rvExpanded?.apply { layoutManager = GridLayoutManager(themedCtx, 4); adapter = expandedAdapter }
        keyboardView?.apply {
            listener = this@TinyImeService
            previewOverlay = root.findViewById(R.id.keyPreviewOverlay)
            onTouchLatencyMs = { engine.recordTouchLatency(it) }
        }
        root.findViewById<View>(R.id.btnSymShortcut).setOnClickListener {
            page = if (page == KeyboardPage.SYMBOLS) KeyboardPage.ALPHA else KeyboardPage.SYMBOLS; refreshKeyboardUi()
        }
        root.findViewById<View>(R.id.btnTradToggle).setOnClickListener { toggleTraditional() }
        root.findViewById<View>(R.id.btnLangMode).setOnClickListener { toggleZhEn() }
        root.findViewById<View>(R.id.btnSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        root.findViewById<View>(R.id.btnHideKeyboard).setOnClickListener { requestHideSelf(0) }
        btnExpand?.setOnClickListener { toggleExpandedGrid() }
        applyUserPrefs(); refreshKeyboardUi(); updateModelBadge()
        return root
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        val newPkg = info?.packageName.orEmpty()
        val newField = info?.fieldId ?: -1
        val newSecure = InputHostHelper.detectSecureInput(info)
        val sameFieldRestart = restarting &&
            newPkg == lastPackageName &&
            newField == lastFieldId &&
            newSecure == isSecureInput &&
            composing.isNotEmpty() &&
            !currentInputConnection?.getTextBeforeCursor(1, 0).isNullOrEmpty()
        lastPackageName = newPkg; lastFieldId = newField; isSecureInput = newSecure
        enterIcon = InputHostHelper.resolveEnterIcon(info)
        TinyLog.i("IME", "StartInput pkg=$newPkg restart=$restarting keep=$sameFieldRestart compLen=${composing.length}")
        if (!sameFieldRestart) {
            rescoreJob?.cancel(); composing.setLength(0); currentCandidates = emptyList()
        }
        isExpanded = false; rvExpanded?.visibility = View.GONE; page = KeyboardPage.ALPHA; shifted = false
        applyUserPrefs(); refreshKeyboardUi(); updateCandidateUi(); updateModelBadge()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        TinyLog.i("IME", "FinishInput finish=$finishingInput compLen=${composing.length}")
        rescoreJob?.cancel()
        if (composing.isNotEmpty()) currentInputConnection?.finishComposingText()
        composing.setLength(0); currentCandidates = emptyList()
        super.onFinishInputView(finishingInput)
    }

    override fun onKeyOutput(text: String) {
        if (page == KeyboardPage.ALPHA && text.length == 1 && text[0].isLetter()) {
            composing.append(text)
            if (shifted && langMode == InputLangMode.EN) { shifted = false; refreshKeyboardUi() }
            updateDecoding()
        } else commitCurrentOrDirect(text)
    }

    override fun onAction(action: KeyAction) {
        when (action) {
            KeyAction.SHIFT -> { shifted = !shifted; refreshKeyboardUi() }
            KeyAction.BACKSPACE -> handleBackspace()
            KeyAction.MODE_SYMBOLS -> { page = KeyboardPage.SYMBOLS; refreshKeyboardUi() }
            KeyAction.MODE_ALPHA -> { page = KeyboardPage.ALPHA; refreshKeyboardUi() }
            KeyAction.MODE_NUMPAD -> { page = KeyboardPage.NUMPAD; refreshKeyboardUi() }
            KeyAction.LANG_SWITCH -> toggleZhEn()
            KeyAction.SPACE -> currentCandidates.firstOrNull()?.takeIf { composing.isNotEmpty() }
                ?.let { commitCandidate(it) } ?: currentInputConnection?.commitText(" ", 1)
            KeyAction.ENTER -> if (composing.isNotEmpty()) commitRawComposing()
                else if (!sendDefaultEditorAction(true)) sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
            KeyAction.CHAR -> Unit
        }
    }

    override fun onMoveCursor(delta: Int) {
        val code = if (delta < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
        repeat(kotlin.math.abs(delta).coerceAtMost(8)) { sendDownUpKeyEvents(code) }
    }

    private fun updateDecoding() {
        rescoreJob?.cancel()
        val raw = composing.toString()
        if (raw.isEmpty()) {
            currentInputConnection?.setComposingText("", 1)
            currentCandidates = emptyList(); updateCandidateUi(); return
        }
        currentInputConnection?.setComposingText(raw, 1)
        val fast = engine.decodeFast(raw, langMode, isSecureInput)
        currentCandidates = fast; updateCandidateUi()

        val enableNeural = prefs.getBoolean("neural_rerank", true)
        if (enableNeural && !isSecureInput && langMode != InputLangMode.EN && raw.length >= 4 && fast.size > 1) {
            rescoreJob = serviceScope.launch {
                delay(85L)
                if (composing.toString() != raw) return@launch
                val ctx = runCatching { currentInputConnection?.getTextBeforeCursor(8, 0)?.toString().orEmpty() }.getOrDefault("")
                val reranked = engine.rescoreAsync(fast, raw, langMode, ctx, isSecureInput, enableNeural, 160L)
                if (reranked != null && composing.toString() == raw) { currentCandidates = reranked; updateCandidateUi() }
            }
        }
    }

    private fun commitCandidate(item: CandidateItem) {
        rescoreJob?.cancel()
        val py = composing.toString().lowercase()
        currentInputConnection?.commitText(item.display, 1)
        lastCommitPinyin = py; lastCommitCanonical = item.canonical; lastCommitAtMs = System.currentTimeMillis()
        engine.recordCommit(py, item.canonical, isSecureInput)
        composing.setLength(0); currentCandidates = emptyList(); isExpanded = false; rvExpanded?.visibility = View.GONE
        updateCandidateUi()
    }

    private fun commitCurrentOrDirect(text: String) {
        if (composing.isNotEmpty()) {
            val first = currentCandidates.firstOrNull()
            if (first != null && langMode != InputLangMode.EN) commitCandidate(first) else commitRawComposing()
        }
        currentInputConnection?.commitText(text, 1)
    }

    private fun commitRawComposing() {
        val raw = composing.toString()
        if (raw.isNotEmpty()) currentInputConnection?.commitText(raw, 1)
        composing.setLength(0); currentCandidates = emptyList(); updateCandidateUi()
    }

    private fun handleBackspace() {
        if (composing.isNotEmpty()) { composing.deleteCharAt(composing.length - 1); updateDecoding(); return }
        if (lastCommitCanonical.isNotEmpty() && System.currentTimeMillis() - lastCommitAtMs <= 2000L) {
            engine.penalizeBackspace(lastCommitPinyin, lastCommitCanonical, isSecureInput); lastCommitCanonical = ""
        }
        sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
    }

    private fun toggleTraditional() {
        langMode = if (langMode == InputLangMode.EN) {
            if (lastZhMode == InputLangMode.ZH_HANS) InputLangMode.ZH_HANT else InputLangMode.ZH_HANS
        } else if (langMode == InputLangMode.ZH_HANS) InputLangMode.ZH_HANT else InputLangMode.ZH_HANS
        lastZhMode = langMode; refreshKeyboardUi()
        if (langMode == InputLangMode.ZH_HANT && !engine.openCc.isLoaded) {
            serviceScope.launch {
                engine.ensureOpenCcLoaded()
                if (composing.isNotEmpty() && langMode == InputLangMode.ZH_HANT) updateDecoding()
            }
        } else if (composing.isNotEmpty()) updateDecoding()
    }

    private fun toggleZhEn() {
        if (composing.isNotEmpty()) commitRawComposing()
        langMode = if (langMode == InputLangMode.EN) lastZhMode else InputLangMode.EN
        page = KeyboardPage.ALPHA; shifted = false; refreshKeyboardUi()
    }

    private fun toggleExpandedGrid() {
        isExpanded = !isExpanded; rvExpanded?.visibility = if (isExpanded) View.VISIBLE else View.GONE
        btnExpand?.text = if (isExpanded) "▴" else "▾"
    }

    private fun updateCandidateUi() {
        val hasComp = composing.isNotEmpty()
        tvComposing?.text = if (isSecureInput) "🔒 无痕输入: $composing" else composing.toString()
        toolbarRow?.visibility = if (hasComp) View.GONE else View.VISIBLE
        candidateContainer?.visibility = if (hasComp) View.VISIBLE else View.GONE
        stripAdapter.submitList(currentCandidates); expandedAdapter.submitList(currentCandidates)
        if (!hasComp) { isExpanded = false; rvExpanded?.visibility = View.GONE; btnExpand?.text = "▾" }
    }

    private fun refreshKeyboardUi() {
        val isZh = langMode != InputLangMode.EN
        btnTradToggle?.text = if (langMode == InputLangMode.ZH_HANT) "繁" else "简"
        btnLangMode?.text = if (isZh) "中/En" else "En/中"
        val rows = when (page) {
            KeyboardPage.ALPHA -> KeyboardLayouts.buildAlphaRows(
                shifted, InputHostHelper.spaceLabelFor(langMode), enterIcon, if (isZh) "，" else ",", if (isZh) "。" else "."
            )
            KeyboardPage.SYMBOLS -> KeyboardLayouts.buildSymbolRows(isZh, enterIcon)
            KeyboardPage.NUMPAD -> KeyboardLayouts.buildNumpadRows(enterIcon)
        }
        keyboardView?.setLayout(rows)
    }

    private fun updateModelBadge() {
        val m = engine.getMetrics()
        tvModelBadge?.text = when {
            isSecureInput -> "🔒 无痕"; !engine.isInitialized -> "加载中..."
            m.assetsLoaded && m.neuralReady -> "12.6M"; !m.assetsLoaded -> "⚠️缺词库"; else -> "仅词库"
        }
    }

    private fun applyUserPrefs() {
        keyboardView?.hapticEnabled = prefs.getBoolean("haptic_enabled", true)
        keyboardView?.popupEnabled = prefs.getBoolean("popup_enabled", true)
    }

    override fun onDestroy() { serviceScope.cancel(); super.onDestroy() }
}
