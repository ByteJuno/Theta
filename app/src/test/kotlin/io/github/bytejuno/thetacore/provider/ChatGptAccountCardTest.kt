package io.github.bytejuno.thetacore.provider

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.storage.AesGcmSecretCipher
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import java.io.File
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Job
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "zh-w340dp-h780dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatGptAccountCardTest {
    @get:Rule val rule = createEmptyComposeRule()
    @get:Rule val folder = TemporaryFolder()

    private val store by lazy { PlanStore(File(folder.root, "accounts"),
        AesGcmSecretCipher("test") { SecretKeySpec(ByteArray(32) { 11 }, "AES") }) }

    private fun withCard(http: PlanHttp = PlanHttp { _, _, _ -> error("unexpected request") },
        rejectFirst: Boolean = false, block: (ComponentActivity) -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val sessions = ChatGptSessions(store, http, {})
            val view = ComposeView(activity)
            activity.setContentView(view)
            val browser = object : ContextWrapper(activity) {
                var reject = rejectFirst
                override fun startActivity(intent: Intent) {
                    if (reject) {
                        reject = false
                        throw ActivityNotFoundException()
                    }
                    super.startActivity(intent)
                }
            }
            view.setContent {
                ThetaTheme { CompositionLocalProvider(LocalContext provides browser) {
                    Column { ChatGptAccountCard(sessions, true) }
                } }
            }
            waitFor(activity, R.string.plan_sign_in)
            block(activity)
        } finally { controller.pause().stop().destroy() }
    }

    private fun waitFor(activity: ComponentActivity, text: Int) {
        rule.waitUntil(10_000) { rule.onAllNodesWithText(activity.getString(text)).fetchSemanticsNodes().size == 1 }
        rule.onNodeWithText(activity.getString(text)).assertIsDisplayed()
    }

    private fun screenshot(name: String) {
        val dir = System.getenv("THETA_UI_EVIDENCE") ?: return
        File(dir, "$name.png").outputStream().use {
            check(rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @Test fun reopensSameAttemptAndCancellationAllowsFreshSignIn() = withCard { activity ->
        val browser = shadowOf(activity.application)
        rule.onNodeWithText(activity.getString(R.string.plan_manage_usage)).assertDoesNotExist()
        fun start(): Uri {
            rule.onNodeWithText(activity.getString(R.string.plan_sign_in)).performClick()
            waitFor(activity, R.string.plan_reopen)
            val intent = requireNotNull(browser.nextStartedActivity)
            assertEquals(Intent.ACTION_VIEW, intent.action)
            assertTrue(intent.hasCategory(Intent.CATEGORY_BROWSABLE))
            return requireNotNull(intent.data)
        }
        val original = start()
        assertEquals("auth.openai.com", original.host)
        screenshot("plan-reopen")
        rule.onNodeWithText(activity.getString(R.string.plan_reopen)).performClick()
        assertTrue(original == browser.nextStartedActivity.data)
        rule.onNodeWithText(activity.getString(R.string.plan_cancel)).performClick()
        waitFor(activity, R.string.plan_sign_in)
        rule.onNodeWithText(activity.getString(R.string.plan_reopen)).assertDoesNotExist()
        val fresh = start()
        assertTrue(original.getQueryParameter("state") != fresh.getQueryParameter("state"))
        rule.onNodeWithText(activity.getString(R.string.plan_cancel)).performClick()
        waitFor(activity, R.string.plan_sign_in)
        assertEquals(0, store.read().getJSONArray("accounts").length())
    }

    @Test fun browserFailureOffersRetryWithoutStartingAnotherLogin() = withCard(rejectFirst = true) { activity ->
        rule.onNodeWithText(activity.getString(R.string.plan_sign_in)).performClick()
        waitFor(activity, R.string.plan_browser_failed)
        assertNull(shadowOf(activity.application).nextStartedActivity)
        rule.onNodeWithText(activity.getString(R.string.plan_reopen)).performClick()
        rule.onNodeWithText(activity.getString(R.string.plan_browser_failed)).assertDoesNotExist()
        assertEquals("auth.openai.com", shadowOf(activity.application).nextStartedActivity.data?.host)
        rule.onNodeWithText(activity.getString(R.string.plan_cancel)).performClick()
        waitFor(activity, R.string.plan_sign_in)
    }

    @Test fun callbackClosesPageBeforeExchangeCompletes() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        withCard(PlanHttp { _, _, _ ->
            started.countDown()
            check(release.await(20, TimeUnit.SECONDS))
            throw PlanDenied()
        }) { activity ->
            rule.onNodeWithText(activity.getString(R.string.plan_sign_in)).performClick()
            waitFor(activity, R.string.plan_reopen)
            val auth = requireNotNull(shadowOf(activity.application).nextStartedActivity.data)
            val callback = Uri.parse(auth.getQueryParameter("redirect_uri"))
            assertEquals("127.0.0.1", callback.host)
            val state = auth.getQueryParameter("state")
            try {
                Socket("127.0.0.1", callback.port).use { socket ->
                    socket.soTimeout = 5000
                    val path = "/auth/callback?state=$state&client_id=test&code=mock"
                    socket.getOutputStream().write("GET $path HTTP/1.1\r\n\r\n".toByteArray())
                    assertTrue(socket.getInputStream().bufferedReader().readLine().contains("200"))
                }
                rule.waitUntil(10_000) { started.count == 0L }
                rule.onNodeWithText(activity.getString(R.string.plan_reopen)).assertDoesNotExist()
                rule.onNodeWithText(activity.getString(R.string.plan_cancel)).assertIsDisplayed()
            } finally { release.countDown() }
            waitFor(activity, R.string.plan_permission)
            rule.onNodeWithText(activity.getString(R.string.plan_reopen)).assertDoesNotExist()
        }
    }

    @Test fun twoAccountsShareOnePlainBrowserLink() {
        val data = store.read()
        repeat(2) { index -> data.getJSONArray("accounts").put(JSONObject().put("id", "demo$index")
            .put("access", "sample").put("session", "example$index")) }
        store.save(data)
        withCard { activity ->
            waitFor(activity, R.string.plan_manage_usage)
            screenshot("plan-usage")
            rule.onNodeWithText(activity.getString(R.string.plan_manage_usage)).performClick()
            val intent = requireNotNull(shadowOf(activity.application).nextStartedActivity)
            assertEquals(Intent.ACTION_VIEW, intent.action)
            assertTrue(intent.hasCategory(Intent.CATEGORY_BROWSABLE))
            assertEquals("https://chatgpt.com/settings/usage", intent.dataString)
            assertNull(intent.extras)
        }
    }

    @Test fun staleClickCannotReopenAfterTimeoutOrCompletion() {
        val waiting = Job()
        val page = PlanLoginPage("test", waiting)
        var opened = 0
        page.open { opened++ }
        waiting.cancel()
        page.open { opened++ }
        val completed = Job()
        val next = PlanLoginPage("new", completed)
        completed.complete()
        next.open { opened++ }
        assertEquals(1, opened)
    }
}
