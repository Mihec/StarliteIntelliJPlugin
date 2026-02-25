package com.outfit7.starliteplugin.shaders

import com.intellij.openapi.util.TextRange
import com.intellij.patterns.PlatformPatterns
import com.intellij.patterns.StandardPatterns
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiReference
import com.intellij.psi.PsiReferenceBase
import com.intellij.psi.PsiReferenceContributor
import com.intellij.psi.PsiReferenceProvider
import com.intellij.psi.PsiReferenceRegistrar
import com.intellij.util.ProcessingContext

class StarliteShaderReferenceContributor : PsiReferenceContributor() {
    override fun registerReferenceProviders(registrar: PsiReferenceRegistrar) {
        registerShaderReferenceProvider(registrar, SHADER_EXTENSION)
        registerShaderReferenceProvider(registrar, SHADER_INCLUDE_EXTENSION)
    }

    private fun registerShaderReferenceProvider(registrar: PsiReferenceRegistrar, extension: String) {
        registrar.registerReferenceProvider(
            PlatformPatterns.psiElement().inFile(
                PlatformPatterns.psiFile().withName(
                    StandardPatterns.string().endsWith(".$extension"),
                ),
            ),
            ShaderReferenceProvider,
        )
    }

    private object ShaderReferenceProvider : PsiReferenceProvider() {
        private val navigationResolver = StarliteShaderGotoDeclarationHandler()

        override fun getReferencesByElement(element: PsiElement, context: ProcessingContext): Array<PsiReference> {
            val file = element.containingFile ?: return PsiReference.EMPTY_ARRAY
            if (!isShaderFile(file)) {
                return PsiReference.EMPTY_ARRAY
            }

            val text = element.text
            if (text.isEmpty()) {
                return PsiReference.EMPTY_ARRAY
            }

            val elementStart = element.textRange?.startOffset ?: return PsiReference.EMPTY_ARRAY
            val references = mutableListOf<PsiReference>()

            for (match in IDENTIFIER_REGEX.findAll(text)) {
                val symbol = match.value
                if (symbol in NON_NAVIGABLE_IDENTIFIERS) {
                    continue
                }

                val startInElement = match.range.first
                val endInElement = match.range.last + 1
                val sourceOffset = elementStart + startInElement

                references.add(
                    ShaderSymbolReference(
                        element = element,
                        rangeInElement = TextRange(startInElement, endInElement),
                        symbol = symbol,
                        sourceOffset = sourceOffset,
                        navigationResolver = navigationResolver,
                    ),
                )
            }

            if (references.isEmpty()) {
                return PsiReference.EMPTY_ARRAY
            }

            return references.toTypedArray()
        }

        private fun isShaderFile(file: PsiFile): Boolean {
            val virtualFile = file.virtualFile ?: return false
            val extension = virtualFile.extension ?: return false
            if (
                !extension.equals(SHADER_EXTENSION, ignoreCase = true) &&
                !extension.equals(SHADER_INCLUDE_EXTENSION, ignoreCase = true)
            ) {
                return false
            }
            return true
        }
    }

    private class ShaderSymbolReference(
        element: PsiElement,
        rangeInElement: TextRange,
        private val symbol: String,
        private val sourceOffset: Int,
        private val navigationResolver: StarliteShaderGotoDeclarationHandler,
    ) : PsiReferenceBase<PsiElement>(element, rangeInElement, true) {
        override fun resolve(): PsiElement? {
            val file = element.containingFile ?: return null
            return navigationResolver.resolveTargetForSymbol(
                file = file,
                symbol = symbol,
                sourceOffset = sourceOffset,
            )
        }

        override fun getVariants(): Array<Any> = emptyArray()
    }

    private companion object {
        const val SHADER_EXTENSION = "shader"
        const val SHADER_INCLUDE_EXTENSION = "sh"

        val IDENTIFIER_REGEX = Regex("""\b[A-Za-z_][A-Za-z0-9_]*\b""")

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
