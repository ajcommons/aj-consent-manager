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
package com.ajfhir.consent.audit;

import com.ajfhir.consent.dto.ConsentDecisionResult;
import com.ajfhir.consent.model.ConsentAuditEvent;
import com.ajfhir.consent.model.ConsentRecord;
import com.ajfhir.consent.repository.ConsentAuditEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

/**
 * T4 — IHE ATNA-compliant audit service.
 *
 * <p>Writes {@link ConsentAuditEvent} rows to the local audit table AND
 * creates FHIR {@code AuditEvent} resources on HAPI FHIR JPA.
 *
 * <p>All methods are {@code @Async} — they never block the FHIR request path.
 *
 * <p>BUG-R1 FIX: The FHIR AuditEvent write has been extracted to
 * {@link FhirAuditEventWriter}, a separate {@code @Service} bean.
 * Previously {@code writeFhirAuditEvent} was a {@code private} method
 * inside this class annotated with {@code @Transactional}. Spring AOP only
 * intercepts {@code @Transactional} on public methods called through the
 * proxy boundary — a private self-call bypasses the proxy entirely, so the
 * annotation was silently ignored. The {@code auditRepo.save(event)} that
 * writes {@code fhir_audit_event_id} back had no transaction, leaving audit
 * rows with a null FHIR ID on any interruption. Delegating to an injected
 * service crosses the proxy boundary and the transaction fires correctly.
 *
 * <p>IHE ATNA profile alignment:
 * <ul>
 *   <li>AuditEvent.type = DICOM code 110110 (Patient Record)
 *   <li>AuditEvent.subtype = CRUD operation codes
 *   <li>AuditEvent.agent = requesting system
 *   <li>AuditEvent.entity = patient (BALP-conformant — NOT as a second agent)
 *   <li>AuditEvent.source = this Consent Manager service
 * </ul>
 */
@Service
public class ConsentAuditService {

    private static final Logger log = LoggerFactory.getLogger(ConsentAuditService.class);

    private final ConsentAuditEventRepository auditRepo;
    private final FhirAuditEventWriter         fhirWriter;

    public ConsentAuditService(ConsentAuditEventRepository auditRepo,
                                FhirAuditEventWriter fhirWriter) {
        this.auditRepo   = auditRepo;
        this.fhirWriter  = fhirWriter;
    }

    // ── Decision audit ─────────────────────────────────────────────────────

    @Async("consentAsyncExecutor")
    public void recordDecision(String patientId,
                               String actorReference,
                               String resourceType,
                               String httpMethod,
                               String purposeOfUse,
                               String sourceIp,
                               ConsentDecisionResult result) {
        String decision = result.isPermitted() ? "permit" : "deny";
        String outcome  = result.isPermitted() ? "0" : "4";

        ConsentAuditEvent event = ConsentAuditEvent.builder()
            .eventType("consent-decision")
            .action("E")              // Execute
            .outcome(outcome)
            .outcomeDesc(result.getReason())
            .patientId(patientId)
            .agentId(actorReference)
            .resourceType(resourceType)
            .httpMethod(httpMethod)
            .consentDecision(decision)
            .consentRecordId(result.getConsentRecordId())
            .purposeOfUse(purposeOfUse != null ? purposeOfUse : "TREATMENT")
            .sourceIp(sourceIp)   // SEC-4 FIX: populate source_ip for IHE ATNA audit
            .build();

        ConsentAuditEvent saved = auditRepo.save(event);
        // BUG-R1 FIX: delegate to separate @Service bean so @Transactional fires.
        fhirWriter.writeFhirAuditEvent(saved, patientId, actorReference);

        log.debug("Audit recorded — decision={}, patient={}, resource={}",
            decision, patientId, resourceType);
    }

    // ── CRUD audit ─────────────────────────────────────────────────────────

    // ── Emergency access audit ────────────────────────────────────────────
    //
    // Called by ConsentEnforcementInterceptor when a request carries a
    // break_glass=true JWT claim but no active consent record exists.
    //
    // Community Edition behaviour:
    //   - Records a "break-glass-attempt" audit event with outcome 8 (serious failure)
    //   - Logs a WARNING with the emergency reason
    //   - Does NOT grant access — the interceptor throws 403 after calling this
    //
    // Enterprise Edition extends this by:
    //   - Creating a BreakGlassAuditEntry (separate table, requires review workflow)
    //   - Granting temporary access with a time-limited synthetic consent record
    //   - Notifying the compliance officer via email/SMS
    //
    // The audit record here ensures the attempt is never silently dropped:
    // compliance officers can query event_type='break-glass-attempt' to review
    // all emergency access attempts that were denied in the CE deployment.

    @Async("consentAsyncExecutor")
    public void recordEmergencyAttempt(String patientId,
                                        String actorReference,
                                        String resourceType,
                                        String emergencyReason,
                                        String sourceIp) {
        String safeReason = emergencyReason != null ? emergencyReason : "no reason provided";

        ConsentAuditEvent event = ConsentAuditEvent.builder()
            .eventType("break-glass-attempt")
            .action("E")               // Execute
            .outcome("8")              // Serious failure — access was not granted
            .outcomeDesc("Emergency access attempted — no active consent record. " +
                         "Reason: " + truncate(safeReason, 400))
            .patientId(patientId)
            .agentId(actorReference)
            .resourceType(resourceType)
            .purposeOfUse("EMERGENCY")
            .consentDecision("deny")   // CE always denies break-glass
            .sourceIp(sourceIp)
            .build();

        auditRepo.save(event);

        // Fire-and-forget FHIR AuditEvent with DICOM 110110 subtype
        // so syslog collectors and compliance dashboards see the event
        fhirWriter.writeFhirAuditEvent(event, patientId, actorReference);

        log.warn("BREAK-GLASS ATTEMPT — patient={}, actor={}, resource={}, reason={}, ip={} " +
                 "— DENIED in CE (Enterprise Edition required for automatic override)",
            sanitiseLog(patientId), sanitiseLog(actorReference),
            sanitiseLog(resourceType), sanitiseLog(safeReason), sourceIp);
    }

    // ── Helpers ───────────────────────────────────────────────────────────

    private static String truncate(String s, int max) {
        return s != null && s.length() > max ? s.substring(0, max) + "..." : s;
    }

    private static String sanitiseLog(String v) {
        if (v == null) return "null";
        return v.replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t");
    }

    /**
     * ISSUE-2 FIX: agentId now receives actorReference (the SMART client that
     * triggered the create), not organisationId. An IHE ATNA audit event's
     * agent must identify the entity that performed the action, not the managing
     * organisation. organisationId is preserved in clientId for cross-referencing.
     */
    @Async("consentAsyncExecutor")
    public void recordCreate(ConsentRecord record, String actorReference) {
        auditRepo.save(ConsentAuditEvent.builder()
            .eventType("consent-create")
            .action("C")
            .outcome("0")
            .outcomeDesc("Consent record created")
            .patientId(record.getPatientId())
            .agentId(actorReference != null ? actorReference : record.getOrganisationId())
            .clientId(record.getOrganisationId())
            .consentDecision(record.getProvisionType().name())
            .consentRecordId(record.getId())
            // Finding 2 FIX: IHE ATNA requires purposeOfUse on all audit events.
            // CRUD operations are consent administration — "OPERAT" (Operations)
            // is the correct IHE purpose code. Decisions use "TREATMENT" or the
            // JWT purpose_of_use claim. Revocation uses "OPERAT" as well.
            .purposeOfUse("OPERAT")
            .build());
    }

    /** ISSUE-2 FIX: agentId = actorReference (who updated), clientId = organisationId. */
    @Async("consentAsyncExecutor")
    public void recordUpdate(ConsentRecord record, String actorReference) {
        auditRepo.save(ConsentAuditEvent.builder()
            .eventType("consent-update")
            .action("U")
            .outcome("0")
            .outcomeDesc("Consent record updated")
            .patientId(record.getPatientId())
            .agentId(actorReference != null ? actorReference : record.getOrganisationId())
            .clientId(record.getOrganisationId())
            .consentDecision(record.getProvisionType().name())
            .consentRecordId(record.getId())
            .purposeOfUse("OPERAT")  // Finding 2 FIX: consent administration operation
            .build());
    }

    /** ISSUE-2 FIX: agentId = actorReference (who revoked), clientId = organisationId. */
    @Async("consentAsyncExecutor")
    public void recordRevocation(ConsentRecord record, String actorReference, String reason) {
        auditRepo.save(ConsentAuditEvent.builder()
            .eventType("consent-revocation")
            .action("U")
            .outcome("0")
            .outcomeDesc("Consent revoked: " + truncate(reason, 400))
            .patientId(record.getPatientId())
            .agentId(actorReference != null ? actorReference : record.getOrganisationId())
            .clientId(record.getOrganisationId())
            .consentRecordId(record.getId())
            // AUDIT-1 FIX: set consentDecision on revocation rows.
            // recordCreate and recordUpdate both set this; recordRevocation omitted it,
            // leaving consent_decision=null on all revocation audit rows.
            // A revoked consent was always a permit (you can only revoke what you granted).
            .consentDecision(record.getProvisionType() != null
                ? record.getProvisionType().name() : "permit")
            .purposeOfUse("OPERAT")  // Finding 2 FIX: consent revocation is administrative
            .build());
    }
}
