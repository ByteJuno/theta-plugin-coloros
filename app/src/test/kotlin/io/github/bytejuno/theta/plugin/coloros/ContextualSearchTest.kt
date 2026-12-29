package io.github.bytejuno.theta.plugin.coloros

import io.github.bytejuno.theta.plugin.coloros.hook.*
import org.junit.Assert.*
import org.junit.Test

class ContextualSearchTest {
    class Manager {
        var entry = -1
        fun startContextualSearch(source: Int) { entry = source }
    }
    class Denied {
        fun startContextualSearch(source: Int): Boolean = throw SecurityException()
    }
    class Disabled {
        fun startContextualSearch(source: Int): Boolean = false
    }

    @Test fun onlyExplicitOptInChangesLongPress() {
        for (raw in listOf(null, "", "0", "assist", "1")) {
            val settings = ColorOsSuiteConfig.readSnapshot { key ->
                when (key) {
                    ColorOsSuiteConfig.KEY_CIRCLE_SEARCH -> raw
                    ColorOsSuiteConfig.KEY_SYSUI_NAV_MODE -> "1"
                    else -> null
                }
            }
            assertEquals(if (raw == "1") NavigationAction.CIRCLE else NavigationAction.THETA,
                navigationAction(settings, "onLongPressed"))
            assertEquals(NavigationAction.THETA, navigationAction(settings, "startAssistant"))
        }
    }

    @Test fun circleOnlyDoesNotTakeOverAssistant() {
        val settings = ColorOsSuiteSettings(circleSearch = true)
        assertEquals(NavigationAction.CIRCLE, navigationAction(settings, "onLongPressed"))
        assertEquals(NavigationAction.ORIGINAL, navigationAction(settings, "startAssist"))
        assertEquals(NavigationAction.ORIGINAL, navigationAction(ColorOsSuiteSettings(), "onLongPressed"))
    }

    @Test fun serviceMustUseGoogleAsItsProvider() {
        assertTrue(ContextualSearch.isGoogleProvider("com.google.android.googlequicksearchbox"))
        assertFalse(ContextualSearch.isGoogleProvider(""))
        assertFalse(ContextualSearch.isGoogleProvider("com.google.android.googlequicksearchbox.fake"))
        assertFalse(ContextualSearch.isGoogleProvider("com.example.search"))
    }

    @Test fun failuresLeaveTheOriginalActionAvailable() {
        val manager = Manager()
        assertTrue(ContextualSearch.invoke(manager))
        assertEquals(1, manager.entry)
        for (service in listOf(Any(), Denied(), Disabled())) assertFalse(ContextualSearch.invoke(service))
    }
}
