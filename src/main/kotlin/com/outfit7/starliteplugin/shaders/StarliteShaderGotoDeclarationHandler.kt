package com.outfit7.starliteplugin.shaders

import com.intellij.codeInsight.navigation.actions.GotoDeclarationHandler
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.impl.FakePsiElement
import com.outfit7.starliteplugin.StarlitePlatformPaths
import java.io.File
import java.nio.file.Path

class StarliteShaderGotoDeclarationHandler : GotoDeclarationHandler {
    fun resolveTargetForSymbol(
        file: PsiFile,
        symbol: String,
        sourceOffset: Int,
    ): PsiElement? {
        if (symbol.isEmpty() || symbol in NON_NAVIGABLE_IDENTIFIERS) {
            return null
        }

        val virtualFile = file.virtualFile ?: return null
        if (!isShaderFile(file, virtualFile)) {
            return null
        }

        val project = file.project
        val projectRoot = project.basePath?.let { LocalFileSystem.getInstance().findFileByPath(it) }
        val includeGraph = collectIncludeGraph(
            project = project,
            startFile = virtualFile,
            projectRoot = projectRoot,
        )
        val preferFunctionImplementation = sourceLooksLikeFunctionCall(
            text = file.text,
            sourceOffset = sourceOffset,
        )

        val collectedTargets = mutableListOf<NavigationTarget>()
        val psiManager = PsiManager.getInstance(project)

        includeLoop@ for (includedFile in includeGraph) {
            val includedPsiFile = psiManager.findFile(includedFile) ?: continue
            val definitionMatches = findDefinitionMatches(
                text = includedPsiFile.text,
                symbol = symbol,
            )
            for (definitionMatch in definitionMatches) {
                val targetElement = resolveTargetElement(includedPsiFile, definitionMatch.nameOffset) ?: continue
                collectedTargets.add(
                    NavigationTarget(
                        element = targetElement,
                        file = includedFile,
                        nameOffset = definitionMatch.nameOffset,
                        kind = definitionMatch.kind,
                    ),
                )
                if (collectedTargets.size >= MAX_TARGETS_BEFORE_ABORT) {
                    break@includeLoop
                }
            }
        }

        if (collectedTargets.isEmpty()) {
            return null
        }

        return chooseBestTarget(
            targets = collectedTargets,
            sourceFile = virtualFile,
            sourceOffset = sourceOffset,
            preferFunctionImplementation = preferFunctionImplementation,
        )
    }

    override fun getGotoDeclarationTargets(
        sourceElement: PsiElement?,
        offset: Int,
        editor: Editor,
    ): Array<PsiElement>? {
        if (sourceElement == null) {
            return null
        }

        val file = sourceElement.containingFile ?: return null
        val virtualFile = file.virtualFile ?: return null
        if (!isShaderFile(file, virtualFile)) {
            return null
        }

        val symbol = extractSymbolAtOffset(file.text, offset) ?: return null
        val target = resolveTargetForSymbol(
            file = file,
            symbol = symbol,
            sourceOffset = offset,
        ) ?: return null

        return arrayOf(target)
    }

    private fun isShaderFile(file: PsiFile, virtualFile: VirtualFile): Boolean {
        val extension = virtualFile.extension ?: return false
        if (
            !extension.equals(SHADER_EXTENSION, ignoreCase = true) &&
            !extension.equals(SHADER_INCLUDE_EXTENSION, ignoreCase = true)
        ) {
            return false
        }

        return true
    }

    private fun extractSymbolAtOffset(text: String, offset: Int): String? {
        if (text.isEmpty()) {
            return null
        }

        val safeOffset = when {
            offset < 0 -> return null
            offset >= text.length -> text.length - 1
            else -> offset
        }

        if (!text[safeOffset].isIdentifierChar()) {
            return null
        }
        val symbolIndex = safeOffset

        var start = symbolIndex
        while (start > 0 && text[start - 1].isIdentifierChar()) {
            start--
        }

        var end = symbolIndex
        while (end < text.length && text[end].isIdentifierChar()) {
            end++
        }

        if (start >= end) {
            return null
        }

        return text.substring(start, end)
    }

    private fun collectIncludeGraph(
        project: com.intellij.openapi.project.Project,
        startFile: VirtualFile,
        projectRoot: VirtualFile?,
    ): List<VirtualFile> {
        val result = mutableListOf<VirtualFile>()
        val queue = ArrayDeque<VirtualFile>()
        val visited = mutableSetOf<String>()
        val psiManager = PsiManager.getInstance(project)

        queue.add(startFile)
        while (queue.isNotEmpty()) {
            val currentFile = queue.removeFirst()
            val key = fileKey(currentFile)
            if (!visited.add(key)) {
                continue
            }

            result.add(currentFile)

            val currentPsiFile = psiManager.findFile(currentFile) ?: continue
            val currentText = currentPsiFile.text
            for (includeMatch in INCLUDE_DIRECTIVE_REGEX.findAll(currentText)) {
                val includePath = includeMatch.groupValues[2]
                for (resolvedInclude in resolveIncludeTargets(currentFile, projectRoot, includePath)) {
                    val includeKey = fileKey(resolvedInclude)
                    if (!visited.contains(includeKey)) {
                        queue.add(resolvedInclude)
                    }
                }
            }
        }

        return result
    }

    private fun resolveIncludeTargets(
        includingFile: VirtualFile,
        projectRoot: VirtualFile?,
        includePathRaw: String,
    ): List<VirtualFile> {
        val includePath = includePathRaw.trim().replace('\\', '/')
        if (includePath.isEmpty()) {
            return emptyList()
        }

        val resolved = linkedSetOf<VirtualFile>()

        val currentDirCandidate = includingFile.parent?.findFileByRelativePath(includePath)
        if (currentDirCandidate != null && !currentDirCandidate.isDirectory) {
            resolved.add(currentDirCandidate)
        }

        for (sdkIncludeRoot in starliteShaderCompilerIncludeRoots(projectRoot)) {
            val sdkCandidate = sdkIncludeRoot.findFileByRelativePath(includePath)
            if (sdkCandidate != null && !sdkCandidate.isDirectory) {
                resolved.add(sdkCandidate)
            }
        }

        if (resolved.isNotEmpty()) {
            return resolved.toList()
        }

        // Fallback for odd relative paths by trying LocalFileSystem path resolution.
        includingFile.parent?.path?.let { parentPath ->
            val file = File(parentPath, includePath)
            LocalFileSystem.getInstance().findFileByIoFile(file)?.takeIf { !it.isDirectory }?.let { resolved.add(it) }
        }
        for (sdkIncludeRoot in starliteShaderCompilerIncludeRoots(projectRoot)) {
            val file = File(sdkIncludeRoot.path, includePath)
            LocalFileSystem.getInstance().findFileByIoFile(file)?.takeIf { !it.isDirectory }?.let { resolved.add(it) }
        }

        return resolved.toList()
    }

    private fun starliteShaderCompilerIncludeRoots(projectRoot: VirtualFile?): List<VirtualFile> {
        val localFileSystem = LocalFileSystem.getInstance()
        val projectRootPath = projectRoot?.path?.let { Path.of(it) }
        return StarlitePlatformPaths.starliteShaderCompilerIncludeRoots(projectRootPath)
            .mapNotNull { localFileSystem.findFileByIoFile(it.toFile()) }
            .filter { it.isDirectory }
    }

    private fun fileKey(file: VirtualFile): String {
        return runCatching { File(file.path).canonicalPath }.getOrElse { file.path }
    }

    private fun findDefinitionMatches(text: String, symbol: String): List<DefinitionMatch> {
        val escaped = Regex.escape(symbol)
        val functionDefinitionRegex = Regex(
            """(?m)^\s*(?!(?:$NON_DECLARATION_PREFIX_KEYWORDS)\b)(?:(?:$FUNCTION_QUALIFIER_KEYWORDS)\s+)*(?:$TYPE_TOKEN_PATTERN\s+)+($escaped)\s*\([^;{}]*\)\s*(?:const\s*)?$OPTIONAL_FUNCTION_SEMANTIC_PATTERN\s*\{""",
        )
        val variableDefinitionRegex = Regex(
            """(?m)^\s*(?:layout\s*\([^)]*\)\s*)?(?:(?:$FUNCTION_QUALIFIER_KEYWORDS)\s+)*(?:$TYPE_TOKEN_PATTERN\s+)+($escaped)\b(?:\s*(?:\[[^\]]*])*)\s*(?:=\s*[^;]*)?;""",
        )
        val functionDeclarationRegex = Regex(
            """(?m)^\s*(?!(?:$NON_DECLARATION_PREFIX_KEYWORDS)\b)(?:(?:$FUNCTION_QUALIFIER_KEYWORDS)\s+)*(?:$TYPE_TOKEN_PATTERN\s+)+($escaped)\s*\([^;{}]*\)\s*(?:const\s*)?$OPTIONAL_FUNCTION_SEMANTIC_PATTERN\s*;""",
        )

        val matchesByOffset = linkedMapOf<Int, NavigationTargetKind>()
        functionDefinitionRegex.findAll(text).forEach { match ->
            match.groups[1]?.range?.first?.let { nameOffset ->
                matchesByOffset[nameOffset] = NavigationTargetKind.FUNCTION_DEFINITION
            }
        }
        variableDefinitionRegex.findAll(text).forEach { match ->
            match.groups[1]?.range?.first?.let { nameOffset ->
                matchesByOffset.putIfAbsent(nameOffset, NavigationTargetKind.VARIABLE_DEFINITION)
            }
        }
        functionDeclarationRegex.findAll(text).forEach { match ->
            match.groups[1]?.range?.first?.let { nameOffset ->
                matchesByOffset.putIfAbsent(nameOffset, NavigationTargetKind.FUNCTION_DECLARATION)
            }
        }

        return matchesByOffset.entries.map { (nameOffset, kind) ->
            DefinitionMatch(
                nameOffset = nameOffset,
                kind = kind,
            )
        }
    }

    private fun sourceLooksLikeFunctionCall(text: String, sourceOffset: Int): Boolean {
        val symbolBounds = symbolBoundsAtOffset(text, sourceOffset) ?: return false
        val afterSymbolIndex = firstNonWhitespaceIndex(text, symbolBounds.second) ?: return false
        return text[afterSymbolIndex] == '('
    }

    private fun symbolBoundsAtOffset(text: String, offset: Int): Pair<Int, Int>? {
        if (text.isEmpty()) {
            return null
        }

        val safeOffset = when {
            offset < 0 -> return null
            offset >= text.length -> text.length - 1
            else -> offset
        }

        val symbolIndex = when {
            text[safeOffset].isIdentifierChar() -> safeOffset
            safeOffset > 0 && text[safeOffset - 1].isIdentifierChar() -> safeOffset - 1
            else -> return null
        }

        var start = symbolIndex
        while (start > 0 && text[start - 1].isIdentifierChar()) {
            start--
        }

        var end = symbolIndex + 1
        while (end < text.length && text[end].isIdentifierChar()) {
            end++
        }

        if (start >= end) {
            return null
        }

        return start to end
    }

    private fun firstNonWhitespaceIndex(text: String, fromIndex: Int): Int? {
        for (index in fromIndex until text.length) {
            if (!text[index].isWhitespace()) {
                return index
            }
        }
        return null
    }

    private fun resolveTargetElement(
        psiFile: PsiFile,
        nameOffset: Int,
    ): PsiElement? {
        val candidateOffsets = listOf(nameOffset, nameOffset + 1, nameOffset - 1)
        for (candidateOffset in candidateOffsets) {
            if (candidateOffset < 0 || candidateOffset >= psiFile.textLength) {
                continue
            }
            val element = psiFile.findElementAt(candidateOffset) ?: continue
            if (element is PsiFile) {
                continue
            }
            return element
        }
        return null
    }

    private fun chooseBestTarget(
        targets: List<NavigationTarget>,
        sourceFile: VirtualFile,
        sourceOffset: Int,
        preferFunctionImplementation: Boolean,
    ): PsiElement {
        val kindPriority = if (preferFunctionImplementation) {
            listOf(
                NavigationTargetKind.FUNCTION_DEFINITION,
                NavigationTargetKind.FUNCTION_DECLARATION,
                NavigationTargetKind.VARIABLE_DEFINITION,
            )
        } else {
            listOf(
                NavigationTargetKind.VARIABLE_DEFINITION,
                NavigationTargetKind.FUNCTION_DEFINITION,
                NavigationTargetKind.FUNCTION_DECLARATION,
            )
        }

        for (kind in kindPriority) {
            val targetsByKind = targets.filter { it.kind == kind }
            if (targetsByKind.isEmpty()) {
                continue
            }

            val inSameFile = targetsByKind.filter { it.file == sourceFile }
            val preferredTargets = if (inSameFile.isNotEmpty()) inSameFile else targetsByKind
            val nearest = preferredTargets.minByOrNull { kotlin.math.abs(it.nameOffset - sourceOffset) }
            if (nearest != null) {
                return toNavigatableElement(nearest)
            }
        }

        return toNavigatableElement(targets.first())
    }

    private fun toNavigatableElement(target: NavigationTarget): PsiElement {
        val targetFile = target.element.containingFile ?: return target.element
        val targetVirtualFile = target.file
        if (!targetVirtualFile.isValid) {
            return target.element
        }

        val safeOffset = target.nameOffset.coerceIn(0, targetFile.textLength)
        return OffsetNavigationElement(
            targetFile = targetFile,
            targetVirtualFile = targetVirtualFile,
            textOffset = safeOffset,
        )
    }

    private fun Char.isIdentifierChar(): Boolean = this == '_' || this.isLetterOrDigit()

    private data class NavigationTarget(
        val element: PsiElement,
        val file: VirtualFile,
        val nameOffset: Int,
        val kind: NavigationTargetKind,
    )

    private data class DefinitionMatch(
        val nameOffset: Int,
        val kind: NavigationTargetKind,
    )

    private enum class NavigationTargetKind {
        FUNCTION_DEFINITION,
        FUNCTION_DECLARATION,
        VARIABLE_DEFINITION,
    }

    private class OffsetNavigationElement(
        private val targetFile: PsiFile,
        private val targetVirtualFile: VirtualFile,
        private val textOffset: Int,
    ) : FakePsiElement() {
        override fun getParent(): PsiElement = targetFile

        override fun getContainingFile(): PsiFile = targetFile

        override fun getTextOffset(): Int = textOffset

        override fun navigate(requestFocus: Boolean) {
            OpenFileDescriptor(targetFile.project, targetVirtualFile, textOffset).navigate(requestFocus)
        }

        override fun canNavigate(): Boolean = true

        override fun canNavigateToSource(): Boolean = true
    }

    private companion object {
        const val SHADER_EXTENSION = "shader"
        const val SHADER_INCLUDE_EXTENSION = "sh"
        const val MAX_TARGETS_BEFORE_ABORT = 64
        const val MAX_TARGET_ELEMENT_LENGTH = 256

        const val FUNCTION_QUALIFIER_KEYWORDS =
            "const|in|out|inout|uniform|flat|smooth|noperspective|centroid|patch|sample|highp|mediump|lowp|readonly|writeonly|coherent|volatile|restrict"
        const val NON_DECLARATION_PREFIX_KEYWORDS =
            "return|if|else|for|while|do|switch|case|default|break|continue|discard"
        const val TYPE_TOKEN_PATTERN = "(?!(?:$NON_DECLARATION_PREFIX_KEYWORDS)\\b)[A-Za-z_][A-Za-z0-9_<>]*"
        const val OPTIONAL_FUNCTION_SEMANTIC_PATTERN = "(?:\\s*:\\s*[A-Za-z_][A-Za-z0-9_<>]*)?"

        val INCLUDE_DIRECTIVE_REGEX = Regex("""(?m)^\s*#\s*include\s*([<"])([^">]+)[>"]""")

        val NON_NAVIGABLE_IDENTIFIERS = setOf(
            "if",
            "else",
            "for",
            "while",
            "do",
            "switch",
            "case",
            "default",
            "return",
            "break",
            "continue",
            "void",
            "bool",
            "int",
            "uint",
            "float",
            "double",
            "vec2",
            "vec3",
            "vec4",
            "ivec2",
            "ivec3",
            "ivec4",
            "uvec2",
            "uvec3",
            "uvec4",
            "mat2",
            "mat3",
            "mat4",
            "uniform",
            "in",
            "out",
            "inout",
            "const",
        )
    }
}
