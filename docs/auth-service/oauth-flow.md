# Authorization Code with PKCE and OIDC

Use an OIDC client library. For each login, generate independent random state, nonce and a 43–128 character PKCE verifier. Supply the verifier's base64url-encoded SHA-256 digest as the challenge with `code_challenge_method=S256`. On success and error callbacks, compare the returned `iss` with the configured issuer and verify the transaction's state before exchanging the code. Validate the ID token's signature, expiration, issuer, client audience and nonce. When consuming UserInfo, compare its `sub` with the ID token's `sub`. [RFC 9207](https://www.rfc-editor.org/rfc/rfc9207.html#section-2.4) and [OpenID Connect Core](https://openid.net/specs/openid-connect-core-1_0.html#CodeFlowAuth).

```mermaid
sequenceDiagram
    participant U as User
    participant C as OIDC client
    participant A as Auth Service
    C->>A: Browser redirect to /oauth2/authorize with state, nonce and S256 challenge
    A->>U: Login form and client consent when required
    U->>A: Credentials and consent
    A-->>C: Exact registered callback with code, state and iss
    C->>A: POST /oauth2/token with code, redirect URI and verifier
    A-->>C: Access JWT and OIDC ID token
    C->>A: GET /userinfo with the access JWT
    A-->>C: Authorized standard identity claims
```

Use `openid` to request OIDC. Add `profile` for `preferred_username`, `email` for email claims and the exact API scopes required by the client. Public browser and mobile clients use `client_id` and PKCE. Confidential web backends additionally authenticate with `client_secret_post` (form body) or `client_secret_basic` (HTTP Basic) over TLS and may receive rotating refresh tokens. Use one method per request. Spring Authorization Server handles code issuance, token exchange, OIDC discovery, consent and introspection.

| Request | OAuth authorization with PKCE | OIDC authentication with PKCE |
| --- | --- | --- |
| `redirect_uri` at authorization | Optional with exactly one registered callback. Required with multiple callbacks. | Required. |
| `redirect_uri` at token exchange | May be omitted. A supplied value must match the callback for that grant. | Required and must match the original request. |
| Silent login | OIDC feature | `prompt=none` returns a code only when the existing session and consent allow it. Otherwise the callback carries `login_required` or `consent_required`. |

The deployment supports query-mode callbacks and bearer access tokens. Explicit reauthentication, account selection, forced consent, `max_age` and authorization-time `id_token_hint` requests return errors. ID tokens omit the optional `auth_time` claim. Clients that require proof of a recent login need additional provider support. The OAuth compatibility target for this review is [draft-ietf-oauth-v2-1-17](https://datatracker.ietf.org/doc/html/draft-ietf-oauth-v2-1-17#section-10.2).

## Client provisioning

Set `auth.clients` in an external Spring YAML file or construct the list with environment properties such as `AUTH_CLIENTS_0_ID`. Restart the Auth Service to provision or update client records. Changing a client configuration clears that client's stored grants and consent. Per-client keys follow this format.

```yaml
auth:
  clients:
    - id: web
      redirect-uris: [https://app.example.com/oidc/callback]
      post-logout-redirect-uris: [https://app.example.com/]
      scopes: [openid, profile, email, 'identity:read', 'project:read']
      consent: true
    - id: web-backend
      secret-hash: ${WEB_BACKEND_CLIENT_SECRET_HASH}
      redirect-uris: [https://bff.example.com/oidc/callback]
      scopes: [openid, 'identity:read', 'deployment:read']
      consent: true
```

Generate a high-entropy secret for a confidential client. Supply its `{bcrypt}`-prefixed BCrypt hash, cost 12–16, to the Auth Service from a secret store. Deliver the raw secret to the confidential backend via its own secret store. For mobile apps, use an app-claimed HTTPS redirect. Development also supports exact HTTP localhost and loopback redirects.

Remove retired clients from provisioning configuration before removing their records by `client_id` in `oauth2_registered_client`. Foreign keys delete associated OAuth grants and consent. Existing locally validated access JWTs retain their remaining lifetime. Coordinate policy changes across replicas and use the same client configuration on each instance.
