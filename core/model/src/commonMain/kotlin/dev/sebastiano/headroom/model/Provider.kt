package dev.sebastiano.headroom.model

import kotlin.jvm.JvmInline

/** A subscription service whose limits Headroom can read. */
public enum class Provider(public val id: String, public val displayName: String) {
    Claude("claude", "Claude"),
    Codex("codex", "ChatGPT Codex"),
    Copilot("copilot", "GitHub Copilot"),
    Grok("grok", "Grok"),
    Kimi("kimi", "Kimi Code"),
    ZAi("zai", "Z.AI"),
    OpenCodeGo("opencode-go", "OpenCode Go"),
    JetBrains("jetbrains", "JetBrains AI"),
    // This connector is the separate developer product Muse Code, not the consumer Muse app.
    // Keep the persisted id stable so existing accounts are not orphaned.
    Muse("muse", "Muse Code"),
    MuseWeb("muse-web", "Muse"),
    // The prepaid API credit, not the free chat, which has no quota to read.
    DeepSeek("deepseek", "DeepSeek"),
    Manus("manus", "Manus"),
    MistralVibe("mistral-vibe", "Mistral Vibe");

    /**
     * True when each window is its own allowance, like JetBrains licences and workspace seats,
     * rather than one more limit on a shared pool. The overview lists every allowance.
     */
    public val windowsAreSeparateAllowances: Boolean
        get() = this == JetBrains

    /** True when the user signs in by pasting an API key rather than through OAuth. */
    public val usesApiKey: Boolean
        get() =
            this == ZAi ||
                this == OpenCodeGo ||
                this == DeepSeek ||
                this == Manus ||
                this == MistralVibe

    public companion object {
        public fun fromId(id: String): Provider? = entries.firstOrNull { it.id == id }
    }
}

/**
 * Validated, stable identity for a provider, independent of the built-in provider catalogue.
 *
 * The value is the persisted connector id (for example `claude` or `muse-web`). Keeping this as a
 * distinct type prevents display names and enum ordinals from becoming routing identities.
 */
@JvmInline
public value class ProviderId(public val value: String) {
    init {
        require(ID_PATTERN.matches(value)) {
            "Provider ids must be lowercase kebab-case identifiers"
        }
    }

    override fun toString(): String = value

    public companion object {
        private val ID_PATTERN = Regex("[a-z0-9]+(?:-[a-z0-9]+)*")

        /** Parses an untrusted persisted or external id without throwing on invalid input. */
        public fun parseOrNull(value: String): ProviderId? =
            if (ID_PATTERN.matches(value)) ProviderId(value) else null
    }
}

/** Stable identity adapter for the built-in provider catalogue. */
public val Provider.providerId: ProviderId
    get() = ProviderId(id)
