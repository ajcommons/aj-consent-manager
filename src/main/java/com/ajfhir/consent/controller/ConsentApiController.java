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
package com.ajfhir.consent.controller;

import com.ajfhir.consent.dto.ConsentDecisionResult;
import com.ajfhir.consent.dto.ConsentRecordView;
import com.ajfhir.consent.dto.ConsentStats;
import com.ajfhir.consent.dto.CreateConsentRequest;
import com.ajfhir.consent.dto.UpdateConsentRequest;
import com.ajfhir.consent.model.ConsentRecord;
import com.ajfhir.consent.service.ConsentService;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;

import java.util.List;

/**
 * REST API for Consent resource management.
 *
 * <p>All endpoints return {@link ConsentRecordView} — a safe DTO projection
 * of the JPA entity. The raw entity is never serialised to JSON, preventing
 * accidental exposure of internal fields (version, fhirConsentId, organisationId).
 */
@Tag(name = "Consent Manager",
     description = "CRUD operations and consent enforcement evaluation. "
                 + "All endpoints require a Bearer JWT. "
                 + "Evaluate requires SYSTEM or ADMIN; all others require CLINICIAN or ADMIN.")
@RestController
@RequestMapping("/api/consent")
public class ConsentApiController {

    private static final Logger log = LoggerFactory.getLogger(ConsentApiController.class);

    private final ConsentService consentService;

    public ConsentApiController(ConsentService consentService) {
        this.consentService = consentService;
    }

    // ── CRUD ───────────────────────────────────────────────────────────────

    @Operation(summary = "Create consent record",
               description = "Creates a new SMART on FHIR consent record. "
                           + "Automatically syncs to HAPI FHIR and fires webhook events.")
    @ApiResponses({
        @ApiResponse(responseCode = "201", description = "Consent created"),
        @ApiResponse(responseCode = "400", description = "Validation failure"),
        @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer token"),
        @ApiResponse(responseCode = "403", description = "Insufficient role")
    })
    @PostMapping
    @PreAuthorize("hasAnyRole('CLINICIAN','ADMIN')")
    public ResponseEntity<ConsentRecordView> create(
            @Valid @RequestBody CreateConsentRequest req) {
        return ResponseEntity.status(HttpStatus.CREATED)
            .body(ConsentRecordView.from(consentService.create(req)));
    }

    @GetMapping("/patient/{patientId}")
    @PreAuthorize("hasAnyRole('CLINICIAN','ADMIN') or #patientId == 'Patient/' + authentication.name or #patientId == authentication.name")
    public ResponseEntity<List<ConsentRecordView>> getByPatient(
            @PathVariable String patientId,
            @RequestParam(defaultValue = "false") boolean activeOnly) {
        List<ConsentRecord> records = activeOnly
            ? consentService.getActiveConsents(patientId)
            : consentService.getConsentHistory(patientId);
        return ResponseEntity.ok(records.stream().map(ConsentRecordView::from).toList());
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('CLINICIAN','ADMIN')")
    public ResponseEntity<ConsentRecordView> getById(
            @PathVariable Long id,
            org.springframework.security.core.Authentication auth) {
        return consentService.findById(id)
            .filter(r -> isAuthorisedForRecord(r, auth))
            .map(r -> ResponseEntity.ok(ConsentRecordView.from(r)))
            .orElse(ResponseEntity.notFound().build());
    }

    @GetMapping("/fhir/{fhirId}")
    @PreAuthorize("hasAnyRole('CLINICIAN','ADMIN')")
    public ResponseEntity<ConsentRecordView> getByFhirId(
            @PathVariable String fhirId,
            org.springframework.security.core.Authentication auth) {
        return consentService.findByFhirId(fhirId)
            .filter(r -> isAuthorisedForRecord(r, auth))
            .map(r -> ResponseEntity.ok(ConsentRecordView.from(r)))
            .orElse(ResponseEntity.notFound().build());
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAnyRole('CLINICIAN','ADMIN')")
    public ResponseEntity<ConsentRecordView> update(
            @PathVariable Long id,
            @Valid @RequestBody UpdateConsentRequest req,
            org.springframework.security.core.Authentication auth) {
        return consentService.findById(id)
            .filter(r -> isAuthorisedForRecord(r, auth))
            .map(r -> ResponseEntity.ok(ConsentRecordView.from(consentService.update(id, req))))
            .orElse(ResponseEntity.notFound().build());
    }

    @Operation(summary = "Revoke a consent record",
               description = "Sets status to inactive. Fires webhook and syncs FHIR resource.")
    @PostMapping("/{id}/revoke")
    @PreAuthorize("hasAnyRole('CLINICIAN','ADMIN')")
    public ResponseEntity<ConsentRecordView> revoke(
            @PathVariable Long id,
            @RequestParam(defaultValue = "Clinician-initiated revocation") String reason,
            org.springframework.security.core.Authentication auth) {
        // Cap reason length server-side — sanitiseText strips HTML but doesn't truncate,
        // and an unbounded string would pass through to the note concatenation in revoke().
        String safeReason = (reason.length() > 256) ? reason.substring(0, 256) : reason;
        return consentService.findById(id)
            .filter(r -> isAuthorisedForRecord(r, auth))
            .map(r -> ResponseEntity.ok(ConsentRecordView.from(consentService.revoke(id, safeReason))))
            .orElse(ResponseEntity.notFound().build());
    }

    // ── Decision evaluation ────────────────────────────────────────────────

    @Operation(summary = "Evaluate consent decision",
               description = "Called by JamGateway on every FHIR request. "
                           + "Returns permit/deny decision based on the 4-stage cascade. "
                           + "Requires SYSTEM or ADMIN role.")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "Decision returned (may be permit or deny)"),
        @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer token"),
        @ApiResponse(responseCode = "403", description = "Insufficient role — SYSTEM or ADMIN required")
    })
    @SecurityRequirement(name = "bearerAuth")
    @PostMapping("/evaluate")
    @PreAuthorize("hasRole('SYSTEM') or hasRole('ADMIN')")
    public ResponseEntity<ConsentDecisionResult> evaluate(
            @RequestParam String patientId,
            @RequestParam String actorReference,
            @RequestParam String resourceType,
            @RequestParam(required = false) String fhirOperation,
            @RequestParam(defaultValue = "GET") String httpMethod,
            @RequestParam(required = false, defaultValue = "TREATMENT") String purposeOfUse,
            org.springframework.security.core.Authentication auth) {

        // DESIGN-A FIX: patientId moved from INFO → DEBUG.
        // The evaluate endpoint is called by JamGateway on every FHIR request.
        // Logging patientId at INFO creates PHI in production logs — a HIPAA/PDPA
        // violation if logs are stored, shipped to aggregation, or accidentally exposed.
        // The caller identity (non-PHI) is kept at INFO; PHI details go to DEBUG.
        log.info("Consent evaluate called — caller={} resource={} purpose={}",
            auth != null ? auth.getName() : "anonymous",
            resourceType, purposeOfUse);
        log.debug("Consent evaluate details — patient={} actor={}",
            patientId != null && patientId.length() > 8
                ? patientId.substring(0, 8) + "..." : patientId,
            auth != null ? auth.getName() : "anonymous");

        ConsentDecisionResult result;
        if (fhirOperation != null && !fhirOperation.isBlank()) {
            ConsentRecord.FhirOperation op;
            try {
                op = ConsentRecord.FhirOperation.valueOf(fhirOperation.toUpperCase());
            } catch (IllegalArgumentException ex) {
                return ResponseEntity.badRequest().build();
            }
            result = consentService.evaluate(
                patientId, actorReference, resourceType, op, httpMethod, purposeOfUse);
        } else {
            result = consentService.evaluate(
                patientId, actorReference, resourceType, httpMethod);
        }
        return ResponseEntity.ok(result);
    }

    // ── Admin ─────────────────────────────────────────────────────────────

    @GetMapping("/admin/org/{orgId}")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<List<ConsentRecordView>> getByOrganisation(
            @PathVariable String orgId,
            @RequestParam(defaultValue = "0")  int page,
            @RequestParam(defaultValue = "50") int size) {
        // Pagination cap: max 200 per page to prevent OOM and mass data exposure.
        int safeSize = Math.min(size, 200);
        var pageable = org.springframework.data.domain.PageRequest.of(page, safeSize);
        List<ConsentRecordView> views = consentService.getByOrganisation(orgId, pageable)
            .stream().map(ConsentRecordView::from).toList();
        return ResponseEntity.ok(views);
    }

    @Operation(summary = "Platform-wide consent statistics",
               description = "Returns active count, inactive count, and total decisions. ADMIN only.")
    @GetMapping("/admin/stats")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<ConsentStats> getStats() {
        return ResponseEntity.ok(consentService.getStats());
    }

    // ── Ownership check ───────────────────────────────────────────────────

    /**
     * Returns true if the caller may access this consent record.
     *
     * <p>ADMIN may access all records. CLINICIAN may only access records
     * where the patientId matches their JWT {@code sub} claim (with or without
     * the {@code Patient/} prefix). This means in practice a CLINICIAN token
     * can only read their own consent records — cross-patient access requires
     * ADMIN. This is intentional: there is no practitioner→patient ownership
     * relationship in this model. If cross-patient clinician access is needed,
     * use ADMIN-scoped service tokens for that integration.
     */
    private boolean isAuthorisedForRecord(
            ConsentRecord record,
            org.springframework.security.core.Authentication auth) {
        if (auth == null) return false;
        boolean isAdmin = auth.getAuthorities().stream()
            .anyMatch(a -> a.getAuthority().equals("ROLE_ADMIN"));
        if (isAdmin) return true;
        String subject   = auth.getName();
        String patientId = record.getPatientId();
        return patientId != null
            && (patientId.equals(subject)
                || patientId.equals("Patient/" + subject));
    }
}
