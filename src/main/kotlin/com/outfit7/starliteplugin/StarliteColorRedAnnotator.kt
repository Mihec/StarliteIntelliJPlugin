package com.outfit7.starliteplugin

import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.Annotator
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.ui.JBColor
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
        for (match in STARLITE_RED_PATTERN.findAll(text)) {
            holder.newSilentAnnotation(HighlightSeverity.INFORMATION)
                .range(TextRange(match.range.first, match.range.last + 1))
                .enforcedTextAttributes(RED_TEXT_ATTRIBUTES)
                .create()
        }
    }

    private fun isCppFile(file: PsiFile): Boolean {
        return file.language.id == CPP_LANGUAGE_ID
    }

    private companion object {
        const val CPP_LANGUAGE_ID = "ObjectiveC"
        val STARLITE_RED_PATTERN = Regex("""\b(?:Starlite|Startlite)::Color::Red\b""")
        val RED_TEXT_ATTRIBUTES = TextAttributes(JBColor.RED, null, null, null, Font.PLAIN)
    }
}
