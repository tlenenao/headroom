package dev.sebastiano.headroom.shared

import dev.sebastiano.headroom.auth.ExternalCredentialCodec
import dev.sebastiano.headroom.auth.ExternalCredentialStore
import dev.sebastiano.headroom.auth.ExternalStoredCredential
import dev.sebastiano.headroom.model.ProviderId
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.io.IOException

/**
 * External credential store for platform secure-value backends such as the iOS Keychain. The
 * backend is responsible for encryption and access-control policy.
 */
public class SecureExternalCredentialStore(
    private val values: SecureValueStore,
) : ExternalCredentialStore {
    private val mutex = Mutex()

    override suspend fun load(
        providerId: ProviderId,
        accountId: String,
    ): ExternalStoredCredential? = mutex.withLock {
        read(credentialKey(providerId, accountId))
    }

    override suspend fun save(
        credential: ExternalStoredCredential,
        expectedRevision: Long?,
    ): ExternalStoredCredential? = mutex.withLock {
        val key = credentialKey(credential.providerId, credential.accountId)
        if (read(key)?.revision != expectedRevision) return@withLock null
        val revisionKey = revisionKey(key)
        val next = (values.read(revisionKey)?.toLongOrNull() ?: 0L) + 1L
        val saved = credential.copy(revision = next)
        writeOrThrow(revisionKey, next.toString())
        writeOrThrow(key, ExternalCredentialCodec.encode(saved))
        saved
    }

    override suspend fun delete(
        providerId: ProviderId,
        accountId: String,
        expectedRevision: Long,
    ): Boolean = mutex.withLock {
        val key = credentialKey(providerId, accountId)
        if (read(key)?.revision != expectedRevision) return@withLock false
        if (!values.delete(key))
            throw IOException("Could not remove the external credential from secure storage")
        true
    }

    private fun read(key: String): ExternalStoredCredential? =
        values.read(key)?.let { stored ->
            runCatching { ExternalCredentialCodec.decode(stored) }.getOrNull()
        }

    private fun writeOrThrow(key: String, value: String) {
        if (!values.write(key, value))
            throw IOException("Could not write the external credential to secure storage")
    }

    private fun credentialKey(providerId: ProviderId, accountId: String): String {
        val digits = "0123456789abcdef"
        val encoded =
            accountId.encodeToByteArray().joinToString("") { byte ->
                val value = byte.toInt() and 0xff
                "${digits[value ushr 4]}${digits[value and 0x0f]}"
            }
        return "external.${providerId.value}.$encoded"
    }

    private fun revisionKey(key: String): String = "revision.$key"
}
