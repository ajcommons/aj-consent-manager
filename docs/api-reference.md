# API Reference — AJ FHIR Consent Manager

Base URL: `http://localhost:8082` (adjust for your deployment)

All REST API endpoints require a Bearer token in the `Authorization` header.
Roles are derived from the `roles` claim in the JWT. Error responses follow
RFC 7807 (ProblemDetail).

---

## Authentication

Two authentication layers are used:

**FHIR enforcement path** (`/fhir/**`): accepts any valid Bearer JWT.
The `ConsentEnforcementInterceptor` evaluates the consent for the requesting
patient and actor — no specific `roles` claim required.

**REST API** (`/api/consent/**`): requires a Bearer JWT with a `roles` claim
containing `CLINICIAN`, `ADMIN`, or `SYSTEM`. Use a service account token
from your own auth server, not the patient's SMART access token.

```json
{ "roles": ["CLINICIAN"] }
```

---

## Consent records

### Create a consent record

```
POST /api/consent
Authorization: Bearer <token>
Content-Type: application/json
Roles required: CLINICIAN, ADMIN
```

**Request body:**

```json
{
  "patientId":       "Patient/patient-123",
  "actorReference":  "Device/my-smart-app",
  "provisionType":   "permit",
  "resourceClasses": ["Observation", "Patient"],
  "scopeValues":     ["patient/Observation.rs", "patient/Patient.rs"],
  "periodStart":     "2026-01-01",
  "periodEnd":       "2026-12-31",
  "scopeContext":    "patient",
  "regulatoryBasis": "GDPR Art.9",
  "organisationId":  "org-001",
  "note":            "Patient consented verbally during consultation"
}
```

| Field | Required | Values | Description |
|---|---|---|---|
| `patientId` | No* | `Patient/{id}` | FHIR Patient reference. Null for `user/` or `system/` context records. |
| `actorReference` | No | `Device/{id}` | The OAuth2 client that receives consent. Null = any actor. |
| `provisionType` | **Yes** | `permit`, `deny` | Whether to grant or deny access. |
| `resourceClasses` | No | FHIR resource type names | Empty = all resource types (wildcard). |
| `scopeValues` | No | SMART scope strings | Derives `permittedOperations` automatically. |
| `periodStart` | No | `YYYY-MM-DD` | Consent valid from. Null = no start restriction. |
| `periodEnd` | No | `YYYY-MM-DD` | Consent valid until. Null = no end restriction. |
| `scopeContext` | No | `patient`, `user`, `system` | Derived automatically from `patientId` if omitted. |
| `regulatoryBasis` | No | Free text | Legal basis — `GDPR Art.9`, `HIPAA §164.508`, `DISHA §4.2`, etc. |
| `organisationId` | No | Free text | Organisation that recorded this consent. |
| `note` | No | Free text (max 1024 chars) | Clinical context. HTML stripped before storage. |

*`patientId` is required for `patient` scope context records.

**Response `201 Created`:**

```json
{
  "id":              42,
  "patientId":       "Patient/patient-123",
  "actorReference":  "Device/my-smart-app",
  "provisionType":   "permit",
  "status":          "active",
  "resourceClasses": ["Observation", "Patient"],
  "permittedOperations": "rs",
  "periodStart":     "2026-01-01",
  "periodEnd":       "2026-12-31",
  "regulatoryBasis": "GDPR Art.9",
  "createdAt":       "2026-06-16T08:30:00Z",
  "updatedAt":       "2026-06-16T08:30:00Z"
}
```

---

### Get consents for a patient

```
GET /api/consent/patient/{patientId}
Authorization: Bearer <token>
Roles required: CLINICIAN, ADMIN
Query params:  ?activeOnly=true  (optional — default false)
```

Returns all consent records for the patient, newest first.
`CLINICIAN` callers can only retrieve records where `patientId` matches
their own JWT `sub` claim. `ADMIN` can retrieve any patient's records.

**Response `200 OK`:** array of consent record views (same shape as create response).

---

### Get one consent record by ID

```
GET /api/consent/{id}
Authorization: Bearer <token>
Roles required: CLINICIAN, ADMIN
```

Returns `404 Not Found` if the record does not exist or the caller is not
authorised for it (prevents resource existence oracle attacks).

---

### Get one consent record by FHIR ID

```
GET /api/consent/fhir/{fhirId}
Authorization: Bearer <token>
Roles required: CLINICIAN, ADMIN
```

Looks up by the FHIR Consent logical ID (e.g. `Consent/abc-123`).

---

### Update a consent record

```
PUT /api/consent/{id}
Authorization: Bearer <token>
Content-Type: application/json
Roles required: CLINICIAN, ADMIN
```

All fields are optional — only supplied fields are updated.

```json
{
  "provisionType":   "deny",
  "resourceClasses": ["Observation"],
  "periodEnd":       "2026-06-30",
  "note":            "Patient narrowed scope after review"
}
```

Returns `404` if not found or not authorised. Returns `409 Conflict` if
another request updated the record concurrently (retry the request).

---

### Revoke a consent record

```
POST /api/consent/{id}/revoke
Authorization: Bearer <token>
Roles required: CLINICIAN, ADMIN
Query params:  ?reason=Patient+requested+revocation  (optional)
```

Sets status to `inactive`. The record is retained for audit trail purposes.
Revocation takes effect immediately — subsequent FHIR requests that matched
this consent will be denied.

**Response `200 OK`:** the updated consent record with `status: "inactive"`.

---

### Evaluate consent (on-demand)

```
POST /api/consent/evaluate
Authorization: Bearer <token>
Roles required: SYSTEM, ADMIN
Query params (all required unless noted):
  patientId      — FHIR Patient reference
  actorReference — Device reference
  resourceType   — FHIR resource type name
  httpMethod     — GET, POST, PUT, DELETE (default: GET)
  fhirOperation  — READ, SEARCH, CREATE, UPDATE, DELETE (optional — derived from httpMethod if absent)
  purposeOfUse   — TREATMENT, PAYMENT, RESEARCH (default: TREATMENT)
```

Example:

```bash
curl -X POST "http://localhost:8082/api/consent/evaluate" \
  -H "Authorization: Bearer $TOKEN" \
  -G \
  --data-urlencode "patientId=Patient/patient-123" \
  --data-urlencode "actorReference=Device/my-app" \
  --data-urlencode "resourceType=Observation" \
  --data-urlencode "httpMethod=GET"
```

**Response `200 OK`:**

```json
{
  "permitted":       true,
  "consentRecordId": 42,
  "provisionType":   "permit",
  "reason":          "provision.type=permit · Observation in provision.class · operation=READ in permitted_operations=rs · status=active · period valid",
  "regulatoryBasis": "GDPR Art.9"
}
```

When `permitted` is `false`, `consentRecordId` will be null and `reason`
will be a generic message (patient ID is never echoed in deny messages).

---

## Admin endpoints

### List consents by organisation

```
GET /api/consent/admin/org/{orgId}
Authorization: Bearer <token>
Roles required: ADMIN
Query params:  ?page=0&size=50  (max size: 200)
```

Returns paginated consent records for an organisation.

---

### Statistics

```
GET /api/consent/admin/stats
Authorization: Bearer <token>
Roles required: ADMIN
```

**Response `200 OK`:**

```json
{
  "activeConsents":   142,
  "inactiveConsents": 38,
  "totalDecisions":   4821
}
```

No patient identifiers are included in stats responses.

---

## FHIR enforcement path

```
ANY /fhir/**
Authorization: Bearer <token>
```

Every request to `/fhir/**` passes through `ConsentEnforcementInterceptor`
before HAPI processes it. The interceptor:

1. Extracts patient ID from the JWT `patient` claim, or falls back to the
   request URL (Epic pattern)
2. Extracts actor reference from `client_id`, `azp`, or `aud[0]`
3. Runs the 4-stage consent decision cascade
4. Allows the request (continues to HAPI) or throws `403 Forbidden`

On deny:

```json
{
  "resourceType": "OperationOutcome",
  "issue": [{
    "severity":    "error",
    "code":        "forbidden",
    "diagnostics": "Consent denied for READ on Observation. Patient consent does not permit this access. Regulatory basis: GDPR Art.9 · DISHA §4.2."
  }]
}
```

---

## Error responses

All errors follow [RFC 7807 Problem Details](https://tools.ietf.org/html/rfc7807).

| Status | When |
|---|---|
| `400 Bad Request` | Invalid request body or parameters |
| `401 Unauthorized` | No Bearer token or invalid/expired JWT |
| `403 Forbidden` | Valid token but insufficient role, or consent denied |
| `404 Not Found` | Record does not exist or caller not authorised (IDOR prevention) |
| `409 Conflict` | Concurrent update collision — retry the request |
| `500 Internal Server Error` | Unexpected error — full details logged server-side only |

Example `400`:

```json
{
  "type":     "https://tools.ietf.org/html/rfc7231#section-6.5.1",
  "title":    "Validation failed",
  "status":   400,
  "detail":   "provisionType: must be 'permit' or 'deny'",
  "timestamp": "2026-06-16T08:30:00Z"
}
```

---

## Patient portal endpoints

The patient portal is a server-side Thymeleaf UI accessible at `/consent/portal`.
It requires OAuth2 login — it is not a REST API.

| URL | Method | Description |
|---|---|---|
| `/consent/portal` | GET | Dashboard — active consents and recent audit activity |
| `/consent/portal/history` | GET | Full consent history |
| `/consent/portal/history/{id}` | GET | Single consent detail with audit events |
| `/consent/portal/grant` | GET/POST | Grant a new consent |
| `/consent/portal/edit/{id}` | GET/POST | Edit an existing consent |
| `/consent/portal/revoke/{id}` | GET/POST | Revoke confirmation and action |

All portal endpoints are scoped to the authenticated patient's own records.
A patient cannot access another patient's consents through any portal URL.
