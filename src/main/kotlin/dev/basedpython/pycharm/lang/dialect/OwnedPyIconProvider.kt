package dev.basedpython.pycharm.lang.dialect

import com.intellij.icons.AllIcons
import com.intellij.ide.FileIconProvider
import com.intellij.openapi.fileTypes.FileTypeRegistry
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import dev.basedpython.pycharm.lang.BasedPythonFileType
import javax.swing.Icon

/**
 * Gives the `.py` and `.pyi` files this plugin owns ([BasedPythonFileTypeOverrider]) the Python icon,
 * where the file type alone would give them basedpython's.
 *
 * An owned `.py` is still Python: re-typing it buys highlighting and `by`'s code intelligence, and
 * nothing transpiles it ([BasedPythonSources.isWrittenInBasedPython]). The logo on it said otherwise,
 * and in a mixed project made the `.py` modules indistinguishable from the `.by` ones in the project
 * view, the editor tabs and every file list.
 *
 * The icon is the platform's `AllIcons.Language.Python`, the same pixels in both themes as the icon
 * PythonCore gives its own `.py` and `.pyi` (`PythonParserIcons.PythonFile`, measured in 263.8311.30),
 * so a file reads the same whichever plugin owns it, in IntelliJ IDEA without the Python plugin too.
 *
 * An icon provider rather than a second file type with the Python icon: a `.py` owned by this plugin
 * has to stay [BasedPythonFileType], which everything that serves basedpython files asks for. See
 * `PyprojectIconProvider` for why `fileIconProvider` reaches every surface. Code of this plugin's own
 * that draws a file asks [OwnedPyIcons.iconOf] rather than the file type.
 *
 * Asked while Swing paints, so it must take no lock: the type check goes through the overrider,
 * which finds the file's project without one.
 */
internal class OwnedPyIconProvider : FileIconProvider {

    override fun getIcon(file: VirtualFile, flags: Int, project: Project?): Icon? = OwnedPyIcons.pythonIconOf(file)
}

/**
 * What [OwnedPyIconProvider] answers, for code of this plugin's own that draws a file: an object
 * of its own, since an extension class holds no state and no companion.
 */
object OwnedPyIcons {
    /** The Python icon when [file] is a `.py` or `.pyi` this plugin owns, else null. */
    fun pythonIconOf(file: VirtualFile): Icon? {
        // The extension first: a file's type is only asked for the two extensions it can change.
        if (file.isDirectory || !BasedPythonFileTypeOverrider.isOverridableExtension(file.extension)) return null
        if (!FileTypeRegistry.getInstance().isFileOfType(file, BasedPythonFileType.INSTANCE)) return null
        return AllIcons.Language.Python
    }

    /** The icon to draw [file] with: its type's, but the Python icon on a `.py` or `.pyi` this plugin owns. */
    fun iconOf(file: VirtualFile): Icon? = pythonIconOf(file) ?: file.fileType.icon
}
