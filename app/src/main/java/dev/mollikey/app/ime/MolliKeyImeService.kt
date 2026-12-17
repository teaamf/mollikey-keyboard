package dev.mollikey.app.ime

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.toColorInt
import android.inputmethodservice.InputMethodService
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import dev.mollikey.app.Readiness
import dev.mollikey.app.VariantBridge
import dev.mollikey.app.bridge.AndroidSpellCheckerProvider
import dev.mollikey.core.bridge.AssistItem
import dev.mollikey.core.bridge.AssistSurface
import dev.mollikey.core.bridge.BridgeSettings
import dev.mollikey.core.bridge.Bridges
import dev.mollikey.core.bridge.FieldContext
import dev.mollikey.core.bridge.Proposals
import dev.mollikey.core.bridge.Suggestion
import dev.mollikey.core.bridge.WordListSuggestions
import dev.mollikey.app.data.Repository
import android.os.Handler
import android.os.Looper
import dev.mollikey.core.config.Subscription
import dev.mollikey.core.model.InputMethodKind
import dev.mollikey.core.model.TextDirection
import dev.mollikey.core.resolve.Style
import dev.mollikey.core.runtime.KeyboardSession
import dev.mollikey.core.runtime.Lifetime

/**
 * The Android IME host. It loads the active compiled generation, creates a generic session per editor field and
 * forwards everything to the core runtime. It contains no keyboard- or language-specific behavior.
 */
class MolliKeyImeService : InputMethodService() {
    private lateinit var repo: Repository
    private lateinit var keyboardView: KeyboardView
    private lateinit var candidateRow: LinearLayout
    private lateinit var candidateBar: HorizontalScrollView
    private lateinit var candidateNotice: TextView
    private lateinit var candidateRail: LinearLayout
    private lateinit var toolbarPage: TextView
    private var hasSteppedToolbarTools = false
    private lateinit var platform: AndroidPlatform
    private var inputRoot: LinearLayout? = null
    private var insetLeft = 0
    private var insetRight = 0
    private var insetBottom = 0
    private var headroomPx = 0
    private var inputSurfaceBg = Color.BLACK
    private val inputSurfacePaint = Paint()
    private var session: KeyboardSession? = null
    private var sessionKey: Pair<Int?, String?>? = null
    private var shownItems: List<AssistItem>? = null
    /** Edits the field for accepted proposals (MolliKey alone edits; providers only propose, D48). */
    private lateinit var editor: AndroidEditor
    /** Device-local providers and choices (D48). Rebuilt when the active keyboards change (their phrases feed it). */
    private var bridges: Bridges? = null
    private var bridgesFor: Int? = null
    private var spelling: AndroidSpellCheckerProvider? = null
    /** The latest proposals for this field; null when there are none or they no longer apply. */
    private var proposals: Proposals? = null
    private var localWords: dev.mollikey.core.bridge.BackgroundSuggestions? = null
    private var personalWords: dev.mollikey.app.bridge.AndroidPersonalWords? = null
    private var personalWorker: dev.mollikey.core.bridge.BackgroundSuggestions? = null
    private val hostCompletions = dev.mollikey.core.bridge.HostCompletions<android.view.inputmethod.CompletionInfo>()
    /** Recent copies for the bar (D50): memory only. */
    private lateinit var clips: RecentClips
    /**
     * Everything switched on while the keyboard is on screen, switched off when it goes (D51): the clipboard watcher
     * (and the copies it remembered), suggestion requests, the spell checker's connection, speech and key sounds.
     * They come back by themselves on next use. Starts closed: nothing is on before the keyboard is shown.
     */
    private var onScreen = Lifetime().also { it.close() }
    /** What the bar showed last, to rebuild only on change. */
    private var shownBar: Any? = null
    private var toolbarGesture: ToolbarKeyGestures? = null
    private var rolloverPositions: Map<Int, Pair<Float, Float>> = emptyMap()
    private val rolloverOrigin = IntArray(2)
    private var selStart = -1
    private var selEnd = -1
    private var shownStyleKey: Any? = null
    private var activeSubscription: Subscription? = null
    private val main = Handler(Looper.getMainLooper())
    /** Main thread only. Whether the configuration has been loaded once; until then a bind is deferred, not blocking. */
    private var configLoaded = false
    private var pendingBind: Boolean? = null
    private var lastBoundSensitive: Boolean? = null

    override fun onCreate() {
        Readiness.strictModeIfDebuggable(this)
        super.onCreate()
        Readiness.mark("IME_CREATED")
        repo = Repository.get(this)
        // Load (and with no activated generation, compile) the configuration off the main thread; a cold start can
        // take seconds, and the input view must not be blocked meanwhile. A bind requested before then waits for it.
        Thread({
            repo.config.active()
            main.post { configLoaded = true; Readiness.mark("IME_CONFIG_LOADED"); pendingBind?.let { pendingBind = null; bindSession(it) } }
        }, "MolliKey-config").start()
        platform = AndroidPlatform(this, repo, this, { currentInputConnection }, { currentInputEditorInfo }).also { p ->
            p.onNotice = { m -> main.post { showNotice(m) } }
            p.onShowTools = { main.post { openToolsPanel() } }
            p.onSwitchKeyboard = { id -> switchKeyboard(id) }
        }
        editor = AndroidEditor({ currentInputConnection }, { currentInputEditorInfo }, { selStart to selEnd })
        clips = RecentClips(this)
        // Live reload: a new activation replaces the session, immediately if the keyboard is on screen.
        activeSubscription = repo.config.observeActive {
            main.post { sessionKey = null; if (isInputViewShown && ::keyboardView.isInitialized) bindSession(newField = false) }
        }
        if (VariantBridge.ACTIVE) {
            VariantBridge.attachIme(
                this,
                VariantBridge.ImeProbe(
                    pluginOpen = { plugins.any { it.isOpen } },
                    keyboardView = { if (::keyboardView.isInitialized) keyboardView else null },
                    currentSession = { session },
                    toolsPanel = { toolsPanel },
                    toolsBusy = { toolsBusy },
                    closeToolsPanel = { closeToolsPanel() },
                    selection = { selStart to selEnd },
                    platform = { if (::platform.isInitialized) platform else null },
                    candidateRow = { if (::candidateRow.isInitialized) candidateRow else null },
                    shownItems = { shownItems },
                    autofillChips = { autofillChips },
                    candidateRail = { if (::candidateRail.isInitialized) candidateRail else null },
                    switchedOn = { onScreen.names },
                    resourcesOn = {
                        listOfNotNull(
                            "clipboard watcher".takeIf { ::clips.isInitialized && clips.isWatching },
                            "spell checker connection".takeIf { spelling?.isOpen == true },
                            "speech or key sounds".takeIf { ::platform.isInitialized && platform.holdsMedia },
                        )
                    },
                    bridges = { bridges },
                ),
            )
        }
    }

    override fun onCreateInputView(): View {
        Readiness.mark("IME_INPUT_VIEW_CREATED")
        keyboardView = KeyboardView(this, repo).apply {
            reportsImeReadiness = true
            finishToolbarTouch = { time -> toolbarGesture?.finishFromOtherSurface(time, ::pointerOnScreen) }
            onHeadroomRequested = ::updateHeadroom
        }
        candidateRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val stripHeight = (44 * resources.displayMetrics.density).toInt()
        candidateBar = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(candidateRow)
        }
        val noticePadH = (12 * resources.displayMetrics.density).toInt()
        val noticePadV = (4 * resources.displayMetrics.density).toInt()
        candidateNotice = TextView(this).apply {
            visibility = View.GONE
            setPadding(noticePadH, noticePadV, noticePadH, noticePadV)
            gravity = Gravity.CENTER_VERTICAL
            minHeight = stripHeight
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setOnClickListener { main.removeCallbacks(clearNotice); clearNotice.run() }
        }
        toolbarPage = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 24f
            visibility = View.GONE
            setOnClickListener {
                if (candidateBar.canScrollHorizontally(1)) candidateBar.smoothScrollBy((candidateBar.width * .75f).toInt(), 0)
                else candidateBar.smoothScrollTo(0, 0)
            }
        }
        candidateRail = LinearLayout(this).apply {
            addView(candidateBar, LinearLayout.LayoutParams(0, stripHeight, 1f))
            addView(candidateNotice, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(toolbarPage, LinearLayout.LayoutParams(stripHeight, stripHeight))
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                updateToolbarPaging()
                if (::keyboardView.isInitialized && toolsPanel == null) {
                    val railH = if (isVisible) height else 0
                    keyboardView.availableTopRoomPx = (railH + headroomPx).toFloat()
                }
            }
        }
        candidateRow.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateToolbarPaging() }
        candidateBar.setOnScrollChangeListener { _, _, _, _, _ -> updateToolbarPaging() }
        return object : LinearLayout(this) {
            private var forwardingPopupTouch = false

            override fun onDraw(canvas: Canvas) {
                inputSurfacePaint.color = inputSurfaceBg
                canvas.drawRect(0f, paddingTop.toFloat(), width.toFloat(), height.toFloat(), inputSurfacePaint)
            }

            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                val hasPopup = ::keyboardView.isInitialized && keyboardView.isVisible &&
                    session?.popupGroup != null && toolsPanel == null
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    val railTop = if (candidateRail.isVisible) candidateRail.top else keyboardView.top
                    forwardingPopupTouch = hasPopup && event.y < keyboardView.top &&
                        (event.y < railTop || keyboardView.hitsPopupAt(event.x - keyboardView.left, event.y - keyboardView.top))
                }
                fun forwardToKeyboard(): Boolean {
                    val copy = MotionEvent.obtain(event)
                    return try {
                        copy.offsetLocation(-keyboardView.left.toFloat(), -keyboardView.top.toFloat())
                        keyboardView.dispatchTouchEvent(copy)
                    } finally {
                        copy.recycle()
                        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                            forwardingPopupTouch = false
                        }
                    }
                }
                // Android splits a multi-touch event among child views. Make the source coordinates available during handoff.
                if (event.actionMasked != MotionEvent.ACTION_POINTER_DOWN) {
                    return if (forwardingPopupTouch) forwardToKeyboard() else super.dispatchTouchEvent(event)
                }
                getLocationOnScreen(rolloverOrigin)
                val previous = rolloverPositions
                rolloverPositions = (0 until event.pointerCount).associate { pointer ->
                    event.getPointerId(pointer) to (rolloverOrigin[0] + event.getX(pointer) to rolloverOrigin[1] + event.getY(pointer))
                }
                return try {
                    if (forwardingPopupTouch) forwardToKeyboard() else super.dispatchTouchEvent(event)
                } finally {
                    rolloverPositions = previous
                }
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            setWillNotDraw(false)
            clipChildren = false
            clipToPadding = false
            addView(candidateRail, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(keyboardView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            // From target SDK 35 the IME window is edge-to-edge: keep keys out from under the navigation bar,
            // where the system's own buttons (hide, switch keyboard, gesture handle) would take the touches.
            ViewCompat.setOnApplyWindowInsetsListener(this) { v, insets ->
                val bars = insets.getInsets(
                    WindowInsetsCompat.Type.navigationBars() or
                        WindowInsetsCompat.Type.tappableElement() or
                        WindowInsetsCompat.Type.displayCutout()
                )
                insetLeft = bars.left
                insetRight = bars.right
                insetBottom = bars.bottom
                v.setPadding(insetLeft, headroomPx, insetRight, insetBottom)
                insets
            }
        }.also { inputRoot = it }
    }

    private fun updateHeadroom(neededTopRoomPx: Int) {
        val root = inputRoot ?: return
        val maxHeadroom = (72f * resources.displayMetrics.density).toInt()
        val railH = if (::candidateRail.isInitialized && candidateRail.isVisible && toolsPanel == null) {
            candidateRail.height.takeIf { it > 0 } ?: (44 * resources.displayMetrics.density).toInt()
        } else 0
        val targetPaddingTop = if (neededTopRoomPx <= 0 || toolsPanel != null || !::keyboardView.isInitialized || !keyboardView.isVisible) {
            0
        } else {
            (neededTopRoomPx - railH).coerceIn(0, maxHeadroom)
        }
        keyboardView.availableTopRoomPx = (railH + targetPaddingTop).toFloat()
        if (targetPaddingTop == headroomPx && root.paddingTop == headroomPx) return
        headroomPx = targetPaddingTop
        if (root.isInLayout) {
            root.post {
                if (inputRoot === root && root.paddingTop != headroomPx) {
                    root.setPadding(insetLeft, headroomPx, insetRight, insetBottom)
                }
            }
        } else {
            root.setPadding(insetLeft, headroomPx, insetRight, insetBottom)
        }
    }

    override fun onComputeInsets(outInsets: Insets) {
        super.onComputeInsets(outInsets)
        val root = inputRoot ?: return
        val padTop = root.paddingTop
        if (padTop > 0 && root.isShown && root.height > 0) {
            val loc = IntArray(2)
            root.getLocationInWindow(loc)
            val visibleTop = loc[1] + padTop
            outInsets.contentTopInsets = visibleTop
            outInsets.visibleTopInsets = visibleTop
            outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_FRAME
        }
    }

    private fun pointerOnScreen(id: Int): Pair<Float, Float>? = rolloverPositions[id]

    private fun updateToolbarPaging() {
        val visible = notice == null && hasSteppedToolbarTools && candidateRail.width > 0 && candidateRow.width > candidateRail.width
        toolbarPage.visibility = if (visible) View.VISIBLE else View.GONE
        if (visible) {
            val forward = candidateBar.canScrollHorizontally(1)
            toolbarPage.text = if (forward) "›" else "‹"
            toolbarPage.contentDescription = if (forward) "Scroll toolbar right" else "Return to start of toolbar"
        }
    }

    override fun onStartInput(info: EditorInfo?, restarting: Boolean) {
        resetFieldGestures()
        closeToolsPanel()
        inlineOffers.clear()
        hostCompletions.clear(); bridges?.fieldChanged(); proposals = null
        super.onStartInput(info, restarting)
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        Readiness.mark("IME_INPUT_VIEW_STARTED")
        selStart = info?.initialSelStart ?: -1; selEnd = info?.initialSelEnd ?: -1
        bindSession(newField = !restarting)
    }

    /** Reuses the session unless the active configuration or the chosen keyboard changed. */
    private fun bindSession(newField: Boolean) {
        if (!configLoaded) { pendingBind = newField || pendingBind == true; return }
        val active = Readiness.timed("IME bindSession active()") { repo.config.active() }
        val key = active.generation to repo.selectedKeyboardId
        val madeSession = session == null || key != sessionKey
        if (madeSession) resetToolbarGesture()
        val s = if (madeSession) {
            KeyboardSession(active.bundle, repo.selectedKeyboardId, AndroidEditor({ currentInputConnection }, { currentInputEditorInfo }, { selStart to selEnd }), platform)
                .also { created ->
                    session = created
                    sessionKey = key
                    created.onChange { if (session === created) updateCandidates() }
                }
        } else session!!
        val nowSensitive = editor.isSensitive
        val sensitivityChanged = lastBoundSensitive != null && lastBoundSensitive != nowSensitive
        lastBoundSensitive = nowSensitive
        if (newField || madeSession) s.resetForNewField() else s.fieldRestarted()
        keyboardView.session = s
        inputSurfaceBg = parse(s.activeGroup.surface.background)
        inputRoot?.invalidate()
        bridgesFor(active.generation, active.bundle.payloads.values.mapNotNull { it.text })
        if (repo.clipboardChips && !nowSensitive) clips.capture()
        if (newField || sensitivityChanged) {
            bridges?.fieldChanged()
            platform.cancelPendingSpeech()
        }
        if (newField || madeSession || sensitivityChanged) { bridges?.cancel(); proposals = null }
        shownItems = null; shownBar = null
        updateCandidates()
        requestSuggestions()
        Readiness.mark("IME_SESSION_BOUND")
    }

    /** Readiness: the input window is on screen and can receive touches. */
    override fun onWindowShown() {
        super.onWindowShown()
        Readiness.mark("IME_WINDOW_SHOWN")
        if (!onScreen.isOpen) onScreen = Lifetime().also { l ->
            if (repo.clipboardChips) {
                clips.start(canCapture = { repo.clipboardChips && !editor.isSensitive }) { main.post { updateCandidates() } }
                l.hold("clipboard watcher", clips) { it.stop() }   // stopping also forgets the copies
            }
            l.onClose("suggestion requests") { bridges?.cancel(); proposals = null; hostCompletions.clear(); personalWords?.close() }
            l.onClose("spell checker connection") { spelling?.close() }
            l.onClose("plugin connections") { plugins.forEach { it.close() } }
            l.onClose("speech and key sounds") { platform.release() }
            l.onClose("learned words written") { if (repo.learnWords) repo.words.flush() }
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        resetFieldGestures()
        session?.closePopup()
        updateHeadroom(0)
        bridges?.cancel(); proposals = null; hostCompletions.clear()
        super.onFinishInputView(finishingInput)
    }

    /** The keyboard went away: switch off everything it switched on (D51); a given-up spell checker is tried afresh next time. */
    override fun onWindowHidden() {
        resetToolbarGesture()
        closeToolsPanel()
        updateHeadroom(0)
        onScreen.close()
        platform.pruneSharedMediaAsync()
        super.onWindowHidden()
    }

    override fun onFinishInput() {
        resetFieldGestures()
        session?.engine?.reset()
        bridges?.fieldChanged(); proposals = null; hostCompletions.clear()
        inlineOffers.clear()   // invalidate inflations as well as views from the field that was left
        super.onFinishInput()
    }

    private fun resetToolbarGesture() {
        val pressed = toolbarGesture
        toolbarGesture = null
        pressed?.cancel()
    }

    private fun resetFieldGestures() {
        resetToolbarGesture()
        if (::keyboardView.isInitialized) keyboardView.resetFieldGestures()
    }

    private fun toolbarPressChanged(gesture: ToolbarKeyGestures, time: Long?) {
        if (time != null) {
            val previous = toolbarGesture
            toolbarGesture = gesture
            if (previous !== gesture) previous?.finishFromOtherSurface(time, ::pointerOnScreen)
            keyboardView.finishFromOtherSurface(time, ::pointerOnScreen)
        } else if (toolbarGesture === gesture) {
            toolbarGesture = null
            updateCandidates()
        }
    }

    /**
     * D80: Android's autofill chips (a password manager's suggestions) in the bar, Android 11+. Android draws each chip
     * and fills the field itself when it is tapped: MolliKey only places the views and never sees what they fill in.
     */
    private var autofillChips: List<View> = emptyList()
    private val inlineOffers = InlineOffers<View> { chips ->
        autofillChips.forEach { (it.parent as? ViewGroup)?.removeView(it) }
        autofillChips = chips; shownBar = null
        if (::candidateRow.isInitialized) updateCandidates()
    }

    @androidx.annotation.RequiresApi(30)
    override fun onCreateInlineSuggestionsRequest(uiExtras: android.os.Bundle): android.view.inputmethod.InlineSuggestionsRequest {
        inlineOffers.clear()
        val dp = resources.displayMetrics.density
        val style = androidx.autofill.inline.UiVersions.newStylesBuilder()
            .addStyle(androidx.autofill.inline.v1.InlineSuggestionUi.newStyleBuilder().build()).build()
        val spec = android.widget.inline.InlinePresentationSpec.Builder(android.util.Size((44 * dp).toInt(), (32 * dp).toInt()),
            android.util.Size((240 * dp).toInt(), (44 * dp).toInt())).setStyle(style).build()
        return android.view.inputmethod.InlineSuggestionsRequest.Builder(listOf(spec)).setMaxSuggestionCount(3).build()
    }

    @androidx.annotation.RequiresApi(30)
    override fun onInlineSuggestionsResponse(response: android.view.inputmethod.InlineSuggestionsResponse): Boolean {
        val offered = response.inlineSuggestions
        val ready = inlineOffers.begin(offered.size)
        val size = android.util.Size(ViewGroup.LayoutParams.WRAP_CONTENT, (44 * resources.displayMetrics.density).toInt())
        offered.forEachIndexed { i, suggestion ->
            suggestion.inflate(this, size, mainExecutor) { v -> ready(i, v) }
        }
        return true
    }

    /** If the user moves the cursor away from an active composition, drop the composition rather than fight it. */
    override fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int, candidatesStart: Int, candidatesEnd: Int) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        val selectionChanged = (oldSelStart != oldSelEnd) != (newSelStart != newSelEnd)
        selStart = newSelStart; selEnd = newSelEnd
        if (oldSelStart != newSelStart || oldSelEnd != newSelEnd) { hostCompletions.clear(); shownBar = null }
        val s = session ?: return
        if (oldSelStart >= 0 && (oldSelStart != newSelStart || oldSelEnd != newSelEnd) && s.engine.composing.isEmpty()) {
            s.reconcileBehaviours()
        }
        if (selectionChanged) updateCandidates()   // D72: Copy/Cut come and go with a selection
        if (s.engine.composing.isNotEmpty() && candidatesStart == -1 && candidatesEnd == -1) s.abandonComposition()
        requestSuggestions()
        updateCandidates()
    }

    override fun onDisplayCompletions(completions: Array<out android.view.inputmethod.CompletionInfo>?) {
        hostCompletions.replace(if (suggestionsWanted() && !editor.isSensitive) completions.orEmpty().filter {
            !it.text.isNullOrBlank() && it.text.length <= 256 && (it.label?.length ?: 0) <= 256
        } else emptyList())
        shownBar = null // re-offering the same objects creates a new offer lifetime and new click actions
        if (::candidateRow.isInitialized) updateCandidates()
    }

    /** The providers: MolliKey's word engine (its word lists and the person's phrases) and the phone's spell checker (off until chosen). */
    private fun bridgesFor(generation: Int?, phrases: List<String>) {
        if (bridges != null && generation == bridgesFor) return
        val spell = spelling ?: AndroidSpellCheckerProvider(this).also { spelling = it }
        // Plugins (D56): other apps' providers, found again with each new configuration; used only if chosen.
        plugins.forEach { it.close() }
        plugins = dev.mollikey.app.bridge.PluginProvider.discover(this)
        bridges?.cancel()
        localWords?.close(); personalWorker?.close(); personalWords?.close()
        val local = dev.mollikey.core.bridge.BackgroundSuggestions(dev.mollikey.core.bridge.WordEngine({ tag -> runCatching { repo.words.lexicon(tag) }.getOrNull() }, phrases)).also { localWords = it }
        val personal = dev.mollikey.app.bridge.AndroidPersonalWords(this).also { personalWords = it }
        val native = dev.mollikey.core.bridge.BackgroundSuggestions(personal).also { personalWorker = it }
        val providers = listOf(local, native, spell) + plugins
        bridges = Bridges(providers, repo.bridgeSettings ?: BridgeSettings.defaults(providers))
        bridgesFor = generation
    }

    /** Whether this field wants suggestions at all: plain text that doesn't refuse them (not passwords, addresses, links). */
    private fun suggestionsWanted(): Boolean {
        val t = currentInputEditorInfo?.inputType ?: return false
        if (t and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT || t and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0) return false
        return t and InputType.TYPE_MASK_VARIATION !in NO_SUGGESTIONS
    }

    /** Whether the strip offers suggestions in this field (decided per field, so the keys don't jump while typing). */
    private fun offersSuggestions(): Boolean {
        val b = bridges ?: return false
        b.settings = repo.bridgeSettings ?: BridgeSettings.defaults(b.providers)   // the person's choices, read fresh
        return suggestionsWanted() && !editor.isSensitive && b.settings.choices.values.any { it.enabled }
    }

    /**
     * Ask the chosen providers for proposals for the word at the cursor. Only the text just before the cursor is read,
     * for this request, and the Bridge router passes each provider only what it declared; nothing is kept or logged.
     */
    private fun requestSuggestions() {
        val s = session ?: return
        val b = bridges ?: return
        if (s.engine.composing.isNotEmpty() || !offersSuggestions() || selStart != selEnd) {
            b.cancel()
            if (proposals != null) { proposals = null; updateCandidates() }
            return
        }
        val field = FieldContext(sensitive = editor.isSensitive, languageTag = s.state.languageProfileId?.let { s.bundle.languageProfiles[it]?.language })
        val before = currentInputConnection?.getTextBeforeCursor(64, 0)?.toString().orEmpty()
        learnFrom(before, field.languageTag)
        b.suggest(field, before) { p -> main.post { if (b === bridges && b.isCurrent(p) && isInputViewShown && offersSuggestions()) { proposals = p; updateCandidates() } } }
    }

    /** Where a word was last learned: each finished word counts once, however often suggestions are asked for. */
    private var learnedAt = -1

    /**
     * D49, opt-in: when a word has just been finished (the cursor follows a space or punctuation), count it and the
     * word before it, on this phone only. Never when learning is off, never in password or no-learning fields.
     */
    private fun learnFrom(before: String, languageTag: String?) {
        if (!repo.learnWords || editor.isSensitive || !suggestionsWanted() || languageTag == null) return
        if (before.isEmpty() || before.last().isLetterOrDigit() || selStart == learnedAt) return
        val words = Regex("[\\p{L}\\p{M}'’-]+").findAll(before).map { it.value }.toList()
        val word = words.lastOrNull() ?: return
        // Only the word that was just finished, not one far back.
        if (!before.trimEnd().endsWith(word)) return
        learnedAt = selStart
        runCatching { repo.words.learn(languageTag, word, words.getOrNull(words.size - 2)) }
    }

    // --- Notices in the bar --------------------------------------------------------------------------------------------

    private var notice: String? = null
    private val clearNotice = Runnable { notice = null; shownBar = null; updateCandidates() }

    /** A short message in the bar, for a few seconds: a tool that can't act says why, never a silent nothing. */
    private fun showNotice(message: String) {
        notice = message; shownBar = null
        main.removeCallbacks(clearNotice); main.postDelayed(clearNotice, NOTICE_MS)
        updateCandidates()
    }

    private fun switchKeyboard(keyboardId: String): Boolean {
        val active = repo.config.active()
        if (active.bundle.keyboards.none { it.id == keyboardId }) return false
        repo.selectedKeyboardId = keyboardId
        if (session?.keyboard?.id == keyboardId) {
            sessionKey = active.generation to keyboardId
            return true
        }
        closeToolsPanel()
        sessionKey = null
        if (::keyboardView.isInitialized) bindSession(newField = false)
        return true
    }

    // --- The tools panel (D54) -------------------------------------------------------------------------------------------

    private var toolsPanel: ToolsPanel? = null
    private var toolsBusy = false

    private fun openToolsPanel() {
        val s = session ?: return
        if (toolsPanel != null || !::keyboardView.isInitialized) return
        updateHeadroom(0)
        val style = s.keyboard.candidateStyle
        val h = keyboardView.height.takeIf { it > 0 } ?: (240 * resources.displayMetrics.density).toInt()
        val panelBg = parse(s.activeGroup.surface.background)
        val panelFg = contrastForeground(parse(style.foreground), panelBg)
        val panelAccent = toolsPanelAccent(panelBg, panelFg, parse(dev.mollikey.core.resolve.StyleResolver.DEFAULT_SELECTED.borderColor ?: style.foreground))
        lateinit var panel: ToolsPanel
        panel = ToolsPanel(this, panelFg, panelBg, panelAccent,
            onToggle = { tool, position -> toggleTool(tool.key, position) }, onClose = { closeToolsPanel() },
            onRun = { tool -> closeToolsPanel(); session?.runTool(tool.effect("tool-${tool.key}")) },
            onUndoBehaviour = { recovery ->
                if (toolsPanel === panel && panel.isAttachedToWindow) {
                    if (session?.undoBehaviour(recovery) == true) closeToolsPanel()
                    else panel.showBehaviours(session?.behaviourStatus().orEmpty())
                }
            },
            keyboards = s.bundle.keyboards.map { it.id to it.name },
            activeKeyboardId = s.keyboard.id,
            onSelectKeyboard = { id ->
                closeToolsPanel()
                session?.runTool(dev.mollikey.core.model.Effect.SetKeyboard("", id))
            })
        panel.showBehaviours(s.behaviourStatus())
        toolsPanel = panel
        keyboardView.visibility = View.GONE
        inputRoot?.addView(panel, 1, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h))
        refreshToolsPanel()
    }

    private fun closeToolsPanel() {
        val p = toolsPanel ?: return
        inputRoot?.removeView(p); toolsPanel = null
        if (::keyboardView.isInitialized) keyboardView.visibility = View.VISIBLE
    }

    /** Main thread only: the newest refresh, so an older read that finishes late can't show stale tools. */
    private var toolsRefreshSeq = 0

    /** What the bar has now, read off the main thread, then shown with whether a change is still being saved. */
    private fun refreshToolsPanel() {
        val kb = repo.selectedKeyboardId ?: session?.keyboard?.id ?: return
        val seq = ++toolsRefreshSeq
        Thread({
            val inBar = repo.config.barTools(kb).mapIndexedNotNull { i, (_, t) -> t?.let { it.key to i } }.toMap()
            main.post {
                if (seq == toolsRefreshSeq) toolsPanel?.apply { show(inBar, toolsBusy); showBehaviours(session?.behaviourStatus().orEmpty()) }
            }
        }, "MolliKey-tools").start()
    }

    /** Add or remove one tool; the change is saved and put on the keyboard at once (D46), and can be undone in MolliKey. */
    private fun toggleTool(key: String, position: Int?) {
        val kb = session?.keyboard?.id ?: return
        if (toolsBusy) return
        toolsBusy = true; refreshToolsPanel()
        Thread({
            val r = if (position == null) repo.config.addBarTool(kb, key) else repo.config.removeBarTool(kb, position)
            val said = when (r) {
                is dev.mollikey.core.config.EditResult.Applied -> {
                    val now = r.createdId ?: kb
                    val activated = repo.config.activateIfCurrent(r.state)
                    if (activated !is dev.mollikey.core.config.ActivateResult.Activated &&
                        repo.config.draftPublication(r.state) != dev.mollikey.core.config.DraftPublication.ON) {
                        "Your toolbar was saved, but the keyboard couldn't be updated."
                    } else if (now != kb) {
                        repo.selectedKeyboardId = now
                        "Your own keyboard, “${r.state.workspace?.keyboards?.firstOrNull { it.id == now }?.name ?: now}”, has this bar."
                    } else null
                }
                is dev.mollikey.core.config.EditResult.Rejected -> r.report.errors.firstOrNull()?.message ?: "Not changed"
                is dev.mollikey.core.config.EditResult.Unavailable -> r.message
            }
            main.post {
                toolsBusy = false
                sessionKey = null; bindSession(newField = false)
                refreshToolsPanel()
                said?.let { showNotice(it) }
            }
        }, "MolliKey-tools").start()
    }

    /** D72: whether the field holds no text at all (only lengths are asked for, never the text itself). */
    private fun fieldIsEmpty(): Boolean {
        val ic = currentInputConnection ?: return false
        return ic.getTextBeforeCursor(1, 0).isNullOrEmpty() && ic.getTextAfterCursor(1, 0).isNullOrEmpty()
    }

    /** The strip: the composition's candidates while composing, otherwise this field's proposals (AssistSurface). */
    private fun updateCandidates() {
        // The captured chip stays in place until release, including when an action changes the candidate list.
        if (toolbarGesture != null) return
        val s = session ?: return
        toolsPanel?.showBehaviours(s.behaviourStatus())
        notice?.let { m ->
            if (shownBar != m) {
                shownBar = m; shownItems = emptyList(); candidateRow.removeAllViews()
                candidateRail.visibility = View.VISIBLE
                candidateBar.visibility = View.GONE
                hasSteppedToolbarTools = false
                updateToolbarPaging()
                val bg = parse(s.activeGroup.surface.background)
                val fg = contrastForeground(parse(s.keyboard.candidateStyle.foreground), bg)
                candidateRail.setBackgroundColor(bg)
                candidateNotice.setBackgroundColor(bg)
                candidateNotice.setTextColor(fg)
                candidateNotice.textSize = (s.keyboard.candidateStyle.fontSizeSp * 0.75f).coerceIn(13f, 16f)
                candidateNotice.textDirection = if (s.textDirection == TextDirection.RTL) View.TEXT_DIRECTION_RTL else View.TEXT_DIRECTION_LTR
                candidateNotice.text = m
                candidateNotice.visibility = View.VISIBLE
            }
            return
        }
        candidateNotice.visibility = View.GONE
        candidateBar.visibility = View.VISIBLE
        val composingMethod = s.state.languageProfileId?.let { s.bundle.languageProfiles[it]?.inputMethod }?.let { it != InputMethodKind.DIRECT } ?: false
        val toolbar = s.keyboard.toolbarGroupId?.let { s.keyboard.groups[it] }
        candidateRail.visibility = if (composingMethod || offersSuggestions() || toolbar != null || autofillChips.isNotEmpty()) View.VISIBLE else View.GONE
        val style = s.keyboard.candidateStyle
        val completions = hostCompletions.items.takeIf { s.engine.composing.isEmpty() && suggestionsWanted() && !editor.isSensitive }.orEmpty()
        if (completions.isNotEmpty()) {
            candidateRail.visibility = View.VISIBLE
            hasSteppedToolbarTools = false
            updateToolbarPaging()
            val stamp = listOf("host", completions, style, s.textDirection)
            if (shownBar != stamp) {
                shownBar = stamp; shownItems = emptyList(); candidateRow.removeAllViews()
                candidateBar.setBackgroundColor(parse(s.activeGroup.surface.background))
                candidateRow.layoutDirection = if (s.textDirection == TextDirection.RTL) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
                completions.forEach { completion ->
                    val accept = hostCompletions.action(completion) { currentInputConnection?.commitCompletion(it) == true }
                    candidateRow.addView(TextView(this).apply {
                        text = completion.label ?: completion.text; textSize = style.fontSizeSp
                        setTextColor(parse(style.foreground)); gravity = Gravity.CENTER; maxLines = 1
                        val pad = (12 * resources.displayMetrics.density).toInt(); setPadding(pad, 0, pad, 0)
                        minWidth = (48 * resources.displayMetrics.density).toInt(); minHeight = (44 * resources.displayMetrics.density).toInt()
                        contentDescription = "App completion: $text"
                        setOnClickListener {
                            if (!editor.isSensitive && suggestionsWanted()) {
                                if (accept()) { bridges?.cancel(); proposals = null }
                                else showNotice("This completion is no longer available")
                            }
                            updateCandidates()
                        }
                    })
                }
            }
            return
        }
        val items = AssistSurface.items(s.engine.composing.isNotEmpty(), s.engine.candidates, proposals)
        // Nothing to suggest: the bar is the toolbar (D50), after any recent copies (never in sensitive fields).
        val copies = if (items.isEmpty() && repo.clipboardChips && !editor.isSensitive) clips.current() else emptyList()
        // D72: the bar follows the moment (field empty, a selection, the last change), never every tool at once; read as
        // flags and lengths, never the text. What was just copied is offered by its own chip, so Paste needn't repeat it.
        val tools = if (items.isEmpty()) toolbar?.keys.orEmpty().let { keys ->
            dev.mollikey.core.bridge.BarContent.visible(keys, s.barMoments(fieldEmpty = fieldIsEmpty(), textSelected = selStart >= 0 && selStart != selEnd,
                justCopied = false), s.keyboard.barSteady)
        } else emptyList()
        hasSteppedToolbarTools = tools.any { key -> s.face(key).bindings.keys.any { it.stepDirection != null } }
        updateToolbarPaging()
        // Rebuild only when what is shown or its look changed, not on every key press.
        val styleKey = Triple(style, s.activeGroup.surface.background, s.textDirection)
        val bar = listOf(items, copies, tools.map { s.face(it) to s.status(it).availableTriggers }, autofillChips)
        if (bar != shownBar || styleKey != shownStyleKey) {
            shownBar = bar
            rebuildCandidates(s, style, styleKey, items)
            if (items.isEmpty()) { addAutofillChips(); addToolsAndCopies(s, style, copies, tools) }
        }
        showHighlight(s.highlightedCandidate.takeIf { items.firstOrNull() is AssistItem.Composition })
    }

    /** D80: autofill chips first: when a password manager has something for this field, that is the moment. */
    private fun addAutofillChips() = autofillChips.forEach { v -> (v.parent as? ViewGroup)?.removeView(v); candidateRow.addView(v) }

    /** Recent copies as chips (a tap pastes it: MolliKey edits the field), then the toolbar's keys, run as ordinary keys. */
    private fun addToolsAndCopies(s: KeyboardSession, style: Style, copies: List<RecentClips.Clip>, tools: List<dev.mollikey.core.compile.CompiledKey>) {
        val dp = resources.displayMetrics.density
        // Sized so a copy and the default seven tools fit across a phone (no tool pushed off the edge).
        val pad = (10 * dp).toInt(); val iconSize = (24 * dp).toInt()
        val rtl = s.textDirection == TextDirection.RTL
        // One family (D54): a tool is its symbol, drawn in the text colour; words only when there is no symbol.
        fun chip(label: String, said: String, dim: Boolean, symbol: String? = null, keepWords: Boolean = false, onTap: () -> Unit) = TextView(this).apply {
            val icon = dev.mollikey.app.ui.SymbolIcons.drawable(symbol, parse(style.foreground), rtl)?.apply { setBounds(0, 0, iconSize, iconSize) }
            text = if (icon != null && !keepWords) "" else label
            if (icon != null) { setCompoundDrawablesRelative(icon, null, null, null); compoundDrawablePadding = if (text.isEmpty()) 0 else (6 * dp).toInt() }
            textSize = style.fontSizeSp * 0.8f; setTextColor(parse(style.foreground)); alpha = if (dim) 0.45f else 1f
            setPadding(pad, 0, pad, 0); gravity = Gravity.CENTER; minHeight = (44 * dp).toInt()
            minWidth = (44 * dp).toInt(); contentDescription = said
            if (keepWords) { maxWidth = (104 * dp).toInt(); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
            setOnClickListener { onTap() }
        }.also { candidateRow.addView(it) }
        copies.forEach { c ->
            chip(c.preview, "Paste what you copied: " + c.preview, false, symbol = "clipboard", keepWords = true) {
                if (editor.isSensitive) return@chip
                editor.beginBatch(); try { editor.finishComposingText(); editor.commitText(c.text) } finally { editor.endBatch() }
            }
        }
        tools.forEach { key ->
            val face = s.face(key)
            val label = face.presentation.text ?: face.presentation.contentDescription ?: key.buttonId
            // An unavailable tool stays tappable: the session then says why it did nothing (voice typing not turned on).
            val view = chip(label, s.spokenLabel(key) ?: label, s.status(key).disabled, symbol = face.presentation.symbol) {
                s.pressFeedback(key); s.trigger(key, dev.mollikey.core.model.Trigger.TAP)
            }
            ToolbarKeyGestures(view, s, key, { session === s && isInputViewShown }, ::toolbarPressChanged,
                keyboardView::recordToolbarPopupAnchor, keyboardView::finishToolbarPopup)
        }
    }

    private fun rebuildCandidates(s: KeyboardSession, style: Style, styleKey: Any, items: List<AssistItem>) {
        shownItems = items; shownStyleKey = styleKey
        candidateBar.setBackgroundColor(parse(s.activeGroup.surface.background))
        toolbarPage.setBackgroundColor(parse(s.activeGroup.surface.background))
        toolbarPage.setTextColor(parse(style.foreground))
        candidateRow.removeAllViews()
        candidateRow.layoutDirection = if (s.textDirection == TextDirection.RTL) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        val pad = (14 * resources.displayMetrics.density).toInt()
        items.forEach { item ->
            candidateRow.addView(TextView(this).apply {
                this.text = item.text
                textSize = style.fontSizeSp
                setTextColor(parse(style.foreground))
                setPadding(pad, 0, pad, 0)
                gravity = Gravity.CENTER
                minHeight = (44 * resources.displayMetrics.density).toInt()
                when (item) {
                    is AssistItem.Composition -> {
                        contentDescription = "Candidate ${item.index + 1}: ${item.text}"
                        setOnClickListener { s.selectCandidate(item.index) }
                    }
                    is AssistItem.Proposal -> {
                        contentDescription = (if (item.suggestion.kind == Suggestion.Kind.CORRECTION) "Correction: " else "Suggestion: ") + item.text
                        // The Bridge applies the proposal's own edit, or refuses if it no longer fits; the strip decides nothing.
                        setOnClickListener { if (bridges?.accept(editor, item.proposals, item.index) == true) { proposals = null; updateCandidates() } }
                    }
                }
            })
        }
    }

    /** Marks the highlighted candidate with an underline (not colour alone) and keeps it scrolled into view. */
    private fun showHighlight(index: Int?) {
        for (i in 0 until candidateRow.childCount) {
            val v = candidateRow.getChildAt(i) as? TextView ?: continue   // an autofill chip is Android's own view (D80)
            val on = i == index
            if (v.isSelected == on && v.tag != null) continue
            v.isSelected = on; v.tag = on
            v.paintFlags = if (on) v.paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG else v.paintFlags and android.graphics.Paint.UNDERLINE_TEXT_FLAG.inv()
            v.setTypeface(null, if (on) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            if (on) candidateBar.post { candidateBar.requestChildRectangleOnScreen(v, android.graphics.Rect(0, 0, v.width, v.height), false) }
        }
    }

    private fun contrastForeground(preferred: Int, bg: Int): Int {
        val opaquePreferred = preferred or (0xFF shl 24)
        val opaqueBg = bg or (0xFF shl 24)
        if (ColorUtils.calculateContrast(opaquePreferred, opaqueBg) >= 4.5) return preferred
        val dark = 0xFF111114.toInt()
        val light = 0xFFF5F5F7.toInt()
        return if (ColorUtils.calculateContrast(dark, opaqueBg) >= ColorUtils.calculateContrast(light, opaqueBg)) dark else light
    }

    private fun toolsPanelAccent(bg: Int, fg: Int, preferred: Int): Int {
        val opaqueBg = bg or (0xFF shl 24)
        val opaquePref = preferred or (0xFF shl 24)
        if (ColorUtils.calculateContrast(opaquePref, opaqueBg) >= 4.5) return preferred
        val darkBlue = 0xFF1A56C4.toInt()
        val lightBlue = 0xFF7FB0FF.toInt()
        val candidates = if (ColorUtils.calculateLuminance(opaqueBg) > 0.18) {
            listOf(darkBlue, fg, lightBlue, Color.BLACK)
        } else {
            listOf(lightBlue, fg, darkBlue, Color.WHITE)
        }
        return candidates.firstOrNull { ColorUtils.calculateContrast(it or (0xFF shl 24), opaqueBg) >= 4.5 }
            ?: candidates.maxBy { ColorUtils.calculateContrast(it or (0xFF shl 24), opaqueBg) }
    }

    private fun parse(hex: String) = try { hex.toColorInt() } catch (e: IllegalArgumentException) { Color.BLACK }

    /** Plugin providers found for the current configuration (D56). */
    private var plugins: List<dev.mollikey.app.bridge.PluginProvider> = emptyList()

    override fun onDestroy() { localWords?.close(); personalWorker?.close(); personalWords?.close(); hostCompletions.clear(); inlineOffers.clear(); plugins.forEach { it.close() }; onScreen.close(); clips.stop(); activeSubscription?.cancel(); bridges?.cancel(); spelling?.close(); platform.destroy(); if (VariantBridge.ACTIVE) VariantBridge.detachIme(this); super.onDestroy() }

    companion object {
        private const val NOTICE_MS = 4000L
        private val NO_SUGGESTIONS = setOf(InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_URI)
    }
}
