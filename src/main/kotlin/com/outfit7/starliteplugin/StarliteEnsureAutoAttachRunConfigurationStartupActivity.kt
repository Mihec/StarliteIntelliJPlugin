package com.outfit7.starliteplugin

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
        val hasExisting = runManager.allSettings.any { settings ->
            settings.type.id == StarliteAttachByProcessPathConfigurationType.ID
        }
        if (hasExisting) {
            return
        }

        val configurationType = runCatching {
            ConfigurationTypeUtil.findConfigurationType(StarliteAttachByProcessPathConfigurationType::class.java)
        }.getOrNull() ?: return
        val factory = configurationType.configurationFactories.firstOrNull() ?: return

        val settings = runManager.createConfiguration(DEFAULT_CONFIGURATION_NAME, factory)
        runManager.addConfiguration(settings)
    }

    private companion object {
        const val RELATIVE_ARTIFACTS_ROOT = ".Artifacts/Build/cc_bin"
        const val DEFAULT_CONFIGURATION_NAME = "Starlite Auto Attach (.Artifacts/Build/cc_bin)"
    }
}

