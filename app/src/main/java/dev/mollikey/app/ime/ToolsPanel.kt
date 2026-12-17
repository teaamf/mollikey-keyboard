package dev.mollikey.app.ime

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.isNotEmpty
import androidx.core.view.isVisible
import dev.mollikey.app.ui.SymbolIcons
import dev.mollikey.app.R
import dev.mollikey.app.VariantBridge
import dev.mollikey.core.model.BarTools
import dev.mollikey.core.runtime.BehaviourRecovery
import dev.mollikey.core.runtime.BehaviourStatus

/**
 * D54: the bar's tools, shown in place of the keys (as other keyboards do). Every tool MolliKey has, each as its symbol
 * and name; the ones in the bar are marked, and a tap adds or removes one. Closing brings the keys back.
 * Pure view: what is in the bar and what a tap does are the service's (through ConfigurationService).
 */
class ToolsPanel(
    context: Context,
    private val fg: Int,
    private val bg: Int,
    private val accent: Int,
    private val onToggle: (BarTools.Tool, Int?) -> Unit,
    private val onClose: () -> Unit,
    /** D72: a tap runs the tool (More holds every tool); the pencil switches to choosing what the bar may show. */
    private val onRun: (BarTools.Tool) -> Unit = {},
    private val onUndoBehaviour: (BehaviourRecovery) -> Unit = {},
    private val keyboards: List<Pair<String, String>> = emptyList(),
    private val activeKeyboardId: String? = null,
    private val onSelectKeyboard: (String) -> Unit = {},
) : LinearLayout(context) {
    private var editing = false
    private var showingHelp = false
    private var behaviours = emptyList<BehaviourStatus>()
    private var lastInBar: Map<String, Int> = emptyMap(); private var lastBusy = false
    private var title: TextView
    private var editButton: TextView
    private var helpButton: TextView
    private val dp = resources.displayMetrics.density
    private val keyboardStrip = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding((12 * dp).toInt(), 0, (12 * dp).toInt(), 0)
    }
    private val keyboardScroll = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        addView(keyboardStrip)
    }
    private val grid = GridLayout(context).apply { columnCount = 4; useDefaultMargins = false }
    private val helpBody = LinearLayout(context).apply { orientation = VERTICAL; setPadding(0, 0, 0, (8 * dp).toInt()) }

    /** Layout tools can construct a preview; the IME supplies the resolved colours and live callbacks. */
    constructor(context: Context) : this(context, Color.WHITE, Color.BLACK, 0xFF2B5CC2.toInt(), { _, _ -> }, {}, {})

    init {
        orientation = VERTICAL
        setBackgroundColor(bg)
        addView(LinearLayout(context).apply {
            orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(symbolButton("close", "Back to the keys") { onClose() })
            addView(TextView(context).apply {
                setTextColor(fg); textSize = 16f
                setPadding((8 * dp).toInt(), 0, 0, 0)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                isFocusable = false; if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
            }.also { title = it }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(symbolButton("info", context.getString(R.string.typing_help)) {
                showingHelp = !showingHelp
                if (showingHelp) editing = false
                show(lastInBar, lastBusy)
            }.also { helpButton = it })
            addView(symbolButton("edit", "Choose the bar's tools") {
                editing = if (showingHelp) true else !editing
                showingHelp = false
                show(lastInBar, lastBusy)
            }.also { editButton = it })
        })
        addView(ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            isScrollbarFadingEnabled = false
            addView(LinearLayout(context).apply {
                orientation = VERTICAL; addView(keyboardScroll); addView(grid); addView(helpBody)
            })
        }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if ((w != oldw || h != oldh) && w > 0 && h > 0 && grid.isNotEmpty()) {
            post { show(lastInBar, lastBusy) }
        }
    }

    /** [inBar]: for each catalog tool in the bar, its position there. */
    fun show(inBar: Map<String, Int>, busy: Boolean) {
        lastInBar = inBar; lastBusy = busy
        grid.removeAllViews()
        // Words only while choosing the bar's tools or viewing help; otherwise the tools speak for themselves.
        if (showingHelp) title.setText(R.string.typing_help_session) else if (editing) title.setText(R.string.bar_tools) else title.text = ""
        editButton.visibility = VISIBLE
        helpButton.visibility = VISIBLE
        styleHeaderButton(editButton, "edit", active = editing)
        styleHeaderButton(helpButton, "info", active = showingHelp)
        editButton.contentDescription = if (editing) "Done choosing tools" else "Choose the bar's tools"
        helpButton.contentDescription = if (showingHelp) "Back to tools" else context.getString(R.string.typing_help)
        keyboardScroll.visibility = if (editing || showingHelp || keyboards.size <= 1) GONE else VISIBLE
        if (keyboardScroll.isVisible) showKeyboards(busy)
        grid.visibility = if (showingHelp) GONE else VISIBLE
        helpBody.visibility = if (showingHelp) VISIBLE else GONE
        if (showingHelp) showHelp()
        // The panel's own tool is always there: it is how you got here.
        val tools = BarTools.catalog.filter { it.key != "tools" }
        val panelW = width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val cols = if (isLandscape || (panelW / 5f) >= 64f * dp) 5 else 4
        grid.columnCount = cols
        val rows = (tools.size + cols - 1) / cols
        val panelH = height.takeIf { it > 0 } ?: layoutParams?.height?.takeIf { it > 0 } ?: (206f * dp).toInt()
        val headerH = (48f * dp).toInt()
        val stripH = if (keyboardScroll.isVisible) (48f * dp).toInt() else 0
        val availGridH = (panelH - headerH - stripH).coerceAtLeast((48f * dp).toInt())
        val tileH = if (rows * (56f * dp) <= availGridH) {
            minOf((64f * dp).toInt(), availGridH / rows)
        } else {
            maxOf((48f * dp).toInt(), availGridH / rows)
        }
        val tileW = panelW / cols
        for (t in tools) {
            val pos = inBar[t.key]
            val tap: () -> Unit = if (editing) { { onToggle(t, pos) } } else { { onRun(t) } }
            grid.addView(tile(t, editing && pos != null, busy && editing, tileH, tap), GridLayout.LayoutParams().apply { width = tileW; height = tileH })
        }
    }

    fun showBehaviours(status: List<BehaviourStatus>) {
        if (behaviours == status) return
        behaviours = status
        if (showingHelp) showHelp()
    }

    private fun showKeyboards(busy: Boolean) {
        keyboardStrip.removeAllViews()
        val padH = (14 * dp).toInt()
        val padV = (8 * dp).toInt()
        val gap = (8 * dp).toInt()
        keyboards.forEachIndexed { index, (id, name) ->
            val current = id == activeKeyboardId
            keyboardStrip.addView(TextView(context).apply {
                text = name
                textSize = 14f
                setTextColor(if (current) bg else fg)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 18 * dp
                    setColor(if (current) accent else Color.TRANSPARENT)
                    setStroke((1.5f * dp).toInt().coerceAtLeast(1), if (current) accent else (fg and 0x00FFFFFF) or 0xB3000000.toInt())
                }
                setPadding(padH, padV, padH, padV)
                gravity = Gravity.CENTER
                minHeight = (48 * dp).toInt()
                minWidth = (48 * dp).toInt()
                isSelected = current
                isEnabled = !busy
                alpha = if (busy) 0.6f else 1f
                isClickable = true
                isFocusable = true
                contentDescription = if (current) "$name, current keyboard" else "Switch to $name"
                setOnClickListener { if (!busy) onSelectKeyboard(id) }
            }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                if (index < keyboards.lastIndex) marginEnd = gap
            })
        }
    }

    private fun showHelp() {
        helpBody.removeAllViews()
        val pad = (12 * dp).toInt()
        fun label(value: CharSequence) = TextView(context).apply {
            text = value; setTextColor(fg); textSize = 16f; setPadding(pad, (4 * dp).toInt(), pad, (4 * dp).toInt())
        }
        if (behaviours.isEmpty()) helpBody.addView(label(context.getString(R.string.typing_help_off)))
        for (status in behaviours) {
            helpBody.addView(label(status.name).apply { if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true })
            helpBody.addView(label(context.getString(R.string.typing_help_counts, status.count.acted, status.count.overridden)))
            status.recovery?.let { recovery ->
                helpBody.addView(label(context.getString(R.string.typing_help_next_key)))
                helpBody.addView(label(context.getString(R.string.undo_typing_help, status.name)).apply {
                    setTextColor(accent); minHeight = (48 * dp).toInt(); gravity = Gravity.CENTER_VERTICAL
                    isClickable = true; isFocusable = true; contentDescription = text
                    setOnClickListener { onUndoBehaviour(recovery) }
                })
            }
        }
    }

    private fun tile(t: BarTools.Tool, on: Boolean, busy: Boolean, tileH: Int, tap: () -> Unit) = LinearLayout(context).apply {
        orientation = VERTICAL; gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
        setPadding(0, (2 * dp).toInt(), 0, 0)
        isEnabled = !busy; alpha = if (busy) 0.6f else 1f
        val iconBox = if (tileH >= (62f * dp).toInt()) (36f * dp).toInt() else (28f * dp).toInt()
        val inset = if (tileH >= (62f * dp).toInt()) (8f * dp).toInt() else (5f * dp).toInt()
        addView(View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (on) accent else Color.TRANSPARENT)
                setStroke((1.5f * dp).toInt().coerceAtLeast(1), if (on) accent else (fg and 0x00FFFFFF) or 0xB3000000.toInt())
            }
            foreground = SymbolIcons.drawable(t.symbol, if (on) bg else fg)?.let { d ->
                android.graphics.drawable.InsetDrawable(d, inset)
            }
        }, LayoutParams(iconBox, iconBox))
        addView(TextView(context).apply {
            text = t.said; setTextColor(fg); gravity = Gravity.CENTER
            maxLines = 2
            includeFontPadding = false
            setLineSpacing(0f, 0.92f)
            ellipsize = TextUtils.TruncateAt.END
            setPadding((2 * dp).toInt(), (2 * dp).toInt(), (2 * dp).toInt(), (3 * dp).toInt())
            setAutoSizeTextTypeUniformWithConfiguration(7, 12, 1, TypedValue.COMPLEX_UNIT_SP)
        }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        // One spoken control: the tool's name and whether it is in the bar.
        contentDescription = if (!editing) t.said else t.said + if (on) ", in the bar" else ", not in the bar"
        isClickable = true; isFocusable = true
        if (editing) accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.isCheckable = true
                AccessibilityNodeInfoCompat.wrap(info).setChecked(if (on) AccessibilityNodeInfoCompat.CHECKED_STATE_TRUE else AccessibilityNodeInfoCompat.CHECKED_STATE_FALSE)
            }
        }
        setOnClickListener { if (!busy) tap() }
    }

    private fun styleHeaderButton(button: TextView, symbol: String, active: Boolean) {
        val tint = if (active) accent else fg
        val d = SymbolIcons.drawable(symbol, tint)?.apply { setBounds(0, 0, (24 * dp).toInt(), (24 * dp).toInt()) }
        button.setCompoundDrawablesRelative(d, null, null, null)
        button.isSelected = active
    }

    private fun symbolButton(symbol: String, said: String, tap: () -> Unit) = TextView(context).apply {
        val d = SymbolIcons.drawable(symbol, fg)?.apply { setBounds(0, 0, (24 * dp).toInt(), (24 * dp).toInt()) }
        setCompoundDrawablesRelative(d, null, null, null)
        val pad = (12 * dp).toInt(); setPadding(pad, pad, pad, pad)
        minWidth = (48 * dp).toInt(); minHeight = (48 * dp).toInt()
        contentDescription = said; isClickable = true; isFocusable = true; setOnClickListener { tap() }
    }

    init {
        if (VariantBridge.ACTIVE) {
            VariantBridge.attachToolsPanel(
                this,
                VariantBridge.ToolsPanelProbe(
                    toggleEditing = { editing = !editing; show(lastInBar, lastBusy) },
                    tap = { name ->
                        (0 until grid.childCount).map { grid.getChildAt(it) }
                            .firstOrNull { it.contentDescription.toString().substringBefore(",") == name }?.performClick()
                    },
                    tiles = {
                        (0 until grid.childCount).map { i ->
                            val d = grid.getChildAt(i).contentDescription.toString()
                            d.substringBefore(",") to d.endsWith(", in the bar")
                        }
                    },
                    keyboardChipCenter = { name ->
                        if (keyboardScroll.visibility != VISIBLE) null
                        else {
                            var found: Pair<Float, Float>? = null
                            for (i in 0 until keyboardStrip.childCount) {
                                val v = keyboardStrip.getChildAt(i) as? TextView ?: continue
                                if (v.text.toString() == name && v.isShown && v.width > 0) {
                                    val loc = IntArray(2); v.getLocationOnScreen(loc)
                                    found = loc[0] + v.width / 2f to loc[1] + v.height / 2f
                                    break
                                }
                            }
                            found
                        }
                    },
                ),
            )
        }
    }
}
