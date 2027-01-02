package dev.sebastiano.headroom.auth

import dev.sebastiano.headroom.model.ProviderId
import java.net.HttpURLConnection
import java.net.URL
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

class McpOAuthBrowserSessionTest {
    // Real threads: the test talks to a real socket.
    @Suppress("InjectDispatcher") private val ioDispatcher = Dispatchers.IO

    @Test
    fun `loopback callback returns to app and exchanges the validated code`() = runTest {
        val tokenRequests = mutableListOf<AuthHttpRequest>()
        val http = AuthHttpClient { request ->
            when {
                request.url.endsWith("/.well-known/oauth-protected-resource/rest/computer/mcp") ->
                    AuthHttpResponse(
                        200,
                        """{"resource":"https://www.perplexity.ai/rest/computer/mcp",
                        "authorization_servers":["https://auth.example"]}""",
                    )
                request.url == "https://auth.example/.well-known/oauth-authorization-server" ->
                    AuthHttpResponse(
                        200,
                        """{"issuer":"https://auth.example",
                        "authorization_endpoint":"https://auth.example/authorize",
                        "token_endpoint":"https://auth.example/token",
                        "registration_endpoint":"https://auth.example/register",
                        "response_types_supported":["code"],
                        "code_challenge_methods_supported":["S256"]}""",
                    )
                request.url == "https://auth.example/register" ->
                    AuthHttpResponse(201, """{"client_id":"client"}""")
                request.url == "https://auth.example/token" -> {
                    tokenRequests += request
                    AuthHttpResponse(200, """{"access_token":"access","token_type":"Bearer"}""")
                }
                else -> error("Unexpected request: ${request.url}")
            }
        }
        val session =
            McpOAuthBrowserSession.start(
                client = McpOAuthClient(http, ProviderId("perplexity-computer")),
                accountId = "account",
                returnUrl = "headroom://signed-in",
            )
        try {
            assertEquals(true, session.redirectUri.startsWith("http://127.0.0.1:"))
            val result = async(ioDispatcher) { session.awaitCredential() }
            withContext(ioDispatcher) {
                val state = session.authorizeUrl.substringAfter("state=").substringBefore("&")
                val callback =
                    URL("${session.redirectUri}?code=authorization-code&state=$state")
                        .openConnection() as HttpURLConnection
                callback.instanceFollowRedirects = false
                assertEquals(302, callback.responseCode)
                callback.disconnect()
            }

            assertEquals("access", result.await().accessToken)
            assertEquals(1, tokenRequests.size)
            assertEquals(true, "code_verifier=" in tokenRequests.single().body.orEmpty())
        } finally {
            session.close()
        }
    }
}
