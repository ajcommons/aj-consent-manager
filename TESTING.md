# Testing Guide — AJ FHIR Consent Manager

This guide covers four testing modes, from fastest to most realistic.

---

## Mode 1 — Unit and integration tests (no Docker needed)

```bash
mvn test
```

Runs 179 active tests against H2 in-memory. No external services required. Takes ~30 seconds. This is the right first check after any code change.

What is covered: consent decision algorithm, all FHIR operation types, JWT claim extraction, FHIR mapper round-trips, portal controller, REST API with mock MVC, audit service, exception handling.

What is not covered: real JWT signature validation, live HAPI FHIR sync, webhook delivery.

---

## Mode 2 — Local stack with SMART Health IT sandbox (fastest full test, no local auth server)

The SMART Health IT sandbox at **https://launch.smarthealthit.org** is a publicly hosted SMART on FHIR server that issues real JWTs with a patient claim, SMART scopes, and a JWKS endpoint. You can use it without running any auth server locally.

### Step 1 — Start consent manager + PostgreSQL

```bash
cp .env.example .env
```

Edit `.env`:

```bash
DB_PASS=dev-local-password

# SMART Health IT sandbox
AUTH_SERVER_JWKS_URI=https://launch.smarthealthit.org/v/r4/auth/keys
CONSENT_JWKS_URI=https://launch.smarthealthit.org/v/r4/auth/keys
JWT_EXPECTED_ISSUER=https://launch.smarthealthit.org/v/r4/auth
JWT_EXPECTED_AUDIENCE=   # leave blank — launcher doesn't enforce aud
CONSENT_PATIENT_CLAIM=patient
CONSENT_ACTOR_CLAIM=client_id

FHIR_BASE_URL=https://launch.smarthealthit.org/v/r4/fhir
FHIR_SERVICE_TOKEN=

# Load sandbox seed data
FLYWAY_EXCLUDE_MIGRATIONS=
```

```bash
docker-compose up -d
```

### Step 2 — Get a test token from the sandbox

Visit **https://launch.smarthealthit.org** and click **Launch**. Select a patient (e.g. Aaron697 Brekke496). Copy the access token from the launch result page.

The token contains:
- `patient` claim — FHIR Patient ID of the selected patient
- `client_id` — the sandbox app identifier
- `scope` — SMART v1 format (`patient/Patient.read patient/Observation.read` etc.)
- `iss` — `https://launch.smarthealthit.org/v/r4/auth`

### Step 3 — Create a consent record

```bash
curl -X POST http://localhost:8082/api/consent \
  -H "Authorization: Bearer <your-admin-token>" \
  -H "Content-Type: application/json" \
  -d '{
    "patientId":      "Patient/<patient-id-from-token>",
    "actorReference": "Device/<client_id-from-token>",
    "provisionType":  "permit",
    "resourceClasses": ["Observation", "Patient"],
    "scopeValues":    ["patient/Observation.read", "patient/Patient.read"],
    "periodEnd":      "2027-12-31"
  }'
```

### Step 4 — Test enforcement

```bash
# Should be PERMITTED (consent exists)
curl -H "Authorization: Bearer <sandbox-token>" \
  http://localhost:8082/fhir/Patient/<patient-id>

# Should be DENIED (Condition not in consent)
curl -H "Authorization: Bearer <sandbox-token>" \
  http://localhost:8082/fhir/Condition?patient=<patient-id>
```

### What works with SMART Health IT sandbox

| Feature | Status | Notes |
|---|:---:|---|
| JWT validation | ✅ | RS256, JWKS from sandbox |
| Patient claim extraction | ✅ | `patient` claim present |
| SMART v1 scope parsing | ✅ | `.read`/`.write` handled |
| Consent enforcement | ✅ | Permit/deny based on consent records |
| Audit trail | ✅ | Written to local DB |
| FHIR Consent sync | ⚠️ | Sandbox FHIR server is read-only — sync will fail silently, enforcement still works |
| Patient portal | ✅ | Can view/revoke consents (OAuth2 login needs separate config) |

---

## Mode 3 — Full local stack with Keycloak (recommended for integration testing)

This mode runs everything locally: HAPI FHIR JPA, Keycloak, PostgreSQL, and the Consent Manager.

### Start the dev stack

```bash
docker-compose -f docker-compose.dev.yml up -d
```

Wait ~2 minutes for all services to be healthy:

```bash
docker-compose -f docker-compose.dev.yml ps
```

All four services should show `healthy`.

### Configure Keycloak for SMART

Keycloak starts with no SMART realm configured. Do this once after first startup:

**1. Create the SMART realm**

```bash
# Import the pre-built realm config (see keycloak/smart-realm.json in this repo)
# OR configure manually via the Keycloak admin console at http://localhost:9000
```

**2. Manual realm setup** (if not using the import):

Open http://localhost:9000 → admin / admin → Create realm → name: `smart`

Create a client `smart-test-app`:
- Client authentication: OFF (public client)
- Valid redirect URIs: `http://localhost:8082/*`
- Scopes: add `patient/Patient.read`, `patient/Observation.read`

Add token mappers to the client:
- **Patient claim**: User Attribute mapper → attribute: `patient_id` → token claim: `patient`
- **Roles claim**: Realm Roles mapper → token claim name: `roles`

Create test users:
- `patient1` / `patient1` — with user attribute `patient_id = Patient/test-patient-1`
- `clinician1` / `clinician1` — with realm role `CLINICIAN`

**3. Get a token**

```bash
curl -X POST http://localhost:9000/realms/smart/protocol/openid-connect/token \
  -d "grant_type=password" \
  -d "client_id=smart-test-app" \
  -d "username=patient1" \
  -d "password=patient1" \
  -d "scope=openid patient/Observation.read patient/Patient.read"
```

The response includes `access_token` — use it in FHIR requests.

**4. Verify enforcement**

The sandbox seed data (V3 migration) creates a permit consent for `Patient/test-patient-1` + `Device/smart-test-app` covering Observation and Patient with `rs` operations.

```bash
TOKEN=<access_token_from_above>

# PERMIT — Observation read is in the consent
curl -H "Authorization: Bearer $TOKEN" \
  http://localhost:8082/fhir/Observation?patient=Patient/test-patient-1

# DENY — Condition is not in the consent
curl -H "Authorization: Bearer $TOKEN" \
  http://localhost:8082/fhir/Condition?patient=Patient/test-patient-1

# Check the decision directly
curl -H "Authorization: Bearer $TOKEN" \
  "http://localhost:8082/api/consent/evaluate?patientId=Patient/test-patient-1&actorReference=Device/smart-test-app&resourceType=Observation&httpMethod=GET"
```

### Keycloak compatibility status

| What you need to configure | Status |
|---|:---:|
| JWKS endpoint | ✅ Auto-configured |
| RS256 algorithm | ✅ Default |
| `patient` claim via user attribute mapper | ✅ Works |
| `client_id` / `azp` actor claim | ✅ Both present by default |
| `roles` claim for REST API | ✅ Via realm role mapper |
| SMART v2 scopes (`patient/Observation.rs`) | ✅ Works |
| SMART v1 scopes (`patient/Observation.read`) | ✅ Works (now fixed) |

---

## Mode 4 — Against a real EHR sandbox

### Epic sandbox

Epic provides a public sandbox at **https://fhir.epic.com**.

Epic tokens do **not** contain the `patient` claim inside the JWT — patient ID comes from the token response body. The consent manager handles this by extracting patient ID from the FHIR request URL instead.

```bash
CONSENT_JWKS_URI=https://fhir.epic.com/interconnect-fhir-oauth/.well-known/jwks
CONSENT_PATIENT_CLAIM=          # leave blank — Epic pattern
JWT_EXPECTED_ISSUER=https://fhir.epic.com/interconnect-fhir-oauth
FHIR_BASE_URL=https://fhir.epic.com/interconnect-fhir-oauth/api/FHIR/R4
```

Test by making a FHIR request to `/fhir/Patient/<epic-patient-id>` with an Epic access token. The interceptor will extract the patient ID from the URL.

### Cerner sandbox

Cerner provides the **Ignite sandbox** at **https://fhir.cerner.com**.

```bash
CONSENT_JWKS_URI=https://authorization.cerner.com/tenants/<tenant>/oauth2/.well-known/jwks
CONSENT_ACTOR_CLAIM=azp
# IMPORTANT: iss uses /oidc path, NOT the /oauth2 path
JWT_EXPECTED_ISSUER=https://authorization.cerner.com/tenants/<tenant>/oidc
FHIR_BASE_URL=https://fhir.cerner.com/r4
```

Cerner issues SMART v1 scopes (`.read`/`.write`) — now handled correctly.

---

## Testing the patient portal

The patient portal requires OAuth2 login. For local testing with Keycloak:

Add to `application.yml` (or as environment variables):

```yaml
spring:
  security:
    oauth2:
      client:
        registration:
          keycloak:
            client-id:     smart-test-app
            client-secret: ""
            scope:         openid, profile
            authorization-grant-type: authorization_code
            redirect-uri: "{baseUrl}/login/oauth2/code/{registrationId}"
        provider:
          keycloak:
            issuer-uri: http://localhost:9000/realms/smart
```

Then visit http://localhost:8082/consent/portal and log in as `patient1`.

---

## SMART on FHIR server compatibility summary

| Server | JWT auth | Enforcement | Inbound sync | Setup effort |
|---|:---:|:---:|:---:|---|
| **SMART Health IT sandbox** (https://launch.smarthealthit.org) | ✅ | ✅ | ❌ (read-only) | Zero — public hosted |
| **HAPI FHIR JPA + Keycloak** (local Docker) | ✅ | ✅ | ✅ | ~30 min |
| **Epic sandbox** | ✅ | ✅ | ❌ | Epic App Orchard registration |
| **Cerner Ignite sandbox** | ✅ | ✅ | ❌ | Cerner dev portal registration |
| **IBM FHIR Server** | ❌ | ❌ | ❌ | Not compatible — different interceptor API |
| **Azure API for FHIR** | ❌ | ❌ | ❌ | Managed service — no plugin model |

---

## Useful test commands

```bash
# Health check
curl http://localhost:8082/actuator/health

# Check consent stats
curl -H "Authorization: Bearer <admin-token>" \
  http://localhost:8082/api/consent/admin/stats

# List consents for a patient
curl -H "Authorization: Bearer <clinician-token>" \
  http://localhost:8082/api/consent/patient/Patient/test-patient-1

# Tail application logs
docker-compose -f docker-compose.dev.yml logs -f app

# Check recent audit events in DB
docker exec ajfhir-dev-db psql -U ajfhir -d ajfhir_consent \
  -c "SELECT event_type, consent_decision, resource_type, recorded_at FROM consent_audit_event ORDER BY recorded_at DESC LIMIT 10;"
```
