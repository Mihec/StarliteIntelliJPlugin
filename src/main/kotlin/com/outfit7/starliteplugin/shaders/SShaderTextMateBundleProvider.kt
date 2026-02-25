package com.outfit7.starliteplugin.shaders

import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.extensions.PluginId
import org.jetbrains.plugins.textmate.api.TextMateBundleProvider
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

class SShaderTextMateBundleProvider : TextMateBundleProvider {
    override fun getBundles(): List<TextMateBundleProvider.PluginBundle> {
        val descriptor = PluginManagerCore.getPlugin(PluginId.getId(PLUGIN_ID)) ?: return emptyList()
        val bundlePath = extractBundle(descriptor.version ?: "dev") ?: return emptyList()
        return listOf(TextMateBundleProvider.PluginBundle(BUNDLE_NAME, bundlePath))
    }

    private fun extractBundle(pluginVersion: String): Path? {
        val extractedBundlePath = Path.of(PathManager.getPluginTempPath(), PLUGIN_ID, pluginVersion, BUNDLE_NAME)
        val resources = listOf(
            PACKAGE_RESOURCE_PATH to extractedBundlePath.resolve("package.json"),
            GRAMMAR_RESOURCE_PATH to extractedBundlePath.resolve("syntaxes/sShader.tmLanguage.json"),
            GLSL_GRAMMAR_RESOURCE_PATH to extractedBundlePath.resolve("syntaxes/source.glsl.tmLanguage.json"),
        )

        if (resources.all { (_, targetPath) -> Files.isRegularFile(targetPath) }) {
            return extractedBundlePath
        }

        return runCatching {
            for ((resourcePath, targetPath) in resources) {
                val resourceStream = javaClass.classLoader.getResourceAsStream(resourcePath)
                    ?: run {
                        LOG.warn("Missing TextMate resource: $resourcePath")
                        return null
                    }
                resourceStream.use { input ->
                    Files.createDirectories(targetPath.parent)
                    Files.copy(input, targetPath, StandardCopyOption.REPLACE_EXISTING)
                }
            }
            extractedBundlePath
        }.onFailure { error ->
            LOG.warn("Failed to extract sShader TextMate bundle to '$extractedBundlePath'", error)
        }.getOrNull()
    }

    private companion object {
        const val PLUGIN_ID = "com.outfit7.StarlitePlugin"
        const val BUNDLE_NAME = "sShader"
        const val PACKAGE_RESOURCE_PATH = "textmate/package.json"
        const val GRAMMAR_RESOURCE_PATH = "textmate/syntaxes/sShader.tmLanguage.json"
        const val GLSL_GRAMMAR_RESOURCE_PATH = "textmate/syntaxes/source.glsl.tmLanguage.json"
        val LOG = Logger.getInstance(SShaderTextMateBundleProvider::class.java)
    }
}
