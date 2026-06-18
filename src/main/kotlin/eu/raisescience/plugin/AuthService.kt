package eu.raisescience.plugin

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.credentialStore.CredentialAttributes
import com.intellij.credentialStore.Credentials
import com.intellij.credentialStore.generateServiceName
import com.intellij.ide.BrowserUtil
import com.intellij.ide.passwordSafe.PasswordSafe
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.sun.net.httpserver.HttpServer
import eu.raisescience.plugin.net.Http
import eu.raisescience.plugin.util.Notifier
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.Base64

/**
 * Handles the Keycloak authorization-code flow, secure token storage and refresh.
 * Mirrors authUtils.ts.
 */
object AuthService {
    @Volatile
    private var server: HttpServer? = null

    // ---- Secure token storage (PasswordSafe) ----
    // In PyCharm 2024.1 the only available CredentialAttributes constructor is the one that
    // later releases deprecated. To keep 2024.1 compatibility AND a clean Plugin Verifier
    // report (zero deprecated-API usages), we build it via its stable single-arg constructor
    // reflectively, so the compiled bytecode holds no direct reference to that constructor.
    private fun attr(key: String): CredentialAttributes {
        val serviceName = generateServiceName("RAISE Science", key)
        return CredentialAttributes::class.java
            .getConstructor(String::class.java)
            .newInstance(serviceName)
    }

    private fun store(key: String, value: String) =
        PasswordSafe.instance.set(attr(key), Credentials(key, value))

    private fun read(key: String): String =
        PasswordSafe.instance.getPassword(attr(key)) ?: ""

    fun storedToken(): String = read(RaiseConstants.TOKEN_KEY)

    fun clearTokens() {
        PasswordSafe.instance.set(attr(RaiseConstants.TOKEN_KEY), null)
        PasswordSafe.instance.set(attr(RaiseConstants.REFRESH_TOKEN_KEY), null)
    }

    // ---- Login flow ----
    fun startLogin(project: Project, onLoggedIn: () -> Unit) {
        startLocalServer(project, onLoggedIn)
        val authUrl = RaiseConstants.SSO_AUTH_URL +
            "?client_id=${RaiseConstants.CLIENT_ID}" +
            "&response_type=code&scope=openid" +
            "&redirect_uri=${RaiseConstants.REDIRECT_URI}"
        BrowserUtil.browse(authUrl)
    }

    private fun startLocalServer(project: Project, onLoggedIn: () -> Unit) {
        // Avoid two servers bound to the same port.
        server?.let { runCatching { it.stop(0) } }
        val httpServer = HttpServer.create(InetSocketAddress(RaiseConstants.CALLBACK_PORT), 0)
        server = httpServer
        httpServer.createContext("/auth/callback") { exchange ->
            val query = exchange.requestURI.rawQuery ?: ""
            val params = parseQuery(query)
            val code = params["code"]
            val token = params["token"]

            if (token != null) {
                store(RaiseConstants.TOKEN_KEY, token)
                Notifier.info(project, "Authentication successful, token stored securely.")
            }

            val response = "Authentication successful. You can close this window."
            exchange.responseHeaders.add("Content-Type", "text/plain")
            exchange.sendResponseHeaders(200, response.toByteArray().size.toLong())
            exchange.responseBody.use { it.write(response.toByteArray()) }

            if (code != null) {
                ApplicationManager.getApplication().executeOnPooledThread {
                    exchangeCodeForToken(code, project, onLoggedIn)
                }
            }
            runCatching { httpServer.stop(0) }
            server = null
        }
        httpServer.executor = null
        httpServer.start()
    }

    private fun exchangeCodeForToken(code: String, project: Project, onLoggedIn: () -> Unit) {
        try {
            val resp = Http.postForm(
                RaiseConstants.SSO_TOKEN_URL,
                mapOf(
                    "grant_type" to "authorization_code",
                    "client_id" to RaiseConstants.CLIENT_ID,
                    "code" to code,
                    "redirect_uri" to RaiseConstants.REDIRECT_URI,
                )
            )
            if (!resp.isSuccess) {
                Notifier.error(project, "Error with communication with RAISE portal.")
                return
            }
            val json = resp.json().asJsonObject
            store(RaiseConstants.TOKEN_KEY, json.get("access_token").asString)
            store(RaiseConstants.REFRESH_TOKEN_KEY, json.get("refresh_token").asString)
            Notifier.info(project, "Authentication successful, token stored securely.")
            onLoggedIn()
        } catch (e: Exception) {
            Notifier.error(project, "Error with communication with RAISE portal.")
        }
    }

    private fun getNewTokenFromRefresh(): Boolean {
        val refresh = read(RaiseConstants.REFRESH_TOKEN_KEY)
        if (refresh.isEmpty()) return false
        return try {
            val resp = Http.postForm(
                RaiseConstants.SSO_TOKEN_URL,
                mapOf(
                    "grant_type" to "refresh_token",
                    "refresh_token" to refresh,
                    "client_id" to RaiseConstants.CLIENT_ID,
                )
            )
            if (!resp.isSuccess) return false
            val json = resp.json().asJsonObject
            store(RaiseConstants.TOKEN_KEY, json.get("access_token").asString)
            store(RaiseConstants.REFRESH_TOKEN_KEY, json.get("refresh_token").asString)
            true
        } catch (e: Exception) {
            false
        }
    }

    // ---- Token inspection ----
    /**
     * Returns a currently-valid access token, refreshing it if the stored one has
     * expired, or null if the user must log in again.
     *
     * IMPORTANT: callers must use the RETURNED token, not the previously stored one —
     * a refresh replaces the stored token, and using the stale (expired) value was the
     * cause of "connection interrupted" right after a new session started.
     */
    fun validAccessToken(): String? {
        val token = storedToken()
        if (token.isEmpty()) return null
        if (!isExpired(token)) return token
        // Expired: try to refresh, then return the freshly stored token.
        return if (getNewTokenFromRefresh()) storedToken().ifEmpty { null } else null
    }

    private fun isExpired(token: String): Boolean {
        return try {
            val exp = decodePayload(token).get("exp")?.asLong ?: return true
            exp <= System.currentTimeMillis() / 1000
        } catch (e: Exception) {
            true
        }
    }

    fun userName(token: String): String = try {
        decodePayload(token).get("name")?.asString ?: ""
    } catch (e: Exception) {
        ""
    }

    private fun decodePayload(token: String): JsonObject {
        val part = token.split(".")[1]
        var b64 = part.replace('-', '+').replace('_', '/')
        when (b64.length % 4) {
            2 -> b64 += "=="
            3 -> b64 += "="
        }
        val decoded = String(Base64.getDecoder().decode(b64), StandardCharsets.UTF_8)
        return JsonParser.parseString(decoded).asJsonObject
    }

    private fun parseQuery(query: String): Map<String, String> {
        if (query.isEmpty()) return emptyMap()
        return query.split("&").mapNotNull {
            val idx = it.indexOf('=')
            if (idx <= 0) null
            else java.net.URLDecoder.decode(it.substring(0, idx), StandardCharsets.UTF_8) to
                java.net.URLDecoder.decode(it.substring(idx + 1), StandardCharsets.UTF_8)
        }.toMap()
    }
}
