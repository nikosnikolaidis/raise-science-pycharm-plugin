package eu.raisescience.plugin

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.vfs.LocalFileSystem
import eu.raisescience.plugin.net.Http
import eu.raisescience.plugin.net.Json
import eu.raisescience.plugin.util.Notifier
import java.io.File
import java.util.zip.ZipInputStream

/** Dataset endpoints + local file helpers. Mirrors datasets.ts. */
object Datasets {

    fun getDatasets(token: String, panel: RaisePanel, messageForWebview: String) {
        try {
            val arr = fetchDatasets(token, panel)
            panel.send(messageForWebview, mapOf("data" to mapOf("json" to arr)))
        } catch (e: Exception) {
            Notifier.error(panel.project, "Error with communication with RAISE portal.")
        }
    }

    fun getDatasetsToList(token: String, panel: RaisePanel): JsonArray {
        return try {
            fetchDatasets(token, panel)
        } catch (e: Exception) {
            Notifier.error(panel.project, "Error with communication with RAISE portal.")
            JsonArray()
        }
    }

    /**
     * Lists ALL datasets for the picker (matching the VS Code behaviour: show every
     * dataset; selecting one that isn't permitted gets it added to the project).
     */
    private fun fetchDatasets(token: String, panel: RaisePanel): JsonArray {
        val base = RaiseConstants.API_URL_PORTAL
        val pid = panel.projectId

        // Endpoints to aggregate. Each dashboard status filter returns a distinct set.
        val endpoints = buildList {
            add("$base/dataset/dashboard?skip=0&take=1000&datasetStatusFilterId=1") // own datasets
            add("$base/dataset/dashboard?skip=0&take=1000&datasetStatusFilterId=2") // shared datasets
            // Permitted-for-project list, if a project already exists.
            if (!pid.isNullOrEmpty()) add("$base/dataset/experiment-permitted?ProjectId=$pid")
        }

        val byId = LinkedHashMap<String, JsonElement>()
        var anySuccess = false
        var lastStatus = -1
        var lastBody = ""

        for (url in endpoints) {
            val resp = try {
                Http.get(url, token)
            } catch (e: Exception) {
                lastBody = e.message ?: "request failed"
                continue
            }
            if (resp.isSuccess) {
                anySuccess = true
                val normalized = normalizeDatasets(resp.json().asJsonObject.get("successObject"))
                for (el in normalized) {
                    if (!el.isJsonObject) continue
                    val id = el.asJsonObject.get("id")?.asString ?: continue
                    if (!byId.containsKey(id)) byId[id] = el
                }
            } else {
                lastStatus = resp.status
                lastBody = resp.body
            }
        }

        // Only surface an error if EVERY endpoint failed; a partial success still lists datasets.
        if (!anySuccess) {
            Notifier.error(
                panel.project,
                "Error contacting RAISE portal (datasets): HTTP $lastStatus. " + lastBody.take(300)
            )
            return JsonArray()
        }

        val merged = JsonArray()
        byId.values.forEach { merged.add(it) }
        return merged
    }

    /** Accepts either a plain array or a paged container and normalizes each item. */
    private fun normalizeDatasets(successObject: JsonElement?): JsonArray {
        val rawArray: JsonArray = when {
            successObject == null || successObject.isJsonNull -> JsonArray()
            successObject.isJsonArray -> successObject.asJsonArray
            successObject.isJsonObject -> {
                val obj = successObject.asJsonObject
                val key = listOf("items", "data", "datasets", "results", "content", "values")
                    .firstOrNull { obj.has(it) && obj.get(it).isJsonArray }
                if (key != null) obj.getAsJsonArray(key) else JsonArray()
            }
            else -> JsonArray()
        }

        val out = JsonArray()
        for (el in rawArray) {
            if (!el.isJsonObject) continue
            val item = el.asJsonObject
            val id = str(item, "id") ?: continue
            val title = str(item, "title") ?: str(item, "name") ?: id

            val nodeObj = JsonObject()
            val node = if (item.has("node") && item.get("node").isJsonObject) item.getAsJsonObject("node") else null
            if (node != null) {
                nodeObj.addProperty("id", str(node, "id") ?: "")
                nodeObj.addProperty("name", str(node, "name") ?: str(node, "title") ?: "Datasets")
            } else {
                nodeObj.addProperty("id", str(item, "nodeId") ?: "")
                nodeObj.addProperty("name", str(item, "nodeName") ?: "Datasets")
            }

            val normalized = JsonObject()
            normalized.addProperty("id", id)
            normalized.addProperty("title", title)
            normalized.add("node", nodeObj)
            out.add(normalized)
        }
        return out
    }

    private fun str(o: JsonObject, key: String): String? {
        if (!o.has(key) || o.get(key).isJsonNull) return null
        val el = o.get(key)
        return if (el.isJsonPrimitive) el.asString else null
    }

    /** Warn the user if no sharable dataset (datafile.*) has been downloaded yet. */
    fun checkShareableDataset(panel: RaisePanel) {
        val base = File(panel.basePath)
        val found = base.walkTopDown()
            .onEnter { it.name != "node_modules" && !it.name.startsWith(".") }
            .any { it.isFile && it.name.startsWith("datafile.") }
        if (!found) Notifier.warn(panel.project, "Consider downloading a sharable dataset.")
    }

    /** Prepend a commented pandas snippet referencing the dataset to main.py. */
    fun createAndAddDatasetInFile(datasetId: String, panel: RaisePanel) {
        val mainPy = File(panel.basePath, "main.py")
        val datasetLine =
            "# Read datafile with pandas\n# import pandas as pd\n# data = pd.read_csv(\"$datasetId/datafile.csv\")\n\n"
        val datasetLineClean = "pd.read_csv(\"$datasetId/datafile.csv\")"
        try {
            if (!mainPy.exists()) {
                mainPy.writeText(datasetLine)
            } else {
                val content = mainPy.readText()
                if (!content.contains(datasetLineClean.trim())) {
                    mainPy.writeText(datasetLine + content)
                }
            }
            panel.refreshFiles()
            openInEditor(panel, mainPy)
        } catch (e: Exception) {
            Notifier.error(panel.project, "Error handling main.py")
        }
    }

    fun downloadDataset(token: String, datasetId: String, panel: RaisePanel) {
        try {
            val resp = Http.getBytes(
                "${RaiseConstants.API_URL_PORTAL}/dataset/$datasetId/receive-sample", token
            )
            if (!resp.isSuccess || resp.bytes == null) {
                Notifier.error(panel.project, "Error with communication with RAISE portal.")
                return
            }
            val root = File(panel.basePath)
            val zipFile = File(root, "dataset_$datasetId.zip")
            zipFile.writeBytes(resp.bytes)

            // Extract
            ZipInputStream(zipFile.inputStream()).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val outFile = File(root, entry.name)
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile?.mkdirs()
                        outFile.outputStream().use { zis.copyTo(it) }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
            zipFile.delete()
            panel.refreshFiles()

            // Open the extracted datafile.* if present
            val datasetDir = File(root, datasetId)
            datasetDir.listFiles()?.firstOrNull { it.name.startsWith("datafile.") }?.let {
                openInEditor(panel, it)
            }

            Notifier.info(panel.project, "File downloaded.")
            panel.initChecks()
        } catch (e: Exception) {
            Notifier.error(panel.project, "Error with communication with RAISE portal.")
        }
    }

    private fun openInEditor(panel: RaisePanel, file: File) {
        ApplicationManager.getApplication().invokeLater {
            val vf = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(file) ?: return@invokeLater
            FileEditorManager.getInstance(panel.project).openFile(vf, true)
        }
    }
}
