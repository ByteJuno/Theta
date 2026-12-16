package io.github.bytejuno.thetacore.entry

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class QuickEntryBoundaryTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun customWakeupRequiresAndroidCallerAndCannotTrustExtras() {
        assertFalse(QuickEntryContract.accepts(app, null, app.packageName))
        assertFalse(QuickEntryContract.accepts(app, "unrecognized", app.packageName))
        assertFalse(QuickEntryContract.accepts(app, QuickEntryContract.ACTION_QUICK_ASK, null))
        assertFalse(QuickEntryContract.accepts(app, QuickEntryContract.ACTION_QUICK_ASK, "com.android.systemui"))
        assertFalse(QuickEntryContract.accepts(app, QuickEntryContract.ACTION_QUICK_ASK, "unknown.package"))
        assertTrue(QuickEntryContract.accepts(app, QuickEntryContract.ACTION_QUICK_ASK, app.packageName))
        assertTrue(QuickEntryContract.accepts(app, Intent.ACTION_ASSIST, null))
    }

    @Test fun selectedTextResolvesToTheShareAliasOnly() {
        val selected = Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain").setPackage(app.packageName)
        val resolved = app.packageManager.queryIntentActivities(selected, PackageManager.MATCH_DEFAULT_ONLY)
        assertEquals(listOf(app.packageName + ".entry.ShareActivity"), resolved.map { it.activityInfo.name })
        assertTrue(QuickEntryContract.accepts(app, selected.action, null))
        assertFalse(QuickEntryContract.wantsScreenshot(selected))
    }

    @Test fun onlyUiAliasesExportAndTileRequiresSystemBindingPermission() {
        val pm = app.packageManager
        val activity = pm.getActivityInfo(ComponentName(app, QuickAskActivity::class.java), 0)
        assertFalse(activity.exported)
        for (alias in listOf("ShareActivity", "AssistActivity")) {
            val info = pm.getActivityInfo(ComponentName(app.packageName, "${app.packageName}.entry.$alias"), 0)
            assertTrue(info.exported); assertEquals(QuickAskActivity::class.java.name, info.targetActivity)
        }
        val service = pm.getServiceInfo(ComponentName(app, QuickAskTileService::class.java), 0)
        assertTrue(service.exported); assertEquals("android.permission.BIND_QUICK_SETTINGS_TILE", service.permission)
        val parser = pm.getServiceInfo(ComponentName(app.packageName, "${app.packageName}.chat.DocumentParserService"), 0)
        assertFalse(parser.exported)
    }
}
