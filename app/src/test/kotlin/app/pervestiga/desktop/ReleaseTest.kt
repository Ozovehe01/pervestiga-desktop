package app.pervestiga.desktop

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseTest {
    @Test fun versionsAreComparedAsNumbers() {
        assertTrue(Release.isNewer("0.1.10", "0.1.9"))
        assertTrue(Release.isNewer("1.0", "0.9.9"))
        assertFalse(Release.isNewer("0.1.9", "0.1.10"))
        assertFalse(Release.isNewer("0.1.9", "0.1.9"))
        assertFalse(Release.isNewer("Not Found", "0.1.9"))
    }
}
