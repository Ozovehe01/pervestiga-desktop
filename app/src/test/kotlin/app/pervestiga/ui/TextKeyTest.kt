package app.pervestiga.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.awt.event.KeyEvent.VK_C
import java.awt.event.KeyEvent.VK_INSERT
import java.awt.event.KeyEvent.VK_V

/** Copying and pasting in a terminal go as in the system's own, and no key a program needs is taken. */
class TextKeyTest {
    private fun windows(code: Int, ctrl: Boolean = true, shift: Boolean = false, alt: Boolean = false, selected: Boolean = false) = textKey(code, ctrl, shift, alt, false, selected, mac = false, windows = true)
    private fun linux(code: Int, ctrl: Boolean = true, shift: Boolean = false, selected: Boolean = false) = textKey(code, ctrl, shift, false, false, selected, mac = false, windows = false)

    @Test fun onWindows() {
        assertNull(windows(VK_C)) // stops what runs
        assertEquals(TextKey.Copy, windows(VK_C, selected = true))
        assertEquals(TextKey.Copy, windows(VK_C, shift = true))
        assertEquals(TextKey.Paste, windows(VK_V))
        assertEquals(TextKey.Paste, windows(VK_INSERT, ctrl = false, shift = true))
        assertNull(windows(VK_V, alt = true)) // AltGr, a letter on some keyboards
    }

    @Test fun elsewhere() {
        assertNull(linux(VK_C, selected = true))
        assertNull(linux(VK_V))
        assertEquals(TextKey.Paste, linux(VK_V, shift = true))
        assertEquals(TextKey.Copy, textKey(VK_C, false, false, false, true, true, mac = true, windows = false))
        assertNull(textKey(VK_C, true, false, false, false, true, mac = true, windows = false))
    }
}
