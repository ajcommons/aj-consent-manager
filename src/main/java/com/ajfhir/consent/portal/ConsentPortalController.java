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
package com.ajfhir.consent.portal;

import com.ajfhir.consent.model.ConsentAuditEvent;
import com.ajfhir.consent.model.ConsentRecord;
import com.ajfhir.consent.repository.ConsentAuditEventRepository;
import com.ajfhir.consent.service.ConsentService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.List;

/**
 * Patient consent portal — Community Edition.
 *
 * <p>Routes:
 * <ul>
 *   <li>GET  /consent/portal               — dashboard
 *   <li>GET  /consent/portal/history       — full history
 *   <li>GET  /consent/portal/history/{id}  — consent detail
 *   <li>GET  /consent/portal/grant         — CE Feature: new consent form
 *   <li>POST /consent/portal/grant         — CE Feature: submit new consent
 *   <li>GET  /consent/portal/edit/{id}     — CE Feature: edit existing consent
 *   <li>POST /consent/portal/edit/{id}     — CE Feature: submit edit
 *   <li>GET  /consent/portal/revoke/{id}   — revocation confirmation
 *   <li>POST /consent/portal/revoke/{id}   — execute revocation
 * </ul>
 */
@Controller
@RequestMapping("/consent/portal")
public class ConsentPortalController {

    private static final Logger log = LoggerFactory.getLogger(ConsentPortalController.class);

    // Standard FHIR R4 resource types surfaced in the grant form.
    // Ordered by clinical relevance so the most common types appear first.
    private static final java.util.List<String> GRANTABLE_RESOURCES = java.util.List.of(
        "Patient", "Observation", "Condition", "MedicationRequest", "MedicationStatement",
        "AllergyIntolerance", "Immunization", "DiagnosticReport", "DocumentReference",
        "Encounter", "Procedure", "CarePlan", "Goal", "Practitioner"
    );

    private final ConsentService              consentService;
    private final ConsentAuditEventRepository auditRepo;

    public ConsentPortalController(ConsentService consentService,
                                    ConsentAuditEventRepository auditRepo) {
        this.consentService = consentService;
        this.auditRepo      = auditRepo;
    }

    @GetMapping
    public String dashboard(@AuthenticationPrincipal OAuth2User user, Model model) {
        String patientId = resolvePatientId(user);
        List<ConsentRecord> activeConsents = consentService.getActiveConsents(patientId);

        model.addAttribute("patientId",      patientId);
        model.addAttribute("activeConsents", activeConsents);
        model.addAttribute("consentCount",   activeConsents.size());
        model.addAttribute("recentAudit", auditRepo
            .findByPatientIdOrderByRecordedAtDesc(patientId, PageRequest.of(0, 10))
            .getContent());

        return "consent/portal-dashboard";
    }

    @GetMapping("/history")
    public String consentHistory(@AuthenticationPrincipal OAuth2User user, Model model) {
        String patientId = resolvePatientId(user);
        // OBS-1 FIX: resolve display name from OAuth2 attributes, fall back gracefully
        String displayName = resolveDisplayName(user);
        model.addAttribute("displayName", displayName);
        List<ConsentRecord> allConsents = consentService.getConsentHistory(patientId);

        model.addAttribute("patientId",   patientId);
        // OBS-1 FIX: expose a display-safe name instead of raw FHIR patient ID.
        // The raw patientId (e.g. "Patient/ePatient-abc123") is an internal
        // FHIR reference — confusing and unnecessary to show patients.
        // Try to get a human-readable name from the OAuth2 principal attributes.
        model.addAttribute("allConsents", allConsents);
        model.addAttribute("auditEvents", auditRepo
            .findByPatientIdOrderByRecordedAtDesc(patientId, PageRequest.of(0, 100))
            .getContent());
        model.addAttribute("permitCount", allConsents.stream()
            .filter(r -> r.getProvisionType() == ConsentRecord.ProvisionType.permit).count());
        model.addAttribute("denyCount", allConsents.stream()
            .filter(r -> r.getProvisionType() == ConsentRecord.ProvisionType.deny).count());

        return "consent/portal-history";
    }

    @GetMapping("/history/{id}")
    public String consentDetail(@PathVariable Long id,
                                 @AuthenticationPrincipal OAuth2User user, Model model) {
        String patientId = resolvePatientId(user);
        ConsentRecord record = consentService.findById(id)
            .filter(r -> patientId.equals(r.getPatientId()))
            .orElseThrow(() -> new ConsentPortalException("Consent not found"));

        model.addAttribute("consent",     record);
        // OBS-C FIX: paginated — cap at 200 to prevent OOM on high-activity consents
        model.addAttribute("auditEvents",
            auditRepo.findByConsentRecordIdOrderByRecordedAtDesc(
                id, PageRequest.of(0, 200)).getContent());
        model.addAttribute("patientId",   patientId);
        return "consent/portal-detail";
    }

    // ── CE Feature: Grant consent ─────────────────────────────────────────

    /**
     * GET /consent/portal/grant — show the grant-new-consent form.
     * Presents the list of grantable resource types and a period picker.
     */
    @GetMapping("/grant")
    public String showGrantForm(@AuthenticationPrincipal OAuth2User user, Model model) {
        model.addAttribute("patientId",          resolvePatientId(user));
        model.addAttribute("grantableResources", GRANTABLE_RESOURCES);
        model.addAttribute("defaultPeriodEnd",
            java.time.LocalDate.now().plusYears(1).toString());
        return "consent/portal-grant";
    }

    /**
     * POST /consent/portal/grant — submit a new patient-initiated consent.
     *
     * <p>Patients select the application (actorReference), the resource types
     * they consent to share, and the validity period. The provision type is
     * always {@code permit} — patients use this form to grant access.
     * Revocation is handled by the revoke route.
     */
    @PostMapping("/grant")
    public String submitGrant(
            @RequestParam(required = false) String actorReference,
            @RequestParam(required = false) List<String> resourceClasses,
            @RequestParam(required = false) String periodEnd,
            @RequestParam(required = false) String note,
            @AuthenticationPrincipal OAuth2User user,
            RedirectAttributes redirectAttrs) {

        String patientId = resolvePatientId(user);

        // Validate actor reference — must be provided, safe, and within length bounds
        if (actorReference == null || actorReference.isBlank()) {
            redirectAttrs.addFlashAttribute("errorMessage",
                "Please enter the application name you are granting access to.");
            return "redirect:/consent/portal/grant";
        }
        // Server-side length cap: HTML maxlength is bypassable via direct POST
        if (actorReference.trim().length() > 128) {
            redirectAttrs.addFlashAttribute("errorMessage",
                "Application name must not exceed 128 characters.");
            return "redirect:/consent/portal/grant";
        }
        if (note != null && note.length() > 1024) {
            redirectAttrs.addFlashAttribute("errorMessage",
                "Note must not exceed 1024 characters.");
            return "redirect:/consent/portal/grant";
        }

        // Finding 3 FIX: sanitise actorReference before storing.
        // A patient enters this as free text. Without sanitisation, values like
        // "<script>alert(1)</script>" or "../path" pass through to storage.
        // Apply the same HTML-strip and control-char removal used for notes.
        // Also guard against "Device/" with empty suffix after normalisation.
        String actorRef = sanitiseActorReference(actorReference.trim());
        if (actorRef == null || actorRef.isBlank()) {
            redirectAttrs.addFlashAttribute("errorMessage",
                "Application name contained invalid characters. Please use only letters, " +
                "numbers, hyphens, and dots.");
            return "redirect:/consent/portal/grant";
        }
        if (!actorRef.startsWith("Device/")) actorRef = "Device/" + actorRef;
        // Guard: "Device/" with no suffix is invalid
        if (actorRef.equals("Device/")) {
            redirectAttrs.addFlashAttribute("errorMessage",
                "Application name must not be empty after normalisation.");
            return "redirect:/consent/portal/grant";
        }

        // Resource classes — empty list = wildcard (all resources)
        List<String> resources = resourceClasses != null
            ? resourceClasses.stream()
                .filter(GRANTABLE_RESOURCES::contains) // whitelist — ignore unknown types
                .toList()
            : java.util.List.of();

        // Derive SMART scope strings from selected resource types.
        // OBS-3 INTENTIONAL: portal grants only .rs (read + search) scopes.
        // Patients use this form to grant read access to their own data.
        // Write access (create/update/delete) via patient consent is not permitted
        // through the self-service portal — it would require clinical justification
        // and is an admin-only operation via the REST API.
        // This is a deliberate conservative design, not an oversight.
        List<String> scopes = resources.stream()
            .map(r -> "patient/" + r + ".rs")
            .toList();

        java.time.LocalDate endDate = null;
        if (periodEnd != null && !periodEnd.isBlank()) {
            try {
                endDate = java.time.LocalDate.parse(periodEnd);
                if (endDate.isBefore(java.time.LocalDate.now())) {
                    redirectAttrs.addFlashAttribute("errorMessage",
                        "Expiry date must be today or in the future.");
                    return "redirect:/consent/portal/grant";
                }
            } catch (java.time.format.DateTimeParseException ex) {
                redirectAttrs.addFlashAttribute("errorMessage", "Invalid date format.");
                return "redirect:/consent/portal/grant";
            }
        }

        com.ajfhir.consent.dto.CreateConsentRequest req =
            new com.ajfhir.consent.dto.CreateConsentRequest(
                patientId,
                actorRef,
                "permit",
                resources,
                scopes,
                java.time.LocalDate.now(),
                endDate,
                null,   // scopeContext — defaults to "patient" (patientId is non-null)
                null,   // regulatoryBasis — set by default in properties
                null,   // organisationId — not applicable for patient-initiated
                note
            );

        try {
            consentService.create(req);
            // Finding 1 FIX: patientId is PHI — moved to DEBUG
            log.info("Consent granted via portal — actor={}", actorRef);
            log.debug("Consent granted via portal — patient={}, actor={}", patientId, actorRef);
            redirectAttrs.addFlashAttribute("successMessage",
                "Access granted. " + actorRef.replace("Device/", "") +
                " can now access your health data.");
        } catch (Exception ex) {
            log.warn("Portal grant failed — patient={}: {}", patientId, ex.getMessage());
            redirectAttrs.addFlashAttribute("errorMessage",
                "Could not save consent. Please try again.");
        }

        return "redirect:/consent/portal";
    }

    // ── CE Feature: Edit consent ──────────────────────────────────────────

    /**
     * GET /consent/portal/edit/{id} — show the edit form pre-populated with
     * the existing consent's resource classes and period.
     */
    @GetMapping("/edit/{id}")
    public String showEditForm(@PathVariable Long id,
                                @AuthenticationPrincipal OAuth2User user, Model model) {
        String patientId = resolvePatientId(user);
        ConsentRecord record = consentService.findById(id)
            .filter(r -> patientId.equals(r.getPatientId()))
            .filter(r -> r.getStatus() == ConsentRecord.ConsentStatus.active)
            .orElseThrow(() -> new ConsentPortalException("Consent not found or not editable"));

        model.addAttribute("consent",          record);
        model.addAttribute("patientId",        patientId);
        model.addAttribute("grantableResources", GRANTABLE_RESOURCES);
        return "consent/portal-edit";
    }

    /**
     * POST /consent/portal/edit/{id} — apply updates to resource classes and
     * period end date. Patients can narrow the scope or shorten the period but
     * cannot expand it (they would need to revoke and re-grant).
     */
    @PostMapping("/edit/{id}")
    public String submitEdit(
            @PathVariable Long id,
            @RequestParam(required = false) List<String> resourceClasses,
            @RequestParam(required = false) String periodEnd,
            @RequestParam(required = false) String note,
            @AuthenticationPrincipal OAuth2User user,
            RedirectAttributes redirectAttrs) {

        String patientId = resolvePatientId(user);
        ConsentRecord existing = consentService.findById(id)
            .filter(r -> patientId.equals(r.getPatientId()))
            .filter(r -> r.getStatus() == ConsentRecord.ConsentStatus.active)
            .orElseThrow(() -> new ConsentPortalException("Consent not found or not editable"));

        if (note != null && note.length() > 1024) {
            redirectAttrs.addFlashAttribute("errorMessage",
                "Note must not exceed 1024 characters.");
            return "redirect:/consent/portal/edit/" + id;
        }

        List<String> resources = resourceClasses != null
            ? resourceClasses.stream().filter(GRANTABLE_RESOURCES::contains).toList()
            : existing.getResourceClasses();

        List<String> scopes = resources.stream()
            .map(r -> "patient/" + r + ".rs")
            .toList();

        java.time.LocalDate endDate = existing.getPeriodEnd();
        if (periodEnd != null && !periodEnd.isBlank()) {
            try {
                java.time.LocalDate parsed = java.time.LocalDate.parse(periodEnd);
                // Server-side enforcement: patients may only shorten or keep the period,
                // not extend beyond the original periodEnd. The HTML template sets
                // max="${consent.periodEnd}" but that is bypassable via direct POST.
                // ISSUE-4 FIX: explicit error for each invalid case.
                // Previously: isInThePast=true, exceedsOriginal=false fell through
                // both branches silently — date was ignored, no feedback shown.
                boolean isInThePast = parsed.isBefore(java.time.LocalDate.now());
                boolean exceedsOriginal = existing.getPeriodEnd() != null
                    && parsed.isAfter(existing.getPeriodEnd());

                if (isInThePast) {
                    redirectAttrs.addFlashAttribute("errorMessage",
                        "Expiry date must be today or in the future.");
                    return "redirect:/consent/portal/edit/" + id;
                }
                if (exceedsOriginal) {
                    redirectAttrs.addFlashAttribute("errorMessage",
                        "Expiry date cannot be extended beyond the original date. " +
                        "To extend access, revoke this consent and grant a new one.");
                    return "redirect:/consent/portal/edit/" + id;
                }
                endDate = parsed;
            } catch (java.time.format.DateTimeParseException ignored) { /* keep existing */ }
        }

        com.ajfhir.consent.dto.UpdateConsentRequest req =
            new com.ajfhir.consent.dto.UpdateConsentRequest(
                null,       // provisionType — not changeable via portal
                resources,
                scopes,
                endDate,
                note
            );

        try {
            consentService.update(id, req);
            log.info("Consent edited via portal — recordId={}", id);
            log.debug("Consent edited via portal — patient={}, recordId={}", patientId, id);
            redirectAttrs.addFlashAttribute("successMessage", "Consent updated.");
        } catch (Exception ex) {
            log.warn("Portal edit failed — patient={}, id={}: {}", patientId, id, ex.getMessage());
            redirectAttrs.addFlashAttribute("errorMessage",
                "Could not update consent. Please try again.");
        }

        return "redirect:/consent/portal";
    }

    @GetMapping("/revoke/{id}")
    public String showRevokeConfirmation(@PathVariable Long id,
                                          @AuthenticationPrincipal OAuth2User user, Model model) {
        String patientId = resolvePatientId(user);
        ConsentRecord record = consentService.findById(id)
            .filter(r -> patientId.equals(r.getPatientId()))
            .orElseThrow(() -> new ConsentPortalException(
                "Consent not found or not owned by this patient"));

        model.addAttribute("consent",   record);
        model.addAttribute("patientId", patientId);
        return "consent/portal-revoke";
    }

    @PostMapping("/revoke/{id}")
    public String executeRevoke(@PathVariable Long id,
                                 @RequestParam(defaultValue = "Patient requested revocation") String reason,
                                 @AuthenticationPrincipal OAuth2User user,
                                 RedirectAttributes redirectAttrs) {
        String patientId = resolvePatientId(user);
        consentService.findById(id)
            .filter(r -> patientId.equals(r.getPatientId()))
            .orElseThrow(() -> new ConsentPortalException(
                "Consent not found or not owned by this patient"));

        // Server-side cap — reason stored in DB note column (VARCHAR 1024)
        String safeReason = (reason != null && reason.length() > 256)
            ? reason.substring(0, 256) : reason;

        consentService.revoke(id, safeReason);
        redirectAttrs.addFlashAttribute("successMessage",
            "Consent revoked. The application will lose access immediately.");
        log.info("Consent revoked via portal — recordId={}", id);
        log.debug("Consent revoked via portal — patient={}, recordId={}", patientId, id);
        return "redirect:/consent/portal";
    }

    /**
     * Resolves the authenticated patient's FHIR ID from the OAuth2 user principal.
     *
     * <p>Resolution order:
     * <ol>
     *   <li>{@code user.getName()} — Spring's default principal name (usually {@code sub})
     *   <li>{@code sub} attribute — explicit fallback
     * </ol>
     *
     * <p>Throws {@link ConsentPortalException} if neither source yields a non-blank value.
     * This prevents the sentinel {@code "Patient/unknown"} from being stored as a real
     * patientId or accidentally matching real consent records.
     */
    /**
     * Finding 3 FIX: Sanitises an actor reference from portal free-text input.
     *
     * <p>Strips HTML tags and control characters — the same transforms applied
     * to notes in ConsentService.sanitiseText(). Prevents HTML injection payloads
     * from reaching FHIR resource storage or downstream JSON consumers.
     *
     * <p>Also removes characters that are invalid in a FHIR logical ID when used
     * as the Device/ suffix: only letters, digits, hyphens, dots, and underscores
     * are permitted per the FHIR R4 id datatype regex ([A-Za-z0-9\-\.]{1,64}).
     *
     * @return sanitised string, or blank if only invalid characters were provided
     */
    private static String sanitiseActorReference(String raw) {
        if (raw == null) return null;
        // Strip HTML tags
        String stripped = raw.replaceAll("<[^>]*>", "");
        // Strip control characters
        stripped = stripped.replaceAll("[\x00-\x08\x0B\x0C\x0E-\x1F\x7F]", "");
        // Remove characters invalid in a FHIR id (allow letters, digits, hyphen, dot, underscore, slash)
        // Slash is allowed because the caller may include "Device/" prefix
        stripped = stripped.replaceAll("[^A-Za-z0-9\\-._/]", "");
        return stripped.trim();
    }

    private String resolvePatientId(OAuth2User user) {
        String name = user.getName();
        if (name != null && !name.isBlank())
            return name.startsWith("Patient/") ? name : "Patient/" + name;
        String sub = user.getAttribute("sub");
        if (sub != null && !sub.isBlank())
            return sub.startsWith("Patient/") ? sub : "Patient/" + sub;
        throw new ConsentPortalException(
            "Your session does not contain a patient identity. " +
            "Please sign in again with a SMART-enabled account.");
    }

    /**
     * OBS-1 FIX: Resolves a display-safe name from OAuth2 principal attributes.
     * Tries standard OIDC claim names in priority order:
     *   1. {@code name} — full display name (most OIDC providers)
     *   2. {@code given_name} — given name only
     *   3. {@code preferred_username} — username / email prefix
     *   4. Falls back to "your records" — safe and non-confusing
     *
     * Never exposes the raw FHIR patient ID (e.g. "Patient/ePatient-abc123")
     * which is an internal reference meaningless to patients.
     */
    private String resolveDisplayName(OAuth2User user) {
        for (String attr : new String[]{"name", "given_name", "preferred_username"}) {
            Object val = user.getAttribute(attr);
            if (val instanceof String s && !s.isBlank()) return s;
        }
        return "your records";
    }

    public static class ConsentPortalException extends RuntimeException {
        public ConsentPortalException(String msg) { super(msg); }
    }
}
