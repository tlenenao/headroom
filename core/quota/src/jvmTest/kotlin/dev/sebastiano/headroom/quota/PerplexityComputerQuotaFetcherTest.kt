package dev.sebastiano.headroom.quota

import dev.sebastiano.headroom.model.QuotaBalance
import dev.sebastiano.headroom.model.QuotaErrorKind
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class PerplexityComputerQuotaFetcherTest {
    private val requests = mutableListOf<QuotaHttpRequest>()

    private fun fetcher(responses: MutableList<QuotaHttpResponse>) =
        PerplexityComputerQuotaFetcher(
            object : QuotaHttpClient {
                override suspend fun execute(request: QuotaHttpRequest): QuotaHttpResponse {
                    requests += request
                    return responses.removeAt(0)
                }
            },
            FIXED_CLOCK,
        )

    private fun usage(payload: String) =
        """{"jsonrpc":"2.0","id":2,"result":{"content":[{"type":"text","text":${kotlinx.serialization.json.JsonPrimitive(payload)}}]}}"""

    @Test
    fun `reads official included usage and credits through the read only MCP tool`() = runTest {
        val payload =
            """{"included":{"percent_used":40,"resets_at":"2027-01-08T00:00:00Z"},"credits":{"balance":12500,"renews_at":"2027-02-01T00:00:00Z"},"seat":null}"""
        val responses =
            mutableListOf(
                QuotaHttpResponse(
                    200,
                    headers = mapOf("mcp-session-id" to "session-1"),
                    body = """{"jsonrpc":"2.0","id":1,"result":{}}""",
                ),
                QuotaHttpResponse(202),
                QuotaHttpResponse(200, body = usage(payload)),
            )

        val result =
            assertIs<ProviderQuotaResult.Success>(
                fetcher(responses)
                    .fetch(
                        ProviderCredentials(accessToken = "oauth-token", accountId = "account-a"),
                    ),
            )

        assertEquals("perplexity-computer", result.snapshot.providerId.value)
        assertEquals("account-a", result.snapshot.accountId)
        assertEquals(40.0, result.snapshot.windows.single().usedPercent)
        assertEquals(QuotaBalance(12500.0, "Computer credits"), result.snapshot.balance)
        assertEquals(3, requests.size)
        assertTrue(requests.all { it.url == "https://www.perplexity.ai/rest/computer/mcp" })
        assertTrue(requests.all { it.headers["Authorization"] == "Bearer oauth-token" })
        assertTrue(requests.all { it.sendOnce })
        assertTrue(requests[1].headers["mcp-session-id"] == "session-1")
        assertTrue(requests[2].body.orEmpty().contains(""""name":"usage_get""""))
    }

    @Test
    fun `keeps organization seat and shared pool as distinct allowances`() = runTest {
        val payload =
            """{"included":null,"credits":null,"seat":{"used":9000,"total":15000,"pool_used":3000,"pool_cap":50000,"renews_at":"2027-02-01T00:00:00Z"}}"""
        val responses =
            mutableListOf(
                QuotaHttpResponse(200, body = """{"jsonrpc":"2.0","id":1,"result":{}}"""),
                QuotaHttpResponse(202),
                QuotaHttpResponse(200, body = usage(payload)),
            )

        val snapshot =
            assertIs<ProviderQuotaResult.Success>(
                    fetcher(responses)
                        .fetch(ProviderCredentials("oauth-token", accountId = "org-member")),
                )
                .snapshot

        assertEquals(
            listOf("computer_seat", "computer_shared_pool"),
            snapshot.windows.map { it.id },
        )
        assertEquals(60.0, snapshot.windows[0].usedPercent)
        assertEquals(6.0, snapshot.windows[1].usedPercent)
        assertTrue(snapshot.windows[1].isSecondary)
    }

    @Test
    fun `maps rejected OAuth to authentication failure`() = runTest {
        val responses = mutableListOf(QuotaHttpResponse(401))
        val result =
            assertIs<ProviderQuotaResult.Failure>(
                fetcher(responses).fetch(ProviderCredentials("expired", accountId = "a")),
            )

        assertEquals(QuotaErrorKind.Auth, result.kind)
        assertEquals(1, requests.size)
    }

    @Test
    fun `does not invent a quota when response has no recognized counters`() = runTest {
        val responses =
            mutableListOf(
                QuotaHttpResponse(200, body = """{"jsonrpc":"2.0","id":1,"result":{}}"""),
                QuotaHttpResponse(202),
                QuotaHttpResponse(
                    200,
                    body = usage("""{"included":null,"credits":null,"seat":null}"""),
                ),
            )

        val result =
            assertIs<ProviderQuotaResult.Failure>(
                fetcher(responses).fetch(ProviderCredentials("oauth-token", accountId = "a")),
            )

        assertEquals(QuotaErrorKind.Parse, result.kind)
    }

    @Test
    fun `maps unavailable Computer access separately from expired sign in`() = runTest {
        val responses = mutableListOf(QuotaHttpResponse(403))
        val result =
            assertIs<ProviderQuotaResult.Failure>(
                fetcher(responses).fetch(ProviderCredentials("oauth-token", accountId = "a")),
            )

        assertEquals(QuotaErrorKind.Access, result.kind)
    }
}
