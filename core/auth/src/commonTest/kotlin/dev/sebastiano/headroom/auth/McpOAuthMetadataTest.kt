package dev.sebastiano.headroom.auth

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class McpOAuthMetadataTest {
    @Test
    fun `protected resource metadata is bound to the exact resource and validates issuers`() {
        val metadata =
            McpProtectedResourceMetadata.parse(
                """{"resource":"https://www.perplexity.ai/rest/computer/mcp",
                "authorization_servers":["https://www.perplexity.ai"],
                "scopes_supported":["asi:query"]}""",
                "https://www.perplexity.ai/rest/computer/mcp",
            )

        assertEquals(listOf("https://www.perplexity.ai"), metadata.authorizationServers)
        assertEquals(listOf("asi:query"), metadata.scopesSupported)
    }

    @Test
    fun `protected resource metadata rejects mismatched resources and insecure issuers`() {
        assertFailsWith<AuthException.InvalidResponse> {
            McpProtectedResourceMetadata.parse(
                """{"resource":"https://evil.example/mcp",
                "authorization_servers":["https://auth.example"]}""",
                "https://www.perplexity.ai/rest/computer/mcp",
            )
        }
        assertFailsWith<AuthException.InvalidResponse> {
            McpProtectedResourceMetadata.parse(
                """{"resource":"https://www.perplexity.ai/rest/computer/mcp",
                "authorization_servers":["http://auth.example"]}""",
                "https://www.perplexity.ai/rest/computer/mcp",
            )
        }
    }

    @Test
    fun `authorization metadata requires issuer match HTTPS endpoints and S256`() {
        val metadata =
            McpAuthorizationServerMetadata.parse(
                """{"issuer":"https://auth.example",
                "authorization_endpoint":"https://auth.example/authorize",
                "token_endpoint":"https://auth.example/token",
                "registration_endpoint":"https://auth.example/register",
                "response_types_supported":["code"],
                "grant_types_supported":["authorization_code",
                "refresh_token"],
                "token_endpoint_auth_methods_supported":["none"],
                "code_challenge_methods_supported":["S256"],
                "client_id_metadata_document_supported":true}""",
                "https://auth.example",
            )

        assertEquals("https://auth.example/register", metadata.registrationEndpoint)
        assertEquals(true, metadata.clientIdMetadataDocumentSupported)
    }

    @Test
    fun `authorization metadata rejects issuer substitution and missing S256`() {
        assertFailsWith<AuthException.InvalidResponse> {
            McpAuthorizationServerMetadata.parse(
                """{"issuer":"https://attacker.example",
                "authorization_endpoint":"https://auth.example/authorize",
                "token_endpoint":"https://auth.example/token",
                "response_types_supported":["code"],
                "code_challenge_methods_supported":["S256"]}""",
                "https://auth.example",
            )
        }
        assertFailsWith<AuthException.InvalidResponse> {
            McpAuthorizationServerMetadata.parse(
                """{"issuer":"https://auth.example",
                "authorization_endpoint":"https://auth.example/authorize",
                "token_endpoint":"https://auth.example/token",
                "response_types_supported":["code"],
                "code_challenge_methods_supported":["plain"]}""",
                "https://auth.example",
            )
        }
    }

    @Test
    fun `authorization metadata rejects insecure token endpoints`() {
        assertFailsWith<AuthException.InvalidResponse> {
            McpAuthorizationServerMetadata.parse(
                """{"issuer":"https://auth.example",
                "authorization_endpoint":"https://auth.example/authorize",
                "token_endpoint":"http://auth.example/token",
                "response_types_supported":["code"],
                "code_challenge_methods_supported":["S256"]}""",
                "https://auth.example",
            )
        }
    }
}
