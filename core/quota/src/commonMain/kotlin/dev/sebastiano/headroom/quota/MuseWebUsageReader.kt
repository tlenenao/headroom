package dev.sebastiano.headroom.quota

import dev.sebastiano.headroom.model.QuotaBalance
import dev.sebastiano.headroom.model.QuotaErrorKind
import dev.sebastiano.headroom.model.QuotaResult
import dev.sebastiano.headroom.model.QuotaWindow
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.io.IOException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** What the consumer Muse web app (muse.ai, not Muse Code) reports for one account. */
public data class MuseWebUsage(
    val planLabel: String?,
    val weekly: QuotaWindow,
    /** The bought top-up that is left. It is a separate counter from [weekly]. */
    val extraBalance: QuotaBalance?,
    val fetchedAt: Instant,
)

public sealed interface MuseWebResult {
    public data class Success(val usage: MuseWebUsage) : MuseWebResult

    public data class Failed(val failure: QuotaResult.Failure) : MuseWebResult
}

/**
 * Reads the consumer Muse subscription with the Cookie header of a signed-in muse.ai session.
 *
 * muse.ai has no public usage API. The settings page calls a Next.js server action whose id changes
 * with each deployment, so this finds the id in the page's scripts and then calls the action. It is
 * a read, and uses no allowance. The method follows Token Monitor (MIT, Copyright (c) 2026 Javis),
 * which adapted the action discovery from CodexBar.
 *
 * The Cookie is only sent to muse.ai, on requests that follow no redirect.
 */
public class MuseWebUsageReader(
    private val httpClient: QuotaHttpClient,
    private val clock: Clock = Clock.System,
    baseUrl: String? = null,
) {
    private val origin = resolveBaseUrl(baseUrl, DEFAULT_BASE_URL)

    public suspend fun read(cookieHeader: String): MuseWebResult {
        val cookie = normalizeMuseCookie(cookieHeader) ?: return failed(QuotaErrorKind.Auth)
        return try {
            readWith(cookie)
        } catch (e: IOException) {
            MuseWebResult.Failed(networkFailure(PROVIDER_NAME, e))
        }
    }

    private suspend fun readWith(cookie: String): MuseWebResult {
        val page = send(cookie, "GET", mapOf("Accept" to "text/html"))
        failureOf(page)?.let {
            return it
        }
        val actionId = findActionId(page.body) ?: return failed(QuotaErrorKind.Parse)
        val response =
            send(
                cookie,
                "POST",
                mapOf(
                    "Accept" to "text/x-component",
                    "Content-Type" to "text/plain;charset=UTF-8",
                    "Next-Action" to actionId,
                    "Origin" to origin,
                ),
                body = """[{"includeAgreement":true}]""",
            )
        failureOf(response)?.let {
            return it
        }
        val usage = parseMuseWebUsage(response.body, clock.now())
        return usage?.let(MuseWebResult::Success) ?: failed(QuotaErrorKind.Parse)
    }

    private suspend fun send(
        cookie: String,
        method: String,
        headers: Map<String, String>,
        body: String? = null,
    ): QuotaHttpResponse =
        httpClient.execute(
            QuotaHttpRequest(
                url = "$origin/",
                method = method,
                headers = headers + ("Cookie" to cookie),
                body = body,
                sendOnce = true,
            ),
        )

    /** Null for a usable 200 response. A rejected session may also get the logged-out page. */
    private fun failureOf(response: QuotaHttpResponse): MuseWebResult.Failed? {
        val loggedOut =
            response.headers["x-matched-path"] == "/oidc/logged-out" ||
                response.headers["location"].orEmpty().startsWith(AUTH_ORIGIN)
        val challenged = response.headers["cf-mitigated"] == "challenge"
        return when {
            challenged -> failed(QuotaErrorKind.Access)
            loggedOut || response.statusCode == HTTP_UNAUTHORIZED -> failed(QuotaErrorKind.Auth)
            response.statusCode != HTTP_OK ->
                MuseWebResult.Failed(failureForStatus(PROVIDER_NAME, response.statusCode))
            else -> null
        }
    }

    /**
     * Looks for the action id in the page's chunks, then in the chunks of the lazily loaded
     * settings module. Scripts are public, so they are fetched without the Cookie.
     */
    private suspend fun findActionId(page: String): String? {
        val seen = StringBuilder()
        for (path in chunkPaths(page).take(MAX_PAGE_CHUNKS)) {
            val script = script(path)
            actionIdIn(script)?.let {
                return it
            }
            if (seen.length < MAX_SCRIPT_CHARS) seen.appendLine(script)
        }
        return settingsChunkPaths(seen.toString()).take(MAX_SETTINGS_CHUNKS).firstNotNullOfOrNull {
            actionIdIn(script(it))
        }
    }

    private suspend fun script(path: String): String =
        httpClient.fetchBodyOrNull(QuotaHttpRequest(url = "$origin$path")).orEmpty()

    private fun failed(kind: QuotaErrorKind) =
        MuseWebResult.Failed(
            QuotaResult.Failure(kind, "$PROVIDER_NAME usage fetch failed (${kind.name})"),
        )

    private companion object {
        const val PROVIDER_NAME = "Muse"
        const val DEFAULT_BASE_URL = "https://muse.ai"
        const val AUTH_ORIGIN = "https://auth.muse.ai/"
        const val MAX_PAGE_CHUNKS = 192
        const val MAX_SETTINGS_CHUNKS = 32
        const val MAX_SCRIPT_CHARS = 12 * 1024 * 1024
    }
}

private val COOKIE_PAIR = Regex("""[^\s;=,"]+=[^\s;,\\]*""")
private val CHUNK_PATH = Regex("""static/(?:immutable/)?chunks/[\w~.-]+\.js""")
private val ACTION_ID = Regex(""""([0-9a-f]{40,})",[^"]{0,200}"fetchSubscriptionAction"""")
private val SETTINGS_MODULE = Regex("""\.A\((\d+)\)\.then\(\(\{[^}]*Settings""")
private val FLIGHT_ROW = Regex("""[0-9a-f]+:(\{.*\})\s*""")
private const val MICROS_PER_UNIT = 1_000_000.0

/** A Cookie header's value in canonical form, or null when [raw] is not one. */
internal fun normalizeMuseCookie(raw: String): String? {
    val value = raw.trim()
    if (value.any { it.isISOControl() }) return null
    val withoutName =
        if (value.startsWith("cookie:", ignoreCase = true)) value.substringAfter(':') else value
    val pairs = withoutName.split(';').map { it.trim() }.filter { it.isNotEmpty() }
    return pairs.takeIf { it.isNotEmpty() && it.all(COOKIE_PAIR::matches) }?.joinToString("; ")
}

private fun chunkPaths(text: String): List<String> =
    CHUNK_PATH.findAll(text).map { "/_next/${it.value}" }.distinct().toList()

private fun actionIdIn(script: String): String? = ACTION_ID.find(script)?.groupValues?.get(1)

private fun settingsChunkPaths(scripts: String): List<String> {
    val module = SETTINGS_MODULE.find(scripts)?.groupValues?.get(1) ?: return emptyList()
    val loader =
        Regex("""[,{\[]$module,\w+=>\{\w+\.v\(\w+=>Promise\.all\(\[([^\]]*)""").find(scripts)
    return loader?.let { chunkPaths(it.groupValues[1]) }.orEmpty()
}

/** Reads the subscription row out of a React Flight response, or null when its shape changed. */
internal fun parseMuseWebUsage(body: String, fetchedAt: Instant): MuseWebUsage? {
    val subscription =
        body
            .lineSequence()
            .mapNotNull { FLIGHT_ROW.matchEntire(it)?.groupValues?.get(1) }
            .mapNotNull { row -> parseOrNull { quotaJson.parseToJsonElement(row).jsonObject } }
            .firstOrNull { it.booleanOrNull("success") == true }
            ?.objectOrNull("subscription") ?: return null
    return parseOrNull { subscription.toMuseWebUsage(fetchedAt) }
}

private fun JsonObject.toMuseWebUsage(fetchedAt: Instant): MuseWebUsage? {
    val usage = objectOrNull("usage")
    val percent = usage?.doubleOrNull("percentUsed")?.takeIf { it >= MIN_PERCENT }
    val resetsAt = usage?.longOrNull("resetsAt")?.takeIf { it > 0 }
    if (percent == null || resetsAt == null) return null
    // The top-up is in millionths of a dollar. It is not part of the weekly allowance.
    val balance = doubleOrNull("topupBalance")?.takeIf { it >= 0 }
    val total = doubleOrNull("topupTotal")?.takeIf { it > 0 }
    return MuseWebUsage(
        planLabel = objectOrNull("tier")?.nonBlankStringOrNull("name"),
        weekly =
            quotaWindow(
                id = "weekly",
                label = "Weekly",
                usedPercent = percent,
                resetsAt = epochSecondsToInstant(resetsAt),
                length = ONE_WEEK,
            ),
        extraBalance =
            if (balance != null && total != null) {
                QuotaBalance(balance / MICROS_PER_UNIT, "USD")
            } else {
                null
            },
        fetchedAt = fetchedAt,
    )
}
