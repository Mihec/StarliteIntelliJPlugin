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

class StarliteSPropertyMemberAnnotator : Annotator {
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

        val memberNames = session.getUserData(MEMBER_NAMES_IN_SESSION_KEY) ?: collectSPropertyMemberNames(
            file,
            virtualFile,
            extension,
        ).also { session.putUserData(MEMBER_NAMES_IN_SESSION_KEY, it) }
        if (memberNames.isEmpty()) {
            return
        }

        val highlightTextAttributes = TextAttributes(
            StarliteHighlightSettings.getInstance().sPropertyMemberColor(),
            null,
            null,
            null,
            Font.PLAIN,
        )

        if (element.text in memberNames) {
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

    private fun collectSPropertyMemberNames(file: PsiFile, virtualFile: VirtualFile, extension: String): Set<String> {
        val names = linkedSetOf<String>()
        names += extractSPropertyMemberNames(file.text)

        if (extension in CPP_SOURCE_EXTENSIONS) {
            val headerFile = findPairedHeaderFile(virtualFile) ?: return names
            val headerText = runCatching { VfsUtilCore.loadText(headerFile) }.getOrNull() ?: return names
            names += extractSPropertyMemberNames(headerText)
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
            val memberName = extractMemberNameFromDeclaration(declaration)
            if (!memberName.isNullOrEmpty()) {
                names += memberName
            }

            searchFrom = declarationEnd + 1
        }

        return names
    }

    private fun extractMemberNameFromDeclaration(declaration: String): String? {
        val declarationBeforeEquals = declaration.substringBefore('=').trim()
        val declarationWithoutBraceInit = declarationBeforeEquals.replace(BRACE_INITIALIZER_SUFFIX_PATTERN, "").trim()

        FUNCTION_POINTER_MEMBER_NAME_PATTERN.find(declarationWithoutBraceInit)?.let { match ->
            return match.groupValues[1]
        }

        val declarationWithoutCtorInit = declarationWithoutBraceInit.replace(PAREN_INITIALIZER_SUFFIX_PATTERN, "").trim()
        return SIMPLE_MEMBER_NAME_PATTERN.find(declarationWithoutCtorInit)?.groupValues?.get(1)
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
        const val SPROPERTY_MACRO = "SPROPERTY"
        val MEMBER_NAMES_IN_SESSION_KEY = Key.create<Set<String>>("starlite.sproperty.annotator.memberNames")

        val CPP_SOURCE_EXTENSIONS = setOf("cc", "cpp", "cxx")
        val CPP_HEADER_EXTENSIONS = setOf("h", "hh", "hpp", "hxx")
        val IDENTIFIER_PATTERN = Regex("""[A-Za-z_][A-Za-z0-9_]*""")

        val BRACE_INITIALIZER_SUFFIX_PATTERN = Regex("""\{[^{}]*}\s*$""")
        val PAREN_INITIALIZER_SUFFIX_PATTERN = Regex("""\([^()]*\)\s*$""")
        val FUNCTION_POINTER_MEMBER_NAME_PATTERN = Regex("""\(\s*\*\s*([A-Za-z_][A-Za-z0-9_]*)\s*\)""")
        val SIMPLE_MEMBER_NAME_PATTERN = Regex("""([A-Za-z_][A-Za-z0-9_]*)\s*(?:\[[^\]]*])?\s*$""")
    }
}
