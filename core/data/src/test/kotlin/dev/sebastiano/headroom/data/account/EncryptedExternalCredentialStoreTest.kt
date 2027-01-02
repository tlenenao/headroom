package dev.sebastiano.headroom.data.account

import android.content.Context
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import dev.sebastiano.headroom.auth.ExternalStoredCredential
import dev.sebastiano.headroom.model.ProviderId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class EncryptedExternalCredentialStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private object XorCipher : CredentialCipher {
        override fun encrypt(plain: ByteArray, associatedData: ByteArray) =
            plain.map { (it.toInt() xor 0x5a).toByte() }.toByteArray()

        override fun decrypt(encrypted: ByteArray, associatedData: ByteArray) =
            encrypt(encrypted, associatedData)
    }

    private fun credential(provider: String = "custom-provider", account: String = "account") =
        ExternalStoredCredential(
            ProviderId(provider),
            account,
            "external-access",
            "external-refresh",
        )

    @Test
    fun `persists encrypted credentials and isolates provider account pairs`() = runTest {
        val prefs = context.getSharedPreferences("external_store_test", Context.MODE_PRIVATE)
        val store = EncryptedExternalCredentialStore(context, XorCipher, prefs)
        val saved = store.save(credential(), expectedRevision = null)!!

        assertEquals(1L, saved.revision)
        assertEquals(saved, store.load(ProviderId("custom-provider"), "account"))
        assertNull(store.load(ProviderId("other-provider"), "account"))
        assertNull(store.load(ProviderId("custom-provider"), "other-account"))
        assertFalse(prefs.all.values.joinToString().contains("external-access"))
        assertFalse(prefs.all.values.joinToString().contains("external-refresh"))
    }

    @Test
    fun `compare and swap rejects stale updates and deletes`() = runTest {
        val store =
            EncryptedExternalCredentialStore(
                context,
                XorCipher,
                context.getSharedPreferences("external_store_cas_test", Context.MODE_PRIVATE),
            )
        val first = store.save(credential(), expectedRevision = null)!!
        assertNull(store.save(credential().copy(accessToken = "stale"), expectedRevision = null))
        val second = store.save(credential().copy(accessToken = "new"), first.revision)!!

        assertEquals(2L, second.revision)
        assertFalse(store.delete(first.providerId, first.accountId, first.revision))
        assertEquals(second, store.load(second.providerId, second.accountId))
        assertEquals(true, store.delete(second.providerId, second.accountId, second.revision))
        assertNull(store.load(second.providerId, second.accountId))
    }

    @Test
    fun `deletes unreadable encrypted payload using its persisted revision`() = runTest {
        val prefs =
            context.getSharedPreferences("external_store_corrupt_test", Context.MODE_PRIVATE)
        val store = EncryptedExternalCredentialStore(context, XorCipher, prefs)
        val saved = store.save(credential(), expectedRevision = null)!!
        val credentialKey = prefs.all.keys.single { it.startsWith("external:") }

        // Simulate ciphertext corruption while retaining the independent CAS revision.
        prefs.edit { putString(credentialKey, "not-valid-ciphertext") }
        assertNull(store.load(saved.providerId, saved.accountId))
        assertFalse(store.delete(saved.providerId, saved.accountId, saved.revision + 1L))
        assertEquals("not-valid-ciphertext", prefs.getString(credentialKey, null))

        assertEquals(true, store.delete(saved.providerId, saved.accountId, saved.revision))
        assertFalse(prefs.contains(credentialKey))
        assertFalse(store.delete(saved.providerId, saved.accountId, saved.revision))
    }

    @Test
    fun `delete if present purges unreadable payload and preserves revision counter`() = runTest {
        val prefs = context.getSharedPreferences("external_store_purge_test", Context.MODE_PRIVATE)
        val store = EncryptedExternalCredentialStore(context, XorCipher, prefs)
        val saved = store.save(credential(), expectedRevision = null)!!
        val credentialKey = prefs.all.keys.single { it.startsWith("external:") }
        val revisionKey = prefs.all.keys.single { it.startsWith("revision:external:") }

        prefs.edit { putString(credentialKey, "corrupt") }
        assertNull(store.load(saved.providerId, saved.accountId))

        assertEquals(true, store.deleteIfPresent(saved.providerId, saved.accountId))
        assertFalse(prefs.contains(credentialKey))
        assertEquals(saved.revision, prefs.getLong(revisionKey, 0L))
        assertEquals(false, store.deleteIfPresent(saved.providerId, saved.accountId))
        assertEquals(2L, store.save(credential(), expectedRevision = null)!!.revision)
    }

    @Test
    fun `revision keeps increasing after deletion`() = runTest {
        val store =
            EncryptedExternalCredentialStore(
                context,
                XorCipher,
                context.getSharedPreferences("external_store_revision_test", Context.MODE_PRIVATE),
            )
        val first = store.save(credential(), expectedRevision = null)!!
        assertEquals(true, store.delete(first.providerId, first.accountId, first.revision))
        assertEquals(2L, store.save(credential(), expectedRevision = null)!!.revision)
    }
}
