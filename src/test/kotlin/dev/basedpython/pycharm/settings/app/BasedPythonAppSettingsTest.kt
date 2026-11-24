package dev.basedpython.pycharm.settings.app

import com.intellij.testFramework.junit5.fixture.TestFixtures
import com.intellij.util.xmlb.XmlSerializerUtil
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Verifies persistence semantics of the application-level
 * [BasedPythonAppSettings] (load/get/set + loadState round-trip) and that the
 * [BasedPythonDefaults] convenience overloads consult the live app service.
 *
 * The settings are application-level, but the fixture is still what stands the test application up,
 * so it is declared here the same way the project-scoped tests declare it.
 */
@TestFixtures
class BasedPythonAppSettingsTest {

    @Suppress("unused")
    private val fixture by codeInsightFixture()

    private val settings get() = BasedPythonAppSettings.getInstance()

    // --- defaults -----------------------------------------------------------

    @Test
    fun `default state path defaults are null`() = onEdt {
        val s = BasedPythonAppSettings.State()
        assertNull(s.defaultByPath)
    }

    @Test
    fun `default state toggles enabled`() = onEdt {
        val s = BasedPythonAppSettings.State()
        assertTrue(s.defaultByEnabled)
    }

    @Test
    fun `default state scalar defaults`() = onEdt {
        val s = BasedPythonAppSettings.State()
        assertEquals("", s.defaultByExtraArgs)
    }

    // --- service registration ----------------------------------------------

    @Test
    fun `getInstance returns app service`() = onEdt {
        assertNotNull(settings)
        assertSame(settings, BasedPythonAppSettings.getInstance())
    }

    // --- get and set --------------------------------------------------------

    @Test
    fun `setters mutate state`() = onEdt {
        settings.defaultByPath = "/opt/by"
        settings.defaultByEnabled = false
        settings.defaultByExtraArgs = "--by"

        assertEquals("/opt/by", settings.defaultByPath)
        assertFalse(settings.defaultByEnabled)
        assertEquals("--by", settings.defaultByExtraArgs)
    }

    @Test
    fun `getState reflects setter`() = onEdt {
        settings.defaultByPath = "/x/by"
        assertEquals("/x/by", settings.state.defaultByPath)
    }

    // --- loadState round-trip ----------------------------------------------

    @Test
    fun `loadState copies all fields`() = onEdt {
        val incoming = BasedPythonAppSettings.State(
            defaultByPath = "/g/by",
            defaultByEnabled = false,
            defaultByExtraArgs = "--a",
        )
        settings.loadState(incoming)
        assertEquals("/g/by", settings.defaultByPath)
        assertFalse(settings.defaultByEnabled)
        assertEquals("--a", settings.defaultByExtraArgs)
    }

    @Test
    fun `loadState then getState round-trips bean`() = onEdt {
        val incoming = BasedPythonAppSettings.State(
            defaultByPath = "/r/by",
            defaultByEnabled = false,
        )
        settings.loadState(incoming)
        val out = settings.state
        assertEquals(incoming.defaultByPath, out.defaultByPath)
        assertEquals(incoming.defaultByEnabled, out.defaultByEnabled)
    }

    @Test
    fun `copyBean produces equal independent state`() = onEdt {
        val src = BasedPythonAppSettings.State(
            defaultByPath = "/c/by",
            defaultByExtraArgs = "--copy",
        )
        val dst = BasedPythonAppSettings.State()
        XmlSerializerUtil.copyBean(src, dst)
        assertEquals(src, dst)
        // Mutating source after copy must not affect destination.
        src.defaultByPath = "/c/changed"
        assertEquals("/c/by", dst.defaultByPath)
    }

    // --- resolution helper through live service -----------------------------

    @Test
    fun `convenience byPath uses app default when project unset`() = onEdt {
        settings.defaultByPath = "/app/by"
        assertEquals("/app/by", BasedPythonDefaults.effectiveByPath(null))
        assertEquals("/app/by", BasedPythonDefaults.effectiveByPath(""))
        assertEquals("/proj/by", BasedPythonDefaults.effectiveByPath("/proj/by"))
    }

    @Test
    fun `convenience extra args use app defaults`() = onEdt {
        settings.defaultByExtraArgs = "--gby"
        assertEquals("--gby", BasedPythonDefaults.effectiveByExtraArgs(null))
        assertEquals("--gby", BasedPythonDefaults.effectiveByExtraArgs(""))
        assertEquals("--p", BasedPythonDefaults.effectiveByExtraArgs("--p"))
    }

    @Test
    fun `convenience server toggles use app defaults`() = onEdt {
        settings.defaultByEnabled = false
        assertFalse(BasedPythonDefaults.effectiveByEnabled(null))
        assertTrue(BasedPythonDefaults.effectiveByEnabled(true))
    }

    @AfterEach
    fun resetSettings() = onEdt {
        // Reset to defaults so we don't leak app-level state between tests.
        settings.loadState(BasedPythonAppSettings.State())
    }
}
