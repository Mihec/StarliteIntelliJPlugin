package com.outfit7.starliteplugin.debugger

import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.RunProfileState
import com.intellij.execution.configurations.RunProfile
import com.intellij.execution.executors.DefaultDebugExecutor
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.configurations.RunnerSettings
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.runners.GenericProgramRunner
import com.intellij.execution.ui.RunContentDescriptor
import com.intellij.execution.ui.ExecutionUiService
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project

class StarliteAttachByProcessPathProgramRunner : GenericProgramRunner<RunnerSettings>() {
    override fun getRunnerId(): String = RUNNER_ID

    override fun canRun(executorId: String, profile: RunProfile): Boolean {
        return (executorId == DefaultDebugExecutor.EXECUTOR_ID ||
            executorId == DefaultRunExecutor.EXECUTOR_ID) &&
            (profile is StarliteAttachByProcessPathRunConfiguration ||
                profile is StarliteAttachRunningProcessRunConfiguration)
    }

    @Suppress("OVERRIDE_DEPRECATION")
    @Throws(ExecutionException::class)
    override fun doExecute(
        project: Project,
        state: RunProfileState,
        contentToReuse: RunContentDescriptor?,
        environment: ExecutionEnvironment,
    ): RunContentDescriptor? {
        FileDocumentManager.getInstance().saveAllDocuments()
        val executionResult = state.execute(environment.executor, this)
        return executionResult?.let {
            ExecutionUiService.getInstance().showRunContent(it, environment)
        }
    }

    private companion object {
        const val RUNNER_ID = "StarliteAttachByProcessPathProgramRunner"
    }
}
