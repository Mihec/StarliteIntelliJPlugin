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
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.options.SettingsEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.LabeledComponent
import com.intellij.openapi.util.JDOMExternalizerUtil
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.xdebugger.attach.LocalAttachHost
import com.intellij.xdebugger.attach.XAttachDebugger
import com.intellij.xdebugger.attach.XAttachDebuggerProvider
import org.jdom.Element
import java.io.File
import java.awt.BorderLayout
import javax.swing.JComponent
import javax.swing.JPanel

class StarliteAttachByProcessPathConfigurationType :
    ConfigurationTypeBase(
        ID,
        "Starlite Attach by Process Path",
        "Attach native debugger to an already-running process by executable path",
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
            "Attach by Process Path",
        )
    }

    override fun getId(): String = "AttachByProcessPath"
}

class StarliteAttachByProcessPathRunConfiguration(
    project: Project,
    factory: ConfigurationFactory,
    name: String,
) : RunConfigurationBase<Any?>(project, factory, name) {

    var processPath: String = ""

    override fun getConfigurationEditor(): SettingsEditor<out RunConfiguration> {
        return StarliteAttachByProcessPathSettingsEditor()
    }

    override fun getState(
        executor: Executor,
        environment: ExecutionEnvironment,
    ): RunProfileState {
        if (executor.id != DefaultDebugExecutor.EXECUTOR_ID) {
            throw ExecutionException("Attach by Process Path can only be started with Debug.")
        }
        val path = processPath.trim()
        if (path.isEmpty()) {
            throw ExecutionException("Process executable path is empty.")
        }
        return StarliteAttachByProcessPathState(project, path)
    }

    override fun checkConfiguration() {
        if (processPath.trim().isEmpty()) {
            throw RuntimeConfigurationError("Process executable path is empty.")
        }
    }

    override fun readExternal(element: Element) {
        super.readExternal(element)
        processPath = JDOMExternalizerUtil.readField(element, PROCESS_PATH_FIELD, "") ?: ""
    }

    override fun writeExternal(element: Element) {
        super.writeExternal(element)
        JDOMExternalizerUtil.writeField(element, PROCESS_PATH_FIELD, processPath)
    }

    private companion object {
        const val PROCESS_PATH_FIELD = "processPath"
    }
}

private class StarliteAttachByProcessPathSettingsEditor :
    SettingsEditor<StarliteAttachByProcessPathRunConfiguration>() {

    private val processPathField = com.intellij.openapi.ui.TextFieldWithBrowseButton()
    private val panel = JPanel(BorderLayout())

    init {
        processPathField.addBrowseFolderListener(
            "Executable Path",
            "Select executable path to match against running processes.",
            null,
            FileChooserDescriptorFactory.createSingleFileNoJarsDescriptor(),
        )

        panel.add(
            LabeledComponent.create(processPathField, "Executable path:"),
            BorderLayout.NORTH,
        )
    }

    override fun resetEditorFrom(configuration: StarliteAttachByProcessPathRunConfiguration) {
        processPathField.text = configuration.processPath
    }

    override fun applyEditorTo(configuration: StarliteAttachByProcessPathRunConfiguration) {
        configuration.processPath = processPathField.text.trim()
    }

    override fun createEditor(): JComponent = panel
}

private class StarliteAttachByProcessPathState(
    private val project: Project,
    private val processPath: String,
) : RunProfileState {

    override fun execute(
        executor: Executor,
        runner: ProgramRunner<*>,
    ): ExecutionResult? {
        val attachHost = LocalAttachHost.INSTANCE
        val targetProcess = findTargetProcess(attachHost.getProcessList(), processPath)
            ?: throw ExecutionException("No running process found for executable path: $processPath")

        val debugger = findAttachDebugger(project, attachHost, targetProcess)
            ?: throw ExecutionException("No native attach debugger is available in this CLion instance.")

        LOG.info("Attaching debugger '${debugger.debuggerDisplayName}' to pid ${targetProcess.pid}")
        debugger.attachDebugSession(project, attachHost, targetProcess)
        return null
    }

    private fun findTargetProcess(
        processes: List<ProcessInfo>,
        requestedPath: String,
    ): ProcessInfo? {
        val normalizedRequestedPath = normalizePath(requestedPath)
        val allowNameFallback = requestedPath.indexOf('/') < 0 && requestedPath.indexOf('\\') < 0

        return processes.firstOrNull { processInfo ->
            val executablePath = processInfo.executableCannonicalPath.orElse(null)
            if (executablePath != null && pathsEqual(normalizePath(executablePath), normalizedRequestedPath)) {
                return@firstOrNull true
            }

            val commandLine = processInfo.commandLine
            if (commandLine.isNotBlank()) {
                val commandExecutable = extractExecutableFromCommandLine(commandLine)
                if (commandExecutable != null && pathsEqual(normalizePath(commandExecutable), normalizedRequestedPath)) {
                    return@firstOrNull true
                }
            }

            allowNameFallback && processInfo.executableName.equals(
                requestedPath,
                ignoreCase = SystemInfo.isWindows,
            )
        }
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

    private fun pathsEqual(left: String, right: String): Boolean {
        return if (SystemInfo.isWindows) {
            left.equals(right, ignoreCase = true)
        } else {
            left == right
        }
    }

    companion object {
        private val LOG = Logger.getInstance(StarliteAttachByProcessPathState::class.java)
    }
}
