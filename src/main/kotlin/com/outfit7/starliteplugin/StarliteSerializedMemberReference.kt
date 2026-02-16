package com.outfit7.starliteplugin

import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiReferenceBase
import com.intellij.psi.SmartPsiElementPointer

class StarliteSerializedMemberReference(
    element: PsiElement,
    rangeInElement: TextRange,
    private val targetPointer: SmartPsiElementPointer<PsiElement>,
) : PsiReferenceBase<PsiElement>(element, rangeInElement, true) {
    override fun resolve(): PsiElement? = targetPointer.element
}
