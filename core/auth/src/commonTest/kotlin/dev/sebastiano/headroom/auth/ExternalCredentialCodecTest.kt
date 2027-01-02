package dev.sebastiano.headroom.auth

import dev.sebastiano.headroom.model.ProviderId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Instant

class ExternalCredentialCodecTest {
    @Test
    fun `round trips all fields and ignores future fields`() {
        val credential =
            ExternalStoredCredential(
                providerId = ProviderId("custom-provider"),
                accountId = "account/1",
                accessToken = "access-secret",
                refreshToken = "refresh-secret",
                expiresAt = Instant.fromEpochMilliseconds(1_800_000_000_000),
                providerAccountId = "remote-account",
                idToken = "identity-secret",
                baseUrl = "https://api.example.test",
                oauthClientId = "registered-client",
                oauthTokenEndpoint = "https://auth.example.test/token",
                revision = 7,
            )
        val encoded = ExternalCredentialCodec.encode(credential)
        assertEquals(credential, ExternalCredentialCodec.decode(encoded))
        assertEquals(
            credential,
            ExternalCredentialCodec.decode(encoded.dropLast(1) + ",\"futureField\":true}"),
        )
    }

    @Test
    fun `rejects invalid provider identifiers`() {
        assertFailsWith<AuthException.InvalidResponse> {
            ExternalCredentialCodec.decode(
                """{"providerId":"Bad Provider","accountId":"a","accessToken":"x"}""",
            )
        }
    }

    @Test
    fun `encoded credential does not change redacted diagnostic output`() {
        val credential = ExternalStoredCredential(ProviderId("custom"), "a", "secret")
        kotlin.test.assertFalse(credential.toString().contains("secret"))
    }
}
