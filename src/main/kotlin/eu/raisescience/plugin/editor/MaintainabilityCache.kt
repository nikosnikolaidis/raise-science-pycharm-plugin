package eu.raisescience.plugin.editor

import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project
import java.util.concurrent.ConcurrentHashMap

/**
 * Project-level cache of code-maintainability results fetched from the evaluator
 * service. The annotator reads from here to render warnings + the metrics summary,
 * which together replace the VS Code diagnostics + CodeLens.
 */
@Service(Service.Level.PROJECT)
class MaintainabilityCache {
    /** key = project-relative path (forward slashes) */
    private val data = ConcurrentHashMap<String, FileData>()

    data class FileData(
        val comments: MutableList<Pair<Int, String>> = mutableListOf(), // (0-based line, message)
        var metricsSummary: String? = null,
    )

    fun clear() = data.clear()

    fun entry(relPath: String): FileData = data.getOrPut(relPath) { FileData() }

    fun get(relPath: String): FileData? = data[relPath]

    companion object {
        fun getInstance(project: Project): MaintainabilityCache = project.getService(MaintainabilityCache::class.java)
    }
}
