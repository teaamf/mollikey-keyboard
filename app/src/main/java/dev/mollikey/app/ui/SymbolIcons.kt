package dev.mollikey.app.ui

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Assignment
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.KeyboardReturn
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.EmojiEmotions
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.KeyboardCapslock
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SpaceBar
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorNode
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.graphics.asAndroidPath

/**
 * D54: MolliKey's symbols ([dev.mollikey.core.model.KeySymbols]) as drawings, one family. The editor shows them as
 * Compose icons; the keyboard draws the same shapes with [SymbolDrawable], in the key's text colour.
 */
object SymbolIcons {
    private val map: Map<String, ImageVector> by lazy {
        mapOf(
            "tools" to Icons.Filled.GridView, "info" to Icons.Filled.Info, "undo" to Icons.AutoMirrored.Filled.Undo, "redo" to Icons.AutoMirrored.Filled.Redo,
            "paste" to Icons.Filled.ContentPaste, "copy" to Icons.Filled.ContentCopy, "cut" to Icons.Filled.ContentCut,
            "select-all" to Icons.Filled.SelectAll, "mic" to Icons.Filled.Mic, "settings" to Icons.Filled.Settings,
            "keyboard" to Icons.Filled.Keyboard, "next-keyboard" to Icons.Filled.SwapHoriz,
            "backspace" to Icons.AutoMirrored.Filled.Backspace, "return" to Icons.AutoMirrored.Filled.KeyboardReturn,
            "caps" to Icons.Filled.KeyboardCapslock, "space-bar" to Icons.Filled.SpaceBar, "globe" to Icons.Filled.Language,
            "smiley" to Icons.Filled.EmojiEmotions, "clipboard" to Icons.AutoMirrored.Filled.Assignment, "search" to Icons.Filled.Search,
            "send" to Icons.AutoMirrored.Filled.Send, "left" to Icons.AutoMirrored.Filled.KeyboardArrowLeft,
            "right" to Icons.AutoMirrored.Filled.KeyboardArrowRight, "up" to Icons.Filled.KeyboardArrowUp,
            "down" to Icons.Filled.KeyboardArrowDown, "house" to Icons.Filled.Home, "close" to Icons.Filled.Close, "add" to Icons.Filled.Add, "edit" to Icons.Filled.Edit,
        )
    }

    fun vector(name: String?): ImageVector? = name?.let { map[it] }

    /** A drawable of [name] in [color], or null for a name this app has no drawing for (the key's words show instead). */
    fun drawable(name: String?, color: Int, rtl: Boolean = false): Drawable? = vector(name)?.let { SymbolDrawable(it, color, rtl) }
}

/** An [ImageVector] drawn on an Android canvas: its paths, filled in one colour, scaled to the bounds. */
class SymbolDrawable(private val vector: ImageVector, color: Int, private val rtl: Boolean) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.FILL }
    private val paths: List<android.graphics.Path> = buildList { collect(vector.root, this) }

    private fun collect(node: VectorNode, into: MutableList<android.graphics.Path>) {
        when (node) {
            is VectorGroup -> node.forEach { collect(it, into) }
            is VectorPath -> into += PathParser().addPathNodes(node.pathData).toPath().asAndroidPath().apply {
                fillType = if (node.pathFillType == androidx.compose.ui.graphics.PathFillType.EvenOdd) android.graphics.Path.FillType.EVEN_ODD
                else android.graphics.Path.FillType.WINDING
            }
        }
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val m = Matrix().apply {
            setScale(b.width() / vector.viewportWidth, b.height() / vector.viewportHeight)
            // Right-to-left text mirrors the arrows that point "back" and "forward" (undo, send…), as the icons themselves ask.
            if (rtl && vector.autoMirror) postScale(-1f, 1f, b.width() / 2f, 0f)
            postTranslate(b.left.toFloat(), b.top.toFloat())
        }
        for (p in paths) { val t = android.graphics.Path(p); t.transform(m); canvas.drawPath(t, paint) }
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    override fun getIntrinsicWidth() = -1
    override fun getIntrinsicHeight() = -1
}
