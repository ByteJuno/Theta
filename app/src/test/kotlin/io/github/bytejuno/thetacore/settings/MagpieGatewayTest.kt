package io.github.bytejuno.thetacore.settings

import io.github.bytejuno.thetacore.plugin.MAGPIE_ID
import io.github.bytejuno.thetacore.plugin.magpieSettingsPage
import androidx.compose.runtime.Composable
import io.github.bytejuno.thetacore.sdk.SettingsPage as PluginSettingsPage
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class MagpieGatewayTest {
    private fun page(name: String = "magpie_gateway_settings", visible: Boolean = true) =
        object : PluginSettingsPage {
            override val id = name
            override val title = "Magpie"
            override val showInHostSettings = visible
            @Composable override fun Content() = Unit
        }

    @Test fun routesToTheRegisteredGatewayPageOnly() {
        val expected = page()
        assertSame(expected, magpieSettingsPage(MAGPIE_ID, true) { listOf(page("other"), expected) })
    }

    @Test fun skipsUnavailableOrUnrelatedPluginsWithoutInspectingExtensions() {
        assertNull(magpieSettingsPage(null, true) { error("missing") })
        assertNull(magpieSettingsPage("other", true) { error("wrong owner") })
        assertNull(magpieSettingsPage(MAGPIE_ID, false) { error("disabled") })
    }

    @Test fun fallsBackToManagementForHiddenMissingOrAmbiguousPages() {
        for (pages in listOf(listOf(page(visible = false)), listOf(page("other")), listOf(page(), page()), emptyList())) {
            assertNull(magpieSettingsPage(MAGPIE_ID, true) { pages })
        }
    }
}
