package com.outfit7.starliteplugin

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
        return virtualFile.extension.equals("shader", ignoreCase = true)
    }

    override fun format(
        source: PsiFile,
        range: TextRange,
        canChangeWhiteSpacesOnly: Boolean,
        quickFormat: Boolean,
        formatContextAroundRange: Boolean,
        formattingStartOffset: Int,
    ): TextRange {
        val document = source.viewProvider.document ?: return range
        val originalContent = document.text
        val formattedContent = StarliteSShaderFormatter.format(originalContent)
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
    }
}
