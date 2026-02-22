package com.outfit7.starliteplugin

import com.intellij.codeInsight.navigation.actions.GotoDeclarationHandler
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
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

        val collectedTargets = mutableListOf<NavigationTarget>()
        val psiManager = PsiManager.getInstance(project)

        includeLoop@ for (includedFile in includeGraph) {
            val includedPsiFile = psiManager.findFile(includedFile) ?: continue
            val definitionOffsets = findDefinitionOffsets(includedPsiFile.text, symbol)
            for (nameOffset in definitionOffsets) {
                val targetElement = resolveTargetElement(includedPsiFile, symbol, nameOffset) ?: continue
                collectedTargets.add(
                    NavigationTarget(
                        element = targetElement,
                        file = includedFile,
                        nameOffset = nameOffset,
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
        if (!virtualFile.extension.equals(SHADER_EXTENSION, ignoreCase = true)) {
            return false
        }

        // .shader files are currently handled by TextMate language in this plugin setup.
        return file.language.id.equals(TEXTMATE_LANGUAGE_ID, ignoreCase = true)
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

        val projectRootCandidate = projectRoot?.findFileByRelativePath(includePath)
        if (projectRootCandidate != null && !projectRootCandidate.isDirectory) {
            resolved.add(projectRootCandidate)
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
        projectRoot?.path?.let { rootPath ->
            val file = File(rootPath, includePath)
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

    private fun findDefinitionOffsets(text: String, symbol: String): List<Int> {
        val escaped = Regex.escape(symbol)
        val functionDefinitionRegex = Regex(
            """(?m)^\s*(?:(?:const|in|out|inout|uniform|flat|smooth|noperspective|centroid|patch|sample|highp|mediump|lowp|readonly|writeonly|coherent|volatile|restrict)\s+)*(?:[A-Za-z_][A-Za-z0-9_<>]*\s+)+($escaped)\s*\([^;{}]*\)\s*(?:const\s*)?\{""",
        )
        val variableDefinitionRegex = Regex(
            """(?m)^\s*(?:layout\s*\([^)]*\)\s*)?(?:(?:const|uniform|in|out|inout|flat|smooth|noperspective|centroid|patch|sample|highp|mediump|lowp|readonly|writeonly|coherent|volatile|restrict)\s+)*(?:[A-Za-z_][A-Za-z0-9_<>]*\s+)+($escaped)\b(?:\s*(?:\[[^\]]*])*)\s*(?:=\s*[^;]*)?;""",
        )
        val functionDeclarationRegex = Regex(
            """(?m)^\s*(?:(?:const|in|out|inout|uniform|flat|smooth|noperspective|centroid|patch|sample|highp|mediump|lowp|readonly|writeonly|coherent|volatile|restrict)\s+)*(?:[A-Za-z_][A-Za-z0-9_<>]*\s+)+($escaped)\s*\([^;{}]*\)\s*(?:const\s*)?;""",
        )

        val offsets = linkedSetOf<Int>()
        functionDefinitionRegex.findAll(text).forEach { match ->
            match.groups[1]?.range?.first?.let { offsets.add(it) }
        }
        variableDefinitionRegex.findAll(text).forEach { match ->
            match.groups[1]?.range?.first?.let { offsets.add(it) }
        }
        if (offsets.isEmpty()) {
            functionDeclarationRegex.findAll(text).forEach { match ->
                match.groups[1]?.range?.first?.let { offsets.add(it) }
            }
        }

        return offsets.toList()
    }

    private fun resolveTargetElement(
        psiFile: PsiFile,
        symbol: String,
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
            val elementText = element.text
            if (elementText == symbol) {
                return element
            }
            if (elementText.length > MAX_TARGET_ELEMENT_LENGTH) {
                continue
            }
        }
        return null
    }

    private fun chooseBestTarget(
        targets: List<NavigationTarget>,
        sourceFile: VirtualFile,
        sourceOffset: Int,
    ): PsiElement {
        val inSameFile = targets.filter { it.file == sourceFile }
        if (inSameFile.isNotEmpty()) {
            return inSameFile.minByOrNull { kotlin.math.abs(it.nameOffset - sourceOffset) }!!.element
        }
        return targets.first().element
    }

    private fun Char.isIdentifierChar(): Boolean = this == '_' || this.isLetterOrDigit()

    private companion object {
        const val SHADER_EXTENSION = "shader"
        const val TEXTMATE_LANGUAGE_ID = "textmate"
        const val MAX_TARGETS_BEFORE_ABORT = 64
        const val MAX_TARGET_ELEMENT_LENGTH = 256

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

    private data class NavigationTarget(
        val element: PsiElement,
        val file: VirtualFile,
        val nameOffset: Int,
    )
}
