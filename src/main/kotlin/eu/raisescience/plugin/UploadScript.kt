package eu.raisescience.plugin

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import eu.raisescience.plugin.net.Http
import eu.raisescience.plugin.net.Json
import eu.raisescience.plugin.util.Notifier
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Script upload + language versions. Mirrors uploadScript.ts. */
object UploadScript {

    fun getLanguageVersions(token: String, panel: RaisePanel): JsonArray {
        return try {
            val resp = Http.get("${RaiseConstants.API_URL_PORTAL}/script/programming-languages", token)
            val so = resp.json().asJsonObject.get("successObject")
            if (so != null && so.isJsonArray) so.asJsonArray else JsonArray()
        } catch (e: Exception) {
            Notifier.error(panel.project, "Error with communication with RAISE portal. getLanguageVersions.")
            JsonArray()
        }
    }

    fun scriptTested(token: String, scriptId: String): Boolean {
        return try {
            val resp = Http.get("${RaiseConstants.API_URL_PORTAL}/script/$scriptId", token)
            if (!resp.isSuccess) return false
            val status = Json.successObject(resp.json())?.getAsJsonObject("status")?.get("name")?.asString
            status == "Tested"
        } catch (e: Exception) {
            false
        }
    }

    fun getScriptGitName(token: String, scriptId: String): String {
        return try {
            val resp = Http.get("${RaiseConstants.API_URL_PORTAL}/script/$scriptId", token)
            Json.successObject(resp.json())?.get("gitName")?.asString ?: ""
        } catch (e: Exception) {
            ""
        }
    }

    fun uploadScript(token: String, scriptName: String, datasetIds: List<String>, panel: RaisePanel) {
        val base = File(panel.basePath)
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

        val zipFile = File(base, "script.zip")
        zipDirectory(base, datasetIds, zipFile)

        try {
            panel.showLoader()
            val uuid = UUID.randomUUID().toString()
            val resp = Http.postMultipartFile(
                "${RaiseConstants.API_URL_SCRIPT}/commit/zip/$uuid",
                "files", zipFile.toPath(), "script.zip", "application/x-zip-compressed"
            )
            if (!resp.isSuccess) {
                Notifier.error(panel.project, "Error with communication with RAISE portal.")
                return
            }
            val first = resp.json().asJsonObject
            val repositoryName = first.get("repository_name").asString
            val branch = first.get("branch").asString

            val metadata = JsonObject().apply {
                addProperty("description", "string")
                addProperty("scriptLanguage", "string")
                addProperty("enableStorage", true)
                addProperty("encryptedCode", "string")
                addProperty("hash", "string")
            }
            val body = Json.obj(
                "name" to scriptName,
                "gitName" to repositoryName,
                "branchId" to branch,
                "programmingLanguageId" to panel.languageVersion,
                "metadata" to metadata
            )
            val second = Http.postJson("${RaiseConstants.API_URL_PORTAL}/script", body, token)
            if (!second.isSuccess) {
                Notifier.error(panel.project, "Error with communication with RAISE portal.")
                return
            }
            val scriptId = Json.successObject(second.json())?.get("id")?.asString
            panel.scriptId = scriptId
            Notifier.info(panel.project, "Script was uploaded successfully! Testing started...")

            panel.version += 1
            ConfigFile.createOrUpdate(
                panel.basePath,
                v = panel.version,
                scriptId = panel.scriptId,
                datasetIds = panel.datasetIds,
                experimentId = panel.experimentId,
                projectId = panel.projectId,
                languageVersion = panel.languageVersion
            )
            panel.hideLoader()
            panel.initChecks()
        } catch (e: Exception) {
            panel.hideLoader()
            Notifier.error(panel.project, "Error with communication with RAISE portal.")
        } finally {
            runCatching { zipFile.delete() }
        }
    }

    private fun zipDirectory(base: File, datasetIds: List<String>, outZip: File) {
        ZipOutputStream(outZip.outputStream().buffered()).use { zos ->
            fun addDir(dir: File) {
                val files = dir.listFiles() ?: return
                for (file in files) {
                    val name = file.name
                    val isExcludedDataset = datasetIds.any { file.path.endsWith(it) }
                    val isResults = name == "results"
                    val isHidden = name.startsWith(".")
                    val isPycache = name == "__pycache__"
                    val isVenv = isVenvDir(file)
                    val isOwnZip = file == outZip
                    if (file.isDirectory && !isExcludedDataset && !isResults && !isHidden && !isPycache && !isVenv) {
                        addDir(file)
                    } else if (file.isFile && !isHidden && !isOwnZip) {
                        val rel = base.toPath().relativize(file.toPath()).toString().replace('\\', '/')
                        zos.putNextEntry(ZipEntry(rel))
                        file.inputStream().use { it.copyTo(zos) }
                        zos.closeEntry()
                    }
                }
            }
            addDir(base)
        }
    }

    /**
     * True if [dir] is a Python virtual environment. Detected by the presence of
     * pyvenv.cfg (reliable, name-independent) or by common venv folder names.
     */
    fun isVenvDir(dir: File): Boolean {
        if (!dir.isDirectory) return false
        if (File(dir, "pyvenv.cfg").exists()) return true
        return dir.name in setOf("venv", ".venv", "virtualenv", ".virtualenv")
    }
}
