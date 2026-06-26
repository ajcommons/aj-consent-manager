# AJ FHIR Consent Manager — Community Edition

**v1.0.2** · Java 21 · Spring Boot 3.3 · HAPI FHIR 7.4 · Apache License 2.0

[![DPG Badge](https://img.shields.io/badge/Digital_Public_Good-Nominee-3333AB)](https://digitalpublicgoods.net)
[![License: LGPL v3](https://img.shields.io/badge/License-LGPL_v3-blue.svg)](LICENSE)
[![Tests](https://img.shields.io/badge/tests-182_passing-brightgreen)](src/test)

SMART on FHIR consent enforcement for HAPI FHIR servers. Stores patient
consent decisions as FHIR R4 Consent resources, enforces them on every
incoming FHIR request via a deny-by-default interceptor, and provides a
patient-facing self-service portal for granting, editing, viewing, and
revoking consents.

Built for national Health Information Exchanges and hospital chains in
LMIC deployments. Directly implements the consent architecture mandated by
the **India National Digital Health Blueprint 2019** (Consent Manager-as-a-Service),
**Sri Lanka Digital Health Blueprint 2023** (§6.2.10), **Kenya Digital Health
Act 2023**, and the **Smart Africa Digital Health Blueprint 2024** (§3.5 —
covering 40 African Union member states).

**Project home:** https://open.akhester.com
**Enterprise Edition** (break-glass, compliance workflows, multi-tenant,
HIPAA BAA): https://platform.akhester.com · enterprise@ajcommons.org

---

## Why this exists

Every national FHIR platform needs a consent layer. Without it, any
application with a valid access token can read any patient record. The
three most widely deployed FHIR servers (HAPI, Azure API for FHIR,
Google Cloud Healthcare) provide no built-in consent enforcement.

The AJ FHIR Consent Manager fills this gap with:

- **Deny-by-default** — no consent record = access denied, no data returned
- **IHE ATNA audit trail** — every decision logged to local DB + FHIR AuditEvent
- **FHIR R4 Consent resource** — bidirectional sync with your HAPI server
- **Patient portal** — patients grant, edit, and revoke consents themselves
- **Epic, Cerner, Azure AD, Keycloak** — tested with all four, config only
- **Apache License 2.0** — embed in your HIE without your whole system becoming copyleft

---

## What it does

Every FHIR request passes through `ConsentEnforcementInterceptor` before
HAPI processes it. The interceptor:

1. Validates the Bearer JWT (RS256/RS384/PS256/ES256/RS512) via JWKS
2. Extracts the patient ID (from JWT claim or FHIR URL — Epic pattern)
3. Extracts the actor reference (client_id / azp / aud[0])
4. Runs a 4-stage consent decision cascade (see below)
5. Allows the request or throws `403 Forbidden`
6. Writes an IHE ATNA audit record asynchronously

---

## Consent decision cascade

```
Stage 1 — Actor-specific consent:
  Active record matching patient + actor + resource type + operation

Stage 2 — Patient-level fallback:
  Active record matching patient + resource type + operation (any actor)

Stage 3 — Clinician-level (user/ scope):
  Active record for actor, any patient, resource type + operation

Stage 4 — Backend service (system/ scope):
  Active record for actor, any patient, resource type + operation

No match → DENY (deny-by-default)
```

This implements the SMART v2.2 scope ladder and the Policy Decision Point
architecture required by the Sri Lanka DHP §6.2.10 and India NDHB.

---

## Quick start

```bash
git clone https://github.com/AKHester-Technologies/ajfhir-consent-manager.git
cd ajfhir-consent-manager
cp .env.example .env   # fill in DB_PASS, CONSENT_JWKS_URI, JWT_EXPECTED_ISSUER
docker-compose up -d
curl http://localhost:8082/actuator/health
```

Full installation guide: [docs/installation.md](docs/installation.md)

---

## Community Edition vs Enterprise Edition

| Feature | CE (this repo) | Enterprise |
|---|:---:|:---:|
| **Core enforcement** | | |
| Deny-by-default HAPI FHIR interceptor | ✅ | ✅ |
| `patient/` scope enforcement | ✅ | ✅ |
| `user/` scope enforcement (clinician-level) | ✅ | ✅ |
| `system/` scope enforcement (backend services) | ✅ | ✅ |
| Per-operation granularity (r / s / c / u / d) | ✅ | ✅ |
| Period validity (periodStart / periodEnd) | ✅ | ✅ |
| **JWT and auth** | | |
| RS256 / RS384 / RS512 / PS256 / ES256 | ✅ | ✅ |
| Dynamic JWKS with automatic key rotation | ✅ | ✅ |
| Multi-issuer (test Epic + Keycloak simultaneously) | ✅ | ✅ |
| RFC 7662 opaque token introspection | ✅ | ✅ |
| Epic · Cerner · Azure AD · Keycloak (config only) | ✅ | ✅ |
| **FHIR** | | |
| FHIR R4 Consent resource — bidirectional mapping | ✅ | ✅ |
| Outbound async sync to HAPI JPA | ✅ | ✅ |
| Inbound sync from direct FHIR writes | ✅ | ✅ |
| IHE ATNA AuditEvent on every decision | ✅ | ✅ |
| Source IP in AuditEvent.agent.network (BALP) | ✅ | ✅ |
| **Patient portal** | | |
| Dashboard — active consents + recent activity | ✅ | ✅ |
| Grant new consent | ✅ | ✅ |
| Edit existing consent | ✅ | ✅ |
| Revoke consent | ✅ | ✅ |
| Full audit history | ✅ | ✅ |
| **REST API** | | |
| Full CRUD with role-based access (CLINICIAN / ADMIN / SYSTEM) | ✅ | ✅ |
| On-demand evaluate endpoint | ✅ | ✅ |
| RFC 7807 error responses | ✅ | ✅ |
| Consent lifecycle webhooks (POST on create / update / revoke) | ✅ | ✅ |
| **Emergency access** | | |
| Break-glass JWT claim parsed and audited | ✅ | ✅ |
| Automatic emergency access override | — | ✅ |
| Break-glass compliance review workflow | — | ✅ |
| **Compliance** | | |
| Compliance audit report export (PDF / CSV) | — | ✅ |
| Consent policy approval workflow | — | ✅ |
| Patient notification on change (email / SMS) | — | ✅ |
| Proxy / guardian consent (parent for minor) | — | ✅ |
| **Scale and deployment** | | |
| Docker Compose + two-stage Dockerfile | ✅ | ✅ |
| Multi-tenant with row-level data isolation | — | ✅ |
| Prometheus metrics + Grafana dashboards | — | ✅ |
| High-availability configuration guide | — | ✅ |
| **Commercial** | | |
| Apache License 2.0 — free to embed and self-host | ✅ | — |
| HIPAA Business Associate Agreement | — | ✅ |
| SLA-backed support + dedicated CSM | — | ✅ |

---

## Requirements

- Java 21 (OpenJDK or Eclipse Temurin)
- PostgreSQL 15+
- Maven 3.9+ (build only — not needed for Docker)

---

## Configuration

### Minimum required variables

```bash
DB_PASS=<openssl rand -hex 32>
CONSENT_JWKS_URI=https://your-auth-server/oauth2/jwks
JWT_EXPECTED_ISSUER=https://your-auth-server
```

### EHR connector examples

**Epic:**
```bash
CONSENT_JWKS_URI=https://fhir.epic.com/interconnect-fhir-oauth/.well-known/jwks
JWT_EXPECTED_ISSUER=https://fhir.epic.com/interconnect-fhir-oauth
CONSENT_PATIENT_CLAIM=    # blank — patient ID extracted from URL
```

**Cerner:**
```bash
CONSENT_JWKS_URI=https://authorization.cerner.com/tenants/<tenant>/oauth2/.well-known/jwks
JWT_EXPECTED_ISSUER=https://authorization.cerner.com/tenants/<tenant>/oidc
CONSENT_ACTOR_CLAIM=azp
# Note: iss uses /oidc path, JWKS uses /oauth2 path — they are different
```

**Azure Health Data Services:**
```bash
CONSENT_JWKS_URI=https://login.microsoftonline.com/<tenant>/discovery/v2.0/keys
JWT_EXPECTED_ISSUER=https://login.microsoftonline.com/<tenant>/v2.0
```

Full configuration reference: [docs/configuration.md](docs/configuration.md)

---

## REST API

All endpoints require a Bearer token. Roles from JWT `roles` claim.

| Method | Path | Roles | Description |
|---|---|---|---|
| `POST` | `/api/consent` | CLINICIAN, ADMIN | Create a consent record |
| `GET` | `/api/consent/patient/{patientId}` | CLINICIAN, ADMIN | List consents for a patient |
| `GET` | `/api/consent/{id}` | CLINICIAN, ADMIN | Get one record |
| `PUT` | `/api/consent/{id}` | CLINICIAN, ADMIN | Update a record |
| `POST` | `/api/consent/{id}/revoke` | CLINICIAN, ADMIN | Revoke a record |
| `POST` | `/api/consent/evaluate` | SYSTEM, ADMIN | On-demand consent decision |
| `GET` | `/api/consent/admin/org/{orgId}` | ADMIN | List by organisation |
| `GET` | `/api/consent/admin/stats` | ADMIN | Aggregate counts (no PHI) |

Errors follow RFC 7807. Concurrent update conflicts return `409 Conflict`.

Full API reference: [docs/api-reference.md](docs/api-reference.md)

---

## Patient portal

Patients authenticate via OAuth2 and access `/consent/portal`.

| Page | Path | Description |
|---|---|---|
| Dashboard | `/consent/portal` | Active consents and recent activity |
| Grant | `/consent/portal/grant` | Grant access to a new application |
| Edit | `/consent/portal/edit/{id}` | Narrow scope or shorten expiry |
| History | `/consent/portal/history` | Full consent and audit history |
| Detail | `/consent/portal/history/{id}` | Single consent with audit events |
| Revoke | `/consent/portal/revoke/{id}` | Revocation confirmation |

Ownership is enforced on every portal endpoint — a patient cannot access
another patient's records through any URL.

---

## FHIR server compatibility

The Consent Manager is a HAPI FHIR interceptor.

| FHIR server | Enforcement | Inbound sync | Notes |
|---|:---:|:---:|---|
| **HAPI FHIR JPA** | ✅ | ✅ | Full support |
| **HAPI FHIR plain server** | ✅ | ❌ | Enforcement works; inbound sync is JPA-only |
| **Cerner Millennium** | ⚠️ | ❌ | Deploy HAPI as a proxy in front of Cerner |
| **IBM FHIR Server** | ❌ | ❌ | Different interceptor API — not compatible |
| **Azure API for FHIR** | ❌ | ❌ | Managed service — no plugin model |
| **Google Cloud Healthcare FHIR** | ❌ | ❌ | Managed service — no plugin model |

---

## Open standards

| Standard | Implementation |
|---|---|
| HL7 FHIR R4 Consent | Bidirectional mapping — `ConsentFhirMapper` |
| SMART on FHIR v2 | patient/ · user/ · system/ scopes — `TokenClaimsExtractor` |
| IHE ATNA (ITI-20) | `ConsentAuditService` + `FhirAuditEventWriter` (DICOM 110110) |
| IHE ATNA BALP | `AuditEvent.agent.network` with source IP |
| OAuth 2.0 / OIDC | Spring Security OAuth2 Resource Server |
| RFC 7662 | Opaque token introspection |
| RFC 7807 | Problem Details error responses |

---

## Database schema

Flyway runs automatically on startup.

| Migration | Description |
|---|---|
| `V1__initial_consent_schema.sql` | Core tables: `consent_record`, `consent_audit_event` |
| `V2__user_context_and_scope_context.sql` | `scope_context` column for SMART v2.2 scope ladder |
| `V3__sandbox_seed_data.sql` | Test data — excluded by default in production |

---

## Tests

```bash
mvn test
```

182 tests · 11 test classes · 0 disabled.

Coverage includes: consent decision algorithm, all FHIR operation types,
JWT extraction (RS256/PS256/ES256/opaque), FHIR R4 Consent mapping,
portal controller, REST API mock MVC, audit service, exception handler,
break-glass audit recording, and a full integration test suite.

See [TESTING.md](TESTING.md) for four test modes: unit, SMART sandbox,
local Keycloak, and real EHR sandboxes (Epic, Cerner).

---

## Project structure

```
src/main/java/com/ajfhir/consent/
├── audit/          ConsentAuditService, FhirAuditEventWriter
├── config/         ConsentSecurityConfig, ConsentManagerConfig, ConsentManagerProperties
├── controller/     ConsentApiController, ConsentExceptionHandler
├── dto/            Request/response DTOs
├── interceptor/    ConsentEnforcementInterceptor, TokenClaimsExtractor
├── model/          ConsentRecord, ConsentAuditEvent
├── portal/         ConsentPortalController
├── repository/     ConsentRecordRepository, ConsentAuditEventRepository
└── service/        ConsentService, ConsentFhirMapper, ConsentWebhookService
```

---

## Documentation

| Document | Description |
|---|---|
| [docs/installation.md](docs/installation.md) | All installation paths: Docker, source, Kubernetes |
| [docs/configuration.md](docs/configuration.md) | Every environment variable with defaults and production guidance |
| [docs/api-reference.md](docs/api-reference.md) | Full REST API with request/response examples |
| [docs/deployment.md](docs/deployment.md) | nginx, TLS, secrets, HA, logging, monitoring |
| [docs/architecture.md](docs/architecture.md) | Decision cascade, interceptor model, audit pipeline |
| [TESTING.md](TESTING.md) | Four test modes from unit tests to real EHR sandboxes |
| [SECURITY.md](SECURITY.md) | Vulnerability reporting, security scope, deployment requirements |
| [PRIVACY.md](PRIVACY.md) | Data minimisation, subject rights, retention, PDPA/GDPR/HIPAA |
| [CONTRIBUTING.md](CONTRIBUTING.md) | CLA, code standards, pull request process |
| [COMMERCIAL.md](COMMERCIAL.md) | Enterprise Edition features and licensing |
| [CHANGELOG.md](CHANGELOG.md) | Version history |

---

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md). All contributors must sign the
Contributor Licence Agreement before their first pull request is merged.
This preserves the ability to offer the dual-licence commercial model
alongside Apache License 2.0.

Report security vulnerabilities privately to **security@ajfhir.org** —
do not open a public GitHub issue.

---

## National digital health blueprint alignment

This software directly implements consent requirements from five national
frameworks:

| Country / Framework | Requirement | Status |
|---|---|---|
| India NDHB 2019 | Consent Manager-as-a-Service building block | ✅ This IS that component |
| Sri Lanka DHP 2023 §6.2.10 | Policy Information / Decision / Enforcement | ✅ Implemented |
| Kenya Digital Health Act 2023 | Patient consent + emergency carve-out | ✅ Implemented |
| Smart Africa Blueprint 2024 §3.5 | National consent management system (40 countries) | ✅ Implemented |
| Bangladesh Digital Health Strategy 2023–27 | HIE consent framework | ✅ Aligned |

Full mapping: see [CONSENT_MULTI_COUNTRY_BLUEPRINT_MAPPING.md](docs/) in releases.

---

## Community

- **Discussions:** https://github.com/AKHester-Technologies/ajfhir-consent-manager/discussions
- **Issues:** https://github.com/AKHester-Technologies/ajfhir-consent-manager/issues
- **Contributors:** [CONTRIBUTORS.md](CONTRIBUTORS.md)
- **Mailing list:** community@ajcommons.org

## Licence

Apache License 2.0 — see [LICENSE](LICENSE) and [COPYING.LESSER](COPYING.LESSER)

Copyright 2026 AJCommons.org · https://open.akhester.com · legal@ajfhir.org

For commercial licences (proprietary modifications, Enterprise Edition,
HIPAA BAA): **enterprise@ajcommons.org** · https://platform.akhester.com

> **Healthcare disclaimer:** This software is a technical tool for implementing
> consent enforcement. It is not a substitute for legal advice on healthcare data
> regulations, and deployers are responsible for ensuring their use of this
> software complies with applicable laws including GDPR, HIPAA, DISHA, PDPA,
> and the Kenya Digital Health Act. See [PRIVACY.md](PRIVACY.md).
