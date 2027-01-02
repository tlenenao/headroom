package dev.sebastiano.headroom.quota

import dev.sebastiano.headroom.model.ProviderId
import dev.sebastiano.headroom.model.QuotaErrorKind
import dev.sebastiano.headroom.quota.ProviderQuotaResult.Failure
import dev.sebastiano.headroom.quota.ProviderQuotaResult.Success
import kotlin.time.Clock
import kotlinx.io.IOException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Reads the included Mistral Vibe Code allowance from the same first-party Billing endpoints used
 * by the official Mistral Vibe client: billing/subscription and billing/budget.
 *
 * This is the Vibe Code allowance, not Mistral Studio API spend. The month is the main allowance; a
 * week window is displayed separately when Billing returns one. Billing may deny budget reads to
 * accounts without the `see_org_inference_usage` permission, which is reported as Access rather
 * than replaced with a guessed limit.
 *
 * The caller owns Mistral account sign-in and encrypted credential storage.
 */
public class MistralVibeQuotaFetcher(
    private val httpClient: QuotaHttpClient,
    private val clock: Clock = Clock.System,
) : ProviderQuotaFetcher {
    override val providerId: ProviderId = PROVIDER_ID

    override suspend fun fetch(credentials: ProviderCredentials): ProviderQuotaResult {
        val baseUrl = resolveBaseUrl(credentials.baseUrl, DEFAULT_BASE_URL)
        val headers =
            mapOf(
                "Authorization" to bearer(credentials.accessToken),
                "Accept" to "application/json",
            )
        val subscription =
            request("$baseUrl/billing/subscription", headers)
                ?.takeIf { it.statusCode == HTTP_OK }
                ?.let { parseOrNull { quotaJson.parseToJsonElement(it.body).jsonObject } }
        val budgetResponse =
            request("$baseUrl/billing/budget", headers)
                ?: return Failure(QuotaErrorKind.Network, "$PROVIDER_NAME budget request failed")
        if (budgetResponse.statusCode != HTTP_OK) return statusFailure(budgetResponse.statusCode)
        val root =
            parseOrNull { quotaJson.parseToJsonElement(budgetResponse.body).jsonObject }
                ?: return Failure(
                    QuotaErrorKind.Parse,
                    "$PROVIDER_NAME budget response could not be parsed",
                )
        val budget = root.objectOrNull("vibe_budget")
        val windows =
            if (budget == null || !budget.hasIncludedAllowance()) {
                emptyList()
            } else {
                budget.toWindows()
                    ?: return Failure(
                        QuotaErrorKind.Parse,
                        "$PROVIDER_NAME returned an incomplete budget",
                    )
            }
        return Success(
            ProviderQuotaSnapshot(
                providerId = providerId,
                accountId = credentials.accountId.orEmpty(),
                planLabel = subscription?.nonBlankStringOrNull("plan_name"),
                windows = windows,
                fetchedAt = clock.now(),
            ),
        )
    }

    private suspend fun request(
        url: String,
        headers: Map<String, String>,
    ): QuotaHttpResponse? =
        try {
            httpClient.execute(
                QuotaHttpRequest(
                    url = url,
                    method = "GET",
                    headers = headers,
                    sendOnce = true,
                ),
            )
        } catch (_: IOException) {
            null
        }

    private fun statusFailure(status: Int): Failure =
        when (status) {
            HTTP_UNAUTHORIZED ->
                Failure(QuotaErrorKind.Auth, "$PROVIDER_NAME sign-in expired or was rejected")
            HTTP_FORBIDDEN ->
                Failure(
                    QuotaErrorKind.Access,
                    "$PROVIDER_NAME budget is unavailable for this account (HTTP 403; " +
                        "billing usage permission may be required)",
                )
            HTTP_TOO_MANY_REQUESTS ->
                Failure(
                    QuotaErrorKind.RateLimited,
                    "$PROVIDER_NAME billing endpoint is rate limited",
                )
            else ->
                Failure(
                    QuotaErrorKind.Unknown,
                    "$PROVIDER_NAME budget request failed (HTTP $status)",
                )
        }

    private companion object {
        const val PROVIDER_NAME = "Mistral Vibe"
        const val DEFAULT_BASE_URL = "https://api.mistral.ai/v1"
        val PROVIDER_ID = ProviderId("mistral-vibe")
    }
}

private fun JsonObject.hasIncludedAllowance(): Boolean =
    booleanOrNull("included") ?: (doubleOrNull("initial_budget")?.let { it > 0.0 } ?: false)

private fun JsonObject.toWindows(): List<dev.sebastiano.headroom.model.QuotaWindow>? {
    val monthPercent = doubleOrNull("usage_percentage") ?: return null
    val windows = buildList {
        add(
            quotaWindow(
                id = "vibe_month",
                label = "Vibe monthly",
                usedPercent = monthPercent.coerceIn(0.0, 100.0),
                resetsAt = nonBlankStringOrNull("reset_at")?.let(::parseInstantOrNull),
                length = THIRTY_DAYS,
            ),
        )
        (this@toWindows["windows"] as? JsonArray)?.forEach { element ->
            val window = element as? JsonObject ?: return@forEach
            if (window.nonBlankStringOrNull("name") != "week") return@forEach
            val percent = window.doubleOrNull("usage_percentage") ?: return@forEach
            add(
                quotaWindow(
                        id = "vibe_week",
                        label = "Vibe weekly",
                        usedPercent = percent.coerceIn(0.0, 100.0),
                        resetsAt =
                            window.nonBlankStringOrNull("resets_at")?.let(::parseInstantOrNull),
                        length = ONE_WEEK,
                    )
                    .copy(isSecondary = true),
            )
        }
    }
    return windows
}
