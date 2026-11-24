package dev.basedpython.pycharm.lang.dialect

import com.intellij.icons.AllIcons
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.TestFixtures
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.IconUtil
import dev.basedpython.pycharm.BasedPythonIcons
import dev.basedpython.pycharm.lang.BasedPythonFileType
import dev.basedpython.pycharm.settings.BasedPythonSettings
import dev.basedpython.pycharm.testFramework.withLocksForbidden
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * Which files [OwnedPyIconProvider] gives the Python icon, that the platform's own lookup reaches it,
 * and that it takes no lock with several projects open — it is asked while Swing paints a tree row or
 * an editor tab, and it asks for the file's type, which looks the file's project up.
 */
@TestApplication
@TestFixtures
class OwnedPyIconProviderTest {

    private val based by projectFixture(openAfterCreation = true)
    private val other by projectFixture(openAfterCreation = true)

    private val provider = OwnedPyIconProvider()

    private fun fileIn(base: String?, relative: String, text: String = ""): VirtualFile {
        val path = Path.of(base!!).resolve(relative)
        path.parent.createDirectories()
        path.writeText(text)
        return LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)!!
    }

    @BeforeEach
    fun setUp() {
        fileIn(based.basePath, "api.lock")
        for (project in listOf(based, other)) {
            BasedPythonSettings.getInstance(project).byEnabled = true
            BasedPythonSettings.getInstance(project).pyFileHandling = PyFileHandling.ALWAYS
        }
    }

    @Test
    fun `an owned py and pyi get the Python icon, without a lock`() {
        val py = fileIn(based.basePath, "pkg/mod.py")
        val pyi = fileIn(based.basePath, "pkg/mod.pyi")
        val upper = fileIn(based.basePath, "pkg/SHOUT.PY")
        assertSame(BasedPythonFileType.INSTANCE, py.fileType, "the overrider owns the .py")

        val icons = withLocksForbidden { listOf(py, pyi, upper).map { provider.getIcon(it, 0, based) } }

        assertEquals(listOf(AllIcons.Language.Python, AllIcons.Language.Python, AllIcons.Language.Python), icons)
    }

    /** A `.by` is basedpython, and keeps the logo its file type gives it. */
    @Test
    fun `a by keeps the basedpython icon`() {
        val by = fileIn(based.basePath, "pkg/mod.by")
        val byi = fileIn(based.basePath, "pkg/mod.byi")

        withLocksForbidden {
            assertEquals(null, provider.getIcon(by, 0, based))
            assertEquals(null, provider.getIcon(byi, 0, based))
        }
        assertSame(BasedPythonIcons.Logo, OwnedPyIcons.iconOf(by))
    }

    /**
     * A `.py` this plugin does not own is left to whoever does: in a project with no basedpython
     * marker it is plain text here (or PyCharm's Python, with its own icon), and claiming its icon
     * would draw a Python file where the IDE does not treat it as one.
     */
    @Test
    fun `a py the plugin does not own is left alone`() {
        val theirs = fileIn(other.basePath, "mod.py")

        withLocksForbidden { assertEquals(null, provider.getIcon(theirs, 0, other)) }
        assertSame(theirs.fileType.icon, OwnedPyIcons.iconOf(theirs))
    }

    @Test
    fun `a directory named like a module is not a file`() {
        val directory = fileIn(based.basePath, "pkg.py/inside.txt").parent

        withLocksForbidden { assertEquals(null, provider.getIcon(directory, 0, based)) }
    }

    /**
     * The registration, not the class: `IconUtil.computeFileIcon` is the platform's path to a file's
     * icon for the project view, editor tabs and file lists, so the Python icon coming out of it proves
     * the `fileIconProvider` entry in plugin.xml is consulted ahead of the file type's logo.
     */
    @Test
    fun `the platform's own icon lookup finds it`() {
        val py = fileIn(based.basePath, "pkg/mod.py")
        val by = fileIn(based.basePath, "pkg/mod.by")

        val icons = ReadAction.computeBlocking<List<Any?>, RuntimeException> {
            listOf(IconUtil.computeFileIcon(py, 0, based), IconUtil.computeFileIcon(by, 0, based))
        }
        assertSame(AllIcons.Language.Python, icons[0])
        assertNotSame(AllIcons.Language.Python, icons[1])
    }
}
