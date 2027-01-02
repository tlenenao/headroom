package dev.sebastiano.headroom.quota

import dev.sebastiano.headroom.model.QuotaBalance
import dev.sebastiano.headroom.model.QuotaErrorKind
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import org.junit.jupiter.api.Test

/** The payloads are made up, after the shapes in Token Monitor's muse.ai fixtures (MIT). */
class MuseWebUsageReaderTest {
    private val actionId = "0123456789abcdef0123456789abcdef01234567"
    private val action =
        """createServerReference)("$actionId",t.callServer,void 0,x,"fetchSubscriptionAction")"""
    private val page = """<script src="/_next/static/chunks/app.js"></script>"""
    private val requests = mutableListOf<QuotaHttpRequest>()

    private fun subscription(topup: String = """"topupBalance":60000000,"topupTotal":80000000""") =
        listOf(
                """0:{"a":"x"}""",
                """1:{"success":true,"subscription":{"tier":{"name":"Maximum"},""" +
                    """"usage":{"percentUsed":3,"resetsAt":1797471379},$topup}}""",
            )
            .joinToString("\n")

    private fun reader(respond: (QuotaHttpRequest) -> QuotaHttpResponse) =
        MuseWebUsageReader(
            object : QuotaHttpClient {
                override suspend fun execute(request: QuotaHttpRequest): QuotaHttpResponse {
                    requests += request
                    return respond(request)
                }
            },
            FIXED_CLOCK,
        )

    private fun site(scripts: Map<String, String>, reply: String = subscription()) =
        reader { request ->
            val path = request.url.removePrefix("https://muse.ai")
            val body =
                when {
                    request.method == "POST" -> reply
                    path == "/" -> page
                    else -> scripts[path].orEmpty()
                }
            QuotaHttpResponse(200, body = body)
        }

    @Test
    fun `reads the weekly window and the top-up as separate counters`() = runTest {
        val reader = site(mapOf("/_next/static/chunks/app.js" to action))

        val usage = assertIs<MuseWebResult.Success>(reader.read("Cookie: a=1;b=2")).usage

        assertEquals("Maximum", usage.planLabel)
        assertEquals(3.0, usage.weekly.usedPercent)
        assertEquals(Instant.fromEpochSeconds(1_797_471_379), usage.weekly.resetsAt)
        assertEquals(QuotaBalance(60.0, "USD"), usage.extraBalance)
        val post = requests.single { it.method == "POST" }
        assertEquals(actionId, post.headers["Next-Action"])
        assertEquals("a=1; b=2", post.headers["Cookie"])
    }

    @Test
    fun `follows the lazy settings module and keeps the Cookie off scripts`() = runTest {
        val reader =
            site(
                mapOf(
                    "/_next/static/chunks/app.js" to
                        "e.A(42).then(({preloadSettingsData:e})=>e())" +
                            "},42,s=>{s.v(t=>Promise.all([\"static/chunks/settings.js\"]",
                    "/_next/static/chunks/settings.js" to action,
                ),
            )

        assertIs<MuseWebResult.Success>(reader.read("a=1"))

        val scripts = requests.filter { it.url.endsWith(".js") }
        assertEquals(2, scripts.size)
        assertTrue(scripts.none { "Cookie" in it.headers })
        assertTrue(requests.filter { "Cookie" in it.headers }.all { it.sendOnce })
    }

    @Test
    fun `an account without a top-up has no extra balance`() {
        val body = subscription(""""topupBalance":null,"topupTotal":null""")

        assertNull(parseMuseWebUsage(body, FIXED_CLOCK.now())?.extraBalance)
    }

    @Test
    fun `a changed payload is a parse failure`() = runTest {
        val reader = site(mapOf("/_next/static/chunks/app.js" to action), reply = "1:{}\n")

        val result = assertIs<MuseWebResult.Failed>(reader.read("a=1"))

        assertEquals(QuotaErrorKind.Parse, result.failure.kind)
    }

    @Test
    fun `the logged-out page is an expired session`() = runTest {
        val reader = reader {
            QuotaHttpResponse(200, headers = mapOf("x-matched-path" to "/oidc/logged-out"))
        }

        val result = assertIs<MuseWebResult.Failed>(reader.read("a=1"))

        assertEquals(QuotaErrorKind.Auth, result.failure.kind)
    }

    @Test
    fun `a value that is not a Cookie header is never sent`() = runTest {
        val reader = site(emptyMap())

        val result = assertIs<MuseWebResult.Failed>(reader.read("a=1\r\nX-Injected: 1"))

        assertEquals(QuotaErrorKind.Auth, result.failure.kind)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `a transport error is a network failure`() = runTest {
        val reader = reader { throw IOException("offline") }

        val result = assertIs<MuseWebResult.Failed>(reader.read("a=1"))

        assertEquals(QuotaErrorKind.Network, result.failure.kind)
    }
}
