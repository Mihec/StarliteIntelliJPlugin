package com.outfit7.starliteplugin.shaders

import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.codeStyle.ExternalFormatProcessor

class StarliteSShaderExternalFormatProcessor : ExternalFormatProcessor {
    override fun activeForFile(source: PsiFile): Boolean {
        val virtualFile = source.virtualFile ?: return false
        if (!virtualFile.isValid || virtualFile.isDirectory) {
            return false
        }
        val extension = virtualFile.extension ?: return false
        return extension.equals(SHADER_FILE_EXTENSION, ignoreCase = true) ||
            extension.equals(SHADER_INCLUDE_FILE_EXTENSION, ignoreCase = true)
    }

    override fun format(
        source: PsiFile,
        range: TextRange,
        canChangeWhiteSpacesOnly: Boolean,
        quickFormat: Boolean,
        formatContextAroundRange: Boolean,
        formattingStartOffset: Int,
    ): TextRange {
        val virtualFile = source.virtualFile ?: return range
        val document = source.viewProvider.document ?: return range
        val originalContent = document.text
        val formattedContent = if (virtualFile.extension.equals(SHADER_INCLUDE_FILE_EXTENSION, ignoreCase = true)) {
            StarliteSShaderFormatter.formatShaderInclude(originalContent)
        } else {
            StarliteSShaderFormatter.format(originalContent)
        }
        if (formattedContent == originalContent) {
            return TextRange(0, document.textLength)
        }

        document.setText(formattedContent)
        PsiDocumentManager.getInstance(source.project).commitDocument(document)
        return TextRange(0, formattedContent.length)
    }

    override fun indent(source: PsiFile, lineStartOffset: Int): String? = null

    override fun getId(): String = ID

    companion object {
        private const val ID = "starlite.sshader.external.formatter"
        private const val SHADER_FILE_EXTENSION = "shader"
        private const val SHADER_INCLUDE_FILE_EXTENSION = "sh"
    }
}
