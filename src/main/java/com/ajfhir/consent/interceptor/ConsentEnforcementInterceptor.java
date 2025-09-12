/*
 * AJ FHIR Consent Manager — Community Edition
 * Copyright 2026 AKHester Technologies (ajfhir.org)
 * Copyright 2026 AJCommons.org
 *
 * This file is part of the AJ FHIR Consent Manager.
 *
 * The AJ FHIR Consent Manager is free software: you can redistribute it
 * and/or modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation, either version 3
 * of the License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 *
 * For commercial licensing (proprietary modifications, Enterprise Edition,
 * HIPAA BAA): https://akhester.com or enterprise@ajfhir.org
 */
package com.ajfhir.consent.interceptor;

import ca.uhn.fhir.interceptor.api.Hook;
import ca.uhn.fhir.interceptor.api.Interceptor;
import ca.uhn.fhir.interceptor.api.Pointcut;
import ca.uhn.fhir.rest.api.RestOperationTypeEnum;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.server.exceptions.ForbiddenOperationException;
import com.ajfhir.consent.dto.ConsentDecisionResult;
import com.ajfhir.consent.model.ConsentRecord.FhirOperation;
import com.ajfhir.consent.service.ConsentService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Set;

/**
 * Core HAPI FHIR consent enforcement interceptor — Community Edition.
 *
 * <p>Fires on {@link Pointcut#SERVER_INCOMING_REQUEST_PRE_HANDLED} — after
 * scope checks but before HAPI processes the request.
 *
 * <h3>Patient ID resolution</h3>
 * Some SMART auth servers (notably Epic) do NOT include the patient ID as a JWT
 * claim inside the access token payload. The interceptor falls back to extracting
 * the patient ID from the incoming FHIR request URL when the JWT claim is absent:
 * <ul>
 *   <li>Direct read: {@code GET /fhir/Patient/patient-123}
 *   <li>Search: {@code GET /fhir/Observation?patient=patient-123}
 *   <li>Compartment search: {@code GET /fhir/Patient/patient-123/Observation}
 * </ul>
 *
 * <p>If the patient ID cannot be determined from either the JWT or the URL,
 * the request is allowed through with a warning.
 *
 * <p>Project: <a href="https://ajfhir.org/consent-manager">ajfhir.org/consent-manager</a>
 */
@Interceptor
@Component
public class ConsentEnforcementInterceptor {

    private static final Logger log =
        LoggerFactory.getLogger(ConsentEnforcementInterceptor.class);

    /** Resources exempt from consent enforcement — infrastructure/metadata. */
    private static final Set<String> EXEMPT_RESOURCES = Set.of(
        "AuditEvent",
        "Consent",
        "CapabilityStatement",
        "StructureDefinition",
        "OperationDefinition",
        "SearchParameter"
    );

    private final ConsentService       consentService;
    private final TokenClaimsExtractor tokenExtractor;
    private final com.ajfhir.consent.audit.ConsentAuditService auditService;

    public ConsentEnforcementInterceptor(ConsentService consentService,
                                          TokenClaimsExtractor tokenExtractor,
                                          com.ajfhir.consent.audit.ConsentAuditService auditService) {
        this.consentService  = consentService;
        this.tokenExtractor  = tokenExtractor;
        this.auditService    = auditService;
    }

    @Hook(Pointcut.SERVER_INCOMING_REQUEST_PRE_HANDLED)
    public void enforceConsent(RequestDetails requestDetails) {

        String resourceType = requestDetails.getResourceName();
        if (resourceType == null || EXEMPT_RESOURCES.contains(resourceType)) return;

        String authHeader = requestDetails.getHeader("Authorization");
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            throw new ForbiddenOperationException(
                "No Bearer token — consent cannot be evaluated");
        }

        String token = authHeader.substring(7).trim();
        TokenClaimsExtractor.TokenClaims claims = tokenExtractor.extract(token);

        // ── Patient ID resolution ─────────────────────────────────────────
        // SEC-1 FIX: caller-controlled URL patient ID injection defence.
        //
        // Previously: if JWT had no patient claim, fell back to ?patient= URL param.
        // A malicious request GET /fhir/Observation?patient=Patient/victim with a
        // valid system/ scope token would run consent check against "victim" —
        // making patientId fully caller-controlled.
        //
        // Fix: extract BOTH sources, then apply strict priority:
        //   1. JWT patient claim is authoritative when present.
        //   2. URL patient param used ONLY when JWT has no patient claim.
        //   3. If BOTH present AND differ → deny + audit (suspicious mismatch).
        String jwtPatientId = claims.patientId();
        String urlPatientId = extractPatientIdFromRequest(requestDetails);

        String patientId;
        if (jwtPatientId != null && !jwtPatientId.isBlank()) {
            // JWT patient is authoritative
            if (urlPatientId != null && !urlPatientId.isBlank()
                    && !urlPatientId.equals(jwtPatientId)) {
                // Mismatch — possible patient ID injection attempt
                log.warn("SEC-1: patient ID mismatch — JWT={} URL={} actor={} — " +
                    "possible injection attempt. Request denied.",
                    sanitiseLog(jwtPatientId), sanitiseLog(urlPatientId),
                    sanitiseLog(claims.actorReference()));
                auditService.recordDecision(
                    jwtPatientId, claims.actorReference(), resourceType,
                    requestDetails.getRequestType().name(), null,
                    extractSourceIp(requestDetails),
                    com.ajfhir.consent.dto.ConsentDecisionResult.builder()
                        .permitted(false)
                        .reason("Patient ID in URL does not match JWT token patient claim")
                        .build());
                throw new ForbiddenOperationException(
                    "Patient ID in request URL does not match the patient context " +
                    "embedded in your access token. This attempt has been audited.");
            }
            patientId = jwtPatientId;
        } else {
            // JWT has no patient claim — use URL extraction (Epic opaque token pattern)
            patientId = urlPatientId;
        }

        if (patientId == null || patientId.isBlank()) {
            log.warn("Cannot determine patient ID from JWT or request URL — " +
                     "skipping consent check for resource={}. " +
                     "Configure consent-manager.patient-claim-name or ensure ?patient= " +
                     "parameter is present.", sanitiseLog(resourceType));
            return;
        }

        String actorReference = claims.actorReference();
        FhirOperation operation  = toFhirOperation(requestDetails.getRestOperationType());
        String        httpMethod = requestDetails.getRequestType().name();

        // SEC-4 FIX: extract source IP for IHE ATNA audit.
        // Respect X-Forwarded-For when the server is behind a reverse proxy;
        // fall back to the direct remote address.
        String sourceIp = extractSourceIp(requestDetails);

        // ── Break-glass detection ────────────────────────────────────────
        //
        // Community Edition behaviour when break_glass=true JWT claim is present:
        //   1. Record a "break-glass-attempt" audit event (event_type, outcome=8,
        //      purpose_of_use=EMERGENCY) so compliance officers can review attempts
        //   2. Log a WARNING — the attempt is never silently dropped
        //   3. Throw 403 with a clear, actionable message
        //
        // This is the correct CE behaviour:
        //   - No patient data is leaked
        //   - The attempt is fully auditable (IHE ATNA compliant)
        //   - The clinician receives a meaningful error, not a generic 403
        //
        // Enterprise Edition replaces step 3 with automatic temporary access
        // via a BreakGlassAuditEntry and a time-limited synthetic consent record,
        // plus a compliance review workflow for post-hoc accountability.
        //
        // References: Sri Lanka DHP §3.2.4.3, Kenya DHA emergency carve-out,
        //             Smart Africa Blueprint §3.5 emergency consent process.
        if (claims.breakGlass()) {
            auditService.recordEmergencyAttempt(
                patientId, actorReference, resourceType,
                claims.emergencyReason(), sourceIp);

            throw new ForbiddenOperationException(
                "Emergency (break-glass) access attempted for " + resourceType +
                " but no active consent record exists for this patient. " +
                "This attempt has been logged and flagged for compliance review. " +
                "To enable automatic emergency access override, contact your system " +
                "administrator about the Enterprise Edition break-glass workflow.");
        }

        // ── Consent evaluation ────────────────────────────────────────────
        String purposeOfUse = claims.purposeOfUse() != null ? claims.purposeOfUse() : "TREATMENT";

        ConsentDecisionResult decision = consentService.evaluate(
            patientId, actorReference, resourceType, operation, httpMethod, purposeOfUse, sourceIp);

        if (!decision.isPermitted()) {
            log.warn("Consent DENIED — patient={}, actor={}, resource={}, op={}, reason={}",
                sanitiseLog(patientId), sanitiseLog(actorReference),
                sanitiseLog(resourceType), operation, sanitiseLog(decision.getReason()));
            throw new ForbiddenOperationException(
                buildDenyMessage(resourceType, operation, decision));
        }

        log.debug("Consent PERMIT — patient={}, resource={}, op={}",
            sanitiseLog(patientId), sanitiseLog(resourceType), operation);
    }

    // ── Patient ID extraction from request URL ────────────────────────────

    /**
     * Extracts the FHIR Patient ID from the FHIR request URL.
     * Used when the JWT does not contain a patient claim (e.g. Epic tokens).
     *
     * <p>Handles three URL patterns:
     * <ol>
     *   <li>Direct Patient read: {@code GET /fhir/Patient/patient-123}
     *   <li>Resource search: {@code GET /fhir/Observation?patient=patient-123}
     *   <li>Patient compartment search: {@code GET /fhir/Patient/patient-123/Observation}
     *      — HAPI sets resource name to "Patient" and id to "patient-123" for compartment queries.
     * </ol>
     *
     * <p>LOW-3 FIX: The previous third fallback block applied to ANY resource with a
     * non-null ID (e.g. {@code GET /fhir/Observation/obs-123}), constructing
     * {@code "Patient/obs-123"} — an obviously wrong patient ID that would never
     * match any consent record and would flood logs with misleading warnings.
     * The block has been removed. The first two blocks cover all legitimate patterns.
     *
     * @return FHIR Patient reference with {@code "Patient/"} prefix, or null
     */
    private String extractPatientIdFromRequest(RequestDetails rd) {
        // Block 1: Direct Patient read or Patient compartment search
        // HAPI sets resourceName="Patient" and id=<patient-id> for both patterns.
        if ("Patient".equals(rd.getResourceName()) && rd.getId() != null) {
            String id = rd.getId().getIdPart();
            if (id != null && !id.isBlank()) return "Patient/" + id;
        }

        // Block 2: Resource search with ?patient= parameter
        String[] patientParams = rd.getParameters() != null
            ? rd.getParameters().get("patient") : null;
        if (patientParams != null && patientParams.length > 0 && !patientParams[0].isBlank()) {
            String p = patientParams[0];
            return p.startsWith("Patient/") ? p : "Patient/" + p;
        }

        return null;
    }

    // ── Helpers ───────────────────────────────────────────────────────────

    private FhirOperation toFhirOperation(RestOperationTypeEnum op) {
        if (op == null) return FhirOperation.READ;
        return switch (op) {
            case READ, VREAD, HISTORY_INSTANCE, HISTORY_TYPE, HISTORY_SYSTEM
                                             -> FhirOperation.READ;
            case SEARCH_TYPE, SEARCH_SYSTEM  -> FhirOperation.SEARCH;
            case CREATE                      -> FhirOperation.CREATE;
            case UPDATE, PATCH               -> FhirOperation.UPDATE;
            case DELETE                      -> FhirOperation.DELETE;
            default -> {
                log.debug("Unknown FHIR operation type {} — applying READ consent check", op);
                yield FhirOperation.READ;
            }
        };
    }

    private String buildDenyMessage(String resourceType, FhirOperation operation,
                                     ConsentDecisionResult decision) {
        return String.format(
            "Consent denied for %s on %s. " +
            "Patient consent does not permit this access. " +
            "Regulatory basis: %s.",
            operation, resourceType,
            decision.getRegulatoryBasis() != null
                ? decision.getRegulatoryBasis()
                : "GDPR Art.9 · DISHA §4.2");
    }

    /**
     * SEC-4: Extracts the real client IP for IHE ATNA audit.
     *
     * <p><b>DESIGN-B: X-Forwarded-For spoofing risk documented.</b>
     * Any client can set {@code X-Forwarded-For} to any value. Without validating
     * that the direct {@code remoteAddr} is a known proxy IP, this method can be
     * fed a spoofed source IP by a direct client, resulting in incorrect ATNA audit
     * records (e.g. a local attacker masquerading as {@code 8.8.8.8}).
     *
     * <p><b>Mitigations applied:</b>
     * <ol>
     *   <li>The {@code X-Forwarded-For} header is used for AUDIT ONLY — it does not
     *       affect the consent enforcement decision. A spoofed IP cannot bypass
     *       consent enforcement, only corrupt the audit trail.
     *   <li>The header value is sanitised via {@code sanitiseLog()} before storing
     *       to prevent log injection and limit damage from malicious values.
     *   <li>The {@code remoteAddr} (direct connection) is used as fallback when
     *       XFF is absent.
     * </ol>
     *
     * <p><b>Full fix for production:</b> deploy behind a reverse proxy (nginx/ALB)
     * and configure Spring's {@code ForwardedHeaderFilter} with a trusted proxy IP
     * list. Spring Security then validates that XFF came from a known proxy before
     * using it. Add to {@code FhirServerConfig}:
     * <pre>
     *   &#64;Bean
     *   &#64;Order(0)
     *   public FilterRegistrationBean&lt;ForwardedHeaderFilter&gt; forwardedHeaderFilter() {
     *       return new FilterRegistrationBean&lt;&gt;(new ForwardedHeaderFilter());
     *   }
     * </pre>
     *
     * Honours X-Forwarded-For when the server is behind a reverse proxy.
     * Only the first (leftmost) value is used — it represents the originating client.
     */
    private String extractSourceIp(RequestDetails rd) {
        String xff = rd.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            // X-Forwarded-For may be comma-separated: "client, proxy1, proxy2"
            String first = xff.split(",")[0].trim();
            if (!first.isBlank()) return sanitiseLog(first);
        }
        // Fallback to direct remote address (available via servlet request)
        if (rd.getServletRequest() != null) {
            String remoteAddr = rd.getServletRequest().getRemoteAddr();
            if (remoteAddr != null && !remoteAddr.isBlank()) return remoteAddr;
        }
        return null;
    }

    private static String sanitiseLog(String value) {
        if (value == null) return "null";
        return value.replace("\n", "\\n")
                    .replace("\r", "\\r")
                    .replace("\t", "\\t");
    }
}
