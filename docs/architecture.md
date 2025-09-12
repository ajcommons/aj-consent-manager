<!--
  AJ FHIR Consent Manager — Community Edition
  Copyright 2026 AKHester Technologies (ajfhir.org)
  LGPL v3.0 — https://www.gnu.org/licenses/lgpl-3.0.html
-->

# Architecture — AJ FHIR Consent Manager

This document explains how the Consent Manager works internally: the interceptor
model, the 4-stage decision cascade, the audit pipeline, the FHIR sync model,
and how it maps to the national digital health blueprint architectures it implements.

---

## Overview

The Consent Manager is a **HAPI FHIR interceptor library**, not a standalone
FHIR server. It runs inside your existing HAPI FHIR deployment and intercepts
every incoming request before HAPI processes it.

```
SMART App / EHR / Backend Service
         │
         │  Bearer JWT
         ▼
┌─────────────────────────────────────────┐
│  AJ FHIR Consent Manager               │
│                                         │
│  1. TokenClaimsExtractor               │
│     └── Validate JWT (Nimbus JOSE)     │
│     └── Extract patient + actor         │
│                                         │
│  2. ConsentEnforcementInterceptor       │
│     └── ConsentService.evaluate()      │
│         └── 4-stage decision cascade   │
│     └── ConsentAuditService (async)    │
│         └── consent_audit_event table  │
│         └── FHIR AuditEvent (async)    │
│                                         │
│  3. PERMIT → request proceeds          │
│     DENY   → 403 Forbidden             │
└─────────────────────────────────────────┘
         │
         │  (only if PERMIT)
         ▼
HAPI FHIR JPA  — FHIR R4 data store
```

The interception point is `Pointcut.SERVER_INCOMING_REQUEST_PRE_HANDLED` —
the earliest possible hook in HAPI's request lifecycle, before any FHIR
resource is read from the database.

---

## Blueprint architecture mapping

The Consent Manager implements the Policy Information / Policy Decision /
Policy Enforcement (PIP/PDP/PEP) pattern mandated by the Sri Lanka Digital
Health Blueprint §6.2.10 and the India National Digital Health Blueprint 2019.

```
Blueprint concept          →   Consent Manager implementation
─────────────────────────────────────────────────────────────
Policy Information Point   →   consent_record table
                               (stores patient directives)

Policy Decision Point      →   ConsentService.evaluate()
                               (4-stage cascade, returns PERMIT or DENY)

Policy Enforcement Point   →   ConsentEnforcementInterceptor
                               (throws 403 on DENY before HAPI reads data)

Audit log                  →   consent_audit_event table
                               + FHIR AuditEvent (IHE ATNA DICOM 110110)
```

---

## The 4-stage consent decision cascade

`ConsentService.evaluate()` runs four query stages in order, returning the
first matching consent record. If no stage produces a match, the request
is denied (deny-by-default).

```
Stage 1 — Actor-specific patient consent
  Query: patient_id = :patientId
         AND actor_reference = :actorRef
         AND status = active
  Matches: An explicit consent for this patient + this app combination.
  Example: "Patient/p-123 grants Device/my-epic-app read access to Observation"

Stage 2 — Patient-level fallback (any actor)
  Query: patient_id = :patientId
         AND actor_reference IS NULL or blank
         AND status = active
  Matches: A patient-wide consent not tied to a specific app.
  Example: "Patient/p-123 permits any authorised app to read Observation"

Stage 3 — Clinician-level (user/ scope)
  Query: actor_reference = :actorRef
         AND scope_context = 'user'
         AND patient_id IS NULL
         AND status = active
  Matches: A clinician-level consent — this actor may access any patient.
  Example: "Device/clinic-system can read all patients' Observations"
  Used for: SMART v2.2 user/ scopes, Cerner practitioner access

Stage 4 — Backend service (system/ scope)
  Query: actor_reference = :actorRef
         AND scope_context = 'system'
         AND patient_id IS NULL
         AND status = active
  Matches: A backend service consent — system access to any patient.
  Example: "Device/analytics-pipeline can read all patients' Observations"
  Used for: Bulk export, analytics pipelines, SMART backend services

No match → DENY (deny-by-default)
```

Each stage also filters for:
- `record.isEffective()` — status=active AND today within periodStart/periodEnd (UTC)
- `record.coversResource(resourceType)` — resourceClasses empty (wildcard) or matches
- `record.coversOperation(operation)` — permittedOperations empty (wildcard) or letter matches

---

## SMART scope ladder

The cascade implements the SMART v2.2 scope ladder. The scope context of a
consent record is stored in the `scope_context` column:

| scope_context | patient_id | Meaning |
|---|---|---|
| `patient` | Set | Consent tied to one specific patient |
| `user` | NULL | Clinician-level access to any patient |
| `system` | NULL | Backend service access to any patient |

This maps directly to SMART on FHIR v2.2 scope prefixes:
- `patient/Observation.rs` → stage 1 or 2 (patient-specific)
- `user/Observation.rs` → stage 3 (clinician-level)
- `system/Observation.rs` → stage 4 (backend service)

---

## FHIR operation mapping

The interceptor maps HAPI's `RestOperationTypeEnum` to SMART v2.2 operation
letters for consent matching:

| HAPI operation | FHIR operation | SMART letter |
|---|---|---|
| READ, VREAD, HISTORY_INSTANCE | READ | `r` |
| SEARCH_TYPE, SEARCH_SYSTEM | SEARCH | `s` |
| CREATE | CREATE | `c` |
| UPDATE, PATCH | UPDATE | `u` |
| DELETE | DELETE | `d` |
| Other | OTHER | (always permitted) |

A consent record with `permittedOperations = "rs"` permits read and search
but not create, update, or delete.

---

## JWT extraction pipeline

`TokenClaimsExtractor.extract(token)` processes a Bearer token:

```
1. Try each configured JWT processor in order
   (primary processor + one per trusted issuer in multi-issuer config)
   │
   ├── Validate signature (RSA, EC key families)
   ├── Validate expiry (exp), not-before (nbf)
   ├── Validate issuer (iss) — if JWT_EXPECTED_ISSUER set
   ├── Validate audience (aud) — if JWT_EXPECTED_AUDIENCE set
   └── Extract claims → TokenClaims record

2. If all JWT processors fail AND introspection URI is configured:
   → RFC 7662 POST to introspection endpoint
   → Parse active=true
   → Extract patient + actor claims

3. If all fail → throw TokenExtractionException → 401 Unauthorized

TokenClaims record:
  patientId        String  — e.g. "Patient/p-123" (empty for Epic)
  actorReference   String  — e.g. "Device/my-app"
  purposeOfUse     String  — e.g. "TREATMENT", "EMERGENCY"
  breakGlass       boolean — emergency override claim (CE: always audited, never overrides)
  emergencyReason  String  — reason provided with break-glass claim
```

**Actor resolution priority order:**
1. Configured `CONSENT_ACTOR_CLAIM` (default: `client_id`)
2. `azp` claim (Keycloak, some SMART servers)
3. `aud[0]` when it looks like a client ID (not a URL) — Epic pattern
4. `sub` — last resort, with warning log
5. `"UNKNOWN"` sentinel — triggers deny-by-default

---

## Audit pipeline

Every consent decision triggers an async audit write:

```
ConsentEnforcementInterceptor
    │
    └── consentService.evaluate() → ConsentDecisionResult
    │
    └── auditService.recordDecision() [via @Async consentAsyncExecutor]
        │
        ├── Write consent_audit_event row (synchronous within async task)
        │   Fields: event_type, action, outcome, patient_id, agent_id,
        │           resource_type, http_method, consent_decision,
        │           purpose_of_use, source_ip, recorded_at
        │
        └── fhirWriter.writeFhirAuditEvent() [@Transactional]
            └── Build FHIR AuditEvent:
                    type: DICOM 110110 (Patient Record)
                    action: E (Execute)
                    outcome: 0=permit / 4=deny
                    agent.who: actorReference
                    agent.network.address: source IP (IHE ATNA BALP)
                    entity[0]: patient reference (type=Person, role=Patient)
                    entity[1]: consent record reference
            └── POST to HAPI FHIR /AuditEvent
            └── Store returned fhir_audit_event_id in local row
```

**Non-fatal design:** If the FHIR AuditEvent write fails, the local
`consent_audit_event` row is preserved. The FHIR write failure is logged
as WARN but does not affect the consent decision or the FHIR request.

**Async queue:** The `consentAsyncExecutor` has core=4, max=16 threads and
queue capacity=200. Under extreme load, audit tasks beyond the queue capacity
are rejected (logged as ERROR). This does not affect the consent decision —
only the async write.

---

## FHIR Consent resource sync

`ConsentFhirSyncService` keeps the local `consent_record` table in sync with
FHIR R4 Consent resources on the HAPI FHIR server.

**Outbound (create/update/revoke via REST API):**
```
ConsentService.create/update/revoke()
    └── consentRepo.save()  ← local DB first
    └── fhirSync.syncToFhir() [@Async]
        └── ConsentFhirMapper.toFhir()  ← map to FHIR R4 Consent resource
        └── HAPI FHIR: PUT /Consent/<fhirId> (conditional create if new)
        └── Store returned fhirConsentId in consent_record.fhir_consent_id
```

**Inbound (FHIR write to /Consent directly):**
```
Any POST/PUT to /fhir/Consent/**
    └── ConsentFhirWriteInterceptor (STORAGE_POSTCOMMIT hook)
        └── ConsentFhirMapper.fromFhir()  ← map from FHIR R4 Consent
        └── consentRepo.save()  ← write to local table
```

**Custom FHIR extensions used:**
- `http://ajfhir.org/fhir/StructureDefinition/consent-regulatory-basis` — stores GDPR/HIPAA/DISHA basis
- `http://ajfhir.org/fhir/StructureDefinition/consent-scope-values` — stores SMART scope strings

These use the `http://ajfhir.org/fhir/` namespace — not the reserved
`http://hl7.org/fhir/` namespace — avoiding FHIR validator rejection.

---

## Security filter chains

Four Spring Security filter chains handle authentication for different paths:

| Chain | Paths | Auth | Session |
|---|---|---|---|
| FHIR API | `/fhir/**` | Stateless JWT | None |
| REST API | `/api/**` | Stateless JWT + `roles` claim | None |
| Patient portal | `/consent/**`, `/login/**` | Session-based OAuth2 | IF_REQUIRED |
| Actuator | `/actuator/**` | Stateless JWT + ADMIN role | None |

CSRF is enabled for the patient portal (session-based). CSRF is disabled for
the stateless FHIR and REST API paths. The actuator health endpoint is public
(for load balancer health checks); all other actuator endpoints require ADMIN.

---

## Patient portal data isolation

The patient portal (`ConsentPortalController`) resolves the patient ID from
the authenticated OAuth2 session and applies it as a filter on every database
query. The pattern is consistent across all six portal actions:

```java
String patientId = resolvePatientId(user);  // from OAuth2 session
consentService.findById(id)
    .filter(r -> patientId.equals(r.getPatientId()))  // ownership check
    .map(...)
    .orElse(ResponseEntity.notFound().build());  // 404, not 403
```

Returning 404 rather than 403 on unauthorised access prevents an attacker
from confirming whether a consent record exists for a given patient ID.

---

## Break-glass emergency access (Community Edition)

When a JWT contains `break_glass: true`:

1. `ConsentEnforcementInterceptor` detects `claims.breakGlass() == true`
2. `auditService.recordEmergencyAttempt()` writes a `break-glass-attempt`
   audit record with `outcome=8` (serious failure), `purpose_of_use=EMERGENCY`
3. A `WARN` log is emitted — the attempt is never silently dropped
4. A `403 ForbiddenOperationException` is thrown with a clear, actionable message

**CE does not grant automatic emergency access.** This is intentional —
automatic override without a compliance review workflow cannot be safely
deployed in open source. The Enterprise Edition adds automatic override
with a post-hoc compliance review process.

---

## Component index

| Class | Package | Role |
|---|---|---|
| `ConsentEnforcementInterceptor` | `interceptor` | HAPI hook — deny-by-default gate |
| `TokenClaimsExtractor` | `interceptor` | JWT validation + claim extraction |
| `ConsentFhirWriteInterceptor` | `interceptor` | Inbound FHIR Consent sync |
| `ConsentService` | `service` | Business logic — CRUD + 4-stage evaluate |
| `ConsentFhirMapper` | `service` | FHIR R4 Consent ↔ ConsentRecord |
| `ConsentFhirSyncService` | `service` | Outbound FHIR sync |
| `ConsentWebhookService` | `service` | Lifecycle webhooks (async) |
| `ConsentAuditService` | `audit` | Async audit record writer |
| `FhirAuditEventWriter` | `audit` | FHIR AuditEvent (IHE ATNA BALP) |
| `ConsentRecord` | `model` | JPA entity — consent decisions |
| `ConsentAuditEvent` | `model` | JPA entity — audit trail |
| `ConsentRecordRepository` | `repository` | Consent queries (all parameterised) |
| `ConsentApiController` | `controller` | REST API (CLINICIAN / ADMIN / SYSTEM) |
| `ConsentPortalController` | `portal` | Patient self-service UI |
| `ConsentExceptionHandler` | `controller` | RFC 7807 error responses |
| `ConsentSecurityConfig` | `config` | Four Spring Security chains |
| `ConsentManagerConfig` | `config` | FHIR context, async executor, beans |
| `ConsentManagerProperties` | `config` | All `@ConfigurationProperties` |
