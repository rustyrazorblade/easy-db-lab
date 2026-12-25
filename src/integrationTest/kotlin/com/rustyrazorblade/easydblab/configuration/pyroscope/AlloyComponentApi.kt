package com.rustyrazorblade.easydblab.configuration.pyroscope

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * Reads a running Alloy's component API (`/api/v0/web/...`), as Alloy 1.20.0 serves it, so a test
 * can assert on what a component exports and whether it is healthy without parsing Alloy's log.
 *
 * A component's detail (`components/<id>`) carries its exports as typed values: an array export is
 * `{"type":"array","value":[...]}` and a target is `{"type":"object","value":[{"key":..,"value":{..}}]}`.
 * The list endpoints (`components`, `modules/<id>/components`) carry each component's health but no
 * exports.
 */
class AlloyComponentApi(
    private val baseUrl: String,
) {
    private companion object {
        val REQUEST_TIMEOUT: Duration = Duration.ofSeconds(10)
        const val HTTP_OK = 200
    }

    private val http: HttpClient = HttpClient.newBuilder().connectTimeout(REQUEST_TIMEOUT).build()

    /** The targets the component [componentId] exports as [export], each as its label map. */
    fun exportedTargets(
        componentId: String,
        export: String = "output",
    ): List<Map<String, String>> {
        val exports = get("components/$componentId").jsonObject.getValue("exports").jsonArray
        val value =
            exports
                .map { it.jsonObject }
                .single { it.getValue("name").jsonPrimitive.content == export }
                .getValue("value")
                .jsonObject
        return value.getValue("value").jsonArray.map { target -> labels(target) }
    }

    /** Each top-level component's health state by its local id, or a module's when [moduleId] is set. */
    fun health(moduleId: String? = null): Map<String, String> {
        val path = moduleId?.let { "modules/$it/components" } ?: "components"
        return (get(path) as JsonArray).associate { component ->
            val obj = component.jsonObject
            obj.getValue("localID").jsonPrimitive.content to
                obj
                    .getValue("health")
                    .jsonObject
                    .getValue("state")
                    .jsonPrimitive.content
        }
    }

    private fun labels(target: JsonElement): Map<String, String> =
        target.jsonObject.getValue("value").jsonArray.associate { entry ->
            val pair = entry.jsonObject
            pair.getValue("key").jsonPrimitive.content to
                pair
                    .getValue("value")
                    .jsonObject
                    .getValue("value")
                    .jsonPrimitive.content
        }

    private fun get(path: String): JsonElement {
        val request =
            HttpRequest
                .newBuilder(URI.create("$baseUrl/api/v0/web/$path"))
                .timeout(REQUEST_TIMEOUT)
                .GET()
                .build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString())
        check(response.statusCode() == HTTP_OK) { "GET $path answered ${response.statusCode()}: ${response.body()}" }
        return Json.parseToJsonElement(response.body())
    }
}

/** A target as Alloy syntax: an object literal of its labels, each value a quoted string. */
fun alloyTarget(labels: Map<String, String>): String =
    labels.entries.joinToString(", ", prefix = "{", postfix = "}") { (key, value) ->
        "\"$key\" = \"${value.replace("\\", "\\\\").replace("\"", "\\\"")}\""
    }
