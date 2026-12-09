package io.github.bytejuno.thetacore.entry

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import io.github.bytejuno.thetacore.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class VoiceInteractionWakeupTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Test fun mergedManifestRegistersBothVoiceInteractionServices() {
        val packageManager = context.packageManager
        val service = packageManager.getServiceInfo(
            ComponentName(context, ThetaVoiceInteractionService::class.java),
            PackageManager.GET_META_DATA,
        )
        assertEquals("android.permission.BIND_VOICE_INTERACTION", service.permission)
        assertTrue(service.exported)
        assertEquals(R.xml.voice_interaction_service, service.metaData?.getInt("android.voice_interaction"))

        val voiceServices = packageManager.queryIntentServices(
            Intent("android.service.voice.VoiceInteractionService"),
            PackageManager.MATCH_ALL,
        )
        assertTrue(voiceServices.any { it.serviceInfo.name == ThetaVoiceInteractionService::class.java.name })

        val sessionService = packageManager.getServiceInfo(
            ComponentName(context, ThetaVoiceInteractionSessionService::class.java),
            0,
        )
        assertEquals("android.permission.BIND_VOICE_INTERACTION", sessionService.permission)
        assertTrue(sessionService.exported)
    }

    @Test fun wakeupIntentUsesAssistAliasAndNormalizedOptionalText() {
        val args = Bundle().apply {
            putCharSequence(Intent.EXTRA_TEXT, "  hello\n\t  world  ")
            putCharSequence("query", "ignored")
            putBoolean(QuickEntryContract.EXTRA_AUTO_SEND, true)
        }
        val intent = buildVoiceAssistWakeupIntent(context, args)

        assertEquals(Intent.ACTION_ASSIST, intent.action)
        assertEquals(
            ComponentName(context, "io.github.bytejuno.thetacore.entry.AssistActivity"),
            intent.component,
        )
        assertEquals(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP,
            intent.flags,
        )
        assertEquals("hello world", intent.getStringExtra(Intent.EXTRA_TEXT))
        assertFalse(intent.getBooleanExtra(QuickEntryContract.EXTRA_AUTO_SEND, true))
        assertFalse(QuickEntryContract.extractWakeupRequest(intent, 1)!!.autoSend)
    }

    @Test fun wakeupIntentAcceptsQueryThenPromptAndCapsWithoutSplittingSurrogates() {
        val emoji = "😀"
        val complete = "a".repeat(3998) + emoji + " trailing"
        val queryArgs = Bundle().apply { putCharSequence("query", "  $complete  ") }
        val queryIntent = buildVoiceAssistWakeupIntent(context, queryArgs)
        assertEquals("a".repeat(3998) + emoji, queryIntent.getStringExtra(Intent.EXTRA_TEXT))
        assertTrue(queryIntent.getStringExtra(Intent.EXTRA_TEXT)!!.length <= 4000)

        val promptArgs = Bundle().apply { putCharSequence("prompt", "  prompt text  ") }
        assertEquals("prompt text", buildVoiceAssistWakeupIntent(context, promptArgs).getStringExtra(Intent.EXTRA_TEXT))

        val noText = buildVoiceAssistWakeupIntent(context, Bundle().apply { putCharSequence("query", " \n\t ") })
        assertFalse(noText.hasExtra(Intent.EXTRA_TEXT))
        assertFalse(noText.getBooleanExtra(QuickEntryContract.EXTRA_AUTO_SEND, true))
    }

    @Test fun skipsBlankCandidatesAndNormalizesUnicodeSpacesAndControls() {
        val args = Bundle().apply {
            putString(Intent.EXTRA_TEXT, " \u0000\n\u00a0")
            putString("query", " first\u0001\u0085\u2003second ")
            putString("prompt", "ignored")
        }
        assertEquals("first second", buildVoiceAssistWakeupIntent(context, args).getStringExtra(Intent.EXTRA_TEXT))
        args.putString("query", "\t")
        assertEquals("ignored", buildVoiceAssistWakeupIntent(context, args).getStringExtra(Intent.EXTRA_TEXT))
        assertFalse(buildVoiceAssistWakeupIntent(context, null).hasExtra(Intent.EXTRA_TEXT))
    }

    @Test fun dropsWholeSurrogatePairWhenItWouldCrossTheLimit() {
        val prefix = "a".repeat(3999)
        val args = Bundle().apply { putString("prompt", prefix + "😀tail") }
        assertEquals(prefix, buildVoiceAssistWakeupIntent(context, args).getStringExtra(Intent.EXTRA_TEXT))
        args.putString("prompt", "a".repeat(4001))
        assertEquals("a".repeat(4000), buildVoiceAssistWakeupIntent(context, args).getStringExtra(Intent.EXTRA_TEXT))
    }

    @Test fun hidesEvenWhenBothLaunchersFailAndContainsHideFailure() {
        val calls = mutableListOf<String>()
        openVoiceAssistEntry(
            intent = Intent(Intent.ACTION_ASSIST),
            launchAssistant = { calls += "primary"; throw SecurityException() },
            launchActivity = { calls += "fallback"; throw android.content.ActivityNotFoundException() },
            hide = { calls += "hide"; error("session disconnected") },
        )
        assertEquals(listOf("primary", "fallback", "hide"), calls)
    }

    @Test fun openVoiceAssistEntryUsesPrimaryLauncherAndHidesSession() {
        val intent = Intent(Intent.ACTION_ASSIST)
        val calls = mutableListOf<String>()
        var launched: Intent? = null
        var hidden = false

        openVoiceAssistEntry(
            intent = intent,
            launchAssistant = { launched = it; calls += "primary" },
            launchActivity = { calls += "fallback" },
            hide = { hidden = true },
        )

        assertSame(intent, launched)
        assertEquals(listOf("primary"), calls)
        assertTrue(hidden)
    }

    @Test fun openVoiceAssistEntryFallsBackAndHidesWhenPrimaryFails() {
        val intent = Intent(Intent.ACTION_ASSIST)
        val calls = mutableListOf<String>()
        var fallbackIntent: Intent? = null
        var hidden = false

        openVoiceAssistEntry(
            intent = intent,
            launchAssistant = { calls += "primary"; error("primary unavailable") },
            launchActivity = { fallbackIntent = it; calls += "fallback" },
            hide = { hidden = true },
        )

        assertSame(intent, fallbackIntent)
        assertEquals(listOf("primary", "fallback"), calls)
        assertTrue(hidden)
    }
}
