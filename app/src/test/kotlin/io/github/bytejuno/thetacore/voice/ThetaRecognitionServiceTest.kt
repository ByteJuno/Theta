package io.github.bytejuno.thetacore.voice

import android.app.Application
import android.content.ComponentName
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import io.github.bytejuno.thetacore.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ThetaRecognitionServiceTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private fun candidate(pkg: String, system: Boolean = false) = ServiceInfo().apply {
        name = "Recognizer"
        packageName = pkg
        enabled = true
        exported = true
        permission = RECOGNIZER_BIND
        applicationInfo = ApplicationInfo().apply {
            enabled = true
            if (system) flags = ApplicationInfo.FLAG_SYSTEM
        }
    }

    @Test fun manifestAndAssistantMetadataPointToProtectedBridge() {
        val name = ComponentName(app, ThetaRecognitionService::class.java)
        val service = app.packageManager.getServiceInfo(name, PackageManager.GET_META_DATA)
        assertTrue(service.exported)
        assertEquals(RECOGNIZER_BIND, service.permission)
        assertEquals(R.xml.theta_recognition_service, service.metaData.getInt("android.speech"))
        val ns = "http://schemas.android.com/apk/res/android"
        app.resources.getXml(R.xml.voice_interaction_service).use {
            while (it.next() != org.xmlpull.v1.XmlPullParser.START_TAG) {
                assertNotEquals(org.xmlpull.v1.XmlPullParser.END_DOCUMENT, it.eventType)
            }
            assertEquals(name.className, it.getAttributeValue(ns, "recognitionService"))
        }
        app.resources.getXml(R.xml.theta_recognition_service).use {
            while (it.next() != org.xmlpull.v1.XmlPullParser.START_TAG) {
                assertNotEquals(org.xmlpull.v1.XmlPullParser.END_DOCUMENT, it.eventType)
            }
            assertFalse(it.getAttributeBooleanValue(ns, "selectableAsDefault", true))
        }
    }

    @Test fun cancellationAndLateEventsCannotReleaseTheNextRecognizer() {
        val sessions = RecognitionSessions<Any, Any>()
        val first = Any()
        val next = Any()
        val delegate = Any()
        sessions.start(first, delegate)
        assertThrows(IllegalStateException::class.java) { sessions.start(next, Any()) }
        assertNull(sessions.forCaller(next))
        assertTrue(sessions.end(sessions.forCaller(first)!!))
        assertFalse(sessions.busy)
        val replacement = Any()
        sessions.start(next, replacement)
        assertNull(sessions.forCaller(first))
        assertFalse(sessions.end(delegate))
        assertSame(replacement, sessions.active)
        assertTrue(sessions.end(replacement))
        assertFalse(sessions.end(replacement))
    }

    @Test fun userSelectionWinsAndSelfIsNeverSelected() {
        val candidates = listOf(candidate("host", true), candidate("system", true), candidate("chosen"))
        assertEquals(ComponentName("chosen", "Recognizer"),
            selectRecognizer("host", ComponentName("chosen", "Recognizer"), candidates))
        assertEquals(ComponentName("system", "Recognizer"),
            selectRecognizer("host", ComponentName("host", "Recognizer"), candidates))
    }

    @Test fun neverDelegatesToAnArbitraryThirdPartyOrUnavailableService() {
        val candidates = listOf(candidate("host", true), candidate("unknown"),
            candidate("private", true).apply { exported = false },
            candidate("disabled", true).apply { enabled = false },
            candidate("blocked", true).apply { applicationInfo.enabled = false },
            candidate("unprotected", true).apply { permission = null })
        assertNull(selectRecognizer("host", ComponentName("private", "Recognizer"), candidates))
        assertNull(selectRecognizer("host", null, candidates))
    }
}
