package dev.sebastiano.headroom.quota

import dev.sebastiano.headroom.model.ProviderId
import dev.sebastiano.headroom.model.QuotaBalance
import dev.sebastiano.headroom.model.QuotaErrorKind
import dev.sebastiano.headroom.quota.ProviderQuotaResult.Failure
import dev.sebastiano.headroom.quota.ProviderQuotaResult.Success
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.io.IOException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Reads the official Perplexity Computer allowance through its read-only MCP `usage_get` tool.
 *
 * This is deliberately separate from Perplexity Pro/Max web-chat limits and from the Perplexity API
 * billing dashboard. It reports Computer included usage, Computer credits, and organization
 * seat/pool allowances exactly as the Computer MCP server returns them.
 *
 * Authentication is an OAuth 2.1 access token for `asi:query`; API keys are not accepted by the
 * Computer MCP server. The caller owns OAuth acquisition and encrypted token storage.
 */
public class PerplexityComputerQuotaFetcher(
    private val httpClient: QuotaHttpClient,
    private val clock: Clock = Clock.System,
) : ProviderQuotaFetcher {
    override val providerId: ProviderId = PROVIDER_ID

    override suspend fun fetch(credentials: ProviderCredentials): ProviderQuotaResult =
        try {
            read(credentials)
        } catch (stopped: Stopped) {
            stopped.failure
        }

    private suspend fun read(credentials: ProviderCredentials): ProviderQuotaResult {
        val headers =
            mapOf(
                "Authorization" to bearer(credentials.accessToken),
                "Accept" to "application/json, text/event-stream",
                "Content-Type" to "application/json",
            )
        val initialized = post(headers, INITIALIZE_REQUEST, "initialization failed")
        val sessionId = initialized.headers[SESSION_HEADER]
        val sessionHeaders =
            headers +
                (PROTOCOL_HEADER to PROTOCOL_VERSION) +
                if (sessionId.isNullOrBlank()) emptyMap() else mapOf(SESSION_HEADER to sessionId)
        post(sessionHeaders, INITIALIZED_NOTIFICATION, "initialization notification failed")
        val response = post(sessionHeaders, USAGE_REQUEST, "usage request failed")

        val payload =
            parseUsageToolResult(response.body)
                ?: return Failure(
                    QuotaErrorKind.Parse,
                    "$PROVIDER_NAME returned an unreadable usage response",
                )
        val snapshot =
            payload.toSnapshot(credentials.accountId.orEmpty(), clock.now())
                ?: return Failure(
                    QuotaErrorKind.Parse,
                    "$PROVIDER_NAME returned no supported usage counters",
                )
        return Success(snapshot)
    }

    /** One step of the exchange. It throws [Stopped] when the exchange cannot go on. */
    private suspend fun post(
        headers: Map<String, String>,
        body: String,
        whenNoAnswer: String,
    ): QuotaHttpResponse {
        val response =
            try {
                httpClient.execute(
                    QuotaHttpRequest(
                        url = MCP_URL,
                        method = "POST",
                        headers = headers,
                        body = body,
                        sendOnce = true,
                    ),
                )
            } catch (_: IOException) {
                throw Stopped(Failure(QuotaErrorKind.Network, "$PROVIDER_NAME $whenNoAnswer"))
            }
        if (response.statusCode !in SUCCESS) throw Stopped(statusFailure(response.statusCode))
        return response
    }

    private class Stopped(val failure: Failure) : Exception()

    private fun statusFailure(status: Int): Failure =
        when (status) {
            HTTP_UNAUTHORIZED ->
                Failure(QuotaErrorKind.Auth, "$PROVIDER_NAME sign-in expired or was rejected")
            HTTP_FORBIDDEN ->
                Failure(QuotaErrorKind.Access, "$PROVIDER_NAME Computer access is not available")
            HTTP_TOO_MANY_REQUESTS ->
                Failure(QuotaErrorKind.RateLimited, "$PROVIDER_NAME usage endpoint is rate limited")
            else ->
                Failure(
                    QuotaErrorKind.Unknown,
                    "$PROVIDER_NAME usage request failed (HTTP $status)",
                )
        }

    private companion object {
        val SUCCESS = 200..299
        const val PROVIDER_NAME = "Perplexity Computer"
        const val MCP_URL = "https://www.perplexity.ai/rest/computer/mcp"
        const val SESSION_HEADER = "mcp-session-id"
        const val PROTOCOL_HEADER = "MCP-Protocol-Version"
        const val PROTOCOL_VERSION = "2025-03-26"
        const val INITIALIZE_REQUEST =
            """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26","capabilities":{},"clientInfo":{"name":"Headroom","version":"1.0"}}}"""
        const val INITIALIZED_NOTIFICATION =
            """{"jsonrpc":"2.0","method":"notifications/initialized"}"""
        const val USAGE_REQUEST =
            """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"usage_get","arguments":{}}}"""
        val PROVIDER_ID = ProviderId("perplexity-computer")
    }
}

private data class PerplexityComputerUsage(
    val included: JsonObject?,
    val credits: JsonObject?,
    val seat: JsonObject?,
)

private fun parseUsageToolResult(body: String): PerplexityComputerUsage? {
    val result =
        parseObject(extractMcpJson(body))
            ?.takeIf { it["error"] == null }
            ?.objectOrNull("result")
            ?.takeIf { it.booleanOrNull("isError") != true } ?: return null
    val usage = result.objectOrNull("structuredContent") ?: result.textContent()?.let(::parseObject)
    return usage?.toUsage()
}

private fun parseObject(text: String): JsonObject? = parseOrNull {
    quotaJson.parseToJsonElement(text).jsonObject
}

private fun JsonObject.textContent(): String? =
    (this["content"] as? JsonArray)?.firstNotNullOfOrNull { item ->
        (item as? JsonObject)?.nonBlankStringOrNull("text")
    }

private fun extractMcpJson(body: String): String {
    val trimmed = body.trim()
    if (trimmed.startsWith("{")) return trimmed
    return trimmed
        .lineSequence()
        .filter { it.startsWith("data:") }
        .map { it.removePrefix("data:").trim() }
        .lastOrNull { it.isNotEmpty() && it != "[DONE]" } ?: trimmed
}

private fun JsonObject.toUsage(): PerplexityComputerUsage? {
    val included = objectOrNull("included")
    val credits = objectOrNull("credits")
    val seat = objectOrNull("seat")
    if (included == null && credits == null && seat == null) return null
    return PerplexityComputerUsage(included, credits, seat)
}

private fun PerplexityComputerUsage.toSnapshot(
    accountId: String,
    fetchedAt: Instant,
): ProviderQuotaSnapshot? {
    val windows = buildList {
        included?.let { counter ->
            val percent = counter.doubleOrNull("percent_used")
            if (percent != null) {
                add(
                    quotaWindow(
                        id = "computer_included",
                        label = "Included Computer usage",
                        usedPercent = percent.coerceIn(0.0, PERCENT),
                        resetsAt =
                            counter.nonBlankStringOrNull("resets_at")?.let(::parseInstantOrNull),
                        length = null,
                    ),
                )
            }
        }
        seat?.let { counter ->
            val used = counter.doubleOrNull("used")
            val total = counter.doubleOrNull("total")?.takeIf { it > 0.0 }
            if (used != null && total != null) {
                add(
                    amountWindow(
                        id = "computer_seat",
                        label = "Computer seat",
                        used = used,
                        total = total,
                        resetsAt =
                            counter.nonBlankStringOrNull("renews_at")?.let(::parseInstantOrNull),
                        secondary = false,
                    ),
                )
            }
            val poolUsed = counter.doubleOrNull("pool_used")
            val poolCap = counter.doubleOrNull("pool_cap")?.takeIf { it > 0.0 }
            if (poolUsed != null && poolCap != null) {
                add(
                    amountWindow(
                        id = "computer_shared_pool",
                        label = "Shared Computer pool",
                        used = poolUsed,
                        total = poolCap,
                        resetsAt =
                            counter.nonBlankStringOrNull("renews_at")?.let(::parseInstantOrNull),
                        secondary = true,
                    ),
                )
            }
        }
    }
    val balance =
        credits
            ?.doubleOrNull("balance")
            ?.takeIf { it >= 0.0 }
            ?.let { QuotaBalance(it, "Computer credits") }
    if (windows.isEmpty() && balance == null) return null
    return ProviderQuotaSnapshot(
        providerId = ProviderId("perplexity-computer"),
        accountId = accountId,
        planLabel = null,
        windows = windows,
        fetchedAt = fetchedAt,
        balance = balance,
    )
}

private const val PERCENT = 100.0

private fun amountWindow(
    id: String,
    label: String,
    used: Double,
    total: Double,
    resetsAt: Instant?,
    secondary: Boolean,
) =
    quotaWindow(
            id = id,
            label = label,
            usedPercent = (used / total * PERCENT).coerceIn(0.0, PERCENT),
            resetsAt = resetsAt,
            length = null,
        )
        .copy(
            isSecondary = secondary,
            usedAmount = used,
            limitAmount = total,
            amountUnit = "credits",
        )
