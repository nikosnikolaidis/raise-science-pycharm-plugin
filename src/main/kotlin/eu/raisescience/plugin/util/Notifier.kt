package eu.raisescience.plugin.util

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import eu.raisescience.plugin.RaiseConstants

/**
 * Thin wrapper around the IntelliJ notification system, replacing the
 * vscode.window.show{Information,Warning,Error}Message calls.
 */
object Notifier {
    private fun notify(project: Project?, content: String, type: NotificationType) {
        ApplicationManager.getApplication().invokeLater {
            NotificationGroupManager.getInstance()
                .getNotificationGroup(RaiseConstants.NOTIFICATION_GROUP)
                .createNotification(content, type)
                .notify(project)
        }
    }

    fun info(project: Project?, content: String) = notify(project, content, NotificationType.INFORMATION)
    fun warn(project: Project?, content: String) = notify(project, content, NotificationType.WARNING)
    fun error(project: Project?, content: String) = notify(project, content, NotificationType.ERROR)
}
