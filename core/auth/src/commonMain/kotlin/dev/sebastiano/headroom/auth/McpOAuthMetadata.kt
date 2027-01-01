package dev.sebastiano.headroom.auth

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * Validated OAuth discovery data for a protected MCP resource.
 *
 * Discovery is deliberately separate from a provider's login UI: callers must validate the
 * resource metadata before opening a browser, then validate the selected authorization server
 * metadata before registering a public client or exchanging credentials.
 */
public data class McpProtectedResourceMetadata(
    val resource: String,
    val authorizationServers: List<String>,
    val scopesSupported: List<String>,
) {
    public companion object {
        /** Parses RFC 9728 metadata and refuses a document for a different resource. */
        public fun parse(body: String, expectedResource: String): McpProtectedResourceMetadata {
            requireHttpsUrl(expectedResource, "Expected resource")
            val json = parseJsonObject(body, "Protected resource metadata")
            val resource = json.requireString("resource", "Protected resource metadata")
            if (resource != expectedResource) {
                throw AuthException.InvalidResponse(
                    "Protected resource metadata identifies a different resource",
                )
            }
            val servers = json.stringArray("authorization_servers")
                .distinct()
                .also { values ->
                    if (values.isEmpty()) {
                        throw AuthException.InvalidResponse(
                            "Protected resource metadata has no authorization server",
                        )
                    }
                    values.forEach { requireHttpsUrl(it, "Authorization server") }
                }
            val scopes = json.stringArray("scopes_supported")
            return McpProtectedResourceMetadata(resource, servers, scopes)
        }
    }
}

/**
 * The OAuth capabilities Headroom needs from an authorization server.
 * Endpoints are accepted only over HTTPS and the server must explicitly advertise S256 PKCE.
 */
public data class McpAuthorizationServerMetadata(
    val issuer: String,
    val authorizationEndpoint: String,
    val tokenEndpoint: String,
    val registrationEndpoint: String?,
    val scopesSupported: List<String>,
    val responseTypesSupported: List<String>,
    val grantTypesSupported: List<String>,
    val tokenEndpointAuthMethodsSupported: List<String>,
    val codeChallengeMethodsSupported: List<String>,
    val clientIdMetadataDocumentSupported: Boolean,
) {
    public companion object {
        /** Parses RFC 8414 / OpenID Connect metadata for the exact discovered issuer. */
        public fun parse(body: String, expectedIssuer: String): McpAuthorizationServerMetadata {
            requireHttpsUrl(expectedIssuer, "Expected issuer")
            val json = parseJsonObject(body, "Authorization server metadata")
            val issuer = json.requireString("issuer", "Authorization server metadata")
            if (issuer != expectedIssuer) {
                throw AuthException.InvalidResponse(
                    "Authorization server metadata issuer does not match discovery",
                )
            }
            val authorizationEndpoint =
                json.requireString("authorization_endpoint", "Authorization server metadata")
            val tokenEndpoint =
                json.requireString("token_endpoint", "Authorization server metadata")
            requireHttpsUrl(authorizationEndpoint, "Authorization endpoint")
            requireHttpsUrl(tokenEndpoint, "Token endpoint")
            val registrationEndpoint = json.string("registration_endpoint")
            registrationEndpoint?.let { requireHttpsUrl(it, "Client registration endpoint") }

            val responseTypes = json.stringArray("response_types_supported")
            val grants = json.stringArray("grant_types_supported")
            val authMethods = json.stringArray("token_endpoint_auth_methods_supported")
            val challenges = json.stringArray("code_challenge_methods_supported")
            if ("code" !in responseTypes) {
                throw AuthException.InvalidResponse(
                    "Authorization server does not support the authorization code response",
                )
            }
            if ("S256" !in challenges) {
                throw AuthException.InvalidResponse(
                    "Authorization server does not explicitly support PKCE S256",
                )
            }
            if (grants.isNotEmpty() && "authorization_code" !in grants) {
                throw AuthException.InvalidResponse(
                    "Authorization server does not support the authorization code grant",
                )
            }
            if (authMethods.isNotEmpty() && "none" !in authMethods) {
                throw AuthException.InvalidResponse(
                    "Authorization server does not advertise public-client token authentication",
                )
            }
            return McpAuthorizationServerMetadata(
                issuer = issuer,
                authorizationEndpoint = authorizationEndpoint,
                tokenEndpoint = tokenEndpoint,
                registrationEndpoint = registrationEndpoint,
                scopesSupported = json.stringArray("scopes_supported"),
                responseTypesSupported = responseTypes,
                grantTypesSupported = grants,
                tokenEndpointAuthMethodsSupported = authMethods,
                codeChallengeMethodsSupported = challenges,
                clientIdMetadataDocumentSupported =
                    (json["client_id_metadata_document_supported"] as? JsonPrimitive)
                        ?.booleanOrNull == true,
            )
        }
    }
}

private fun JsonObject.stringArray(key: String): List<String> =
    (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        .orEmpty()
        .filter(String::isNotBlank)

/** Rejects non-HTTPS, hostless, credential-bearing and fragment-bearing discovery URLs. */
private fun requireHttpsUrl(value: String, label: String) {
    val parsed = WebUri.parseOrNull(value)
    val authority = value.substringAfter("://", "").substringBefore('/').substringBefore('?')
    if (
        parsed?.scheme != "https" ||
        parsed?.host.isNullOrBlank() ||
        '@' in authority ||
        '#' in value
    ) {
        throw AuthException.InvalidResponse("$label must be an absolute HTTPS URL without user info")
    }
}
