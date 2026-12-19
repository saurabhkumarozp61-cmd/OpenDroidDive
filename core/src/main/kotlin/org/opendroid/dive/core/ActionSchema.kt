package org.opendroid.dive.core

import com.google.gson.*
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.StringReader

/** Strict JSON, including duplicate-member and trailing-document rejection. */
object Wire {
    fun read(raw: String): JsonObject {
        require(raw.length <= 524288)
        val r = JsonReader(StringReader(raw)).apply { strictness = Strictness.STRICT }
        return r.use {
            val result = element(it, 0)
            require(it.peek() == JsonToken.END_DOCUMENT && result.isJsonObject)
            result.asJsonObject
        }
    }

    private fun element(r: JsonReader, depth: Int): JsonElement {
        require(depth < 32)
        return when (r.peek()) {
            JsonToken.BEGIN_OBJECT -> JsonObject().apply {
                r.beginObject()
                while (r.hasNext()) {
                    val key = r.nextName()
                    require(!has(key))
                    add(key, element(r, depth + 1))
                }
                r.endObject()
            }
            JsonToken.BEGIN_ARRAY -> JsonArray().apply {
                r.beginArray()
                while (r.hasNext()) add(element(r, depth + 1))
                r.endArray()
            }
            JsonToken.NUMBER -> JsonPrimitive(r.nextString().toBigDecimal())
            JsonToken.STRING -> JsonPrimitive(r.nextString())
            JsonToken.BOOLEAN -> JsonPrimitive(r.nextBoolean())
            JsonToken.NULL -> { r.nextNull(); JsonNull.INSTANCE }
            else -> error("Bad JSON token")
        }
    }
}

/** One packaged schema is both the remote constraint and the local validator. */
object ActionSchema {
    private val definition by lazy {
        Wire.read(checkNotNull(javaClass.getResourceAsStream("/action.schema.json"))
            .bufferedReader().use { it.readText() })
    }
    fun json(): JsonObject = definition.deepCopy()

    private fun validate(value: JsonElement, spec: JsonObject) {
        if (spec.has("anyOf")) {
            val tag = value.asJsonObject["type"].asString
            val variant = spec.getAsJsonArray("anyOf").single {
                it.asJsonObject.getAsJsonObject("properties").getAsJsonObject("type")
                    .getAsJsonArray("enum")[0].asString == tag
            }
            return validate(value, variant.asJsonObject)
        }
        when (spec["type"].asString) {
            "object" -> {
                val fields = spec.getAsJsonObject("properties")
                require(value.asJsonObject.keySet() == fields.keySet())
                for ((key, field) in fields.entrySet()) validate(value.asJsonObject[key], field.asJsonObject)
            }
            "integer" -> {
                require(value.isJsonPrimitive && value.asJsonPrimitive.isNumber)
                val raw = value.asString
                require(raw.length <= 5 && raw.all { it in '0'..'9' })
                require(raw.toInt() in spec["minimum"].asInt..spec["maximum"].asInt)
            }
            "string" -> {
                require(value.isJsonPrimitive && value.asJsonPrimitive.isString)
                val s = value.asString
                require(s.isNotBlank() && s.length <= 320 && safeDisplay(s))
                if (spec.has("enum")) require(spec.getAsJsonArray("enum").contains(value))
            }
            "array" -> {
                val items = value.asJsonArray
                require(items.size() in spec["minItems"].asInt..spec["maxItems"].asInt)
                items.forEach { validate(it, spec.getAsJsonObject("items")) }
            }
            else -> error("Unsupported schema keyword")
        }
    }

    fun decode(raw: String): AgentAction {
        require(raw.length <= 8192)
        val root = Wire.read(raw)
        validate(root, definition)
        val action = root.getAsJsonObject("action")
        fun int(name: String) = action[name].asInt
        fun str(name: String) = action[name].asString
        return when (str("type")) {
            "tap" -> AgentAction.Tap(int("node"))
            "long_press" -> AgentAction.LongPress(int("node"))
            "scroll" -> AgentAction.Scroll(int("node"), str("direction") == "down")
            "type" -> AgentAction.Type(int("node"), str("text"))
            "back" -> AgentAction.Back
            "home" -> AgentAction.Home
            "highlight_rect" -> AgentAction.HighlightRect(
                Box(int("left"), int("top"), int("right"), int("bottom")), str("caption"))
            "draw_path" -> AgentAction.DrawPath(action.getAsJsonArray("points").map {
                val p = it.asJsonObject
                Point(p["x"].asInt, p["y"].asInt)
            }, str("caption"))
            "ask_confirmation" -> AgentAction.AskConfirmation(str("question"))
            "done" -> AgentAction.Done(str("message"))
            else -> error("Unknown action")
        }
    }
}

fun safeDisplay(s: String) = s.none {
    it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' || it == '\u200b'
}
