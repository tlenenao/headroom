# Suivi des connecteurs grand public

Dernière mise à jour : 2027-01-01. Aucune validation n'a été faite avec un compte réel pendant ce travail.
Les nombres de tests sont les `@Test` du fichier de tests de quota ; leur résultat vient de la CI.

| Fournisseur / produit | Authentification | Source des quotas | Données | Multi-comptes | Tests | Validation réelle | Fiabilité | État | Commit | Problèmes |
|---|---|---|---|---|---|---|---|---|---|---|
| ChatGPT (limites Codex de l'abonnement) | OAuth | `chatgpt.com/backend-api/wham/usage` | Fenêtres Codex | Oui | 9 | Fixture | Endpoint interne | Implémenté (partiel) | antérieur | Les limites de messages du chat ne sont pas lues |
| Claude | OAuth | `api.anthropic.com` (usage OAuth) | Fenêtres 5 h et hebdomadaires | Oui | 21 | Fixture | Endpoint interne | Implémenté | antérieur | À confronter à claude.ai avec un compte réel |
| Grok (Grok Build / CLI) | OAuth | `cli-chat-proxy.grok.com` | Crédits et fenêtres | Oui | 26 | Fixture | Endpoint interne | Implémenté (partiel) | antérieur | Limites du chat grok.com à étudier |
| Meta Muse (muse.ai) | Cookie web | Server action `fetchSubscriptionAction` | Offre, % hebdo, réinitialisation, solde | Non (pas encore intégré) | 7 | Fixture | Fragile : interface web interne | En cours | voir git log | Pas de `Provider`, pas de connexion WebView, pas d'UI |
| Muse Code (hors périmètre grand public) | Device code | `api.meta.ai/muse-code/key` | Fenêtres | Oui | 8 | Fixture | Voir PROVIDER-MUSE.md | Implémenté | antérieur | `subs_usage` signalé absent |
| Gemini | | | | | | Non testée | | À étudier | | |
| Mistral Le Chat | | | | | | Non testée | | À étudier | | |
| Kimi (grand public) | | | | | | Non testée | | À étudier | | Le connecteur `kimi` existant est Kimi Code |
| Perplexity | | | | | | Non testée | | À étudier | | |
| Perplexity Computer (usage Computer, pas le chat Pro/Max) | OAuth 2.1 PKCE, scope `asi:query` (à intégrer) | MCP officiel `https://www.perplexity.ai/rest/computer/mcp`, outil `usage_get` | Inclus, crédits, siège et pool partagé | Non (auth DCR/PKCE à intégrer) | 5 | Fixtures ajoutées, non exécutées ici | MCP officiel, schéma documenté | Lecteur implémenté, runtime non activé | en cours | Ne mesure pas les quotas du chat Perplexity Pro/Max |
| Manus | | | | | | Non testée | | À étudier | | |
| DeepSeek | | | | | | Non testée | | À étudier | | |
| Google Antigravity | | | | | | Non testée | | À étudier | | |


## Sources et frontières produit

- **Perplexity Computer** : la documentation officielle décrit le serveur MCP, son OAuth 2.1 PKCE avec scope `asi:query`, son endpoint Streamable HTTP et l'outil read-only `usage_get`. Le lecteur Headroom consomme uniquement cet outil et sépare l'allocation incluse, les crédits, le quota de siège et le pool partagé. Il ne prétend pas mesurer les limites de chat Pro/Max. L'authentification DCR/PKCE et l'enregistrement du runtime restent à implémenter.
- **Mistral Vibe** : la documentation officielle confirme des enveloppes Vibe mensuelles et, selon l'offre, hebdomadaires, mais la lecture utilisateur documentée passe par `/usage` dans Vibe. L'Admin API de métriques est réservée à Enterprise. Aucun endpoint personnel public et stable de lecture de quota n'est actuellement retenu ; pas de connecteur factice.
- **Kimi Membership** : les crédits d'abonnement Kimi Membership sont distincts de Kimi Code et de l'Open Platform API. Le connecteur Kimi déjà présent mesure Kimi Code, pas l'abonnement Membership ; il ne sera pas renommé pour masquer cette différence.
- **Gemini app** : Google documente des limites basées sur la complexité, avec une actualisation de cinq heures et une limite hebdomadaire, mais aucune API publique de lecture des compteurs personnels n'est retenue à ce stade.

Liens de référence :
- Perplexity Computer MCP : https://www.perplexity.ai/rest/computer/mcp (documentation : https://perplexity.mintlify.app/docs/getting-started/integrations/computer-mcp-server)
- Mistral Vibe et limites : https://docs.mistral.ai/admin/billing-usage/usage-limits et https://docs.mistral.ai/vibe/code/cli/api-keys-profiles
- Kimi Membership / Kimi Code : https://www.kimi.com/en/help/api/api-troubleshooting et https://www.kimi.com/en/help/membership/membership-extra-usage
- Gemini : https://gemini.google/gp/subscriptions/
