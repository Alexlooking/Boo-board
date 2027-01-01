package com.tinyime.android

import android.content.*
import android.content.res.Configuration
import android.graphics.Rect
import android.inputmethodservice.InputMethodService
import android.view.*
import android.view.inputmethod.CursorAnchorInfo
import android.view.inputmethod.EditorInfo
import com.tinyime.android.engine.*
import com.tinyime.android.ui.*
import kotlinx.coroutines.*

/**
 * Main InputMethodService connecting clean-context unified decoding, post-commit next-word
 * association, calibrated 12.6M ONNX rerank, cloud lookup, floating/one-handed layouts, and telemetry.
 */
class TinyImeService : InputMethodService(), GboardKeyboardView.Listener {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var engine: ImeEngine
    private lateinit var prefs: SharedPreferences
    private val session = ComposingSession()

    private var keyboardView: GboardKeyboardView? = null
    private var panelController: KeyboardPanelController? = null
    private var barController: CandidateBarController? = null

    private var currentCandidates: List<CandidateItem> = emptyList()
    private var langMode = InputLangMode.ZH_HANS
    private var lastZhMode = InputLangMode.ZH_HANS
    private var page = KeyboardPage.ALPHA
    private var shifted = false
    private var isSecureInput = false
    private var enterIcon = KeyIcon.ENTER
    private var rescoreJob: Job? = null
    private var cloudJob: Job? = null
    private var lastPkg = ""; private var lastFieldId = -1
    private var prevLoggedPkg = ""; private var prevLoggedRestart = false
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
        serviceScope.launch { engine.initAsync(); barController?.updateModelBadge(isSecureInput) }
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onComputeInsets(outInsets: Insets) {
        super.onComputeInsets(outInsets); val pc = panelController ?: return
        val decorH = window?.window?.decorView?.height ?: 0
        InputHostHelper.applyImeInsets(outInsets, decorH, pc.isFloating(), pc.getFloatingCardRectInWindow(tmpFloatRect), tmpFloatRect, pc.composingTabHeightPx())
    }

    override fun onCreateInputView(): View {
        val themedCtx = ContextThemeWrapper(this, R.style.Theme_TinyIME)
        val root = LayoutInflater.from(themedCtx).inflate(R.layout.ime_root, null)
        keyboardView = root.findViewById(R.id.keyboardView)
        barController = CandidateBarController(
            root, themedCtx, engine, ::onCandidatePicked,
            { session.clearSuggestions(); updateCandidateUi() },
            ::toggleTraditional, ::toggleZhEn, ::openSettings, { requestHideSelf(0) }
        )
        keyboardView?.apply { listener = this@TinyImeService; previewOverlay = root.findViewById(R.id.keyPreviewOverlay); onTouchLatencyMs = { engine.recordTouchLatency(it) } }
        panelController = KeyboardPanelController(
            root, themedCtx, prefs, ::commitCurrentOrDirect, ::handleBackspace, ::toggleTraditional, ::openSettings,
            { single -> barController?.renderExpanded(currentCandidates, session.remainingText(), singleCharOnly = single, isSecure = isSecureInput, langMode = langMode) },
            { window?.window?.decorView?.requestLayout() }
        )
        panelController?.captureClipboard(clipManager); applyUserPrefs(); refreshKeyboardUi()
        return root
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        val newPkg = info?.packageName.orEmpty(); val newField = info?.fieldId ?: -1; val newSec = InputHostHelper.detectSecureInput(info)
        val samePkgRestart = restarting && newPkg == lastPkg
        val hasHostText = !currentInputConnection?.getTextBeforeCursor(1, 0).isNullOrEmpty() || (info?.initialSelStart ?: 0) > 0
        val keep = samePkgRestart && newField == lastFieldId && newSec == isSecureInput && session.isNotEmpty() && hasHostText
        lastPkg = newPkg; lastFieldId = newField; isSecureInput = newSec; enterIcon = InputHostHelper.resolveEnterIcon(info)
        if (newPkg != prevLoggedPkg || restarting != prevLoggedRestart || keep) {
            TinyLog.i("IME", "StartInput pkg=$newPkg restart=$restarting keep=$keep rem=${session.remainingText().length}")
            prevLoggedPkg = newPkg; prevLoggedRestart = restarting
        }
        if (!keep) { clearDecodingState(clearSession = true); session.clearSuggestions(); session.clearLastCommitMeta() }
        page = KeyboardPage.ALPHA; shifted = false
        val winSig = SmallWindowDetector.detectImmediate(this, info, panelController?.isFloating() == true)
        val preserveAutoFloat = samePkgRestart && panelController?.isFloating() == true && !winSig.isSmallWindow
        panelController?.apply { showPanel(ActivePanel.KEYBOARD); reloadFromPrefs(false); onInputStart(winSig.isSmallWindow, winSig.editorCenterX, !keep, preserveAutoFloat); captureClipboard(clipManager) }
        SmallWindowDetector.requestCursorUpdatesSafely(currentInputConnection)
        applyUserPrefs(); refreshKeyboardUi(); updateCandidateUi()
    }

    override fun onUpdateCursorAnchorInfo(cursorAnchorInfo: CursorAnchorInfo) {
        super.onUpdateCursorAnchorInfo(cursorAnchorInfo)
        SmallWindowDetector.detectFromCursor(this, cursorAnchorInfo, currentInputEditorInfo)?.let { panelController?.onCursorSmallWindowUpdate(it.isSmallWindow, it.editorCenterX) }
    }

    override fun onConfigurationChanged(newConfig: Configuration) { super.onConfigurationChanged(newConfig); panelController?.onDisplayConfigChanged() }

    override fun onFinishInputView(finishingInput: Boolean) {
        if (session.isNotEmpty()) currentInputConnection?.finishComposingText()
        clearDecodingState(clearSession = true); session.clearSuggestions(); super.onFinishInputView(finishingInput)
    }

    override fun onKeyOutput(text: String) {
        if (page == KeyboardPage.ALPHA && text.length == 1 && text[0].isLetter()) {
            session.append(if (langMode != InputLangMode.EN) text.lowercase() else text)
            if (shifted) { shifted = false; refreshKeyboardUi() }; updateDecoding()
        } else if (page == KeyboardPage.ALPHA && text == "'" && langMode != InputLangMode.EN && session.isNotEmpty()) {
            session.append("'"); updateDecoding()
        } else commitCurrentOrDirect(text)
    }

    override fun onAction(action: KeyAction) {
        when (action) {
            KeyAction.SHIFT -> { shifted = !shifted; refreshKeyboardUi() }
            KeyAction.BACKSPACE -> handleBackspace()
            KeyAction.MODE_SYMBOLS -> switchPage(KeyboardPage.SYMBOLS, true)
            KeyAction.MODE_SYMBOLS_MORE -> switchPage(KeyboardPage.SYMBOLS_MORE, true)
            KeyAction.MODE_ALPHA -> switchPage(KeyboardPage.ALPHA, false)
            KeyAction.MODE_NUMPAD -> switchPage(KeyboardPage.NUMPAD, true)
            KeyAction.LANG_SWITCH -> toggleZhEn()
            KeyAction.SPACE -> {
                val top = barController?.displayedStrip?.firstOrNull() ?: currentCandidates.firstOrNull()
                if (session.isNotEmpty() && top != null) onCandidatePicked(top, PickSource.TOP1, autoCommit = true)
                else if (session.hasLockedSegments()) commitCompleted(session.finalizeLocked(), source = PickSource.TOP1, autoCommit = true)
                else { session.clearSuggestions(); currentInputConnection?.commitText(" ", 1); updateCandidateUi() }
            }
            KeyAction.ENTER -> if (session.isNotEmpty()) commitRawComposing() else {
                session.clearSuggestions(); updateCandidateUi()
                if (!sendDefaultEditorAction(true)) sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
            }
            KeyAction.CHAR -> Unit
        }
    }

    override fun onMoveCursor(delta: Int) {
        val code = if (delta < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
        repeat(kotlin.math.abs(delta).coerceAtMost(8)) { sendDownUpKeyEvents(code) }
    }

    private fun updateDecoding() {
        clearDecodingState(clearSession = false); session.clearSuggestions()
        if (session.isEmpty()) { currentInputConnection?.setComposingText("", 1); updateCandidateUi(); return }
        val lockedDisp = session.lockedDisplay(langMode == InputLangMode.ZH_HANT, engine.openCc)
        val rem = session.remainingText()
        val rawBefore = runCatching { currentInputConnection?.getTextBeforeCursor(24, 0)?.toString().orEmpty() }.getOrDefault("")
        val hostPrefix = if (isSecureInput) "" else InputHostHelper.extractCleanPrefixContext(rawBefore, "", rem, 12)
        session.validatePrevCommitAgainstHost(hostPrefix, "$lastPkg:$lastFieldId")
        val cleanCtx = if (isSecureInput || langMode == InputLangMode.EN) "" else (hostPrefix + lockedDisp).takeLast(8)
        session.activePrevWord = if (cleanCtx.isEmpty()) "" else engine.resolvePrevWord(cleanCtx)
        currentInputConnection?.setComposingText(lockedDisp + rem, 1)
        if (rem.isEmpty()) { currentCandidates = listOf(CandidateItem(lockedDisp, session.lockedCanonical(), 10f, 0, isUserExact = true)); updateCandidateUi(); return }
        val fast = engine.decodeFast(
            rem, langMode, isSecureInput,
            prefs.getBoolean("fuzzy_pinyin", true), prefs.getBoolean("fuzzy_ln_fh", false),
            prefs.getBoolean("typo_correct", true), session.activePrevWord
        )
        currentCandidates = fast; updateCandidateUi()
        if (!isSecureInput && langMode != InputLangMode.EN) launchAsyncRefiners(rem, cleanCtx, fast)
    }

    private fun launchAsyncRefiners(rem: String, cleanCtx: String, fast: List<CandidateItem>) {
        if (prefs.getBoolean("neural_rerank", true) && rem.length >= 4 && fast.size > 1) rescoreJob = serviceScope.launch {
            delay(85L); if (session.remainingText() != rem) return@launch
            val reranked = engine.rescoreAsync(fast, rem, langMode, cleanCtx, isSecureInput, true, 160L)
            if (reranked != null && session.remainingText() == rem) { currentCandidates = reranked; updateCandidateUi(immediate = false) }
        }
        if (prefs.getBoolean("cloud_search", true) && InputHostHelper.shouldQueryCloud(rem, fast)) cloudJob = serviceScope.launch {
            delay(240L)
            val cloud = engine.fetchCloudAsync(rem, langMode, isSecureInput, true)
            if (cloud.isNotEmpty() && session.remainingText() == rem) { currentCandidates = ComposingSession.mergeCloudCandidates(currentCandidates, cloud); updateCandidateUi(immediate = false) }
        }
    }

    private fun onCandidatePicked(item: CandidateItem, source: PickSource, autoCommit: Boolean = false) {
        val isAssoc = item.consumedLen == 0 && session.isEmpty()
        if (isAssoc) {
            engine.telemetry.recordAssocCommit()
            val curField = "$lastPkg:$lastFieldId"; val prev = session.resolveAssocChainPrevWord(curField)
            currentInputConnection?.commitText(item.display, 1); engine.recordAssocCommit(prev, item.canonical, isSecureInput)
            onTextCommittedMeta("", item.canonical, prev, curField, display = item.display); updateCandidateUi(); return
        }
        rescoreJob?.cancel(); cloudJob?.cancel(); engine.cloudClient.abortInFlight()
        val done = session.selectCandidate(item)
        val learnPy = if (done != null && !done.isMultiStep && item.isProgressive && item.canonicalPinyin.isNotEmpty()) item.canonicalPinyin else ""
        if (done != null) commitCompleted(done, learnPy, source, autoCommit) else { panelController?.setSingleCharFilter(false); updateDecoding() }
    }

    private fun commitCompleted(done: CompletedCommit?, learnPyOverride: String = "", source: PickSource = PickSource.TOP1, autoCommit: Boolean = false) {
        if (done == null) return
        val disp = if (langMode == InputLangMode.ZH_HANT) engine.openCc.convert(done.fullCanonical) else done.fullCanonical
        currentInputConnection?.commitText(disp, 1); val curField = "$lastPkg:$lastFieldId"
        if (!done.isEmoji) {
            if (!isSecureInput) {
                if (done.isMultiStep) engine.telemetry.recordSegmentedCommit(done.fullCanonical.length)
                else engine.telemetry.recordSingleCommit(source, done.fullCanonical.length)
            }
            val learnPy = learnPyOverride.ifEmpty { done.fullPinyin }; val prevWord = session.resolveCommitPrevWord(curField)
            val (fDelta, mDelta) = session.computeCommitDeltas(done, source, autoCommit)
            engine.recordCommit(learnPy, done.fullCanonical, isSecureInput, fDelta, mDelta, prevWord)
            onTextCommittedMeta(learnPy, done.fullCanonical, prevWord, curField, fDelta, mDelta, disp)
        } else { session.clearLastCommitMeta(); session.clearSuggestions(); panelController?.recordEmojiUse(done.fullCanonical) }
        currentCandidates = emptyList(); barController?.clearDisplay()
        panelController?.apply { setSingleCharFilter(false); if (activePanel == ActivePanel.EXPANDED) showPanel(ActivePanel.KEYBOARD) }
        updateCandidateUi()
    }

    private fun onTextCommittedMeta(pinyin: String, canonical: String, prevWord: String, curField: String, fDelta: Int = 1, mDelta: Int = 1, display: String = canonical) {
        session.recordLastCommit(pinyin, canonical, prevWord, curField, fDelta, mDelta, display)
        session.nextSuggestions = engine.predictNextWords(canonical, langMode, isSecureInput)
        session.lastAssocPrevWord = if (session.nextSuggestions.isNotEmpty()) canonical else ""
    }

    private fun commitCurrentOrDirect(text: String) {
        if (session.isNotEmpty()) {
            val first = barController?.displayedStrip?.firstOrNull() ?: currentCandidates.firstOrNull()
            if (first != null && langMode != InputLangMode.EN) onCandidatePicked(first, PickSource.TOP1, autoCommit = true) else commitRawComposing()
        }
        if (text.none { it in '\u4e00'..'\u9fff' }) session.clearLastCommitMeta()
        session.clearSuggestions(); currentInputConnection?.commitText(text, 1); updateCandidateUi()
    }

    private fun commitRawComposing() {
        val txt = session.lockedCanonical() + session.remainingText()
        if (txt.isNotEmpty()) currentInputConnection?.commitText(txt, 1)
        session.clear(); currentCandidates = emptyList(); barController?.clearDisplay(); session.clearSuggestions(); updateCandidateUi()
    }

    private fun handleBackspace() {
        if (session.backspace()) { updateDecoding(); return }
        val hadAssoc = session.nextSuggestions.isNotEmpty(); session.clearSuggestions()
        if (session.canPenalizeLastCommit()) {
            engine.penalizeBackspace(session.lastCommitPinyin, session.lastCommitCanonical, isSecureInput, session.lastCommitPrevWord, session.lastFreqDelta, session.lastManualDelta)
            session.clearLastCommitMeta()
        }
        if (hadAssoc) updateCandidateUi(); sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
    }

    private fun switchPage(target: KeyboardPage, clearAssoc: Boolean) {
        if (clearAssoc) session.clearSuggestions()
        page = target; refreshKeyboardUi()
        if (clearAssoc) updateCandidateUi()
    }

    private fun refreshAssocForLangChange() {
        if (session.isEmpty() && session.lastAssocPrevWord.isNotEmpty()) {
            session.nextSuggestions = engine.predictNextWords(session.lastAssocPrevWord, langMode, isSecureInput)
            updateCandidateUi()
        }
    }

    private fun toggleTraditional() {
        langMode = InputHostHelper.nextTraditionalMode(langMode, lastZhMode); lastZhMode = langMode; refreshKeyboardUi()
        if (langMode == InputLangMode.ZH_HANT && !engine.openCc.isLoaded) {
            serviceScope.launch {
                engine.ensureOpenCcLoaded()
                if (langMode == InputLangMode.ZH_HANT) if (session.isNotEmpty()) updateDecoding() else refreshAssocForLangChange()
            }
        } else if (session.isNotEmpty()) updateDecoding() else refreshAssocForLangChange()
    }

    private fun toggleZhEn() {
        if (session.isNotEmpty()) commitRawComposing() else session.clearSuggestions()
        langMode = if (langMode == InputLangMode.EN) lastZhMode else InputLangMode.EN
        shifted = false; switchPage(KeyboardPage.ALPHA, clearAssoc = true)
    }

    private fun updateCandidateUi(immediate: Boolean = true) = barController?.render(session, currentCandidates, langMode, isSecureInput, panelController, immediate) ?: Unit

    private fun clearDecodingState(clearSession: Boolean) {
        rescoreJob?.cancel(); cloudJob?.cancel(); engine.cloudClient.abortInFlight()
        if (clearSession) session.clear()
        currentCandidates = emptyList(); barController?.clearDisplay()
    }

    private fun refreshKeyboardUi() {
        barController?.updateToolbarLabels(langMode, isSecureInput)
        keyboardView?.setLayout(KeyboardLayouts.buildPageRows(page, shifted, InputHostHelper.spaceLabelFor(langMode), enterIcon, langMode != InputLangMode.EN))
    }

    private fun openSettings() = startActivity(Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    private fun applyUserPrefs() { keyboardView?.hapticEnabled = prefs.getBoolean("haptic_enabled", true); keyboardView?.popupEnabled = prefs.getBoolean("popup_enabled", true) }
    override fun onDestroy() { engine.cloudClient.abortInFlight(); runCatching { clipManager?.removePrimaryClipChangedListener(clipListener) }; serviceScope.cancel(); super.onDestroy() }
}
