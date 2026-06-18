package eu.raisescience.plugin

/**
 * Central place for all backend endpoints and Keycloak settings.
 * Mirrors the constants defined in extension.ts of the VS Code plugin.
 */
object RaiseConstants {
    // ---- Develop environment (default) ----
//    const val API_URL_PORTAL = "https://develop.api.portal.raise-science.eu"
//    const val API_URL_SCRIPT = "https://develop.script.raise-science.eu"
//    const val API_URL_EVALUATOR = "https://develop.evaluator.raise-science.eu"

    // ---- Production environment (uncomment to use) ----
     const val API_URL_PORTAL = "https://api.portal.raise-science.eu"
     const val API_URL_SCRIPT = "https://script.raise-science.eu"
     const val API_URL_EVALUATOR = "https://evaluator.raise-science.eu"

    // ---- Keycloak / SSO ----
    const val SSO_BASE = "https://sso.raise-science.eu/realms/RAISE/protocol/openid-connect"
    const val SSO_AUTH_URL = "$SSO_BASE/auth"
    const val SSO_TOKEN_URL = "$SSO_BASE/token"
    const val CLIENT_ID = "raise-vs-plugin"
    const val CALLBACK_PORT = 3030
    const val REDIRECT_URI = "http://localhost:$CALLBACK_PORT/auth/callback"

    // ---- Token storage keys (PasswordSafe) ----
    const val TOKEN_KEY = "raise.keycloakToken"
    const val REFRESH_TOKEN_KEY = "raise.keycloakRefreshToken"

    // ---- raise_sdk used for local Docker execution ----
    const val RAISE_SDK_VERSION = "0.2.5"

    const val NOTIFICATION_GROUP = "RAISE Science"
}
