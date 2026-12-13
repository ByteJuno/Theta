package io.github.bytejuno.thetacore.provider

import android.app.Application
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class SessionChatModelsTest {
    @Test fun bindingsAreIndependentAndPersistAcrossRecreationWithoutChangingImageOrDefault() {
        val app = RuntimeEnvironment.getApplication()
        val a = ModelRef("one", "chat")
        val b = ModelRef("two", "chat")
        val defaults = ModelBindings(ModelRef("global", "default"), ModelRef("image", "paint"))
        val base = ProviderCatalog(bindings = defaults)
        SessionChatModels(app).apply { set("a", a); set("b", b) }
        val restored = SessionChatModels(app)
        assertEquals(defaults.copy(activeChatModelRef = a), restored.catalog("a", base).bindings)
        assertEquals(defaults.copy(activeChatModelRef = b), restored.catalog("b", base).bindings)
        assertEquals(defaults, restored.catalog("new", base).bindings)
        restored.set("a", null)
        assertEquals(defaults, restored.catalog("a", base).bindings)
        assertEquals(b, restored.get("b"))
        assertEquals(defaults, base.bindings)
    }
}
