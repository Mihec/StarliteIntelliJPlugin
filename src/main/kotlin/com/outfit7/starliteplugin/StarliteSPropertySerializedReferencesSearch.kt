package com.outfit7.starliteplugin

import com.fasterxml.jackson.core.JsonFactory
import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.core.JsonToken
import com.intellij.openapi.application.QueryExecutorBase
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiReference
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.search.FilenameIndex
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.LocalSearchScope
import com.intellij.psi.search.SearchScope
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.util.Processor

class StarliteSPropertySerializedReferencesSearch :
    QueryExecutorBase<PsiReference, ReferencesSearch.SearchParameters>(true) {

    override fun processQuery(
        queryParameters: ReferencesSearch.SearchParameters,
        consumer: Processor<in PsiReference>,
    ) {
        val elementToSearch = queryParameters.elementToSearch as? PsiNamedElement ?: return
        val memberName = elementToSearch.name ?: return

        val sourceVirtualFile = elementToSearch.containingFile?.virtualFile ?: return
        val headerFile = resolveHeaderFile(sourceVirtualFile) ?: return
        val headerText = runCatching { VfsUtilCore.loadText(headerFile) }.getOrNull() ?: return
        if (!isSPropertyMemberTarget(elementToSearch, memberName, headerFile, headerText)) {
            return
        }

        val headerMetaFile = findHeaderMetaFile(headerFile) ?: return
        val headerMetaText = runCatching { VfsUtilCore.loadText(headerMetaFile) }.getOrNull() ?: return
        val classGuid = extractClassGuid(headerMetaText) ?: return

        val project = elementToSearch.project
        val targetPointer = SmartPointerManager.getInstance(project).createSmartPsiElementPointer(elementToSearch as PsiElement)
        val psiManager = PsiManager.getInstance(project)
        val filesToScan = collectFilesToScan(project, queryParameters.effectiveSearchScope)

        for (file in filesToScan) {
            ProgressManager.checkCanceled()
            val text = runCatching { VfsUtilCore.loadText(file) }.getOrNull() ?: continue
            val occurrences = runCatching {
                findSerializedMemberOccurrences(text, classGuid, memberName)
            }.onFailure { error ->
                // Some serialized assets may be malformed or partially written; skip and keep searching.
                LOG.debug("Failed to parse serialized file: ${file.path}", error)
            }.getOrNull() ?: continue
            if (occurrences.isEmpty()) {
                continue
            }

            val psiFile = psiManager.findFile(file) ?: continue
            for (occurrence in occurrences) {
                ProgressManager.checkCanceled()
                val range = sanitizeRange(occurrence.range, psiFile.textLength) ?: continue
                if (!consumer.process(StarliteSerializedMemberReference(psiFile, range, targetPointer))) {
                    return
                }
            }
        }
    }

    private fun resolveHeaderFile(file: VirtualFile): VirtualFile? {
        return when (file.extension?.lowercase()) {
            HEADER_FILE_EXTENSION -> file
            SOURCE_FILE_EXTENSION -> file.parent?.findChild(file.nameWithoutExtension + ".$HEADER_FILE_EXTENSION")
            else -> null
        }
    }

    private fun isSPropertyMemberTarget(
        elementToSearch: PsiNamedElement,
        memberName: String,
        headerFile: VirtualFile,
        headerText: String,
    ): Boolean {
        val declarations = extractSPropertyMemberDeclarations(headerText).filter { it.name == memberName }
        if (declarations.isEmpty()) {
            return false
        }

        val elementFile = elementToSearch.containingFile?.virtualFile
        if (elementFile != null && elementFile == headerFile) {
            val offset = elementToSearch.textOffset
            return declarations.any { offset in it.declarationRange }
        }

        return true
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

            val declarationText = text.substring(declarationStart, declarationEnd).trim()
            val memberName = SPROPERTY_MEMBER_PATTERN.find(declarationText)?.groupValues?.get(1)
            if (!memberName.isNullOrEmpty()) {
                declarations += SPropertyMemberDeclaration(
                    name = memberName,
                    declarationRange = declarationStart..declarationEnd,
                )
            }

            searchFrom = declarationEnd + 1
        }

        return declarations
    }

    private fun findHeaderMetaFile(headerFile: VirtualFile): VirtualFile? {
        return headerFile.parent?.findChild(headerFile.name + HEADER_META_SUFFIX)
    }

    private fun extractClassGuid(headerMetaText: String): String? {
        return GUID_PATTERN.find(headerMetaText)?.groupValues?.get(1)
    }

    private fun collectFilesToScan(project: Project, searchScope: SearchScope): Set<VirtualFile> {
        val files = linkedSetOf<VirtualFile>()

        when (searchScope) {
            is GlobalSearchScope -> files += collectFilesFromGlobalScope(project, searchScope)
            is LocalSearchScope -> files += searchScope.virtualFiles.filterTo(linkedSetOf()) { isSerializationFile(it) }
            else -> Unit
        }

        val projectScope = GlobalSearchScope.projectScope(project)
        files += collectFilesFromGlobalScope(project, projectScope)
        files += collectFilesFromAssetsTree(project, projectScope)

        return files
    }

    private fun collectFilesFromGlobalScope(project: Project, scope: GlobalSearchScope): Set<VirtualFile> {
        val files = linkedSetOf<VirtualFile>()
        files += FilenameIndex.getAllFilesByExt(project, PREFAB_FILE_EXTENSION, scope)
        files += FilenameIndex.getAllFilesByExt(project, DATA_FILE_EXTENSION, scope)
        if (files.isEmpty()) {
            files += collectFilesFromAssetsTree(project, scope)
        }
        return files
    }

    private fun collectFilesFromAssetsTree(project: Project, scope: GlobalSearchScope): Set<VirtualFile> {
        val basePath = project.basePath ?: return emptySet()
        val projectDir = LocalFileSystem.getInstance().findFileByPath(basePath) ?: return emptySet()
        val files = linkedSetOf<VirtualFile>()

        VfsUtilCore.iterateChildrenRecursively(projectDir, null) { file ->
            ProgressManager.checkCanceled()
            if (file.isDirectory) {
                return@iterateChildrenRecursively true
            }
            if (!isSerializationFile(file)) {
                return@iterateChildrenRecursively true
            }
            if (!isUnderAssetsDirectory(file)) {
                return@iterateChildrenRecursively true
            }
            if (!scope.contains(file)) {
                return@iterateChildrenRecursively true
            }

            files += file
            true
        }

        return files
    }

    private fun isUnderAssetsDirectory(file: VirtualFile): Boolean {
        var current = file.parent
        while (current != null) {
            if (current.name.equals(ASSETS_DIRECTORY_NAME, ignoreCase = true)) {
                return true
            }
            current = current.parent
        }
        return false
    }

    private fun isSerializationFile(file: VirtualFile): Boolean {
        return when (file.extension?.lowercase()) {
            PREFAB_FILE_EXTENSION, DATA_FILE_EXTENSION -> true
            else -> false
        }
    }

    private fun findSerializedMemberOccurrences(
        text: String,
        classGuid: String,
        memberName: String,
    ): List<SerializedMemberOccurrence> {
        val occurrences = mutableListOf<SerializedMemberOccurrence>()
        val parser = runCatching { JSON_FACTORY.createParser(text) }.getOrNull() ?: return occurrences

        parser.use { jsonParser ->
            if (jsonParser.nextToken() == null) {
                return@use
            }
            parseValue(jsonParser, text, classGuid, memberName, occurrences)
        }

        return occurrences
    }

    private fun parseValue(
        parser: JsonParser,
        text: String,
        classGuid: String,
        memberName: String,
        occurrences: MutableList<SerializedMemberOccurrence>,
    ) {
        when (parser.currentToken()) {
            JsonToken.START_OBJECT -> parseObject(parser, text, classGuid, memberName, occurrences)
            JsonToken.START_ARRAY -> parseArray(parser, text, classGuid, memberName, occurrences)
            else -> Unit
        }
    }

    private fun parseArray(
        parser: JsonParser,
        text: String,
        classGuid: String,
        memberName: String,
        occurrences: MutableList<SerializedMemberOccurrence>,
    ) {
        while (parser.nextToken() != JsonToken.END_ARRAY) {
            ProgressManager.checkCanceled()
            parseValue(parser, text, classGuid, memberName, occurrences)
        }
    }

    private fun parseObject(
        parser: JsonParser,
        text: String,
        classGuid: String,
        memberName: String,
        occurrences: MutableList<SerializedMemberOccurrence>,
    ) {
        var scriptMatches = false
        val localMemberOccurrences = mutableListOf<SerializedMemberOccurrence>()

        while (parser.nextToken() != JsonToken.END_OBJECT) {
            ProgressManager.checkCanceled()
            val fieldName = parser.currentName() ?: continue
            val valueToken = parser.nextToken() ?: break

            when (fieldName) {
                SCRIPT_FIELD -> scriptMatches = parseScriptObject(parser, classGuid) || scriptMatches
                USER_FIELD -> localMemberOccurrences += parseUserObject(parser, text, memberName)
                else -> parseValue(parser, text, classGuid, memberName, occurrences)
            }

            if (valueToken == JsonToken.START_OBJECT || valueToken == JsonToken.START_ARRAY) {
                // When parseScriptObject/parseUserObject consume the structure, this no-ops.
                parser.skipChildren()
            }
        }

        if (scriptMatches) {
            occurrences += localMemberOccurrences
        }
    }

    private fun parseScriptObject(parser: JsonParser, classGuid: String): Boolean {
        if (parser.currentToken() != JsonToken.START_OBJECT) {
            return false
        }

        var guidMatches = false
        while (parser.nextToken() != JsonToken.END_OBJECT) {
            val fieldName = parser.currentName() ?: continue
            val token = parser.nextToken() ?: break

            if (fieldName == GUID_FIELD && token == JsonToken.VALUE_STRING) {
                guidMatches = parser.valueAsString == classGuid
            }

            if (token == JsonToken.START_OBJECT || token == JsonToken.START_ARRAY) {
                parser.skipChildren()
            }
        }

        return guidMatches
    }

    private fun parseUserObject(
        parser: JsonParser,
        text: String,
        memberName: String,
    ): List<SerializedMemberOccurrence> {
        if (parser.currentToken() != JsonToken.START_OBJECT) {
            return emptyList()
        }

        val memberOccurrences = mutableListOf<SerializedMemberOccurrence>()
        while (parser.nextToken() != JsonToken.END_OBJECT) {
            val fieldName = parser.currentName() ?: continue
            val fieldStartOffset = parser.currentTokenLocation().charOffset.toInt()
            val token = parser.nextToken() ?: break

            if (fieldName == memberName) {
                val valueStartOffset = parser.currentTokenLocation().charOffset.toInt()
                val valueEndOffset = findJsonValueEndOffset(text, valueStartOffset)
                memberOccurrences += SerializedMemberOccurrence(
                    range = TextRange(fieldStartOffset.coerceAtLeast(0), valueEndOffset),
                )
            }

            if (token == JsonToken.START_OBJECT || token == JsonToken.START_ARRAY) {
                parser.skipChildren()
            }
        }

        return memberOccurrences
    }

    private fun findJsonValueEndOffset(text: String, startOffset: Int): Int {
        var index = startOffset.coerceIn(0, text.length)
        while (index < text.length && text[index].isWhitespace()) {
            index++
        }
        if (index >= text.length) {
            return text.length
        }

        return when (text[index]) {
            '"' -> findStringEndOffset(text, index)
            '{' -> findCompositeEndOffset(text, index, '{', '}')
            '[' -> findCompositeEndOffset(text, index, '[', ']')
            else -> findPrimitiveEndOffset(text, index)
        }
    }

    private fun findStringEndOffset(text: String, startQuoteOffset: Int): Int {
        var index = startQuoteOffset + 1
        var escaped = false
        while (index < text.length) {
            when {
                escaped -> escaped = false
                text[index] == '\\' -> escaped = true
                text[index] == '"' -> return index + 1
            }
            index++
        }
        return text.length
    }

    private fun findCompositeEndOffset(
        text: String,
        startOffset: Int,
        openChar: Char,
        closeChar: Char,
    ): Int {
        var index = startOffset
        var depth = 0
        var inString = false
        var escaped = false

        while (index < text.length) {
            val ch = text[index]
            when {
                inString && escaped -> escaped = false
                inString && ch == '\\' -> escaped = true
                inString && ch == '"' -> inString = false
                !inString && ch == '"' -> inString = true
                !inString && ch == openChar -> depth++
                !inString && ch == closeChar -> {
                    depth--
                    if (depth == 0) {
                        return index + 1
                    }
                }
            }
            index++
        }

        return text.length
    }

    private fun findPrimitiveEndOffset(text: String, startOffset: Int): Int {
        var index = startOffset
        while (index < text.length) {
            val ch = text[index]
            if (ch.isWhitespace() || ch == ',' || ch == '}' || ch == ']') {
                break
            }
            index++
        }
        return index
    }

    private fun sanitizeRange(range: TextRange, textLength: Int): TextRange? {
        val start = range.startOffset.coerceIn(0, textLength)
        val end = range.endOffset.coerceIn(start, textLength)
        if (end <= start) {
            return null
        }
        return TextRange(start, end)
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

    private data class SPropertyMemberDeclaration(
        val name: String,
        val declarationRange: IntRange,
    )

    private data class SerializedMemberOccurrence(
        val range: TextRange,
    )

    private companion object {
        val LOG = Logger.getInstance(StarliteSPropertySerializedReferencesSearch::class.java)

        const val HEADER_FILE_EXTENSION = "h"
        const val SOURCE_FILE_EXTENSION = "cc"
        const val PREFAB_FILE_EXTENSION = "prefab"
        const val DATA_FILE_EXTENSION = "data"
        const val SPROPERTY_MACRO = "SPROPERTY"
        const val HEADER_META_SUFFIX = ".sm"

        const val SCRIPT_FIELD = "script"
        const val USER_FIELD = "user"
        const val GUID_FIELD = "guid"
        const val ASSETS_DIRECTORY_NAME = "Assets"

        val JSON_FACTORY = JsonFactory()
        val SPROPERTY_MEMBER_PATTERN = Regex("""([A-Za-z_][A-Za-z0-9_]*)\s*(?:\[[^\]]*])?\s*(?:=.*)?$""")
        val GUID_PATTERN = Regex("""\"guid_\"\s*:\s*\"([0-9a-fA-F-]{36})\"""")
    }
}
