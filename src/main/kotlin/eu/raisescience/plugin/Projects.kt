package eu.raisescience.plugin

import eu.raisescience.plugin.net.Http
import eu.raisescience.plugin.net.Json
import eu.raisescience.plugin.util.Notifier

/** Project endpoints. Mirrors project.ts. */
object Projects {

    fun createProject(token: String, name: String, panel: RaisePanel) {
        try {
            panel.showLoader()
            val resp = Http.postJson(
                "${RaiseConstants.API_URL_PORTAL}/project",
                Json.obj("name" to name),
                token
            )
            if (!resp.isSuccess) {
                Notifier.error(panel.project, "Error with communication with RAISE portal!")
                return
            }
            val id = Json.successObject(resp.json())?.get("id")?.asString
            panel.projectId = id
            ConfigFile.createOrUpdate(
                panel.basePath,
                v = panel.version,
                scriptId = panel.scriptId,
                datasetIds = panel.datasetIds,
                experimentId = "",
                projectId = id,
                languageVersion = panel.languageVersion
            )
            Notifier.info(panel.project, "New project created.")
        } catch (e: Exception) {
            Notifier.error(panel.project, "Error with communication with RAISE portal!")
        } finally {
            panel.hideLoader()
        }
    }

    fun addScriptToProject(token: String, panel: RaisePanel) {
        try {
            panel.showLoader()
            Http.postJson(
                "${RaiseConstants.API_URL_PORTAL}/project/${panel.projectId}/scripts/add",
                Json.obj("scriptId" to panel.scriptId),
                token
            )
        } catch (e: Exception) {
            Notifier.error(panel.project, "Error with communication with RAISE portal!")
        } finally {
            panel.hideLoader()
        }
    }

    fun addDatasetToProject(token: String, panel: RaisePanel) {
        try {
            panel.showLoader()
            val endpoint = "${RaiseConstants.API_URL_PORTAL}/project/${panel.projectId}/datasets/add"
            for (datasetId in panel.datasetIds) {
                val resp = Http.postJson(endpoint, Json.obj("datasetId" to datasetId), token)
                if (!resp.isSuccess) {
                    // Ignore "already authorized" like the VS Code plugin.
                    val errorId = runCatching {
                        resp.json().asJsonObject.getAsJsonObject("error")?.get("id")?.asString
                    }.getOrNull()
                    if (errorId != "ProjectDatasetAlreadyAuthorizedError") {
                        Notifier.error(panel.project, "Error with communication with RAISE portal!")
                    }
                }
            }
        } catch (e: Exception) {
            Notifier.error(panel.project, "Error with communication with RAISE portal!")
        } finally {
            panel.hideLoader()
        }
    }

    fun checkProjectWithId(token: String, projectId: String?, panel: RaisePanel): Boolean {
        return try {
            val resp = Http.get("${RaiseConstants.API_URL_PORTAL}/project/$projectId", token)
            if (resp.isSuccess && Json.successObject(resp.json())?.has("id") == true) {
                true
            } else {
                Notifier.error(panel.project, "Error with ProjectId!")
                false
            }
        } catch (e: Exception) {
            Notifier.error(panel.project, "Error with ProjectId!")
            false
        }
    }

    fun getProjectName(token: String, projectId: String?, panel: RaisePanel): String {
        return try {
            val resp = Http.get("${RaiseConstants.API_URL_PORTAL}/project/$projectId", token)
            Json.successObject(resp.json())?.get("name")?.asString ?: ""
        } catch (e: Exception) {
            Notifier.error(panel.project, "Error with ProjectId!")
            ""
        }
    }
}
