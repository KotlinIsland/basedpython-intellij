package dev.basedpython.pycharm.debug.bpd

import com.google.gson.JsonParser
import com.intellij.execution.ExecutionException
import com.intellij.testFramework.junit5.TestApplication
import dev.basedpython.pycharm.debug.ByDebugSetup
import dev.basedpython.pycharm.debug.ByDebuggerSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/** `bpd` as `by run`'s launcher itself, which is how a session starts on Windows. */
@TestApplication
class ByBpdLauncherTest {

    private val besideBy = Path.of("venv", "bpd.exe")
    private val bundled = Path.of("plugin", "bpd.exe")
    private val onPath = Path.of("tools", "bpd.exe")

    @Test
    fun `on windows a bpd is the launcher and is told where to record and who serves`() {
        val setup = ByDebugSetup.forBpd(ByBpdExecutable.Found(besideBy, bundled, onPath), osName = "Windows 11")
        try {
            val (flags, environment) = setup.inFrontOfTheProgram()
            assertEquals(listOf("--launcher", bundled.toString()), flags)
            assertEquals(setOf(ByBpdLauncher.ENV), environment.keys, "none of the script's variables")
            val told = JsonParser.parseString(environment.getValue(ByBpdLauncher.ENV)).asJsonObject
            assertEquals(setOf("record", "port", "bpd"), told.keySet(), "bpd refuses a key it does not know")
            assertEquals(setup.infoFile.toString(), told.get("record").asString)
            assertEquals(setup.port, told.get("port").asInt)
            assertEquals(besideBy.toString(), told.get("bpd").asString)
            assertFalse(Files.exists(setup.wrapper), "there is no script to start")
        } finally {
            setup.delete()
        }
    }

    @Test
    fun `elsewhere the script is still the launcher`() {
        val setup = ByDebugSetup.forBpd(ByBpdExecutable.Found(besideBy, bundled, onPath), osName = "Linux")
        try {
            val (flags, environment) = setup.inFrontOfTheProgram()
            assertEquals(listOf("--launcher", setup.wrapper.toString()), flags)
            assertFalse(ByBpdLauncher.ENV in environment)
            assertEquals(besideBy.toString(), environment[ByBpdWrapper.ENV_BPD])
            assertEquals(bundled.toString(), environment[ByBpdWrapper.ENV_BPD_FALLBACK])
        } finally {
            setup.delete()
        }
    }

    @Test
    fun `the launcher is the bundled bpd, else one on the path, else the one beside by`() {
        assertEquals(bundled, ByBpdLauncher.executable(ByBpdExecutable.Found(besideBy, bundled, onPath)))
        assertEquals(onPath, ByBpdLauncher.executable(ByBpdExecutable.Found(besideBy, null, onPath)))
        assertEquals(besideBy, ByBpdLauncher.executable(ByBpdExecutable.Found(besideBy, null, null)))
        val failed = assertThrows(ExecutionException::class.java) {
            ByDebugSetup.forBpd(ByBpdExecutable.Found(null, null, null), osName = "Windows 11")
        }
        assertTrue("basedpython-debugger" in failed.message.orEmpty(), failed.message)
    }

    /** Lines bpd wrote, with a windows path's backslashes and an argument no line of the script's could hold. */
    @Test
    fun `what bpd records as the launcher is read as the script's lines are`() {
        val handed = """{"handed":{"args":["C:\\runs\\_by_runner.py","demo","a\nb"],"cwd":"C:\\project","python":"C:\\venv\\python.exe"}}"""
        val listening = """{"listening":{"header":"x-bpd-token","host":"127.0.0.1","port":51241,"token":"tok"}}"""
        val ready = assertInstanceOf(ByBpdRecord.Ready::class.java, ByBpdRecord.parse("$handed\n$listening\n"))
        assertEquals("C:\\venv\\python.exe", ready.python)
        assertEquals("C:\\project", ready.cwd)
        assertEquals(listOf("C:\\runs\\_by_runner.py", "demo", "a\nb"), ready.argv)
        assertEquals(51241, ready.port)

        val half = assertInstanceOf(ByBpdRecord.Incomplete::class.java, ByBpdRecord.parse("$handed\n"))
        assertTrue("listening" in half.why, half.why)
        assertInstanceOf(ByBpdRecord.Incomplete::class.java, ByBpdRecord.parse(handed.dropLast(9)))
    }

    @Test
    fun `the runner's directory is read off what bpd records too`() {
        val directory = Path.of("runs").toAbsolutePath()
        val runner = JsonParser.parseString("{}").asJsonObject.apply {
            addProperty("python", "python")
            addProperty("cwd", directory.parent.toString())
            add("args", com.google.gson.JsonArray().apply { add(directory.resolve("_by_runner.py").toString()) })
        }
        assertEquals(directory.toString(), ByBpdRecord.runnerDirectoryIn("""{"handed":$runner}"""))
        assertNull(ByBpdRecord.runnerDirectoryIn("""{"listening":{}}"""))
    }

    /** bpd refuses a launch that asks for it on Windows, and the setting is on by default. */
    @Test
    fun `children are not asked for on windows whatever the setting says`() {
        val settings = ByDebuggerSettings()
        assertTrue(settings.debugsChildren(windows = false))
        assertFalse(settings.debugsChildren(windows = true))
    }
}
