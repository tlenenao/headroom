package dev.sebastiano.headroom.auth

/**
 * Stable identity for a credential owned by a parent account.
 *
 * The namespace is an application-owned identifier, not a provider display name. The canonical
 * storage key is length-delimited so arbitrary parent ids cannot collide through separators.
 * [legacyIdFor] is read-only migration support for credentials written by older releases.
 */
public class LinkedCredentialNamespace(
    public val id: String,
    private val legacyIdFor: ((parentAccountId: String) -> String)? = null,
) {
    init {
        require(id.matches(Regex("[a-z][a-z0-9._-]{0,63}"))) {
            "Linked credential namespace must be a stable lowercase identifier"
        }
    }

    /** Canonical, collision-resistant storage id for this parent and namespace. */
    public fun storageId(parentAccountId: String): String {
        require(parentAccountId.isNotBlank()) { "Parent account id cannot be blank" }
        return "linked:$id:${parentAccountId.length}:$parentAccountId"
    }

    /** Historical storage id, when this namespace replaces a previously hard-coded scheme. */
    public fun legacyStorageId(parentAccountId: String): String? =
        legacyIdFor?.invoke(parentAccountId)

    override fun toString(): String = "LinkedCredentialNamespace(id=$id)"
}
