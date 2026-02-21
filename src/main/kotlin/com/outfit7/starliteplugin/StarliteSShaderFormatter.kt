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
            val formattedSectionLines = if (section.name in STAGE_SECTION_NAMES) {
                formatStageSectionLines(section.lines)
            } else {
                formatNonShaderLines(section.lines)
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

    private data class Section(
        val name: String,
        val lines: MutableList<String> = mutableListOf(),
    )
}
