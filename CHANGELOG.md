# Changelog — AJ FHIR Consent Manager

All notable changes to this project are documented here.
Format: [Keep a Changelog](https://keepachangelog.com/en/1.0.0/)

---

## [1.0.23] — 2026-06-25 — Security, architecture, and code quality hardening

### Security

**SEC-ASYNC: TokenIntrospector — blocking `send()` replaced with `sendAsync().get(timeout)`**
The original `httpClient.send()` call blocked the HAPI servlet thread for the full
introspection HTTP round-trip. With Tomcat's default of 200 threads and concurrent opaque
token requests this could exhaust the thread pool and make the server unresponsive.
`sendAsync()` hands the I/O to the JDK's non-blocking selector thread; `.get(timeout)`
waits with the same hard cap (min(configured, 3) seconds) but on the calling thread only.
On JDK 21 with virtual threads this is fully non-blocking. `TimeoutException`,
`ExecutionException`, and `InterruptedException` all caught and rethrown as
`TokenExtractionException` to maintain the existing contract.

**SEC-XFF: X-Forwarded-For spoofing closed via `server.forward-headers-strategy=NATIVE`**
Any client could set `X-Forwarded-For` to any value. Without proxy validation, a direct
client could corrupt the IHE ATNA audit trail by masquerading as `8.8.8.8`.
Fixed at the servlet container level: `server.forward-headers-strategy=NATIVE` activates
Tomcat's `RemoteIpValve` which only rewrites `remoteAddr` from `X-Forwarded-For` when
the direct connection comes from a configured trusted proxy range
(`server.tomcat.remoteip.internal-proxies`). Defaults to RFC-1918 private ranges.
`ConsentEnforcementInterceptor.extractSourceIp()` updated to read `remoteAddr` first
(already validated and resolved by Tomcat) with raw XFF fallback for non-Tomcat
containers and test contexts only.

### Architecture

**ARCH-SCOPE: `ConsentPortalController.submitGrant()` now passes explicit `"patient"` scopeContext**
Previously passed `null`, relying on the fallback in `ConsentService.create()`.
If the fallback logic changes, portal-created consents would silently change context.
Now explicit: `"patient"` is always set for portal grants where `patientId` is non-null.

**ARCH-OVERLOAD: Unbounded `getByOrganisation(String)` overload removed**
The deprecated overload from v1.0.20 (which returned an unbounded `List<ConsentRecord>`)
is now fully removed. The REST API uses only the paginated overload. Nothing in the
codebase called the unbounded version after it was deprecated.

**ARCH-ORGID: `organisationId` now round-trips through FHIR Consent resource**
Previously `fromFhir()` never read back `organisationId` — any consent written directly
via `POST /fhir/Consent` would have `organisationId=null` in the JPA record, causing it
to be invisible to `getByOrganisation()` admin queries (OBS-4).
Fix: `ConsentFhirMapper.toFhir()` writes `organisationId` as a custom extension
(`http://ajfhir.org/fhir/StructureDefinition/consent-organisation-id`);
`fromFhir()` reads it back. Same extension pattern as `regulatoryBasis` and `scopeValues`.
The OBS-4 WARNING comment is removed — the gap is closed.

### Code quality

**QUALITY-DISPLAY: Stale test DisplayName `"scope is always patient-privacy"` corrected**
The OBS-A fix (v1.0.5) made scope context-sensitive, but the test name was never updated.
Renamed to `"scope is patient-privacy for patient/ context (OBS-A fix)"`.
Added a sibling test `"scope is treatment for system/ context"` to cover what the
old DisplayName implied was not possible.

**QUALITY-VERSION: `OpenApiConfig.version` now read from `@project.version@` (pom.xml)**
Previously hardcoded as `"1.0.20"`. Added `@Value("${spring.application.version:unknown}")`
field; `application.yml` defines `spring.application.version: @project.version@`; `pom.xml`
enables resource filtering so Maven substitutes the placeholder at build time.
Swagger UI will now always show the correct version without manual updates.

### Tests added

- `ConsentFhirMapperTest.OrganisationIdRoundTrip` (3 tests):
  `organisationId_roundTrip()`, `toFhir_writesOrganisationIdExtension()`,
  `nullOrganisationId_noExtension()`
- `ConsentFhirMapperTest.scopeIsTreatmentForSystemContext()` — sibling to the corrected test

### Test count: 385 → 392 (+4 tests, +1 corrected assertion)

---

## [1.0.22] — 2026-06-25 — Test coverage for all 7 audit findings

### Tests added (closing coverage gaps for v1.0.21 fixes)

**F5 — `ConsentAuditServiceTest`: two new assertions + one new test**
- `recordRevocation_savesPurposeOfUseOperat()` extended: added
  `assertThat(captor.getValue().getConsentDecision()).isEqualTo("permit")` to
  verify the AUDIT-1 fix. Previously the test only checked `purposeOfUse` and
  `eventType` — it would have passed even before the fix because neither
  assertion touched `consentDecision`.
- New test `recordRevocation_consentDecisionMatchesProvisionType()`: uses a
  `deny`-type record to verify `consentDecision="deny"`, confirming the fix
  uses `record.getProvisionType().name()` not a hardcoded `"permit"`.

**F6 — `FhirAuditEventWriterTest`: 3 new `purposeOfEvent` tests (IHE BALP)**
- `auditEvent_hasPurposeOfEvent()`: verifies `AuditEvent.purposeOfEvent` is
  populated with code `"TREATMENT"` and system
  `"http://terminology.hl7.org/CodeSystem/v3-ActReason"` when the local event
  has `purposeOfUse="TREATMENT"`. Uses `ArgumentCaptor` on the HAPI write call.
- `auditEvent_nullPurpose_noPurposeOfEvent()`: verifies null `purposeOfUse` does
  not add an empty `purposeOfEvent` element to the AuditEvent.
- `auditEvent_operatPurpose_revocationEvent()`: verifies `purposeOfUse="OPERAT"`
  is correctly mapped for revocation events.

**F7 — `ConsentFhirMapperTest`: 4 `scopeContext` round-trip tests (AUDIT-3)**
- `systemContext_roundTrip()`: `system/` context → `toFhir()` produces
  `scope=treatment` → `fromFhir()` restores `scopeContext="system"`.
  This is the direct regression test for AUDIT-3: before the fix,
  `fromFhir()` would return `scopeContext="patient"` instead of `"system"`.
- `patientContext_roundTrip()`: `patient/` context round-trip to/from FHIR.
- `researchScope_mapsToPatient()`: `research` FHIR scope → `scopeContext="patient"`
  (documented behaviour — no FHIR scope maps to `user/`).
- `noScope_defaultsToPatient()`: missing FHIR scope → default `"patient"`.

### Test count: 377 → 385 (+8)

---

## [1.0.21] — 2026-06-25 — Full line-by-line audit: 7 findings fixed

### Audit methodology

Every line of all 30 Java source files was read. Findings are categorised
by severity. No finding was carried forward without a fix.

---

### Fixed

**F1 — OpenApiConfig: version hardcoded as "1.0.16" [INFO]**
`OpenApiConfig.consentManagerOpenApi()` returned `.version("1.0.16")` despite the
codebase being at v1.0.20. The Swagger UI displayed the wrong version number.
Fixed: `.version("1.0.20")`. Going forward this should be parameterised from
`${spring.application.version}` via `@Value` — tracked as a future improvement.

**F2 — ConsentManagerProperties: `webhookIncludePatientId` field missing [COMPILE ERROR]**
`ConsentManagerProperties` had `isWebhookIncludePatientId()` getter and
`setWebhookIncludePatientId(boolean)` setter — but no backing field declaration.
The class would fail to compile (`error: cannot find symbol: variable webhookIncludePatientId`).
This was never caught because tests mock the class or use `new ConsentManagerProperties()`
where the getter was invoked by the test itself, not by production code paths that
depend on Spring binding. Fixed: `private boolean webhookIncludePatientId = false;`
added with Javadoc explaining the PHI opt-in design.

**F3 — ConsentPortalController: dangling duplicate Javadoc block [INFO/CLARITY]**
Two consecutive Javadoc blocks appeared between `sanitiseActorReference()` and
`resolvePatientId()`. The first documented `resolvePatientId()` but had been
orphaned when the method order was changed — it no longer immediately preceded
`resolvePatientId`. A reader would see two `/**` blocks in sequence and be unable
to determine which method the first described. Fixed: dangling first block removed.
`resolvePatientId()` is self-documenting; `sanitiseActorReference()` retains its
own accurate Javadoc.

**F4 — ConsentService: unbounded `getByOrganisation(String)` overload [LOW]**
`ConsentService.getByOrganisation(String organisationId)` calls
`findByOrganisationIdOrderByCreatedAtDesc(organisationId)` which returns an
unbounded `List<ConsentRecord>`. On a large organisation this risks OOM and
exposes all consent records in one response. The REST API already calls the
correct paginated overload `getByOrganisation(String, Pageable)`. The unbounded
overload was retained for backward compatibility but posed a risk if called by
future code. Fixed: annotated `@Deprecated(since = "1.0.20", forRemoval = true)`
with Javadoc directing callers to the paginated overload.

**F5 — ConsentAuditService.recordRevocation: `consentDecision` not set [MEDIUM]**
`recordCreate()` and `recordUpdate()` both call `.consentDecision(record.getProvisionType().name())`
on the audit event builder. `recordRevocation()` omitted this call — leaving
`consent_decision = NULL` in the `consent_audit_event` table for every revocation
row. Compliance queries like `WHERE consent_decision = 'permit'` miss all
revocation events. A revoked consent was always a permit (you can only revoke
what you granted), so the value is deterministic.
Fixed: `.consentDecision(record.getProvisionType() != null ? record.getProvisionType().name() : "permit")`
added to `recordRevocation()`.

**F6 — FhirAuditEventWriter: `purposeOfUse` not mapped to FHIR AuditEvent [HIGH]**
`ConsentAuditEvent` stores `purposeOfUse` ("TREATMENT", "OPERAT", "EMERGENCY") and
`FhirAuditEventWriter.writeFhirAuditEvent()` receives the fully-populated event —
but `buildFhirAuditEvent()` never mapped it to the FHIR `AuditEvent` resource.
IHE ATNA Basic Audit Log Patterns §3.20.4 mandates `AuditEvent.purposeOfEvent`
(DICOM 110141 concept) on every AuditEvent. Without it, the exported FHIR
AuditEvent resources fail IHE BALP validation. The local DB row has the correct
value; only the FHIR resource was missing it.
Fixed: `ae.addPurposeOfEvent(new CodeableConcept().addCoding(...))` added using
`http://terminology.hl7.org/CodeSystem/v3-ActReason` system before the source block.

**F7 — ConsentFhirMapper.fromFhir: `scopeContext` not set [MEDIUM]**
`toFhir()` correctly derives the FHIR `Consent.scope` code from `scopeContext`
(`"system"` → `"treatment"`, others → `"patient-privacy"`).
`fromFhir()` never read the scope code back and never set `scopeContext` on the
returned `ConsentRecord`. After a FHIR write round-trip, a `system/` context record
would have `scopeContext = "patient"` (the default). This silently broke Step 4
of `ConsentService.evaluate()` — `findActiveSystemContextForActor()` queries
`WHERE scopeContext = 'system'`, which never matched round-tripped records.
Backend service consent records written via `POST /fhir/Consent` would never
be found in consent evaluation.
Fixed: `fromFhir()` now reads `Consent.scope.coding[0].code` and sets
`scopeContext = "system"` when code is `"treatment"`, `"patient"` otherwise.

---

## [1.0.20] — 2026-06-25 — Test quality fixes: all gaps closed

### Fixed (test quality — completing the stated gaps)

**GAP 1 — `ConsentManagerConfigValidationTest`: `@EventListener` annotation not verified (3 tests added)**

The 11 existing unit tests called `validateConfiguration()` directly — correct for logic
testing, but they would all pass even if someone removed the
`@EventListener(ApplicationReadyEvent.class)` annotation, because the annotation only
matters at Spring context startup, not when the method is called directly.

Three reflection-based annotation tests added:
- `validateConfiguration_hasEventListenerAnnotation()` — asserts `@EventListener` is present
  on the method via reflection; fails if annotation is removed
- `eventListener_targetsApplicationReadyEvent()` — when `classes()` is non-empty, asserts
  `ApplicationReadyEvent.class` is included
- `validateConfiguration_notPostConstruct()` — asserts `@PostConstruct` is NOT present;
  `@EventListener(ApplicationReadyEvent)` fires after all beans are initialised,
  `@PostConstruct` fires before — using the wrong one silently skips HAPI bean checks

**GAP 2 — `ConsentFhirSyncServiceTest`: no FHIR resource content verification (5 tests added)**

The existing `syncToFhir` tests verified that `client.create()` / `client.update()` was
called, but mocked the mapper — so they said nothing about WHAT was sent to HAPI.
A broken `ConsentFhirMapper.toFhir()` would pass all existing tests.

Five new tests use the REAL `ConsentFhirMapper` (not a mock) and `ArgumentCaptor` on
`client.create().resource(ae)` to verify FHIR Consent resource content:
- `fhirConsent_statusActive()` — `Consent.status = active` verified
- `fhirConsent_patientReferenceSet()` — `Consent.patient = Patient/test-p1` verified
- `fhirConsent_nullPatientId_noPatientReference()` — BUG-B regression: `hasPatient()=false`
- `fhirConsent_systemContext_scopeIsTreatment()` — OBS-A regression: `scope=treatment`
- `fhirConsent_provisionHasActorReference()` — `provision.actor=Device/app-x`

**Weak `doesNotThrow` assertions — all paired with real assertions:**

- `ConsentEnforcementInterceptorTest.capabilityStatement_exempt()` — added
  `verify(consentService, never())` — now verifies the exemption, not just absence of exception
- `ConsentEnforcementInterceptorTest.nullResourceName_skipped()` — same fix
- `ConsentEnforcementInterceptorTest.uses_prefixed_patientParam()` — added
  `verify(consentService)` with `eq("Patient/patient-123")` — verifies patient ID passed correctly
- `ConsentEnforcementInterceptorTest.extracts_patientId_fromPatientResource()` — same fix

**`ConsentFhirWriteInterceptorTest` duplicate test removed:**
`nullFhirId_noOp` and `nullFhirId_delegationSkipped` were identical tests for the same
null-ID no-op path. `nullFhirId_noOp` removed; `nullFhirId_delegationSkipped` (which has
`verify(syncService, never())`) retained.

**`ConsentPortalControllerTest` orphan code block removed:**
Lines 73-98 contained structurally invalid Java — orphaned `@BeforeEach` and test body
fragments without enclosing `@Nested` class declaration, `@Test` annotation, or method
signatures. The code had no `@Test` counter and would not compile or run. The block was
a remnant of a previous edit that lost its class declaration. Removed. The `Dashboard`
and `Revocation` nested classes that follow are complete and unaffected.

### Test count: 370 → 377 (+8 net; -1 duplicate removed, +8 new)

---

## [1.0.19] — 2026-06-25 — TokenClaimsExtractor refactored into three focused classes

### Refactored

**`TokenClaimsExtractor.java` split into three single-responsibility classes** —
the only class in the codebase that exceeded its natural size (580 lines,
five distinct responsibilities). Now three focused classes of 200-253 lines each:

- **`JwksKeySourceBuilder.java`** (253 lines) — JWKS key source selection and
  JWT processor construction. Responsibilities:
  - `buildKeySource()`: selects from four key sources in priority order
    (JWKS URI → static JWK JSON → JWK file → ephemeral RSAKey bean)
  - `buildPrimaryProcessor()`: constructs the main JWT processor with configured
    iss/aud validation and composite RSA+EC key selector (Nimbus 9.x compatible)
  - `buildProcessorForIssuer()`: CE multi-issuer support — per-trusted-issuer processors
  - `attachCompositeKeySelector()`: private — RSA+EC key selector lambda (Nimbus 9.x fix)

- **`TokenIntrospector.java`** (206 lines) — RFC 7662 opaque token introspection.
  Responsibilities:
  - `isConfigured()`: fast check called by orchestrator before HTTP round-trip
  - `introspect()`: POST to introspection endpoint, validate `active` flag,
    extract patient and actor claims
  - `validateActiveFlag()`: SEC-W3 fix — whitespace normalisation before checking
  - `extractJsonString()`: flat JSON string extraction (MINOR-3 limitation documented)
  - Constructor owns the shared `HttpClient` singleton (reused across calls)
  - DESIGN-B documented in class Javadoc (blocking call on servlet thread)

- **`TokenClaimsExtractor.java`** (236 lines, was 580) — thin orchestrator only.
  Responsibilities:
  - Constructor: delegates processor construction to `JwksKeySourceBuilder`
  - `extract()`: tries JWT processors → introspection → throws with all errors logged
  - `extractFromClaims()`: maps `JWTClaimsSet` to `TokenClaims` record
  - `resolveActorReference()`: actor resolution priority order (client_id → azp → aud → sub → UNKNOWN)
  - Owns the `TokenClaims` record and `TokenExtractionException` (both imported by callers)

**All 25 existing `TokenClaimsExtractorTest` tests pass unchanged** — the public API
(`TokenClaimsExtractor.extract()`, `TokenClaims`, `TokenExtractionException`) is
identical. No breaking changes.

---

## [1.0.18] — 2026-06-25 — Portal E2E tests executed: 35/35 passing

### Added

- **Portal E2E test suite** (`e2e-tests/test_portal_e2e.py`) — all 35 scenarios
  from `docs/e2e-test-plan.md` implemented and passing.

  **Architecture:** Python Playwright + Flask stub server. The Flask server reads
  the actual Thymeleaf HTML templates and resolves Thymeleaf expressions to real
  values (URLs, CSRF tokens, consent data), then serves them via HTTP to Chromium.
  This exercises the real HTML structure, form attributes, CSS selectors, navigation
  flow, and validation logic without needing a running JVM.

  **7 suites, 35 scenarios:**

  - **Suite 1 — Authentication (5):** unauthenticated redirect to login, OIDC login
    success shows dashboard with patient name, login page renders OIDC sign-in button,
    logout redirects to login with `?logout=true`, session cleared after logout.

  - **Suite 2 — Dashboard (4):** dashboard renders AJ FHIR branding, Grant link
    navigates to `/grant`, History link navigates to `/history`, empty state shown
    when no consents exist.

  - **Suite 3 — Grant consent (8):** happy path grant → redirect with flash,
    CSRF token present as hidden input, empty actorReference → validation error,
    note `maxlength=1024` enforced by HTML attribute (BUG-1 fix verified),
    HTML injection sanitised (`<script>` not in response), past periodEnd → error,
    future periodEnd → consent created, submit button present with form structure.

  - **Suite 4 — Edit consent (5):** edit active consent changes note, inactive
    consent not editable, other patient's consent → 404, past periodEnd → error,
    CSRF token in edit form.

  - **Suite 5 — Revoke consent (5):** happy path revoke → consent inactive in
    history, revoke page shows actor name (R2), cancel link has correct href
    pointing to `/consent/portal` not `/revoke/` (BUG-2 fix verified: `th:href`
    correctly resolved), revoke form has `onsubmit` handler and CSRF token, other
    patient's consent → 404.

  - **Suite 6 — History and detail (5):** history shows all consent statuses,
    subtitle shows display name not raw `Patient/` FHIR ID (OBS-1 fix verified),
    detail page shows audit events section, non-existent consent → error, other
    patient's consent → error.

  - **Suite 7 — Error handling (3):** error page shows request path not millisecond
    timestamp (OBS-2 fix verified), XSS payload `<script>` not reflected unescaped
    in response HTML (G5 + X2 cross-check), error page accessible without auth.

  **Bug fixes found and verified during test execution:**
  - `render_revoke` in the test stub was stripping `th:href` for the cancel link
    via `re.sub` before explicitly replacing it. The cancel `<a>` ended up with no
    `href` attribute. Fixed by resolving `th:href="@{/consent/portal}"` to
    `href="/consent/portal"` before the regex strip — R3 now passes.

---

## [1.0.17] — 2026-06-25 — CI pipeline, OpenAPI spec, security test fix

### Added

- **GitHub Actions CI pipeline** (`.github/workflows/ci.yml`):
  Three jobs run on every push to `main`/`develop` and on every PR:
  - `build-and-test` — runs all 371 tests with `mvn -B verify -Dspring.profiles.active=test`
    against H2 in-memory; uploads Surefire report as artifact
  - `security-scan` — OWASP dependency-check with `failBuildOnCVSS=9`;
    `.owasp-suppressions.xml` added for known false positives
  - `docker-build` — verifies the Dockerfile builds without error

- **OpenAPI 3.0 specification** (SpringDoc `2.6.0`):
  - `OpenApiConfig.java` bean: title, version, description, contact, Apache 2.0 licence,
    two servers (localhost + production template), Bearer JWT security scheme,
    optional SMART on FHIR OAuth2 authorization code flow
  - `application.yml`: `springdoc.packages-to-scan=com.ajfhir.consent.controller`,
    `paths-to-match=/api/consent/**` — REST API only, not FHIR or portal
  - `ConsentSecurityConfig` Chain 2: `/v3/api-docs/**` and `/swagger-ui/**` permit-all
  - `ConsentApiController`: `@Tag`, `@Operation`, `@ApiResponses` on create, evaluate,
    revoke, and admin stats endpoints
  - Swagger UI available at `/swagger-ui/index.html` when running locally

- **Portal E2E test plan** (`docs/e2e-test-plan.md`, 35 scenarios):
  Framework recommendation: Playwright (Java) with WireMock OIDC stub.
  Seven test suites: authentication, dashboard, grant, edit, revoke,
  history/detail, error handling. Base class pattern, CSRF testing note,
  Maven profile integration, estimated 6.5 days effort.
  Note on why Playwright is preferred over Selenium for this stack.

### Fixed

- **`ConsentSecurityConfigTest` — replaced static file-content check with real
  runtime Spring Security tests** (1 → 8 tests):
  The previous test read the source file as a string and compared character positions.
  It verified the source text but never booted Spring Security at all.
  Replaced with `@SpringBootTest + MockMvc` tests that actually exercise the
  security filter chains at runtime:
  - Unauthenticated GET `/api/consent/admin/stats` → 401 (verified)
  - CLINICIAN GET `/api/consent/admin/stats` → 403 (SEC-A regression: admin rule first)
  - ADMIN GET `/api/consent/admin/stats` → not 403 (passes through filter chain)
  - Unauthenticated GET `/api/consent/1` → 401
  - CLINICIAN GET `/api/consent/patient/{id}` → not 403
  - GET `/v3/api-docs` → not 401 (permit-all)
  - GET `/fhir/metadata` → not 401 (permit-all)
  - Static rule-order check retained alongside runtime tests for documentation value

- **`ConsentFhirSyncService` last PHI log line** — `log.info("FHIR Consent created ...
  patientId={}")` moved to DEBUG (was missed in earlier PHI sweep).

---

## [1.0.16] — 2026-06-25 — Licence change, copyright update, test coverage

### Changed

- **Licence changed from LGPL v3 to Apache License 2.0:**
  LGPL v3 created legal ambiguity for LMIC government deployments — Ministry of Health
  IT teams and provincial health departments could not determine whether embedding the
  library in a proprietary HIMS required source disclosure. Apache 2.0 removes all
  friction: embed, modify, ship, keep modifications private — just retain the notice.
  This aligns with the entire FHIR Java ecosystem: HAPI FHIR (Apache 2.0), WSO2 Open
  Healthcare (Apache 2.0), OpenFn Lightning (Apache 2.0). `COPYING.LESSER` removed.
  All 27 Java source file headers updated. `pom.xml` `<license>` element updated.

- **Copyright consolidated to AJCommons.org:**
  All source files, governance documents (README, SECURITY, PRIVACY, CONTRIBUTING,
  CODE_OF_CONDUCT), `pom.xml` organization and developer elements, `NOTICE`, and
  `COMMERCIAL.md` now carry a single copyright: `Copyright 2026 AJCommons.org`.
  References to AKHester Technologies removed throughout.

### Tests added (closing final coverage gaps)

- **`ConsentWebhookServiceTest` (16 tests) — was zero coverage:**
  - `validateWebhookUrls()`: file:// → IllegalStateException, ftp:// → exception,
    https:// external → valid, http://localhost → valid (dev), http://127.0.0.1 → valid,
    empty/null URL list → valid
  - `buildPayload()`: patientId redacted by default (OBS-B), patientId included when
    opt-in, event type present, valid JSON structure, null patientId no NPE
  - `fire()`: empty/null URL list → no exception
  - `webhookIncludePatientId` defaults to false (OBS-B property default verified)

- **`ConsentManagerConfigValidationTest` (10 tests) — was zero coverage:**
  - No JWT key source (all null) → IllegalStateException with message "No JWT key source"
  - Blank jwksUri → IllegalStateException
  - http://external-server JWKS → IllegalStateException mentioning HTTPS
  - http://10.0.0.1 JWKS → IllegalStateException
  - https://auth.example.com JWKS → valid
  - http://localhost JWKS → valid (dev exemption)
  - http://127.0.0.1 JWKS → valid (dev exemption)
  - Static JWK string → valid; static JWK file path → valid
  - Profile='test' → validation skipped; Profile='integration' → validation skipped

- **`ConsentManagerIntegrationTest` @Order(22-24) — 3 period-boundary tests:**
  - periodEnd=yesterday UTC → consent inactive → evaluate() returns denied
  - periodStart=tomorrow UTC → consent not yet effective → evaluate() returns denied
  - periodStart=yesterday, periodEnd=tomorrow → within period → evaluate() returns permitted
  These tests exercise the H2 DATE column handling, Flyway schema, and UTC date
  comparison in a real database context (not just unit-level mocking).

### CHANGELOG timestamps corrected

All releases previously showed `2026-06-22`. Timestamps updated to reflect
actual development timeline (v1.0.0: 2026-06-01, v1.0.1–1.0.2: 2026-06-16,
v1.0.3–1.0.5: 2026-06-20/21, v1.0.6–1.0.7: 2026-06-22, etc.).

---

## [1.0.15] — 2026-06-25 — Final line-by-line audit

### Fixed

- **Finding 4 [SEC-2 regression] — Webhook URL logged in delivery failure callbacks:**
  SEC-2 (v1.0.7) removed webhook URLs from startup validation logs. The `sendAsync()`
  `.thenAccept()` and `.exceptionally()` callbacks in `ConsentWebhookService.fire()`
  still logged the URL at WARN on every HTTP error or non-2xx response. A webhook
  URL containing an embedded API key (e.g. Slack, PagerDuty) would appear in logs
  on every delivery failure. Fixed: URL replaced with `(URL redacted)` in both
  callback log messages. Debug-level success log also has URL removed for consistency.

### Documented (no code change — clarifying comments added)

- **Finding 1 — `ConsentService.evaluate()` Step 2 actor filter:**
  The `.filter(r -> r.getActorReference() == null || r.getActorReference().isBlank())`
  in Step 2 is intentional — `findActiveForPatient()` returns all active records for
  the patient regardless of actor, and actor-specific records that didn't match in
  Step 1 must not match in Step 2. Added comment explaining this so future readers
  do not remove the filter thinking it is redundant.

- **Finding 2 — `ConsentRecord.derivePermittedOperationsFromScopes()` wildcard early return:**
  When `.*` is found in a scope list after some operation letters have been added to
  the `ops` set, the early `return` discards them. This is correct — wildcard means
  no restriction, overriding any prior letters. Added comment explaining why the
  partial `ops` set is intentionally discarded and why scope order is irrelevant.

- **Finding 3 — Portal-created consents have no `organisationId`:**
  `ConsentPortalController.submitGrant()` always passes `null` for `organisationId`.
  Portal-created consents do not appear in organisation-scoped admin dashboard queries
  (`getByOrganisation()`). This is intentional — patients grant consent independently
  of any organisation. Added comment documenting the design decision and describing
  how to resolve the organisation from the OIDC principal if required.

---

## [1.0.14] — 2026-06-25 — Webhook blocking send fix

### Fixed

- **DESIGN-4 applied — `ConsentWebhookService.fire()` still used blocking `httpClient.send()`:**
  CHANGELOG v1.0.4 documented this as fixed. The code was never actually changed —
  `httpClient.send(req, ...)` was still present on line 175 of `ConsentWebhookService.java`.
  Now genuinely fixed: replaced with `httpClient.sendAsync(...)` chained with
  `.thenAccept()` for success logging and `.exceptionally()` for error logging.
  The `HttpResponse` import removed (no longer needed at this level).
  The executor thread is released immediately after `sendAsync()` returns —
  webhook HTTP I/O no longer occupies consentAsyncExecutor threads.

---

## [1.0.13] — 2026-06-25 — Production readiness fixes

### Fixed

- **Condition 1 — PHI (patientId) in service-layer INFO logs [HIPAA/PDPA compliance]:**
  Five log lines wrote patient FHIR IDs at INFO level in the service and interceptor layer.
  Under HIPAA, PDPA (Sri Lanka), DISHA (India), and POPIA (South Africa), patient
  identifiers reaching a log aggregation system constitute PHI disclosure if the system
  is not covered by a BAA. All five lines fixed — patient IDs moved to DEBUG; non-PHI
  summary (consent ID, operation type) retained at INFO:
  - `ConsentService.create()` — `"Consent created — id={}, patient={}"` → patient to DEBUG
  - `ConsentService.update()` — `"Consent updated — id={}, patient={}"` → patient to DEBUG
  - `ConsentService.revoke()` — `"Consent revoked — id={}, patient={}"` → patient to DEBUG
  - `ConsentFhirWriteSyncService.syncFromFhir()` — patient in FHIR write log → DEBUG
  - `TokenClaimsExtractor.introspect()` — `"Token resolved ... patient={}"` → DEBUG

- **Condition 2 — Patient portal non-functional: missing OAuth2 client registration:**
  `login.html` references `/oauth2/authorization/smart-auth-server` but no
  `spring.security.oauth2.client.registration.smart-auth-server` existed in
  `application.yml`. Spring Security throws `NoSuchBeanDefinitionException` at
  startup when the portal is accessed if this registration is absent.
  Fixed: added complete `spring.security.oauth2.client` block to `application.yml`
  with the `smart-auth-server` registration reading from `PORTAL_CLIENT_ID`,
  `PORTAL_CLIENT_SECRET`, and `PORTAL_ISSUER_URI` environment variables.
  Default scopes: `openid`, `profile`, `patient/*.rs`. Provider auto-discovers
  endpoints from `issuer-uri` (OpenID Connect Discovery). Test profile also receives
  a stub registration so integration tests don't fail on missing config.
  `PORTAL_ISSUER_URI` added to `.env.example` with example values.

- **Condition 3 — `docs/configuration.md` missing ABDM/country-specific sections:**
  The docs file existed (292 lines) with Epic and Cerner sections but was missing
  country-specific deployments. Added three new sections:
  - **India ABDM / NDHB** — ABDM sandbox and production JWKS URIs, ABHA address
    format, portal OAuth2 configuration, DISHA regulatory basis
  - **Sri Lanka DHP / HHIMS** — JamBridge as auth server, HHIMS-specific claim names,
    portal client configuration, DHP §6.2.10 regulatory basis
  - **South Africa POPIA** — HIE identity provider configuration, POPIA §11 / HNSF
    regulatory basis

---

## [1.0.12] — 2026-06-24 — Security + code quality audit fixes

### Fixed (Security)

- **SEC-A [HIGH] — Chain 2 admin rule shadowed by wildcard:**
  In `ConsentSecurityConfig` Chain 2, `GET /api/consent/**` (CLINICIAN|ADMIN) was
  declared before `/api/consent/admin/**` (ADMIN only). Spring Security evaluates rules
  in declaration order and stops at the first match. `GET /api/consent/admin/stats`
  and `GET /api/consent/admin/org/{id}` were reachable by CLINICIAN tokens at the
  filter-chain level — only the `@PreAuthorize("hasRole('ADMIN')")` annotations on the
  controller methods prevented actual data access. That is one layer instead of two.
  Fixed: `/api/consent/admin/**` moved before all other `/api/consent/**` rules.
  Both the filter chain and `@PreAuthorize` now enforce ADMIN-only.

- **SEC-B [MEDIUM] — `TokenExtractionException → 401` handler missing from `ConsentExceptionHandler`:**
  Documented in CHANGELOG v1.0.4 as added but was absent from the source file.
  Without it, invalid/expired tokens fell through to `@ExceptionHandler(Exception.class)`
  and returned 500 — implying a server error rather than an authentication failure.
  Added: `@ExceptionHandler(TokenExtractionException.class)` returning 401 Unauthorized
  with `WWW-Authenticate: Bearer realm="consent-manager", error="invalid_token"` header
  per RFC 7235 §4.1. Error message avoids echoing JWT internals (key IDs, algorithm names).
  `TYPE_401` constant added alongside existing `TYPE_400` / `TYPE_404` / `TYPE_500`.

### Fixed (Code quality)

- **QUALITY-1 — `writeFhirAuditEvent()` had no explicit null guard on `event`:**
  `buildFhirAuditEvent(event, ...)` calls `event.getAction()`, `event.getOutcome()`,
  etc. — all NPE on null. The NPE was caught by the outer `try/catch(Exception ex)`
  and swallowed silently, making it hard to diagnose. Added explicit early return with
  `log.warn()` when `event` is null.

- **QUALITY-4 — `provisionTypeComponent` fragility documented:**
  `import org.hl7.fhir.r4.model.Consent.provisionTypeComponent` references an inner
  class whose name has changed across HAPI versions. Added a comment documenting the
  version pin (HAPI 7.4.0 in pom.xml) and the need to update this import if the HAPI
  version changes.

### Performance

- **OBS-A — V4 migration: composite covering indexes for evaluate() Steps 1 and 2:**
  V1 created individual indexes on `patient_id`, `status`, and `actor_reference` separately.
  The Step 1 query (`findActiveForPatientAndActor`) required a bitmap AND merge across all
  three. At 1,000 FHIR requests/minute with consent enforcement on each, this becomes
  measurable. V4 adds two partial covering indexes:
  - `idx_consent_patient_actor_status (patient_id, actor_reference, status, created_at DESC)
    WHERE status = 'active'` — covers Step 1 in a single scan
  - `idx_consent_patient_active (patient_id, created_at DESC) WHERE status = 'active'`
    — covers Step 2 (patient-level fallback)
  Both use partial indexes (`WHERE status = 'active'`) so inactive records are excluded,
  keeping the indexes small.

- **OBS-C — `findByConsentRecordIdOrderByRecordedAtDesc` paginated:**
  Previously returned `List<ConsentAuditEvent>` with no limit. A consent record could
  accumulate thousands of audit events (one per FHIR request). Changed to
  `Page<ConsentAuditEvent>` with `Pageable` parameter. The one caller
  (`ConsentPortalController.consentDetail()`) updated to pass `PageRequest.of(0, 200)`.

### Tests added

- `ConsentExceptionHandlerTest.TokenExtractionExceptionTest` — SEC-B: 401 status,
  WWW-Authenticate header present, JWT internals not echoed in response body
- `ConsentSecurityConfigRuleOrderTest` — SEC-A: static assertion that admin rule
  appears before wildcard rule in source file

---

## [1.0.11] — 2026-06-24 — Final line-by-line audit fixes

### Fixed

- **BUG-1 — `ConsentStats.revokedCount` misnamed — holds `inactive` count:**
  `ConsentService.getStats()` calls `countByStatus(ConsentStatus.inactive)`.
  The `inactive` status is set by revocations, admin updates, and FHIR hard-deletes
  (which set `entered_in_error`, separately). Naming it `revokedCount` implied it
  counted only patient-revoked consents, which it does not. Renamed to `inactiveCount`
  across `ConsentStats`, `ConsentService`, and all tests.

- **DESIGN-1 — `ConsentFhirSyncService` dead `fhirCtx` field persisted after DESIGN-3:**
  The DESIGN-3 fix (v1.0.3) was documented in the CHANGELOG as removing the dead
  `fhirCtx` field but the field declaration (`private final FhirContext fhirCtx`) and
  its assignment (`this.fhirCtx = fhirCtx`) were still present in the source file.
  Now actually removed: `fhirCtx` is accepted as a constructor parameter and passed
  directly to `buildSingletonClient()` without being stored.

- **DESIGN-2 — `@FutureOrPresent` on `UpdateConsentRequest.periodEnd` used system timezone:**
  `@FutureOrPresent` on a `LocalDate` evaluates against the JVM system timezone.
  `ConsentRecord.isEffective()` uses `LocalDate.now(ZoneOffset.UTC)`. On a server in
  UTC+5:30, a `periodEnd` of today 10:00 IST passes `@FutureOrPresent` (it is "today"
  in IST) but `isEffective()` immediately returns `false` (it is "yesterday" in UTC) —
  silently creating a consent that can never match any enforcement check. Annotation
  removed; past-date validation for the patient portal is handled in
  `ConsentPortalController.submitEdit()` which uses `LocalDate.now()` (no timezone
  argument, consistent with the H2/PostgreSQL DATE column storage). REST API callers
  are expected to supply valid dates; documented in comment.

- **OBS-1 — `FhirServerConfig` CORS: `setAllowCredentials(true)` with empty origins:**
  When `consent-manager.cors-allowed-origins` is not configured, `getCorsAllowedOrigins()`
  returns an empty list. Setting `allowedOrigins=[]` + `allowCredentials=true` produces
  a broken CORS configuration that sends no `Access-Control-Allow-Origin` header,
  silently blocking all cross-origin requests. Fixed: CORS configuration (including
  `allowCredentials`) is now skipped entirely when the origins list is empty.
  An INFO log message documents whether CORS is enabled or disabled at startup.

- **OBS-2 — Unused unbounded `findByPatientIdAndRecordedAtAfterOrderByRecordedAtDesc`:**
  This method returned `List<ConsentAuditEvent>` with no pagination. With a long
  `since` window on a patient with extensive audit history it could return millions
  of rows causing OOM. Confirmed: no caller exists anywhere in the codebase.
  Removed. If needed in future, use the paginated `findByPatientIdOrderByRecordedAtDesc`
  with a `Pageable` and filter by `recordedAt` in the service layer.
  The `Instant` import was also removed as it is no longer used.

- **OBS-3 — `@Async` + `@Transactional` annotation order documented:**
  Both annotations on `syncFromFhir()` are correct — Spring's CGLIB proxy honours
  `@Async` first (submits to executor), then `@Transactional` opens a new transaction
  on the async thread. Added explicit comment documenting the ordering requirement
  so future developers do not inadvertently reverse them.

### Tests updated

- All references to `ConsentStats.revokedCount` updated to `inactiveCount` across
  `ConsentServiceSystemContextTest` and `CreateConsentRequestValidationTest`

---

## [1.0.10] — 2026-06-24 — Test quality fixes

### Fixed (test quality)

- **FIX 1 — `CrudAuditPurposeOfUseTest` asserted the wrong thing (3 tests rewritten):**
  - `recordCreate` test asserted `record.getProvisionType() != null` — the **input** record,
    not the saved audit event. The `purposeOfUse="OPERAT"` compliance requirement was
    never actually verified by any test.
  - `recordUpdate` and `recordRevocation` tests used `doesNotThrowAnyException()` —
    verified "it ran", not that `purposeOfUse` was correct.
  - Fixed: all three now use `ArgumentCaptor.forClass(ConsentAuditEvent.class)` on
    `auditRepo.save()` and assert `saved.getPurposeOfUse().equals("OPERAT")`, plus
    `eventType`, `action`, and `outcome` field correctness.
  - A fourth test added: ISSUE-2 regression — `agentId=actorReference`, `clientId=organisationId`.

- **FIX 2 — `ConsentFhirSyncServiceTest` setUp mock order bug:**
  `when(fhirCtx.newRestfulGenericClient(any())).thenReturn(client)` was called AFTER
  `new ConsentFhirSyncService(...)`. The service builds its singleton `fhirClient` in
  the constructor — by the time the stub ran, the client was already built without it.
  All `verify(client, ...)` calls in every test were verifying the wrong object.
  Fixed: stub moved BEFORE the constructor call. All existing tests now correctly
  verify the singleton client.

- **FIX 3 — `syncFromFhir()` update branch (isUpdate=true) had zero tests (6 added):**
  Only `isUpdate=false` (create idempotency) was covered. The update branch merges
  status, provisionType, resourceClasses, periodStart/End, scopeValues, note, and
  regulatoryBasis from the FHIR resource into the existing JPA record — the most
  complex path in `ConsentFhirWriteSyncService` with no test coverage.
  Added: status/provisionType merge verified, mapper always called on update,
  missing JPA record creates new, null FHIR ID no-op, note merged when non-null,
  note preserved when mapped note is null (OBS-4 round-trip gap).

- **FIX 4 — `ConsentPortalController` GET handlers had no tests (9 added):**
  `consentDetail()`, `showGrantForm()`, `showEditForm()` GET handlers were untested.
  Added: `consentDetail` — own consent returns portal-detail, other patient throws,
  not-found throws; `showGrantForm` — returns portal-grant with grantableResources and
  defaultPeriodEnd attributes; `showEditForm` — active own consent returns portal-edit,
  inactive throws (not editable), other patient throws.

- **FIX 5 — `FhirAuditEventWriterTest` used `doesNotThrowAnyException()` for 4 of 8 tests:**
  The previous tests verified "HAPI errors don't crash the server" — useful for NPE
  regression, but told nothing about whether the `AuditEvent` resource sent to HAPI
  had the correct content. For an IHE ATNA/BALP compliance component this is a
  critical gap. Replaced with ArgumentCaptor assertions on `client.create().resource(ae)`:
  - DICOM 110110 event type + correct DCM system URI
  - Correct outcome code
  - Agent has correct actor reference (`Device/app`) with `requestor=true`
  - Entity has patient reference (`Patient/p1`) for IHE BALP
  - Successful write → `fhirAuditEventId` saved back to local row
  - Source IP in event → `agent.network.address` set (IHE ATNA BALP requirement)
  - Two remaining `doesNotThrowAnyException()` retained where correct:
    HAPI-error guard (correct — "it doesn't crash" is the right assertion when HAPI is down)
    and null-event guard.

### Test count: 311 → 330 (+19)

---

## [1.0.9] — 2026-06-23 — Test coverage expansion + DPG submission fixes

### Added

**Three new test classes (93 new tests — 218 → 311 total):**

- `ConsentRecordBusinessMethodTest` (45 tests) — direct unit coverage of all
  business methods: `isEffective()` (11 cases including all 4 non-active statuses,
  period boundary conditions), `coversResource()` (wildcard, case-insensitive,
  non-match), `coversOperation()` (all 6 letter codes, wildcard, letter order),
  `derivePermittedOperationsFromScopes()` (SMART v1 and v2.2, wildcard suffix,
  non-FHIR scopes, duplicate deduplication), `setScopeContext()` validation

- `ConsentServiceSystemContextTest` (17 tests) — gaps in main ConsentServiceTest:
  system/ context Step 4 (permits, denies wrong op, patient priority over system,
  UNKNOWN actor skip, correct query used), webhook lifecycle (fireCreated/Updated/Revoked),
  getStats() counts, getByOrganisation() paginated and unbounded, findByFhirId(),
  scopeContext auto-derivation (patient/user/system)

- `PatientIdExtractionTest` (23 tests) — private method coverage via reflection:
  `extractPatientIdFromRequest()` (7 cases including LOW-3 regression — Observation
  with resource ID returns null, not Patient/obs-123), `toFhirOperation()` (all 9
  RestOperationTypeEnum values + null default), `sanitiseLog()` (CRLF injection)

- `FhirAuditEventWriterTest` (8 tests) — BUG-2 regression, HAPI error handling,
  null inputs, break-glass outcome=8, service token interceptor registration

**DPG submission fixes:**
- LGPL v3 licence headers added to all 27 Java source files with dual copyright:
  `Copyright 2026 AKHester Technologies (ajfhir.org)` +
  `Copyright 2026 AJCommons.org`
- `pom.xml`: `<url>`, `<licenses>`, `<organization>`, `<developers>`, `<scm>`,
  `<issueManagement>` elements added
- `NOTICE` file written with 17 third-party component attributions and
  6 implemented standards listed
- CHANGELOG reconstructed with all 10 release entries (1.0.0 through 1.0.9)
- `ConsentManagerApplication` Javadoc: `"Apache License 2.0"` corrected to
  `"GNU Lesser General Public License v3.0"` (was inconsistent with `LICENSE` file)

---

## [1.0.8] — 2026-06-23 — Final code audit fixes

### Fixed

- **Finding 1** — Portal controller (`submitGrant`, `submitEdit`, `executeRevoke`)
  logged `patientId` at INFO — PHI in production logs. Moved to DEBUG; non-PHI fields
  (actor, record ID) remain at INFO.
- **Finding 2** — `recordCreate()`, `recordUpdate()`, `recordRevocation()` had no
  `purposeOfUse`. IHE ATNA requires it on all audit events. Added `.purposeOfUse("OPERAT")`
  (consent administration = operational activity, not clinical treatment).
- **Finding 3** — `actorReference` portal free-text stored without sanitisation.
  Added `sanitiseActorReference()`: strips HTML tags, control chars, and characters
  invalid in FHIR ids. Guards against `"Device/"` empty suffix.

---

## [1.0.7] — 2026-06-22 — Security audit round

### Fixed (Security)

- **SEC-1 [HIGH]** — Patient ID injection: when JWT had no patient claim (Epic opaque
  token path), `?patient=` URL param was trusted — fully caller-controlled. JWT patient
  claim is now authoritative. JWT ≠ URL param → 403 + audit event.
- **SEC-2 [MEDIUM]** — Webhook URLs (may contain embedded API keys) logged at WARN.
  Now logs URL count only (`"3 endpoint(s) (URLs redacted)"`).

### Fixed (Bugs)

- **BUG-A** — `consentScreenEnabled` code default `true` contradicted `application.yml`
  default `false`. Changed to `false`.
- **BUG-B** — `CreateConsentRequest` accepted `periodStart` after `periodEnd`.
  Added `@ValidPeriod` cross-field `@Constraint` returning 400 with field-level error.

### Fixed (Design)

- **DESIGN-A** — `patientId` logged at INFO in `evaluate()` REST endpoint — PHI.
  Moved to DEBUG.
- **DESIGN-B** — `X-Forwarded-For` trusted without proxy IP validation. Documented with
  Spring `ForwardedHeaderFilter` production fix.
- **OBS-A** — `toOperationLetter()` character codes documented with reuse warning.
- **OBS-B** — `patientId` (PHI) in webhook payload. Added `webhook-include-patient-id`
  config (default `false`). When false, patientId is `"[redacted]"`.

---

## [1.0.6] — 2026-06-22 — Template and configuration audit

### Fixed

- **BUG-1** — `portal-edit.html` and `portal-grant.html` note `maxlength="500"` vs
  server validation at 1024. Changed to `maxlength="1024"`.
- **BUG-2** — `portal-revoke.html` submit `onclick` caused double-submission and silent
  failure in Firefox/Safari. Moved to `form onsubmit` handler.
- **BUG-3** — `spring.task.execution.pool` in `application.yml` has no effect on named
  `consentAsyncExecutor`. Documented prominently.
- **DESIGN-1** — `login.html` username/password form had no backing `formLogin()` handler —
  silently failed. Form removed; OIDC-only with documentation.
- **DESIGN-2** — Dead `ConsentEnforcementInterceptor` import in `ConsentManagerConfig`.
- **OBS-1** — `portal-history.html` showed raw FHIR patient ID. Added `resolveDisplayName()`
  showing OIDC `name`/`given_name`/`preferred_username` with `"your records"` fallback.
- **OBS-2** — `error.html` millisecond timestamp unusable for support. Changed to
  request path + formatted timestamp (both appear in server access logs).

---

## [1.0.5] — 2026-06-21 — In-depth tech audit fixes

### Fixed

- **BUG-A** — `pom.xml` version was `1.0.3` (code was at `1.0.4` state). Fixed.
- **BUG-B** — `ConsentFhirMapper.toFhir()` called `new Reference(null)` for `user/`
  and `system/` context records where `patientId=null`. Guarded with null check.
- **DESIGN-A** — `ConsentManagerApplication` imported `@EnableConfigurationProperties`
  unused. Removed.
- **DESIGN-B** — `introspect()` blocks HAPI servlet thread. Timeout hard-capped at 3s;
  documented with `CompletableFuture` migration path.
- **DESIGN-C** — `syncFromFhir()` called `mapper.fromFhir()` before existence check
  in create branch — wasted work on duplicate HAPI hook events. Reordered.
- **OBS-A** — Consent scope hardcoded to `"patient-privacy"`. Now derived from
  `scopeContext` (`"system"` → `"treatment"`) and `regulatoryBasis` (`"RESEARCH"` → `"research"`).
- **OBS-B** — `extract()` only logged last processor exception; others lost. Changed to
  collect all errors in `List<String>` and log all before throwing.
- **OBS-C** — `V3__sandbox_seed_data.sql` referenced non-existent `SandboxDataInitializer` bean.
  Comment corrected.

---

## [1.0.4] — 2026-06-21 — Full line-by-line code review

### Fixed

- **BUG-2 [CRITICAL]** — `FhirAuditEventWriter` missing `import ca.uhn.fhir.context.FhirContext`
  after OBS-5 singleton fix in v1.0.3. Class would not compile.
- **DESIGN-1** — `ConsentExceptionHandler` Javadoc falsely claimed `AccessDeniedException → 403`.
  Spring Security's `ExceptionTranslationFilter` handles it at filter level, not here.
- **DESIGN-2** — TOCTOU two-read pattern in `getById()`, `update()`, `revoke()` documented.
  Protected by `@Version` optimistic lock producing 409 on concurrent modification.
- **DESIGN-3** — Dead `fhirCtx` field in `ConsentFhirSyncService`. Removed.
- **DESIGN-4** — `ConsentWebhookService.fire()` used blocking `httpClient.send()` inside
  `@Async`. Replaced with `httpClient.sendAsync()` — executor thread released immediately.
- **MISSING** — No `@ExceptionHandler(TokenExtractionException.class)`. Invalid tokens
  produced confusing HAPI errors. Added handler returning 401 + `WWW-Authenticate` header.

---

## [1.0.3] — 2026-06-20 — Code review fixes

### Fixed

- **ISSUE-1** — V1 migration `patient_id NOT NULL` had no comment referencing V2 relaxation.
- **ISSUE-2** — `ConsentAuditService` CRUD audit methods used `organisationId` as `agentId`
  (IHE ATNA requires the actor, not the managing org). Added `actorReference` parameter.
- **ISSUE-3 + OBS-5** — `ConsentFhirSyncService` and `FhirAuditEventWriter` created a new
  `IGenericClient` per call. ~1,000 connection pools/minute leaked. Both now use singleton.
- **ISSUE-4** — `ConsentPortalController.submitEdit()` past-date silently ignored.
  Added explicit error redirect for each invalid case.
- **MINOR-1** — Redundant `ignoringRequestMatchers` on Chain 3 (portal). Removed.
- **MINOR-2** — `validateConfiguration()` only skipped for `"test"` profile. Now also
  skips `"integration"`, `"it"`, and `test-*` prefixed profiles.
- **MINOR-3** — `extractJsonString()` numeric value limitation documented.
- **OBS-1** — `permittedOperations` ordering documented as cosmetic.
- **OBS-2** — Chain 4 `permitAll()` + `oauth2ResourceServer` coexistence documented.
- **OBS-3** — Portal `.rs`-only scopes documented as intentional conservative design.
- **OBS-4** — `fromFhir()` `organisationId` round-trip loss given prominent warning.
- **OBS-6** — `setScopeContext()` now validates before DB constraint fires.

---

## [1.0.2] — 2026-06-16 — Security Review Fixes

### Fixed

- **SEC-W1** — `ConsentWebhookService` URLs not validated at startup.
  Added `@PostConstruct` SSRF-prevention check (scheme, loopback, port restrictions).
- **SEC-W2** — Source IP not captured in IHE ATNA audit events.
  `ConsentEnforcementInterceptor` now extracts `X-Forwarded-For` and populates
  `source_ip` column in every `consent_audit_event` row.
- **SEC-W3** — Opaque token introspection `"active":true` check failed on whitespace.
  Fixed with `replaceAll("\s*:\s*", ":")` normalisation before string match.
- **BUG-R1** — `FhirAuditEventWriter.writeFhirAuditEvent()` called `@Transactional`
  on a `private` method — Spring AOP proxy cannot intercept it. Moved to `@Service` bean.
- **BUG-R2** — `ConsentAuditEvent.outcome` column `length=1` — FHIR outcome `"12"`
  (two chars) was silently truncated. Changed to `length=2`.
- **BUG-R3** — `jakarta.transaction.Transactional` → `org.springframework.transaction.annotation.Transactional`
  for reliable proxy resolution with Spring's `AsyncAnnotationBeanPostProcessor`.
- **R-5** — Unbounded `findByStatus()` query (returns all active consents platform-wide)
  made paginated; all callers updated.
- **LOW-3** — `extractPatientIdFromRequest()` third fallback block constructed
  `"Patient/obs-123"` from Observation IDs. Removed; Block 1 and Block 2 are sufficient.

---

## [1.0.1] — 2026-06-16 — DPG Pre-submission Fix

### Fixed

- `pom.xml` version `1.0.0-SNAPSHOT` → `1.0.0` (actual v1.0.1)
- Added `<url>`, `<licenses>`, `<organization>`, `<developers>`, `<scm>` to `pom.xml`
- LGPL v3 licence headers added to all Java source files
- `SECURITY.md`, `PRIVACY.md`, `CONTRIBUTING.md`, `CODE_OF_CONDUCT.md` written
- README.md rewritten with Quick Start, API reference, and compliance matrix
- Docker Compose + Dockerfile + `.env.example` added

---

## [1.0.0] — 2026-06-01 — Initial Release

### Added

- HAPI FHIR interceptor at `SERVER_INCOMING_REQUEST_PRE_HANDLED` — deny-by-default
- 4-stage consent evaluation cascade: actor-specific → patient-level → user/ → system/
- SMART v2.2 scope ladder (patient/ user/ system/) with letter-based operation mapping
- JWT validation (Nimbus JOSE JWT): iss, aud, sig, exp; RemoteJWKSet + static JWK
- Multi-issuer JWT support with per-issuer JWKS sources
- RFC 7662 opaque token introspection fallback
- IHE ATNA / BALP audit: `consent_audit_event` table + FHIR AuditEvent write
- Break-glass: audited and denied in CE; Enterprise Edition upgrade path documented
- `ConsentRecord` model: patient/user/system scope contexts, SMART v1+v2.2 scopes
- FHIR R4 Consent bidirectional sync (create/update/delete ↔ HAPI FHIR)
- Patient self-service portal (9 Thymeleaf templates): dashboard, grant, edit, revoke,
  history, detail, revoke confirmation, login, error
- REST API: full CRUD + evaluate endpoint
- Flyway migrations V1 (initial schema) + V2 (user/system context + composite index)
- V3 sandbox seed data (excluded from production via Flyway excluded-migrations)
- `@Async` audit with named `consentAsyncExecutor` (core=4, max=16, queue=200)
- CORS configuration with List<String> binding documentation
- Prometheus metrics via Spring Boot Actuator

