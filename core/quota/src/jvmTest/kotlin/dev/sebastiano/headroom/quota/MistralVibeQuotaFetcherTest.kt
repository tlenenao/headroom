package dev.sebastiano.headroom.quota

import dev.sebastiano.headroom.model.Provider
import dev.sebastiano.headroom.model.QuotaErrorKind
import dev.sebastiano.headroom.model.QuotaResult
import dev.sebastiano.headroom.model.WindowKind
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class MistralVibeQuotaFetcherTest {
    private val requests = mutableListOf<QuotaHttpRequest>()

    private fun fetcher(responses: MutableList<QuotaHttpResponse>) =
        MistralVibeQuotaFetcher(
            object : QuotaHttpClient {
                override suspend fun execute(request: QuotaHttpRequest): QuotaHttpResponse {
                    requests += request
                    return responses.removeAt(0)
                }
            },
            FIXED_CLOCK,
        )

    @Test
    fun `reads monthly Vibe budget and the optional weekly window`() = runTest {
        val responses =
            mutableListOf(
                QuotaHttpResponse(200, body = """{"plan_name":"Pro","vibe_payg_enabled":false}"""),
                QuotaHttpResponse(
                    200,
                    body =
                        """{"vibe_budget":{"usage_percentage":42.5,
                        "included":true,
                        "reset_at":"2027-02-01T00:00:00Z",
                        "windows":[{"name":"week",
                        "usage_percentage":71,
                        "resets_at":"2027-01-04T00:00:00Z"},{"name":"day",
                        "usage_percentage":99}]}}""",
                ),
            )

        val snapshot =
            assertIs<QuotaResult.Success>(
                    fetcher(responses)
                        .fetch(ProviderCredentials("oauth-token", accountId = "local-account")),
                )
                .snapshot

        assertEquals(Provider.MistralVibe, snapshot.provider)
        assertEquals("local-account", snapshot.accountId)
        assertEquals("Pro", snapshot.planLabel)
        assertEquals(listOf("vibe_month", "vibe_week"), snapshot.windows.map { it.id })
        assertEquals(listOf(42.5, 71.0), snapshot.windows.map { it.usedPercent })
        assertEquals(true, snapshot.windows[1].isSecondary)
        assertEquals(2, requests.size)
        assertEquals("https://api.mistral.ai/v1/billing/subscription", requests[0].url)
        assertEquals("https://api.mistral.ai/v1/billing/budget", requests[1].url)
        assertTrue(requests.all { it.headers["Authorization"] == "Bearer oauth-token" })
        assertTrue(requests.all { it.sendOnce })
    }

    @Test
    fun `shows the five hour window when Billing returns one`() = runTest {
        val responses =
            mutableListOf(
                QuotaHttpResponse(200, body = """{"plan_name":"INDIVIDUAL"}"""),
                QuotaHttpResponse(
                    200,
                    body =
                        """{"vibe_budget":{"included":true,"usage_percentage":5,
                        "windows":[{"name":"month","usage_percentage":5},
                        {"name":"5h","usage_percentage":30,
                        "resets_at":"2027-01-02T17:00:00Z"}]}}""",
                ),
            )

        val snapshot =
            assertIs<QuotaResult.Success>(
                    fetcher(responses).fetch(ProviderCredentials("key", accountId = "a")),
                )
                .snapshot

        assertEquals(listOf("vibe_month", "vibe_5h"), snapshot.windows.map { it.id })
        assertEquals(WindowKind.Session, snapshot.windows[1].kind)
        assertEquals(true, snapshot.windows[1].isSecondary)
    }

    @Test
    fun `does not invent a Vibe allowance for a plan without included usage`() = runTest {
        val responses =
            mutableListOf(
                QuotaHttpResponse(200, body = """{"plan_name":"Free"}"""),
                QuotaHttpResponse(
                    200,
                    body =
                        """{"vibe_budget":{"included":false,"usage_percentage":0,"windows":[]}}""",
                ),
            )

        val snapshot =
            assertIs<QuotaResult.Success>(
                    fetcher(responses).fetch(ProviderCredentials("token", accountId = "a")),
                )
                .snapshot

        assertEquals("Free", snapshot.planLabel)
        assertTrue(snapshot.windows.isEmpty())
    }

    @Test
    fun `retains budget data when the optional subscription lookup fails`() = runTest {
        val responses =
            mutableListOf(
                QuotaHttpResponse(500),
                QuotaHttpResponse(
                    200,
                    body =
                        """{"vibe_budget":{"included":true,"usage_percentage":10,"windows":[]}}""",
                ),
            )

        val snapshot =
            assertIs<QuotaResult.Success>(
                    fetcher(responses).fetch(ProviderCredentials("token", accountId = "a")),
                )
                .snapshot

        assertNull(snapshot.planLabel)
        assertEquals(10.0, snapshot.windows.single().usedPercent)
    }

    @Test
    fun `reports budget permission denial without fabricating a limit`() = runTest {
        val responses =
            mutableListOf(
                QuotaHttpResponse(200, body = """{"plan_name":"Team"}"""),
                QuotaHttpResponse(403),
            )

        val failure =
            assertIs<QuotaResult.Failure>(
                fetcher(responses).fetch(ProviderCredentials("token", accountId = "a")),
            )

        assertEquals(QuotaErrorKind.Access, failure.kind)
    }

    @Test
    fun `maps expired sign in and malformed budget separately`() = runTest {
        val authResponses = mutableListOf(QuotaHttpResponse(401), QuotaHttpResponse(401))
        val auth =
            assertIs<QuotaResult.Failure>(
                fetcher(authResponses).fetch(ProviderCredentials("expired", accountId = "a")),
            )
        assertEquals(QuotaErrorKind.Auth, auth.kind)

        val parseResponses =
            mutableListOf(
                QuotaHttpResponse(200, body = """{"plan_name":"Pro"}"""),
                QuotaHttpResponse(200, body = "{not-json"),
            )
        val parse =
            assertIs<QuotaResult.Failure>(
                fetcher(parseResponses).fetch(ProviderCredentials("token", accountId = "a")),
            )
        assertEquals(QuotaErrorKind.Parse, parse.kind)
    }
}
