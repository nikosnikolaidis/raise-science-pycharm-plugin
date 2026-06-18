package eu.raisescience.plugin

import com.google.gson.JsonObject
import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.psi.PsiManager
import eu.raisescience.plugin.editor.MaintainabilityCache
import eu.raisescience.plugin.net.Http

/** Fetches code-maintainability analysis from the evaluator. Mirrors codeQuality.ts. */
object CodeMaintainability {

    fun fetch(token: String, panel: RaisePanel) {
        val scriptId = panel.scriptId ?: return
        if (!UploadScript.scriptTested(token, scriptId)) return

        val gitName = UploadScript.getScriptGitName(token, scriptId)
        if (gitName.isEmpty()) return

        val resp = try {
            Http.get("${RaiseConstants.API_URL_EVALUATOR}/project_analysis?gitName=$gitName")
        } catch (e: Exception) {
            return
        }
        if (!resp.isSuccess) return

        val data = runCatching { resp.json().asJsonObject }.getOrNull() ?: return
        val projName = data.get("name")?.asString ?: ""
        val repoPrefix = "/repos/$projName/"

        val cache = MaintainabilityCache.getInstance(panel.project)
        cache.clear()

        val commentRegex = Regex("^(.*):(\\d+):\\d+:\\s(.+)$")
        val files = data.get("files")?.asJsonArray ?: return
        for (fileEl in files) {
            val file = fileEl.asJsonObject

            // Metrics summary (CodeLens equivalent)
            val metricsRel = extractRelativePath(file.get("filePath")?.asString ?: "")
            file.getAsJsonObject("fileQualityMetrics")?.let { m ->
                cache.entry(metricsRel).metricsSummary = metricsSummary(m)
            }

            // Comments -> warnings
            file.get("comments")?.asJsonArray?.forEach { c ->
                val content = c.asJsonObject.get("content")?.asString ?: return@forEach
                val match = commentRegex.find(content) ?: return@forEach
                val filePath = match.groupValues[1]
                val line = match.groupValues[2].toInt() - 1
                val message = match.groupValues[3]
                val relativePath = if (filePath.startsWith(repoPrefix))
                    filePath.substring(repoPrefix.length)
                else filePath.substringAfterLast('/')
                cache.entry(relativePath).comments.add(line to message)
            }
        }

        // Refresh highlighting on the EDT. Restart per open file (the no-arg restart()
        // is deprecated).
        ApplicationManager.getApplication().invokeLater {
            val daemon = DaemonCodeAnalyzer.getInstance(panel.project)
            val psiManager = PsiManager.getInstance(panel.project)
            for (vf in FileEditorManager.getInstance(panel.project).openFiles) {
                psiManager.findFile(vf)?.let { daemon.restart(it) }
            }
        }
    }

    private fun metricsSummary(m: JsonObject): String {
        fun v(k: String) = m.get(k)?.asString ?: "-"
        return "🔍 LOC: ${v("loc")}, NOM: ${v("nom")}, WAC: ${v("wac")}, DIT: ${v("dit")}, " +
            "WMPC1: ${v("wmpc1")}, WMPC2: ${v("wmpc2")}, RFC: ${v("rfc")}, CBO: ${v("cbo")}, " +
            "MPC: ${v("mpc")}, LCOM: ${v("lcom")}"
    }

    private fun extractRelativePath(fullPath: String): String {
        val match = Regex("/repos/[^/]+/(.+)").find(fullPath)
        return match?.groupValues?.get(1) ?: fullPath.substringAfterLast('/')
    }
}
