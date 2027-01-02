package dev.sebastiano.headroom.data.account

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import dev.sebastiano.headroom.auth.ExternalCredentialCodec
import dev.sebastiano.headroom.auth.ExternalCredentialStore
import dev.sebastiano.headroom.auth.ExternalStoredCredential
import dev.sebastiano.headroom.model.ProviderId
import java.io.IOException
import java.security.GeneralSecurityException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Android persistent external-credential store. Values are encrypted by the same Tink/Keystore
 * cipher as built-in sign-ins; provider and account identity are bound into AES-GCM associated
 * data.
 */
public class EncryptedExternalCredentialStore(
    context: Context,
    private val cipher: CredentialCipher,
    private val prefs: SharedPreferences = context.getSharedPreferences(FILE, Context.MODE_PRIVATE),
) : ExternalCredentialStore {
    private val mutex = Mutex()

    override suspend fun load(
        providerId: ProviderId,
        accountId: String,
    ): ExternalStoredCredential? = mutex.withLock {
        read(key(providerId, accountId))
    }

    override suspend fun save(
        credential: ExternalStoredCredential,
        expectedRevision: Long?,
    ): ExternalStoredCredential? = mutex.withLock {
        val key = key(credential.providerId, credential.accountId)
        if (read(key)?.revision != expectedRevision) return@withLock null
        val next = (prefs.getLong(revisionKey(key), 0L) + 1L)
        val saved = credential.copy(revision = next)
        val encrypted =
            try {
                cipher.encrypt(
                    ExternalCredentialCodec.encode(saved).toByteArray(Charsets.UTF_8),
                    key.toByteArray(Charsets.UTF_8),
                )
            } catch (e: GeneralSecurityException) {
                throw IOException("Could not encrypt the external credential", e)
            }
        val committed =
            prefs
                .edit()
                .putString(key, Base64.encodeToString(encrypted, Base64.NO_WRAP))
                .putLong(revisionKey(key), next)
                .commit()
        if (!committed) throw IOException("Could not persist the external credential")
        saved
    }

    // The KTX edit drops what commit() returns, and a failed delete must be reported.
    @SuppressLint("UseKtx")
    override suspend fun delete(
        providerId: ProviderId,
        accountId: String,
        expectedRevision: Long,
    ): Boolean = mutex.withLock {
        val key = key(providerId, accountId)
        // The encrypted payload may be unreadable (for example after corruption or a
        // key invalidation). The separately persisted revision still provides the CAS
        // guard, so an explicit delete can remove that payload without weakening concurrency.
        if (!prefs.contains(key)) return@withLock false
        if (prefs.getLong(revisionKey(key), 0L) != expectedRevision) return@withLock false
        if (!prefs.edit().remove(key).commit()) {
            throw IOException("Could not delete the external credential")
        }
        true
    }

    @SuppressLint("UseKtx")
    override suspend fun deleteIfPresent(providerId: ProviderId, accountId: String): Boolean =
        mutex.withLock {
            val key = key(providerId, accountId)
            if (!prefs.contains(key)) return@withLock false
            // Account removal is an explicit, identity-scoped operation. It can purge an
            // unreadable payload because no credential contents are needed to identify it.
            // Keep the revision counter so a later re-add never reuses an old revision.
            if (!prefs.edit().remove(key).commit()) {
                throw IOException("Could not delete the external credential")
            }
            true
        }

    private fun read(key: String): ExternalStoredCredential? {
        val stored = prefs.getString(key, null) ?: return null
        val plain =
            try {
                cipher.decrypt(
                    Base64.decode(stored, Base64.NO_WRAP),
                    key.toByteArray(Charsets.UTF_8),
                )
            } catch (_: GeneralSecurityException) {
                return null
            }
        return runCatching { ExternalCredentialCodec.decode(String(plain, Charsets.UTF_8)) }
            .getOrNull()
    }

    private fun key(providerId: ProviderId, accountId: String): String {
        val encodedAccount =
            Base64.encodeToString(
                accountId.toByteArray(Charsets.UTF_8),
                Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
            )
        return "external:${providerId.value}:$encodedAccount"
    }

    private fun revisionKey(key: String): String = "revision:$key"

    public companion object {
        public const val FILE: String = "external_credentials"
    }
}
