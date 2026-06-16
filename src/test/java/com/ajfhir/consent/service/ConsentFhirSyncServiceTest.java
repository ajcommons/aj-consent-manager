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
import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.client.api.ICreateTyped;
import ca.uhn.fhir.rest.client.api.IUpdateTyped;
import ca.uhn.fhir.rest.client.api.IUpdateExecutable;
import com.ajfhir.consent.config.ConsentManagerProperties;
import com.ajfhir.consent.model.ConsentRecord;
import com.ajfhir.consent.model.ConsentRecord.ConsentStatus;
import com.ajfhir.consent.model.ConsentRecord.ProvisionType;
import com.ajfhir.consent.repository.ConsentRecordRepository;
import org.hl7.fhir.r4.model.IdType;
import org.hl7.fhir.r4.model.MethodOutcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * MF-3: ConsentFhirSyncService unit tests.
 *
 * Critical coverage:
 * - DES-1 fix: syncToFhir(Long) reloads entity from repo — no detached entity
 * - syncToFhir: when record not found, warns and returns gracefully
 * - syncToFhir: new record → POST, sets fhirConsentId and saves
 * - syncToFhir: existing fhirConsentId → PUT (update), no new save of fhirId
 * - syncToFhir: FHIR server error is caught and logged (non-fatal)
 * - deleteFromFhir: null fhirId is a no-op
 */
@ExtendWith(MockitoExtension.class)
class ConsentFhirSyncServiceTest {

    @Mock ConsentFhirMapper         mapper;
    @Mock ConsentRecordRepository   repo;
    @Mock FhirContext                fhirCtx;
    @Mock IGenericClient             client;

    private ConsentFhirSyncService syncService;

    @BeforeEach
    void setUp() {
        // FIX 2: stub fhirCtx BEFORE constructing the service.
        // ConsentFhirSyncService builds the singleton IGenericClient in its
        // constructor via buildSingletonClient(fhirCtx, props).
        // The previous order (construct then stub) meant fhirCtx.newRestfulGenericClient()
        // was called during construction with no stub in place — Mockito returned a default
        // null, making fhirClient=null and causing NPE on every FHIR call.
        // All verify(client, ...) calls in tests below now verify the correct object.
        ConsentManagerProperties props = new ConsentManagerProperties();
        props.setFhirBaseUrl("http://localhost:8080/fhir");
        when(fhirCtx.newRestfulGenericClient(any())).thenReturn(client);  // stub FIRST
        syncService = new ConsentFhirSyncService(fhirCtx, mapper, repo, props);
    }

    @Nested @DisplayName("syncToFhir(Long) — DES-1 fix: fresh entity reload")
    class SyncToFhir {

        @Test @DisplayName("reloads entity from repo using recordId — not using passed entity")
        void reloadsFromRepo() {
            ConsentRecord record = record(null); // no fhirConsentId = new record
            when(repo.findById(42L)).thenReturn(Optional.of(record));

            org.hl7.fhir.r4.model.Consent fhirConsent = new org.hl7.fhir.r4.model.Consent();
            when(mapper.toFhir(record)).thenReturn(fhirConsent);

            MethodOutcome outcome = new MethodOutcome();
            outcome.setId(new IdType("Consent", "fhir-001"));

            var createOp = mock(ca.uhn.fhir.rest.gclient.ICreateTyped.class);
            when(client.create()).thenReturn(createOp);
            when(createOp.resource(any())).thenReturn(createOp);
            when(createOp.execute()).thenReturn(outcome);

            syncService.syncToFhir(42L);

            // Verify we called findById — proving DES-1 fix is in place
            verify(repo).findById(42L);
        }

        @Test @DisplayName("when record not found, returns without calling FHIR client")
        void recordNotFound_noFhirCall() {
            when(repo.findById(99L)).thenReturn(Optional.empty());
            syncService.syncToFhir(99L);
            verify(client, never()).create();
            verify(client, never()).update();
        }

        @Test @DisplayName("new record (no fhirConsentId) — FHIR create is called")
        void newRecord_callsCreate() {
            ConsentRecord record = record(null);
            when(repo.findById(1L)).thenReturn(Optional.of(record));

            org.hl7.fhir.r4.model.Consent fhirConsent = new org.hl7.fhir.r4.model.Consent();
            when(mapper.toFhir(record)).thenReturn(fhirConsent);

            MethodOutcome outcome = new MethodOutcome();
            outcome.setId(new IdType("Consent", "fhir-new-001"));

            var createOp = mock(ca.uhn.fhir.rest.gclient.ICreateTyped.class);
            when(client.create()).thenReturn(createOp);
            when(createOp.resource(any())).thenReturn(createOp);
            when(createOp.execute()).thenReturn(outcome);

            syncService.syncToFhir(1L);

            verify(client).create();
            // fhirConsentId should be set and saved
            assertThat(record.getFhirConsentId()).isEqualTo("fhir-new-001");
            verify(repo).save(record);
        }

        @Test @DisplayName("existing fhirConsentId — FHIR update (PUT) is called")
        void existingRecord_callsUpdate() {
            ConsentRecord record = record("existing-fhir-id");
            when(repo.findById(2L)).thenReturn(Optional.of(record));

            org.hl7.fhir.r4.model.Consent fhirConsent = new org.hl7.fhir.r4.model.Consent();
            when(mapper.toFhir(record)).thenReturn(fhirConsent);

            var updateOp = mock(ca.uhn.fhir.rest.gclient.IUpdateTyped.class);
            var updateWithId = mock(ca.uhn.fhir.rest.gclient.IUpdateExecutable.class);
            when(client.update()).thenReturn(updateOp);
            when(updateOp.resource(any())).thenReturn(updateWithId);
            when(updateWithId.withId(any(IdType.class))).thenReturn(updateWithId);
            when(updateWithId.execute()).thenReturn(new MethodOutcome());

            syncService.syncToFhir(2L);

            verify(client).update();
            verify(client, never()).create();
        }

        @Test @DisplayName("FHIR server error is caught and does not propagate")
        void fhirError_caughtGracefully() {
            ConsentRecord record = record(null);
            when(repo.findById(3L)).thenReturn(Optional.of(record));

            org.hl7.fhir.r4.model.Consent fhirConsent = new org.hl7.fhir.r4.model.Consent();
            when(mapper.toFhir(record)).thenReturn(fhirConsent);

            var createOp = mock(ca.uhn.fhir.rest.gclient.ICreateTyped.class);
            when(client.create()).thenReturn(createOp);
            when(createOp.resource(any())).thenReturn(createOp);
            when(createOp.execute()).thenThrow(new RuntimeException("FHIR server unavailable"));

            // Must not throw — FHIR sync is non-fatal best-effort
            assertThatNoException().isThrownBy(() -> syncService.syncToFhir(3L));
        }
    }

    @Nested @DisplayName("deleteFromFhir")
    class DeleteFromFhir {

        @Test @DisplayName("null fhirConsentId is a no-op")
        void nullId_noOp() {
            syncService.deleteFromFhir(null);
            verifyNoInteractions(client);
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────────

    private static ConsentRecord record(String fhirId) {
        ConsentRecord r = new ConsentRecord();
        r.setPatientId("Patient/patient-123");
        r.setStatus(ConsentStatus.active);
        r.setProvisionType(ProvisionType.permit);
        r.setFhirConsentId(fhirId);
        return r;
    }

    // ── DESIGN-C: create branch existence check before fromFhir() ────────

    @Test
    void syncFromFhir_existingRecord_doesNotCallMapper() {
        // When a record already exists for the fhirId (idempotency path),
        // fromFhir() must NOT be called — no wasted mapping work.
        // DESIGN-C fix: existence check is now first in the create branch.
        org.hl7.fhir.r4.model.Consent consent = new org.hl7.fhir.r4.model.Consent();
        consent.setId("duplicate-fhir-id");

        // Stub repo to say the record already exists
        com.ajfhir.consent.model.ConsentRecord existing =
            new com.ajfhir.consent.model.ConsentRecord();
        when(repo.findByFhirConsentId("duplicate-fhir-id"))
            .thenReturn(java.util.Optional.of(existing));

        syncService.syncFromFhir(consent, false); // isUpdate=false (create path)

        // Mapper must NOT be called
        verify(mapper, never()).fromFhir(any());
    }


    // ── FIX 3: syncFromFhir update branch (isUpdate=true) ────────────────

    @Nested @DisplayName("syncFromFhir — update branch (isUpdate=true)")
    class SyncFromFhirUpdate {

        @Test @DisplayName("existing JPA record has status merged from FHIR resource")
        void existingRecord_statusMerged() {
            // Arrange: existing JPA record with status=active
            ConsentRecord existing = new ConsentRecord();
            existing.setStatus(ConsentStatus.active);
            existing.setProvisionType(ProvisionType.permit);

            // Mapped FHIR resource has status=inactive (e.g. revoked in HAPI directly)
            ConsentRecord mapped = new ConsentRecord();
            mapped.setStatus(ConsentStatus.inactive);
            mapped.setProvisionType(ProvisionType.deny);
            mapped.setResourceClasses(java.util.List.of("Observation"));
            mapped.setScopeValues(java.util.List.of());

            org.hl7.fhir.r4.model.Consent fhirConsent = new org.hl7.fhir.r4.model.Consent();
            fhirConsent.setId("fhir-update-001");

            when(mapper.fromFhir(fhirConsent)).thenReturn(mapped);
            when(repo.findByFhirConsentId("fhir-update-001"))
                .thenReturn(java.util.Optional.of(existing));
            when(repo.save(any())).thenAnswer(i -> i.getArgument(0));

            syncService.syncFromFhir(fhirConsent, true);

            // Verify the existing record was updated with merged fields
            org.mockito.ArgumentCaptor<ConsentRecord> captor =
                org.mockito.ArgumentCaptor.forClass(ConsentRecord.class);
            verify(repo).save(captor.capture());
            ConsentRecord saved = captor.getValue();

            // Status merged from FHIR resource
            assertThat(saved.getStatus()).isEqualTo(ConsentStatus.inactive);
            // ProvisionType merged
            assertThat(saved.getProvisionType()).isEqualTo(ProvisionType.deny);
            // ResourceClasses merged
            assertThat(saved.getResourceClasses()).containsExactly("Observation");
        }

        @Test @DisplayName("update: mapper.fromFhir() IS called (unlike create idempotency path)")
        void update_mapperAlwaysCalled() {
            org.hl7.fhir.r4.model.Consent fhirConsent = new org.hl7.fhir.r4.model.Consent();
            fhirConsent.setId("fhir-update-002");

            ConsentRecord mapped = new ConsentRecord();
            mapped.setStatus(ConsentStatus.active);
            mapped.setProvisionType(ProvisionType.permit);
            mapped.setResourceClasses(java.util.List.of());
            mapped.setScopeValues(java.util.List.of());

            ConsentRecord existing = new ConsentRecord();
            existing.setStatus(ConsentStatus.active);
            existing.setProvisionType(ProvisionType.permit);

            when(mapper.fromFhir(fhirConsent)).thenReturn(mapped);
            when(repo.findByFhirConsentId("fhir-update-002"))
                .thenReturn(java.util.Optional.of(existing));
            when(repo.save(any())).thenAnswer(i -> i.getArgument(0));

            syncService.syncFromFhir(fhirConsent, true);

            // Unlike the create idempotency path, update ALWAYS calls fromFhir()
            verify(mapper).fromFhir(fhirConsent);
        }

        @Test @DisplayName("update: if no JPA record found, creates new one (missing record path)")
        void update_noExistingRecord_createsNew() {
            org.hl7.fhir.r4.model.Consent fhirConsent = new org.hl7.fhir.r4.model.Consent();
            fhirConsent.setId("fhir-update-003");

            ConsentRecord mapped = new ConsentRecord();
            mapped.setStatus(ConsentStatus.active);
            mapped.setProvisionType(ProvisionType.permit);
            mapped.setResourceClasses(java.util.List.of());
            mapped.setScopeValues(java.util.List.of());

            when(mapper.fromFhir(fhirConsent)).thenReturn(mapped);
            when(repo.findByFhirConsentId("fhir-update-003"))
                .thenReturn(java.util.Optional.empty());  // not found in JPA
            when(repo.save(any())).thenAnswer(i -> i.getArgument(0));

            syncService.syncFromFhir(fhirConsent, true);

            // Missing JPA record → save the mapped record directly
            verify(repo).save(mapped);
        }

        @Test @DisplayName("update: null FHIR resource ID is a no-op")
        void update_nullFhirId_noOp() {
            org.hl7.fhir.r4.model.Consent fhirConsent = new org.hl7.fhir.r4.model.Consent();
            // No ID set → getIdPart() returns null

            syncService.syncFromFhir(fhirConsent, true);

            verify(repo, never()).findByFhirConsentId(any());
            verify(repo, never()).save(any());
        }

        @Test @DisplayName("update: note merged when non-null in mapped resource")
        void update_noteMergedWhenNonNull() {
            org.hl7.fhir.r4.model.Consent fhirConsent = new org.hl7.fhir.r4.model.Consent();
            fhirConsent.setId("fhir-update-004");

            ConsentRecord mapped = new ConsentRecord();
            mapped.setStatus(ConsentStatus.active);
            mapped.setProvisionType(ProvisionType.permit);
            mapped.setResourceClasses(java.util.List.of());
            mapped.setScopeValues(java.util.List.of());
            mapped.setNote("Updated clinical note");

            ConsentRecord existing = new ConsentRecord();
            existing.setStatus(ConsentStatus.active);
            existing.setProvisionType(ProvisionType.permit);
            existing.setNote("Original note");

            when(mapper.fromFhir(fhirConsent)).thenReturn(mapped);
            when(repo.findByFhirConsentId("fhir-update-004"))
                .thenReturn(java.util.Optional.of(existing));
            when(repo.save(any())).thenAnswer(i -> i.getArgument(0));

            syncService.syncFromFhir(fhirConsent, true);

            org.mockito.ArgumentCaptor<ConsentRecord> captor =
                org.mockito.ArgumentCaptor.forClass(ConsentRecord.class);
            verify(repo).save(captor.capture());
            assertThat(captor.getValue().getNote()).isEqualTo("Updated clinical note");
        }

        @Test @DisplayName("update: note NOT overwritten when null in mapped resource")
        void update_notePreservedWhenMappedNoteNull() {
            org.hl7.fhir.r4.model.Consent fhirConsent = new org.hl7.fhir.r4.model.Consent();
            fhirConsent.setId("fhir-update-005");

            ConsentRecord mapped = new ConsentRecord();
            mapped.setStatus(ConsentStatus.active);
            mapped.setProvisionType(ProvisionType.permit);
            mapped.setResourceClasses(java.util.List.of());
            mapped.setScopeValues(java.util.List.of());
            mapped.setNote(null);  // FHIR round-trip loses note (OBS-4)

            ConsentRecord existing = new ConsentRecord();
            existing.setStatus(ConsentStatus.active);
            existing.setProvisionType(ProvisionType.permit);
            existing.setNote("Preserved note");

            when(mapper.fromFhir(fhirConsent)).thenReturn(mapped);
            when(repo.findByFhirConsentId("fhir-update-005"))
                .thenReturn(java.util.Optional.of(existing));
            when(repo.save(any())).thenAnswer(i -> i.getArgument(0));

            syncService.syncFromFhir(fhirConsent, true);

            org.mockito.ArgumentCaptor<ConsentRecord> captor =
                org.mockito.ArgumentCaptor.forClass(ConsentRecord.class);
            verify(repo).save(captor.capture());
            // Note must be preserved — null in mapped should not overwrite existing
            assertThat(captor.getValue().getNote()).isEqualTo("Preserved note");
        }
    }


    // ── GAP 2: FHIR resource content verification ─────────────────────────
    //
    // The existing syncToFhir tests verify that client.create()/update() is called
    // but mock the mapper — so they say nothing about WHAT is sent to HAPI.
    // These tests use the REAL ConsentFhirMapper (not a mock) and capture the
    // actual FHIR Consent resource to verify its content.
    //
    // This directly closes the "syncToFhir outbound FHIR write content" gap:
    // a broken toFhir() implementation would be caught here even if the sync
    // machinery itself is working.

    @Nested @DisplayName("GAP 2: FHIR Consent resource content sent to HAPI")
    class FhirResourceContentTest {

        private ConsentFhirSyncService realMapperService;
        private com.ajfhir.consent.service.ConsentFhirMapper realMapper;

        @BeforeEach
        void setUpWithRealMapper() {
            // Use the REAL mapper — not a mock — so resource content is verified
            realMapper = new com.ajfhir.consent.service.ConsentFhirMapper();
            ConsentManagerProperties props = new ConsentManagerProperties();
            props.setFhirBaseUrl("http://localhost:8080/fhir");
            when(fhirCtx.newRestfulGenericClient(any())).thenReturn(client);
            realMapperService = new ConsentFhirSyncService(fhirCtx, realMapper, repo, props);
        }

        @Test @DisplayName("FHIR Consent.status is active when ConsentRecord.status=active")
        void fhirConsent_statusActive() {
            com.ajfhir.consent.model.ConsentRecord record = buildRecord("Patient/p1", null);
            record.setStatus(com.ajfhir.consent.model.ConsentRecord.ConsentStatus.active);
            when(repo.findById(1L)).thenReturn(java.util.Optional.of(record));

            var createTyped = mock(ca.uhn.fhir.rest.gclient.ICreateTyped.class);
            when(client.create()).thenReturn(createTyped);
            when(createTyped.resource(any())).thenReturn(createTyped);
            var outcome = new ca.uhn.fhir.rest.api.MethodOutcome();
            outcome.setId(new org.hl7.fhir.r4.model.IdType("Consent", "content-test-001"));
            when(createTyped.execute()).thenReturn(outcome);

            realMapperService.syncToFhir(1L);

            org.mockito.ArgumentCaptor<org.hl7.fhir.r4.model.Consent> captor =
                org.mockito.ArgumentCaptor.forClass(org.hl7.fhir.r4.model.Consent.class);
            verify(createTyped).resource(captor.capture());

            assertThat(captor.getValue().getStatus().toCode()).isEqualTo("active");
        }

        @Test @DisplayName("FHIR Consent.patient is set from patientId when non-null")
        void fhirConsent_patientReferenceSet() {
            com.ajfhir.consent.model.ConsentRecord record = buildRecord("Patient/test-p1", null);
            when(repo.findById(1L)).thenReturn(java.util.Optional.of(record));

            var createTyped = mock(ca.uhn.fhir.rest.gclient.ICreateTyped.class);
            when(client.create()).thenReturn(createTyped);
            when(createTyped.resource(any())).thenReturn(createTyped);
            var outcome = new ca.uhn.fhir.rest.api.MethodOutcome();
            outcome.setId(new org.hl7.fhir.r4.model.IdType("Consent", "patient-ref-001"));
            when(createTyped.execute()).thenReturn(outcome);

            realMapperService.syncToFhir(1L);

            org.mockito.ArgumentCaptor<org.hl7.fhir.r4.model.Consent> captor =
                org.mockito.ArgumentCaptor.forClass(org.hl7.fhir.r4.model.Consent.class);
            verify(createTyped).resource(captor.capture());

            assertThat(captor.getValue().getPatient().getReference())
                .isEqualTo("Patient/test-p1");
        }

        @Test @DisplayName("FHIR Consent.patient is NOT set when patientId is null (BUG-B fix)")
        void fhirConsent_nullPatientId_noPatientReference() {
            com.ajfhir.consent.model.ConsentRecord record = buildRecord(null, null);
            record.setScopeContext("system");
            when(repo.findById(1L)).thenReturn(java.util.Optional.of(record));

            var createTyped = mock(ca.uhn.fhir.rest.gclient.ICreateTyped.class);
            when(client.create()).thenReturn(createTyped);
            when(createTyped.resource(any())).thenReturn(createTyped);
            var outcome = new ca.uhn.fhir.rest.api.MethodOutcome();
            outcome.setId(new org.hl7.fhir.r4.model.IdType("Consent", "null-patient-001"));
            when(createTyped.execute()).thenReturn(outcome);

            realMapperService.syncToFhir(1L);

            org.mockito.ArgumentCaptor<org.hl7.fhir.r4.model.Consent> captor =
                org.mockito.ArgumentCaptor.forClass(org.hl7.fhir.r4.model.Consent.class);
            verify(createTyped).resource(captor.capture());

            // BUG-B fix: hasPatient() must be false — not new Reference(null)
            assertThat(captor.getValue().hasPatient())
                .as("BUG-B regression: null patientId must not set patient reference on FHIR resource")
                .isFalse();
        }

        @Test @DisplayName("FHIR Consent.scope is 'treatment' for system/ context (OBS-A fix)")
        void fhirConsent_systemContext_scopeIsTreatment() {
            com.ajfhir.consent.model.ConsentRecord record = buildRecord(null, null);
            record.setScopeContext("system");
            when(repo.findById(1L)).thenReturn(java.util.Optional.of(record));

            var createTyped = mock(ca.uhn.fhir.rest.gclient.ICreateTyped.class);
            when(client.create()).thenReturn(createTyped);
            when(createTyped.resource(any())).thenReturn(createTyped);
            var outcome = new ca.uhn.fhir.rest.api.MethodOutcome();
            outcome.setId(new org.hl7.fhir.r4.model.IdType("Consent", "scope-test-001"));
            when(createTyped.execute()).thenReturn(outcome);

            realMapperService.syncToFhir(1L);

            org.mockito.ArgumentCaptor<org.hl7.fhir.r4.model.Consent> captor =
                org.mockito.ArgumentCaptor.forClass(org.hl7.fhir.r4.model.Consent.class);
            verify(createTyped).resource(captor.capture());

            assertThat(captor.getValue().getScope().getCodingFirstRep().getCode())
                .as("OBS-A regression: system/ context must produce scope=treatment")
                .isEqualTo("treatment");
        }

        @Test @DisplayName("FHIR Consent provision has actorReference when non-null")
        void fhirConsent_provisionHasActorReference() {
            com.ajfhir.consent.model.ConsentRecord record = buildRecord("Patient/p1", "Device/app-x");
            when(repo.findById(1L)).thenReturn(java.util.Optional.of(record));

            var createTyped = mock(ca.uhn.fhir.rest.gclient.ICreateTyped.class);
            when(client.create()).thenReturn(createTyped);
            when(createTyped.resource(any())).thenReturn(createTyped);
            var outcome = new ca.uhn.fhir.rest.api.MethodOutcome();
            outcome.setId(new org.hl7.fhir.r4.model.IdType("Consent", "actor-ref-001"));
            when(createTyped.execute()).thenReturn(outcome);

            realMapperService.syncToFhir(1L);

            org.mockito.ArgumentCaptor<org.hl7.fhir.r4.model.Consent> captor =
                org.mockito.ArgumentCaptor.forClass(org.hl7.fhir.r4.model.Consent.class);
            verify(createTyped).resource(captor.capture());

            org.hl7.fhir.r4.model.Consent fhirConsent = captor.getValue();
            boolean hasActor = fhirConsent.hasProvision() &&
                fhirConsent.getProvision().hasActor() &&
                fhirConsent.getProvision().getActorFirstRep().getReference()
                    .getReference().equals("Device/app-x");
            assertThat(hasActor)
                .as("FHIR Consent.provision.actor must reference Device/app-x")
                .isTrue();
        }

        private com.ajfhir.consent.model.ConsentRecord buildRecord(String patientId, String actorRef) {
            com.ajfhir.consent.model.ConsentRecord r = new com.ajfhir.consent.model.ConsentRecord();
            r.setPatientId(patientId);
            r.setActorReference(actorRef);
            r.setStatus(com.ajfhir.consent.model.ConsentRecord.ConsentStatus.active);
            r.setProvisionType(com.ajfhir.consent.model.ConsentRecord.ProvisionType.permit);
            r.setScopeContext("patient");
            r.setResourceClasses(java.util.List.of());
            r.setScopeValues(java.util.List.of());
            return r;
        }
    }

}