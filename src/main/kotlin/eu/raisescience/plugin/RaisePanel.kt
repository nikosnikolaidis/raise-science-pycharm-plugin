package eu.raisescience.plugin

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.ui.JBColor
import com.intellij.ui.jcef.JBCefApp
import com.intellij.ui.jcef.JBCefBrowser
import com.intellij.ui.jcef.JBCefJSQuery
import eu.raisescience.plugin.net.Json
import eu.raisescience.plugin.util.Notifier
import org.cef.browser.CefBrowser
import org.cef.browser.CefFrame
import org.cef.handler.CefLoadHandlerAdapter
import java.awt.BorderLayout
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel

/**
 * Hosts the JCEF web UI and bridges messages between it and the Kotlin services.
 * This is the JetBrains equivalent of CustomViewProvider in extension.ts.
 */
class RaisePanel(val project: Project) : Disposable {

    // ---- Mutable session state (mirrors the CustomViewProvider fields) ----
    var version: Int = 0
    var languageVersion: String? = null
    var projectId: String? = null
    var scriptId: String? = null
    var datasetIds: List<String> = emptyList()
    var experimentId: String? = null

    val basePath: String get() = project.basePath ?: ""

    private val rootPanel = JPanel(BorderLayout())
    private var browser: JBCefBrowser? = null
    private var jsQuery: JBCefJSQuery? = null
    private val initialized = AtomicBoolean(false)

    init {
        if (!JBCefApp.isSupported()) {
            rootPanel.add(JLabel("Embedded browser (JCEF) is not available in this IDE."), BorderLayout.CENTER)
        } else {
            val b = JBCefBrowser()
            browser = b
            val query = JBCefJSQuery.create(b as com.intellij.ui.jcef.JBCefBrowserBase)
            jsQuery = query
            query.addHandler { request ->
                ApplicationManager.getApplication().executeOnPooledThread { handleMessage(request) }
                null
            }
            b.jbCefClient.addLoadHandler(object : CefLoadHandlerAdapter() {
                override fun onLoadEnd(cef: CefBrowser?, frame: CefFrame?, httpStatusCode: Int) {
                    injectBridge()
                    if (initialized.compareAndSet(false, true)) {
                        ApplicationManager.getApplication().executeOnPooledThread { initChecks() }
                    }
                }
            }, b.cefBrowser)

            b.loadHTML(loadHtml())
            rootPanel.add(b.component, BorderLayout.CENTER)
        }

        // Re-sync the UI whenever .idea/raise-science.json is edited or deleted
        // outside the plugin. We ignore changes the plugin itself just made.
        ApplicationManager.getApplication().messageBus.connect(this)
            .subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
                override fun after(events: MutableList<out VFileEvent>) {
                    if (basePath.isEmpty()) return
                    val target = FileUtil.toSystemIndependentName(ConfigFile.configFilePath(basePath))
                    val touched = events.any { FileUtil.toSystemIndependentName(it.path) == target }
                    if (touched && System.currentTimeMillis() - ConfigFile.lastWriteAt > 1500) {
                        ApplicationManager.getApplication().executeOnPooledThread { initChecks() }
                    }
                }
            })
    }

    fun component(): JComponent = rootPanel

    override fun dispose() {
        jsQuery?.let { runCatching { Disposer.dispose(it) } }
        browser?.let { runCatching { Disposer.dispose(it) } }
    }

    // ---- Bridge ----
    private fun loadHtml(): String {
        val stream = javaClass.getResourceAsStream("/webview/webview.html")
            ?: return "<html><body>webview.html not found</body></html>"
        return stream.bufferedReader().use { it.readText() }
    }

    private fun injectBridge() {
        val query = jsQuery ?: return
        val css = Json.gson.toJson(themeCss())
        val js = """
            (function(){
              window.__raiseNativeSend = function(s){ ${query.inject("s")} };
              if (window.__raiseFlush) window.__raiseFlush();
              var st = document.createElement('style');
              st.innerHTML = $css;
              document.head.appendChild(st);
            })();
        """.trimIndent()
        execJs(js)
    }

    private fun execJs(code: String) {
        ApplicationManager.getApplication().invokeLater {
            browser?.cefBrowser?.executeJavaScript(code, browser?.cefBrowser?.url ?: "", 0)
        }
    }

    /** Posts a message to the web UI (equivalent of sendMessageToWebview). */
    fun send(command: String, data: Map<String, Any?> = emptyMap()) {
        val map = LinkedHashMap<String, Any?>()
        map["command"] = command
        map.putAll(data)
        val json = Json.gson.toJson(map)
        execJs("window.postMessage($json, '*');")
    }

    fun showLoader() = send("showLoader")
    fun hideLoader() = send("hideLoader")

    fun refreshFiles() {
        ApplicationManager.getApplication().invokeLater {
            LocalFileSystem.getInstance().refreshAndFindFileByPath(basePath)?.let {
                VfsUtil.markDirtyAndRefresh(true, true, true, it)
            }
        }
    }

    // ---- Incoming messages ----
    private fun handleMessage(raw: String) {
        val obj = runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull() ?: return
        when (obj.get("command")?.asString) {
            "login" -> {
                AuthService.startLogin(project) {
                    ApplicationManager.getApplication().executeOnPooledThread { initChecks() }
                }
                initChecks()
            }
            "startExperiment" -> handleStartExperiment(obj)
            "startExperimentLocally" -> {
                val token = authedToken() ?: return
                val datasets = stringArray(obj.getAsJsonObject("data"), "datasets")
                if (datasets.isEmpty()) {
                    Notifier.error(project, "You should provide a dataset")
                    return
                }
                RunExperiment.runLocally(token, datasets, this)
            }
            "downloadDataset" -> {
                val token = authedToken() ?: return
                val dataset = obj.getAsJsonObject("data")?.get("dataset")?.asString ?: ""
                if (dataset.isEmpty()) {
                    Notifier.error(project, "You should provide a dataset!")
                    return
                }
                Datasets.createAndAddDatasetInFile(dataset, this)
                Datasets.downloadDataset(token, dataset, this)
            }
            "warningSameNode" -> Notifier.warn(project, "You can only select datasets from the same Node")
            "addDatasets" -> {
                datasetIds = stringArray(obj, "datasets")
                ConfigFile.createOrUpdate(
                    basePath, v = version, scriptId = scriptId, datasetIds = datasetIds,
                    experimentId = experimentId, projectId = projectId, languageVersion = languageVersion
                )
            }
            "setLanguageVersion" -> {
                languageVersion = obj.get("languageVersion")?.asString
                ConfigFile.createOrUpdate(
                    basePath, v = version, scriptId = scriptId, datasetIds = datasetIds,
                    experimentId = experimentId, projectId = projectId, languageVersion = languageVersion
                )
            }
        }
    }

    private fun handleStartExperiment(obj: JsonObject) {
        val token = authedToken() ?: return
        val data = obj.getAsJsonObject("data") ?: return
        var scriptName = data.get("name")?.asString ?: ""
        val button = data.get("button")?.asString ?: ""

        if (button.contains("Run in RAISE again")) {
            version = ConfigFile.getString(basePath, "v")?.toIntOrNull() ?: 0
            projectId = ConfigFile.getString(basePath, "projectId")
            if (scriptName.isEmpty()) {
                val currentName = Projects.getProjectName(token, projectId, this)
                scriptName = currentName.replace(Regex("\\s*v_\\d+$"), "") + " v_" + (version + 1)
            }
            if (!Projects.checkProjectWithId(token, projectId, this)) return
            scriptId = ConfigFile.getString(basePath, "scriptId")
            datasetIds = ConfigFile.getList(basePath, "datasetIds")
            ConfigFile.createOrUpdate(
                basePath, v = version, scriptId = "", datasetIds = datasetIds,
                experimentId = "", projectId = projectId, languageVersion = languageVersion
            )
        } else {
            datasetIds = stringArray(data, "datasets")
            if (datasetIds.isEmpty() || scriptName.isEmpty()) {
                Notifier.error(project, "You should provide a dataset and an experiment name")
                return
            }
            val projectIdTmp = ConfigFile.getString(basePath, "projectId")
            if (projectIdTmp.isNullOrEmpty()) {
                Projects.createProject(token, scriptName, this)
            } else {
                if (!Projects.checkProjectWithId(token, projectIdTmp, this)) return
            }
        }

        val experimentName = scriptName
        UploadScript.uploadScript(token, scriptName, datasetIds, this)
        Projects.addScriptToProject(token, this)
        Projects.addDatasetToProject(token, this)
        RunExperiment.runInRaise(token, datasetIds, experimentName, this)
    }

    /** Returns a valid (refreshed if needed) token, or resets the UI to logged-out. */
    private fun authedToken(): String? {
        val token = AuthService.validAccessToken()
        if (token != null) return token
        Notifier.error(project, "You should Login again!")
        resetLoginUi()
        return null
    }

    /** Puts the web UI back into the logged-out state (login button shown). */
    private fun resetLoginUi() = send("resetLogin")

    // ---- initChecks (mirrors CustomViewProvider.initChecks) ----
    fun initChecks() {
        val token = AuthService.validAccessToken()
        if (token == null) {
            resetLoginUi()
            return
        }

        send("authSuccess", mapOf("data" to AuthService.userName(token)))
        send("enableExperimentSection")

        Datasets.checkShareableDataset(this)

        version = ConfigFile.getString(basePath, "v")?.toIntOrNull() ?: 0
        projectId = ConfigFile.getString(basePath, "projectId")
        scriptId = ConfigFile.getString(basePath, "scriptId")
        datasetIds = ConfigFile.getList(basePath, "datasetIds")
        experimentId = ConfigFile.getString(basePath, "experimentId")
        languageVersion = ConfigFile.getString(basePath, "languageVersion")

        if (version == 0 && languageVersion.isNullOrEmpty()) {
            languageVersion = "5"
            ConfigFile.createOrUpdate(
                basePath, v = version, scriptId = scriptId, datasetIds = datasetIds,
                experimentId = experimentId, projectId = projectId, languageVersion = languageVersion
            )
        }

        var projectName = ""
        if (!projectId.isNullOrEmpty()) {
            projectName = Projects.getProjectName(token, projectId, this)
            send("pojectExisting", mapOf("data" to projectName))
        } else {
            send("projectNew")
        }

        var suggestedName = ""
        if (version != 0 && !projectId.isNullOrEmpty()) {
            val baseName = projectName.replace(Regex("\\s*v_\\d+$"), "")
            suggestedName = "$baseName v_${version + 1}"
        }

        val languageVersions = UploadScript.getLanguageVersions(token, this)
        send("getLanguageVersions", mapOf("data" to languageVersions))
        send("getSelectedLanguageVersion", mapOf("data" to languageVersion))

        Datasets.getDatasets(token, this, "getDatasets")
        if (!scriptId.isNullOrEmpty()) CodeMaintainability.fetch(token, this)

        val all = Datasets.getDatasetsToList(token, this)
        val infos = mutableListOf<Map<String, Any?>>()
        for (id in datasetIds) {
            val found = all.firstOrNull { it.asJsonObject.get("id")?.asString == id }?.asJsonObject
            if (found != null) {
                infos.add(
                    mapOf(
                        "id" to found.get("id").asString,
                        "name" to found.get("title").asString,
                        "nodeId" to found.getAsJsonObject("node").get("id").asString
                    )
                )
            }
        }
        send("datasetsFromConfig", mapOf("data" to infos))

        if (version != 0) {
            send("changeUploadStartExperimentSection", mapOf("suggestedName" to suggestedName))
        } else {
            // No project yet (e.g. config was deleted): restore the "new project" layout
            // so the button creates a project instead of re-running an old one.
            send("newProjectMode")
        }
    }

    // ---- helpers ----
    private fun stringArray(obj: JsonObject?, key: String): List<String> {
        if (obj == null || !obj.has(key) || !obj.get(key).isJsonArray) return emptyList()
        return obj.getAsJsonArray(key).map { it.asString }
    }

    private fun themeCss(): String {
        val dark = !JBColor.isBright()
        return if (dark) {
            """
            body { background: #1e1e1e; color: #cccccc; }
            :root {
              --vscode-editor-foreground: #cccccc;
              --vscode-font-family: system-ui, -apple-system, Segoe UI, sans-serif;
              --vscode-font-size: 13px;
              --vscode-button-background: #0e639c;
              --vscode-button-foreground: #ffffff;
              --vscode-button-hoverBackground: #1177bb;
              --vscode-button-activeBackground: #0e639c;
              --vscode-button-secondaryBackground: #3a3d41;
              --vscode-button-secondaryForeground: #ffffff;
              --vscode-button-secondaryHoverBackground: #45494e;
              --vscode-button-secondaryActiveBackground: #2f3134;
              --vscode-dropdown-background: #3c3c3c;
              --vscode-dropdown-foreground: #f0f0f0;
              --vscode-dropdown-border: #3c3c3c;
              --vscode-input-background: #3c3c3c;
              --vscode-input-foreground: #cccccc;
              --vscode-input-border: #3c3c3c;
            }
            """.trimIndent()
        } else {
            """
            body { background: #ffffff; color: #1e1e1e; }
            :root {
              --vscode-editor-foreground: #1e1e1e;
              --vscode-font-family: system-ui, -apple-system, Segoe UI, sans-serif;
              --vscode-font-size: 13px;
              --vscode-button-background: #007acc;
              --vscode-button-foreground: #ffffff;
              --vscode-button-hoverBackground: #0062a3;
              --vscode-button-activeBackground: #005a9e;
              --vscode-button-secondaryBackground: #e4e6e8;
              --vscode-button-secondaryForeground: #1e1e1e;
              --vscode-button-secondaryHoverBackground: #d6d8da;
              --vscode-button-secondaryActiveBackground: #c8cacc;
              --vscode-dropdown-background: #ffffff;
              --vscode-dropdown-foreground: #1e1e1e;
              --vscode-dropdown-border: #cecece;
              --vscode-input-background: #ffffff;
              --vscode-input-foreground: #1e1e1e;
              --vscode-input-border: #cecece;
            }
            """.trimIndent()
        }
    }
}
