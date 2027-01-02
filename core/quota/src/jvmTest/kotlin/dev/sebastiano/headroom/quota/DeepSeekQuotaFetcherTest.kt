package dev.sebastiano.headroom.quota

import dev.sebastiano.headroom.model.Provider
import dev.sebastiano.headroom.model.QuotaBalance
import dev.sebastiano.headroom.model.QuotaErrorKind
import dev.sebastiano.headroom.model.QuotaResult
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class DeepSeekQuotaFetcherTest {
    private val server = MockWebServer()
    private val fetcher = DeepSeekQuotaFetcher(KtorQuotaHttpClient(), FIXED_CLOCK)

    @BeforeEach
    fun setUp() {
        server.start()
    }

    @AfterEach
    fun tearDown() {
        server.close()
    }

    private fun credentials() =
        ProviderCredentials(accessToken = "test-api-key", baseUrl = server.baseUrl())

    private suspend fun snapshot(body: String) =
        assertIs<QuotaResult.Success>(
                run {
                    server.enqueueJson(body)
                    fetcher.fetch(credentials())
                },
            )
            .snapshot

    @Test
    fun `asks for the balance with the API key`() = runTest {
        server.enqueueJson(fixture("deepseek/balance.json"))

        fetcher.fetch(credentials())

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/user/balance", request.target)
        assertEquals("Bearer test-api-key", request.headers["Authorization"])
    }

    @Test
    fun `reports the prepaid balance and no window`() = runTest {
        val snapshot = snapshot(fixture("deepseek/balance.json"))

        assertEquals(Provider.DeepSeek, snapshot.provider)
        assertEquals("API", snapshot.planLabel)
        assertEquals(QuotaBalance(12.5, "USD"), snapshot.balance)
        assertTrue(snapshot.windows.isEmpty())
    }

    @Test
    fun `shows the currency that holds money, dollars first`() = runTest {
        fun body(cny: String, usd: String) =
            """{"balance_infos":[{"currency":"CNY","total_balance":"$cny"},""" +
                """{"currency":"USD","total_balance":"$usd"}]}"""

        assertEquals(QuotaBalance(8.0, "CNY"), snapshot(body("8.00", "0.00")).balance)
        assertEquals(QuotaBalance(3.0, "USD"), snapshot(body("8.00", "3.00")).balance)
        assertEquals(QuotaBalance(0.0, "USD"), snapshot(body("0.00", "0.00")).balance)
    }

    @Test
    fun `maps a payload without a readable balance to Parse`() = runTest {
        for (body in
            listOf(
                """{"is_available":true}""",
                """{"balance_infos":[]}""",
                """{"balance_infos":[{"currency":"USD","total_balance":"lots"}]}""",
                "not-json",
            )) {
            server.enqueueJson(body)

            val failure = assertIs<QuotaResult.Failure>(fetcher.fetch(credentials()))

            assertEquals(QuotaErrorKind.Parse, failure.kind, body)
        }
    }

    @Test
    fun `maps a rejected key to Auth`() = runTest {
        server.enqueueStatus(401)

        val failure = assertIs<QuotaResult.Failure>(fetcher.fetch(credentials()))

        assertEquals(QuotaErrorKind.Auth, failure.kind)
    }
}
