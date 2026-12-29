package io.github.bytejuno.thetacore.personal

import android.Manifest
import android.app.Application
import io.github.bytejuno.thetacore.UiStrings
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ActivityAccessTest {
    @Test fun cachedLocationRequiresSeparateOptInAndHealthStaysUnavailableOnApi33() {
        val app = RuntimeEnvironment.getApplication()
        val store = AndroidActivityStore(app)
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)
        assertTrue(ActivityKind.entries.none(store::allowed))
        store.toggle(ActivityKind.LOCATION, true)
        assertTrue(store.allowed(ActivityKind.LOCATION))
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)
        assertFalse(store.allowed(ActivityKind.LOCATION))
        store.toggle(ActivityKind.STEPS, true)
        assertFalse(store.allowed(ActivityKind.STEPS))
    }

    @Test fun reviewIncludesRangeAndLimitOnlyForUsage() {
        val strings = UiStrings(RuntimeEnvironment.getApplication().resources)
        val review = activityReview("""{"kind":"recent_apps","limit":3,"hours":17}""", strings)
        assertTrue(review.contains("17") && review.contains("3") && !review.contains("{"))
        val health = activityReview("""{"kind":"weight"}""", strings)
        assertTrue(health.contains("24") && !health.contains("10"))
    }
}
