package dev.sebastiano.headroom.quota

import dev.sebastiano.headroom.model.Provider
import dev.sebastiano.headroom.model.QuotaBalance
import dev.sebastiano.headroom.model.QuotaErrorKind
import dev.sebastiano.headroom.model.QuotaResult
import dev.sebastiano.headroom.model.WindowKind
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class ManusQuotaFetcherTest {
    private val server = MockWebServer()
    // Before the fixture's refresh (2030-01-02) and period end (2030-01-11).
    private val clock =
        object : Clock {
            override fun now() = Instant.parse("2030-01-01T00:00:00Z")
        }
    private val fetcher = ManusQuotaFetcher(KtorQuotaHttpClient(), clock)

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
    fun `asks for the credits with the API key header`() = runTest {
        server.enqueueJson(fixture("manus/credits.json"))

        fetcher.fetch(credentials())

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/v2/usage.availableCredits", request.target)
        assertEquals("test-api-key", request.headers["x-manus-api-key"])
        assertNull(request.headers["Authorization"])
    }

    @Test
    fun `reports the spendable credits, the monthly quota and the refresh credits`() = runTest {
        val snapshot = snapshot(fixture("manus/credits.json"))

        assertEquals(Provider.Manus, snapshot.provider)
        assertEquals(QuotaBalance(3450.0, "credits"), snapshot.balance)
        assertEquals(listOf("monthly", "daily"), snapshot.windows.map { it.id })
        assertEquals(
            listOf(WindowKind.Monthly, WindowKind.Daily),
            snapshot.windows.map { it.kind },
        )
        assertEquals(25.0, snapshot.windows[0].usedPercent)
        assertEquals(1000.0, snapshot.windows[0].usedAmount)
        assertEquals(4000.0, snapshot.windows[0].limitAmount)
        assertEquals("credits", snapshot.windows[0].amountUnit)
        assertEquals(Instant.parse("2030-01-11T00:00:00Z"), snapshot.windows[0].resetsAt)
        assertEquals(Instant.parse("2030-01-02T00:00:00Z"), snapshot.windows[1].resetsAt)
    }

    @Test
    fun `an account without a subscription has only its balance`() = runTest {
        val snapshot =
            snapshot(
                """{"ok":true,"total_credits":120,"free_credits":120,""" +
                    """"pro_monthly_credits":0,"max_refresh_credits":0,""" +
                    """"next_refresh_time":"0","refresh_interval":"","current_period_end":"0"}""",
            )

        assertEquals(QuotaBalance(120.0, "credits"), snapshot.balance)
        assertTrue(snapshot.windows.isEmpty())
    }

    @Test
    fun `a period end that cannot be this month's reset is left out`() = runTest {
        // Past for a lapsed plan, a year away for a yearly one whose credits come monthly.
        for (end in listOf("1861920000", "1924992000")) {
            val snapshot =
                snapshot(
                    """{"ok":true,"total_credits":10,"periodic_credits":10,""" +
                        """"pro_monthly_credits":40,"current_period_end":"$end"}""",
                )

            assertNull(snapshot.windows.single().resetsAt, end)
        }
    }

    @Test
    fun `maps an error body or a missing total to Parse`() = runTest {
        for (body in
            listOf(
                """{"ok":false,"error":{"code":"x","message":"y"}}""",
                """{"ok":true}""",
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
