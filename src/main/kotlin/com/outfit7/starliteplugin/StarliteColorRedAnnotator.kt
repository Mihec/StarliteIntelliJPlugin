package com.outfit7.starliteplugin

import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.Annotator
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.ui.JBColor
import java.awt.Color
import java.awt.Font

class StarliteColorRedAnnotator : Annotator {
    override fun annotate(element: PsiElement, holder: AnnotationHolder) {
        val file = holder.currentAnnotationSession.file
        if (element !== file) {
            return
        }
        if (!isCppFile(file)) {
            return
        }

        val text = file.text
        for (match in STARLITE_COLOR_PATTERN.findAll(text)) {
            val colorName = match.groupValues[1].lowercase()
            val textAttributes = COLOR_TEXT_ATTRIBUTES[colorName] ?: continue
            holder.newSilentAnnotation(HighlightSeverity.INFORMATION)
                .range(TextRange(match.range.first, match.range.last + 1))
                .enforcedTextAttributes(textAttributes)
                .create()
        }
    }

    private fun isCppFile(file: PsiFile): Boolean {
        if (file.language.id != CPP_LANGUAGE_ID) {
            return false
        }

        val extension = file.virtualFile?.extension?.lowercase() ?: return false
        return extension == CPP_SOURCE_EXTENSION || extension == CPP_HEADER_EXTENSION
    }

    private companion object {
        const val CPP_LANGUAGE_ID = "ObjectiveC"
        const val CPP_SOURCE_EXTENSION = "cc"
        const val CPP_HEADER_EXTENSION = "h"

        val STARLITE_COLOR_PATTERN = Regex(
            """\b(?:Starlite|Startlite)::Color(?:::|\.)(Red|White|Brown|Black|Yellow|Cyan|Magenta)\b""",
            RegexOption.IGNORE_CASE,
        )

        val COLOR_TEXT_ATTRIBUTES = mapOf(
            "red" to textAttributes(JBColor.RED),
            "white" to textAttributes(JBColor.WHITE),
            "brown" to textAttributes(JBColor(Color(0x8B4513), Color(0xD2A679))),
            "black" to textAttributes(JBColor.BLACK),
            "yellow" to textAttributes(JBColor.YELLOW),
            "cyan" to textAttributes(JBColor.CYAN),
            "magenta" to textAttributes(JBColor.MAGENTA),
        )

        fun textAttributes(color: Color) = TextAttributes(color, null, null, null, Font.PLAIN)
    }
}
