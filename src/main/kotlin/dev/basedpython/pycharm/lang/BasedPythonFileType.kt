package dev.basedpython.pycharm.lang

import com.intellij.openapi.fileTypes.LanguageFileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import dev.basedpython.pycharm.BasedPythonIcons
import dev.basedpython.pycharm.lang.dialect.BasedPythonFileTypeOverrider
import java.nio.charset.Charset
import javax.swing.Icon

class BasedPythonFileType private constructor() : LanguageFileType(BasedPythonLanguage) {

    override fun getName(): String = "basedpython"
    override fun getDescription(): String = "basedpython source file"
    override fun getDefaultExtension(): String = "by"
    override fun getIcon(): Icon = ICON

    /**
     * Of a `.py` or `.pyi` basedpython owns, the encoding its coding cookie declares, which python reads
     * it in ([PythonEncodingDeclaration]), as the file is loaded; the IDE's otherwise, and of a `.by`.
     * Measured: without it a latin-1 `.py` declaring so was read as UTF-8, its `é` a replacement character.
     */
    override fun getCharset(file: VirtualFile, content: ByteArray): String? =
        if (readsCookie(file)) PythonEncodingDeclaration.charset(content)?.name() else null

    /** As [getCharset], of the text of the file's document, as it is saved. */
    override fun extractCharsetFromFileContent(project: Project?, file: VirtualFile?, content: CharSequence): Charset? =
        if (file != null && readsCookie(file)) PythonEncodingDeclaration.charset(content) else null

    private fun readsCookie(file: VirtualFile): Boolean =
        file.extension?.lowercase() in BasedPythonFileTypeOverrider.OVERRIDABLE_EXTENSIONS

    companion object {
        @JvmField
        val INSTANCE: BasedPythonFileType = BasedPythonFileType()

        private val ICON: Icon = BasedPythonIcons.Logo
    }
}
