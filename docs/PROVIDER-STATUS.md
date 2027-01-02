# Suivi des connecteurs grand public

Dernière mise à jour : 2027-01-02. Aucune validation n'a été faite avec un compte réel pendant ce travail.
Les nombres de tests sont les `@Test` du fichier de tests de quota ; leur résultat vient de la CI.

| Fournisseur / produit | Authentification | Source des quotas | Données | Multi-comptes | Tests | Validation réelle | Fiabilité | État | Commit | Problèmes |
|---|---|---|---|---|---|---|---|---|---|---|
| ChatGPT (limites Codex de l'abonnement) | OAuth | `chatgpt.com/backend-api/wham/usage` | Fenêtres Codex | Oui | 9 | Fixture | Endpoint interne | Implémenté (partiel) | antérieur | D'après OpenAI (notes du 14/12/2026), chat et Codex partagent désormais une enveloppe (Pro et Business ; Plus en cours de déploiement). Les compteurs par fonction (`backend-api/conversation/init`) ne sont pas lus : le jeton OAuth actuel reste à tester |
| Claude | OAuth | `api.anthropic.com` (usage OAuth) | Fenêtres 5 h et hebdomadaires | Oui | 21 | Fixture | Endpoint interne | Implémenté | antérieur | À confronter à claude.ai avec un compte réel |
| Grok (Grok Build / CLI) | OAuth | `cli-chat-proxy.grok.com` | Crédits et fenêtres, dont la part « Grok Chat » | Oui | 26 | Fixture | Endpoint interne | Implémenté (partiel) | antérieur | L'enveloppe hebdomadaire des offres payantes couvre le chat. L'offre gratuite demanderait le cookie grok.com (`POST /rest/rate-limits`) |
| Meta Muse (muse.ai, consumer) | WebView isolée / cookie manuel | Server action `fetchSubscriptionAction` découverte dans les scripts Next.js | Offre, % hebdo, réinitialisation, solde top-up | Oui (profil WebView par compte) | 7 | Fixtures | Fragile : interface web interne | Intégré Android, validation réelle restante | antérieur | Action ID et payload peuvent changer ; aucun compte réel validé |
| Muse Code (hors périmètre grand public) | Device code | `api.meta.ai/muse-code/key` | Fenêtres | Oui | 8 | Fixture | Voir PROVIDER-MUSE.md | Implémenté | antérieur | `subs_usage` signalé absent |
| Gemini (application) | Cookies de session Google collés à la main (Google refuse la connexion en WebView) | GraphQL interne `gemini.google.com/_/BardChatUi/graphql` | Fenêtres 5 h et hebdomadaire en %, réinitialisations | | | Non testée | Endpoint interne, signature déjà modifiée | À décider | | Les cookies demandés ouvrent tout le compte Google |
| Mistral Vibe (Vibe Code) | Clé API Mistral | `api.mistral.ai/v1/billing/subscription` et `/v1/billing/budget` | Budget mensuel Vibe, fenêtres 5 h et hebdomadaire si fournies | Oui | 6 | Fixtures | Endpoints documentés par Mistral et utilisés par son client officiel | Implémenté | en cours | Aucun compte réel validé ; 403 possible sans siège ni permission `see_org_inference_usage` ; ne mesure pas Le Chat ni l'API Studio |
| Kimi Membership / Kimi Code (pool mensuel partagé) | OAuth Kimi Code | `api.kimi.com/coding/v1/usages` | Pool mensuel membership, fenêtre 5 h Code si renvoyée, bonus quota | Oui (compte Kimi Code) | tests Kimi existants | Fixtures | Endpoint coding officiel ; pool mensuel partagé documenté par Kimi | Partiel : mesure le pool membership via Code, pas l'app web seule | en cours | Go n'inclut pas Kimi Code ; auth consumer web séparée absente |
| Perplexity (chat Pro/Max) | Cookie de session (WebView, à intégrer) | `perplexity.ai/rest/rate-limit/all` | Recherches restantes, sans total ni date de remise à zéro | | | Non testée | Endpoint interne, Cloudflare ; annonce parfois 0 à tort | À décider | | Pas de pourcentage possible ; les conditions interdisent les accès automatisés |
| Perplexity Computer (usage Computer, pas le chat Pro/Max) | OAuth 2.1 PKCE, scope `asi:query` (à intégrer) | MCP officiel `https://www.perplexity.ai/rest/computer/mcp`, outil `usage_get` | Inclus, crédits, siège et pool partagé | Non (auth DCR/PKCE à intégrer) | 5 | Fixtures ajoutées, non exécutées ici | MCP officiel, schéma documenté | Runtime activé au démarrage, sans validation réelle | `b5f8b8e` | Ne mesure pas les quotas du chat Perplexity Pro/Max |
| Manus | Clé API | `api.manus.ai/v2/usage.availableCredits` | Solde de crédits, quota mensuel, crédits renouvelables | Oui | 6 | Fixtures | API officielle documentée | Implémenté | en cours | Aucun compte réel validé ; logo provisoire |
| DeepSeek (API prépayée, pas le chat) | Clé API | `api.deepseek.com/user/balance` | Solde, sans fenêtre | Oui | 5 | Fixtures | API officielle documentée | Implémenté | en cours | Absent des widgets (aucune jauge) ; aucun compte réel validé |
| Google Antigravity | OAuth avec les identifiants de l'application Antigravity | Endpoints internes `v1internal:retrieveUserQuota*` | Fenêtres 5 h et hebdomadaires | | | Non testée | Endpoints internes | Écarté sauf accord explicite | | Les conditions de Google interdisent cet usage par un outil tiers et prévoient la suspension de l'accès Antigravity |


## Sources et frontières produit

- **Meta Muse consumer** : l'intégration Android existe désormais dans le catalogue enum, le parcours WebView isolé par compte, le stockage de cookie et le lecteur de quotas. Elle reste fragile parce qu'elle dépend d'une Server Action interne Next.js ; l'absence de validation sur un compte réel empêche de la qualifier de vérifiée.
- **Perplexity Computer** : la documentation officielle décrit le serveur MCP, son OAuth 2.1 PKCE avec scope `asi:query`, son endpoint Streamable HTTP et l'outil read-only `usage_get`. Le lecteur Headroom consomme uniquement cet outil et sépare l'allocation incluse, les crédits, le quota de siège et le pool partagé. Il ne prétend pas mesurer les limites de chat Pro/Max.
- **Mistral Vibe** : les deux endpoints de facturation acceptent une clé API Mistral en `Authorization: Bearer`. Mistral propose aussi une connexion par navigateur qui délivre une clé ; elle n'est pas intégrée, car son usage par un outil tiers n'est pas documenté.
- **Kimi Membership** : les crédits mensuels sont partagés entre les fonctions de l'abonnement, dont Kimi Code et l'app web. Le lecteur existant `/coding/v1/usages` sait déjà lire `monthly_quota` et les fenêtres Code ; il expose maintenant aussi les montants `used_credits / monthly_limit` lorsqu'ils sont fournis. Cela mesure le pool partagé pour les comptes ayant accès à Kimi Code, mais ne constitue pas encore une authentification autonome de l'app Kimi grand public (notamment les offres sans Kimi Code). L'Open Platform API reste un produit distinct.
- **Gemini app** : Google documente des limites basées sur la complexité, avec une actualisation de cinq heures et une limite hebdomadaire, mais aucune API publique de lecture des compteurs personnels n'est retenue à ce stade.

Liens de référence :
- Perplexity Computer MCP : https://www.perplexity.ai/rest/computer/mcp (documentation : https://perplexity.mintlify.app/docs/getting-started/integrations/computer-mcp-server)
- Mistral Vibe : https://github.com/mistralai/mistral-vibe/blob/main/vibe/app_server/_billing.py et https://github.com/mistralai/mistral-vibe/blob/main/vibe/cli-rust/src/usage_app.rs
- Kimi Membership / Kimi Code : https://www.kimi.com/en/help/membership/membership-overview et https://www.kimi.com/en/help/kimi-code/benefits
- Gemini : https://gemini.google/gp/subscriptions/
- Mistral, facturation : https://docs.mistral.ai/api/endpoint/beta/billing
- Conditions d'Antigravity : https://antigravity.google/terms
- ChatGPT, notes de version : https://help.openai.com/en/articles/6825453-chatgpt-release-notes
- DeepSeek : https://api-docs.deepseek.com/api/get-user-balance
- Manus : https://open.manus.ai/docs/v2/usage.availableCredits
