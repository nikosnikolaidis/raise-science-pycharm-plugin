package eu.raisescience.plugin.editor

import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.Annotator
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import java.nio.file.Paths

/**
 * Renders code-maintainability results cached from the evaluator:
 * a metrics summary on the first line (CodeLens equivalent) plus a warning
 * on every flagged line.
 */
class MaintainabilityAnnotator : Annotator {
    override fun annotate(element: PsiElement, holder: AnnotationHolder) {
        if (element !is PsiFile) return
        val project = element.project
        val base = project.basePath ?: return
        val vf = element.virtualFile ?: return

        val relPath = runCatching {
            Paths.get(base).relativize(Paths.get(vf.path)).toString().replace('\\', '/')
        }.getOrNull() ?: return

        val fileData = MaintainabilityCache.getInstance(project).get(relPath) ?: return
        val doc = PsiDocumentManager.getInstance(project).getDocument(element) ?: return

        // Metrics summary on line 0
        fileData.metricsSummary?.let { summary ->
            if (doc.lineCount > 0) {
                val start = doc.getLineStartOffset(0)
                val end = doc.getLineEndOffset(0)
                holder.newAnnotation(HighlightSeverity.INFORMATION, summary)
                    .range(TextRange(start, end))
                    .create()
            }
        }

        // Per-line warnings
        for ((line, message) in fileData.comments) {
            if (line < 0 || line >= doc.lineCount) continue
            val start = doc.getLineStartOffset(line)
            val end = doc.getLineEndOffset(line)
            holder.newAnnotation(HighlightSeverity.WARNING, message)
                .range(TextRange(start, end))
                .create()
        }
    }
}
