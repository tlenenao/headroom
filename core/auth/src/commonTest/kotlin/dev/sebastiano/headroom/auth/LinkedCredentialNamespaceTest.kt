package dev.sebastiano.headroom.auth

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class LinkedCredentialNamespaceTest {
    @Test
    fun `canonical ids include namespace and length-delimited parent id`() {
        val zcode = LinkedCredentialNamespace("zcode")
        val cursor = LinkedCredentialNamespace("cursor")
        assertEquals("linked:zcode:5:abc:1", zcode.storageId("abc:1"))
        assertEquals("linked:zcode:5:abc:1", zcode.storageId("abc:1"))
        kotlin.test.assertFalse(zcode.storageId("abc:1") == cursor.storageId("abc:1"))
        kotlin.test.assertFalse(zcode.storageId("a:b") == zcode.storageId("a"))
    }

    @Test
    fun `legacy identity remains available only as migration alias`() {
        val namespace = LinkedCredentialNamespace("zcode") { "ZCodeCredential:$it" }
        assertEquals("ZCodeCredential:account-1", namespace.legacyStorageId("account-1"))
        assertNull(LinkedCredentialNamespace("cursor").legacyStorageId("account-1"))
    }

    @Test
    fun `namespace rejects unstable identifiers and blank parents`() {
        assertFailsWith<IllegalArgumentException> { LinkedCredentialNamespace("ZCode") }
        assertFailsWith<IllegalArgumentException> { LinkedCredentialNamespace("provider name") }
        assertFailsWith<IllegalArgumentException> {
            LinkedCredentialNamespace("zcode").storageId(" ")
        }
    }
}
