package app.pervestiga.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.use
import app.pervestiga.ui.MarkdownBlockEditor
import app.pervestiga.ui.MarkdownBlockState
import app.pervestiga.ui.PervestigaTheme
import org.junit.Assert.assertFalse
import org.junit.Test

/** The text of a note, drawn. */
class EditorTest {
    /** Plain words have no formatting to rebuild the view for: it has to follow the words all the same. */
    @Test fun theThemeChangesAfterTheWordsDid() {
        val note = MarkdownBlockState("Ten nails in water, ten in salt water.")
        var dark by mutableStateOf(false)
        ImageComposeScene(600, 200) { PervestigaTheme(dark) { MarkdownBlockEditor(note, "Note") } }.use { scene ->
            var at = 0L
            var last = ByteArray(0)
            fun draw() {
                Snapshot.sendApplyNotifications()
                repeat(3) { at += 16_000_000; scene.render(at) }
                val now = scene.render(at).peekPixels()!!.buffer.bytes
                assertFalse("It is drawn anew", now.contentEquals(last))
                last = now
            }
            draw()
            note.replace("Ten nails in water.", 0)
            draw()
            dark = true
            draw()
            note.replace("Ten nails in water, and ten in salt water this time.", 0)
            draw()
            dark = false
            draw()
        }
    }
}
