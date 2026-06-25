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

    // OBS-4 FIX: carry organisationId through FHIR round-trips via extension.
    // There is no standard FHIR Consent element for organisationId — we use a
    // custom extension in the ajfhir.org namespace (same pattern as regulatoryBasis).
    private static final String EXT_ORGANISATION_ID =
        "http://ajfhir.org/fhir/StructureDefinition/consent-organisation-id";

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

        // OBS-4 FIX: organisationId in extension — preserves through FHIR round-trips
        if (record.getOrganisationId() != null && !record.getOrganisationId().isBlank()) {
            consent.addExtension()
                .setUrl(EXT_ORGANISATION_ID)
                .setValue(new StringType(record.getOrganisationId()));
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

        // scopeContext — inferred from FHIR Consent.scope code (reverse of deriveScopeCode)
        // AUDIT-3 FIX: fromFhir() never set scopeContext — after a FHIR round-trip,
        // a system/ context record would have scopeContext='patient' (the default),
        // breaking Step 4 in the evaluate() cascade (findActiveSystemContextForActor).
        if (consent.hasScope() && consent.getScope().hasCoding()) {
            String scopeCode = consent.getScope().getCodingFirstRep().getCode();
            // Reverse of deriveScopeCode(): treatment→system, others→patient
            // (research and patient-privacy both map to patient — no clinician user/ concept
            // is available from the FHIR scope alone; user/ records must use /api/consent)
            if ("treatment".equals(scopeCode)) {
                record.setScopeContext("system");
            } else {
                record.setScopeContext("patient");
            }
        }

        // note — Consent.note[]
        if (consent.hasNote() && !consent.getNote().isEmpty()) {
            record.setNote(consent.getNoteFirstRep().getText());
        }

        // Extensions — read back regulatory basis and scope values (BUG-3 fix)
        List<String> scopeValues = new java.util.ArrayList<>();
        String organisationId = null;  // OBS-4 FIX: read back from extension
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
                case EXT_ORGANISATION_ID -> {
                    if (ext.getValue() instanceof StringType sv) {
                        organisationId = sv.getValue();
                    }
                }
            }
        }
        // setScopeValues automatically calls derivePermittedOperationsFromScopes()
        record.setScopeValues(scopeValues);

        // OBS-4 FIX: organisationId now read back from extension (was silently lost)
        if (organisationId != null) record.setOrganisationId(organisationId);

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
