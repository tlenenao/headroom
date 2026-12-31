# Meta provider distinction: Muse vs Muse Code

**Status: consumer Muse is not implemented. Existing Headroom connector is Muse Code only.**

## Two separate products

| Product | Surface | Subscription/usage |
|---|---|---|
| Muse | Consumer personal AI agent in the Muse Android/iOS app and at muse.ai | Its own consumer usage allowance and subscription |
| Muse Code | Developer coding agent, terminal CLI, Meta Model API account | Separate developer subscription and CLI usage allowance |

Meta's consumer subscription help page describes Muse as its personal AI agent, says it is available in the mobile app and at muse.ai, and describes its own weekly usage allowance and paid plans:
- https://www.meta.com/help/subscriptions/1021145227643680/

Meta's Muse Code documentation explicitly calls Muse Code a terminal-based coding agent and says its subscription works only through the Muse Code CLI:
- https://dev.meta.ai/help/subscriptions/what-is-a-muse-code-subscription
- https://dev.meta.ai/docs/muse-code/subscriptions

## What the current connector actually does

The current implementation is unambiguously Muse Code:
- Authentication: device-code OAuth against `auth.meta.com`, matching the Muse Code CLI flow.
- Usage request: `POST https://api.meta.ai/muse-code/key`.
- User agent: `muse-code/1.0.2`.
- Quota payload: `subs_usage.window` and `subs_usage.weekly` returned by that endpoint.
- Existing fixtures and tests use plan labels such as `Muse Code Power Usage`.

Relevant code:
- `core/auth/src/commonMain/kotlin/dev/sebastiano/headroom/auth/MuseDeviceAuth.kt`
- `core/quota/src/commonMain/kotlin/dev/sebastiano/headroom/quota/MuseQuotaFetcher.kt`
- `core/quota/src/jvmTest/kotlin/dev/sebastiano/headroom/quota/MuseQuotaFetcherTest.kt`

Therefore this connector cannot be represented as support for the consumer Muse Android app. Its UI display name is changed to **Muse Code**. Its persisted provider id remains `muse` for compatibility with existing local accounts; do not reuse that id for consumer Muse.

## Consumer Muse implementation gate

Do not guess endpoints or reuse the Muse Code OAuth token. Consumer Muse must be treated as a separate provider with:
1. Authentication proven against the consumer app/site.
2. A read-only usage source proven to return consumer Muse usage/credits.
3. Fixture-based parsing tests with redacted sample payloads.
4. Clear VERIFIED / UNAVAILABLE states per metric.
5. Separate provider identity and account/session namespace from Muse Code.

Until those conditions are met, consumer Muse support must be shown as unavailable/not implemented, never as Muse Code quota data.
