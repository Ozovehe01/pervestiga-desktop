package app.pervestiga.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.dp
import app.pervestiga.core.OutputItem
import app.pervestiga.core.chart.Align
import app.pervestiga.core.chart.Op
import app.pervestiga.core.outputLabel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.Image as Picture
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface
import org.jetbrains.skia.svg.SVGDOM
import org.scilab.forge.jlatexmath.TeXConstants
import org.scilab.forge.jlatexmath.TeXFormula
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import kotlin.math.max

// What the shared screens (ui/ in the Android repository) ask of a computer. The Android app has its own of each.

private fun letters(name: String) = Fonts::class.java.getResourceAsStream("/font/$name.ttf")!!.use { it.readBytes() }

/** The app's type: the same files as on the phone. */
internal object Fonts {
    private fun of(vararg faces: Pair<String, FontWeight>) = FontFamily(faces.map { (name, weight) -> Font("pervestiga-$name", letters(name), weight) })
    val display = of("archivo_mighty" to FontWeight(780))
    val sans = of("archivo_regular" to FontWeight.Normal, "archivo_medium" to FontWeight.Medium, "archivo_semibold" to FontWeight.SemiBold)
    val mono = of("jetbrains_mono_regular" to FontWeight.Normal, "jetbrains_mono_medium" to FontWeight.Medium, "jetbrains_mono_bold" to FontWeight.Bold)
}

/** The theme the user chose; Settings keeps it. */
object ThemePref { val current = mutableStateOf(ThemeChoice.System) }

@Composable
fun isDark(): Boolean = when (ThemePref.current.value) {
    ThemeChoice.System -> isSystemInDarkTheme()
    ThemeChoice.Light -> false
    ThemeChoice.Dark -> true
}

/** The window's size in dp. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun screenWidthDp(): Int = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp().value.toInt() }

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun screenHeightDp(): Int = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp().value.toInt() }

/** Whether things may move: off for whoever turned the system's animations off (each [app.pervestiga.desktop.Computer] says). */
var stillness: () -> Boolean = { false }

@Composable
fun motionAllowed(): Boolean = remember { !stillness() }

/** TeX laid out by JLaTeXMath at `px` text size; null when it doesn't parse. */
fun formula(tex: String, px: Float, color: Color): Formula? = runCatching {
    val icon = TeXFormula(tex.ifBlank { " " }).createTeXIcon(TeXConstants.STYLE_DISPLAY, px)
    icon.setForeground(java.awt.Color(color.toArgb(), true))
    val w = icon.iconWidth.coerceAtLeast(1)
    val h = icon.iconHeight.coerceAtLeast(1)
    val drawn = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
    drawn.createGraphics().apply {
        setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
        icon.paintIcon(null, this, 0, 0)
        dispose()
    }
    val image = drawn.toComposeImageBitmap()
    Formula(w, h) { it.drawImage(image, Offset.Zero, Paint()) }
}.getOrNull()

private val plain by lazy { FontMgr.default.makeFromData(Data.makeFromBytes(letters("archivo_regular"))) }
private val strong by lazy { FontMgr.default.makeFromData(Data.makeFromBytes(letters("archivo_semibold"))) }

/** A chart's words, in the app's own letters. */
internal fun Canvas.write(op: Op.Text) {
    val font = org.jetbrains.skia.Font(if (op.bold) strong else plain, op.size)
    val x = when (op.align) {
        Align.Left -> op.x
        Align.Center -> op.x - font.measureTextWidth(op.text) / 2
        Align.Right -> op.x - font.measureTextWidth(op.text)
    }
    nativeCanvas.drawString(op.text, x, op.y, font, org.jetbrains.skia.Paint().apply { color = op.color; isAntiAlias = true })
}

/** A run's files, in its folder. */
data class FolderFiles(val dir: File) : OutputFiles {
    override suspend fun bytes(name: String): ByteArray = withContext(Dispatchers.IO) { File(dir, name).readBytes() }
}

/** Decodes a picture, or draws an SVG, scaled down to at most `maxPx` on its longer side. */
suspend fun decodeImage(bytes: ByteArray, format: String, maxPx: Int): ImageBitmap? = withContext(Dispatchers.Default) {
    runCatching {
        fun draw(w: Float, h: Float, scale: Float, how: (org.jetbrains.skia.Canvas) -> Unit) =
            Surface.makeRasterN32Premul(max(1, (w * scale).toInt()), max(1, (h * scale).toInt())).run { canvas.scale(scale, scale); how(canvas); makeImageSnapshot().toComposeImageBitmap() }
        if (format == "svg") {
            val svg = SVGDOM(Data.makeFromBytes(bytes))
            val box = svg.root?.viewBox
            val w = box?.width?.takeIf { it > 0 } ?: 800f
            val h = box?.height?.takeIf { it > 0 } ?: 600f
            svg.setContainerSize(w, h)
            draw(w, h, minOf(maxPx / max(w, h), 3f), svg::render)
        } else {
            val image = Picture.makeFromEncoded(bytes)
            val w = image.width.toFloat()
            val h = image.height.toFloat()
            if (max(w, h) <= maxPx) image.toComposeImageBitmap()
            else draw(w, h, maxPx / max(w, h)) { it.drawImageRect(image, Rect.makeWH(w, h), Rect.makeWH(w, h), SamplingMode.MITCHELL, null, true) }
        }
    }.getOrNull()
}

/** Opens a file or an address with the program the computer has for it. */
fun openOutside(what: String) {
    Thread { runCatching { java.awt.Desktop.getDesktop().let { d -> if ("://" in what || what.startsWith("mailto:")) d.browse(java.net.URI(what)) else d.open(File(what)) } } }.start()
}

/** An animation, playing. A video opens in the computer's own player. */
@Composable
fun AnimationPreview(item: OutputItem, files: OutputFiles, maxHeight: Int = 480) {
    val label = item.title.ifEmpty { outputLabel(item) }
    val gif = item.files["gif"]
    val video = item.files["mp4"] ?: item.files["webm"]
    var frame by remember(item, files) { mutableStateOf<ImageBitmap?>(null) }
    val moves = motionAllowed()
    if (gif != null) LaunchedEffect(item, files) {
        runCatching {
            val codec = withContext(Dispatchers.IO) { Codec.makeFromData(Data.makeFromBytes(files.bytes(gif))) }
            var at = 0
            // One picture that each frame is drawn over, as most of them hold only what changed.
            val drawn = Bitmap().apply { allocPixels(codec.imageInfo) }
            while (true) {
                withContext(Dispatchers.Default) { codec.readPixels(drawn, at) }
                frame = Picture.makeFromBitmap(drawn).toComposeImageBitmap()
                if (codec.frameCount < 2 || !moves) break
                delay(codec.getFrameInfo(at).duration.toLong().coerceAtLeast(20))
                at = (at + 1) % codec.frameCount
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val shown = frame
        when {
            shown != null -> Image(shown, label, Modifier.fillMaxWidth().heightIn(max = maxHeight.dp), contentScale = ContentScale.Fit)
            gif != null -> Box(Modifier.fillMaxWidth().height(imagePlaceholderHeight(maxWidth.value, item.width, item.height).coerceAtMost(maxHeight.toFloat()).dp))
            video != null && files is FolderFiles -> TextBtn("Play the video", { openOutside(File(files.dir, video).path) }, icon = Icons.Play)
        }
    }
}

/** The mark on its own ground, for the window and the taskbar. */
fun markPainter(): androidx.compose.ui.graphics.painter.Painter = object : androidx.compose.ui.graphics.painter.Painter() {
    private val mark = androidx.compose.ui.graphics.vector.PathParser().parsePathString(app.pervestiga.core.Mark.PATH).toPath()
    override val intrinsicSize = androidx.compose.ui.geometry.Size(256f, 256f)
    override fun androidx.compose.ui.graphics.drawscope.DrawScope.onDraw() {
        drawRect(hex(app.pervestiga.core.BrandColors.IRON))
        val k = size.width / app.pervestiga.core.Mark.VIEW_BOX
        drawContext.canvas.save()
        drawContext.canvas.scale(k, k)
        drawPath(mark, hex(app.pervestiga.core.BrandColors.FROST))
        drawContext.canvas.restore()
    }
}
