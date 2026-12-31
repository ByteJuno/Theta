package io.github.bytejuno.thetacore.settings

import io.github.bytejuno.thetacore.plugin.MAGPIE_ID
import io.github.bytejuno.thetacore.plugin.magpieSettingsPage
import androidx.compose.runtime.Composable
import io.github.bytejuno.thetacore.sdk.SettingsPage as PluginSettingsPage
import org.junit.Assert.assertEquals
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

    @Test fun onlyMissingPluginsInNormalModeOfferDiscovery() {
        val expected = page()
        val clicks = mutableListOf<String>()
        fun click(installed: Boolean, ready: Boolean, recovering: Boolean) {
            val action = magpieGatewayAction(expected.takeIf { ready }, installed, recovering,
                { clicks.add("manage") }, { assertSame(expected, it); clicks.add("open") }, { clicks.add("find") })
            checkNotNull(action).run()
        }
        click(false, false, false)
        click(true, true, false)
        click(true, false, false)
        click(false, false, true)
        click(true, true, true)
        assertEquals(listOf("find", "open", "manage", "manage", "manage"), clicks)
    }

    @Test fun hostsWithoutDiscoveryKeepTheirExistingManagementFallback() {
        var managed = false
        val action = magpieGatewayAction(null, false, false, { managed = true }, null, null)
        checkNotNull(action).run()
        assertEquals(true, managed)
        assertNull(magpieGatewayAction(null, false, false, null, null, null))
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
