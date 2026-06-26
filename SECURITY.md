# Security Policy — AJ FHIR Consent Manager

---

## Supported versions

| Version | Security fixes | Notes |
|---|---|---|
| 1.0.x (current) | ✅ Active | Latest release |
| < 1.0.0 | ❌ None | Upgrade required |

---

## Response Timeline

| Stage | Target |
|---|---|
| Acknowledgement | Within 48 hours |
| Initial assessment | Within 5 business days |
| Fix — critical (CVSS ≥ 9.0) | Within 30 days |
| CVE assignment | Requested for CVSS ≥ 7.0 |

## Reporting a vulnerability

**Do not open a public GitHub issue for security vulnerabilities.**

Email **security@ajfhir.org** with:

- A description of the vulnerability and its potential impact
- Steps to reproduce (include a curl command or code snippet if possible)
- Any proposed fix
- Whether you would like credit in the release notes

We will acknowledge within **3 business days** and aim to release a fix
within **30 days** for critical issues and **90 days** for moderate ones.

We follow coordinated disclosure. We will not take legal action against
security researchers who report vulnerabilities in good faith.

---

## Security scope

Issues of particular concern for a consent enforcement system:

**Critical — report immediately:**
- Consent bypass — any code path that returns FHIR data without a valid
  active consent record
- JWT validation bypass — circumventing signature, expiry, issuer, or
  audience verification
- Authentication bypass — accessing the patient portal or REST API without
  authentication
- Privilege escalation — a CLINICIAN accessing another patient's consent records

**High:**
- Audit suppression — any way to prevent consent decisions from being recorded
  in `consent_audit_event`
- Patient ID exposure in error messages or deny reasons
- SSRF via webhook URL configuration
- Log injection via crafted JWT claims

**Moderate:**
- Information disclosure — any non-PHI internal state in error responses
- Session fixation in the patient portal
- CSRF on portal state-changing actions

**Out of scope:**
- Denial of service (no SLA in CE — use the Enterprise Edition for HA)
- Social engineering attacks
- Physical attacks on infrastructure

---

## Security architecture

### Four Spring Security filter chains

| Chain | Path | Auth method | Session |
|---|---|---|---|
| FHIR API | `/fhir/**` | Stateless JWT | None |
| REST API | `/api/**` | Stateless JWT + `roles` claim | None |
| Patient portal | `/consent/**` | Session-based OAuth2 | IF_REQUIRED |
| Actuator | `/actuator/**` | Stateless JWT + ADMIN role | None |

CSRF is enabled for the patient portal (the only session-based path).
CSRF is disabled for the stateless FHIR and REST API paths.

### Deny-by-default

The consent enforcer runs at `Pointcut.SERVER_INCOMING_REQUEST_PRE_HANDLED` —
before HAPI processes any request. No FHIR data is read from the database
before consent is evaluated. On deny, HAPI never executes. There is no code
path that returns patient data without a passing consent evaluation.

### JWT validation

JWT signature, expiry (`exp`), not-before (`nbf`), issuer (`iss`), and
optionally audience (`aud`) are all validated by Nimbus JOSE+JWT before
any claims are extracted.

If `JWT_EXPECTED_ISSUER` is not set, issuer is **not** validated and
tokens from any issuer are accepted — **this must not be used in production.**

If `JWT_EXPECTED_AUDIENCE` is not set, audience is not validated — this
is acceptable for configurations where the audience varies per EHR (e.g.
Epic sets `aud` to the OAuth2 client ID, not a fixed URL).

### Log injection prevention

All patient IDs, actor references, and resource type names are sanitised
before appearing in log statements. `\n`, `\r`, and `\t` are escaped to
prevent log forging via crafted JWT claims.

### Error response policy

All error responses return generic messages. Exception details are logged
server-side only and never echoed to the caller. Patient IDs are never
included in deny messages (this would create a resource existence oracle).

Portal exceptions return `404 Not Found` rather than `403 Forbidden` to
prevent an attacker confirming whether a consent record exists for a given
patient.

### Audit trail integrity

The local `consent_audit_event` table is written first, before the async
FHIR AuditEvent sync. If the FHIR write fails, the local record is
preserved. There is no code path that writes a FHIR AuditEvent without
first writing the local row.

The audit table is insert-only in normal operation. Deletion requires
direct database access (used for right-to-erasure and retention
enforcement — see [PRIVACY.md](PRIVACY.md)).

### Optimistic locking

`ConsentRecord` uses `@Version` for optimistic locking. Concurrent update
conflicts return `409 Conflict` rather than silently overwriting — preventing
a race where a patient's revocation is overwritten by a concurrent update.

### Webhook security

Webhook URLs are validated at startup. Only `http://` and `https://`
schemes are accepted. Non-http/https schemes (`file://`, `ftp://`, etc.)
cause startup failure. Loopback and link-local addresses produce a warning.
This prevents SSRF via misconfigured webhook URLs.

---

## Deployment security requirements

The Consent Manager is designed to run behind a TLS-terminating reverse
proxy. The following are required for a secure production deployment:

**Required:**
- TLS termination at the reverse proxy (nginx, Traefik, AWS ALB, etc.)
- `JWT_EXPECTED_ISSUER` set to your auth server's issuer URI
- `DB_PASS` set to a randomly generated password (minimum 32 bytes)
- PostgreSQL on a private network — not directly internet-accessible
- `X-Forwarded-For` header forwarded by the proxy (needed for source IP
  in IHE ATNA audit events)

**Strongly recommended:**
- `JWT_EXPECTED_AUDIENCE` set (prevents confused-deputy attacks)
- PostgreSQL TLS enabled (`?sslmode=require` in `DB_URL`)
- `FHIR_SERVICE_TOKEN` stored in a secrets manager, not in environment files
- Rate limiting at the reverse proxy layer
- Actuator endpoints blocked from external access (`location /actuator { deny all; }`)

**Known limitation — patient portal sessions:**
The Community Edition uses in-memory session storage by default. In a
multi-instance deployment, sessions are not shared across instances. For
HA deployments, add Spring Session JDBC (see [docs/deployment.md](docs/deployment.md)).

**Known limitation — async audit queue:**
The async executor queue has a capacity of 200 tasks. Under extreme load,
audit tasks can be rejected (logged as ERROR, never silently dropped).
Monitor the `consent-async-*` thread pool and alert on queue rejection.
This does not affect the local audit table write (which is synchronous)
— only the async FHIR AuditEvent write can be lost under overload.

---

## Dependency security

Dependencies are pinned in `pom.xml`. Spring Boot's dependency management
covers all Spring and Spring Security components.

To check for known vulnerabilities:

```bash
mvn dependency-check:check
```

The project targets:
- Spring Boot 3.3.x (Spring Security 6.3.x)
- HAPI FHIR 7.4.x
- Nimbus JOSE+JWT 9.40

---

## Healthcare disclaimer

This software is a technical tool for implementing consent enforcement in
healthcare information systems. It is not a substitute for legal advice on
applicable healthcare data regulations (GDPR, HIPAA, DISHA, PDPA, Kenya
DHA, etc.). Deploying organisations are responsible for ensuring compliance
with all applicable laws in their jurisdiction.

The existence of a consent record in this system does not constitute legal
proof of patient consent — deployers must maintain appropriate consent
documentation processes alongside this technical enforcement layer.
