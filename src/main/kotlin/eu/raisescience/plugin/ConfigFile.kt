package eu.raisescience.plugin

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File

/**
 * Reads/writes the per-project config that the VS Code plugin stored in
 * `.idea/raise-science.json`, plus the `.env` file with RAISE_DATASET_ID_LIST.
 *
 * PyCharm projects already use a `.idea` directory, so the same location is reused.
 */
object ConfigFile {
    private val gson: Gson = GsonBuilder().setPrettyPrinting().create()
    private const val CONFIG_VERSION = "0.0.8"

    const val FILE_NAME = "raise-science.json"

    /** Timestamp of the plugin's last write, so the file watcher can ignore self-writes. */
    @Volatile
    var lastWriteAt: Long = 0L
        private set

    fun configFilePath(basePath: String): String = File(File(basePath, ".idea"), FILE_NAME).path

    private fun configFile(basePath: String): File {
        val ideaDir = File(basePath, ".idea")
        if (!ideaDir.exists()) ideaDir.mkdirs()
        return File(ideaDir, FILE_NAME)
    }

    private fun readData(basePath: String): JsonObject {
        val data = JsonObject().apply {
            addProperty("v", "")
            addProperty("languageVersion", "")
            addProperty("projectId", "")
            addProperty("scriptId", "")
            add("datasetIds", JsonArray())
            addProperty("experimentId", "")
        }
        val f = configFile(basePath)
        if (f.exists()) {
            runCatching {
                val root = JsonParser.parseString(f.readText()).asJsonObject
                if (root.has("data")) {
                    val existing = root.getAsJsonObject("data")
                    for ((k, v) in existing.entrySet()) data.add(k, v)
                }
            }
        }
        return data
    }

    /** Equivalent of getJsonValue for scalar keys. */
    fun getString(basePath: String, key: String): String? {
        val data = readData(basePath)
        if (!data.has(key) || data.get(key).isJsonNull) return null
        val el = data.get(key)
        return if (el.isJsonPrimitive) el.asString.ifEmpty { null } else null
    }

    /** Equivalent of getJsonValue("datasetIds"). */
    fun getList(basePath: String, key: String): List<String> {
        val data = readData(basePath)
        if (!data.has(key) || !data.get(key).isJsonArray) return emptyList()
        return data.getAsJsonArray(key).map { it.asString }
    }

    /**
     * Mirrors createOrUpdateJsonFile: only the non-null parameters are updated.
     * When datasetIds change, the .env file is regenerated.
     */
    fun createOrUpdate(
        basePath: String,
        v: Int? = null,
        scriptId: String? = null,
        datasetIds: List<String>? = null,
        experimentId: String? = null,
        projectId: String? = null,
        languageVersion: String? = null,
    ) {
        val data = readData(basePath)
        val oldDatasetIds = if (data.get("datasetIds").isJsonArray)
            data.getAsJsonArray("datasetIds").map { it.asString } else emptyList()

        if (v != null) data.addProperty("v", v.toString())
        if (languageVersion != null) data.addProperty("languageVersion", languageVersion)
        if (projectId != null) data.addProperty("projectId", projectId)
        if (scriptId != null) data.addProperty("scriptId", scriptId)
        if (experimentId != null) data.addProperty("experimentId", experimentId)
        if (datasetIds != null) {
            val arr = JsonArray()
            datasetIds.forEach { arr.add(it) }
            data.add("datasetIds", arr)
        }

        val root = JsonObject().apply {
            addProperty("version", CONFIG_VERSION)
            add("data", data)
        }
        configFile(basePath).writeText(gson.toJson(root))
        lastWriteAt = System.currentTimeMillis()

        if (datasetIds != null && oldDatasetIds != datasetIds) {
            updateEnvFile(basePath, datasetIds)
        }
    }

    private fun updateEnvFile(basePath: String, datasetIds: List<String>) {
        val envFile = File(basePath, ".env")
        val key = "RAISE_DATASET_ID_LIST"
        val value = "[" + datasetIds.joinToString(",") { "\"$it\"" } + "]"
        val newLine = "$key=$value"

        val lines = if (envFile.exists())
            envFile.readText().split("\n").filterNot { it.startsWith("$key=") }.toMutableList()
        else mutableListOf()
        lines.add(newLine)
        envFile.writeText(lines.joinToString("\n"))
    }
}
