package com.outfit7.starliteplugin

import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.Annotator
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import java.awt.Font

class StarliteSFunctionAnnotator : Annotator {
    override fun annotate(element: PsiElement, holder: AnnotationHolder) {
        val session = holder.currentAnnotationSession
        if (!isIdentifierElement(element)) {
            return
        }

        val file = session.file

        val virtualFile = file.virtualFile ?: return
        val extension = virtualFile.extension?.lowercase() ?: return
        if (!isSupportedCppFile(file, extension)) {
            return
        }

        val functionNames = session.getUserData(FUNCTION_NAMES_IN_SESSION_KEY) ?: collectSFunctionNames(
            file,
            virtualFile,
            extension,
        ).also { session.putUserData(FUNCTION_NAMES_IN_SESSION_KEY, it) }
        if (functionNames.isEmpty()) {
            return
        }

        val highlightTextAttributes = TextAttributes(
            StarliteHighlightSettings.getInstance().sFunctionColor(),
            null,
            null,
            null,
            Font.PLAIN,
        )

        if (element.text in functionNames) {
            holder.newSilentAnnotation(HighlightSeverity.INFORMATION)
                .range(element)
                .enforcedTextAttributes(highlightTextAttributes)
                .create()
        }
    }

    private fun isIdentifierElement(element: PsiElement): Boolean {
        if (element.firstChild != null) {
            return false
        }
        return IDENTIFIER_PATTERN.matches(element.text)
    }

    private fun isSupportedCppFile(file: PsiFile, extension: String): Boolean {
        if (file.language.id != CPP_LANGUAGE_ID) {
            return false
        }
        return extension in CPP_SOURCE_EXTENSIONS || extension in CPP_HEADER_EXTENSIONS
    }

    private fun collectSFunctionNames(file: PsiFile, virtualFile: VirtualFile, extension: String): Set<String> {
        val names = linkedSetOf<String>()
        names += extractSFunctionNames(file.text)

        if (extension in CPP_SOURCE_EXTENSIONS) {
            val headerFile = findPairedHeaderFile(virtualFile) ?: return names
            val headerText = runCatching { VfsUtilCore.loadText(headerFile) }.getOrNull() ?: return names
            names += extractSFunctionNames(headerText)
        }

        return names
    }

    private fun findPairedHeaderFile(sourceFile: VirtualFile): VirtualFile? {
        val parent = sourceFile.parent ?: return null
        val baseName = sourceFile.nameWithoutExtension
        for (headerExtension in CPP_HEADER_EXTENSIONS) {
            parent.findChild("$baseName.$headerExtension")?.let { return it }
        }
        return null
    }

    private fun extractSFunctionNames(text: String): Set<String> {
        val names = linkedSetOf<String>()
        var searchFrom = 0

        while (searchFrom < text.length) {
            val macroIndex = text.indexOf(SFUNCTION_MACRO, searchFrom)
            if (macroIndex < 0) {
                break
            }

            var index = skipWhitespace(text, macroIndex + SFUNCTION_MACRO.length)
            if (index >= text.length || text[index] != '(') {
                searchFrom = macroIndex + SFUNCTION_MACRO.length
                continue
            }

            val macroClose = findMatchingParenthesis(text, index)
            if (macroClose < 0) {
                break
            }

            val declarationStart = skipWhitespace(text, macroClose + 1)
            val declarationEnd = findDeclarationEnd(text, declarationStart)
            if (declarationEnd < 0) {
                break
            }

            val declaration = text.substring(declarationStart, declarationEnd).trim()
            val functionNameCandidate = FUNCTION_NAME_PATTERN.findAll(declaration).lastOrNull()?.groupValues?.get(1)
            val functionName = functionNameCandidate
                ?.trim()
                ?.trimStart('~')
                ?.substringAfterLast("::")
                ?.takeIf { it.isNotEmpty() && it !in NON_FUNCTION_TOKENS }
            if (functionName != null) {
                names += functionName
            }

            searchFrom = declarationEnd + 1
        }

        return names
    }

    private fun findDeclarationEnd(text: String, declarationStart: Int): Int {
        val semicolonIndex = text.indexOf(';', declarationStart)
        val braceIndex = text.indexOf('{', declarationStart)

        return when {
            semicolonIndex < 0 && braceIndex < 0 -> -1
            semicolonIndex < 0 -> braceIndex
            braceIndex < 0 -> semicolonIndex
            else -> minOf(semicolonIndex, braceIndex)
        }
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
        const val SFUNCTION_MACRO = "SFUNCTION"
        val FUNCTION_NAMES_IN_SESSION_KEY = Key.create<Set<String>>("starlite.sfunction.annotator.functionNames")

        val CPP_SOURCE_EXTENSIONS = setOf("cc", "cpp", "cxx")
        val CPP_HEADER_EXTENSIONS = setOf("h", "hh", "hpp", "hxx")
        val IDENTIFIER_PATTERN = Regex("""[A-Za-z_][A-Za-z0-9_]*""")

        val FUNCTION_NAME_PATTERN = Regex("""([~A-Za-z_][A-Za-z0-9_:~]*)\s*\(""")
        val NON_FUNCTION_TOKENS = setOf("if", "for", "while", "switch", "catch")
    }
}
