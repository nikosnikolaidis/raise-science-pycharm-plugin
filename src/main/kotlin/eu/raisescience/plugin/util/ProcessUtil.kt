package eu.raisescience.plugin.util

import com.intellij.execution.RunContentExecutor
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.CapturingProcessHandler
import com.intellij.execution.process.OSProcessHandler
import com.intellij.execution.process.ProcessOutput
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project

object ProcessUtil {

    /** Blocking exec, returns combined output. Used for SDK detection/install. */
    fun exec(cmd: GeneralCommandLine, timeoutMs: Int = 120_000): ProcessOutput {
        return CapturingProcessHandler(cmd).runProcess(timeoutMs)
    }

    /**
     * Runs a command and streams stdout/stderr into a Run console tool window.
     * [onText] receives every chunk of output (used to scrape the experiment id).
     */
    fun runInConsole(
        project: Project,
        title: String,
        cmd: GeneralCommandLine,
        onText: ((String) -> Unit)? = null,
        onTerminated: (() -> Unit)? = null,
    ) {
        ApplicationManager.getApplication().invokeLater {
            val handler = OSProcessHandler(cmd)
            if (onText != null || onTerminated != null) {
                handler.addProcessListener(object : com.intellij.execution.process.ProcessListener {
                    override fun onTextAvailable(
                        event: com.intellij.execution.process.ProcessEvent,
                        outputType: com.intellij.openapi.util.Key<*>,
                    ) {
                        onText?.invoke(event.text)
                    }

                    override fun processTerminated(event: com.intellij.execution.process.ProcessEvent) {
                        onTerminated?.invoke()
                    }
                })
            }
            RunContentExecutor(project, handler)
                .withTitle(title)
                .withActivateToolWindow(true)
                .run()
        }
    }
}
