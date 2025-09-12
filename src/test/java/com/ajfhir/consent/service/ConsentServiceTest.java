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

import com.ajfhir.consent.audit.ConsentAuditService;
import com.ajfhir.consent.dto.ConsentDecisionResult;
import com.ajfhir.consent.dto.CreateConsentRequest;
import com.ajfhir.consent.model.ConsentRecord;
import com.ajfhir.consent.model.ConsentRecord.ConsentStatus;
import com.ajfhir.consent.model.ConsentRecord.FhirOperation;
import com.ajfhir.consent.model.ConsentRecord.ProvisionType;
import com.ajfhir.consent.repository.ConsentAuditEventRepository;
import com.ajfhir.consent.repository.ConsentRecordRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * ConsentService unit tests.
 * Covers: all decision paths, operation-level enforcement (READ vs SEARCH vs CREATE etc.),
 * period validity, default policy, audit-always-fires, CRUD operations.
 */
@ExtendWith(MockitoExtension.class)
class ConsentServiceTest {

    @Mock ConsentRecordRepository     consentRepo;
    @Mock ConsentAuditEventRepository auditRepo;
    @Mock ConsentAuditService         auditService;
    @Mock ConsentFhirSyncService      fhirSync;

    @InjectMocks ConsentService consentService;

    private static final String PATIENT = "Patient/patient-123";
    private static final String ACTOR   = "Device/my-smart-app";

    // ── Helpers ───────────────────────────────────────────────────────────

    private ConsentRecord permit(List<String> resources, String ops) {
        ConsentRecord r = new ConsentRecord();
        r.setPatientId(PATIENT);
        r.setActorReference(ACTOR);
        r.setStatus(ConsentStatus.active);
        r.setProvisionType(ProvisionType.permit);
        r.setResourceClasses(resources);
        r.setPermittedOperations(ops);
        r.setPeriodStart(LocalDate.now().minusDays(1));
        r.setPeriodEnd(LocalDate.now().plusDays(365));
        return r;
    }

    private ConsentRecord deny(List<String> resources, String ops) {
        ConsentRecord r = permit(resources, ops);
        r.setProvisionType(ProvisionType.deny);
        return r;
    }

    // ── Operation-level decisions ──────────────────────────────────────────

    @Nested
    @DisplayName("Operation-level consent")
    class OperationLevel {

        @Test @DisplayName("permits READ when consent has 'r'")
        void permit_READ() {
            when(consentRepo.findActiveForPatientAndActor(PATIENT, ACTOR))
                .thenReturn(List.of(permit(List.of("Observation"), "rs")));
            assertThat(consentService.evaluate(PATIENT, ACTOR, "Observation", FhirOperation.READ, "GET")
                .isPermitted()).isTrue();
        }

        @Test @DisplayName("permits SEARCH when consent has 's'")
        void permit_SEARCH() {
            when(consentRepo.findActiveForPatientAndActor(PATIENT, ACTOR))
                .thenReturn(List.of(permit(List.of("Observation"), "rs")));
            assertThat(consentService.evaluate(PATIENT, ACTOR, "Observation", FhirOperation.SEARCH, "GET")
                .isPermitted()).isTrue();
        }

        @Test @DisplayName("denies SEARCH when consent has only 'r' (not 's')")
        void deny_SEARCH_withReadOnly() {
            when(consentRepo.findActiveForPatientAndActor(PATIENT, ACTOR))
                .thenReturn(List.of(permit(List.of("Observation"), "r")));
            when(consentRepo.findActiveForPatient(PATIENT)).thenReturn(List.of());
            assertThat(consentService.evaluate(PATIENT, ACTOR, "Observation", FhirOperation.SEARCH, "GET")
                .isPermitted()).isFalse();
        }

        @Test @DisplayName("denies READ when consent has only 's' (not 'r')")
        void deny_READ_withSearchOnly() {
            when(consentRepo.findActiveForPatientAndActor(PATIENT, ACTOR))
                .thenReturn(List.of(permit(List.of("Observation"), "s")));
            when(consentRepo.findActiveForPatient(PATIENT)).thenReturn(List.of());
            assertThat(consentService.evaluate(PATIENT, ACTOR, "Observation", FhirOperation.READ, "GET")
                .isPermitted()).isFalse();
        }

        @Test @DisplayName("denies CREATE when consent has only 'rs'")
        void deny_CREATE_withReadOnly() {
            when(consentRepo.findActiveForPatientAndActor(PATIENT, ACTOR))
                .thenReturn(List.of(permit(List.of("Observation"), "rs")));
            when(consentRepo.findActiveForPatient(PATIENT)).thenReturn(List.of());
            ConsentDecisionResult r = consentService.evaluate(PATIENT, ACTOR, "Observation", FhirOperation.CREATE, "POST");
            assertThat(r.isPermitted()).isFalse();
            assertThat(r.getReason()).contains("CREATE");
        }

        @Test @DisplayName("denies UPDATE (PUT) when consent has 'rs' only")
        void deny_UPDATE_withReadOnly() {
            when(consentRepo.findActiveForPatientAndActor(PATIENT, ACTOR))
                .thenReturn(List.of(permit(List.of("Observation"), "rs")));
            when(consentRepo.findActiveForPatient(PATIENT)).thenReturn(List.of());
            assertThat(consentService.evaluate(PATIENT, ACTOR, "Observation", FhirOperation.UPDATE, "PUT")
                .isPermitted()).isFalse();
        }

        @Test @DisplayName("denies DELETE when consent has 'rs' only")
        void deny_DELETE_withReadOnly() {
            when(consentRepo.findActiveForPatientAndActor(PATIENT, ACTOR))
                .thenReturn(List.of(permit(List.of("Observation"), "rs")));
            when(consentRepo.findActiveForPatient(PATIENT)).thenReturn(List.of());
            assertThat(consentService.evaluate(PATIENT, ACTOR, "Observation", FhirOperation.DELETE, "DELETE")
                .isPermitted()).isFalse();
        }

        @Test @DisplayName("permits CREATE when consent has 'c'")
        void permit_CREATE() {
            when(consentRepo.findActiveForPatientAndActor(PATIENT, ACTOR))
                .thenReturn(List.of(permit(List.of("Observation"), "rsc")));
            assertThat(consentService.evaluate(PATIENT, ACTOR, "Observation", FhirOperation.CREATE, "POST")
                .isPermitted()).isTrue();
        }

        @Test @DisplayName("permits all operations when permittedOperations is empty (wildcard)")
        void permit_allOps_wildcard() {
            ConsentRecord wildcard = permit(List.of("Observation"), "");
            for (FhirOperation op : List.of(FhirOperation.READ, FhirOperation.SEARCH,
                    FhirOperation.CREATE, FhirOperation.UPDATE, FhirOperation.DELETE)) {
                when(consentRepo.findActiveForPatientAndActor(PATIENT, ACTOR))
                    .thenReturn(List.of(wildcard));
                assertThat(consentService.evaluate(PATIENT, ACTOR, "Observation", op, op.name())
                    .isPermitted()).as("wildcard should permit " + op).isTrue();
            }
        }

        @Test @DisplayName("permits all operations for cruds consent")
        void permit_allOps_cruds() {
            ConsentRecord full = permit(List.of("Observation"), "cruds");
            for (FhirOperation op : List.of(FhirOperation.READ, FhirOperation.SEARCH,
                    FhirOperation.CREATE, FhirOperation.UPDATE, FhirOperation.DELETE)) {
                when(consentRepo.findActiveForPatientAndActor(PATIENT, ACTOR))
                    .thenReturn(List.of(full));
                assertThat(consentService.evaluate(PATIENT, ACTOR, "Observation", op, op.name())
                    .isPermitted()).as("cruds should permit " + op).isTrue();
            }
        }
    }

    // ── Resource-level decisions ──────────────────────────────────────────

    @Nested
    @DisplayName("Resource-level consent")
    class ResourceLevel {

        @Test @DisplayName("permits when resource is in consent classes")
        void permit_coversResource() {
            when(consentRepo.findActiveForPatientAndActor(PATIENT, ACTOR))
                .thenReturn(List.of(permit(List.of("Observation"), "rs")));
            assertThat(consentService.evaluate(PATIENT, ACTOR, "Observation", FhirOperation.READ, "GET")
                .isPermitted()).isTrue();
        }

        @Test @DisplayName("denies when resource not in consent classes")
        void deny_resourceNotInClasses() {
            when(consentRepo.findActiveForPatientAndActor(PATIENT, ACTOR))
                .thenReturn(List.of(permit(List.of("Patient"), "rs")));
            when(consentRepo.findActiveForPatient(PATIENT)).thenReturn(List.of());
            assertThat(consentService.evaluate(PATIENT, ACTOR, "Condition", FhirOperation.READ, "GET")
                .isPermitted()).isFalse();
        }

        @Test @DisplayName("deny consent takes effect for covered resource + operation")
        void deny_activeDenyConsent() {
            when(consentRepo.findActiveForPatientAndActor(PATIENT, ACTOR))
                .thenReturn(List.of(deny(List.of("Observation"), "rs")));
            assertThat(consentService.evaluate(PATIENT, ACTOR, "Observation", FhirOperation.READ, "GET")
                .isPermitted()).isFalse();
        }

        @Test @DisplayName("wildcard resource (empty list) covers any resource")
        void permit_wildcardResource() {
            for (String res : List.of("Patient", "Observation", "Condition")) {
                when(consentRepo.findActiveForPatientAndActor(PATIENT, ACTOR))
                    .thenReturn(List.of(permit(List.of(), "rs")));
                assertThat(consentService.evaluate(PATIENT, ACTOR, res, FhirOperation.READ, "GET")
                    .isPermitted()).isTrue();
            }
        }
    }

    // ── Period validity ───────────────────────────────────────────────────

    @Nested @DisplayName("Period validity")
    class PeriodValidity {

        @Test @DisplayName("denies when period has expired")
        void deny_expired() {
            ConsentRecord r = permit(List.of("Observation"), "rs");
            r.setPeriodStart(LocalDate.of(2020, 1, 1));
            r.setPeriodEnd(LocalDate.of(2020, 12, 31));
            when(consentRepo.findActiveForPatientAndActor(PATIENT, ACTOR)).thenReturn(List.of(r));
            when(consentRepo.findActiveForPatient(PATIENT)).thenReturn(List.of());
            assertThat(consentService.evaluate(PATIENT, ACTOR, "Observation", FhirOperation.READ, "GET")
                .isPermitted()).isFalse();
        }

        @Test @DisplayName("denies when period not yet started")
        void deny_future() {
            ConsentRecord r = permit(List.of("Observation"), "rs");
            r.setPeriodStart(LocalDate.now().plusDays(30));
            r.setPeriodEnd(LocalDate.now().plusDays(365));
            when(consentRepo.findActiveForPatientAndActor(PATIENT, ACTOR)).thenReturn(List.of(r));
            when(consentRepo.findActiveForPatient(PATIENT)).thenReturn(List.of());
            assertThat(consentService.evaluate(PATIENT, ACTOR, "Observation", FhirOperation.READ, "GET")
                .isPermitted()).isFalse();
        }

        @Test @DisplayName("permits when period start is null")
        void permit_noPeriodStart() {
            ConsentRecord r = permit(List.of("Observation"), "rs");
            r.setPeriodStart(null);
            when(consentRepo.findActiveForPatientAndActor(PATIENT, ACTOR)).thenReturn(List.of(r));
            assertThat(consentService.evaluate(PATIENT, ACTOR, "Observation", FhirOperation.READ, "GET")
                .isPermitted()).isTrue();
        }
    }

    // ── Default policy ─────────────────────────────────────────────────────

    @Nested @DisplayName("Default policy")
    class DefaultPolicy {

        @Test @DisplayName("denies by default when no consent exists")
        void deny_noConsent() {
            when(consentRepo.findActiveForPatientAndActor(PATIENT, ACTOR)).thenReturn(List.of());
            when(consentRepo.findActiveForPatient(PATIENT)).thenReturn(List.of());
            ConsentDecisionResult r = consentService.evaluate(PATIENT, ACTOR, "Observation", FhirOperation.READ, "GET");
            assertThat(r.isPermitted()).isFalse();
            assertThat(r.getReason()).contains("No active consent");
        }

        @Test @DisplayName("falls back to patient-level consent when no actor-specific found")
        void permit_patientLevelFallback() {
            ConsentRecord patientLevel = permit(List.of("Observation"), "rs");
            patientLevel.setActorReference(null);
            when(consentRepo.findActiveForPatientAndActor(PATIENT, ACTOR)).thenReturn(List.of());
            when(consentRepo.findActiveForPatient(PATIENT)).thenReturn(List.of(patientLevel));
            assertThat(consentService.evaluate(PATIENT, ACTOR, "Observation", FhirOperation.READ, "GET")
                .isPermitted()).isTrue();
        }
    }

    // ── Audit ─────────────────────────────────────────────────────────────

    @Nested @DisplayName("Audit always fires")
    class AuditAlwaysFires {

        @Test @DisplayName("audit fires on permit")
        void audit_onPermit() {
            when(consentRepo.findActiveForPatientAndActor(PATIENT, ACTOR))
                .thenReturn(List.of(permit(List.of("Observation"), "rs")));
            consentService.evaluate(PATIENT, ACTOR, "Observation", FhirOperation.READ, "GET");
            verify(auditService).recordDecision(
                eq(PATIENT), eq(ACTOR), eq("Observation"), eq("GET"),
                any(), any(ConsentDecisionResult.class));
        }

        @Test @DisplayName("audit fires on deny")
        void audit_onDeny() {
            when(consentRepo.findActiveForPatientAndActor(PATIENT, ACTOR)).thenReturn(List.of());
            when(consentRepo.findActiveForPatient(PATIENT)).thenReturn(List.of());
            consentService.evaluate(PATIENT, ACTOR, "Observation", FhirOperation.READ, "GET");
            verify(auditService).recordDecision(any(), any(), any(), any(), any());
        }
    }

    // ── CRUD ──────────────────────────────────────────────────────────────

    @Nested @DisplayName("CRUD operations")
    class Crud {

        @Test @DisplayName("create derives permittedOperations from scopeValues")
        void create_derivesOps() {
            CreateConsentRequest req = new CreateConsentRequest(
                PATIENT, ACTOR, "permit",
                List.of("Observation"),
                List.of("patient/Observation.rs"),
                LocalDate.now(), LocalDate.now().plusYears(1),
                null, "GDPR Art.9", null, "test"
            );
            when(consentRepo.save(any())).thenReturn(permit(List.of("Observation"), "rs"));
            consentService.create(req);
            verify(consentRepo).save(any());
            verify(fhirSync).syncToFhir(any());
            verify(auditService).recordCreate(any(), any());
        }

        @Test @DisplayName("revoke sets status to inactive")
        void revoke_setsInactive() {
            ConsentRecord active = permit(List.of("Observation"), "rs");
            when(consentRepo.findById(1L)).thenReturn(java.util.Optional.of(active));
            when(consentRepo.save(any())).thenReturn(active);
            consentService.revoke(1L, "Patient requested");
            assertThat(active.getStatus()).isEqualTo(ConsentStatus.inactive);
            verify(fhirSync).syncToFhir(active);
            verify(auditService).recordRevocation(eq(active), anyString());
        }
    }
    // ── user/ context evaluation (Fix 2 / SMART-2) ───────────────────────

    @Nested @DisplayName("user/ context consent (SMART-2 / Cerner fix)")
    class UserContextConsent {

        /**
         * Core scenario: a Cerner clinician has a user/Observation.rs consent.
         * The consent record has patientId=null and scopeContext="user".
         * Steps 1 and 2 of evaluate() find nothing (patient-scoped queries
         * can't match null patientId). Step 3 must find the actor-level record.
         */
        @Test @DisplayName("step 3 finds user/ record when steps 1 and 2 return empty")
        void evaluate_step3_findsUserContextRecord() {
            ConsentRecord userRecord = permit(List.of("Observation"), "rs");
            userRecord.setPatientId(null);        // user/ context — no patient binding
            userRecord.setScopeContext("user");

            // Steps 1 and 2 return nothing
            when(consentRepo.findActiveForPatientAndActor(PATIENT, ACTOR))
                .thenReturn(List.of());
            when(consentRepo.findActiveForPatient(PATIENT))
                .thenReturn(List.of());
            // Step 3 returns the actor-level record
            when(consentRepo.findActiveUserContextForActor(ACTOR))
                .thenReturn(List.of(userRecord));

            ConsentDecisionResult result = consentService.evaluate(
                PATIENT, ACTOR, "Observation", FhirOperation.READ, "GET", "TREATMENT");

            assertThat(result.isPermitted()).isTrue();
        }

        @Test @DisplayName("user/ record respects operation restriction ('rs' denies CREATE)")
        void userContext_operationRestricted() {
            ConsentRecord userRecord = permit(List.of("Observation"), "rs");
            userRecord.setPatientId(null);
            userRecord.setScopeContext("user");

            when(consentRepo.findActiveForPatientAndActor(PATIENT, ACTOR)).thenReturn(List.of());
            when(consentRepo.findActiveForPatient(PATIENT)).thenReturn(List.of());
            when(consentRepo.findActiveUserContextForActor(ACTOR)).thenReturn(List.of(userRecord));

            ConsentDecisionResult result = consentService.evaluate(
                PATIENT, ACTOR, "Observation", FhirOperation.CREATE, "POST", "TREATMENT");

            assertThat(result.isPermitted()).isFalse();
        }

        @Test @DisplayName("user/ record respects resource restriction (Observation≠Condition)")
        void userContext_resourceRestricted() {
            ConsentRecord userRecord = permit(List.of("Observation"), "rs");
            userRecord.setPatientId(null);
            userRecord.setScopeContext("user");

            when(consentRepo.findActiveForPatientAndActor(PATIENT, ACTOR)).thenReturn(List.of());
            when(consentRepo.findActiveForPatient(PATIENT)).thenReturn(List.of());
            when(consentRepo.findActiveUserContextForActor(ACTOR)).thenReturn(List.of(userRecord));

            ConsentDecisionResult result = consentService.evaluate(
                PATIENT, ACTOR, "Condition", FhirOperation.READ, "GET", "TREATMENT");

            assertThat(result.isPermitted()).isFalse();
        }

        @Test @DisplayName("patient/ record in step 1 takes priority over user/ record in step 3")
        void patientContext_takesPriorityOverUserContext() {
            ConsentRecord patientRecord = deny(List.of("Observation"), "rs"); // explicit deny
            ConsentRecord userRecord    = permit(List.of("Observation"), "rs"); // permit
            userRecord.setPatientId(null);
            userRecord.setScopeContext("user");

            // Step 1 returns the patient-specific deny record
            when(consentRepo.findActiveForPatientAndActor(PATIENT, ACTOR))
                .thenReturn(List.of(patientRecord));
            // Step 3 should not be reached
            when(consentRepo.findActiveUserContextForActor(ACTOR)).thenReturn(List.of(userRecord));

            ConsentDecisionResult result = consentService.evaluate(
                PATIENT, ACTOR, "Observation", FhirOperation.READ, "GET", "TREATMENT");

            // Patient-specific deny wins — step 3 never runs
            assertThat(result.isPermitted()).isFalse();
            verify(consentRepo, never()).findActiveUserContextForActor(any());
            verify(consentRepo, never()).findActiveSystemContextForActor(any());
        }

        @Test @DisplayName("step 3 is skipped for UNKNOWN actor sentinel")
        void step3_skippedForUnknownActor() {
            when(consentRepo.findActiveForPatientAndActor(PATIENT, "UNKNOWN")).thenReturn(List.of());
            when(consentRepo.findActiveForPatient(PATIENT)).thenReturn(List.of());

            consentService.evaluate(PATIENT, "UNKNOWN", "Observation",
                FhirOperation.READ, "GET", "TREATMENT");

            verify(consentRepo, never()).findActiveUserContextForActor(any());
            verify(consentRepo, never()).findActiveSystemContextForActor(any());
        }

        @Test @DisplayName("user/ record with expired period is not matched")
        void userContext_expiredPeriod_notMatched() {
            ConsentRecord expired = permit(List.of("Observation"), "rs");
            expired.setPatientId(null);
            expired.setScopeContext("user");
            expired.setPeriodEnd(java.time.LocalDate.now().minusDays(1)); // yesterday

            when(consentRepo.findActiveForPatientAndActor(PATIENT, ACTOR)).thenReturn(List.of());
            when(consentRepo.findActiveForPatient(PATIENT)).thenReturn(List.of());
            when(consentRepo.findActiveUserContextForActor(ACTOR)).thenReturn(List.of(expired));

            ConsentDecisionResult result = consentService.evaluate(
                PATIENT, ACTOR, "Observation", FhirOperation.READ, "GET", "TREATMENT");

            assertThat(result.isPermitted()).isFalse();
        }
    }

    // ── Additional coverage (open-source audit) ──────────────────────────

    @Nested @DisplayName("Period validity — isEffective() edge cases")
    class PeriodValidity {

        @Test @DisplayName("denies when consent period has expired (periodEnd = yesterday)")
        void denies_expiredPeriod() {
            ConsentRecord expired = permit(List.of("Observation"), "rs");
            expired.setPeriodEnd(java.time.LocalDate.now().minusDays(1));

            when(consentRepo.findActiveForPatientAndActor(PATIENT, ACTOR))
                .thenReturn(List.of(expired));
            when(consentRepo.findActiveForPatient(PATIENT)).thenReturn(List.of());
            when(consentRepo.findActiveUserContextForActor(ACTOR)).thenReturn(List.of());

            ConsentDecisionResult result = consentService.evaluate(
                PATIENT, ACTOR, "Observation", FhirOperation.READ, "GET", "TREATMENT");

            assertThat(result.isPermitted()).isFalse();
        }

        @Test @DisplayName("denies when consent period has not started yet (periodStart = tomorrow)")
        void denies_futureStart() {
            ConsentRecord future = permit(List.of("Observation"), "rs");
            future.setPeriodStart(java.time.LocalDate.now().plusDays(1));

            when(consentRepo.findActiveForPatientAndActor(PATIENT, ACTOR))
                .thenReturn(List.of(future));
            when(consentRepo.findActiveForPatient(PATIENT)).thenReturn(List.of());
            when(consentRepo.findActiveUserContextForActor(ACTOR)).thenReturn(List.of());

            ConsentDecisionResult result = consentService.evaluate(
                PATIENT, ACTOR, "Observation", FhirOperation.READ, "GET", "TREATMENT");

            assertThat(result.isPermitted()).isFalse();
        }

        @Test @DisplayName("permits when periodEnd is today (inclusive upper bound)")
        void permits_endsToday() {
            ConsentRecord record = permit(List.of("Observation"), "rs");
            record.setPeriodEnd(java.time.LocalDate.now());

            when(consentRepo.findActiveForPatientAndActor(PATIENT, ACTOR))
                .thenReturn(List.of(record));

            ConsentDecisionResult result = consentService.evaluate(
                PATIENT, ACTOR, "Observation", FhirOperation.READ, "GET", "TREATMENT");

            assertThat(result.isPermitted()).isTrue();
        }
    }

    @Nested @DisplayName("FhirOperation.OTHER — unknown operations are allowed")
    class UnknownOperation {

        @Test @DisplayName("permits FhirOperation.OTHER even when permittedOperations is 'rs'")
        void permits_otherOperation() {
            // FhirOperation.OTHER maps to letter '\0' in toOperationLetter()
            // coversOperation returns true because '\0' indexOf in any string is -1 → false
            // BUT the check is: required == 0 || ... so required=0 short-circuits to true
            // This is intentional: unknown operations are not denied by default
            ConsentRecord record = permit(List.of("Observation"), "rs");

            when(consentRepo.findActiveForPatientAndActor(PATIENT, ACTOR))
                .thenReturn(List.of(record));

            ConsentDecisionResult result = consentService.evaluate(
                PATIENT, ACTOR, "Observation", FhirOperation.OTHER, "GET", "TREATMENT");

            assertThat(result.isPermitted()).isTrue();
        }
    }


    // ── OBS-6: setScopeContext validation ─────────────────────────────────

    @Nested
    class ScopeContextValidationTest {

        @Test
        void setScopeContext_validValues_accepted() {
            com.ajfhir.consent.model.ConsentRecord r = new com.ajfhir.consent.model.ConsentRecord();
            assertThatCode(() -> r.setScopeContext("patient")).doesNotThrowAnyException();
            assertThatCode(() -> r.setScopeContext("user")).doesNotThrowAnyException();
            assertThatCode(() -> r.setScopeContext("system")).doesNotThrowAnyException();
        }

        @Test
        void setScopeContext_null_defaultsToPatient() {
            com.ajfhir.consent.model.ConsentRecord r = new com.ajfhir.consent.model.ConsentRecord();
            r.setScopeContext(null);
            assertThat(r.getScopeContext()).isEqualTo("patient");
        }

        @Test
        void setScopeContext_invalidValue_throwsIllegalArgument() {
            com.ajfhir.consent.model.ConsentRecord r = new com.ajfhir.consent.model.ConsentRecord();
            assertThatThrownBy(() -> r.setScopeContext("invalid"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("scopeContext must be")
                .hasMessageContaining("invalid");
        }

        @Test
        void setScopeContext_emptyString_throwsIllegalArgument() {
            com.ajfhir.consent.model.ConsentRecord r = new com.ajfhir.consent.model.ConsentRecord();
            // Empty string is not a valid scope context — null gives "patient", "" gives error
            assertThatThrownBy(() -> r.setScopeContext(""))
                .isInstanceOf(IllegalArgumentException.class);
        }
    }

}