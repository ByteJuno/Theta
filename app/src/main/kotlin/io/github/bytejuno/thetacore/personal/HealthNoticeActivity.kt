package io.github.bytejuno.thetacore.personal

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import io.github.bytejuno.thetacore.R

/** The Health Connect system permission page opens this static notice. No data is queried. */
class HealthNoticeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AlertDialog.Builder(this)
            .setTitle(R.string.activity_privacy)
            .setMessage(R.string.activity_health_policy)
            .setPositiveButton(android.R.string.ok, null)
            .setOnDismissListener { finish() }
            .show()
    }
}
