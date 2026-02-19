package com.outfit7.starliteplugin

import com.intellij.execution.ExecutionException
import com.intellij.execution.ExecutionResult
import com.intellij.execution.Executor
import com.intellij.execution.configurations.ConfigurationFactory
import com.intellij.execution.configurations.ConfigurationTypeBase
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.execution.configurations.RunConfigurationBase
import com.intellij.execution.configurations.RunProfileState
import com.intellij.execution.configurations.RuntimeConfigurationError
import com.intellij.execution.executors.DefaultDebugExecutor
import com.intellij.execution.process.ProcessInfo
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.runners.ProgramRunner
import com.intellij.icons.AllIcons
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.options.SettingsEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.xdebugger.attach.LocalAttachHost
import com.intellij.xdebugger.attach.XAttachDebugger
import com.intellij.xdebugger.attach.XAttachDebuggerProvider
import java.io.File
import javax.swing.JComponent
import javax.swing.JPanel

class StarliteAttachByProcessPathConfigurationType :
    ConfigurationTypeBase(
        ID,
        "Starlite Auto Attach",
        "Attach native debugger to a running process under .Artifacts/Build/cc_bin",
        AllIcons.Debugger.AttachToProcess,
    ) {
    init {
        addFactory(StarliteAttachByProcessPathConfigurationFactory(this))
    }

    companion object {
        const val ID = "StarliteAttachByProcessPathConfiguration"
    }
}

class StarliteAttachByProcessPathConfigurationFactory(
    type: StarliteAttachByProcessPathConfigurationType,
) : ConfigurationFactory(type) {
    override fun createTemplateConfiguration(project: Project): RunConfiguration {
        return StarliteAttachByProcessPathRunConfiguration(
            project,
            this,
            "Starlite Auto Attach (.Artifacts/Build/cc_bin)",
        )
    }

    override fun getName(): String = "Auto Attach (.Artifacts/Build/cc_bin)"

    override fun getId(): String = "AttachByProcessPath"
}

class StarliteAttachByProcessPathRunConfiguration(
    project: Project,
    factory: ConfigurationFactory,
    name: String,
) : RunConfigurationBase<Any?>(project, factory, name) {

    override fun getConfigurationEditor(): SettingsEditor<out RunConfiguration> {
        return StarliteAttachByProcessPathSettingsEditor()
    }

    override fun getState(
        executor: Executor,
        environment: ExecutionEnvironment,
    ): RunProfileState {
        if (executor.id != DefaultDebugExecutor.EXECUTOR_ID) {
            throw ExecutionException("Starlite Auto Attach can only be started with Debug.")
        }

        val projectRootPath = project.basePath
            ?: throw ExecutionException("Project root path is unavailable.")

        return StarliteAttachByProcessPathState(project, projectRootPath)
    }

    override fun checkConfiguration() {
        val projectRootPath = project.basePath
            ?: throw RuntimeConfigurationError("Project root path is unavailable.")
        val artifactsRoot = File(projectRootPath, RELATIVE_ARTIFACTS_ROOT)
        if (!artifactsRoot.isDirectory) {
            throw RuntimeConfigurationError(
                "Expected directory does not exist: ${artifactsRoot.path}",
            )
        }
    }

    private companion object {
        const val RELATIVE_ARTIFACTS_ROOT = ".Artifacts/Build/cc_bin"
    }
}

private class StarliteAttachByProcessPathSettingsEditor :
    SettingsEditor<StarliteAttachByProcessPathRunConfiguration>() {

    private val panel = JPanel()

    override fun resetEditorFrom(configuration: StarliteAttachByProcessPathRunConfiguration) = Unit

    override fun applyEditorTo(configuration: StarliteAttachByProcessPathRunConfiguration) = Unit

    override fun createEditor(): JComponent = panel
}

private class StarliteAttachByProcessPathState(
    private val project: Project,
    private val projectRootPath: String,
) : RunProfileState {

    override fun execute(
        executor: Executor,
        runner: ProgramRunner<*>,
    ): ExecutionResult? {LOG.info("Execute attach start")
        val artifactsRoot = normalizePath(File(projectRootPath, RELATIVE_ARTIFACTS_ROOT).path)
        val attachHost = LocalAttachHost.INSTANCE

        LOG.info("Waiting for process under '$artifactsRoot'")
        val candidateProcesses = waitForTargetProcesses(attachHost, artifactsRoot)
        if (candidateProcesses.isEmpty()) {
            throw ExecutionException(
                "No running process found under '$artifactsRoot' within ${WAIT_TIMEOUT_MS / 1000}s. " +
                    "Start the executable and run Debug again.",
            )
        }
        val targetProcess = selectTargetProcess(candidateProcesses, artifactsRoot)

        val debugger = findAttachDebugger(project, attachHost, targetProcess)
            ?: throw ExecutionException("No native attach debugger is available in this CLion instance.")

        LOG.info("Attaching debugger '${debugger.debuggerDisplayName}' to pid ${targetProcess.pid}")
        debugger.attachDebugSession(project, attachHost, targetProcess)
        return null
    }

    private fun waitForTargetProcesses(
        attachHost: LocalAttachHost,
        artifactsRootPath: String,
    ): List<ProcessInfo> {
        val deadline = System.currentTimeMillis() + WAIT_TIMEOUT_MS
        var lastQueryError: Exception? = null

        while (System.currentTimeMillis() <= deadline) {
            ProgressManager.checkCanceled()
            val processes = runCatching { attachHost.getProcessList() }
                .onFailure { error ->
                    if (error is Exception) {
                        lastQueryError = error
                    }
                    LOG.debug("Failed to fetch process list while waiting for auto-attach target", error)
                }
                .getOrNull()

            if (processes != null) {
                val candidates = findTargetProcesses(processes, artifactsRootPath)
                if (candidates.isNotEmpty()) {
                    return candidates
                }
            }

            try {
                Thread.sleep(POLL_INTERVAL_MS)
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                throw ExecutionException("Interrupted while waiting for target process.", interrupted)
            }
        }

        if (lastQueryError != null) {
            LOG.warn("Process list queries failed while waiting for auto-attach target", lastQueryError)
        }

        return emptyList()
    }

    private fun findTargetProcesses(
        processes: List<ProcessInfo>,
        artifactsRootPath: String,
    ): List<ProcessInfo> {
        return processes.filter { processInfo ->
            val executablePath = processInfo.executableCannonicalPath.orElse(null)
            if (executablePath != null && isPathUnderRoot(normalizePath(executablePath), artifactsRootPath)) {
                return@filter true
            }

            val commandLine = processInfo.commandLine
            if (commandLine.isNotBlank()) {
                val commandExecutable = extractExecutableFromCommandLine(commandLine)
                if (commandExecutable != null &&
                    isPathUnderRoot(normalizePath(commandExecutable), artifactsRootPath)
                ) {
                    return@filter true
                }
            }

            false
        }
    }

    private fun selectTargetProcess(
        candidates: List<ProcessInfo>,
        artifactsRootPath: String,
    ): ProcessInfo {
        if (candidates.size == 1) {
            return candidates[0]
        }

        val selected = candidates.maxByOrNull { it.pid } ?: candidates[0]
        val candidateSummary = candidates.joinToString { "${it.pid}:${it.executableDisplayName}" }
        LOG.warn(
            "Multiple processes detected under '$artifactsRootPath'. " +
                "Attaching to pid ${selected.pid}. Candidates: $candidateSummary",
        )
        return selected
    }

    private fun findAttachDebugger(
        project: Project,
        attachHost: LocalAttachHost,
        processInfo: ProcessInfo,
    ): XAttachDebugger? {
        val context = UserDataHolderBase()
        val debuggers = XAttachDebuggerProvider.EP.extensionList.asSequence()
            .filter { it.isAttachHostApplicable(attachHost) }
            .flatMap { provider ->
                runCatching { provider.getAvailableDebuggers(project, attachHost, processInfo, context).asSequence() }
                    .onFailure { error ->
                        LOG.debug("Attach debugger provider failed: ${provider.javaClass.name}", error)
                    }
                    .getOrDefault(emptySequence())
            }
            .toList()

        return debuggers.firstOrNull { it.javaClass.name.startsWith("com.jetbrains.cidr.") }
            ?: debuggers.firstOrNull()
    }

    private fun extractExecutableFromCommandLine(commandLine: String): String? {
        val trimmed = commandLine.trim()
        if (trimmed.isEmpty()) {
            return null
        }

        return if (trimmed.startsWith('"')) {
            val closingQuote = trimmed.indexOf('"', 1)
            if (closingQuote > 1) trimmed.substring(1, closingQuote) else null
        } else {
            trimmed.substringBefore(' ')
        }
    }

    private fun normalizePath(path: String): String {
        val normalized = runCatching { File(path).canonicalPath }
            .getOrElse { File(path).absoluteFile.normalize().path }
        return if (SystemInfo.isWindows) normalized.replace('/', '\\') else normalized
    }

    private fun isPathUnderRoot(path: String, root: String): Boolean {
        val separator = if (SystemInfo.isWindows) '\\' else '/'
        val rootWithSeparator = if (root.endsWith(separator)) root else root + separator
        return if (SystemInfo.isWindows) {
            path.startsWith(rootWithSeparator, ignoreCase = true)
        } else {
            path.startsWith(rootWithSeparator)
        }
    }

    private companion object {
        const val RELATIVE_ARTIFACTS_ROOT = ".Artifacts/Build/cc_bin"
        const val WAIT_TIMEOUT_MS = 30_000L
        const val POLL_INTERVAL_MS = 500L
        private val LOG = Logger.getInstance(StarliteAttachByProcessPathState::class.java)
    }
}
