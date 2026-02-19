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
import com.intellij.execution.process.ProcessInfo
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.runners.ProgramRunner
import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.options.SettingsEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.ui.TextFieldWithHistory
import com.intellij.xdebugger.attach.XAttachHost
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
    ): ExecutionResult? {
        LOG.info("Execute attach start")
        synchronized(UNSTARTED_ATTACH_DIALOG_LOCK) {
            disposeActiveUnstartedAttachDialog()
        }
        val artifactsRoot = normalizePath(File(projectRootPath, RELATIVE_ARTIFACTS_ROOT).path)
        val attachHost = LocalAttachHost.INSTANCE

        runCatching { attachHost.getProcessList() }
            .onFailure { error ->
                LOG.debug("Failed to fetch process list before starting unstarted-process watcher", error)
            }
            .getOrNull()
            ?.let { processes ->
                val runningCandidates = findTargetProcesses(processes, artifactsRoot)
                if (runningCandidates.isNotEmpty()) {
                    val targetProcess = selectTargetProcess(runningCandidates, artifactsRoot)
                    attachToProcess(attachHost, targetProcess)
                    return null
                }
            }

        if (tryStartUnstartedProcessAttach(artifactsRoot)) {
            return null
        }

        LOG.info("Waiting for process under '$artifactsRoot'")
        val candidateProcesses = waitForTargetProcesses(attachHost, artifactsRoot)
        if (candidateProcesses.isEmpty()) {
            throw ExecutionException(
                "No running process found under '$artifactsRoot' within ${WAIT_TIMEOUT_MS / 1000}s. " +
                    "Start the executable and run Debug again.",
            )
        }
        val targetProcess = selectTargetProcess(candidateProcesses, artifactsRoot)

        attachToProcess(attachHost, targetProcess)
        return null
    }

    private fun attachToProcess(attachHost: LocalAttachHost, targetProcess: ProcessInfo) {
        val debugger = findAttachDebugger(project, attachHost, targetProcess)
            ?: throw ExecutionException("No native attach debugger is available in this CLion instance.")

        LOG.info("Attaching debugger '${debugger.debuggerDisplayName}' to pid ${targetProcess.pid}")
        debugger.attachDebugSession(project, attachHost, targetProcess)
    }

    private fun tryStartUnstartedProcessAttach(artifactsRootPath: String): Boolean {
        return runCatching {
            val attachHost = LocalAttachHost.INSTANCE
            val availableDebuggers = computeCidrUnstartedAttachDebuggers(project, attachHost)
            if (availableDebuggers.isEmpty()) {
                return false
            }

            val debugger = selectPreferredDebugger(availableDebuggers)
            val processMask = "*$artifactsRootPath*"
            val dialogInstance = createCidrUnstartedAttachDialog(project, availableDebuggers)
            configureCidrUnstartedAttachDialog(dialogInstance, processMask)
            startCidrUnstartedAttachDialog(dialogInstance, debugger)
            registerActiveUnstartedAttachDialog(dialogInstance)
            LOG.info(
                "Started CLion unstarted-process watcher with mask '$processMask' " +
                    "using debugger '${debugger.debuggerDisplayName}'",
            )
            true
        }.onFailure { error ->
            LOG.warn("Failed to start CLion unstarted-process watcher, falling back to polling attach", error)
        }.getOrDefault(false)
    }

    private fun computeCidrUnstartedAttachDebuggers(
        project: Project,
        attachHost: XAttachHost,
    ): List<XAttachDebugger> {
        val cidrKtClass = Class.forName("com.jetbrains.cidr.execution.debugger.CidrAttachToUnstartedProcessKt")
        val computeMethod = cidrKtClass.getMethod(
            "computeAvailableDebuggers",
            Project::class.java,
            XAttachHost::class.java,
        )
        @Suppress("UNCHECKED_CAST")
        return computeMethod.invoke(null, project, attachHost) as? List<XAttachDebugger> ?: emptyList()
    }

    private fun createCidrUnstartedAttachDialog(
        project: Project,
        debuggers: List<XAttachDebugger>,
    ): Any {
        val dialogClass = Class.forName("com.jetbrains.cidr.execution.debugger.CidrAttachToUnstartedProcessDialog")
        val constructor = dialogClass.getDeclaredConstructor(Project::class.java, List::class.java)
        constructor.isAccessible = true
        return constructor.newInstance(project, debuggers)
    }

    private fun configureCidrUnstartedAttachDialog(dialog: Any, processMask: String) {
        val dialogClass = dialog.javaClass
        val commandLineField = dialogClass.getDeclaredField("myCommandLine")
        commandLineField.isAccessible = true
        val commandLine = commandLineField.get(dialog) as? TextFieldWithHistory
            ?: throw ExecutionException("Unable to configure CLion unstarted-process watcher command line.")
        commandLine.text = processMask

        val reopenField = dialogClass.getDeclaredField("myReopen")
        reopenField.isAccessible = true
        val reopenCheckBox = reopenField.get(dialog) as? javax.swing.JCheckBox
        reopenCheckBox?.isSelected = false
    }

    private fun startCidrUnstartedAttachDialog(dialog: Any, debugger: XAttachDebugger) {
        val dialogClass = dialog.javaClass
        val startMethod = dialogClass.getDeclaredMethod("startWaiting", XAttachDebugger::class.java)
        startMethod.isAccessible = true
        startMethod.invoke(dialog, debugger)
    }

    private fun registerActiveUnstartedAttachDialog(dialog: Any) {
        synchronized(UNSTARTED_ATTACH_DIALOG_LOCK) {
            disposeActiveUnstartedAttachDialog()
            ACTIVE_UNSTARTED_ATTACH_DIALOG = dialog
        }
    }

    private fun disposeActiveUnstartedAttachDialog() {
        val activeDialog = ACTIVE_UNSTARTED_ATTACH_DIALOG
        if (activeDialog is Disposable) {
            runCatching { Disposer.dispose(activeDialog) }
                .onFailure { error ->
                    LOG.debug("Failed to dispose previous CLion unstarted-process watcher dialog", error)
                }
        }
        ACTIVE_UNSTARTED_ATTACH_DIALOG = null
    }

    private fun selectPreferredDebugger(debuggers: List<XAttachDebugger>): XAttachDebugger {
        return debuggers.firstOrNull { it.javaClass.name.startsWith("com.jetbrains.cidr.") }
            ?: debuggers.first()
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
        private val UNSTARTED_ATTACH_DIALOG_LOCK = Any()
        @Volatile
        private var ACTIVE_UNSTARTED_ATTACH_DIALOG: Any? = null
        private val LOG = Logger.getInstance(StarliteAttachByProcessPathState::class.java)
    }
}
