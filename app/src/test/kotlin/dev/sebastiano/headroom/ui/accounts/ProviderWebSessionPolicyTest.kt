package dev.sebastiano.headroom.ui.accounts

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ProviderWebSessionPolicyTest {
    private val policy = MUSE_WEB_SESSION_POLICY

    @Test
    fun `allows HTTPS on the provider host and its subdomains`() {
        assertTrue(policy.allows("https", "muse.ai", -1))
        assertTrue(policy.allows("https", "auth.muse.ai", 443))
    }

    @Test
    fun `rejects insecure ports and lookalike domains`() {
        assertFalse(policy.allows("http", "muse.ai", -1))
        assertFalse(policy.allows("https", "muse.ai", 444))
        assertFalse(policy.allows("https", "muse.ai.attacker.example", -1))
        assertFalse(policy.allows("https", "attacker-muse.ai", -1))
        assertFalse(policy.allows("file", "muse.ai", -1))
        assertFalse(policy.allows("https", null, -1))
    }

    @Test
    fun `profile names are stable per account and distinct across accounts`() {
        assertEquals(policy.profileName("account-a"), policy.profileName("account-a"))
        assertNotEquals(policy.profileName("account-a"), policy.profileName("account-b"))
        assertNotEquals(policy.profileName("a/b"), policy.profileName("ab"))
    }

    @Test
    fun `new sign-ins receive an isolated profile name`() {
        assertNotEquals(policy.profileName(null), policy.profileName(null))
    }
}
