package com.outfit7.starliteplugin.shaders

import com.intellij.openapi.application.PathManager
import com.intellij.openapi.util.SystemInfo
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import kotlin.math.max

object StarliteSShaderFormatter {
    private val SECTION_HEADER_REGEX = Regex("""^\s*\[([^\]]+)]\s*$""")
    private val STAGE_SECTION_NAMES = setOf(
        "Vertex",
        "VertexShader",
        "Fragment",
        "FragmentShader",
        "Geometry",
        "Compute",
        "Varying",
    )
    private val JSON_SECTION_NAMES = setOf(
        "Property",
        "Pass",
    )
    private const val GLSL_INDENT = "  "
    private const val JSON_INDENT = "    "
    private const val MAX_GLSL_LINE_LENGTH = 120
    private val CONTROL_KEYWORDS_WITH_PAREN = Regex("""\b(if|for|while|switch)\s*\(""")
    private val CONTROL_FLOW_PREFIX = Regex("""^(if|for|while|switch)\b""")
    private val FUNCTION_SIGNATURE_LINE = Regex("""^[A-Za-z_][A-Za-z0-9_:\s<>\*\&,]*\)\s*$""")
    private const val CLANG_FORMAT_TIMEOUT_SECONDS = 3L
    private const val CLANG_FORMAT_ASSUMED_FILENAME = "shader_stage.cpp"
    private const val CLANG_FORMAT_STYLE =
        "{BasedOnStyle: LLVM, IndentWidth: 2, ContinuationIndentWidth: 2, ColumnLimit: 120, " +
            "BreakBeforeBraces: Attach, SpaceBeforeParens: ControlStatements, " +
            "AllowShortBlocksOnASingleLine: Always, " +
            "AllowShortFunctionsOnASingleLine: Inline, " +
            "AllowShortIfStatementsOnASingleLine: AllIfsAndElse, " +
            "AllowShortLoopsOnASingleLine: true}"
    private val CLANG_FORMAT_EXECUTABLE: String? by lazy { resolveClangFormatExecutable() }
    private val ALLOW_STAGE_FORMATTER_FALLBACK = false

    fun format(content: String): String {
        val normalized = content.replace("\r\n", "\n")
        val hadTrailingNewline = normalized.endsWith('\n')
        val lines = normalized.split('\n')
        val (preambleLines, sections) = splitIntoSections(lines)
        val output = mutableListOf<String>()

        val formattedPreamble = formatNonShaderLines(preambleLines)
        if (formattedPreamble.isNotEmpty()) {
            output.addAll(formattedPreamble)
        }

        sections.forEach { section ->
            if (output.isNotEmpty()) {
                appendBlankLineIfNeeded(output)
            }
            output.add("[${section.name}]")
            val formattedSectionLines = when {
                section.name in STAGE_SECTION_NAMES -> formatStageSectionLines(section.lines)
                section.name in JSON_SECTION_NAMES -> formatJsonSectionLines(section.lines)
                else -> formatNonShaderLines(section.lines)
            }
            output.addAll(formattedSectionLines)
        }

        trimTrailingBlankLines(output)
        if (output.isEmpty()) {
            return if (hadTrailingNewline) "\n" else ""
        }

        return renderFormattedLines(output, hadTrailingNewline)
    }

    fun formatShaderInclude(content: String): String {
        val normalized = content.replace("\r\n", "\n")
        val hadTrailingNewline = normalized.endsWith('\n')
        val lines = normalized.split('\n')
        val formattedLines = formatStageSectionLines(lines).toMutableList()
        if (formattedLines.isEmpty()) {
            return if (hadTrailingNewline) "\n" else ""
        }

        return renderFormattedLines(formattedLines, hadTrailingNewline)
    }

    private fun splitIntoSections(lines: List<String>): Pair<List<String>, List<Section>> {
        val preamble = mutableListOf<String>()
        val sections = mutableListOf<Section>()
        var currentSection: Section? = null

        for (line in lines) {
            val sectionMatch = SECTION_HEADER_REGEX.matchEntire(line)
            if (sectionMatch != null) {
                val sectionName = sectionMatch.groupValues[1].trim()
                currentSection = Section(sectionName)
                sections.add(currentSection)
                continue
            }

            if (currentSection == null) {
                preamble.add(line)
            } else {
                currentSection.lines.add(line)
            }
        }

        return preamble to sections
    }

    private fun formatNonShaderLines(lines: List<String>): List<String> {
        val output = mutableListOf<String>()
        var previousWasBlank = false

        for (line in lines) {
            val trimmedEnd = line.trimEnd()
            if (trimmedEnd.isEmpty()) {
                if (!previousWasBlank && output.isNotEmpty()) {
                    output.add("")
                }
                previousWasBlank = true
                continue
            }

            output.add(trimmedEnd)
            previousWasBlank = false
        }

        trimTrailingBlankLines(output)
        return output
    }

    private fun formatStageSectionLines(lines: List<String>): List<String> {
        tryFormatStageSectionWithClangFormat(lines)?.let { return it }
        if (!ALLOW_STAGE_FORMATTER_FALLBACK) {
            throw IllegalStateException(
                "GLSL stage formatting requires clang-format. " +
                    "Make sure clang-format is available on PATH or bundled in CLion.",
            )
        }

        val output = mutableListOf<String>()
        var indentLevel = 0
        var previousWasBlank = false

        for (chunk in collectStageChunks(lines)) {
            when (chunk) {
                StageChunk.Blank -> {
                    if (!previousWasBlank && output.isNotEmpty()) {
                        output.add("")
                    }
                    previousWasBlank = true
                }

                is StageChunk.Preprocessor -> {
                    output.add(chunk.text.trim())
                    previousWasBlank = false
                }

                is StageChunk.Statement -> {
                    val normalized = normalizeStageStatement(chunk.text)
                    if (normalized.isEmpty()) {
                        continue
                    }

                    if (normalized == "{" && attachFunctionBraceToPreviousLine(output)) {
                        indentLevel = max(0, indentLevel + 1)
                        previousWasBlank = false
                        continue
                    }

                    val leadingClosers = countLeadingClosingBraces(normalized)
                    val lineIndent = max(0, indentLevel - leadingClosers)
                    output.addAll(wrapStageStatement(normalized, lineIndent))
                    indentLevel = max(0, indentLevel + computeBraceDelta(normalized))
                    previousWasBlank = false
                }
            }
        }

        trimTrailingBlankLines(output)
        return output
    }

    private fun tryFormatStageSectionWithClangFormat(lines: List<String>): List<String>? {
        val executable = CLANG_FORMAT_EXECUTABLE ?: return null
        val input = lines.joinToString("\n")
        if (input.isBlank()) {
            return emptyList()
        }

        val process = runCatching {
            ProcessBuilder(
                executable,
                "--assume-filename=$CLANG_FORMAT_ASSUMED_FILENAME",
                "--style=$CLANG_FORMAT_STYLE",
            )
                .redirectErrorStream(true)
                .start()
        }.getOrNull() ?: return null

        runCatching {
            process.outputStream.bufferedWriter(StandardCharsets.UTF_8).use { writer ->
                writer.write(input)
            }
        }.onFailure {
            process.destroyForcibly()
            return null
        }

        val finished = runCatching {
            process.waitFor(CLANG_FORMAT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        }.getOrDefault(false)
        if (!finished) {
            process.destroyForcibly()
            return null
        }

        if (process.exitValue() != 0) {
            return null
        }

        val outputText = runCatching {
            process.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
        }.getOrNull() ?: return null

        val formatted = outputText.replace("\r\n", "\n").split('\n').toMutableList()
        trimTrailingBlankLines(formatted)
        return formatted
    }

    private fun resolveClangFormatExecutable(): String? {
        findExecutableOnPath("clang-format")?.let { return it }

        val ideHome = PathManager.getHomePath()
        val bundledRelativePath = when {
            SystemInfo.isMac && isArm64Architecture() ->
                "plugins/clion-radler/DotFiles/macos-arm64/clang-format"

            SystemInfo.isMac ->
                "plugins/clion-radler/DotFiles/macos-x64/clang-format"

            SystemInfo.isLinux ->
                "plugins/clion-radler/DotFiles/linux-x64/clang-format"

            SystemInfo.isWindows ->
                "plugins/clion-radler/DotFiles/windows-x86/clang-format.exe"

            else -> null
        } ?: return null

        val bundledBinary = File(ideHome, bundledRelativePath)
        return bundledBinary.absolutePath.takeIf { bundledBinary.isFile && bundledBinary.canExecute() }
    }

    private fun findExecutableOnPath(executableName: String): String? {
        val path = System.getenv("PATH") ?: return null
        val extensions = if (SystemInfo.isWindows) {
            listOf("", ".exe", ".cmd", ".bat")
        } else {
            listOf("")
        }

        for (directoryPath in path.split(File.pathSeparatorChar)) {
            if (directoryPath.isBlank()) {
                continue
            }
            val directory = File(directoryPath)
            for (extension in extensions) {
                val candidate = File(directory, executableName + extension)
                if (candidate.isFile && candidate.canExecute()) {
                    return candidate.absolutePath
                }
            }
        }
        return null
    }

    private fun isArm64Architecture(): Boolean {
        val arch = System.getProperty("os.arch").lowercase()
        return arch.contains("aarch64") || arch.contains("arm64")
    }

    private fun collectStageChunks(lines: List<String>): List<StageChunk> {
        val chunks = mutableListOf<StageChunk>()
        val codeBuffer = StringBuilder()

        fun flushCodeBuffer() {
            if (codeBuffer.isEmpty()) {
                return
            }
            splitStageStatements(codeBuffer.toString()).forEach { statement ->
                chunks.add(StageChunk.Statement(statement))
            }
            codeBuffer.setLength(0)
        }

        for (line in lines) {
            val trimmed = line.trim()
            when {
                trimmed.isEmpty() -> {
                    flushCodeBuffer()
                    chunks.add(StageChunk.Blank)
                }

                trimmed.startsWith("#") -> {
                    flushCodeBuffer()
                    chunks.add(StageChunk.Preprocessor(trimmed))
                }

                trimmed.startsWith("//") -> {
                    flushCodeBuffer()
                    chunks.add(StageChunk.Statement(trimmed))
                }

                else -> {
                    if (codeBuffer.isNotEmpty()) {
                        codeBuffer.append('\n')
                    }
                    codeBuffer.append(trimmed)
                }
            }
        }

        flushCodeBuffer()
        return chunks
    }

    private fun splitStageStatements(code: String): List<String> {
        val statements = mutableListOf<String>()
        val current = StringBuilder()
        var index = 0
        var parenDepth = 0
        var inString = false
        var escaped = false
        var inLineComment = false
        var inBlockComment = false

        fun flushCurrent() {
            val statement = current.toString().trim()
            if (statement.isNotEmpty()) {
                statements.add(statement)
            }
            current.setLength(0)
        }

        while (index < code.length) {
            val ch = code[index]
            val next = if (index + 1 < code.length) code[index + 1] else null

            if (inLineComment) {
                if (ch == '\n') {
                    inLineComment = false
                    flushCurrent()
                } else {
                    current.append(ch)
                }
                index++
                continue
            }

            if (inBlockComment) {
                current.append(ch)
                if (ch == '*' && next == '/') {
                    current.append('/')
                    index++
                    inBlockComment = false
                }
                index++
                continue
            }

            if (!inString && ch == '/' && next == '/') {
                if (current.isNotEmpty() && current.last() != ' ') {
                    current.append(' ')
                }
                current.append("//")
                inLineComment = true
                index += 2
                continue
            }

            if (!inString && ch == '/' && next == '*') {
                if (current.isNotEmpty() && current.last() != ' ') {
                    current.append(' ')
                }
                current.append("/*")
                inBlockComment = true
                index += 2
                continue
            }

            if (ch == '"' && !escaped) {
                inString = !inString
                current.append(ch)
                index++
                continue
            }

            if (inString) {
                current.append(ch)
                escaped = ch == '\\' && !escaped
                if (ch != '\\') {
                    escaped = false
                }
                index++
                continue
            }

            when (ch) {
                '\n', '\t', '\r', ' ' -> appendCollapsedWhitespace(current)
                '(' -> {
                    parenDepth++
                    current.append(ch)
                }

                ')' -> {
                    if (parenDepth > 0) {
                        parenDepth--
                    }
                    current.append(ch)
                }

                ';' -> {
                    current.append(ch)
                    if (parenDepth == 0) {
                        flushCurrent()
                    }
                }

                '{', '}' -> {
                    current.append(ch)
                    if (parenDepth == 0) {
                        flushCurrent()
                    }
                }

                else -> current.append(ch)
            }

            index++
        }

        flushCurrent()
        return statements
    }

    private fun normalizeStageStatement(statement: String): String {
        val trimmed = statement.trim()
        if (trimmed.isEmpty()) {
            return ""
        }
        if (trimmed.startsWith("//")) {
            return trimmed
        }

        val output = StringBuilder(trimmed.length)
        var index = 0
        var inString = false
        var escaped = false
        var inLineComment = false
        var inBlockComment = false

        while (index < trimmed.length) {
            val ch = trimmed[index]
            val next = if (index + 1 < trimmed.length) trimmed[index + 1] else null

            if (inLineComment) {
                output.append(ch)
                index++
                continue
            }

            if (inBlockComment) {
                output.append(ch)
                if (ch == '*' && next == '/') {
                    output.append('/')
                    index++
                    inBlockComment = false
                }
                index++
                continue
            }

            if (!inString && ch == '/' && next == '/') {
                trimTrailingSpaces(output)
                if (output.isNotEmpty()) {
                    output.append(' ')
                }
                output.append("//")
                inLineComment = true
                index += 2
                continue
            }

            if (!inString && ch == '/' && next == '*') {
                trimTrailingSpaces(output)
                if (output.isNotEmpty() && output.last() != ' ') {
                    output.append(' ')
                }
                output.append("/*")
                inBlockComment = true
                index += 2
                continue
            }

            if (ch == '"' && !escaped) {
                inString = !inString
                output.append(ch)
                index++
                continue
            }

            if (inString) {
                output.append(ch)
                escaped = ch == '\\' && !escaped
                if (ch != '\\') {
                    escaped = false
                }
                index++
                continue
            }

            when {
                ch.isWhitespace() -> appendCollapsedWhitespace(output)
                ch == ';' -> {
                    trimTrailingSpaces(output)
                    output.append(';')
                }

                ch == ',' -> {
                    trimTrailingSpaces(output)
                    output.append(',')
                    output.append(' ')
                }

                ch == ')' || ch == ']' -> {
                    trimTrailingSpaces(output)
                    output.append(ch)
                }

                ch == '(' || ch == '[' -> output.append(ch)
                ch == '{' -> {
                    trimTrailingSpaces(output)
                    if (output.isNotEmpty() && output.last() != ' ') {
                        output.append(' ')
                    }
                    output.append('{')
                }

                ch == '}' -> {
                    trimTrailingSpaces(output)
                    output.append('}')
                }

                else -> output.append(ch)
            }

            index++
        }

        var normalized = output.toString().trim()
        normalized = CONTROL_KEYWORDS_WITH_PAREN.replace(normalized) { match ->
            "${match.groupValues[1]} ("
        }
        normalized = normalized.replace(Regex("""\s+\)"""), ")")
        normalized = normalized.replace(Regex("""\s+;"""), ";")
        normalized = normalized.replace(Regex(""",\s+"""), ", ")
        return normalized
    }

    private fun appendCollapsedWhitespace(builder: StringBuilder) {
        if (builder.isNotEmpty() && builder.last() != ' ') {
            builder.append(' ')
        }
    }

    private fun wrapStageStatement(statement: String, indentLevel: Int): List<String> {
        val baseIndent = GLSL_INDENT.repeat(indentLevel)
        if (baseIndent.length + statement.length <= MAX_GLSL_LINE_LENGTH) {
            return listOf(baseIndent + statement)
        }

        val tokens = statement.split(' ').filter { it.isNotEmpty() }
        if (tokens.size < 2) {
            return listOf(baseIndent + statement)
        }

        val wrapped = mutableListOf<String>()
        var prefix = baseIndent
        var current = StringBuilder()
        val continuationIndent = GLSL_INDENT.repeat(indentLevel + 1)

        for (token in tokens) {
            if (current.isEmpty()) {
                current.append(token)
                continue
            }

            val candidateLength = prefix.length + current.length + 1 + token.length
            if (candidateLength <= MAX_GLSL_LINE_LENGTH) {
                current.append(' ').append(token)
            } else {
                wrapped.add(prefix + current.toString())
                prefix = continuationIndent
                current = StringBuilder(token)
            }
        }

        if (current.isNotEmpty()) {
            wrapped.add(prefix + current.toString())
        }

        return wrapped
    }

    private fun attachFunctionBraceToPreviousLine(output: MutableList<String>): Boolean {
        val lastIndex = output.indexOfLast { it.isNotBlank() }
        if (lastIndex < 0) {
            return false
        }
        val previous = output[lastIndex]
        val previousTrimmed = previous.trim()
        if (!isFunctionSignature(previousTrimmed)) {
            return false
        }

        val merged = previous.trimEnd() + " {"
        if (merged.length > MAX_GLSL_LINE_LENGTH) {
            return false
        }
        output[lastIndex] = merged
        return true
    }

    private fun isFunctionSignature(line: String): Boolean {
        if (!line.endsWith(')')) {
            return false
        }
        if (CONTROL_FLOW_PREFIX.containsMatchIn(line)) {
            return false
        }
        return FUNCTION_SIGNATURE_LINE.matches(line)
    }

    private fun formatJsonSectionLines(lines: List<String>): List<String> {
        val jsonContent = lines.joinToString("\n").trim()
        if (jsonContent.isEmpty()) {
            return emptyList()
        }

        val root = runCatching { JsonParser(jsonContent).parseDocument() }
            .getOrNull()
            ?: return formatNonShaderLines(lines)

        return renderTopLevelJson(root)
    }

    private fun renderTopLevelJson(root: JsonValue): List<String> {
        return when (root) {
            is JsonObject -> {
                val lines = mutableListOf<String>()
                lines.add("{")
                root.entries.forEachIndexed { index, (key, value) ->
                    val comma = if (index < root.entries.lastIndex) "," else ""
                    lines.add("$JSON_INDENT$key: ${renderCompactJson(value)}$comma")
                }
                lines.add("}")
                lines
            }

            is JsonArray -> {
                val lines = mutableListOf<String>()
                lines.add("[")
                root.values.forEachIndexed { index, value ->
                    val comma = if (index < root.values.lastIndex) "," else ""
                    lines.add("$JSON_INDENT${renderCompactJson(value)}$comma")
                }
                lines.add("]")
                lines
            }

            is JsonString -> listOf(root.token)
            is JsonNumber -> listOf(root.token)
            is JsonBoolean -> listOf(root.token)
            JsonNull -> listOf("null")
        }
    }

    private fun renderCompactJson(value: JsonValue): String {
        return when (value) {
            is JsonObject -> {
                if (value.entries.isEmpty()) {
                    "{}"
                } else {
                    value.entries.joinToString(
                        prefix = "{ ",
                        postfix = " }",
                        separator = ", ",
                    ) { (key, child) ->
                        "$key: ${renderCompactJson(child)}"
                    }
                }
            }

            is JsonArray -> {
                if (value.values.isEmpty()) {
                    "[]"
                } else {
                    value.values.joinToString(
                        prefix = "[ ",
                        postfix = " ]",
                        separator = ", ",
                    ) { child -> renderCompactJson(child) }
                }
            }

            is JsonString -> value.token
            is JsonNumber -> value.token
            is JsonBoolean -> value.token
            JsonNull -> "null"
        }
    }

    private fun countLeadingClosingBraces(line: String): Int {
        var index = 0
        var count = 0
        while (index < line.length && line[index] == '}') {
            count++
            index++
        }
        return count
    }

    private fun computeBraceDelta(line: String): Int {
        var opens = 0
        var closes = 0
        var inString = false
        var escaped = false
        var index = 0

        while (index < line.length) {
            val ch = line[index]
            val next = if (index + 1 < line.length) line[index + 1] else null

            if (!inString && ch == '/' && next == '/') {
                break
            }

            if (ch == '"' && !escaped) {
                inString = !inString
            } else if (!inString) {
                if (ch == '{') {
                    opens++
                } else if (ch == '}') {
                    closes++
                }
            }

            escaped = ch == '\\' && !escaped
            if (ch != '\\') {
                escaped = false
            }
            index++
        }

        return opens - closes
    }

    private fun appendBlankLineIfNeeded(lines: MutableList<String>) {
        if (lines.isNotEmpty() && lines.last().isNotEmpty()) {
            lines.add("")
        }
    }

    private fun trimTrailingSpaces(builder: StringBuilder) {
        while (builder.isNotEmpty() && builder.last().isWhitespace()) {
            builder.setLength(builder.length - 1)
        }
    }

    private fun trimTrailingBlankLines(lines: MutableList<String>) {
        while (lines.isNotEmpty() && lines.last().isEmpty()) {
            lines.removeAt(lines.lastIndex)
        }
    }

    private fun renderFormattedLines(lines: List<String>, hadTrailingNewline: Boolean): String {
        return buildString {
            append(lines.joinToString("\n"))
            if (hadTrailingNewline) {
                append('\n')
            }
        }
    }

    private sealed interface StageChunk {
        data object Blank : StageChunk

        data class Preprocessor(
            val text: String,
        ) : StageChunk

        data class Statement(
            val text: String,
        ) : StageChunk
    }

    private sealed interface JsonValue

    private data class JsonObject(
        val entries: List<Pair<String, JsonValue>>,
    ) : JsonValue

    private data class JsonArray(
        val values: List<JsonValue>,
    ) : JsonValue

    private data class JsonString(
        val token: String,
    ) : JsonValue

    private data class JsonNumber(
        val token: String,
    ) : JsonValue

    private data class JsonBoolean(
        val token: String,
    ) : JsonValue

    private data object JsonNull : JsonValue

    private class JsonParser(
        private val text: String,
    ) {
        private var index = 0

        fun parseDocument(): JsonValue {
            skipWhitespace()
            val value = parseValue()
            skipWhitespace()
            if (index != text.length) {
                error("Unexpected trailing JSON content.")
            }
            return value
        }

        private fun parseValue(): JsonValue {
            skipWhitespace()
            if (index >= text.length) {
                error("Expected JSON value.")
            }
            return when (text[index]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> JsonString(parseStringToken())
                't' -> {
                    consumeLiteral("true")
                    JsonBoolean("true")
                }

                'f' -> {
                    consumeLiteral("false")
                    JsonBoolean("false")
                }

                'n' -> {
                    consumeLiteral("null")
                    JsonNull
                }

                else -> {
                    if (text[index] == '-' || text[index].isDigit()) {
                        JsonNumber(parseNumberToken())
                    } else {
                        error("Invalid JSON value.")
                    }
                }
            }
        }

        private fun parseObject(): JsonObject {
            consumeChar('{')
            skipWhitespace()
            if (tryConsumeChar('}')) {
                return JsonObject(emptyList())
            }

            val entries = mutableListOf<Pair<String, JsonValue>>()
            while (true) {
                skipWhitespace()
                if (index >= text.length || text[index] != '"') {
                    error("Expected string key in JSON object.")
                }
                val key = parseStringToken()
                skipWhitespace()
                consumeChar(':')
                val value = parseValue()
                entries.add(key to value)
                skipWhitespace()
                if (tryConsumeChar('}')) {
                    break
                }
                consumeChar(',')
            }

            return JsonObject(entries)
        }

        private fun parseArray(): JsonArray {
            consumeChar('[')
            skipWhitespace()
            if (tryConsumeChar(']')) {
                return JsonArray(emptyList())
            }

            val values = mutableListOf<JsonValue>()
            while (true) {
                val value = parseValue()
                values.add(value)
                skipWhitespace()
                if (tryConsumeChar(']')) {
                    break
                }
                consumeChar(',')
            }

            return JsonArray(values)
        }

        private fun parseStringToken(): String {
            val start = index
            consumeChar('"')
            var escaped = false

            while (index < text.length) {
                val ch = text[index]
                index++
                if (escaped) {
                    escaped = false
                    continue
                }
                if (ch == '\\') {
                    escaped = true
                    continue
                }
                if (ch == '"') {
                    return text.substring(start, index)
                }
            }

            error("Unterminated JSON string.")
        }

        private fun parseNumberToken(): String {
            val start = index
            if (tryConsumeChar('-')) {
                // Optional leading minus.
            }

            if (!hasNextDigit()) {
                error("Invalid JSON number.")
            }

            if (text[index] == '0') {
                index++
            } else {
                while (hasNextDigit()) {
                    index++
                }
            }

            if (tryConsumeChar('.')) {
                if (!hasNextDigit()) {
                    error("Invalid JSON number fraction.")
                }
                while (hasNextDigit()) {
                    index++
                }
            }

            if (index < text.length && (text[index] == 'e' || text[index] == 'E')) {
                index++
                if (index < text.length && (text[index] == '+' || text[index] == '-')) {
                    index++
                }
                if (!hasNextDigit()) {
                    error("Invalid JSON number exponent.")
                }
                while (hasNextDigit()) {
                    index++
                }
            }

            return text.substring(start, index)
        }

        private fun consumeLiteral(literal: String) {
            if (!text.regionMatches(index, literal, 0, literal.length)) {
                error("Expected literal '$literal'.")
            }
            index += literal.length
        }

        private fun skipWhitespace() {
            while (index < text.length && text[index].isWhitespace()) {
                index++
            }
        }

        private fun hasNextDigit(): Boolean {
            return index < text.length && text[index].isDigit()
        }

        private fun consumeChar(expected: Char) {
            if (!tryConsumeChar(expected)) {
                error("Expected '$expected'.")
            }
        }

        private fun tryConsumeChar(expected: Char): Boolean {
            if (index < text.length && text[index] == expected) {
                index++
                return true
            }
            return false
        }
    }

    private data class Section(
        val name: String,
        val lines: MutableList<String> = mutableListOf(),
    )
}
