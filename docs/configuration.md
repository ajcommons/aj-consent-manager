<!--
  AJ FHIR Consent Manager — Community Edition
  Copyright 2026 AKHester Technologies (ajfhir.org)
  LGPL v3.0 — https://www.gnu.org/licenses/lgpl-3.0.html
-->

# Configuration Reference — AJ FHIR Consent Manager

Every environment variable, its type, default, and production guidance.
All variables map to `application.yml` via Spring's `@ConfigurationProperties`.

---

## Quick reference — minimum required

Three variables have no defaults. The application will not start (or will
behave incorrectly in production) without them:

```bash
DB_PASS=<openssl rand -hex 32>
CONSENT_JWKS_URI=https://your-auth-server/oauth2/jwks
JWT_EXPECTED_ISSUER=https://your-auth-server
```

---

## Database

| Variable | Required | Default | Type | Description |
|---|---|---|---|---|
| `DB_URL` | No | `jdbc:postgresql://localhost:5432/ajfhir_consent` | String | JDBC connection URL |
| `DB_USER` | No | `ajfhir` | String | PostgreSQL username |
| `DB_PASS` | **Yes** | _(none — startup fails)_ | String | PostgreSQL password |

**`DB_PASS`** has no default intentionally — startup fails without it to
prevent accidental deployments with a weak or empty password.

Generate a strong password:
```bash
openssl rand -hex 32
```

For TLS PostgreSQL connections, append to `DB_URL`:
```bash
DB_URL=jdbc:postgresql://host:5432/ajfhir_consent?sslmode=require
```

---

## JWT key source — set exactly one

| Variable | Default | Description |
|---|---|---|
| `CONSENT_JWKS_URI` | _(none)_ | Remote JWKS endpoint URL. **Recommended** — supports automatic key rotation. |
| `RSA_PUBLIC_KEY_JWK` | _(none)_ | Static RSA public key as a JWK JSON string. For environments without a JWKS endpoint. |
| `RSA_PUBLIC_KEY_PATH` | _(none)_ | Path to a JWK file on disk. For air-gapped environments. |

If none of these is set, the application generates an ephemeral RSA key at
startup. This is useful for development but **must not be used in production**
— the key changes on every restart and no external JWT will validate.

---

## JWT claim configuration

| Variable | Default | Description |
|---|---|---|
| `JWT_EXPECTED_ISSUER` | _(none)_ | Expected `iss` claim value. If not set, issuer is **not validated** — set this in production. |
| `JWT_EXPECTED_AUDIENCE` | _(none)_ | Expected `aud` claim value. If not set, audience is not validated. Leave blank for Epic (audience varies per client). |
| `CONSENT_PATIENT_CLAIM` | `patient` | JWT claim containing the FHIR Patient ID. Set to blank for Epic — Epic does not include patient ID in the JWT body. |
| `CONSENT_ACTOR_CLAIM` | `client_id` | JWT claim containing the OAuth2 client ID. Set to `azp` for Cerner/Keycloak. |

**Important — Cerner:** The `iss` claim in Cerner tokens ends in `/oidc`
(e.g. `https://authorization.cerner.com/tenants/abc/oidc`), while the JWKS
endpoint ends in `/oauth2/.well-known/jwks`. Setting `JWT_EXPECTED_ISSUER`
to the JWKS URI path is a common mistake that causes all token validation to
fail silently.

---

## Spring Security / OAuth2 (patient portal)

| Variable | Default | Description |
|---|---|---|
| `AUTH_SERVER_JWKS_URI` | _(none)_ | JWKS URI used by Spring Security's OAuth2 Resource Server for the REST API and actuator chains. |
| `PORTAL_CLIENT_ID` | _(none)_ | OAuth2 client ID for the patient portal (Spring OAuth2 Login). |
| `PORTAL_CLIENT_SECRET` | _(none)_ | OAuth2 client secret for the patient portal. |

The patient portal requires an OAuth2 client registration. If `PORTAL_CLIENT_ID`
is not set, the portal renders but the login flow will fail. For configuration
examples with Keycloak, Epic, and Azure AD, see
[docs/installation.md](installation.md#patient-portal-setup).

---

## Multi-issuer support

For testing against multiple auth servers simultaneously (e.g. Epic sandbox +
local Keycloak). Configure in `application.yml`:

```yaml
consent-manager:
  expected-issuer: https://fhir.epic.com/interconnect-fhir-oauth
  trusted-issuers:
    - http://localhost:9000
  trusted-issuer-jwks-uris:
    - http://localhost:9000/oauth2/jwks
```

Each trusted issuer gets its own JWT processor with its own JWKS source
and issuer validation. Tokens are tried against each processor in order.

---

## Opaque token introspection (RFC 7662)

For auth servers that issue opaque (non-JWT) tokens — common with some
Epic configurations:

| Variable | Default | Description |
|---|---|---|
| `INTROSPECTION_URI` | _(none)_ | RFC 7662 introspection endpoint URL. When set, opaque tokens are validated via POST to this endpoint. |
| `INTROSPECTION_CLIENT_ID` | _(none)_ | Client ID for introspection Basic auth. |
| `INTROSPECTION_CLIENT_SECRET` | _(none)_ | Client secret for introspection Basic auth. |
| `INTROSPECTION_TIMEOUT_SECONDS` | `5` | Timeout for introspection HTTP calls. |

When `INTROSPECTION_URI` is set, the extractor first attempts JWT parsing.
If that fails, it falls back to introspection. This allows mixed deployments
where some tokens are JWTs and others are opaque.

---

## HAPI FHIR server connection

| Variable | Default | Description |
|---|---|---|
| `FHIR_BASE_URL` | `http://localhost:8080/fhir` | Base URL of the HAPI FHIR server. Used for bidirectional Consent sync and FHIR AuditEvent writes. |
| `FHIR_SERVICE_TOKEN` | _(none)_ | Bearer token for authenticated requests to HAPI FHIR. Needed if HAPI requires authentication. |

`FHIR_SERVICE_TOKEN` should be a long-lived service account JWT issued by
your auth server, stored in a secrets manager — not in a `.env` file
committed to version control.

---

## CORS

| Variable | Default | Description |
|---|---|---|
| `CORS_ALLOWED_ORIGINS` | _(empty — CORS disabled)_ | Single allowed origin for the FHIR servlet (e.g. `https://myapp.example.com`). For multiple origins, use YAML list syntax in `application.yml`. |

For multiple origins, do not use a comma-separated env var — Spring Boot
does not split it correctly for CORS. Use YAML:

```yaml
consent-manager:
  cors-allowed-origins:
    - https://app.example.com
    - https://portal.example.com
```

---

## Flyway migrations

| Variable | Default | Description |
|---|---|---|
| `FLYWAY_EXCLUDE_MIGRATIONS` | `V3__sandbox_seed_data` | Comma-separated migration names to skip. The default excludes test data in production. Set to blank to include test data in development. |

---

## Webhook configuration

| Variable | Default | Description |
|---|---|---|
| `CONSENT_WEBHOOK_URLS` | _(empty)_ | Comma-separated list of HTTPS URLs to POST consent lifecycle events to. Validated at startup — `file://` and non-http schemes are rejected. |
| `CONSENT_WEBHOOK_TIMEOUT_SECONDS` | `5` | Timeout per webhook HTTP call. |

Webhook payload format (JSON POST body):

```json
{
  "event":     "consent.created",
  "consentId": 42,
  "patientId": "Patient/patient-123",
  "actorRef":  "Device/my-smart-app",
  "provision": "permit",
  "status":    "active",
  "resources": ["Observation", "Patient"],
  "timestamp": "2026-06-16T08:30:00Z"
}
```

Events: `consent.created` · `consent.updated` · `consent.revoked`

**Security note:** Webhook URLs are validated at startup. `file://`, `ftp://`,
and other non-http/https schemes are rejected. Loopback and link-local addresses
produce a startup warning. Use HTTPS endpoints in production.

---

## EHR-specific configuration examples

### Epic

```bash
CONSENT_JWKS_URI=https://fhir.epic.com/interconnect-fhir-oauth/.well-known/jwks
AUTH_SERVER_JWKS_URI=https://fhir.epic.com/interconnect-fhir-oauth/.well-known/jwks
JWT_EXPECTED_ISSUER=https://fhir.epic.com/interconnect-fhir-oauth
CONSENT_PATIENT_CLAIM=          # blank — Epic: patient ID not in JWT body
CONSENT_ACTOR_CLAIM=            # blank — Epic: use aud[0] as actor
```

For Epic configurations that issue opaque tokens:
```bash
INTROSPECTION_URI=https://fhir.epic.com/interconnect-fhir-oauth/oauth2/introspect
INTROSPECTION_CLIENT_ID=<your-epic-client-id>
INTROSPECTION_CLIENT_SECRET=<your-epic-client-secret>
```

### Cerner / Oracle Health

```bash
# Replace <tenant> with your Cerner tenant ID
CONSENT_JWKS_URI=https://authorization.cerner.com/tenants/<tenant>/oauth2/.well-known/jwks
AUTH_SERVER_JWKS_URI=https://authorization.cerner.com/tenants/<tenant>/oauth2/.well-known/jwks

# CRITICAL: iss claim uses /oidc path, NOT /oauth2 path — they are different
JWT_EXPECTED_ISSUER=https://authorization.cerner.com/tenants/<tenant>/oidc
CONSENT_ACTOR_CLAIM=azp
```

### Azure Health Data Services

```bash
# Replace <tenant> with your Azure AD tenant ID (GUID)
CONSENT_JWKS_URI=https://login.microsoftonline.com/<tenant>/discovery/v2.0/keys
AUTH_SERVER_JWKS_URI=https://login.microsoftonline.com/<tenant>/discovery/v2.0/keys
JWT_EXPECTED_ISSUER=https://login.microsoftonline.com/<tenant>/v2.0
CONSENT_ACTOR_CLAIM=client_id
```

### Keycloak

```bash
# Replace <server> and <realm>
CONSENT_JWKS_URI=https://<server>/realms/<realm>/protocol/openid-connect/certs
AUTH_SERVER_JWKS_URI=https://<server>/realms/<realm>/protocol/openid-connect/certs
JWT_EXPECTED_ISSUER=https://<server>/realms/<realm>
CONSENT_ACTOR_CLAIM=client_id
CONSENT_PATIENT_CLAIM=patient   # requires a user attribute mapper in Keycloak
```

---

## Full production `.env` template

```bash
# ── Database ──────────────────────────────────────────────────────────────
DB_URL=jdbc:postgresql://your-db-host:5432/ajfhir_consent?sslmode=require
DB_USER=ajfhir
DB_PASS=<openssl rand -hex 32>

# ── JWT key source ────────────────────────────────────────────────────────
CONSENT_JWKS_URI=https://your-auth-server/oauth2/jwks
AUTH_SERVER_JWKS_URI=https://your-auth-server/oauth2/jwks

# ── JWT validation ────────────────────────────────────────────────────────
JWT_EXPECTED_ISSUER=https://your-auth-server
JWT_EXPECTED_AUDIENCE=https://your-fhir-server  # omit for Epic

# ── Claim mapping (adjust for your EHR) ──────────────────────────────────
CONSENT_PATIENT_CLAIM=patient
CONSENT_ACTOR_CLAIM=client_id

# ── HAPI FHIR ─────────────────────────────────────────────────────────────
FHIR_BASE_URL=https://your-hapi-fhir-server/fhir
FHIR_SERVICE_TOKEN=<long-lived-service-account-jwt>

# ── Patient portal ────────────────────────────────────────────────────────
PORTAL_CLIENT_ID=consent-portal
PORTAL_CLIENT_SECRET=<client-secret>

# ── CORS (one origin as env var, or use YAML for multiple) ───────────────
CORS_ALLOWED_ORIGINS=https://your-app.example.com

# ── Webhooks (optional) ───────────────────────────────────────────────────
# CONSENT_WEBHOOK_URLS=https://your-system/hooks/consent

# ── Flyway ────────────────────────────────────────────────────────────────
FLYWAY_EXCLUDE_MIGRATIONS=V3__sandbox_seed_data
```


---

## India ABDM / NDHB Configuration

The AJ FHIR Consent Manager supports integration with India's Ayushman Bharat
Digital Mission (ABDM) Health Information Exchange.

### Environment variables

```bash
# ABDM sandbox
CONSENT_JWKS_URI=https://dev.abdm.gov.in/gateway/.well-known/jwks
JWT_EXPECTED_ISSUER=https://dev.abdm.gov.in/gateway
JWT_EXPECTED_AUDIENCE=<your-HIP-id>

# ABDM production
CONSENT_JWKS_URI=https://live.abdm.gov.in/gateway/.well-known/jwks
JWT_EXPECTED_ISSUER=https://live.abdm.gov.in/gateway
JWT_EXPECTED_AUDIENCE=<your-HIP-id>

# Patient claim: ABDM puts ABHA address in 'sub' — no explicit patient claim
CONSENT_PATIENT_CLAIM=
# Actor: use 'client_id' or 'azp'
CONSENT_ACTOR_CLAIM=client_id
```

### ABHA identifier format

ABDM identifies patients using the ABHA (Ayushman Bharat Health Account) address
in the format `patient@abdm` or as a 14-digit ABHA number. The consent manager
stores this as `Patient/<abha-address>` internally.

### Portal OAuth2 for ABDM

```bash
PORTAL_CLIENT_ID=<your-HIP-client-id>
PORTAL_CLIENT_SECRET=<your-HIP-client-secret>
PORTAL_ISSUER_URI=https://dev.abdm.gov.in/gateway
```

### Regulatory basis

Set `consent-manager.regulatory-basis` to include the Indian framework:

```yaml
consent-manager:
  regulatory-basis: "DISHA §4.2 · ABDM HIP Consent Policy v1.3"
```

---

## Sri Lanka DHP / HHIMS Configuration

```bash
# Sri Lanka HHIMS uses JamBridge as the auth server
CONSENT_JWKS_URI=http://jambridge:8083/oauth2/jwks
JWT_EXPECTED_ISSUER=http://jambridge:8083
JWT_EXPECTED_AUDIENCE=http://hapi-fhir:8080/fhir

# Patient claim — JamBridge embeds patient in JWT
CONSENT_PATIENT_CLAIM=patient
CONSENT_ACTOR_CLAIM=client_id

# Portal
PORTAL_ISSUER_URI=http://jambridge:8083
PORTAL_CLIENT_ID=consent-manager-portal
PORTAL_CLIENT_SECRET=<generate-with-openssl-rand-hex-32>
```

### Regulatory basis for Sri Lanka

```yaml
consent-manager:
  regulatory-basis: "Sri Lanka DHP 2023 §6.2.10 · PDP Bill 2022"
```

---

## South Africa POPIA Configuration

```bash
# Typically behind a national HIE identity provider
CONSENT_JWKS_URI=https://your-hie-auth.health.gov.za/.well-known/jwks
JWT_EXPECTED_ISSUER=https://your-hie-auth.health.gov.za
JWT_EXPECTED_AUDIENCE=https://your-fhir-server.health.gov.za/fhir
```

### Regulatory basis for South Africa

```yaml
consent-manager:
  regulatory-basis: "POPIA §11 · HNSF 2014 Consent Framework"
```
