package io.github.bytejuno.thetacore.entry

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.service.quicksettings.TileService
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow

@Implements(TileService::class)
class QuickTileShadow : org.robolectric.shadows.ShadowService() {
    var locked = false
    var unlocked = false
    var legacy: Intent? = null
    var pending: PendingIntent? = null
    @Implementation fun isLocked() = locked
    @Implementation fun unlockAndRun(action: Runnable) { unlocked = true; action.run() }
    @Implementation fun startActivityAndCollapse(intent: Intent) { legacy = intent }
    @Implementation(minSdk = 34) fun startActivityAndCollapse(intent: PendingIntent) { pending = intent }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], shadows = [QuickTileShadow::class])
class QuickAskTileTest {
    @Test fun systemTileOutcomesDistinguishExistingAddedDeclinedAndUnavailable() {
        assertEquals(io.github.bytejuno.thetacore.R.string.quick_tile_existing,
            tileResult(android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED))
        assertEquals(io.github.bytejuno.thetacore.R.string.quick_tile_added,
            tileResult(android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED))
        assertEquals(io.github.bytejuno.thetacore.R.string.quick_tile_cancelled,
            tileResult(android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED))
        assertEquals(io.github.bytejuno.thetacore.R.string.quick_tile_manual, tileResult(-1))
    }

    @Test fun android13UsesLegacyOnlyAfterUnlock() {
        val controller = Robolectric.buildService(QuickAskTileService::class.java).create()
        try {
            val service = controller.get()
            val shadow = Shadow.extract<QuickTileShadow>(service)
            shadow.locked = true
            service.onClick()
            assertTrue(shadow.unlocked); assertNull(shadow.pending)
            assertEquals(QuickEntryContract.ACTION_INTERNAL, shadow.legacy?.action)
            assertEquals(QuickAskActivity::class.java.name, shadow.legacy?.component?.className)
        } finally { controller.destroy() }
    }

    @Test @Config(sdk = [34]) fun android14UsesImmutableExplicitPendingIntent() {
        val controller = Robolectric.buildService(QuickAskTileService::class.java).create()
        try {
            val service = controller.get()
            val shadow = Shadow.extract<QuickTileShadow>(service)
            service.onClick()
            assertNull(shadow.legacy)
            val pending = requireNotNull(shadow.pending)
            assertTrue(pending.isImmutable)
            val intent = shadowOf(pending).savedIntent
            assertEquals(QuickEntryContract.ACTION_INTERNAL, intent.action)
            assertEquals(QuickAskActivity::class.java.name, intent.component?.className)
        } finally { controller.destroy() }
    }
}
