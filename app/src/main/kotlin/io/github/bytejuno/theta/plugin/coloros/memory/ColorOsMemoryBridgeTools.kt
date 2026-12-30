package io.github.bytejuno.theta.plugin.coloros.memory

import io.github.bytejuno.theta.plugin.coloros.ColorOsSuiteConfig
import io.github.bytejuno.thetacore.sdk.PluginContext
import io.github.bytejuno.thetacore.sdk.TerminalMode
import io.github.bytejuno.thetacore.sdk.Tool
import io.github.bytejuno.thetacore.sdk.ToolEffect
import io.github.bytejuno.thetacore.sdk.ToolEnv
import io.github.bytejuno.thetacore.sdk.ToolResult
import io.github.bytejuno.thetacore.sdk.ToolRisk
import io.github.bytejuno.thetacore.sdk.ToolSpec
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.json.JSONObject

/**
 * Host-side client invoking the ColorOS AI Memory bridge in `com.oplus.aimemory` over Root `content call`.
 * Parses `Result: Bundle[{theta_coloros_memory_json=...}]` stdout cleanly and fails closed on errors.
 */
internal class ColorOsMemoryBridgeClient(
    private val runRoot: suspend (String) -> Pair<Boolean, String>,
) {
    suspend fun query(operation: String, payload: JSONObject): Result<JsonObject> {
        if (!ColorOsMemoryQueryEngine.validRequest(operation, payload)) {
            return Result.failure(IllegalArgumentException("Invalid memory request."))
        }
        val cmd = buildContentCallCommand(operation, payload.toString())
        val (ok, stdout) = runRoot(cmd)
        if (!ok) {
            return Result.failure(IllegalStateException("Root content call to com.oplus.aimemory failed."))
        }
        val jsonText = extractResultJson(stdout)
            ?: return Result.failure(IllegalStateException("ColorOS AI Memory hook bridge did not respond. Verify com.oplus.aimemory is in LSPosed scope and enabled."))
        val parsed = runCatching { Json.parseToJsonElement(jsonText).jsonObject }.getOrElse {
            return Result.failure(IllegalStateException("Malformed JSON returned from ColorOS AI Memory bridge."))
        }
        return Result.success(parsed)
    }

    companion object {
        fun buildContentCallCommand(operation: String, payloadJson: String): String {
            val uri = ColorOsSuiteConfig.shellQuote(ColorOsSuiteConfig.AI_MEMORY_PROVIDER_URI)
            // A v1 provider would interpret a non-JSON payload as an empty filter.
            val method = ColorOsSuiteConfig.shellQuote(ColorOsSuiteConfig.AI_MEMORY_BRIDGE_ENCODED)
            val opArg = ColorOsSuiteConfig.shellQuote("${ColorOsSuiteConfig.AI_MEMORY_ARG_OP}:s:$operation")
            // Avoid passing JSON delimiters, newlines and user text through `content`'s typed extras parser.
            val encoded = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(payloadJson.toByteArray())
            val payloadArg = ColorOsSuiteConfig.shellQuote("${ColorOsSuiteConfig.AI_MEMORY_ARG_PAYLOAD}:s:b64.$encoded")
            return "content call --uri $uri --method $method --extra $opArg --extra $payloadArg"
        }

        /** Extracts the JSON value for [ColorOsSuiteConfig.AI_MEMORY_RESULT_KEY] from `content call` output. */
        fun extractResultJson(stdout: String): String? {
            val marker = "${ColorOsSuiteConfig.AI_MEMORY_RESULT_KEY}="
            val idx = stdout.indexOf(marker)
            if (idx < 0) return null
            val tail = stdout.substring(idx + marker.length).trim()
            val startBrace = tail.indexOf('{')
            if (startBrace < 0) return null
            var depth = 0
            var inString = false
            var escaped = false
            for (i in startBrace until tail.length) {
                val ch = tail[i]
                if (inString) {
                    if (escaped) {
                        escaped = false
                    } else if (ch == '\\') {
                        escaped = true
                    } else if (ch == '"') {
                        inString = false
                    }
                } else {
                    when (ch) {
                        '"' -> inString = true
                        '{' -> depth++
                        '}' -> {
                            depth--
                            if (depth == 0) return tail.substring(startBrace, i + 1)
                        }
                    }
                }
            }
            return null
        }

        private val CONTENT_RUNTIME_ENV_KEYS = listOf(
            "ANDROID_ROOT",
            "ANDROID_DATA",
            "ANDROID_STORAGE",
            "ANDROID_ART_ROOT",
            "ANDROID_I18N_ROOT",
            "ANDROID_TZDATA_ROOT",
            "BOOTCLASSPATH",
            "DEX2OATBOOTCLASSPATH",
        )

        /**
         * Whitelists only the read-only Android runtime env vars required by `/system/bin/content`
         * (`app_process` / ART). Theta's root backend runs `env -i` by default, which causes
         * `/system/bin/content` to exit 0 with empty stdout unless ART bootstrap vars are forwarded.
         */
        internal fun androidContentRuntimeEnv(
            getenv: (String) -> String? = System::getenv,
        ): Map<String, String> = buildMap {
            for (key in CONTENT_RUNTIME_ENV_KEYS) {
                val value = getenv(key)?.takeIf { it.isNotBlank() && '\u0000' !in it } ?: continue
                put(key, value)
            }
        }

        fun fromContext(ctx: PluginContext): ColorOsMemoryBridgeClient = ColorOsMemoryBridgeClient { cmd ->
            val res = ctx.terminal.exec(
                command = cmd,
                mode = TerminalMode.ROOT,
                environment = androidContentRuntimeEnv(),
                timeoutMs = 12_000L,
            )
            res.isSuccess to (if (res.stdout.isNotBlank()) res.stdout else res.stderr.ifBlank { res.error.orEmpty() })
        }
    }
}

internal class ColorOsMemorySearchTool(
    private val client: ColorOsMemoryBridgeClient,
) : Tool {
    override val id = "coloros_memory_search"
    override val spec = ToolSpec(
        name = id,
        description = "Search or list ColorOS AI Memory (闪记 / 小布记忆) notes, OCR captures, summaries, and saved places on this ColorOS device. Read-only. brief_summaries accepts no filters and returns up to five short title/summary excerpts.",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            putJsonObject("properties") {
                putJsonObject("action") {
                    put("type", "string")
                    putJsonArray("enum") {
                        add(ColorOsMemoryQueryEngine.OP_SEARCH_MEMORIES)
                        add(ColorOsMemoryQueryEngine.OP_RECENT_MEMORIES)
                        add(ColorOsMemoryQueryEngine.OP_SEARCH_PLACES)
                        add(ColorOsMemoryQueryEngine.OP_BRIEF_SUMMARIES)
                    }
                }
                putJsonObject("query") { put("type", "string"); put("maxLength", 200) }
                putJsonObject("memory_type") { put("type", "string"); put("maxLength", 64) }
                putJsonObject("limit") { put("type", "integer"); put("minimum", 1); put("maximum", 30) }
            }
            putJsonArray("required") { add("action") }
        },
        risk = ToolRisk.READ,
        idempotent = true,
        parallelSafe = true,
        timeoutMs = 15_000L,
    )

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
        val action = (args["action"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
            ?: return fail("INVALID_ARGUMENT", "action is required.")
        if (action !in setOf(
                ColorOsMemoryQueryEngine.OP_SEARCH_MEMORIES,
                ColorOsMemoryQueryEngine.OP_RECENT_MEMORIES,
                ColorOsMemoryQueryEngine.OP_SEARCH_PLACES,
                ColorOsMemoryQueryEngine.OP_BRIEF_SUMMARIES,
            )
        ) {
            return fail("INVALID_ARGUMENT", "Unsupported action '$action'.")
        }
        val payload = JSONObject(args.toString()).apply { remove("action") }
        if (!ColorOsMemoryQueryEngine.validRequest(action, payload)) return fail("INVALID_ARGUMENT", "Invalid memory filters.")
        return try {
            val result = client.query(action, payload).getOrElse { err ->
                return fail("BRIDGE_UNAVAILABLE", err.message ?: "ColorOS AI Memory unavailable.")
            }
            val ok = (result["ok"] as? JsonPrimitive)?.content == "true"
            if (!ok) {
                val errMsg = (result["error"] as? JsonPrimitive)?.content ?: "Query failed."
                return ToolResult(text = errMsg, structured = result, isError = true, effect = ToolEffect.NONE)
            }
            val count = (result["count"] as? JsonPrimitive)?.intOrNull ?: 0
            ToolResult(
                text = "Found $count ColorOS AI Memory item(s) for $action.",
                structured = result,
                isError = false,
                effect = ToolEffect.NONE,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            fail("QUERY_FAILED", "ColorOS AI Memory search failed.")
        }
    }

    private fun fail(code: String, message: String) = ToolResult(
        text = message,
        structured = buildJsonObject { put("code", code) },
        isError = true,
        effect = ToolEffect.NONE,
    )
}

internal class ColorOsMemoryGetTool(
    private val client: ColorOsMemoryBridgeClient,
) : Tool {
    override val id = "coloros_memory_get"
    override val spec = ToolSpec(
        name = id,
        description = "Read the full details and related OCR text, notes, and addresses of a specific ColorOS AI Memory (闪记 / 小布记忆) entry by memory_id.",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            putJsonObject("properties") {
                putJsonObject("memory_id") { put("type", "string"); put("minLength", 1); put("maxLength", 128) }
            }
            putJsonArray("required") { add("memory_id") }
        },
        risk = ToolRisk.READ,
        idempotent = true,
        parallelSafe = true,
        timeoutMs = 15_000L,
    )

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
        val memoryId = (args["memory_id"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
            ?.takeIf { it.length in 1..128 && '\u0000' !in it && args.size == 1 }
            ?: return ToolResult(
                text = "memory_id is required.",
                structured = buildJsonObject { put("code", "INVALID_ARGUMENT") },
                isError = true,
                effect = ToolEffect.NONE,
            )
        return try {
            val result = client.query(ColorOsMemoryQueryEngine.OP_GET_MEMORY, JSONObject().put("memory_id", memoryId))
                .getOrElse { err ->
                    return ToolResult(
                        text = err.message ?: "ColorOS AI Memory unavailable.",
                        structured = buildJsonObject { put("code", "BRIDGE_UNAVAILABLE") },
                        isError = true,
                        effect = ToolEffect.NONE,
                    )
                }
            val ok = (result["ok"] as? JsonPrimitive)?.content == "true"
            ToolResult(
                text = if (ok) "Loaded ColorOS AI Memory entry '$memoryId'." else ((result["error"] as? JsonPrimitive)?.content ?: "Entry not found."),
                structured = result,
                isError = !ok,
                effect = ToolEffect.NONE,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            ToolResult(
                text = "Failed to read ColorOS AI Memory entry.",
                structured = buildJsonObject { put("code", "QUERY_FAILED") },
                isError = true,
                effect = ToolEffect.NONE,
            )
        }
    }
}
