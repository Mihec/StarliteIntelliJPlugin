package com.outfit7.starliteplugin

import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.Annotator
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.ui.JBColor
import java.awt.Color
import java.awt.Font

class StarliteSPropertyMemberAnnotator : Annotator {
    override fun annotate(element: PsiElement, holder: AnnotationHolder) {
        val file = holder.currentAnnotationSession.file
        if (element !== file) {
            return
        }

        val virtualFile = file.virtualFile ?: return
        val extension = virtualFile.extension?.lowercase() ?: return
        if (!isSupportedCppFile(file, extension)) {
            return
        }

        val memberNames = collectSPropertyMemberNames(file, virtualFile, extension)
        if (memberNames.isEmpty()) {
            return
        }

        val text = file.text
        for (memberName in memberNames) {
            val memberPattern = Regex("""\b${Regex.escape(memberName)}\b""")
            for (match in memberPattern.findAll(text)) {
                holder.newSilentAnnotation(HighlightSeverity.INFORMATION)
                    .range(TextRange(match.range.first, match.range.last + 1))
                    .enforcedTextAttributes(SPROPERTY_MEMBER_TEXT_ATTRIBUTES)
                    .create()
            }
        }
    }

    private fun isSupportedCppFile(file: PsiFile, extension: String): Boolean {
        if (file.language.id != CPP_LANGUAGE_ID) {
            return false
        }
        return extension == CPP_SOURCE_EXTENSION || extension == CPP_HEADER_EXTENSION
    }

    private fun collectSPropertyMemberNames(file: PsiFile, virtualFile: VirtualFile, extension: String): Set<String> {
        val names = linkedSetOf<String>()
        names += extractSPropertyMemberNames(file.text)

        if (extension == CPP_SOURCE_EXTENSION) {
            val headerFile = findPairedHeaderFile(virtualFile) ?: return names
            val headerText = runCatching { VfsUtilCore.loadText(headerFile) }.getOrNull() ?: return names
            names += extractSPropertyMemberNames(headerText)
        }

        return names
    }

    private fun findPairedHeaderFile(sourceFile: VirtualFile): VirtualFile? {
        val parent = sourceFile.parent ?: return null
        return parent.findChild(sourceFile.nameWithoutExtension + ".$CPP_HEADER_EXTENSION")
    }

    private fun extractSPropertyMemberNames(text: String): Set<String> {
        val names = linkedSetOf<String>()
        var searchFrom = 0

        while (searchFrom < text.length) {
            val macroIndex = text.indexOf(SPROPERTY_MACRO, searchFrom)
            if (macroIndex < 0) {
                break
            }

            var index = skipWhitespace(text, macroIndex + SPROPERTY_MACRO.length)
            if (index >= text.length || text[index] != '(') {
                searchFrom = macroIndex + SPROPERTY_MACRO.length
                continue
            }

            val macroClose = findMatchingParenthesis(text, index)
            if (macroClose < 0) {
                break
            }

            val declarationStart = skipWhitespace(text, macroClose + 1)
            val declarationEnd = text.indexOf(';', declarationStart)
            if (declarationEnd < 0) {
                break
            }

            val declaration = text.substring(declarationStart, declarationEnd).trim()
            val memberName = MEMBER_NAME_PATTERN.find(declaration)?.groupValues?.get(1)
            if (!memberName.isNullOrEmpty()) {
                names += memberName
            }

            searchFrom = declarationEnd + 1
        }

        return names
    }

    private fun findMatchingParenthesis(text: String, openIndex: Int): Int {
        var depth = 0
        for (index in openIndex until text.length) {
            when (text[index]) {
                '(' -> depth++
                ')' -> {
                    depth--
                    if (depth == 0) {
                        return index
                    }
                }
            }
        }
        return -1
    }

    private fun skipWhitespace(text: String, start: Int): Int {
        var index = start
        while (index < text.length && text[index].isWhitespace()) {
            index++
        }
        return index
    }

    private companion object {
        const val CPP_LANGUAGE_ID = "ObjectiveC"
        const val CPP_SOURCE_EXTENSION = "cc"
        const val CPP_HEADER_EXTENSION = "h"
        const val SPROPERTY_MACRO = "SPROPERTY"

        val MEMBER_NAME_PATTERN = Regex("""([A-Za-z_][A-Za-z0-9_]*)\s*(?:\[[^\]]*])?\s*(?:=.*)?$""")

        val SPROPERTY_MEMBER_TEXT_ATTRIBUTES = TextAttributes(
            JBColor(Color(0x0B7285), Color(0x63D8F1)),
            null,
            null,
            null,
            Font.PLAIN,
        )
    }
}
