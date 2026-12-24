package app.pervestiga.ui

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.defaultScrollbarStyle
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.v2.ScrollbarAdapter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.awtEventOrNull
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.pervestiga.core.KeyPress
import app.pervestiga.core.Screen
import app.pervestiga.core.TextLook
import app.pervestiga.core.Tty
import app.pervestiga.core.keyBytes
import app.pervestiga.core.reachable
import app.pervestiga.core.signs
import app.pervestiga.desktop.Shell
import kotlinx.coroutines.delay
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

private typealias VK = java.awt.event.KeyEvent

// A terminal's screen: a grid of cells, each letter in its own, with the keys and the mouse going to the program in it.

/** Of the letters' own height, so that a drawing's lines meet from row to row. */
private val GRID = TextStyle(fontFamily = Type.mono, fontSize = 13.sp, lineHeight = 1.32.em, fontFeatureSettings = "calt 0, liga 0")

/** One place on the screen; the row counted from the terminal's first, also when that is long gone. */
private data class Place(val row: Long, val column: Int) : Comparable<Place> {
    override fun compareTo(other: Place) = compareValuesBy(this, other, { it.row }, { it.column })
}

/** Letters of one look, from one cell on. */
private class Piece(val column: Int, val cells: Int, val text: String, val look: TextLook)

/** What is drawn: the rows in view, and the cursor. */
private class View(val first: Int, val lost: Long, val height: Int, val rows: List<Screen.Seen>, val pieces: List<List<Piece>>, val caret: Pair<Int, Int>?, val whole: Boolean)

private fun pieces(r: Screen.Seen): List<Piece> {
    val out = mutableListOf<Piece>()
    var c = 0
    while (c < r.ch.size) {
        val from = c
        val look = r.look[c]
        // Letters the terminal's own font may not have are as wide as another font makes them: each is put in its place by itself.
        fun plain(k: Int) = r.ch[k].length == 1 && r.ch[k][0] < '\u2000'
        if (plain(c)) while (c < r.ch.size && plain(c) && r.look[c] == look) c++
        else { c++; while (c < r.ch.size && r.ch[c].isEmpty()) c++ }
        val text = (from until c).joinToString("") { r.ch[it] }
        if (!look.hidden && (text.isNotBlank() || look.bg != null || look.inverse || look.underline || look.strike)) out += Piece(from, c - from, signs(text), look)
    }
    return out
}

private fun clipboard(): String? = runCatching { Toolkit.getDefaultToolkit().systemClipboard.getData(DataFlavor.stringFlavor) as? String }.getOrNull()
private fun copy(text: String) { runCatching { Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null) } }

/** A key as a program in a terminal knows it. */
private fun named(code: Int): String? = when (code) {
    VK.VK_ENTER -> "Enter"
    VK.VK_TAB -> "Tab"
    VK.VK_ESCAPE -> "Escape"
    VK.VK_BACK_SPACE -> "Backspace"
    VK.VK_DELETE -> "Delete"
    VK.VK_INSERT -> "Insert"
    VK.VK_UP, VK.VK_KP_UP -> "ArrowUp"
    VK.VK_DOWN, VK.VK_KP_DOWN -> "ArrowDown"
    VK.VK_LEFT, VK.VK_KP_LEFT -> "ArrowLeft"
    VK.VK_RIGHT, VK.VK_KP_RIGHT -> "ArrowRight"
    VK.VK_HOME -> "Home"
    VK.VK_END -> "End"
    VK.VK_PAGE_UP -> "PageUp"
    VK.VK_PAGE_DOWN -> "PageDown"
    in VK.VK_F1..VK.VK_F12 -> "F${code - VK.VK_F1 + 1}"
    else -> null
}

private val ON_MAC = System.getProperty("os.name").startsWith("Mac")
private val ON_WINDOWS = System.getProperty("os.name").startsWith("Windows")

/** What the user does with the text itself, as in the system's own terminal; null: the key is the program's. */
internal enum class TextKey { Copy, Paste, All }
internal fun textKey(code: Int, ctrl: Boolean, shift: Boolean, alt: Boolean, meta: Boolean, selected: Boolean, mac: Boolean = ON_MAC, windows: Boolean = ON_WINDOWS): TextKey? {
    val c = code.toChar()
    return when {
        mac -> if (!meta) null else when (c) { 'C' -> TextKey.Copy; 'V' -> TextKey.Paste; 'A' -> TextKey.All; else -> null }
        alt || meta -> null
        code == VK.VK_INSERT -> if (shift && !ctrl) TextKey.Paste else if (ctrl && !shift) TextKey.Copy else null
        !ctrl -> null
        shift -> when (c) { 'C' -> TextKey.Copy; 'V' -> TextKey.Paste; 'A' -> TextKey.All; else -> null }
        // Ctrl C stops a program, unless something is selected: then it can only be meant for that.
        windows -> when { c == 'C' && selected -> TextKey.Copy; c == 'V' -> TextKey.Paste; else -> null }
        else -> null
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TerminalView(
    shell: Shell, focus: FocusRequester,
    /** The keys go to it as soon as it is there. */ asked: Boolean, onTaken: () -> Unit, onFocus: (Boolean) -> Unit,
    modifier: Modifier = Modifier, /** Keys that are the window's: true when it took one. */ onKey: (KeyEvent) -> Boolean = { false },
) {
    val tokens = t
    val measurer = rememberTextMeasurer(cacheSize = 2_048)
    BoxWithConstraints(modifier.takesFiles { files -> shell.paste(files.joinToString(" ") { if (' ' in it.path) "\"${it.path}\"" else it.path }); focus.requestFocus() }.background(tokens.shell).padding(start = 12.dp, top = 8.dp, bottom = 4.dp).clipToBounds()) {
        val one = remember(measurer, density()) { measurer.measure("M".repeat(20), GRID).size }
        val w = one.width / 20f
        val h = one.height.toFloat()
        val wide = constraints.maxWidth
        val columns = floor((wide - 12) / w).toInt().coerceIn(2, 500)
        val lines = floor(constraints.maxHeight / h).toInt().coerceIn(2, 300)
        LaunchedEffect(shell, columns, lines) { delay(if (shell.sized) 60 else 0); shell.resize(Tty(columns, lines)) }

        var tick by remember(shell) { mutableStateOf(-1L) }
        LaunchedEffect(shell) { shell.drawn.collect { tick = it; delay(16) } }
        /** The first row in view when the user has gone up; null: the end, which stays in view as more comes. */
        var up by remember(shell) { mutableStateOf<Long?>(null) }
        var from by remember(shell) { mutableStateOf<Place?>(null) }
        var to by remember(shell) { mutableStateOf<Place?>(null) }
        val picked = from?.let { a -> to?.let { b -> if (a == b) null else if (a < b) a to b else b to a } }
        var focused by remember { mutableStateOf(false) }

        val view = remember(shell, tick, up, lines) {
            synchronized(shell.screen) {
                val s = shell.screen
                val end = maxOf(0, s.height - lines)
                val first = up?.let { (it - s.lost).coerceIn(0L, end.toLong()).toInt() } ?: end
                val rows = s.rows(first, first + lines)
                View(first, s.lost, s.height, rows, rows.map(::pieces), if (s.cursorShown) s.caretRow - first to s.cursorColumn else null, s.whole)
            }
        }
        // Text a program copied is on the clipboard, as in any terminal.
        LaunchedEffect(tick) { synchronized(shell.screen) { shell.screen.copied.also { shell.screen.copied = null } }?.let(::copy) }

        fun scroll(by: Int) {
            val end = maxOf(0, view.height - lines)
            val next = (view.first + by).coerceIn(0, end)
            up = if (next >= end) null else view.lost + next
        }
        fun take(): String? = picked?.let { (a, b) -> synchronized(shell.screen) { val s = shell.screen; s.text((a.row - s.lost).toInt(), a.column, (b.row - s.lost).toInt(), b.column) } }
        fun textKey(k: TextKey) = when (k) {
            TextKey.Copy -> { take()?.let(::copy); from = null; to = null }
            TextKey.Paste -> { up = null; clipboard()?.let(shell::paste) ?: Unit }
            TextKey.All -> { from = Place(view.lost, 0); to = Place(view.lost + view.height - 1, columns) }
        }
        fun type(s: String) { up = null; from = null; to = null; shell.type(s) }

        fun pressed(e: KeyEvent): Boolean {
            // A letter, as the user's keyboard writes it.
            (e.awtEventOrNull?.takeIf { it.id == VK.KEY_TYPED })?.let { k ->
                if (k.keyChar == VK.CHAR_UNDEFINED || k.keyChar.isISOControl() || k.isMetaDown || (k.isControlDown || k.isAltDown && !ON_MAC) && !k.isAltGraphDown) return true
                type(k.keyChar.toString())
                return true
            }
            if (e.type != KeyEventType.KeyDown) return false
            if (onKey(e)) return true
            val code = e.key.nativeKeyCode
            textKey(code, e.isCtrlPressed, e.isShiftPressed, e.isAltPressed, e.isMetaPressed, picked != null)?.let { textKey(it); return true }
            val name = named(code)
            if (e.isShiftPressed && !view.whole && (name == "PageUp" || name == "PageDown")) { scroll(if (name == "PageUp") -(lines - 1) else lines - 1); return true }
            // A letter some keyboards write with AltGr, or a Mac's with Option, is a letter.
            val letter = e.awtEventOrNull?.isAltGraphDown == true || ON_MAC && e.isAltPressed && !e.isCtrlPressed
            if (name == null && (letter || !e.isCtrlPressed && !e.isAltPressed)) return e.isMetaPressed
            val key = name ?: code.takeIf { it in 32..126 }?.toChar()?.lowercaseChar()?.toString() ?: return e.isCtrlPressed
            val app = synchronized(shell.screen) { shell.screen.appKeys }
            keyBytes(KeyPress(key, e.isCtrlPressed, e.isAltPressed, e.isShiftPressed), app)?.let(::type)
            return true
        }

        fun place(at: Offset) = Place(view.lost + view.first + floor(at.y / h).toInt().coerceIn(0, lines - 1), floor(at.x / w).toInt().coerceIn(0, columns - 1))
        fun cell(p: Place) = view.rows.getOrNull((p.row - view.lost - view.first).toInt())
        fun link(at: Offset): String? = place(at).let { p -> cell(p)?.look?.getOrNull(p.column)?.link }
        var hand by remember { mutableStateOf(false) }
        var menu by remember { mutableStateOf<DpOffset?>(null) }

        // What the mouse does goes with what is on the screen now; the hand on it stays the same.
        val mouse = rememberUpdatedState(object {
            var click = 0L to Place(0, 0)
            fun down(at: Offset, shift: Boolean, others: Boolean) {
                focus.requestFocus()
                val p = place(at)
                val screen = shell.screen
                if (!shift && !others) synchronized(screen) { screen.click((p.row - screen.lost - (screen.height - lines)).toInt(), p.column) }?.let { shell.type(it); from = null; to = null; return }
                if (shift && from != null) { to = p; return }
                from = p; to = p
            }
            fun double(at: Offset, whole: Boolean) {
                val p = place(at)
                val r = cell(p) ?: return
                if (whole) { from = p.copy(column = 0); to = p.copy(column = columns); return }
                fun word(c: Int) = r.ch[c].isEmpty() || r.ch[c].let { !it.isBlank() && it[0] !in "\"'`()[]{}<>|,;" }
                if (!word(p.column)) return
                var a = p.column
                var b = p.column
                while (a > 0 && word(a - 1)) a--
                while (b < columns - 1 && word(b + 1)) b++
                from = p.copy(column = a); to = p.copy(column = b + 1)
            }
            fun drag(at: Offset) {
                if (from == null) return
                if (at.y < 0) scroll(-1) else if (at.y > lines * h) scroll(1)
                // Half a letter on is that letter taken.
                to = place(at).let { p -> if (at.x / w - p.column > 0.5f) p.copy(column = p.column + 1) else p }
            }
            fun wheel(at: Offset, by: Float) {
                val n = if (by < 0) floor(by * 3).toInt() else ceil(by * 3).toInt()
                val p = place(at)
                val said = synchronized(shell.screen) { shell.screen.wheel(n, (p.row - shell.screen.lost - (shell.screen.height - lines)).toInt(), p.column) }
                if (said != null) shell.type(said) else scroll(n)
            }
            fun over(at: Offset) { hand = link(at) != null }
            fun open(at: Offset) { link(at)?.let { openOutside(reachable(it)) } }
        })

        Box(
            Modifier.fillMaxSize().pointerHoverIcon(if (hand) PointerIcon.Hand else PointerIcon.Text).pointerInput(shell) {
                var pressedAt: Offset? = null
                var last = 0L
                var clicks = 0
                awaitPointerEventScope {
                    while (true) {
                        val e = awaitPointerEvent()
                        val c = e.changes.first()
                        val m = mouse.value
                        val held = e.keyboardModifiers.isCtrlPressed || e.keyboardModifiers.isMetaPressed
                        when (e.type) {
                            PointerEventType.Press -> when (e.button) {
                                PointerButton.Primary -> {
                                    clicks = if (c.uptimeMillis - last < 400 && pressedAt?.let { (it - c.position).getDistance() < 6 } == true) clicks + 1 else 1
                                    last = c.uptimeMillis
                                    pressedAt = c.position
                                    if (clicks == 1) m.down(c.position, e.keyboardModifiers.isShiftPressed, held) else m.double(c.position, clicks > 2)
                                }
                                PointerButton.Secondary -> menu = DpOffset(c.position.x.toDp(), c.position.y.toDp())
                                else -> Unit
                            }
                            PointerEventType.Move -> if (e.buttons.isPrimaryPressed) { if (clicks == 1 && pressedAt?.let { (it - c.position).getDistance() > 3 } == true) m.drag(c.position) } else m.over(c.position)
                            PointerEventType.Release -> if (e.button == PointerButton.Primary && clicks == 1 && pressedAt?.let { (it - c.position).getDistance() <= 3 } == true) {
                                // A program that takes the mouse has the click; with Ctrl it is the link's all the same.
                                if (held || !synchronized(shell.screen) { shell.screen.mouse }) m.open(c.position)
                            }
                            PointerEventType.Scroll -> m.wheel(c.position, c.scrollDelta.y)
                            PointerEventType.Exit -> hand = false
                            else -> Unit
                        }
                        e.changes.forEach { it.consume() }
                    }
                }
            }.drawBehind { grid(view, picked, measurer, tokens, w, h, columns, focused) },
        ) {
            // Words that are put together before they are written (日本語) come through a field of the system's.
            var field by remember(shell) { mutableStateOf(TextFieldValue("")) }
            var had by remember(shell) { mutableStateOf(0) }
            LaunchedEffect(field) { if (field.composition == null && field.text.isNotEmpty()) { field = TextFieldValue(""); had = 0 } }
            val caret = view.caret
            BasicTextField(
                field,
                { v ->
                    field = v
                    if (v.composition == null) { v.text.drop(had).takeIf { it.isNotEmpty() }?.let { type(it.replace('\n', '\r')) }; had = v.text.length }
                },
                Modifier.offset { IntOffset(((caret?.second ?: 0) * w).toInt(), ((caret?.first ?: 0).coerceIn(0, lines - 1) * h).toInt()) }
                    .widthIn(min = 2.dp).background(if (field.composition == null) Color.Transparent else tokens.tint)
                    .focusRequester(focus).onFocusChanged { if (focused != it.isFocused) { focused = it.isFocused; onFocus(focused) } }
                    .onPreviewKeyEvent(::pressed).semantics { contentDescription = "Terminal ${shell.number}" },
                textStyle = GRID.copy(color = if (field.composition == null) Color.Transparent else tokens.fg), cursorBrush = SolidColor(Color.Transparent), singleLine = true,
            )
            Box(Modifier.offset(menu?.x ?: 0.dp, menu?.y ?: 0.dp)) {
                Menu(menu != null, { menu = null }) {
                    val mod = if (ON_MAC) "⌘" else if (ON_WINDOWS) "Ctrl " else "Ctrl Shift "
                    MenuRow("Copy", { menu = null; textKey(TextKey.Copy) }, "${mod}C", enabled = picked != null)
                    MenuRow("Paste", { menu = null; textKey(TextKey.Paste); focus.requestFocus() }, "${mod}V")
                    MenuRow("Select all", { menu = null; textKey(TextKey.All) }, if (ON_MAC) "⌘A" else "Ctrl Shift A")
                }
            }
        }
        // How far up the user is, as long as there is more than fits.
        if (view.height > lines) {
            val at = rememberUpdatedState(view)
            val go = rememberUpdatedState(::scroll)
            val rows = rememberUpdatedState(lines)
            VerticalScrollbar(
                remember(shell) { object : ScrollbarAdapter {
                    override val scrollOffset get() = at.value.first.toDouble()
                    override val contentSize get() = at.value.height.toDouble()
                    override val viewportSize get() = rows.value.toDouble()
                    override suspend fun scrollTo(scrollOffset: Double) = go.value(scrollOffset.roundToInt() - at.value.first)
                } },
                Modifier.align(Alignment.TopEnd).fillMaxHeight(),
                style = defaultScrollbarStyle().copy(unhoverColor = tokens.line, hoverColor = tokens.faint, thickness = 8.dp, shape = CutSm),
            )
        }
        LaunchedEffect(shell, asked) { if (asked) { runCatching { focus.requestFocus() }; onTaken() } }
    }
}

@Composable private fun density() = androidx.compose.ui.platform.LocalDensity.current

private fun androidx.compose.ui.graphics.drawscope.DrawScope.grid(v: View, picked: Pair<Place, Place>?, measurer: TextMeasurer, t: Tokens, w: Float, h: Float, columns: Int, focused: Boolean) {
    fun write(p: Piece, row: Int, ink: Color? = null) {
        val span = p.look.span(t, p.text)
        val style = GRID.merge(
            TextStyle(
                color = ink ?: span.color.takeIf { it != Color.Unspecified } ?: t.fg, fontWeight = span.fontWeight, fontStyle = span.fontStyle,
                textDecoration = if (p.look.link != null) androidx.compose.ui.text.style.TextDecoration.Underline else span.textDecoration,
            ),
        )
        val letters = measurer.measure(p.text, style, softWrap = false, maxLines = 1)
        val at = Offset(p.column * w, row * h)
        // A sign another font makes wider than its place is made to fit in it.
        val k = if (p.text.length <= 2 && letters.size.width > p.cells * w * 1.08f) p.cells * w / letters.size.width else 1f
        if (k == 1f) drawText(letters, topLeft = at) else scale(k, Offset(at.x, at.y + h / 2)) { drawText(letters, topLeft = at) }
    }
    v.pieces.forEachIndexed { row, pieces ->
        for (p in pieces) {
            val ground = p.look.span(t, p.text).background
            if (ground != Color.Unspecified) drawRect(ground, Offset(floor(p.column * w), row * h), Size(ceil((p.column + p.cells) * w) - floor(p.column * w), h))
        }
        picked?.let { (a, b) ->
            val at = v.lost + v.first + row
            if (at in a.row..b.row) {
                val left = if (at == a.row) a.column else 0
                val right = if (at == b.row) b.column else columns
                if (right > left) drawRect(t.run, Offset(left * w, row * h), Size((right - left) * w, h), alpha = 0.32f)
            }
        }
        pieces.forEach { write(it, row) }
    }
    val (row, column) = v.caret ?: return
    val r = v.rows.getOrNull(row) ?: return
    val wide = if (r.ch.getOrNull(column + 1)?.isEmpty() == true) 2 else 1
    val at = Offset(column * w, row * h)
    if (!focused) { drawRect(t.muted, at + Offset(0.5f, 0.5f), Size(wide * w - 1, h - 1), style = Stroke(1f)); return }
    drawRect(t.fg, at, Size(wide * w, h))
    if (r.ch[column].isNotBlank()) write(Piece(column, wide, signs(r.ch[column]), r.look[column].copy(link = null)), row, t.shell)
}
