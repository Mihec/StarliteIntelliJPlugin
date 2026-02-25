package com.outfit7.starliteplugin.shaders

import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.impl.FileTypeOverrider
import com.intellij.openapi.vfs.VirtualFile
import org.jetbrains.plugins.textmate.TextMateFileType

class StarliteShaderIncludeFileTypeOverrider : FileTypeOverrider {
    override fun getOverriddenFileType(file: VirtualFile): FileType? {
        if (file.isDirectory) {
            return null
        }
        if (!file.extension.equals(SHADER_INCLUDE_FILE_EXTENSION, ignoreCase = true)) {
            return null
        }
        return TextMateFileType.INSTANCE
    }

    private companion object {
        const val SHADER_INCLUDE_FILE_EXTENSION = "sh"
    }
}
