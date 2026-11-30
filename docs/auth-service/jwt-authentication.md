# JWT bearer authentication

Send an access JWT in the `Authorization: Bearer <access_token>` header to the Gateway. The Gateway verifies the RS256 signature from the Auth Service JWKS, issuer, API audience, expiration, optional `nbf` and the access-token marker. It checks the route's scope, permission and role before proxying the request.

```mermaid
sequenceDiagram
    participant C as Client
    participant A as Auth Service
    participant G as Gateway
    participant B as Backend
    C->>A: OIDC login and Authorization Code exchange
    A-->>C: Access JWT
    C->>G: GET /api/v1/projects with bearer access JWT
    opt Signing key cache miss
        G->>A: Fetch public signing keys
    end
    G->>G: Validate JWT and route permission
    G->>B: Forward the request with the destination's Gateway credential
    B->>B: Verify the Gateway credential
    B-->>G: Project response
    G-->>C: Project response
```

The business services expose HTTP on the Compose network. The Gateway removes the incoming bearer token, browser cookies and client-supplied internal identity or credentials. It also strips upstream `Set-Cookie` from API responses. For the two current-user routes it passes the verified user subject to Auth Service. The OIDC `/userinfo` endpoint accepts an access token at the issuer as part of the protocol.

Set `AUTH_ISSUER`, `AUTH_AUDIENCE` and `AUTH_JWKS_URI` on the Gateway. Outside the development profile the issuer and JWKS URLs must use HTTPS. The Auth Service and Gateway use the same issuer and audience. The Gateway returns 401 for missing or invalid JWTs and 403 for insufficient scopes, roles or permissions.

Central revocation and introspection update token state immediately. Access JWTs already issued can pass the Gateway's local checks through expiration and allowed clock skew.
