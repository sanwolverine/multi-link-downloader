package com.mirrorpull.app.core.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {

    @Test
    fun `isNewerVersion compares semver and prerelease tags accurately`() {
        assertTrue(AppUpdater.isNewerVersion("v1.0.0-beta.4", "1.0.0-beta.3"))
        assertTrue(AppUpdater.isNewerVersion("v1.0.0-beta.10", "1.0.0-beta.9"))
        assertTrue(AppUpdater.isNewerVersion("v1.0.0-rc.1", "1.0.0-beta.10"))
        assertTrue(AppUpdater.isNewerVersion("v1.0.0", "1.0.0-rc.2"))
        assertTrue(AppUpdater.isNewerVersion("v1.0.0", "1.0.0-beta.9"))
        assertTrue(AppUpdater.isNewerVersion("v1.1.0-alpha.1", "1.0.9"))

        assertFalse(AppUpdater.isNewerVersion("v1.0.0-beta.3", "1.0.0-beta.3"))
        assertFalse(AppUpdater.isNewerVersion("v1.0.0-beta.2", "1.0.0-beta.3"))
        assertFalse(AppUpdater.isNewerVersion("v1.0.0-beta.9", "1.0.0"))
    }
}
