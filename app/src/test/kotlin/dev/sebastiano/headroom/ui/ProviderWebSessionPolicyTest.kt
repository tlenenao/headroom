package dev.sebastiano.headroom.ui.accounts

import android.net.Uri
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ProviderWebSessionPolicyTest {
    private val policy = MUSE_WEB_SESSION_POLICY

    @Test
    fun `allows HTTPS on the provider host and its subdomains`() {
        assertTrue(policy.allows(Uri.parse("https://muse.ai")))
        assertTrue(policy.allows(Uri.parse("https://auth.muse.ai/login")))
    }

    @Test
    fun `rejects insecure ports and lookalike domains`() {
        assertFalse(policy.allows(Uri.parse("http://muse.ai")))
        assertFalse(policy.allows(Uri.parse("https://muse.ai:444")))
        assertFalse(policy.allows(Uri.parse("https://muse.ai.attacker.example")))
        assertFalse(policy.allows(Uri.parse("https://attacker-muse.ai")))
    }

    @Test
    fun `profile names are stable per account and distinct across accounts`() {
        assertEquals(policy.profileName("account-a"), policy.profileName("account-a"))
        assertNotEquals(policy.profileName("account-a"), policy.profileName("account-b"))
    }

    @Test
    fun `new sign-ins receive an isolated profile name`() {
        assertNotEquals(policy.profileName(null), policy.profileName(null))
    }
}
