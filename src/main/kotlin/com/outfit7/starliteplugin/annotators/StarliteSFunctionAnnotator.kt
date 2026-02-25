package com.outfit7.starliteplugin.annotators

import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.Annotator
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.SmartPsiElementPointer
import com.outfit7.starliteplugin.StarliteHighlightSettings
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

        val functionTargetsByName = session.getUserData(FUNCTION_TARGETS_IN_SESSION_KEY) ?: collectSFunctionTargets(
            file,
            virtualFile,
            extension,
        ).also { session.putUserData(FUNCTION_TARGETS_IN_SESSION_KEY, it) }
        if (functionTargetsByName.isEmpty()) {
            return
        }

        val targetsForElement = functionTargetsByName[element.text] ?: return
        if (!shouldHighlightElement(element, targetsForElement)) {
            return
        }

        val highlightTextAttributes = TextAttributes(
            StarliteHighlightSettings.getInstance().sFunctionColor(),
            null,
            null,
            null,
            Font.PLAIN,
        )

        holder.newSilentAnnotation(HighlightSeverity.INFORMATION)
            .range(element)
            .enforcedTextAttributes(highlightTextAttributes)
            .create()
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

    private fun collectSFunctionTargets(
        file: PsiFile,
        virtualFile: VirtualFile,
        extension: String,
    ): Map<String, List<SmartPsiElementPointer<PsiElement>>> {
        val targetsByName = linkedMapOf<String, MutableList<SmartPsiElementPointer<PsiElement>>>()
        val seenTargets = hashSetOf<String>()
        val pointerManager = SmartPointerManager.getInstance(file.project)
        val psiManager = PsiManager.getInstance(file.project)

        fun collectFrom(psiFile: PsiFile, text: String) {
            val psiVirtualFile = psiFile.virtualFile ?: return
            for (declaration in extractSFunctionDeclarations(text)) {
                val identifierElement = findIdentifierLeafAtRange(psiFile, declaration.nameRange, declaration.name) ?: continue
                val targetKey = declaration.name + "@" + psiVirtualFile.path + ":" + identifierElement.textOffset
                if (!seenTargets.add(targetKey)) {
                    continue
                }

                targetsByName.getOrPut(declaration.name) { mutableListOf() }
                    .add(pointerManager.createSmartPsiElementPointer(identifierElement))
            }
        }

        collectFrom(file, file.text)

        if (extension in CPP_SOURCE_EXTENSIONS) {
            val headerFile = findPairedHeaderFile(virtualFile)
            val headerPsiFile = headerFile?.let { psiManager.findFile(it) }
            if (headerPsiFile != null) {
                collectFrom(headerPsiFile, headerPsiFile.text)
            }
        }

        return targetsByName
    }

    private fun findPairedHeaderFile(sourceFile: VirtualFile): VirtualFile? {
        val parent = sourceFile.parent ?: return null
        val baseName = sourceFile.nameWithoutExtension
        for (headerExtension in CPP_HEADER_EXTENSIONS) {
            parent.findChild("$baseName.$headerExtension")?.let { return it }
        }
        return null
    }

    private fun shouldHighlightElement(
        element: PsiElement,
        targets: List<SmartPsiElementPointer<PsiElement>>,
    ): Boolean {
        if (matchesAnyTarget(element, targets)) {
            return true
        }

        for (reference in element.references) {
            val resolved = runCatching { reference.resolve() }.getOrNull() ?: continue
            if (matchesAnyTarget(resolved, targets)) {
                return true
            }

            val navigationElement = resolved.navigationElement
            if (navigationElement !== resolved && matchesAnyTarget(navigationElement, targets)) {
                return true
            }
        }

        return false
    }

    private fun matchesAnyTarget(
        candidate: PsiElement,
        targets: List<SmartPsiElementPointer<PsiElement>>,
    ): Boolean {
        val candidateRange = candidate.textRange ?: return false
        val candidateFile = candidate.containingFile?.virtualFile ?: return false

        for (target in targets) {
            val targetElement = target.element ?: continue
            val targetFile = targetElement.containingFile?.virtualFile ?: continue
            if (candidateFile != targetFile) {
                continue
            }

            val targetOffset = targetElement.textOffset
            if (targetOffset >= candidateRange.startOffset && targetOffset < candidateRange.endOffset) {
                return true
            }
        }

        return false
    }

    private fun extractSFunctionDeclarations(text: String): List<SFunctionDeclaration> {
        val declarations = mutableListOf<SFunctionDeclaration>()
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

            val declarationText = text.substring(declarationStart, declarationEnd).trimEnd()
            val functionName = extractFunctionNameFromDeclaration(declarationText)
            if (functionName != null) {
                declarations += SFunctionDeclaration(
                    name = functionName.name,
                    nameRange = TextRange(
                        declarationStart + functionName.relativeRange.startOffset,
                        declarationStart + functionName.relativeRange.endOffset,
                    ),
                )
            }

            searchFrom = declarationEnd + 1
        }

        return declarations
    }

    private fun extractFunctionNameFromDeclaration(declaration: String): IdentifierExtraction? {
        val functionMatch = FUNCTION_NAME_PATTERN.findAll(declaration).lastOrNull() ?: return null
        val functionGroup = functionMatch.groups[1] ?: return null
        val rawName = functionGroup.value.trim()
        if (rawName.isEmpty()) {
            return null
        }

        val qualifierSeparatorIndex = rawName.lastIndexOf("::")
        val baseNameStartInRaw = if (qualifierSeparatorIndex >= 0) qualifierSeparatorIndex + 2 else 0
        val baseNameWithDestructor = rawName.substring(baseNameStartInRaw)
        val destructorPrefixLength = if (baseNameWithDestructor.startsWith("~")) 1 else 0
        val functionName = baseNameWithDestructor.substring(destructorPrefixLength)
            .takeIf { it.isNotEmpty() && it !in NON_FUNCTION_TOKENS }
            ?: return null

        val absoluteStartInDeclaration = functionGroup.range.first + baseNameStartInRaw + destructorPrefixLength
        val absoluteEndInDeclaration = absoluteStartInDeclaration + functionName.length
        if (absoluteEndInDeclaration > declaration.length) {
            return null
        }

        return IdentifierExtraction(
            name = functionName,
            relativeRange = TextRange(absoluteStartInDeclaration, absoluteEndInDeclaration),
        )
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

    private fun findIdentifierLeafAtRange(
        psiFile: PsiFile,
        range: TextRange,
        expectedName: String,
    ): PsiElement? {
        if (range.startOffset < 0 || range.endOffset > psiFile.textLength || range.startOffset >= range.endOffset) {
            return null
        }

        var offset = range.startOffset
        while (offset < range.endOffset) {
            val element = psiFile.findElementAt(offset) ?: break
            val elementRange = element.textRange ?: break

            if (isIdentifierElement(element) &&
                element.text == expectedName &&
                elementRange.startOffset >= range.startOffset &&
                elementRange.endOffset <= range.endOffset
            ) {
                return element
            }

            val nextOffset = elementRange.endOffset
            offset = if (nextOffset <= offset) offset + 1 else nextOffset
        }

        return null
    }

    private data class SFunctionDeclaration(
        val name: String,
        val nameRange: TextRange,
    )

    private data class IdentifierExtraction(
        val name: String,
        val relativeRange: TextRange,
    )

    private companion object {
        const val CPP_LANGUAGE_ID = "ObjectiveC"
        const val SFUNCTION_MACRO = "SFUNCTION"
        val FUNCTION_TARGETS_IN_SESSION_KEY = Key.create<Map<String, List<SmartPsiElementPointer<PsiElement>>>>(
            "starlite.sfunction.annotator.functionTargets",
        )

        val CPP_SOURCE_EXTENSIONS = setOf("cc", "cpp", "cxx")
        val CPP_HEADER_EXTENSIONS = setOf("h", "hh", "hpp", "hxx")
        val IDENTIFIER_PATTERN = Regex("""[A-Za-z_][A-Za-z0-9_]*""")

        val FUNCTION_NAME_PATTERN = Regex("""([~A-Za-z_][A-Za-z0-9_:~]*)\s*\(""")
        val NON_FUNCTION_TOKENS = setOf("if", "for", "while", "switch", "catch")
    }
}
