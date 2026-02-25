package com.outfit7.starliteplugin.debugger

import com.intellij.execution.RunManager
import com.intellij.execution.configurations.ConfigurationTypeUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.StartupActivity
import java.io.File

class StarliteEnsureAutoAttachRunConfigurationStartupActivity : StartupActivity.DumbAware {
    override fun runActivity(project: Project) {
        val projectRootPath = project.basePath ?: return
        val artifactsRoot = File(projectRootPath, RELATIVE_ARTIFACTS_ROOT)
        if (!artifactsRoot.isDirectory) {
            return
        }

        val runManager = RunManager.getInstance(project)
        ensureConfigurationExists(
            runManager = runManager,
            configurationTypeId = StarliteAttachByProcessPathConfigurationType.ID,
            configurationName = AUTO_ATTACH_CONFIGURATION_NAME,
        ) {
            ConfigurationTypeUtil.findConfigurationType(StarliteAttachByProcessPathConfigurationType::class.java)
        }
        ensureConfigurationExists(
            runManager = runManager,
            configurationTypeId = StarliteAttachRunningProcessConfigurationType.ID,
            configurationName = RUNNING_ATTACH_CONFIGURATION_NAME,
        ) {
            ConfigurationTypeUtil.findConfigurationType(StarliteAttachRunningProcessConfigurationType::class.java)
        }
    }

    private fun ensureConfigurationExists(
        runManager: RunManager,
        configurationTypeId: String,
        configurationName: String,
        typeProvider: () -> com.intellij.execution.configurations.ConfigurationType,
    ) {
        val hasExisting = runManager.allSettings.any { settings ->
            settings.type.id == configurationTypeId
        }
        if (hasExisting) {
            return
        }

        val configurationType = runCatching { typeProvider() }.getOrNull() ?: return
        val factory = configurationType.configurationFactories.firstOrNull() ?: return
        val settings = runManager.createConfiguration(configurationName, factory)
        runManager.addConfiguration(settings)
    }

    private companion object {
        const val RELATIVE_ARTIFACTS_ROOT = ".Artifacts/Build/cc_bin"
        const val AUTO_ATTACH_CONFIGURATION_NAME = "Starlite Auto Attach (.Artifacts/Build/cc_bin)"
        const val RUNNING_ATTACH_CONFIGURATION_NAME = "Starlite Attach Running (.Artifacts/Build/cc_bin)"
    }
}
