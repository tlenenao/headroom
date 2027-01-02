package dev.sebastiano.headroom.auth

import dev.sebastiano.headroom.model.ProviderId
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * OAuth 2.1 public-client flow for a protected MCP resource.
 *
 * The caller supplies an exact loopback redirect URI allocated by its platform listener. This class
 * performs standards-based discovery, dynamic client registration, authorize URL creation, and code
 * exchange; it never opens a browser or chooses a redirect URI itself.
 */
public class McpOAuthClient(
    private val http: AuthHttpClient,
    private val providerId: ProviderId,
    private val resource: String = DEFAULT_RESOURCE,
    private val requiredScope: String = DEFAULT_SCOPE,
    private val random: Random = secureRandom(),
    private val now: () -> kotlin.time.Instant = { Clock.System.now() },
) {
    /** Discovers the protected resource and registers a public OAuth client for [redirectUri]. */
    public suspend fun prepare(
        accountId: String,
        redirectUri: String,
        clientName: String = "Headroom",
    ): McpOAuthAuthorization {
        require(accountId.isNotBlank()) { "An account id is required" }
        validateLoopbackRedirect(redirectUri)
        val resourceMetadata =
            getJson(PROTECTED_RESOURCE_METADATA_URL, "Protected resource discovery").let {
                McpProtectedResourceMetadata.parse(it, resource)
            }
        if (
            resourceMetadata.scopesSupported.isNotEmpty() &&
                requiredScope !in resourceMetadata.scopesSupported
        ) {
            throw AuthException.InvalidResponse(
                "The protected resource does not advertise $requiredScope",
            )
        }

        val issuer = resourceMetadata.authorizationServers.first()
        val authorizationMetadata =
            getJson(
                    authorizationServerMetadataUrl(issuer),
                    "Authorization server discovery",
                )
                .let { McpAuthorizationServerMetadata.parse(it, issuer) }

        val registrationEndpoint =
            authorizationMetadata.registrationEndpoint
                ?: throw AuthException.InvalidResponse(
                    "The authorization server does not expose dynamic client registration",
                )
        val registration =
            http
                .postJson(
                    registrationEndpoint,
                    registrationRequest(
                        redirectUri = redirectUri,
                        clientName = clientName,
                        supportsRefreshTokens =
                            "refresh_token" in authorizationMetadata.grantTypesSupported,
                    ),
                )
                .successJson("OAuth client registration")
        val clientId = registration.requireString("client_id", "OAuth client registration")
        val registeredRedirects = registration.stringArray("redirect_uris")
        if (registeredRedirects.isNotEmpty() && redirectUri !in registeredRedirects) {
            throw AuthException.InvalidResponse(
                "The authorization server registered a different redirect URI",
            )
        }
        val authMethod = registration.string("token_endpoint_auth_method")
        if (authMethod != null && authMethod != "none") {
            throw AuthException.InvalidResponse(
                "The registered OAuth client is not a public client",
            )
        }

        val pkce = Pkce.generate(random)
        val state = Pkce.randomState(random)
        val authorizeUrl =
            urlWithQuery(
                authorizationMetadata.authorizationEndpoint,
                listOf(
                    "response_type" to "code",
                    "client_id" to clientId,
                    "redirect_uri" to redirectUri,
                    "scope" to requiredScope,
                    "state" to state,
                    "code_challenge" to pkce.challenge,
                    "code_challenge_method" to "S256",
                    "resource" to resource,
                ),
            )
        return McpOAuthAuthorization(
            http = http,
            providerId = providerId,
            accountId = accountId,
            resource = resource,
            tokenEndpoint = authorizationMetadata.tokenEndpoint,
            clientId = clientId,
            redirectUri = redirectUri,
            state = state,
            pkce = pkce,
            authorizeUrl = authorizeUrl,
            now = now,
        )
    }

    private suspend fun getJson(url: String, context: String): String {
        val response = http.execute(AuthHttpRequest("GET", url, mapOf("Accept" to JSON)))
        return response.successJson(context).toString()
    }

    private fun registrationRequest(
        redirectUri: String,
        clientName: String,
        supportsRefreshTokens: Boolean,
    ): String {
        val grants = buildList {
            add(JsonPrimitive("authorization_code"))
            if (supportsRefreshTokens) add(JsonPrimitive("refresh_token"))
        }
        return JsonObject(
                linkedMapOf(
                    "client_name" to JsonPrimitive(clientName),
                    "redirect_uris" to
                        kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive(redirectUri))),
                    "grant_types" to kotlinx.serialization.json.JsonArray(grants),
                    "response_types" to
                        kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive("code"))),
                    "token_endpoint_auth_method" to JsonPrimitive("none"),
                    "scope" to JsonPrimitive(requiredScope),
                ),
            )
            .toString()
    }

    private companion object {
        const val DEFAULT_RESOURCE = "https://www.perplexity.ai/rest/computer/mcp"
        const val DEFAULT_SCOPE = "asi:query"
        const val PROTECTED_RESOURCE_METADATA_URL =
            "https://www.perplexity.ai/.well-known/oauth-protected-resource/rest/computer/mcp"
    }
}

/** A prepared browser authorization. Keep this object until the callback has been validated. */
public class McpOAuthAuthorization
internal constructor(
    private val http: AuthHttpClient,
    private val providerId: ProviderId,
    private val accountId: String,
    private val resource: String,
    private val tokenEndpoint: String,
    private val clientId: String,
    private val redirectUri: String,
    public val state: String,
    private val pkce: Pkce,
    public val authorizeUrl: String,
    private val now: () -> kotlin.time.Instant,
) {
    /** Exchanges the callback only when its state matches this authorization transaction. */
    public suspend fun exchange(code: String, returnedState: String): ExternalStoredCredential {
        if (code.isBlank()) throw AuthException.SignInFailed("No authorization code was returned")
        if (returnedState != state) throw AuthException.SignInFailed("Invalid state parameter")
        val response =
            http
                .postForm(
                    tokenEndpoint,
                    listOf(
                        "grant_type" to "authorization_code",
                        "client_id" to clientId,
                        "code" to code,
                        "redirect_uri" to redirectUri,
                        "code_verifier" to pkce.verifier,
                        "resource" to resource,
                    ),
                )
                .successJson("OAuth token exchange")
        val accessToken = response.requireString("access_token", "OAuth token exchange")
        val tokenType = response.string("token_type")
        if (tokenType != null && !tokenType.equals("Bearer", ignoreCase = true)) {
            throw AuthException.InvalidResponse("OAuth token response is not a Bearer token")
        }
        val expiresAt = response.long("expires_in")?.takeIf { it > 0 }?.let { now() + it.seconds }
        return ExternalStoredCredential(
            providerId = providerId,
            accountId = accountId,
            accessToken = accessToken,
            refreshToken = response.string("refresh_token"),
            expiresAt = expiresAt,
            oauthClientId = clientId,
            oauthTokenEndpoint = tokenEndpoint,
        )
    }
}

/**
 * Refreshes a dynamically registered public MCP OAuth client. The client identity and token
 * endpoint are persisted with the encrypted credential because a new registration would invalidate
 * or orphan the existing refresh token.
 */
public class McpOAuthTokenRefresher(
    private val http: AuthHttpClient,
    private val resource: String = "https://www.perplexity.ai/rest/computer/mcp",
    private val now: () -> kotlin.time.Instant = { Clock.System.now() },
) : ExternalCredentialRefresher {
    override suspend fun refresh(credential: ExternalStoredCredential): ExternalStoredCredential {
        val refreshToken =
            credential.refreshToken ?: throw AuthException.SignInExpired(credential.accountId)
        val clientId =
            credential.oauthClientId
                ?: throw AuthException.InvalidResponse(
                    "Saved MCP OAuth credential has no client id",
                )
        val tokenEndpoint =
            credential.oauthTokenEndpoint
                ?: throw AuthException.InvalidResponse(
                    "Saved MCP OAuth credential has no token endpoint",
                )
        val parsed = WebUri.parseOrNull(tokenEndpoint)
        if (parsed?.scheme != "https" || parsed.host.isNullOrBlank()) {
            throw AuthException.InvalidResponse("Saved MCP OAuth token endpoint must use HTTPS")
        }
        val response =
            http
                .postForm(
                    tokenEndpoint,
                    listOf(
                        "grant_type" to "refresh_token",
                        "client_id" to clientId,
                        "refresh_token" to refreshToken,
                        "resource" to resource,
                    ),
                )
                .successJson("OAuth token refresh")
        val accessToken = response.requireString("access_token", "OAuth token refresh")
        val tokenType = response.string("token_type")
        if (tokenType != null && !tokenType.equals("Bearer", ignoreCase = true)) {
            throw AuthException.InvalidResponse("OAuth refresh response is not a Bearer token")
        }
        val expiresAt = response.long("expires_in")?.takeIf { it > 0 }?.let { now() + it.seconds }
        return credential.copy(
            accessToken = accessToken,
            refreshToken = response.string("refresh_token") ?: refreshToken,
            expiresAt = expiresAt,
        )
    }
}

private fun authorizationServerMetadataUrl(issuer: String): String {
    val parsed =
        WebUri.parseOrNull(issuer)
            ?: throw AuthException.InvalidResponse("Authorization server issuer is not a valid URL")
    if (parsed.scheme != "https" || parsed.host.isNullOrBlank()) {
        throw AuthException.InvalidResponse("Authorization server issuer must use HTTPS")
    }
    val withoutTrailingSlash = issuer.trimEnd('/')
    val path = parsed.path.trimEnd('/')
    return if (path.isEmpty()) {
        "$withoutTrailingSlash/.well-known/oauth-authorization-server"
    } else {
        val origin =
            issuer.substringBefore("://") +
                "://" +
                issuer.substringAfter("://").substringBefore('/')
        "$origin/.well-known/oauth-authorization-server$path"
    }
}

private const val MAX_PORT = 65_535

private fun validateLoopbackRedirect(value: String) {
    val parsed =
        WebUri.parseOrNull(value)
            ?: throw IllegalArgumentException("The OAuth redirect URI is invalid")
    val authority = value.substringAfter("://", "").substringBefore('/')
    require(
        parsed.scheme == "http" &&
            parsed.host in setOf("localhost", "127.0.0.1", "[::1]", "::1") &&
            parsed.port in 1..MAX_PORT &&
            parsed.path.isNotBlank() &&
            '?' !in value &&
            '#' !in value &&
            '@' !in authority,
    ) {
        "The OAuth redirect URI must be an explicit localhost loopback URL without query or fragment"
    }
}

private fun JsonObject.stringArray(key: String): List<String> =
    (this[key] as? kotlinx.serialization.json.JsonArray)
        ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        .orEmpty()
        .filter(String::isNotBlank)
