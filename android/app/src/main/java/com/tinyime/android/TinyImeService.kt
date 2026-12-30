package com.tinyime.android

import android.content.*
import android.content.res.Configuration
import android.graphics.Rect
import android.inputmethodservice.InputMethodService
import android.view.*
import android.view.inputmethod.CursorAnchorInfo
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import androidx.recyclerview.widget.*
import com.tinyime.android.engine.*
import com.tinyime.android.ui.*
import kotlinx.coroutines.*

/**
 * Main InputMethodService connecting segmented composing, auto-learning, cloud Pinyin lookup,
 * fixed/one-handed/floating modes, clipboard, and emoji panels.
 */
class TinyImeService : InputMethodService(), GboardKeyboardView.Listener {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var engine: ImeEngine
    private lateinit var prefs: SharedPreferences
    private val session = ComposingSession()

    private var keyboardView: GboardKeyboardView? = null
    private var panelController: KeyboardPanelController? = null
    private var tvComposing: TextView? = null
    private var toolbarRow: View? = null
    private var candidateContainer: View? = null
    private var btnTradToggle: TextView? = null
    private var btnLangMode: TextView? = null
    private var tvModelBadge: TextView? = null
    private lateinit var stripAdapter: CandidateAdapter
    private lateinit var expandedAdapter: CandidateAdapter

    private var currentCandidates: List<CandidateItem> = emptyList()
    private var displayedStrip: List<CandidateItem> = emptyList()
    private var langMode = InputLangMode.ZH_HANS
    private var lastZhMode = InputLangMode.ZH_HANS
    private var page = KeyboardPage.ALPHA
    private var shifted = false
    private var isSecureInput = false
    private var enterIcon = KeyIcon.ENTER
    private var rescoreJob: Job? = null
    private var cloudJob: Job? = null
    private var lastPkg = ""
    private var lastFieldId = -1
    private var lastCommitPinyin = ""
    private var lastCommitCanonical = ""
    private var lastCommitAtMs = 0L
    private val tmpFloatRect = Rect()
    private val clipManager by lazy { getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager }
    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener { panelController?.captureClipboard(clipManager) }

    override fun onCreate() {
        super.onCreate()
        TinyLog.init(this); TinyLog.i("IME", "Service onCreate (${TinyLog.getVersionString(this)})")
        prefs = getSharedPreferences("tinyime_prefs", MODE_PRIVATE)
        engine = ImeEngine.getInstance(this)
        runCatching { clipManager?.addPrimaryClipChangedListener(clipListener) }
        if (prefs.getBoolean("trad_default", false)) {
            langMode = InputLangMode.ZH_HANT; lastZhMode = InputLangMode.ZH_HANT
            serviceScope.launch { engine.ensureOpenCcLoaded() }
        }
        serviceScope.launch { engine.initAsync(); updateModelBadge() }
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onComputeInsets(outInsets: Insets) {
        super.onComputeInsets(outInsets)
        val pc = panelController ?: return
        val decorH = window?.window?.decorView?.height ?: 0
        InputHostHelper.applyImeInsets(
            outInsets, decorH, pc.isFloating(),
            pc.getFloatingCardRectInWindow(tmpFloatRect), tmpFloatRect, pc.composingTabHeightPx()
        )
    }

    override fun onCreateInputView(): View {
        val themedCtx = ContextThemeWrapper(this, R.style.Theme_TinyIME)
        val root = LayoutInflater.from(themedCtx).inflate(R.layout.ime_root, null)
        keyboardView = root.findViewById(R.id.keyboardView)
        tvComposing = root.findViewById(R.id.tvComposing)
        toolbarRow = root.findViewById(R.id.toolbarRow)
        candidateContainer = root.findViewById(R.id.candidateContainer)
        btnTradToggle = root.findViewById(R.id.btnTradToggle)
        btnLangMode = root.findViewById(R.id.btnLangMode)
        tvModelBadge = root.findViewById(R.id.tvModelBadge)

        stripAdapter = CandidateAdapter(isGrid = false) { onCandidatePicked(it) }
        expandedAdapter = CandidateAdapter(isGrid = true) { onCandidatePicked(it) }
        root.findViewById<RecyclerView>(R.id.rvCandidates).apply { layoutManager = LinearLayoutManager(themedCtx, RecyclerView.HORIZONTAL, false); adapter = stripAdapter; stripAdapter.attachTo(this) }
        root.findViewById<RecyclerView>(R.id.rvExpandedCandidates).apply {
            layoutManager = GridLayoutManager(themedCtx, 5).apply { spanSizeLookup = CandidateBarShaper.createSpanLookup(expandedAdapter) }
            adapter = expandedAdapter; expandedAdapter.attachTo(this)
        }
        keyboardView?.apply { listener = this@TinyImeService; previewOverlay = root.findViewById(R.id.keyPreviewOverlay); onTouchLatencyMs = { engine.recordTouchLatency(it) } }
        panelController = KeyboardPanelController(
            root = root, context = themedCtx, prefs = prefs,
            onCommitText = { commitCurrentOrDirect(it) }, onBackspace = { handleBackspace() },
            onToggleTrad = { toggleTraditional() }, onFilterChanged = { refreshExpandedList() },
            onOpenSettings = { openSettings() }, onLayoutChanged = { window?.window?.decorView?.requestLayout() }
        )
        root.findViewById<View>(R.id.btnTradToggle).setOnClickListener { toggleTraditional() }
        root.findViewById<View>(R.id.btnLangMode).setOnClickListener { toggleZhEn() }
        root.findViewById<View>(R.id.btnSettings).setOnClickListener { openSettings() }
        root.findViewById<View>(R.id.btnHideKeyboard).setOnClickListener { requestHideSelf(0) }
        panelController?.captureClipboard(clipManager); applyUserPrefs(); refreshKeyboardUi(); updateModelBadge()
        return root
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        val newPkg = info?.packageName.orEmpty(); val newField = info?.fieldId ?: -1; val newSec = InputHostHelper.detectSecureInput(info)
        val samePkgRestart = restarting && newPkg == lastPkg
        val hasHostText = !currentInputConnection?.getTextBeforeCursor(1, 0).isNullOrEmpty() || (info?.initialSelStart ?: 0) > 0
        val keep = samePkgRestart && newField == lastFieldId && newSec == isSecureInput && session.isNotEmpty() && hasHostText
        lastPkg = newPkg; lastFieldId = newField; isSecureInput = newSec; enterIcon = InputHostHelper.resolveEnterIcon(info)
        TinyLog.i("IME", "StartInput pkg=$newPkg restart=$restarting keep=$keep rem=${session.remainingText().length}")
        if (!keep) clearDecodingState(clearSession = true)
        page = KeyboardPage.ALPHA; shifted = false
        val winSig = SmallWindowDetector.detectImmediate(this, info, panelController?.isFloating() == true)
        val preserveAutoFloat = samePkgRestart && panelController?.isFloating() == true && !winSig.isSmallWindow
        panelController?.apply { showPanel(ActivePanel.KEYBOARD); reloadFromPrefs(false); onInputStart(winSig.isSmallWindow, winSig.editorCenterX, !keep, preserveAutoFloat); captureClipboard(clipManager) }
        SmallWindowDetector.requestCursorUpdatesSafely(currentInputConnection)
        applyUserPrefs(); refreshKeyboardUi(); updateCandidateUi(); updateModelBadge()
    }

    override fun onUpdateCursorAnchorInfo(cursorAnchorInfo: CursorAnchorInfo) {
        super.onUpdateCursorAnchorInfo(cursorAnchorInfo)
        SmallWindowDetector.detectFromCursor(this, cursorAnchorInfo, currentInputEditorInfo)?.let {
            panelController?.onCursorSmallWindowUpdate(it.isSmallWindow, it.editorCenterX)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        panelController?.onDisplayConfigChanged()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        if (session.isNotEmpty()) currentInputConnection?.finishComposingText()
        clearDecodingState(clearSession = true); super.onFinishInputView(finishingInput)
    }

    override fun onKeyOutput(text: String) {
        if (page == KeyboardPage.ALPHA && text.length == 1 && text[0].isLetter()) {
            session.append(text); if (shifted && langMode == InputLangMode.EN) { shifted = false; refreshKeyboardUi() }; updateDecoding()
        } else commitCurrentOrDirect(text)
    }

    override fun onAction(action: KeyAction) {
        when (action) {
            KeyAction.SHIFT -> { shifted = !shifted; refreshKeyboardUi() }
            KeyAction.BACKSPACE -> handleBackspace()
            KeyAction.MODE_SYMBOLS -> { page = KeyboardPage.SYMBOLS; refreshKeyboardUi() }
            KeyAction.MODE_SYMBOLS_MORE -> { page = KeyboardPage.SYMBOLS_MORE; refreshKeyboardUi() }
            KeyAction.MODE_ALPHA -> { page = KeyboardPage.ALPHA; refreshKeyboardUi() }
            KeyAction.MODE_NUMPAD -> { page = KeyboardPage.NUMPAD; refreshKeyboardUi() }
            KeyAction.LANG_SWITCH -> toggleZhEn()
            KeyAction.SPACE -> {
                val top = displayedStrip.firstOrNull() ?: currentCandidates.firstOrNull()
                if (session.isNotEmpty() && top != null) onCandidatePicked(top)
                else if (session.hasLockedSegments()) commitCompleted(session.finalizeLocked())
                else currentInputConnection?.commitText(" ", 1)
            }
            KeyAction.ENTER -> if (session.isNotEmpty()) commitRawComposing()
                else if (!sendDefaultEditorAction(true)) sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
            KeyAction.CHAR -> Unit
        }
    }

    override fun onMoveCursor(delta: Int) {
        val code = if (delta < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
        repeat(kotlin.math.abs(delta).coerceAtMost(8)) { sendDownUpKeyEvents(code) }
    }

    private fun updateDecoding() {
        clearDecodingState(clearSession = false)
        if (session.isEmpty()) { currentInputConnection?.setComposingText("", 1); updateCandidateUi(); return }
        val lockedDisp = session.lockedDisplay(langMode == InputLangMode.ZH_HANT, engine.openCc)
        val rem = session.remainingText()
        currentInputConnection?.setComposingText(lockedDisp + rem, 1)
        if (rem.isEmpty()) { currentCandidates = listOf(CandidateItem(lockedDisp, session.lockedCanonical(), 10f, 0, isUserExact = true)); updateCandidateUi(); return }
        val fast = engine.decodeFast(rem, langMode, isSecureInput, prefs.getBoolean("fuzzy_pinyin", true), prefs.getBoolean("fuzzy_ln_fh", false), prefs.getBoolean("typo_correct", true))
        currentCandidates = fast; updateCandidateUi()
        if (!isSecureInput && langMode != InputLangMode.EN) launchAsyncRefiners(rem, lockedDisp, fast)
    }

    private fun launchAsyncRefiners(rem: String, lockedDisp: String, fast: List<CandidateItem>) {
        if (prefs.getBoolean("neural_rerank", true) && rem.length >= 4 && fast.size > 1) rescoreJob = serviceScope.launch {
            delay(85L); if (session.remainingText() != rem) return@launch
            val ctx = (lockedDisp + runCatching { currentInputConnection?.getTextBeforeCursor(8, 0)?.toString().orEmpty() }.getOrDefault("")).takeLast(8)
            val reranked = engine.rescoreAsync(fast, rem, langMode, ctx, isSecureInput, true, 160L)
            if (reranked != null && session.remainingText() == rem) { currentCandidates = reranked; updateCandidateUi(immediate = false) }
        }
        if (prefs.getBoolean("cloud_search", true) && InputHostHelper.shouldQueryCloud(rem, fast)) cloudJob = serviceScope.launch {
            delay(240L)
            val cloud = engine.fetchCloudAsync(rem, langMode, isSecureInput, true)
            if (cloud.isNotEmpty() && session.remainingText() == rem) { currentCandidates = ComposingSession.mergeCloudCandidates(currentCandidates, cloud); updateCandidateUi(immediate = false) }
        }
    }

    private fun onCandidatePicked(item: CandidateItem) {
        rescoreJob?.cancel(); cloudJob?.cancel(); engine.cloudClient.abortInFlight()
        val done = session.selectCandidate(item)
        if (done != null) commitCompleted(done) else { panelController?.setSingleCharFilter(false); updateDecoding() }
    }

    private fun commitCompleted(done: CompletedCommit?) {
        if (done == null) return
        val disp = if (langMode == InputLangMode.ZH_HANT) engine.openCc.convert(done.fullCanonical) else done.fullCanonical
        currentInputConnection?.commitText(disp, 1)
        if (!done.isEmoji) {
            lastCommitPinyin = done.fullPinyin; lastCommitCanonical = done.fullCanonical; lastCommitAtMs = System.currentTimeMillis()
            engine.recordCommit(done.fullPinyin, done.fullCanonical, isSecureInput, if (done.fullCanonical.length >= 2 && (done.isMultiStep || done.isCloud)) 3 else 1)
        } else { lastCommitCanonical = ""; panelController?.recordEmojiUse(done.fullCanonical) }
        currentCandidates = emptyList(); displayedStrip = emptyList()
        panelController?.apply { setSingleCharFilter(false); if (activePanel == ActivePanel.EXPANDED) showPanel(ActivePanel.KEYBOARD) }
        updateCandidateUi()
    }

    private fun commitCurrentOrDirect(text: String) {
        if (session.isNotEmpty()) {
            val first = displayedStrip.firstOrNull() ?: currentCandidates.firstOrNull()
            if (first != null && langMode != InputLangMode.EN) onCandidatePicked(first) else commitRawComposing()
        }
        currentInputConnection?.commitText(text, 1)
    }

    private fun commitRawComposing() {
        val txt = session.lockedCanonical() + session.remainingText()
        if (txt.isNotEmpty()) currentInputConnection?.commitText(txt, 1)
        session.clear(); currentCandidates = emptyList(); displayedStrip = emptyList(); updateCandidateUi()
    }

    private fun handleBackspace() {
        if (session.backspace()) { updateDecoding(); return }
        if (lastCommitCanonical.isNotEmpty() && System.currentTimeMillis() - lastCommitAtMs <= 2000L) {
            engine.penalizeBackspace(lastCommitPinyin, lastCommitCanonical, isSecureInput); lastCommitCanonical = ""
        }
        sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
    }

    private fun toggleTraditional() {
        langMode = InputHostHelper.nextTraditionalMode(langMode, lastZhMode); lastZhMode = langMode; refreshKeyboardUi()
        if (langMode == InputLangMode.ZH_HANT && !engine.openCc.isLoaded) {
            serviceScope.launch { engine.ensureOpenCcLoaded(); if (session.isNotEmpty() && langMode == InputLangMode.ZH_HANT) updateDecoding() }
        } else if (session.isNotEmpty()) updateDecoding()
    }

    private fun toggleZhEn() {
        if (session.isNotEmpty()) commitRawComposing()
        langMode = if (langMode == InputLangMode.EN) lastZhMode else InputLangMode.EN
        page = KeyboardPage.ALPHA; shifted = false; refreshKeyboardUi()
    }

    private fun updateCandidateUi(immediate: Boolean = true) {
        val hasComp = session.isNotEmpty(); val rem = session.remainingText()
        tvComposing?.text = session.composingLine(isSecureInput, langMode == InputLangMode.ZH_HANT, engine.openCc)
        tvComposing?.visibility = if (hasComp) View.VISIBLE else View.INVISIBLE
        toolbarRow?.visibility = if (hasComp) View.GONE else View.VISIBLE
        candidateContainer?.visibility = if (hasComp) View.VISIBLE else View.GONE
        val emojis = engine.emojiSuggester.suggest(rem, currentCandidates, isSecureInput, langMode)
        displayedStrip = CandidateBarShaper.shapeStrip(currentCandidates, rem, emojis)
        stripAdapter.submitList(displayedStrip, immediate); refreshExpandedList(immediate, emojis)
        if (!hasComp && panelController?.activePanel == ActivePanel.EXPANDED) panelController?.showPanel(ActivePanel.KEYBOARD)
    }

    private fun refreshExpandedList(immediate: Boolean = true, precomputedEmojis: List<CandidateItem>? = null) {
        val rem = session.remainingText()
        val emojis = precomputedEmojis ?: engine.emojiSuggester.suggest(rem, currentCandidates, isSecureInput, langMode)
        expandedAdapter.submitList(CandidateBarShaper.shapeGrid(currentCandidates, rem, emojis, panelController?.singleCharOnly == true), immediate)
    }

    private fun clearDecodingState(clearSession: Boolean) {
        rescoreJob?.cancel(); cloudJob?.cancel(); engine.cloudClient.abortInFlight()
        if (clearSession) session.clear()
        currentCandidates = emptyList(); displayedStrip = emptyList()
    }

    private fun refreshKeyboardUi() {
        val isZh = langMode != InputLangMode.EN
        btnTradToggle?.text = if (langMode == InputLangMode.ZH_HANT) "繁" else "简"
        btnLangMode?.text = if (isZh) "中/En" else "En/中"
        keyboardView?.setLayout(KeyboardLayouts.buildPageRows(page, shifted, InputHostHelper.spaceLabelFor(langMode), enterIcon, isZh))
    }

    private fun openSettings() = startActivity(Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    private fun updateModelBadge() { tvModelBadge?.text = InputHostHelper.resolveBadge(isSecureInput, engine.isInitialized, engine.getMetrics()) }

    private fun applyUserPrefs() { keyboardView?.hapticEnabled = prefs.getBoolean("haptic_enabled", true); keyboardView?.popupEnabled = prefs.getBoolean("popup_enabled", true) }

    override fun onDestroy() { engine.cloudClient.abortInFlight(); runCatching { clipManager?.removePrimaryClipChangedListener(clipListener) }; serviceScope.cancel(); super.onDestroy() }
}
