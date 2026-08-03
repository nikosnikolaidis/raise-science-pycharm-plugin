package eu.raisescience.plugin.net

import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.intellij.openapi.diagnostic.Logger
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.UUID

/**
 * Minimal HTTP helper built on the JDK HttpClient (replaces axios).
 * All calls are synchronous and meant to be invoked from a background thread.
 */
object Http {
    data class Resp(val status: Int, val body: String, val bytes: ByteArray? = null) {
        val isSuccess: Boolean get() = status in 200..299
        fun json(): JsonElement = JsonParser.parseString(body)
    }

    // Behave like axios (the VS Code plugin's HTTP client): HTTP/1.1, a real
    // User-Agent and an Accept header — some portals/WAFs reject requests without them.
    private const val USER_AGENT = "RAISE-PyCharm-Plugin/0.0.1"
    private const val ACCEPT = "application/json, text/plain, */*"

    private val LOG = Logger.getInstance("eu.raisescience.Http")

    private val client: HttpClient = HttpClient.newBuilder()
        .version(HttpClient.Version.HTTP_1_1)
        .connectTimeout(Duration.ofSeconds(30))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()

    private fun <T> exec(req: HttpRequest, handler: HttpResponse.BodyHandler<T>): HttpResponse<T> {
        return try {
            val r = client.send(req, handler)
            if (r.statusCode() !in 200..299) {
                LOG.warn("RAISE HTTP ${r.statusCode()} ${req.method()} ${req.uri()}")
            } else {
                LOG.info("RAISE HTTP ${r.statusCode()} ${req.method()} ${req.uri()}")
            }
            r
        } catch (e: Exception) {
            LOG.warn("RAISE HTTP failed ${req.method()} ${req.uri()}: ${e.message}", e)
            throw e
        }
    }

    private fun base(url: String, token: String?): HttpRequest.Builder {
        val b = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(120))
            .header("User-Agent", USER_AGENT)
            .header("Accept", ACCEPT)
        if (!token.isNullOrEmpty()) b.header("Authorization", "Bearer $token")
        return b
    }

    fun get(url: String, token: String? = null): Resp {
        val req = base(url, token)
            .header("Content-Type", "application/json")
            .GET().build()
        val r = exec(req, HttpResponse.BodyHandlers.ofString())
        return Resp(r.statusCode(), r.body())
    }

    /** GET that returns raw bytes (used for dataset sample download). */
    fun getBytes(url: String, token: String? = null): Resp {
        val req = base(url, token)
            .header("Content-Type", "application/json")
            .GET().build()
        val r = exec(req, HttpResponse.BodyHandlers.ofByteArray())
        return Resp(r.statusCode(), "", r.body())
    }

    fun postJson(url: String, jsonBody: String, token: String? = null): Resp {
        val req = base(url, token)
            .header("Content-Type", "application/json")
            .header("accept", "*/*")
            .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8))
            .build()
        val r = exec(req, HttpResponse.BodyHandlers.ofString())
        return Resp(r.statusCode(), r.body())
    }

    /** Form-urlencoded POST (used for the Keycloak token endpoint). */
    fun postForm(url: String, form: Map<String, String>): Resp {
        val body = form.entries.joinToString("&") {
            "${enc(it.key)}=${enc(it.value)}"
        }
        val req = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(60))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
            .build()
        val r = exec(req, HttpResponse.BodyHandlers.ofString())
        return Resp(r.statusCode(), r.body())
    }

    /**
     * multipart/form-data POST of a single file under the given field name.
     * Replaces the FormData upload used by the script service.
     */
    fun postMultipartFile(
        url: String,
        fieldName: String,
        file: Path,
        filename: String,
        contentType: String,
        token: String? = null,
    ): Resp {
        val boundary = "----RaiseBoundary" + UUID.randomUUID().toString().replace("-", "")
        val out = ByteArrayOutputStream()
        val newline = "\r\n".toByteArray(StandardCharsets.UTF_8)

        out.write(("--$boundary\r\n").toByteArray())
        out.write(
            ("Content-Disposition: form-data; name=\"$fieldName\"; filename=\"$filename\"\r\n")
                .toByteArray()
        )
        out.write(("Content-Type: $contentType\r\n\r\n").toByteArray())
        out.write(Files.readAllBytes(file))
        out.write(newline)
        out.write(("--$boundary--\r\n").toByteArray())

        val req = base(url, token)
            .header("accept", "*/*")
            .header("Content-Type", "multipart/form-data; boundary=$boundary")
            .POST(HttpRequest.BodyPublishers.ofByteArray(out.toByteArray()))
            .build()
        val r = exec(req, HttpResponse.BodyHandlers.ofString())
        return Resp(r.statusCode(), r.body())
    }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, StandardCharsets.UTF_8)
}
