package com.outfit7.starliteplugin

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
    )
    private val JSON_SECTION_NAMES = setOf(
        "Property",
        "Pass",
    )
    private const val INDENT = "    "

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

        return buildString {
            append(output.joinToString("\n"))
            if (hadTrailingNewline) {
                append('\n')
            }
        }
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
        val output = mutableListOf<String>()
        var indentLevel = 0
        var previousWasBlank = false

        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) {
                if (!previousWasBlank && output.isNotEmpty()) {
                    output.add("")
                }
                previousWasBlank = true
                continue
            }
            previousWasBlank = false

            if (trimmed.startsWith("#")) {
                output.add(trimmed)
                continue
            }

            val leadingClosers = countLeadingClosingBraces(trimmed)
            val lineIndent = max(0, indentLevel - leadingClosers)
            output.add(INDENT.repeat(lineIndent) + trimmed)
            indentLevel = max(0, indentLevel + computeBraceDelta(trimmed))
        }

        trimTrailingBlankLines(output)
        return output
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
                    lines.add("$INDENT$key: ${renderCompactJson(value)}$comma")
                }
                lines.add("}")
                lines
            }

            is JsonArray -> {
                val lines = mutableListOf<String>()
                lines.add("[")
                root.values.forEachIndexed { index, value ->
                    val comma = if (index < root.values.lastIndex) "," else ""
                    lines.add("$INDENT${renderCompactJson(value)}$comma")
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

    private fun trimTrailingBlankLines(lines: MutableList<String>) {
        while (lines.isNotEmpty() && lines.last().isEmpty()) {
            lines.removeAt(lines.lastIndex)
        }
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
