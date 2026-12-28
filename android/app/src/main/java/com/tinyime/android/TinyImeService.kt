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
import com.tinyime.android.ui.CandidateAdapter
import com.tinyime.android.ui.GboardKeyboardView
import com.tinyime.android.ui.KeyAction
import com.tinyime.android.ui.KeyIcon
import com.tinyime.android.ui.KeyboardLayouts
import com.tinyime.android.ui.KeyboardPage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Main InputMethodService connecting Gboard-style 5-row UI, WeChat EditorInfo handling,
 * password-field security gates, and asynchronous 12.6M ONNX neural rescoring.
 */
class TinyImeService : InputMethodService(), GboardKeyboardView.Listener {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var engine: ImeEngine
    private lateinit var prefs: SharedPreferences

    private var keyboardView: GboardKeyboardView? = null
    private var tvComposing: TextView? = null
    private var toolbarRow: View? = null
    private var candidateRow: View? = null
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
    private var lastCommitPinyin = ""
    private var lastCommitCanonical = ""
    private var lastCommitAtMs = 0L

    override fun onCreate() {
        super.onCreate()
        prefs = getSharedPreferences("tinyime_prefs", MODE_PRIVATE)
        engine = ImeEngine.getInstance(this)
        if (prefs.getBoolean("trad_default", false)) {
            langMode = InputLangMode.ZH_HANT
            lastZhMode = InputLangMode.ZH_HANT
        }
        serviceScope.launch { engine.initAsync(); updateModelBadge() }
    }

    override fun onCreateInputView(): View {
        val themedCtx = ContextThemeWrapper(this, R.style.Theme_TinyIME)
        val root = LayoutInflater.from(themedCtx).inflate(R.layout.ime_root, null)
        keyboardView = root.findViewById(R.id.keyboardView)
        tvComposing = root.findViewById(R.id.tvComposing)
        toolbarRow = root.findViewById(R.id.toolbarRow)
        candidateRow = root.findViewById(R.id.candidateRow)
        rvExpanded = root.findViewById(R.id.rvExpandedCandidates)
        btnTradToggle = root.findViewById(R.id.btnTradToggle)
        btnLangMode = root.findViewById(R.id.btnLangMode)
        tvModelBadge = root.findViewById(R.id.tvModelBadge)
        btnExpand = root.findViewById(R.id.btnExpand)

        stripAdapter = CandidateAdapter { commitCandidate(it) }
        expandedAdapter = CandidateAdapter { commitCandidate(it) }
        root.findViewById<RecyclerView>(R.id.rvCandidates).apply {
            layoutManager = LinearLayoutManager(themedCtx, RecyclerView.HORIZONTAL, false)
            adapter = stripAdapter
        }
        rvExpanded?.apply {
            layoutManager = GridLayoutManager(themedCtx, 4)
            adapter = expandedAdapter
        }
        keyboardView?.listener = this
        root.findViewById<View>(R.id.btnSymShortcut).setOnClickListener {
            page = if (page == KeyboardPage.SYMBOLS) KeyboardPage.ALPHA else KeyboardPage.SYMBOLS
            refreshKeyboardUi()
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
        composing.setLength(0); currentCandidates = emptyList()
        isExpanded = false; rvExpanded?.visibility = View.GONE
        page = KeyboardPage.ALPHA; shifted = false
        isSecureInput = InputHostHelper.detectSecureInput(info)
        enterIcon = InputHostHelper.resolveEnterIcon(info)
        applyUserPrefs(); refreshKeyboardUi(); updateCandidateUi(); updateModelBadge()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        rescoreJob?.cancel(); composing.setLength(0); currentCandidates = emptyList()
        super.onFinishInputView(finishingInput)
    }

    override fun onKeyOutput(text: String) {
        if (page == KeyboardPage.ALPHA && text.length == 1 && text[0].isLetter()) {
            composing.append(text)
            if (shifted && langMode == InputLangMode.EN) { shifted = false; refreshKeyboardUi() }
            updateDecoding()
        } else {
            commitCurrentOrDirect(text)
        }
    }

    override fun onAction(action: KeyAction) {
        when (action) {
            KeyAction.SHIFT -> { shifted = !shifted; refreshKeyboardUi() }
            KeyAction.BACKSPACE -> handleBackspace()
            KeyAction.MODE_SYMBOLS -> { page = KeyboardPage.SYMBOLS; refreshKeyboardUi() }
            KeyAction.MODE_ALPHA -> { page = KeyboardPage.ALPHA; refreshKeyboardUi() }
            KeyAction.MODE_NUMPAD -> { page = KeyboardPage.NUMPAD; refreshKeyboardUi() }
            KeyAction.LANG_SWITCH -> toggleZhEn()
            KeyAction.SPACE -> {
                val top = currentCandidates.firstOrNull()
                if (composing.isNotEmpty() && top != null) commitCandidate(top)
                else currentInputConnection?.commitText(" ", 1)
            }
            KeyAction.ENTER -> {
                if (composing.isNotEmpty()) commitRawComposing()
                else if (!sendDefaultEditorAction(true)) sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
            }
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
        currentCandidates = fast
        updateCandidateUi()

        val enableNeural = prefs.getBoolean("neural_rerank", true)
        if (enableNeural && !isSecureInput && langMode != InputLangMode.EN && raw.length >= 4 && fast.size > 1) {
            val ctx = runCatching { currentInputConnection?.getTextBeforeCursor(24, 0)?.toString().orEmpty() }.getOrDefault("")
            rescoreJob = serviceScope.launch {
                delay(28L)
                val reranked = engine.rescoreAsync(fast, raw, langMode, ctx, isSecureInput, enableNeural)
                if (reranked != null && composing.toString() == raw) {
                    currentCandidates = reranked; updateCandidateUi()
                }
            }
        }
    }

    private fun commitCandidate(item: CandidateItem) {
        rescoreJob?.cancel()
        val py = composing.toString().lowercase()
        currentInputConnection?.commitText(item.display, 1)
        lastCommitPinyin = py; lastCommitCanonical = item.canonical; lastCommitAtMs = System.currentTimeMillis()
        engine.recordCommit(py, item.canonical, isSecureInput)
        composing.setLength(0); currentCandidates = emptyList()
        isExpanded = false; rvExpanded?.visibility = View.GONE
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
            engine.penalizeBackspace(lastCommitPinyin, lastCommitCanonical, isSecureInput)
            lastCommitCanonical = ""
        }
        sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
    }

    private fun toggleTraditional() {
        langMode = if (langMode == InputLangMode.EN) {
            if (lastZhMode == InputLangMode.ZH_HANS) InputLangMode.ZH_HANT else InputLangMode.ZH_HANS
        } else {
            if (langMode == InputLangMode.ZH_HANS) InputLangMode.ZH_HANT else InputLangMode.ZH_HANS
        }
        lastZhMode = langMode; refreshKeyboardUi()
        if (composing.isNotEmpty()) updateDecoding()
    }

    private fun toggleZhEn() {
        if (composing.isNotEmpty()) commitRawComposing()
        langMode = if (langMode == InputLangMode.EN) lastZhMode else InputLangMode.EN
        page = KeyboardPage.ALPHA; shifted = false; refreshKeyboardUi()
    }

    private fun toggleExpandedGrid() {
        isExpanded = !isExpanded
        rvExpanded?.visibility = if (isExpanded) View.VISIBLE else View.GONE
        btnExpand?.text = if (isExpanded) "▴" else "▾"
    }

    private fun updateCandidateUi() {
        val hasComp = composing.isNotEmpty()
        tvComposing?.visibility = if (hasComp) View.VISIBLE else View.GONE
        tvComposing?.text = if (isSecureInput) "🔒 无痕输入: $composing" else composing.toString()
        toolbarRow?.visibility = if (hasComp) View.GONE else View.VISIBLE
        candidateRow?.visibility = if (hasComp) View.VISIBLE else View.GONE
        stripAdapter.submitList(currentCandidates); expandedAdapter.submitList(currentCandidates)
        if (!hasComp) { isExpanded = false; rvExpanded?.visibility = View.GONE; btnExpand?.text = "▾" }
    }

    private fun refreshKeyboardUi() {
        val isZh = langMode != InputLangMode.EN
        btnTradToggle?.text = if (langMode == InputLangMode.ZH_HANT) "繁" else "简"
        btnLangMode?.text = if (isZh) "中/En" else "En/中"
        val rows = when (page) {
            KeyboardPage.ALPHA -> KeyboardLayouts.buildAlphaRows(
                shifted, InputHostHelper.spaceLabelFor(langMode), enterIcon,
                if (isZh) "，" else ",", if (isZh) "。" else "."
            )
            KeyboardPage.SYMBOLS -> KeyboardLayouts.buildSymbolRows(isZh, enterIcon)
            KeyboardPage.NUMPAD -> KeyboardLayouts.buildNumpadRows(enterIcon)
        }
        keyboardView?.setLayout(rows)
    }

    private fun updateModelBadge() {
        val m = engine.getMetrics()
        tvModelBadge?.text = when {
            isSecureInput -> "🔒 无痕"
            !engine.isInitialized -> "加载中..."
            m.neuralReady -> "12.6M"
            m.assetsLoaded -> "仅词库"
            else -> "精简"
        }
    }

    private fun applyUserPrefs() {
        keyboardView?.hapticEnabled = prefs.getBoolean("haptic_enabled", true)
        keyboardView?.popupEnabled = prefs.getBoolean("popup_enabled", true)
    }

    override fun onDestroy() { serviceScope.cancel(); super.onDestroy() }
}
