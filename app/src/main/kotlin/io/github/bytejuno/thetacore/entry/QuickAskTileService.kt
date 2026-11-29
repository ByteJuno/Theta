package io.github.bytejuno.thetacore.entry

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.TileService

class QuickAskTileService : TileService() {
    override fun onClick() {
        super.onClick()
        val open = {
            val intent = QuickEntryContract.internalIntent(this).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(
                this, 180, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            else collapseOnAndroid13(intent)
        }
        if (isLocked) unlockAndRun(open) else open()
    }

    // PendingIntent overload was added in API 34. This guarded API 33 compatibility
    // call cannot encounter Android 14's target-SDK enforcement.
    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
    @Suppress("DEPRECATION")
    private fun collapseOnAndroid13(intent: Intent) { startActivityAndCollapse(intent) }
}
