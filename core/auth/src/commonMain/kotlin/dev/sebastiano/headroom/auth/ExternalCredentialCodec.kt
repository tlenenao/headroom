package dev.sebastiano.headroom.auth

import dev.sebastiano.headroom.model.ProviderId
import kotlin.time.Instant
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * JSON codec for external credentials; callers must encrypt the returned text before persistence.
 */
public object ExternalCredentialCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    public fun encode(credential: ExternalStoredCredential): String =
        json.encodeToString<Surrogate>(
            Surrogate(
                providerId = credential.providerId.value,
                accountId = credential.accountId,
                accessToken = credential.accessToken,
                refreshToken = credential.refreshToken,
                expiresAtMillis = credential.expiresAt?.toEpochMilliseconds(),
                providerAccountId = credential.providerAccountId,
                idToken = credential.idToken,
                baseUrl = credential.baseUrl,
                oauthClientId = credential.oauthClientId,
                oauthTokenEndpoint = credential.oauthTokenEndpoint,
                revision = credential.revision,
            ),
        )

    /** @throws AuthException.InvalidResponse when the persisted record is malformed. */
    public fun decode(text: String): ExternalStoredCredential {
        val value =
            try {
                json.decodeFromString<Surrogate>(text)
            } catch (e: SerializationException) {
                throw AuthException.InvalidResponse("Saved external credential is unreadable", e)
            } catch (e: IllegalArgumentException) {
                throw AuthException.InvalidResponse("Saved external credential is unreadable", e)
            }
        val providerId =
            ProviderId.parseOrNull(value.providerId)
                ?: throw AuthException.InvalidResponse(
                    "Saved external credential has an invalid provider id",
                )
        return try {
            ExternalStoredCredential(
                providerId = providerId,
                accountId = value.accountId,
                accessToken = value.accessToken,
                refreshToken = value.refreshToken,
                expiresAt = value.expiresAtMillis?.let(Instant::fromEpochMilliseconds),
                providerAccountId = value.providerAccountId,
                idToken = value.idToken,
                baseUrl = value.baseUrl,
                oauthClientId = value.oauthClientId,
                oauthTokenEndpoint = value.oauthTokenEndpoint,
                revision = value.revision,
            )
        } catch (e: IllegalArgumentException) {
            throw AuthException.InvalidResponse("Saved external credential is invalid", e)
        }
    }

    @Serializable
    private data class Surrogate(
        val providerId: String,
        val accountId: String,
        val accessToken: String,
        val refreshToken: String? = null,
        val expiresAtMillis: Long? = null,
        val providerAccountId: String? = null,
        val idToken: String? = null,
        val baseUrl: String? = null,
        val oauthClientId: String? = null,
        val oauthTokenEndpoint: String? = null,
        val revision: Long = 0,
    )
}
