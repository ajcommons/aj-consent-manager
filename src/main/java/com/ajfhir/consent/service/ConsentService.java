/*
 * AJ FHIR Consent Manager
 * Copyright 2026 AJCommons.org
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.ajfhir.consent.service;

import com.ajfhir.consent.audit.ConsentAuditService;
import com.ajfhir.consent.dto.ConsentDecisionResult;
import com.ajfhir.consent.dto.ConsentStats;
import com.ajfhir.consent.dto.CreateConsentRequest;
import com.ajfhir.consent.dto.UpdateConsentRequest;
import com.ajfhir.consent.model.ConsentRecord;
import com.ajfhir.consent.model.ConsentRecord.ConsentStatus;
import com.ajfhir.consent.model.ConsentRecord.FhirOperation;
import com.ajfhir.consent.model.ConsentRecord.ProvisionType;
import com.ajfhir.consent.repository.ConsentAuditEventRepository;
import com.ajfhir.consent.repository.ConsentRecordRepository;
// BUG-R3 FIX: use org.springframework.transaction.annotation.Transactional consistently.
// jakarta.transaction.Transactional is not always picked up by Spring's AsyncAnnotationBeanPostProcessor
// and can cause subtle transaction manager resolution issues in @Async contexts.
import org.springframework.transaction.annotation.Transactional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;

/**
 * T2 — ConsentService: core consent business logic.
 *
 * <p>Decision algorithm (in priority order):
 * <ol>
 *   <li>Find all active consent records for the patient + actor combination
 *   <li>If none, fall back to patient-level active records
 *   <li>If still none, deny by default
 *   <li>First record covering the requested resource type AND FhirOperation wins
 * </ol>
 */
@Service
public class ConsentService {

    private static final Logger log = LoggerFactory.getLogger(ConsentService.class);

    private final ConsentRecordRepository     consentRepo;
    private final ConsentAuditEventRepository auditRepo;
    private final ConsentAuditService         auditService;
    private final ConsentFhirSyncService      fhirSync;
    private final ConsentWebhookService       webhookService;

    public ConsentService(ConsentRecordRepository consentRepo,
                          ConsentAuditEventRepository auditRepo,
                          ConsentAuditService auditService,
                          ConsentFhirSyncService fhirSync,
                          ConsentWebhookService webhookService) {
        this.consentRepo     = consentRepo;
        this.auditRepo       = auditRepo;
        this.auditService    = auditService;
        this.fhirSync        = fhirSync;
        this.webhookService  = webhookService;
    }

    // ── Decision ──────────────────────────────────────────────────────────

    /**
     * Evaluates whether access should be permitted.
     *
     * @param operation  precise FHIR operation — READ, SEARCH, CREATE, UPDATE, DELETE.
     *                   READ and SEARCH are both HTTP GET but map to different SMART letters.
     * @param httpMethod raw HTTP method string for audit logging only
     * @param sourceIp   client IP address for IHE ATNA audit (SEC-4 fix); may be null
     */
    public ConsentDecisionResult evaluate(String patientId,
                                          String actorReference,
                                          String resourceType,
                                          FhirOperation operation,
                                          String httpMethod,
                                          String purposeOfUse,
                                          String sourceIp) {
        // 1. Actor-specific consent
        List<ConsentRecord> actorRecords =
            consentRepo.findActiveForPatientAndActor(patientId, actorReference);

        Optional<ConsentRecord> match = actorRecords.stream()
            .filter(ConsentRecord::isEffective)
            .filter(r -> r.coversResource(resourceType))
            .filter(r -> r.coversOperation(operation))
            .findFirst();

        // 2. Patient-level fallback — patient-wide records with no actor restriction
        // The actorReference filter here is intentional: findActiveForPatient() returns ALL
        // active records for the patient regardless of actorReference. We only want records
        // with no actor restriction (wildcard patient-level consents). Records with a
        // specific actor were already tried in Step 1 — if they didn't match there, they
        // must not match in Step 2 (different actor, different grant).
        if (match.isEmpty()) {
            match = consentRepo.findActiveForPatient(patientId).stream()
                .filter(r -> r.getActorReference() == null || r.getActorReference().isBlank())
                .filter(ConsentRecord::isEffective)
                .filter(r -> r.coversResource(resourceType))
                .filter(r -> r.coversOperation(operation))
                .findFirst();
        }

        // 3. Actor-level user/ context records (SMART-2 fix: Cerner / user/ scopes)
        // These records have patientId=null — they apply to any patient the actor
        // can access (clinician-level consent). Steps 1 and 2 never find them because
        // both query WHERE patientId = :patientId which never matches a null patientId.
        if (match.isEmpty() && actorReference != null && !actorReference.isBlank()
                && !"UNKNOWN".equals(actorReference)) {
            match = consentRepo.findActiveUserContextForActor(actorReference).stream()
                .filter(ConsentRecord::isEffective)
                .filter(r -> r.coversResource(resourceType))
                .filter(r -> r.coversOperation(operation))
                .findFirst();
        }

        // 4. CE Feature: system/ context records — backend SMART services.
        // system/ scope means a backend service acting without a patient launch
        // context. These records have patientId=null and scopeContext='system'.
        // A system/ consent grants access to ANY patient for the actor, which is
        // appropriate for backend integrations (e.g. bulk export, analytics pipelines).
        // Evaluated last — patient-specific and clinician-level records take priority.
        //
        // BUG FIX: previously called findActiveForActor() which hardcoded
        // scopeContext='user' in JPQL, so system/ records were never returned.
        // Now uses findActiveSystemContextForActor() which queries scopeContext='system'.
        if (match.isEmpty() && actorReference != null && !actorReference.isBlank()
                && !"UNKNOWN".equals(actorReference)) {
            match = consentRepo.findActiveSystemContextForActor(actorReference).stream()
                .filter(ConsentRecord::isEffective)
                .filter(r -> r.coversResource(resourceType))
                .filter(r -> r.coversOperation(operation))
                .findFirst();
            if (match.isPresent()) {
                log.debug("Consent matched via system/ scope — actor={}, resource={}",
                    sl(actorReference), sl(resourceType));
            }
        }

        ConsentDecisionResult result;

        if (match.isPresent()) {
            ConsentRecord record = match.get();
            boolean permitted = record.getProvisionType() == ProvisionType.permit;
            result = ConsentDecisionResult.builder()
                .permitted(permitted)
                .consentRecordId(record.getId())
                .provisionType(record.getProvisionType().name())
                .reason(buildReason(record, resourceType, operation))
                .regulatoryBasis(record.getRegulatoryBasis())
                .build();
        } else {
            result = ConsentDecisionResult.builder()
                .permitted(false)
                // SEC: Do not echo raw patient ID into deny reason — use generic message
                // Full detail is in the audit log (patientId stored separately)
                .reason("No active consent record found for the requested resource and operation")
                .build();
        }

        log.debug("Consent {} — patient={}, resource={}, op={}",
            result.isPermitted() ? "PERMIT" : "DENY",
            sl(patientId), sl(resourceType), operation);

        auditService.recordDecision(patientId, actorReference, resourceType,
            httpMethod, purposeOfUse, sourceIp, result);

        return result;
    }

    /**
     * Convenience overload for callers that do not have a source IP (REST API evaluate endpoint).
     * Derives {@link FhirOperation} from the method: GET→READ, POST→CREATE,
     * PUT/PATCH→UPDATE, DELETE→DELETE. Safe default for API-level evaluation.
     */
    public ConsentDecisionResult evaluate(String patientId,
                                          String actorReference,
                                          String resourceType,
                                          String httpMethod) {
        FhirOperation operation = switch (httpMethod == null ? "" : httpMethod.toUpperCase()) {
            case "POST"   -> FhirOperation.CREATE;
            case "PUT",
                 "PATCH"  -> FhirOperation.UPDATE;
            case "DELETE" -> FhirOperation.DELETE;
            default       -> FhirOperation.READ; // GET, unknown → READ is safe default
        };
        return evaluate(patientId, actorReference, resourceType, operation, httpMethod, null, null);
    }

    /**
     * 5-arg convenience overload used by unit tests.
     * Delegates to the full-signature evaluate with null purposeOfUse and sourceIp.
     */
    public ConsentDecisionResult evaluate(String patientId,
                                          String actorReference,
                                          String resourceType,
                                          FhirOperation operation,
                                          String httpMethod) {
        return evaluate(patientId, actorReference, resourceType, operation, httpMethod, null, null);
    }

    /**
     * Full-signature convenience overload with explicit FhirOperation but without sourceIp.
     * Used by the REST evaluate endpoint which supplies fhirOperation directly.
     */
    public ConsentDecisionResult evaluate(String patientId,
                                          String actorReference,
                                          String resourceType,
                                          FhirOperation operation,
                                          String httpMethod,
                                          String purposeOfUse) {
        return evaluate(patientId, actorReference, resourceType, operation, httpMethod, purposeOfUse, null);
    }

    // ── CRUD ──────────────────────────────────────────────────────────────

    @Transactional
    public ConsentRecord create(CreateConsentRequest req) {
        ConsentRecord record = new ConsentRecord();
        if (req.patientId() != null) {
            record.setPatientId(req.patientId());
        }
        record.setActorReference(req.actorReference());
        // Derive scope context:
        // - Explicit scopeContext from request (if provided) — allows creating system/ records
        // - Fallback: null patientId → "user", non-null → "patient"
        if (req.scopeContext() != null && !req.scopeContext().isBlank()) {
            record.setScopeContext(req.scopeContext());
        } else {
            record.setScopeContext(req.patientId() != null ? "patient" : "user");
        }
        record.setProvisionType(ProvisionType.valueOf(req.provisionType()));
        record.setStatus(ConsentStatus.active);
        record.setResourceClasses(
            req.resourceClasses() != null ? req.resourceClasses() : java.util.List.of());
        record.setScopeValues(
            req.scopeValues() != null ? req.scopeValues() : java.util.List.of());
        record.setPeriodStart(req.periodStart());
        record.setPeriodEnd(req.periodEnd());
        record.setRegulatoryBasis(req.regulatoryBasis());
        record.setOrganisationId(req.organisationId());
        record.setNote(sanitiseText(req.note()));

        ConsentRecord saved = consentRepo.save(record);
        fhirSync.syncToFhir(saved.getId());
        auditService.recordCreate(saved, saved.getActorReference());
        webhookService.fireCreated(saved);

        // Condition 1 FIX: patientId is PHI — moved from INFO → DEBUG.
        // Service-layer logs are collected by log aggregation systems.
        // The audit table captures every CRUD operation with full context.
        log.info("Consent created — id={}, ops={}", saved.getId(), saved.getPermittedOperations());
        log.debug("Consent created — id={}, patient={}, ops={}",
            saved.getId(), saved.getPatientId(), saved.getPermittedOperations());
        return saved;
    }

    @Transactional
    public ConsentRecord update(Long id, UpdateConsentRequest req) {
        ConsentRecord record = consentRepo.findById(id)
            .orElseThrow(() -> new ConsentNotFoundException("Consent not found: " + id));

        if (req.provisionType()   != null) record.setProvisionType(ProvisionType.valueOf(req.provisionType()));
        if (req.resourceClasses() != null) record.setResourceClasses(req.resourceClasses());
        if (req.scopeValues()     != null) record.setScopeValues(req.scopeValues()); // re-derives ops
        if (req.periodEnd()       != null) record.setPeriodEnd(req.periodEnd());
        if (req.note()            != null) record.setNote(sanitiseText(req.note()));

        ConsentRecord saved = consentRepo.save(record);
        fhirSync.syncToFhir(saved.getId());
        auditService.recordUpdate(saved, saved.getActorReference());
        webhookService.fireUpdated(saved);

        log.info("Consent updated — id={}, ops={}", saved.getId(), saved.getPermittedOperations());
        log.debug("Consent updated — id={}, patient={}, ops={}",
            saved.getId(), saved.getPatientId(), saved.getPermittedOperations());
        return saved;
    }

    @Transactional
    public ConsentRecord revoke(Long id, String reason) {
        ConsentRecord record = consentRepo.findById(id)
            .orElseThrow(() -> new ConsentNotFoundException("Consent not found: " + id));

        record.setStatus(ConsentStatus.inactive);

        // Build the revocation note, capped to fit the VARCHAR(1024) column.
        // The existing note plus the revocation suffix must not exceed 1024 chars.
        // PostgreSQL raises a string_data_right_truncation error on overflow; we truncate
        // explicitly here so the revocation always succeeds and the reason is preserved.
        String suffix      = "Revoked: " + sanitiseText(reason);
        String existingNote = record.getNote() != null ? record.getNote() : "";
        String combined;
        if (existingNote.isBlank()) {
            combined = suffix;
        } else {
            combined = existingNote + " | " + suffix;
        }
        if (combined.length() > 1024) {
            combined = combined.substring(0, 1021) + "...";
        }
        record.setNote(combined);

        ConsentRecord saved = consentRepo.save(record);
        fhirSync.syncToFhir(saved.getId());
        auditService.recordRevocation(saved, saved.getActorReference(), reason);
        webhookService.fireRevoked(saved);

        log.info("Consent revoked — id={}", saved.getId());
        log.debug("Consent revoked — id={}, patient={}", saved.getId(), saved.getPatientId());
        return saved;
    }

    // ── Reads ─────────────────────────────────────────────────────────────

    /**
     * Returns paginated consent history for a patient (all statuses), newest first.
     * Default page size 50 — callers can pass a larger limit if needed.
     * Capped at 200 to prevent OOM on patients with large histories.
     */
    public List<ConsentRecord> getConsentHistory(String patientId) {
        return consentRepo.findByPatientIdOrderByCreatedAtDesc(
            patientId, org.springframework.data.domain.PageRequest.of(0, 200))
            .getContent();
    }

    /**
     * Returns paginated active consents for a patient, newest first.
     * A patient will rarely have more than a handful of active consents,
     * but the query is paged defensively.
     */
    public List<ConsentRecord> getActiveConsents(String patientId) {
        return consentRepo.findByPatientIdAndStatusOrderByCreatedAtDesc(
            patientId, ConsentStatus.active,
            org.springframework.data.domain.PageRequest.of(0, 100))
            .getContent();
    }

    public Optional<ConsentRecord> findById(Long id)                  { return consentRepo.findById(id); }
    public Optional<ConsentRecord> findByFhirId(String fhirConsentId) { return consentRepo.findByFhirConsentId(fhirConsentId); }

    // ── Admin ─────────────────────────────────────────────────────────────

    /**
     * @deprecated Use {@link #getByOrganisation(String, Pageable)} instead.
     *             This overload returns an unbounded list — on large organisations
     *             it risks OOM and exposes all consent records in one response.
     *             The REST API already uses the paginated overload. This overload
     *             is retained for backward compatibility only.
     */
    @Deprecated(since = "1.0.20", forRemoval = true)
    public List<ConsentRecord> getByOrganisation(String organisationId) {
        return consentRepo.findByOrganisationIdOrderByCreatedAtDesc(organisationId);
    }

    /** Paginated overload — use this from the REST API to prevent OOM on large orgs. */
    public List<ConsentRecord> getByOrganisation(String organisationId,
            org.springframework.data.domain.Pageable pageable) {
        return consentRepo.findByOrganisationIdOrderByCreatedAtDesc(organisationId, pageable)
            .getContent();
    }

    /**
     * Returns aggregate consent statistics. ConsentStats is in the dto package
     * to avoid a service→controller import dependency.
     */
    public ConsentStats getStats() {
        long active    = consentRepo.countByStatus(ConsentStatus.active);
        // BUG-1 FIX: this is inactiveCount in ConsentStats (renamed from revokedCount).
        // Revocations set status=inactive, but so do admin updates. This count
        // represents all inactive records, not only patient-revoked ones.
        long inactive  = consentRepo.countByStatus(ConsentStatus.inactive);
        long decisions = auditRepo.count();
        return new ConsentStats(active, inactive, decisions);
    }

    // ── Private ───────────────────────────────────────────────────────────

    /**
     * SEC-12: Strip HTML tags and control characters from free-text fields
     * (note, revocation reason) so they cannot carry HTML injection payloads
     * into FHIR resources or downstream consumers.
     */
    private static String sanitiseText(String text) {
        if (text == null) return null;
        // Remove HTML tags, then collapse multiple spaces
        return text.replaceAll("<[^>]*>", "")
                   .replaceAll("[\x00-\x08\x0B\x0C\x0E-\x1F\x7F]", "")
                   .trim();
    }

    private static String sl(String v) {
        // SEC-7: sanitise log params — prevent log injection by escaping
        // LF, CR, and TAB. Bug fix: previous version searched \n twice;
        // second replace now correctly targets \r.
        if (v == null) return "null";
        return v.replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }

    private String buildReason(ConsentRecord record, String resourceType, FhirOperation op) {
        String ops = record.getPermittedOperations().isBlank()
            ? "all operations"
            : record.getPermittedOperations();
        return String.format(
            "provision.type=%s · %s in provision.class · operation=%s in permitted_operations=%s · status=active · period valid",
            record.getProvisionType().name(), resourceType, op, ops);
    }

    public static class ConsentNotFoundException extends RuntimeException {
        public ConsentNotFoundException(String msg) { super(msg); }
    }
}
