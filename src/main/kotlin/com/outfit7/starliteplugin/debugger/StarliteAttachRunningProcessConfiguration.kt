package com.outfit7.starliteplugin.debugger

import com.intellij.execution.ExecutionException
import com.intellij.execution.ExecutionResult
import com.intellij.execution.Executor
import com.intellij.execution.configurations.ConfigurationFactory
import com.intellij.execution.configurations.ConfigurationTypeBase
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.execution.configurations.RunConfigurationBase
import com.intellij.execution.configurations.RunProfileState
import com.intellij.execution.configurations.RuntimeConfigurationError
import com.intellij.execution.process.ProcessInfo
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.runners.ProgramRunner
import com.intellij.icons.AllIcons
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

class StarliteAttachRunningProcessConfigurationType :
    ConfigurationTypeBase(
        ID,
        "Starlite Attach Running",
        "Attach native debugger only to an already running process under .Artifacts/Build/cc_bin",
        AllIcons.Debugger.AttachToProcess,
    ) {
    init {
        addFactory(StarliteAttachRunningProcessConfigurationFactory(this))
    }

    companion object {
        const val ID = "StarliteAttachRunningProcessConfiguration"
    }
}

class StarliteAttachRunningProcessConfigurationFactory(
    type: StarliteAttachRunningProcessConfigurationType,
) : ConfigurationFactory(type) {
    override fun createTemplateConfiguration(project: Project): RunConfiguration {
        return StarliteAttachRunningProcessRunConfiguration(
            project,
            this,
            "Starlite Attach Running (.Artifacts/Build/cc_bin)",
        )
    }

    override fun getName(): String = "Attach Running (.Artifacts/Build/cc_bin)"

    override fun getId(): String = "AttachRunningByProcessPath"
}

class StarliteAttachRunningProcessRunConfiguration(
    project: Project,
    factory: ConfigurationFactory,
    name: String,
) : RunConfigurationBase<Any?>(project, factory, name) {

    override fun getConfigurationEditor(): SettingsEditor<out RunConfiguration> {
        return StarliteAttachRunningProcessSettingsEditor()
    }

    override fun getState(
        executor: Executor,
        environment: ExecutionEnvironment,
    ): RunProfileState {
        val projectRootPath = project.basePath
            ?: throw ExecutionException("Project root path is unavailable.")

        return StarliteAttachRunningProcessState(project, projectRootPath)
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

private class StarliteAttachRunningProcessSettingsEditor :
    SettingsEditor<StarliteAttachRunningProcessRunConfiguration>() {

    private val panel = JPanel()

    override fun resetEditorFrom(configuration: StarliteAttachRunningProcessRunConfiguration) = Unit

    override fun applyEditorTo(configuration: StarliteAttachRunningProcessRunConfiguration) = Unit

    override fun createEditor(): JComponent = panel
}

private class StarliteAttachRunningProcessState(
    private val project: Project,
    private val projectRootPath: String,
) : RunProfileState {

    override fun execute(
        executor: Executor,
        runner: ProgramRunner<*>,
    ): ExecutionResult? {
        val artifactsRoot = normalizePath(File(projectRootPath, RELATIVE_ARTIFACTS_ROOT).path)
        val attachHost = LocalAttachHost.INSTANCE
        val processes = runCatching { attachHost.getProcessList() }
            .getOrElse { error ->
                throw ExecutionException("Failed to fetch process list for debugger attach.", error)
            }

        val runningCandidates = findTargetProcesses(processes, artifactsRoot)
        if (runningCandidates.isEmpty()) {
            throw ExecutionException(
                "No running process found under '$artifactsRoot'. Start the executable first and run Debug again.",
            )
        }

        val targetProcess = selectTargetProcess(runningCandidates, artifactsRoot)
        val debugger = findAttachDebugger(project, attachHost, targetProcess)
            ?: throw ExecutionException("No native attach debugger is available in this CLion instance.")

        LOG.info("Attaching debugger '${debugger.debuggerDisplayName}' to pid ${targetProcess.pid}")
        debugger.attachDebugSession(project, attachHost, targetProcess)
        return null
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
            "Multiple running processes detected under '$artifactsRootPath'. " +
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
        private val LOG = Logger.getInstance(StarliteAttachRunningProcessState::class.java)
    }
}
