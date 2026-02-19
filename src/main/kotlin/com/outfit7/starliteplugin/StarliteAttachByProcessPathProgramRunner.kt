package com.outfit7.starliteplugin

import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.RunProfileState
import com.intellij.execution.configurations.RunProfile
import com.intellij.execution.executors.DefaultDebugExecutor
import com.intellij.execution.configurations.RunnerSettings
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.runners.GenericProgramRunner
import com.intellij.execution.ui.RunContentDescriptor
import com.intellij.execution.ui.ExecutionUiService
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project

class StarliteAttachByProcessPathProgramRunner : GenericProgramRunner<RunnerSettings>() {
    override fun getRunnerId(): String = RUNNER_ID

    override fun canRun(executorId: String, profile: RunProfile): Boolean {
        val canRun = executorId == DefaultDebugExecutor.EXECUTOR_ID &&
            profile is StarliteAttachByProcessPathRunConfiguration
        if (canRun) {
            LOG.info("Runner canRun matched for executor '$executorId' and profile '${profile.javaClass.name}'")
        }
        return canRun
    }

    @Suppress("OVERRIDE_DEPRECATION")
    @Throws(ExecutionException::class)
    override fun doExecute(
        project: Project,
        state: RunProfileState,
        contentToReuse: RunContentDescriptor?,
        environment: ExecutionEnvironment,
    ): RunContentDescriptor? {
        LOG.info("Runner doExecute invoked. Executor='${environment.executor.id}', state='${state.javaClass.name}'")
        FileDocumentManager.getInstance().saveAllDocuments()
        val executionResult = state.execute(environment.executor, this)
        return executionResult?.let {
            ExecutionUiService.getInstance().showRunContent(it, environment)
        }
    }

    private companion object {
        const val RUNNER_ID = "StarliteAttachByProcessPathProgramRunner"
        private val LOG = Logger.getInstance(StarliteAttachByProcessPathProgramRunner::class.java)
    }
}
