package com.outfit7.starliteplugin

import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.extensions.PluginId
import org.jetbrains.plugins.textmate.api.TextMateBundleProvider

class SShaderTextMateBundleProvider : TextMateBundleProvider {
    override fun getBundles(): List<TextMateBundleProvider.PluginBundle> {
        val pluginDescriptor = PluginManagerCore.getPlugin(PluginId.getId(PLUGIN_ID)) ?: return emptyList()
        val bundlePath = pluginDescriptor.pluginPath.resolve(BUNDLE_PATH)
        return listOf(TextMateBundleProvider.PluginBundle(BUNDLE_NAME, bundlePath))
    }

    private companion object {
        const val PLUGIN_ID = "com.outfit7.StarlitePlugin"
        const val BUNDLE_NAME = "sShader"
        const val BUNDLE_PATH = "textmate/sShader"
    }
}
