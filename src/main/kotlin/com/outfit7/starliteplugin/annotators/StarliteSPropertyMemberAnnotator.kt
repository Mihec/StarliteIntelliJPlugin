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

        val memberTargetsByName = session.getUserData(MEMBER_TARGETS_IN_SESSION_KEY) ?: collectSPropertyMemberTargets(
            file,
            virtualFile,
            extension,
        ).also { session.putUserData(MEMBER_TARGETS_IN_SESSION_KEY, it) }
        if (memberTargetsByName.isEmpty()) {
            return
        }

        val targetsForElement = memberTargetsByName[element.text] ?: return
        if (!shouldHighlightElement(element, targetsForElement)) {
            return
        }

        val highlightTextAttributes = TextAttributes(
            StarliteHighlightSettings.getInstance().sPropertyMemberColor(),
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

    private fun collectSPropertyMemberTargets(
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
            for (declaration in extractSPropertyMemberDeclarations(text)) {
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

    private fun extractSPropertyMemberDeclarations(text: String): List<SPropertyMemberDeclaration> {
        val declarations = mutableListOf<SPropertyMemberDeclaration>()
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

            val declarationText = text.substring(declarationStart, declarationEnd).trimEnd()
            val memberName = extractMemberNameFromDeclaration(declarationText)
            if (memberName != null) {
                declarations += SPropertyMemberDeclaration(
                    name = memberName.name,
                    nameRange = TextRange(
                        declarationStart + memberName.relativeRange.startOffset,
                        declarationStart + memberName.relativeRange.endOffset,
                    ),
                )
            }

            searchFrom = declarationEnd + 1
        }

        return declarations
    }

    private fun extractMemberNameFromDeclaration(declaration: String): IdentifierExtraction? {
        val declarationBeforeEquals = declaration.substringBefore('=').trimEnd()
        val declarationWithoutBraceInit = declarationBeforeEquals.replace(BRACE_INITIALIZER_SUFFIX_PATTERN, "").trimEnd()

        FUNCTION_POINTER_MEMBER_NAME_PATTERN.find(declarationWithoutBraceInit)?.let { match ->
            val group = match.groups[1] ?: return null
            return IdentifierExtraction(
                name = group.value,
                relativeRange = TextRange(group.range.first, group.range.last + 1),
            )
        }

        val declarationWithoutCtorInit = declarationWithoutBraceInit.replace(PAREN_INITIALIZER_SUFFIX_PATTERN, "").trimEnd()
        val match = SIMPLE_MEMBER_NAME_PATTERN.find(declarationWithoutCtorInit) ?: return null
        val group = match.groups[1] ?: return null
        return IdentifierExtraction(
            name = group.value,
            relativeRange = TextRange(group.range.first, group.range.last + 1),
        )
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

    private data class SPropertyMemberDeclaration(
        val name: String,
        val nameRange: TextRange,
    )

    private data class IdentifierExtraction(
        val name: String,
        val relativeRange: TextRange,
    )

    private companion object {
        const val CPP_LANGUAGE_ID = "ObjectiveC"
        const val SPROPERTY_MACRO = "SPROPERTY"
        val MEMBER_TARGETS_IN_SESSION_KEY = Key.create<Map<String, List<SmartPsiElementPointer<PsiElement>>>>(
            "starlite.sproperty.annotator.memberTargets",
        )

        val CPP_SOURCE_EXTENSIONS = setOf("cc", "cpp", "cxx")
        val CPP_HEADER_EXTENSIONS = setOf("h", "hh", "hpp", "hxx")
        val IDENTIFIER_PATTERN = Regex("""[A-Za-z_][A-Za-z0-9_]*""")

        val BRACE_INITIALIZER_SUFFIX_PATTERN = Regex("""\{[^{}]*}\s*$""")
        val PAREN_INITIALIZER_SUFFIX_PATTERN = Regex("""\([^()]*\)\s*$""")
        val FUNCTION_POINTER_MEMBER_NAME_PATTERN = Regex("""\(\s*\*\s*([A-Za-z_][A-Za-z0-9_]*)\s*\)""")
        val SIMPLE_MEMBER_NAME_PATTERN = Regex("""([A-Za-z_][A-Za-z0-9_]*)\s*(?:\[[^\]]*])?\s*$""")
    }
}
