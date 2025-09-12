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
package com.ajfhir.consent.service;

import com.ajfhir.consent.model.ConsentRecord;
import com.ajfhir.consent.model.ConsentRecord.ConsentStatus;
import com.ajfhir.consent.model.ConsentRecord.ProvisionType;
import org.hl7.fhir.r4.model.*;
import org.hl7.fhir.r4.model.Consent.ConsentState;
// QUALITY-4: provisionTypeComponent is an inner class of Consent in HAPI FHIR 7.x.
// The class name has changed across HAPI versions (was ConsentProvisionType in earlier builds).
// Pinned to HAPI 7.4.0 in pom.xml — update this import if the HAPI version changes.
import org.hl7.fhir.r4.model.Consent.provisionTypeComponent;
import org.springframework.stereotype.Component;

import java.util.Date;
import java.util.List;

/**
 * T3 — FHIR Consent resource mapper.
 *
 * <p>Converts between the internal {@link ConsentRecord} JPA entity and
 * a HAPI FHIR R4 {@link Consent} resource. Used by
 * {@link ConsentFhirSyncService} to write/read from HAPI FHIR JPA.
 *
 * <p>FHIR Consent structure produced:
 * <pre>
 * Consent
 *   .status           ← ConsentRecord.status
 *   .scope            ← "patient-privacy" (SMART context)
 *   .patient          ← ConsentRecord.patientId
 *   .dateTime         ← ConsentRecord.createdAt
 *   .provision
 *     .type           ← permit | deny
 *     .period         ← ConsentRecord.periodStart / periodEnd
 *     .actor[]
 *       .role         ← FHIR code "IRCP" (information recipient)
 *       .reference    ← ConsentRecord.actorReference
 *     .class_[]       ← ConsentRecord.resourceClasses (FHIR resource type codes)
 * </pre>
 */
@Component
public class ConsentFhirMapper {

    // FHIR system URIs
    private static final String CONSENT_SCOPE_SYSTEM =
        "http://terminology.hl7.org/CodeSystem/consentscope";
    private static final String FHIR_RESOURCE_SYSTEM =
        "http://hl7.org/fhir/resource-types";
    private static final String CONSENT_ACTOR_ROLE_SYSTEM =
        "http://terminology.hl7.org/CodeSystem/v3-ParticipationType";

    // FHIR-1 FIX: Custom extension URLs must use an implementer-controlled namespace.
    // http://hl7.org/fhir/StructureDefinition/ is reserved for HL7-published structures.
    // Using that prefix for custom extensions causes FHIR validators (including HAPI's
    // $validate and Epic's consent validation) to reject the resource as unknown extensions.
    private static final String EXT_REGULATORY_BASIS =
        "http://ajfhir.org/fhir/StructureDefinition/consent-regulatory-basis";
    private static final String EXT_SCOPE_VALUES =
        "http://ajfhir.org/fhir/StructureDefinition/consent-scope-values";

    /**
     * Converts a {@link ConsentRecord} to a FHIR R4 {@link Consent} resource.
     * If the record has a {@code fhirConsentId}, it is set as the FHIR logical ID
     * so HAPI performs an update (PUT) rather than a create (POST).
     */
    public Consent toFhir(ConsentRecord record) {
        Consent consent = new Consent();

        // Set logical ID if we already have one (for updates)
        if (record.getFhirConsentId() != null) {
            consent.setId(record.getFhirConsentId());
        }

        // status
        consent.setStatus(mapStatus(record.getStatus()));

        // OBS-A FIX: derive FHIR Consent scope from the record's regulatory basis
        // and scope context rather than hard-coding "patient-privacy".
        //
        // FHIR R4 Consent.scope values:
        //   patient-privacy — SMART privacy consent (default for patient/user context)
        //   research        — consent for research data use
        //   adr             — advance directive
        //   treatment       — treatment consent (system/ backend context)
        //
        // Hard-coding "patient-privacy" failed FHIR profile validation for
        // research-purpose and system/ backend consent records.
        consent.setScope(new CodeableConcept()
            .addCoding(new Coding()
                .setSystem(CONSENT_SCOPE_SYSTEM)
                .setCode(deriveScopeCode(record))
                .setDisplay(deriveScopeDisplay(record))));

        // category — HIPAA + GDPR
        consent.addCategory(new CodeableConcept()
            .addCoding(new Coding()
                .setSystem("http://loinc.org")
                .setCode("59284-0")
                .setDisplay("Consent Document")));

        // patient reference
        // BUG-B FIX: user/ and system/ context records have a null patientId.
        // new Reference(null) produces an invalid FHIR Consent.subject that
        // fails HAPI validation and may throw NPE during JSON serialisation.
        // Only set the patient reference when patientId is non-null.
        if (record.getPatientId() != null && !record.getPatientId().isBlank()) {
            consent.setPatient(new Reference(record.getPatientId()));
        }

        // dateTime
        if (record.getCreatedAt() != null) {
            consent.setDateTime(Date.from(record.getCreatedAt()));
        }

        // provision
        Consent.provisionComponent provision = new Consent.provisionComponent();
        provision.setType(record.getProvisionType() == ProvisionType.permit
            ? provisionTypeComponent.PERMIT
            : provisionTypeComponent.DENY);

        // provision.period
        if (record.getPeriodStart() != null || record.getPeriodEnd() != null) {
            Period period = new Period();
            if (record.getPeriodStart() != null) {
                // SMART-5 FIX: use UTC explicitly to avoid timezone-dependent day boundary shifts
                period.setStart(java.util.Date.from(
                    record.getPeriodStart().atStartOfDay(java.time.ZoneOffset.UTC).toInstant()));
            }
            if (record.getPeriodEnd() != null) {
                period.setEnd(java.util.Date.from(
                    record.getPeriodEnd().atStartOfDay(java.time.ZoneOffset.UTC).toInstant()));
            }
            provision.setPeriod(period);
        }

        // provision.actor
        if (record.getActorReference() != null && !record.getActorReference().isBlank()) {
            Consent.provisionActorComponent actor = new Consent.provisionActorComponent();
            actor.setRole(new CodeableConcept()
                .addCoding(new Coding()
                    .setSystem(CONSENT_ACTOR_ROLE_SYSTEM)
                    .setCode("IRCP")
                    .setDisplay("information recipient")));
            actor.setReference(new Reference(record.getActorReference()));
            provision.addActor(actor);
        }

        // provision.class — FHIR resource type codes
        for (String resourceClass : record.getResourceClasses()) {
            provision.addClass_(new Coding()
                .setSystem(FHIR_RESOURCE_SYSTEM)
                .setCode(resourceClass));
        }

        consent.setProvision(provision);

        // regulatory basis in extension
        if (record.getRegulatoryBasis() != null) {
            consent.addExtension()
                .setUrl(EXT_REGULATORY_BASIS)
                .setValue(new StringType(record.getRegulatoryBasis()));
        }

        // Scope values in extension — preserved for round-trip (fromFhir reads this back)
        if (!record.getScopeValues().isEmpty()) {
            consent.addExtension()
                .setUrl(EXT_SCOPE_VALUES)
                .setValue(new StringType(String.join(" ", record.getScopeValues())));
        }

        return consent;
    }

    /**
     * Converts a FHIR R4 {@link Consent} resource to a {@link ConsentRecord}.
     * Used when a Consent resource is POSTed directly to the FHIR API.
     */
    public ConsentRecord fromFhir(Consent consent) {
        ConsentRecord record = new ConsentRecord();

        record.setFhirConsentId(consent.getIdPart());
        record.setStatus(mapFhirStatus(consent.getStatus()));

        // patient
        // LOW-2 FIX: HAPI may return a full URL reference (http://server/fhir/Patient/123)
        // or a relative reference (Patient/123). Normalise to the relative form so JPA
        // queries that compare against "Patient/xxx" find a match.
        if (consent.hasPatient()) {
            String ref = consent.getPatient().getReference();
            if (ref != null && ref.contains("/Patient/")) {
                ref = "Patient/" + ref.substring(ref.lastIndexOf('/') + 1);
            } else if (ref != null && !ref.startsWith("Patient/") && !ref.isBlank()) {
                ref = "Patient/" + ref;
            }
            record.setPatientId(ref);
        }

        // provision
        if (consent.hasProvision()) {
            Consent.provisionComponent prov = consent.getProvision();

            if (prov.hasType()) {
                record.setProvisionType(
                    prov.getType() == provisionTypeComponent.PERMIT
                        ? ProvisionType.permit
                        : ProvisionType.deny);
            }

            // period
            if (prov.hasPeriod()) {
                Period p = prov.getPeriod();
                if (p.hasStart()) {
                    record.setPeriodStart(p.getStart().toInstant()
                        .atZone(java.time.ZoneOffset.UTC).toLocalDate());
                }
                if (p.hasEnd()) {
                    record.setPeriodEnd(p.getEnd().toInstant()
                        .atZone(java.time.ZoneOffset.UTC).toLocalDate());
                }
            }

            // actor
            if (!prov.getActor().isEmpty()) {
                record.setActorReference(
                    prov.getActor().get(0).getReference().getReference());
            }

            // resource classes
            List<String> classes = prov.getClass_().stream()
                .map(Coding::getCode)
                .filter(c -> c != null && !c.isBlank())
                .toList();
            record.setResourceClasses(classes);
        }

        // note — Consent.note[]
        if (consent.hasNote() && !consent.getNote().isEmpty()) {
            record.setNote(consent.getNoteFirstRep().getText());
        }

        // Extensions — read back regulatory basis and scope values (BUG-3 fix)
        List<String> scopeValues = new java.util.ArrayList<>();
        for (org.hl7.fhir.r4.model.Extension ext : consent.getExtension()) {
            switch (ext.getUrl()) {
                case EXT_REGULATORY_BASIS -> {
                    if (ext.getValue() instanceof StringType sv) {
                        record.setRegulatoryBasis(sv.getValue());
                    }
                }
                case EXT_SCOPE_VALUES -> {
                    if (ext.getValue() instanceof StringType sv) {
                        java.util.Arrays.stream(sv.getValue().split(" "))
                            .filter(s -> !s.isBlank())
                            .forEach(scopeValues::add);
                    }
                }
            }
        }
        // setScopeValues automatically calls derivePermittedOperationsFromScopes()
        record.setScopeValues(scopeValues);

        // OBS-4 WARNING: organisationId is NOT preserved through the FHIR round-trip.
        // There is no standard FHIR Consent element for organisationId — it is stored
        // only in the JPA layer (consent_record.organisation_id).
        //
        // Consequence: any Consent resource written directly to /fhir/Consent (bypassing
        // the /api/consent REST API) will have organisationId=null in the JPA record.
        // The FHIR write interceptor (ConsentFhirWriteInterceptor) triggers this fromFhir()
        // path — so all direct FHIR writes lose organisationId.
        //
        // Required for full organisationId fidelity: always use POST /api/consent.
        // Audit queries by organisationId (getByOrganisation) will miss FHIR-direct records.

        return record;
    }

    // ── Scope derivation helpers (OBS-A fix) ──────────────────────────────────

    /**
     * Derives the FHIR Consent scope code from the record's context and regulatory basis.
     * Research-purpose consents use "research"; system/ backend consents use "treatment";
     * all others default to "patient-privacy".
     */
    private String deriveScopeCode(ConsentRecord record) {
        // system/ context = backend service access — closest FHIR scope is treatment
        if ("system".equals(record.getScopeContext())) return "treatment";
        // Research purpose indicated in regulatory basis
        String rb = record.getRegulatoryBasis();
        if (rb != null && rb.toUpperCase().contains("RESEARCH")) return "research";
        // Default: patient privacy consent
        return "patient-privacy";
    }

    private String deriveScopeDisplay(ConsentRecord record) {
        return switch (deriveScopeCode(record)) {
            case "research"        -> "Research Consent";
            case "treatment"       -> "Treatment Consent";
            default                -> "Privacy Consent";
        };
    }

    // ── Status mapping helpers ─────────────────────────────────────────────

    private ConsentState mapStatus(ConsentStatus status) {
        return switch (status) {
            case draft           -> ConsentState.DRAFT;
            case proposed        -> ConsentState.PROPOSED;
            case active          -> ConsentState.ACTIVE;
            case rejected        -> ConsentState.REJECTED;
            case inactive        -> ConsentState.INACTIVE;
            case entered_in_error-> ConsentState.ENTEREDINERROR;
        };
    }

    private ConsentStatus mapFhirStatus(ConsentState state) {
        if (state == null) return ConsentStatus.draft;
        return switch (state) {
            case DRAFT           -> ConsentStatus.draft;
            case PROPOSED        -> ConsentStatus.proposed;
            case ACTIVE          -> ConsentStatus.active;
            case REJECTED        -> ConsentStatus.rejected;
            case INACTIVE        -> ConsentStatus.inactive;
            case ENTEREDINERROR  -> ConsentStatus.entered_in_error;
            default              -> ConsentStatus.draft;
        };
    }
}
