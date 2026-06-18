package eu.raisescience.plugin.net

import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject

/** Small JSON helpers shared across the service classes. */
object Json {
    val gson: Gson = Gson()

    fun obj(vararg pairs: Pair<String, Any?>): String {
        val o = JsonObject()
        for ((k, v) in pairs) {
            when (v) {
                null -> o.add(k, com.google.gson.JsonNull.INSTANCE)
                is Number -> o.addProperty(k, v)
                is Boolean -> o.addProperty(k, v)
                is JsonElement -> o.add(k, v)
                else -> o.addProperty(k, v.toString())
            }
        }
        return gson.toJson(o)
    }

    /** Returns successObject of a portal response, or null. */
    fun successObject(el: JsonElement): JsonObject? {
        val root = el.asJsonObject
        if (!root.has("successObject") || root.get("successObject").isJsonNull) return null
        return root.getAsJsonObject("successObject")
    }
}
