package eu.raisescience.plugin

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.LocalFileSystem
import eu.raisescience.plugin.net.Http
import eu.raisescience.plugin.net.Json
import eu.raisescience.plugin.util.Notifier
import eu.raisescience.plugin.util.ProcessUtil
import java.io.File

/** Experiment execution (remote + local). Mirrors runExperiment.ts. */
object RunExperiment {

    fun runInRaise(token: String, datasetIds: List<String>, name: String, panel: RaisePanel) {
        try {
            panel.showLoader()
            val body = Json.obj(
                "name" to name,
                "datasetIds" to Json.gson.toJsonTree(datasetIds),
                "scriptId" to panel.scriptId?.toString(),
                "projectId" to panel.projectId
            )
            val resp = Http.postJson("${RaiseConstants.API_URL_PORTAL}/experiment/run", body, token)
            if (!resp.isSuccess) {
                Notifier.error(panel.project, "Error with communication with RAISE portal!")
                return
            }
            val so = Json.successObject(resp.json())
            val id = so?.get("id")?.asString
            ConfigFile.createOrUpdate(
                panel.basePath,
                v = panel.version,
                scriptId = panel.scriptId,
                datasetIds = datasetIds,
                experimentId = id,
                projectId = panel.projectId,
                languageVersion = panel.languageVersion
            )
            Notifier.info(panel.project, "Experiment started, go to portal for more info.")
            panel.hideLoader()
        } catch (e: Exception) {
            panel.hideLoader()
            Notifier.error(panel.project, "Error with communication with RAISE portal!")
        }
    }

    fun runLocally(token: String, datasetIds: List<String>, panel: RaisePanel) {
        val base = File(panel.basePath)
        if (datasetIds.isEmpty()) {
            Notifier.error(panel.project, "You should select the datasets you want to use.")
            return
        }
        // Download any missing datasets first.
        for (datasetId in datasetIds) {
            if (!File(base, datasetId).exists()) {
                Datasets.downloadDataset(token, datasetId, panel)
            }
        }

        // Ask how to run (Docker simulation via raise_sdk, or directly in a console).
        val choice = askExecutionChoice(panel)
        if (choice < 0) {
            Notifier.info(panel.project, "Execution canceled. Try again!")
            return
        }

        if (choice == 1) {
            // Run directly: python main.py
            val cmd = GeneralCommandLine("python", "main.py").withWorkDirectory(base)
            ProcessUtil.runInConsole(panel.project, "Run RAISE Experiment", cmd)
            return
        }

        // Docker simulation via raise_sdk
        val mainPy = base.walkTopDown().firstOrNull { it.isFile && it.name == "main.py" }
        val requirements = base.walkTopDown().firstOrNull { it.isFile && it.name == "requirements.txt" }
        if (mainPy == null) {
            Notifier.error(panel.project, "main.py not found in the workspace.")
            return
        }
        if (requirements == null) {
            Notifier.error(panel.project, "requirements.txt not found in the workspace.")
            return
        }

        if (!ensureSdk(panel)) {
            Notifier.error(panel.project, "raise_sdk was not installed.")
            return
        }

        // Build file list relative to workspace (unix paths)
        val list = mutableListOf<String>()
        fun addFiles(dir: File) {
            val files = dir.listFiles() ?: return
            for (file in files) {
                val isExcludedDataset = datasetIds.any { file.path.endsWith(it) }
                val isResults = file.name == "results"
                val isHidden = file.name.startsWith(".")
                val isPycache = file.name == "__pycache__"
                val isVenv = UploadScript.isVenvDir(file)
                if (file.isDirectory && !isExcludedDataset && !isResults && !isHidden && !isPycache && !isVenv) {
                    addFiles(file)
                } else if (file.isFile && !isHidden) {
                    list.add(toUnix(base, file))
                }
            }
        }
        addFiles(base)

        val scriptArr = "[" + list.joinToString(", ") { "'$it'" } + "]"
        val datasetArr = "[" + datasetIds.joinToString(", ") { "'$it'" } + "]"
        val reqPath = toUnix(base, requirements)
        val pyCode =
            "from raise_sdk import revo; revo.start(script=$scriptArr, requirements=['$reqPath'], " +
                "dataset=$datasetArr, programming_language='python', version='3.11');"

        val cmd = GeneralCommandLine("python", "-c", pyCode).withWorkDirectory(base)
        val sb = StringBuilder()
        ProcessUtil.runInConsole(
            panel.project,
            "Executing script with raise_sdk",
            cmd,
            onText = { sb.append(it) },
            onTerminated = {
                val match = Regex("- Experiment id: (\\d+)").find(sb.toString())
                val expId = match?.groupValues?.get(1)
                if (expId != null) openLog(panel, expId)
                if (sb.contains("- Status code: 0")) {
                    Notifier.info(panel.project, "SDK execution finished.")
                } else {
                    Notifier.error(panel.project, "Error with execution.")
                }
            }
        )
    }

    private fun askExecutionChoice(panel: RaisePanel): Int {
        val result = intArrayOf(-1)
        ApplicationManager.getApplication().invokeAndWait {
            result[0] = Messages.showDialog(
                panel.project,
                "Do you want to simulate the execution locally with Docker?",
                "Run Locally",
                arrayOf("Yes, simulate with Docker", "No, run directly in terminal"),
                0,
                Messages.getQuestionIcon()
            )
        }
        return result[0]
    }

    private fun ensureSdk(panel: RaisePanel): Boolean {
        val base = File(panel.basePath)
        val required = RaiseConstants.RAISE_SDK_VERSION
        val check = ProcessUtil.exec(
            GeneralCommandLine("python", "-c", "import raise_sdk; print(raise_sdk.__version__)")
                .withWorkDirectory(base)
        )
        val installed = check.stdout.trim()
        if (check.exitCode == 0 && installed == required) return true

        Notifier.warn(panel.project, "Installing/updating raise_sdk==$required ...")
        val install = ProcessUtil.exec(
            GeneralCommandLine("pip", "install", "--upgrade", "raise_sdk==$required").withWorkDirectory(base),
            300_000
        )
        return if (install.exitCode == 0) {
            Notifier.info(panel.project, "Successfully installed raise_sdk $required.")
            true
        } else {
            Notifier.error(panel.project, "Failed to install raise_sdk $required.")
            false
        }
    }

    private fun openLog(panel: RaisePanel, experimentId: String) {
        val logFile = File(
            File(panel.basePath),
            ".myexperiments${File.separator}$experimentId${File.separator}logs${File.separator}execution.log"
        )
        ApplicationManager.getApplication().invokeLater {
            val vf = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(logFile) ?: return@invokeLater
            FileEditorManager.getInstance(panel.project).openFile(vf, true)
        }
    }

    private fun toUnix(base: File, file: File): String =
        base.toPath().relativize(file.toPath()).toString().replace('\\', '/')
}
