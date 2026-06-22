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
package com.ajfhir.consent.audit;

import com.ajfhir.consent.dto.ConsentDecisionResult;
import com.ajfhir.consent.model.ConsentAuditEvent;
import com.ajfhir.consent.model.ConsentRecord;
import com.ajfhir.consent.model.ConsentRecord.ProvisionType;
import com.ajfhir.consent.repository.ConsentAuditEventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * ConsentAuditService unit tests.
 *
 * Updated to match the refactored constructor (auditRepo + FhirAuditEventWriter)
 * and the 7-arg recordDecision signature (added sourceIp).
 *
 * FhirAuditEventWriter is mocked — its behaviour is tested separately.
 * The @Async annotation on recordDecision is bypassed in unit tests because
 * ConsentAuditService is instantiated directly (no Spring proxy).
 */
@ExtendWith(MockitoExtension.class)
class ConsentAuditServiceTest {

    @Mock ConsentAuditEventRepository auditRepo;
    @Mock FhirAuditEventWriter         fhirWriter;

    private ConsentAuditService service;

    @BeforeEach
    void setUp() {
        service = new ConsentAuditService(auditRepo, fhirWriter);
    }

    // ── recordDecision ─────────────────────────────────────────────────────

    @Test @DisplayName("recordDecision PERMIT sets outcome=0 and consentDecision=permit")
    void recordDecision_permit() {
        ConsentAuditEvent saved = new ConsentAuditEvent();
        when(auditRepo.save(any())).thenReturn(saved);

        ConsentDecisionResult result = ConsentDecisionResult.builder()
            .permitted(true).reason("test").build();
        service.recordDecision("Patient/p1", "Device/a1", "Observation",
            "GET", "TREATMENT", null, result);

        ArgumentCaptor<ConsentAuditEvent> cap = ArgumentCaptor.forClass(ConsentAuditEvent.class);
        verify(auditRepo, atLeastOnce()).save(cap.capture());

        ConsentAuditEvent first = cap.getAllValues().get(0);
        assertThat(first.getOutcome()).isEqualTo("0");
        assertThat(first.getConsentDecision()).isEqualTo("permit");
        assertThat(first.getPurposeOfUse()).isEqualTo("TREATMENT");
    }

    @Test @DisplayName("recordDecision DENY sets outcome=4 and consentDecision=deny")
    void recordDecision_deny() {
        ConsentAuditEvent saved = new ConsentAuditEvent();
        when(auditRepo.save(any())).thenReturn(saved);

        ConsentDecisionResult result = ConsentDecisionResult.builder()
            .permitted(false).reason("no consent").build();
        service.recordDecision("Patient/p1", "Device/a1", "Observation",
            "GET", "TREATMENT", null, result);

        ArgumentCaptor<ConsentAuditEvent> cap = ArgumentCaptor.forClass(ConsentAuditEvent.class);
        verify(auditRepo, atLeastOnce()).save(cap.capture());
        assertThat(cap.getAllValues().get(0).getOutcome()).isEqualTo("4");
        assertThat(cap.getAllValues().get(0).getConsentDecision()).isEqualTo("deny");
    }

    @Test @DisplayName("null purposeOfUse defaults to TREATMENT in audit record")
    void recordDecision_nullPurpose_defaultsTreatment() {
        ConsentAuditEvent saved = new ConsentAuditEvent();
        when(auditRepo.save(any())).thenReturn(saved);

        ConsentDecisionResult result = ConsentDecisionResult.builder()
            .permitted(true).build();
        service.recordDecision("Patient/p1", "Device/a1", "Observation",
            "GET", null, null, result);

        ArgumentCaptor<ConsentAuditEvent> cap = ArgumentCaptor.forClass(ConsentAuditEvent.class);
        verify(auditRepo, atLeastOnce()).save(cap.capture());
        assertThat(cap.getAllValues().get(0).getPurposeOfUse()).isEqualTo("TREATMENT");
    }

    @Test @DisplayName("sourceIp is stored in audit record when provided")
    void recordDecision_sourceIpStored() {
        ConsentAuditEvent saved = new ConsentAuditEvent();
        when(auditRepo.save(any())).thenReturn(saved);

        ConsentDecisionResult result = ConsentDecisionResult.builder().permitted(true).build();
        service.recordDecision("Patient/p1", "Device/a1", "Observation",
            "GET", "TREATMENT", "192.0.2.1", result);

        ArgumentCaptor<ConsentAuditEvent> cap = ArgumentCaptor.forClass(ConsentAuditEvent.class);
        verify(auditRepo, atLeastOnce()).save(cap.capture());
        assertThat(cap.getAllValues().get(0).getSourceIp()).isEqualTo("192.0.2.1");
    }

    @Test @DisplayName("recordCreate writes consent-create event with action=C")
    void recordCreate_writesEvent() {
        ConsentRecord record = new ConsentRecord();
        record.setPatientId("Patient/p1");
        record.setProvisionType(ProvisionType.permit);
        when(auditRepo.save(any())).thenReturn(new ConsentAuditEvent());

        service.recordCreate(record);

        ArgumentCaptor<ConsentAuditEvent> cap = ArgumentCaptor.forClass(ConsentAuditEvent.class);
        verify(auditRepo).save(cap.capture());
        assertThat(cap.getValue().getAction()).isEqualTo("C");
        assertThat(cap.getValue().getEventType()).isEqualTo("consent-create");
    }

    @Test @DisplayName("FhirAuditEventWriter is called after decision audit row is saved")
    void recordDecision_fhirWriterCalled() {
        ConsentAuditEvent saved = new ConsentAuditEvent();
        when(auditRepo.save(any())).thenReturn(saved);

        ConsentDecisionResult result = ConsentDecisionResult.builder().permitted(true).build();
        service.recordDecision("Patient/p1", "Device/a1", "Obs", "GET", "TREATMENT", null, result);

        verify(fhirWriter).writeFhirAuditEvent(eq(saved), eq("Patient/p1"), eq("Device/a1"));
    }

    // ── Finding 2: purposeOfUse set on all CRUD audit events ─────────────

    /**
     * FIX 1: These tests previously asserted the wrong thing.
     * recordCreate used assertThat(record.getProvisionType()).isNotNull() — checking
     * the INPUT record, not the OUTPUT audit event. The other two used doesNotThrowAnyException()
     * which only verifies "it ran", not that purposeOfUse="OPERAT" was actually saved.
     *
     * Fixed: ArgumentCaptor on auditRepo.save() captures the ConsentAuditEvent that
     * was built and verifies purposeOfUse="OPERAT" on the actual saved entity.
     * This is a compliance requirement — the IHE ATNA standard requires purposeOfUse
     * on all audit events; these tests now actually verify that.
     *
     * Note: @Async is bypassed in unit tests (no @SpringBootTest async context),
     * so auditRepo.save() is called synchronously and ArgumentCaptor works directly.
     */
    @Nested
    class CrudAuditPurposeOfUseTest {

        @Test
        void recordCreate_savesPurposeOfUseOperat() {
            com.ajfhir.consent.model.ConsentRecord record =
                new com.ajfhir.consent.model.ConsentRecord();
            record.setProvisionType(com.ajfhir.consent.model.ConsentRecord.ProvisionType.permit);
            when(auditRepo.save(any())).thenAnswer(i -> i.getArgument(0));

            auditService.recordCreate(record, "Device/test-app");

            ArgumentCaptor<ConsentAuditEvent> captor =
                ArgumentCaptor.forClass(ConsentAuditEvent.class);
            verify(auditRepo).save(captor.capture());
            ConsentAuditEvent saved = captor.getValue();

            // The actual compliance assertion — OPERAT must be set
            assertThat(saved.getPurposeOfUse()).isEqualTo("OPERAT");
            // Additional field correctness checks
            assertThat(saved.getEventType()).isEqualTo("consent-create");
            assertThat(saved.getAction()).isEqualTo("C");
            assertThat(saved.getOutcome()).isEqualTo("0");
        }

        @Test
        void recordUpdate_savesPurposeOfUseOperat() {
            com.ajfhir.consent.model.ConsentRecord record =
                new com.ajfhir.consent.model.ConsentRecord();
            record.setProvisionType(com.ajfhir.consent.model.ConsentRecord.ProvisionType.deny);
            when(auditRepo.save(any())).thenAnswer(i -> i.getArgument(0));

            auditService.recordUpdate(record, "Device/app");

            ArgumentCaptor<ConsentAuditEvent> captor =
                ArgumentCaptor.forClass(ConsentAuditEvent.class);
            verify(auditRepo).save(captor.capture());

            assertThat(captor.getValue().getPurposeOfUse()).isEqualTo("OPERAT");
            assertThat(captor.getValue().getEventType()).isEqualTo("consent-update");
            assertThat(captor.getValue().getAction()).isEqualTo("U");
        }

        @Test
        void recordRevocation_savesPurposeOfUseOperat() {
            com.ajfhir.consent.model.ConsentRecord record =
                new com.ajfhir.consent.model.ConsentRecord();
            when(auditRepo.save(any())).thenAnswer(i -> i.getArgument(0));

            auditService.recordRevocation(record, "Device/app", "Patient request");

            ArgumentCaptor<ConsentAuditEvent> captor =
                ArgumentCaptor.forClass(ConsentAuditEvent.class);
            verify(auditRepo).save(captor.capture());

            assertThat(captor.getValue().getPurposeOfUse()).isEqualTo("OPERAT");
            assertThat(captor.getValue().getEventType()).isEqualTo("consent-revocation");
            assertThat(captor.getValue().getOutcomeDesc()).contains("Patient request");
            // AUDIT-1 regression: consentDecision must not be null on revocation rows
            assertThat(captor.getValue().getConsentDecision())
                .as("AUDIT-1: consentDecision must be set on revocation rows — was null")
                .isNotNull()
                .isEqualTo("permit");
        }


        @Test
        @DisplayName("recordRevocation: consentDecision matches provision type (AUDIT-1 fix)")
        void recordRevocation_consentDecisionMatchesProvisionType() {
            // A deny-type consent can also be revoked (though rare)
            com.ajfhir.consent.model.ConsentRecord denyRecord =
                new com.ajfhir.consent.model.ConsentRecord();
            denyRecord.setProvisionType(com.ajfhir.consent.model.ConsentRecord.ProvisionType.deny);
            when(auditRepo.save(any())).thenAnswer(i -> i.getArgument(0));

            auditService.recordRevocation(denyRecord, "Device/app", "Reason");

            ArgumentCaptor<ConsentAuditEvent> captor =
                ArgumentCaptor.forClass(ConsentAuditEvent.class);
            verify(auditRepo).save(captor.capture());

            assertThat(captor.getValue().getConsentDecision()).isEqualTo("deny");
        }
        @Test
        void recordCreate_agentIdIsActorReference_notOrganisationId() {
            // ISSUE-2 regression: agentId must be the actor, not the managing org
            com.ajfhir.consent.model.ConsentRecord record =
                new com.ajfhir.consent.model.ConsentRecord();
            record.setProvisionType(com.ajfhir.consent.model.ConsentRecord.ProvisionType.permit);
            record.setOrganisationId("Org/hospital-a");
            when(auditRepo.save(any())).thenAnswer(i -> i.getArgument(0));

            auditService.recordCreate(record, "Device/smart-app");

            ArgumentCaptor<ConsentAuditEvent> captor =
                ArgumentCaptor.forClass(ConsentAuditEvent.class);
            verify(auditRepo).save(captor.capture());

            assertThat(captor.getValue().getAgentId()).isEqualTo("Device/smart-app");
            // organisationId preserved in clientId, not agentId
            assertThat(captor.getValue().getClientId()).isEqualTo("Org/hospital-a");
        }
    }

}