package com.outfit7.starliteplugin.shaders

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager

class StarliteFormatSShaderAction : AnAction(), DumbAware {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(event: AnActionEvent) {
        val project = event.project
        val targetFile = findTargetShaderFile(event)
        event.presentation.isEnabledAndVisible = project != null && targetFile != null
    }

    override fun actionPerformed(event: AnActionEvent) {
        val project = event.project ?: return
        val targetFile = findTargetShaderFile(event) ?: return
        val document = FileDocumentManager.getInstance().getDocument(targetFile) ?: return
        val originalContent = document.text
        val formattedContent = if (targetFile.extension.equals(SHADER_INCLUDE_FILE_EXTENSION, ignoreCase = true)) {
            StarliteSShaderFormatter.formatShaderInclude(originalContent)
        } else {
            StarliteSShaderFormatter.format(originalContent)
        }
        if (formattedContent == originalContent) {
            return
        }

        WriteCommandAction.runWriteCommandAction(project, "Format SShader File", null, Runnable {
            document.setText(formattedContent)
            PsiDocumentManager.getInstance(project).commitDocument(document)
        })
    }

    private fun findTargetShaderFile(event: AnActionEvent): VirtualFile? {
        val psiFile = event.getData(CommonDataKeys.PSI_FILE)?.virtualFile
        val directFile = event.getData(CommonDataKeys.VIRTUAL_FILE)
        val editorFile = event.getData(CommonDataKeys.EDITOR)?.let {
            FileDocumentManager.getInstance().getFile(it.document)
        }
        val targetFile = psiFile ?: directFile ?: editorFile ?: return null
        if (!targetFile.isValid || targetFile.isDirectory) {
            return null
        }
        return targetFile.takeIf {
            it.extension.equals(SHADER_FILE_EXTENSION, ignoreCase = true) ||
                it.extension.equals(SHADER_INCLUDE_FILE_EXTENSION, ignoreCase = true)
        }
    }

    private companion object {
        const val SHADER_FILE_EXTENSION = "shader"
        const val SHADER_INCLUDE_FILE_EXTENSION = "sh"
    }
}
