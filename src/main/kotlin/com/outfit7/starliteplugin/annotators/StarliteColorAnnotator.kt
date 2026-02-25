package com.outfit7.starliteplugin.annotators

import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.Annotator
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.ui.JBColor
import java.awt.Color
import java.awt.Font

class StarliteColorAnnotator : Annotator {
    override fun annotate(element: PsiElement, holder: AnnotationHolder) {
        val session = holder.currentAnnotationSession
        if (element.firstChild != null) {
            return
        }
        val file = session.file
        if (!isCppFile(file)) {
            return
        }

        val colorMatches = session.getUserData(COLOR_MATCHES_IN_SESSION_KEY) ?: collectColorMatches(file.text).also {
            session.putUserData(COLOR_MATCHES_IN_SESSION_KEY, it)
        }
        if (colorMatches.isEmpty()) {
            return
        }

        val elementRange = element.textRange
        val matchForElement = colorMatches.firstOrNull { colorMatch ->
            colorMatch.range.startOffset <= elementRange.startOffset &&
                colorMatch.range.endOffset >= elementRange.endOffset
        } ?: return

        holder.newSilentAnnotation(HighlightSeverity.INFORMATION)
            .range(element)
            .enforcedTextAttributes(matchForElement.textAttributes)
            .create()
    }

    private fun collectColorMatches(text: String): List<ColorMatch> {
        val matches = mutableListOf<ColorMatch>()
        for (match in STARLITE_COLOR_PATTERN.findAll(text)) {
            val colorName = match.groupValues[1].lowercase()
            val textAttributes = COLOR_TEXT_ATTRIBUTES[colorName] ?: continue
            val colorKeywordRange = match.groups[1]?.range ?: continue
            matches += ColorMatch(
                range = TextRange(colorKeywordRange.first, colorKeywordRange.last + 1),
                textAttributes = textAttributes,
            )
        }
        return matches
    }

    private fun isCppFile(file: PsiFile): Boolean {
        if (file.language.id != CPP_LANGUAGE_ID) {
            return false
        }

        val extension = file.virtualFile?.extension?.lowercase() ?: return false
        return extension in CPP_SOURCE_EXTENSIONS || extension in CPP_HEADER_EXTENSIONS
    }

    private companion object {
        const val CPP_LANGUAGE_ID = "ObjectiveC"
        val CPP_SOURCE_EXTENSIONS = setOf("cc", "cpp", "cxx")
        val CPP_HEADER_EXTENSIONS = setOf("h", "hh", "hpp", "hxx")
        val COLOR_MATCHES_IN_SESSION_KEY = Key.create<List<ColorMatch>>("starlite.color.annotator.matches")

        val STARLITE_COLOR_PATTERN = Regex(
            """\b(?:(?:Starlite|Startlite)::)?Color(?:::|\.)(Red|White|Brown|Black|Yellow|Cyan|Magenta)\b""",
            RegexOption.IGNORE_CASE,
        )

        val COLOR_TEXT_ATTRIBUTES = mapOf(
            "clear" to textAttributes(JBColor.WHITE),
            "red" to textAttributes(JBColor.RED),
            "white" to textAttributes(JBColor.WHITE),
            "black" to textAttributes(JBColor.BLACK),
            "yellow" to textAttributes(JBColor.YELLOW),
            "cyan" to textAttributes(JBColor.CYAN),
            "blue" to textAttributes(color = JBColor.BLUE),
            "gray" to textAttributes(color = JBColor.GRAY),
            "green" to textAttributes(color = JBColor.GREEN),
            "purple" to textAttributes(color = JBColor(Color(0x301934), Color(0xBF00FF))),

        )

        fun textAttributes(color: Color) = TextAttributes(color, null, null, null, Font.PLAIN)
    }

    private data class ColorMatch(
        val range: TextRange,
        val textAttributes: TextAttributes,
    )
}
