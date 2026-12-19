package org.opendroid.dive.providers

import com.google.gson.*
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.opendroid.dive.core.*
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal fun obj(vararg entries: Pair<String, Any?>) = JsonObject().apply {
    entries.forEach { (k, v) -> when (v) {
        null -> add(k, JsonNull.INSTANCE)
        is JsonElement -> add(k, v)
        is String -> addProperty(k, v)
        is Boolean -> addProperty(k, v)
        is Number -> addProperty(k, v)
        else -> error("Unsupported wire field")
    } }
}
internal fun array(vararg elements: JsonElement) = JsonArray().apply { elements.forEach { add(it) } }

class Edge(base: String, private val token: String, client: OkHttpClient = OkHttpClient()) {
    private val root = base.trimEnd('/').toHttpUrl()
    internal val http = client.newBuilder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(14, TimeUnit.SECONDS).build()
    init {
        require(root.isHttps || root.host in setOf("127.0.0.1", "localhost", "::1"))
        require(root.username.isEmpty() && root.password.isEmpty() &&
            root.query == null && root.fragment == null && root.encodedPath == "/")
        require(token.length in 16..256 && token.all { it.code in 33..126 } && !token.startsWith("sk-"))
    }
    internal fun request(path: String) = Request.Builder().url(checkNotNull(root.resolve(path)))
        .header("Authorization", "Bearer " + token).header("Cache-Control", "no-store")

    internal suspend fun post(path: String, json: JsonObject): JsonObject {
        val req = request(path).post(json.toString().toRequestBody(
            "application/json; charset=utf-8".toMediaType())).build()
        val raw = suspendCancellableCoroutine<String> { continuation ->
            val call = http.newCall(req)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(Unavailable("Network failure"))
                }
                override fun onResponse(call: Call, response: Response) {
                    try {
                        val text = response.use {
                            if (it.code in 500..599 || it.code == 429 || it.code == 408)
                                throw Unavailable("Temporary HTTP " + it.code)
                            check(it.isSuccessful) { "Edge HTTP " + it.code }
                            val source = checkNotNull(it.body).source()
                            require(!source.request(524289)) { "Oversized response" }
                            source.readUtf8()
                        }
                        continuation.resume(text)
                    } catch (e: Exception) {
                        continuation.resumeWithException(e)
                    }
                }
            })
        }
        return Wire.read(raw)
    }
}
