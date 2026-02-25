package com.outfit7.starliteplugin.shaders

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

class StarliteShaderBuiltinFunctionAnnotator : Annotator {
    override fun annotate(element: PsiElement, holder: AnnotationHolder) {
        val session = holder.currentAnnotationSession
        val file = session.file
        if (element != file) {
            return
        }
        if (!isShaderTextMateFile(file)) {
            return
        }

        val builtinMatches = session.getUserData(BUILTIN_MATCHES_IN_SESSION_KEY)
            ?: collectBuiltinMatches(file.text).also {
                session.putUserData(BUILTIN_MATCHES_IN_SESSION_KEY, it)
            }
        if (builtinMatches.isEmpty()) {
            return
        }

        for (range in builtinMatches) {
            holder.newSilentAnnotation(HighlightSeverity.INFORMATION)
                .range(range)
                .enforcedTextAttributes(BUILTIN_FUNCTION_TEXT_ATTRIBUTES)
                .create()
        }
    }

    private fun collectBuiltinMatches(text: String): List<TextRange> {
        return BUILTIN_CALL_REGEX.findAll(text).mapNotNull { match ->
            val range = match.groups[1]?.range ?: return@mapNotNull null
            TextRange(range.first, range.last + 1)
        }.toList()
    }

    private fun isShaderTextMateFile(file: PsiFile): Boolean {
        if (file.language.id != TEXTMATE_LANGUAGE_ID) {
            return false
        }
        val extension = file.virtualFile?.extension ?: return false
        return extension.equals(SHADER_FILE_EXTENSION, ignoreCase = true) ||
            extension.equals(SHADER_INCLUDE_FILE_EXTENSION, ignoreCase = true)
    }

    private companion object {
        const val TEXTMATE_LANGUAGE_ID = "textmate"
        const val SHADER_FILE_EXTENSION = "shader"
        const val SHADER_INCLUDE_FILE_EXTENSION = "sh"

        val BUILTIN_MATCHES_IN_SESSION_KEY = Key.create<List<TextRange>>(
            "starlite.shader.builtin.functions.matches",
        )

        val BUILTIN_CALL_REGEX = Regex(
            """\b(radians|degrees|sin|cos|tan|asin|acos|atan|sinh|cosh|tanh|asinh|acosh|atanh|pow|exp|log|exp2|log2|sqrt|inversesqrt|abs|sign|floor|trunc|round|roundEven|ceil|fract|mod|modf|min|max|clamp|mix|step|smoothstep|isnan|isinf|floatBitsToInt|floatBitsToUint|intBitsToFloat|uintBitsToFloat|fma|frexp|ldexp|length|distance|dot|cross|normalize|faceforward|reflect|refract|matrixCompMult|outerProduct|transpose|determinant|inverse|lessThan|lessThanEqual|greaterThan|greaterThanEqual|equal|notEqual|any|all|not|dFdx|dFdy|fwidth|texture|textureProj|textureLod|textureOffset|texelFetch|texelFetchOffset|textureProjOffset|textureLodOffset|textureProjLod|textureProjLodOffset|textureGrad|textureGradOffset|textureProjGrad|textureProjGradOffset|textureGather|textureGatherOffset|textureGatherOffsets|textureSize|textureQueryLod|textureQueryLevels|barrier|memoryBarrier|memoryBarrierAtomicCounter|memoryBarrierBuffer|memoryBarrierShared|memoryBarrierImage|groupMemoryBarrier)\b(?=\s*\()""",
        )

        val BUILTIN_FUNCTION_TEXT_ATTRIBUTES = TextAttributes(
            JBColor(Color(0xA34A00), Color(0xFFB866)),
            null,
            null,
            null,
            Font.BOLD,
        )
    }
}
