package dev.sebastiano.headroom.auth

import dev.sebastiano.headroom.model.ProviderId
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.test.runTest

class McpOAuthClientTest {
    @Test
    fun `discovers registers builds PKCE authorize URL and exchanges validated callback`() =
        runTest {
            val requests = mutableListOf<AuthHttpRequest>()
            val http = AuthHttpClient { request ->
                requests += request
                when {
                    request.url.endsWith(
                        "/.well-known/oauth-protected-resource/rest/computer/mcp",
                    ) ->
                        AuthHttpResponse(
                            200,
                            """{"resource":"https://www.perplexity.ai/rest/computer/mcp",
                            "authorization_servers":["https://auth.example"],
                            "scopes_supported":["asi:query"]}""",
                        )
                    request.url == "https://auth.example/.well-known/oauth-authorization-server" ->
                        AuthHttpResponse(
                            200,
                            """{"issuer":"https://auth.example",
                            "authorization_endpoint":"https://auth.example/authorize",
                            "token_endpoint":"https://auth.example/token",
                            "registration_endpoint":"https://auth.example/register",
                            "response_types_supported":["code"],
                            "grant_types_supported":["authorization_code",
                            "refresh_token"],
                            "token_endpoint_auth_methods_supported":["none"],
                            "code_challenge_methods_supported":["S256"]}""",
                        )
                    request.url == "https://auth.example/register" ->
                        AuthHttpResponse(
                            201,
                            """{"client_id":"headroom-client",
                            "redirect_uris":["http://localhost:43210/callback"],
                            "token_endpoint_auth_method":"none"}""",
                        )
                    request.url == "https://auth.example/token" ->
                        AuthHttpResponse(
                            200,
                            """{"access_token":"access",
                            "refresh_token":"refresh",
                            "token_type":"Bearer",
                            "expires_in":3600}""",
                        )
                    else -> error("Unexpected request: ${request.url}")
                }
            }

            val client =
                McpOAuthClient(
                    http = http,
                    providerId = ProviderId("perplexity-computer"),
                    random = Random(42),
                )
            val authorization =
                client.prepare(
                    accountId = "local-account",
                    redirectUri = "http://localhost:43210/callback",
                )

            assertEquals(3, requests.size)
            val registrationBody = requests[2].body.orEmpty()
            assertEquals(true, "http://localhost:43210/callback" in registrationBody)
            assertEquals(true, """"token_endpoint_auth_method":"none"""" in registrationBody)
            assertEquals(true, "code_challenge_method=S256" in authorization.authorizeUrl)
            assertEquals(
                true,
                "resource=https%3A%2F%2Fwww.perplexity.ai%2Frest%2Fcomputer%2Fmcp" in
                    authorization.authorizeUrl,
            )

            val credential = authorization.exchange("auth-code", authorization.state)
            assertEquals("access", credential.accessToken)
            assertEquals("refresh", credential.refreshToken)
            assertEquals("local-account", credential.accountId)
            assertEquals("headroom-client", credential.oauthClientId)
            assertEquals("https://auth.example/token", credential.oauthTokenEndpoint)
            assertEquals(4, requests.size)
            assertEquals("https://auth.example/token", requests.last().url)
            assertEquals(true, "code_verifier=" in requests.last().body.orEmpty())
        }

    @Test
    fun `rejects callbacks with a different state before sending token request`() = runTest {
        var requestCount = 0
        val http = AuthHttpClient { request ->
            requestCount++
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
                else -> error("Token exchange must not be reached")
            }
        }
        val authorization =
            McpOAuthClient(http, ProviderId("perplexity-computer"))
                .prepare("account", "http://127.0.0.1:43210/callback")

        assertFailsWith<AuthException.SignInFailed> {
            authorization.exchange("code", "wrong-state")
        }
        assertEquals(3, requestCount)
    }

    @Test
    fun `rejects non loopback redirect URI before discovery`() = runTest {
        val client =
            McpOAuthClient(
                AuthHttpClient { error("Discovery must not run") },
                ProviderId("perplexity-computer"),
            )
        assertFailsWith<IllegalArgumentException> {
            client.prepare("account", "headroom://callback")
        }
    }

    @Test
    fun `refreshes a stored public client and preserves an omitted refresh token`() = runTest {
        var captured: AuthHttpRequest? = null
        val refresher =
            McpOAuthTokenRefresher(
                http =
                    AuthHttpClient { request ->
                        captured = request
                        AuthHttpResponse(
                            200,
                            """{"access_token":"rotated-access",
                            "token_type":"Bearer",
                            "expires_in":1800}""",
                        )
                    },
            )
        val original =
            ExternalStoredCredential(
                providerId = ProviderId("perplexity-computer"),
                accountId = "account-1",
                accessToken = "expired-access",
                refreshToken = "long-lived-refresh",
                oauthClientId = "registered-client",
                oauthTokenEndpoint = "https://auth.example/token",
            )

        val refreshed = refresher.refresh(original)

        assertEquals("rotated-access", refreshed.accessToken)
        assertEquals("long-lived-refresh", refreshed.refreshToken)
        assertEquals("registered-client", refreshed.oauthClientId)
        assertEquals("https://auth.example/token", refreshed.oauthTokenEndpoint)
        assertEquals("https://auth.example/token", captured?.url)
        assertEquals(
            true,
            captured?.body.orEmpty().contains("grant_type=refresh_token") &&
                captured?.body.orEmpty().contains("client_id=registered-client") &&
                captured?.body.orEmpty().contains("refresh_token=long-lived-refresh"),
        )
    }

    @Test
    fun `refuses an insecure persisted token endpoint`() = runTest {
        val refresher = McpOAuthTokenRefresher(AuthHttpClient { error("Must not send token") })
        val credential =
            ExternalStoredCredential(
                providerId = ProviderId("perplexity-computer"),
                accountId = "account-1",
                accessToken = "expired",
                refreshToken = "refresh",
                oauthClientId = "client",
                oauthTokenEndpoint = "http://auth.example/token",
            )
        assertFailsWith<AuthException.InvalidResponse> { refresher.refresh(credential) }
    }
}
