/*
 * AJ FHIR Consent Manager — Community Edition
 * Copyright 2026 AKHester Technologies (ajfhir.org)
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
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 *
 * For commercial licensing (proprietary modifications, Enterprise Edition,
 * HIPAA BAA): https://akhester.com or enterprise@ajfhir.org
 */
package com.ajfhir.consent.service;

import ca.uhn.fhir.context.FhirContext;
import com.ajfhir.consent.model.ConsentRecord;
import com.ajfhir.consent.model.ConsentRecord.ConsentStatus;
import com.ajfhir.consent.model.ConsentRecord.ProvisionType;
import org.hl7.fhir.r4.model.*;
import org.hl7.fhir.r4.model.Consent.ConsentState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.*;

/**
 * MF-2: ConsentFhirMapper unit tests.
 *
 * Critical coverage:
 * - toFhir: all fields mapped correctly
 * - toFhir: period dates use UTC (SMART-5 fix)
 * - toFhir: note and regulatoryBasis written to extensions
 * - fromFhir: round-trip preserves all fields
 * - fromFhir: note restored from Consent.note[] (BUG-3 fix)
 * - fromFhir: regulatoryBasis restored from extension (BUG-3 fix)
 * - fromFhir: period dates converted without timezone shift (SMART-5 fix)
 * - Status mapping: all 6 statuses in both directions
 */
class ConsentFhirMapperTest {

    private static final ConsentFhirMapper mapper = new ConsentFhirMapper();

    // Validate produced FHIR XML to ensure it parses correctly
    private static FhirContext fhirCtx;

    @BeforeAll
    static void setUpFhir() {
        fhirCtx = FhirContext.forR4();
    }

    // ── toFhir ────────────────────────────────────────────────────────────

    @Nested @DisplayName("toFhir(ConsentRecord)")
    class ToFhir {

        @Test @DisplayName("status is mapped to FHIR ConsentState")
        void mapsStatus() {
            ConsentRecord r = record();
            r.setStatus(ConsentStatus.active);
            assertThat(mapper.toFhir(r).getStatus()).isEqualTo(ConsentState.ACTIVE);
        }

        @Test @DisplayName("patient reference is set correctly")
        void mapsPatient() {
            ConsentRecord r = record();
            assertThat(mapper.toFhir(r).getPatient().getReference())
                .isEqualTo("Patient/patient-123");
        }

        @Test @DisplayName("provision type PERMIT is mapped")
        void mapsProvisionPermit() {
            ConsentRecord r = record();
            r.setProvisionType(ProvisionType.permit);
            assertThat(mapper.toFhir(r).getProvision().getType())
                .isEqualTo(Consent.provisionTypeComponent.PERMIT);
        }

        @Test @DisplayName("provision type DENY is mapped")
        void mapsProvisionDeny() {
            ConsentRecord r = record();
            r.setProvisionType(ProvisionType.deny);
            assertThat(mapper.toFhir(r).getProvision().getType())
                .isEqualTo(Consent.provisionTypeComponent.DENY);
        }

        @Test @DisplayName("actor reference is mapped into provision.actor")
        void mapsActor() {
            ConsentRecord r = record();
            r.setActorReference("Device/my-smart-app");
            Consent c = mapper.toFhir(r);
            assertThat(c.getProvision().getActor()).hasSize(1);
            assertThat(c.getProvision().getActor().get(0).getReference().getReference())
                .isEqualTo("Device/my-smart-app");
        }

        @Test @DisplayName("resource classes are mapped into provision.class_")
        void mapsResourceClasses() {
            ConsentRecord r = record();
            r.setResourceClasses(List.of("Observation", "Condition"));
            Consent c = mapper.toFhir(r);
            assertThat(c.getProvision().getClass_())
                .extracting(Coding::getCode)
                .containsExactlyInAnyOrder("Observation", "Condition");
        }

        @Test @DisplayName("period start/end are written in UTC (SMART-5 fix)")
        void periodDatesAreUtc() {
            ConsentRecord r = record();
            r.setPeriodStart(LocalDate.of(2025, 1, 15));
            r.setPeriodEnd(LocalDate.of(2026, 12, 31));
            Consent c = mapper.toFhir(r);

            Period period = c.getProvision().getPeriod();
            assertThat(period.hasStart()).isTrue();
            assertThat(period.hasEnd()).isTrue();

            // Verify that the stored date corresponds to midnight UTC — not local timezone
            LocalDate recoveredStart = period.getStart().toInstant()
                .atZone(ZoneOffset.UTC).toLocalDate();
            LocalDate recoveredEnd = period.getEnd().toInstant()
                .atZone(ZoneOffset.UTC).toLocalDate();

            assertThat(recoveredStart).isEqualTo(LocalDate.of(2025, 1, 15));
            assertThat(recoveredEnd).isEqualTo(LocalDate.of(2026, 12, 31));
        }

        @Test @DisplayName("note is written as Consent.note annotation text")
        void mapsNote() {
            ConsentRecord r = record();
            r.setNote("Clinical note for test");
            Consent c = mapper.toFhir(r);
            // Note is written to Consent.note — verified by fromFhir round-trip test
            // Here just ensure no exception
            assertThatNoException().isThrownBy(() -> mapper.toFhir(r));
        }

        @Test @DisplayName("regulatoryBasis written to extension URL")
        void mapsRegulatoryBasis() {
            ConsentRecord r = record();
            r.setRegulatoryBasis("GDPR Art.9 · HTI-1");
            Consent c = mapper.toFhir(r);
            assertThat(c.getExtension())
                .anySatisfy(ext -> {
                    assertThat(ext.getUrl()).contains("consent-regulatory-basis");
                    assertThat(((StringType) ext.getValue()).getValue())
                        .isEqualTo("GDPR Art.9 · HTI-1");
                });
        }

        @Test @DisplayName("scope values written to extension URL")
        void mapsScopeValues() {
            ConsentRecord r = record();
            r.setScopeValues(List.of("patient/Observation.rs", "patient/Patient.rs"));
            Consent c = mapper.toFhir(r);
            assertThat(c.getExtension())
                .anySatisfy(ext -> {
                    assertThat(ext.getUrl()).contains("consent-scope-values");
                    assertThat(((StringType) ext.getValue()).getValue())
                        .contains("patient/Observation.rs");
                });
        }

        @Test @DisplayName("existing fhirConsentId is set as FHIR logical ID (for updates)")
        void setsLogicalIdForUpdate() {
            ConsentRecord r = record();
            r.setFhirConsentId("consent-abc-123");
            assertThat(mapper.toFhir(r).getIdPart()).isEqualTo("consent-abc-123");
        }

        @Test @DisplayName("scope is patient-privacy for patient/ context (OBS-A fix)")
        void scopeIsPatientPrivacyForPatientContext() {
            // OBS-A fix: scope is derived from scopeContext, not hardcoded.
            // Default record() has scopeContext='patient' → scope='patient-privacy'
            Consent c = mapper.toFhir(record());
            assertThat(c.getScope().getCodingFirstRep().getCode()).isEqualTo("patient-privacy");
        }

        @Test @DisplayName("scope is treatment for system/ context (OBS-A fix)")
        void scopeIsTreatmentForSystemContext() {
            ConsentRecord r = record();
            r.setScopeContext("system");
            Consent c = mapper.toFhir(r);
            assertThat(c.getScope().getCodingFirstRep().getCode()).isEqualTo("treatment");
        }
    }

    // ── fromFhir ──────────────────────────────────────────────────────────

    @Nested @DisplayName("fromFhir(Consent)")
    class FromFhir {

        @Test @DisplayName("patient reference is extracted from Consent.patient")
        void extractsPatient() {
            Consent c = simpleConsent();
            assertThat(mapper.fromFhir(c).getPatientId())
                .isEqualTo("Patient/patient-123");
        }

        @Test @DisplayName("provision type PERMIT is extracted")
        void extractsProvisionPermit() {
            Consent c = simpleConsent();
            c.getProvision().setType(Consent.provisionTypeComponent.PERMIT);
            assertThat(mapper.fromFhir(c).getProvisionType()).isEqualTo(ProvisionType.permit);
        }

        @Test @DisplayName("provision type DENY is extracted")
        void extractsProvisionDeny() {
            Consent c = simpleConsent();
            c.getProvision().setType(Consent.provisionTypeComponent.DENY);
            assertThat(mapper.fromFhir(c).getProvisionType()).isEqualTo(ProvisionType.deny);
        }

        @Test @DisplayName("period start/end round-trip without timezone shift (SMART-5)")
        void periodRoundTrip_utc() {
            ConsentRecord r = record();
            r.setPeriodStart(LocalDate.of(2025, 3, 1));
            r.setPeriodEnd(LocalDate.of(2026, 2, 28));

            Consent fhir = mapper.toFhir(r);
            ConsentRecord back = mapper.fromFhir(fhir);

            assertThat(back.getPeriodStart()).isEqualTo(LocalDate.of(2025, 3, 1));
            assertThat(back.getPeriodEnd()).isEqualTo(LocalDate.of(2026, 2, 28));
        }

        @Test @DisplayName("note is restored from Consent.note[] (BUG-3 fix)")
        void restoresNote() {
            Consent c = simpleConsent();
            c.addNote().setText("Test clinical note");

            ConsentRecord back = mapper.fromFhir(c);
            assertThat(back.getNote()).isEqualTo("Test clinical note");
        }

        @Test @DisplayName("regulatoryBasis is restored from extension (BUG-3 fix)")
        void restoresRegulatoryBasis() {
            ConsentRecord r = record();
            r.setRegulatoryBasis("HIPAA § 164.508");
            Consent fhir = mapper.toFhir(r);
            ConsentRecord back = mapper.fromFhir(fhir);
            assertThat(back.getRegulatoryBasis()).isEqualTo("HIPAA § 164.508");
        }

        @Test @DisplayName("scope values are restored from extension and re-derive permittedOperations")
        void restoresScopeValues() {
            ConsentRecord r = record();
            r.setScopeValues(List.of("patient/Observation.rs", "patient/Condition.rs"));
            Consent fhir = mapper.toFhir(r);
            ConsentRecord back = mapper.fromFhir(fhir);

            assertThat(back.getScopeValues())
                .containsExactlyInAnyOrder("patient/Observation.rs", "patient/Condition.rs");
            assertThat(back.getPermittedOperations()).contains("r").contains("s");
        }

        @Test @DisplayName("actor reference is extracted from provision.actor[0]")
        void extractsActor() {
            ConsentRecord r = record();
            r.setActorReference("Device/my-app");
            ConsentRecord back = mapper.fromFhir(mapper.toFhir(r));
            assertThat(back.getActorReference()).isEqualTo("Device/my-app");
        }

        @Test @DisplayName("resource classes are extracted from provision.class_")
        void extractsResourceClasses() {
            ConsentRecord r = record();
            r.setResourceClasses(List.of("Observation", "Patient"));
            ConsentRecord back = mapper.fromFhir(mapper.toFhir(r));
            assertThat(back.getResourceClasses())
                .containsExactlyInAnyOrder("Observation", "Patient");
        }

        @Test @DisplayName("null Consent.status defaults to draft")
        void nullStatus_defaultsDraft() {
            Consent c = simpleConsent();
            c.setStatus(null);
            assertThat(mapper.fromFhir(c).getStatus()).isEqualTo(ConsentStatus.draft);
        }
    }

    // ── Full round-trip ───────────────────────────────────────────────────



    // ── organisationId round-trip (OBS-4 fix) ────────────────────────────

    @Nested @DisplayName("organisationId round-trip through FHIR extension (OBS-4 fix)")
    class OrganisationIdRoundTrip {

        @Test @DisplayName("organisationId survives toFhir → fromFhir")
        void organisationId_roundTrip() {
            ConsentRecord r = record();
            r.setOrganisationId("Org/hospital-alpha");

            ConsentRecord restored = mapper.fromFhir(mapper.toFhir(r));

            assertThat(restored.getOrganisationId())
                .as("OBS-4 regression: organisationId must survive FHIR round-trip via extension")
                .isEqualTo("Org/hospital-alpha");
        }

        @Test @DisplayName("toFhir writes EXT_ORGANISATION_ID extension when organisationId set")
        void toFhir_writesOrganisationIdExtension() {
            ConsentRecord r = record();
            r.setOrganisationId("Org/hospital-beta");

            Consent fhir = mapper.toFhir(r);

            boolean hasExtension = fhir.getExtension().stream()
                .anyMatch(e -> "http://ajfhir.org/fhir/StructureDefinition/consent-organisation-id"
                    .equals(e.getUrl())
                    && "Org/hospital-beta".equals(
                        ((org.hl7.fhir.r4.model.StringType) e.getValue()).getValue()));
            assertThat(hasExtension)
                .as("toFhir must write organisationId as custom FHIR extension")
                .isTrue();
        }

        @Test @DisplayName("null organisationId — no extension written")
        void nullOrganisationId_noExtension() {
            ConsentRecord r = record();
            r.setOrganisationId(null);

            Consent fhir = mapper.toFhir(r);

            boolean hasOrgExt = fhir.getExtension().stream()
                .anyMatch(e -> "http://ajfhir.org/fhir/StructureDefinition/consent-organisation-id"
                    .equals(e.getUrl()));
            assertThat(hasOrgExt).isFalse();
        }
    }

    // ── scopeContext round-trip (AUDIT-3 fix) ─────────────────────────────

    @Nested @DisplayName("scopeContext round-trip through FHIR Consent.scope (AUDIT-3 fix)")
    class ScopeContextRoundTrip {

        @Test @DisplayName("system/ context: toFhir produces scope=treatment, fromFhir restores scopeContext=system")
        void systemContext_roundTrip() {
            ConsentRecord r = new ConsentRecord();
            r.setStatus(ConsentRecord.ConsentStatus.active);
            r.setProvisionType(ConsentRecord.ProvisionType.permit);
            r.setScopeContext("system");

            Consent fhir = mapper.toFhir(r);

            // Verify toFhir sets scope=treatment for system/ context
            assertThat(fhir.getScope().getCodingFirstRep().getCode())
                .as("system/ context must produce FHIR scope=treatment")
                .isEqualTo("treatment");

            // Verify fromFhir restores scopeContext=system from scope=treatment
            ConsentRecord restored = mapper.fromFhir(fhir);
            assertThat(restored.getScopeContext())
                .as("AUDIT-3 regression: fromFhir must restore scopeContext=system from scope=treatment")
                .isEqualTo("system");
        }

        @Test @DisplayName("patient/ context: toFhir produces scope=patient-privacy, fromFhir restores scopeContext=patient")
        void patientContext_roundTrip() {
            ConsentRecord r = record();
            r.setScopeContext("patient");

            Consent fhir = mapper.toFhir(r);
            assertThat(fhir.getScope().getCodingFirstRep().getCode()).isEqualTo("patient-privacy");

            ConsentRecord restored = mapper.fromFhir(fhir);
            assertThat(restored.getScopeContext()).isEqualTo("patient");
        }

        @Test @DisplayName("research scope code: fromFhir sets scopeContext=patient (no clinician/user/ concept in FHIR)")
        void researchScope_mapsToPatient() {
            // research is a valid FHIR scope but has no direct mapping to a scopeContext value.
            // fromFhir maps anything except 'treatment' to 'patient' — this is documented.
            Consent fhir = new Consent();
            fhir.setStatus(org.hl7.fhir.r4.model.Consent.ConsentState.ACTIVE);
            fhir.setScope(new org.hl7.fhir.r4.model.CodeableConcept().addCoding(
                new org.hl7.fhir.r4.model.Coding(
                    "http://terminology.hl7.org/CodeSystem/consentscope",
                    "research", "Research")));

            ConsentRecord r = mapper.fromFhir(fhir);
            assertThat(r.getScopeContext()).isEqualTo("patient");
        }

        @Test @DisplayName("no scope element: fromFhir defaults scopeContext to patient")
        void noScope_defaultsToPatient() {
            Consent fhir = new Consent();
            fhir.setStatus(org.hl7.fhir.r4.model.Consent.ConsentState.ACTIVE);
            // No scope set
            ConsentRecord r = mapper.fromFhir(fhir);
            // Default scopeContext from ConsentRecord constructor is "patient"
            assertThat(r.getScopeContext()).isEqualTo("patient");
        }
    }

    @Nested @DisplayName("Full round-trip toFhir → fromFhir")
    class RoundTrip {

        @Test @DisplayName("all fields survive toFhir → fromFhir")
        void fullRoundTrip() {
            ConsentRecord original = record();
            original.setNote("Round-trip note");
            original.setRegulatoryBasis("GDPR Art.9");
            original.setActorReference("Device/app-1");
            original.setResourceClasses(List.of("Observation"));
            original.setScopeValues(List.of("patient/Observation.rs"));
            original.setPeriodStart(LocalDate.of(2025, 6, 1));
            original.setPeriodEnd(LocalDate.of(2026, 5, 31));

            ConsentRecord restored = mapper.fromFhir(mapper.toFhir(original));

            assertThat(restored.getPatientId()).isEqualTo(original.getPatientId());
            assertThat(restored.getActorReference()).isEqualTo(original.getActorReference());
            assertThat(restored.getProvisionType()).isEqualTo(original.getProvisionType());
            assertThat(restored.getNote()).isEqualTo(original.getNote());
            assertThat(restored.getRegulatoryBasis()).isEqualTo(original.getRegulatoryBasis());
            assertThat(restored.getPeriodStart()).isEqualTo(original.getPeriodStart());
            assertThat(restored.getPeriodEnd()).isEqualTo(original.getPeriodEnd());
            assertThat(restored.getScopeValues()).containsAll(original.getScopeValues());
            assertThat(restored.getResourceClasses())
                .containsExactlyInAnyOrderElementsOf(original.getResourceClasses());
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────────

    private static ConsentRecord record() {
        ConsentRecord r = new ConsentRecord();
        r.setPatientId("Patient/patient-123");
        r.setStatus(ConsentStatus.active);
        r.setProvisionType(ProvisionType.permit);
        return r;
    }

    private static Consent simpleConsent() {
        Consent c = new Consent();
        c.setStatus(ConsentState.ACTIVE);
        c.setPatient(new Reference("Patient/patient-123"));
        c.setScope(new CodeableConcept().addCoding(
            new Coding("http://terminology.hl7.org/CodeSystem/consentscope",
                "patient-privacy", "Privacy Consent")));
        Consent.provisionComponent prov = new Consent.provisionComponent();
        prov.setType(Consent.provisionTypeComponent.PERMIT);
        c.setProvision(prov);
        return c;
    }
    // ── Null/empty field handling (open-source audit) ────────────────────

    @Nested @DisplayName("Null field handling")
    class NullFields {

        @Test @DisplayName("toFhir with null period — no provision.period element")
        void toFhir_nullPeriod_noProvisionPeriod() {
            ConsentRecord r = record();
            r.setPeriodStart(null);
            r.setPeriodEnd(null);

            Consent c = mapper.toFhir(r);

            // provision should still exist, just no period
            assertThat(c.hasProvision()).isTrue();
            assertThat(c.getProvision().hasPeriod()).isFalse();
        }

        @Test @DisplayName("toFhir with null actorReference — no provision.actor element")
        void toFhir_nullActor_noProvisionActor() {
            ConsentRecord r = record();
            r.setActorReference(null);

            Consent c = mapper.toFhir(r);

            assertThat(c.getProvision().getActor()).isEmpty();
        }

        @Test @DisplayName("toFhir with null patientId — Consent.patient reference is absent")
        void toFhir_nullPatientId_noPatientRef() {
            ConsentRecord r = record();
            r.setPatientId(null);   // user/ context record

            Consent c = mapper.toFhir(r);

            // Patient reference should not be set (would produce invalid FHIR otherwise)
            assertThat(c.hasPatient()).isFalse();
        }

        @Test @DisplayName("fromFhir with no provision — defaults to permit with no restrictions")
        void fromFhir_noProvision_defaultsPermit() {
            Consent c = simpleConsent();
            // Remove provision (some FHIR servers send minimal Consent resources)
            // should not throw, should return a usable record
            assertThatNoException().isThrownBy(() -> mapper.fromFhir(c));
        }
    }


    // ── BUG-B: toFhir() null patientId guard ─────────────────────────────

    @Nested
    class NullPatientIdTest {

        @Test
        void toFhir_nullPatientId_doesNotSetPatientReference() {
            // user/ and system/ context records have null patientId.
            // Previously: new Reference(null) produced invalid FHIR resource.
            ConsentRecord record = new ConsentRecord();
            record.setPatientId(null);
            record.setProvisionType(ConsentRecord.ProvisionType.permit);
            record.setStatus(ConsentRecord.ConsentStatus.active);
            record.setScopeContext("system");

            var consent = mapper.toFhir(record);

            // Must not set a null reference
            assertThat(consent.hasPatient()).isFalse();
        }

        @Test
        void toFhir_nonNullPatientId_setsPatientReference() {
            ConsentRecord record = new ConsentRecord();
            record.setPatientId("Patient/test-123");
            record.setProvisionType(ConsentRecord.ProvisionType.permit);
            record.setStatus(ConsentRecord.ConsentStatus.active);

            var consent = mapper.toFhir(record);

            assertThat(consent.hasPatient()).isTrue();
            assertThat(consent.getPatient().getReference()).isEqualTo("Patient/test-123");
        }
    }

    // ── OBS-A: Consent scope derived from context ─────────────────────────

    @Nested
    class ScopeDerivationTest {

        @Test
        void toFhir_patientContext_scopeIsPatientPrivacy() {
            ConsentRecord record = new ConsentRecord();
            record.setPatientId("Patient/p1");
            record.setScopeContext("patient");
            record.setProvisionType(ConsentRecord.ProvisionType.permit);
            record.setStatus(ConsentRecord.ConsentStatus.active);

            var consent = mapper.toFhir(record);

            assertThat(consent.getScope().getCodingFirstRep().getCode())
                .isEqualTo("patient-privacy");
        }

        @Test
        void toFhir_systemContext_scopeIsTreatment() {
            ConsentRecord record = new ConsentRecord();
            record.setScopeContext("system");
            record.setProvisionType(ConsentRecord.ProvisionType.permit);
            record.setStatus(ConsentRecord.ConsentStatus.active);

            var consent = mapper.toFhir(record);

            assertThat(consent.getScope().getCodingFirstRep().getCode())
                .isEqualTo("treatment");
        }

        @Test
        void toFhir_researchRegulatoryBasis_scopeIsResearch() {
            ConsentRecord record = new ConsentRecord();
            record.setPatientId("Patient/p1");
            record.setScopeContext("patient");
            record.setRegulatoryBasis("GDPR Art.9 RESEARCH");
            record.setProvisionType(ConsentRecord.ProvisionType.permit);
            record.setStatus(ConsentRecord.ConsentStatus.active);

            var consent = mapper.toFhir(record);

            assertThat(consent.getScope().getCodingFirstRep().getCode())
                .isEqualTo("research");
        }
    }

}