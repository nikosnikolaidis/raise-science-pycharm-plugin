package eu.raisescience.plugin.editor

import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.Annotator
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile

/**
 * Warns about backslashes inside string literals in main.py.
 * Equivalent of codeEditorChecks.ts (the slash checker).
 */
class SlashAnnotator : Annotator {
    private val stringWithBackslash = Regex("([\"'])(.*?\\\\+.*?)\\1")

    override fun annotate(element: PsiElement, holder: AnnotationHolder) {
        if (element !is PsiFile) return
        if (element.name != "main.py") return

        val text = element.text
        for (match in stringWithBackslash.findAll(text)) {
            val inner = match.groups[2] ?: continue
            val range = TextRange(inner.range.first, inner.range.last + 1)
            holder.newAnnotation(
                HighlightSeverity.WARNING,
                "RAISE: Use Linux-style slashes (\"/\") for relative paths, or consider the os.path module."
            ).range(range).create()
        }
    }
}
