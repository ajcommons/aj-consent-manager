# Privacy Policy — AJ FHIR Consent Manager

**Version:** 1.0 · **Date:** June 2026
**Contact:** privacy@ajfhir.org

---

## What this software is

The AJ FHIR Consent Manager is a **HAPI FHIR interceptor** that enforces patient
consent on every FHIR request. It does not operate independently — it runs inside
a HAPI FHIR server operated by a healthcare provider.

The healthcare provider deploying this software is the **data controller**.
AKHester Technologies (the software publisher) is **not** a data controller for
any patient data processed by deployments of this software.

---

## 1. Data minimisation
*DPGA Indicator 7 — Is this the minimum PII required for the solution to function?*

Yes. The Consent Manager processes only the minimum PII needed to enforce consent:

| Data element | Source | Purpose |
|---|---|---|
| Patient ID | JWT claim or FHIR URL | Identify which consent records apply |
| Actor reference (client_id) | JWT claim | Identify which application is requesting access |
| Resource type | FHIR request | Evaluate consent scope |
| FHIR operation (READ/WRITE etc.) | FHIR request | Evaluate permitted operations |
| Source IP address | HTTP request | IHE ATNA audit trail (SEC-4) |
| Consent decision (PERMIT/DENY) | Computed | Audit trail record |

The Consent Manager does **not** read, store, or log clinical content — it only
evaluates whether access should be permitted, then steps aside. The actual FHIR
resource (the patient record, observation, etc.) is never read by this software.

---

## 2. User consent communication
*DPGA Indicator 7 — How does the solution communicate PII collection to users?*

The Consent Manager is infrastructure software — patients do not interact with it
directly. Patients interact with:

- **Their healthcare provider** who deploys this software and is responsible for
  informing patients about data access controls under applicable law (GDPR, HIPAA,
  DISHA, etc.)
- **The patient portal** (`/consent/portal`) where patients can view, grant, edit,
  and revoke consent records. The portal displays what data each application can
  access and for how long.

The patient portal requires OAuth2 authentication (patients log in via their
healthcare provider's identity provider). Access to another patient's consent
records is technically impossible — each portal session is scoped to the
authenticated patient's own consent records only.

---

## 3. Data usage transparency
*DPGA Indicator 7 — Privacy policy, consent management procedures, subject requests*

**Why PII is processed:** Solely to evaluate whether a specific FHIR request by
a specific application for a specific patient should be permitted or denied,
and to write an IHE ATNA audit record of that decision.

**Consent management:** The FHIR R4 Consent resource lifecycle (create, update,
revoke) is managed via the REST API (`/api/consent/**`) and the patient portal.
Every consent record stores: patient ID, actor reference, permitted resource
classes, permitted operations, validity period, regulatory basis, and status.

**Subject requests:** Patients can exercise their rights (access, correction,
deletion) via the patient portal or by contacting the deploying healthcare
provider. The deploying provider is the data controller and is responsible for
handling subject requests under applicable law.

The Consent Manager provides the technical mechanism:
- **View:** `GET /api/consent/patient/{patientId}`
- **Revoke:** `POST /api/consent/{id}/revoke`
- **Delete (admin):** direct database deletion by the deployer

---

## 4. Privacy-by-design and data deletion
*DPGA Indicator 7 — Mechanisms to delete PII data*

**Deletion mechanisms provided:**

1. **Consent revocation** — sets status to `inactive` via `POST /api/consent/{id}/revoke`.
   Revoked consents are retained for audit trail purposes (required by IHE ATNA and
   most health record retention laws). Deployers should define a retention period
   and purge:
   ```sql
   DELETE FROM consent_record WHERE status = 'inactive'
     AND updated_at < NOW() - INTERVAL '7 years';
   ```

2. **Audit event retention** — `consent_audit_event` table. Deployers set retention:
   ```sql
   DELETE FROM consent_audit_event WHERE created_at < NOW() - INTERVAL '7 years';
   ```

3. **Complete patient deletion** — for right-to-erasure requests:
   ```sql
   DELETE FROM consent_audit_event WHERE patient_id = :patientId;
   DELETE FROM consent_record WHERE patient_id = :patientId;
   ```

**Privacy-by-design features:**
- Deny-by-default — no consent record = access denied, no data returned
- Patient IDs are never echoed in DENY error messages (SEC-7)
- Log injection prevention — patient IDs and resource names are sanitised before
  logging (`\n`, `\r`, `\t` escaped)
- Free-text fields (consent notes, revocation reasons) are HTML-sanitised before
  storage (SEC-12)

---

## 5. Access controls and data governance
*DPGA Indicator 7 — Which components access PII and what controls are in place*

| Component | PII accessed | Access control |
|---|---|---|
| `ConsentEnforcementInterceptor` | Patient ID, actor ref, resource type | Runs inside HAPI FHIR — network-level access to HAPI controls who reaches it |
| `ConsentService` | All consent record fields | Called only by the interceptor and REST API (authenticated) |
| `consent_record` table | Patient ID, actor ref, scope, period | PostgreSQL RBAC — `ajfhir` DB user only; TLS to PostgreSQL recommended |
| `consent_audit_event` table | Patient ID, actor ref, decision, source IP | Same DB controls |
| Patient portal (`/consent/portal`) | Patient's own consent records only | OAuth2 login required; session scoped to authenticated patient |
| REST API (`/api/consent/**`) | All records (admin) or patient-specific | JWT with `ROLE_CLINICIAN`, `ROLE_ADMIN`, or `ROLE_SYSTEM` required |

**Encryption:** All HTTP endpoints must be placed behind a TLS-terminating reverse
proxy (documented in SECURITY.md). PostgreSQL connections should use TLS.
The software does not store credentials — JWT validation uses the deployer's
JWKS endpoint (remote key rotation supported).

---

## 6. Applicable laws

This software is designed to support compliance with:
- **GDPR / EHDS (EU)** — purpose limitation, data minimisation, consent, deletion
- **HIPAA (US)** — audit trail, access control, minimum necessary principle
- **DISHA (India)** — consent lifecycle, data sovereignty
- **PDPA (Sri Lanka)** — consent, access control, subject rights
- **HTI-1 / TEFCA (US)** — SMART on FHIR, consent interoperability
- **My Health Record Act (Australia)** — consent management, audit trail

Compliance with applicable law is the responsibility of the deploying organisation.
This software provides technical mechanisms; governance is the deployer's responsibility.

---

## 7. Contact

Privacy questions about this software: **privacy@ajfhir.org**
Privacy questions about a specific deployment: contact the deploying healthcare provider.
