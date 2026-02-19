package com.outfit7.starliteplugin

import com.intellij.execution.configurations.RunProfile
import com.intellij.execution.configurations.RunnerSettings
import com.intellij.execution.executors.DefaultDebugExecutor
import com.intellij.execution.runners.GenericProgramRunner

class StarliteAttachByProcessPathProgramRunner : GenericProgramRunner<RunnerSettings>() {
    override fun getRunnerId(): String = RUNNER_ID

    override fun canRun(executorId: String, profile: RunProfile): Boolean {
        return executorId == DefaultDebugExecutor.EXECUTOR_ID &&
            profile is StarliteAttachByProcessPathRunConfiguration
    }

    private companion object {
        const val RUNNER_ID = "StarliteAttachByProcessPathProgramRunner"
    }
}

