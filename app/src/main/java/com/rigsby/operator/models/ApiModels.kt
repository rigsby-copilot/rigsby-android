package com.rigsby.operator.models

import org.json.JSONObject

/** A failed command. Reported to the Rigsby server as `success: false` with this code and message. */
class ApiException(val code: String, override val message: String) : Exception(message)

/** What a route handler returns. */
sealed class RouteResult {
    data class Json(val data: JSONObject) : RouteResult()

    /** Binary payload (e.g. PNG) plus JSON metadata, sealed together in one response. */
    class Binary(val meta: JSONObject, val bytes: ByteArray) : RouteResult()
}

object Responses {
    fun envelope(requestId: String, data: JSONObject?, error: ApiException?): JSONObject =
        JSONObject().apply {
            put("request_id", requestId)
            put("success", error == null)
            put("data", data ?: JSONObject())
            put(
                "error",
                if (error == null) JSONObject.NULL
                else JSONObject().put("code", error.code).put("message", error.message),
            )
        }
}

fun JSONObject.requireInt(name: String): Int {
    if (!has(name)) throw ApiException("invalid_request", "Missing field '$name'")
    return try { getInt(name) } catch (e: Exception) { throw ApiException("invalid_request", "Field '$name' must be an integer") }
}

fun JSONObject.requireLong(name: String): Long {
    if (!has(name) || isNull(name)) throw ApiException("invalid_request", "Missing field '$name'")
    return try { getLong(name) } catch (e: Exception) { throw ApiException("invalid_request", "Field '$name' must be an integer") }
}

fun JSONObject.requireString(name: String): String {
    val value = optString(name, "")
    if (value.isEmpty()) throw ApiException("invalid_request", "Missing field '$name'")
    return value
}

fun JSONObject.requireObject(name: String): JSONObject =
    optJSONObject(name) ?: throw ApiException("invalid_request", "Missing object '$name'")
