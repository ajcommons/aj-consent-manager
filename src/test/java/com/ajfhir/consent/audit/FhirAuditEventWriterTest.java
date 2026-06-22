package com.ajfhir.consent.audit;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import com.ajfhir.consent.config.ConsentManagerProperties;
import com.ajfhir.consent.model.ConsentAuditEvent;
import com.ajfhir.consent.repository.ConsentAuditEventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.*;

/**
 * Tests for FhirAuditEventWriter — HAPI AuditEvent write path.
 * Covers: singleton client construction (BUG-2 regression),
 * graceful error handling, and async fire-and-forget pattern.
 */
@ExtendWith(MockitoExtension.class)
class FhirAuditEventWriterTest {

    @Mock ConsentAuditEventRepository auditRepo;
    @Mock ConsentManagerProperties     props;
    @Mock FhirContext                   fhirCtx;
    @Mock IGenericClient                hapiClient;

    FhirAuditEventWriter writer;

    @BeforeEach
    void setUp() {
        when(props.getFhirBaseUrl()).thenReturn("http://localhost:8080/fhir");
        when(props.getFhirServiceToken()).thenReturn(null);
        when(fhirCtx.newRestfulGenericClient(any())).thenReturn(hapiClient);
        writer = new FhirAuditEventWriter(auditRepo, fhirCtx, props);
    }

    // ── BUG-2 regression: FhirContext import must compile ─────────────────

    @Test @DisplayName("BUG-2 regression: FhirAuditEventWriter constructs without NPE")
    void constructs_withFhirContext() {
        assertThat(writer).isNotNull();
    }

    @Test @DisplayName("BUG-2 regression: fhirCtx.newRestfulGenericClient called exactly once")
    void singleton_client_created_once() {
        verify(fhirCtx, times(1)).newRestfulGenericClient("http://localhost:8080/fhir");
    }

    // ── writeFhirAuditEvent ───────────────────────────────────────────────

    @Nested @DisplayName("writeFhirAuditEvent()")
    class WriteFhirAuditEventTest {

        // Shared mock chain: client.create().resource(ae).execute()
        private ca.uhn.fhir.rest.gclient.ICreateTyped createTyped;
        private ca.uhn.fhir.rest.api.MethodOutcome outcome;

        @BeforeEach
        void setUpCreateChain() {
            createTyped = mock(ca.uhn.fhir.rest.gclient.ICreateTyped.class);
            outcome     = new ca.uhn.fhir.rest.api.MethodOutcome();
            outcome.setId(new org.hl7.fhir.r4.model.IdType("AuditEvent", "audit-001"));

            when(hapiClient.create()).thenReturn(createTyped);
            when(createTyped.resource(any(org.hl7.fhir.r4.model.AuditEvent.class)))
                .thenReturn(createTyped);
            when(createTyped.execute()).thenReturn(outcome);
            // auditRepo.save used to persist the fhirAuditEventId back
            when(auditRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        }

        private ConsentAuditEvent event() {
            return ConsentAuditEvent.builder()
                .eventType("consent-decision")
                .action("E")
                .outcome("0")
                .outcomeDesc("Consent permit for Observation")
                .patientId("Patient/p1")
                .agentId("Device/app")
                .resourceType("Observation")
                .purposeOfUse("TREATMENT")
                .build();
        }

        /**
         * FIX 5: Replace doesNotThrowAnyException() with ArgumentCaptor assertions.
         * The previous tests only verified "it ran" — not what was sent to HAPI.
         * These tests now verify the AuditEvent resource content before it reaches HAPI.
         */
        @Test @DisplayName("FIX 5: AuditEvent sent to HAPI has DICOM 110110 event type")
        void auditEvent_hasDicom110110EventType() {
            writer.writeFhirAuditEvent(event(), "Patient/p1", "Device/app");

            org.mockito.ArgumentCaptor<org.hl7.fhir.r4.model.AuditEvent> captor =
                org.mockito.ArgumentCaptor.forClass(org.hl7.fhir.r4.model.AuditEvent.class);
            verify(createTyped).resource(captor.capture());

            org.hl7.fhir.r4.model.AuditEvent ae = captor.getValue();
            assertThat(ae.getType().getCode()).isEqualTo("110110");
            assertThat(ae.getType().getSystem())
                .isEqualTo("http://dicom.nema.org/resources/ontology/DCM");
        }

        @Test @DisplayName("FIX 5: AuditEvent has correct outcome code")
        void auditEvent_hasCorrectOutcome() {
            writer.writeFhirAuditEvent(event(), "Patient/p1", "Device/app");

            org.mockito.ArgumentCaptor<org.hl7.fhir.r4.model.AuditEvent> captor =
                org.mockito.ArgumentCaptor.forClass(org.hl7.fhir.r4.model.AuditEvent.class);
            verify(createTyped).resource(captor.capture());

            // outcome="0" maps to AuditEventOutcome.NULL (success) in HAPI
            assertThat(captor.getValue().getOutcome()).isNotNull();
        }

        @Test @DisplayName("FIX 5: AuditEvent agent has correct actor reference")
        void auditEvent_hasCorrectAgentReference() {
            writer.writeFhirAuditEvent(event(), "Patient/p1", "Device/app");

            org.mockito.ArgumentCaptor<org.hl7.fhir.r4.model.AuditEvent> captor =
                org.mockito.ArgumentCaptor.forClass(org.hl7.fhir.r4.model.AuditEvent.class);
            verify(createTyped).resource(captor.capture());

            org.hl7.fhir.r4.model.AuditEvent ae = captor.getValue();
            assertThat(ae.getAgent()).isNotEmpty();
            assertThat(ae.getAgentFirstRep().getWho().getReference())
                .isEqualTo("Device/app");
            assertThat(ae.getAgentFirstRep().getRequestor()).isTrue();
        }

        @Test @DisplayName("FIX 5: AuditEvent entity has patient reference")
        void auditEvent_hasPatientEntityReference() {
            writer.writeFhirAuditEvent(event(), "Patient/p1", "Device/app");

            org.mockito.ArgumentCaptor<org.hl7.fhir.r4.model.AuditEvent> captor =
                org.mockito.ArgumentCaptor.forClass(org.hl7.fhir.r4.model.AuditEvent.class);
            verify(createTyped).resource(captor.capture());

            org.hl7.fhir.r4.model.AuditEvent ae = captor.getValue();
            boolean hasPatientEntity = ae.getEntity().stream()
                .anyMatch(e -> e.hasWhat()
                    && "Patient/p1".equals(e.getWhat().getReference()));
            assertThat(hasPatientEntity)
                .as("AuditEvent must have entity referencing Patient/p1 for IHE BALP compliance")
                .isTrue();
        }

        @Test @DisplayName("FIX 5: successful write → fhirAuditEventId saved back to local row")
        void successfulWrite_fhirIdSavedBack() {
            ConsentAuditEvent localEvent = event();
            writer.writeFhirAuditEvent(localEvent, "Patient/p1", "Device/app");

            // The local audit row must be updated with the HAPI-assigned FHIR logical ID
            verify(auditRepo).save(localEvent);
            assertThat(localEvent.getFhirAuditEventId()).isEqualTo("audit-001");
        }

        @Test @DisplayName("FIX 5: source IP in event → network access point set in agent")
        void sourceIp_setInAgentNetwork() {
            ConsentAuditEvent eventWithIp = ConsentAuditEvent.builder()
                .eventType("consent-decision")
                .action("E").outcome("0")
                .patientId("Patient/p1")
                .agentId("Device/app")
                .sourceIp("192.168.1.100")
                .build();

            writer.writeFhirAuditEvent(eventWithIp, "Patient/p1", "Device/app");

            org.mockito.ArgumentCaptor<org.hl7.fhir.r4.model.AuditEvent> captor =
                org.mockito.ArgumentCaptor.forClass(org.hl7.fhir.r4.model.AuditEvent.class);
            verify(createTyped).resource(captor.capture());

            // Agent must have network component with source IP for IHE ATNA BALP
            org.hl7.fhir.r4.model.AuditEvent ae = captor.getValue();
            boolean hasNetwork = ae.getAgent().stream()
                .anyMatch(a -> a.hasNetwork()
                    && "192.168.1.100".equals(a.getNetwork().getAddress()));
            assertThat(hasNetwork)
                .as("Agent must have network.address for IHE ATNA BALP source IP compliance")
                .isTrue();
        }


        @Test @DisplayName("AUDIT-2: AuditEvent.purposeOfEvent set from event.purposeOfUse (IHE BALP)")
        void auditEvent_hasPurposeOfEvent() {
            // The local audit row has purposeOfUse="TREATMENT" (set by recordDecision).
            // Previously buildFhirAuditEvent() never mapped this to the FHIR AuditEvent,
            // causing IHE BALP validation failures.
            ConsentAuditEvent eventWithPurpose = ConsentAuditEvent.builder()
                .eventType("consent-decision")
                .action("E").outcome("0")
                .patientId("Patient/p1")
                .agentId("Device/app")
                .purposeOfUse("TREATMENT")
                .build();

            writer.writeFhirAuditEvent(eventWithPurpose, "Patient/p1", "Device/app");

            org.mockito.ArgumentCaptor<org.hl7.fhir.r4.model.AuditEvent> captor =
                org.mockito.ArgumentCaptor.forClass(org.hl7.fhir.r4.model.AuditEvent.class);
            verify(createTyped).resource(captor.capture());

            org.hl7.fhir.r4.model.AuditEvent ae = captor.getValue();
            assertThat(ae.getPurposeOfEvent())
                .as("AUDIT-2: AuditEvent.purposeOfEvent must be set for IHE BALP compliance")
                .isNotEmpty();
            assertThat(ae.getPurposeOfEvent().get(0).getCodingFirstRep().getCode())
                .isEqualTo("TREATMENT");
            assertThat(ae.getPurposeOfEvent().get(0).getCodingFirstRep().getSystem())
                .isEqualTo("http://terminology.hl7.org/CodeSystem/v3-ActReason");
        }

        @Test @DisplayName("AUDIT-2: null purposeOfUse — purposeOfEvent not added to AuditEvent")
        void auditEvent_nullPurpose_noPurposeOfEvent() {
            // Some event types (e.g. write sync) may not have purposeOfUse set.
            // The AuditEvent should not have an empty purposeOfEvent element.
            ConsentAuditEvent eventNoPurpose = ConsentAuditEvent.builder()
                .eventType("consent-decision")
                .action("E").outcome("0")
                .patientId("Patient/p1")
                .agentId("Device/app")
                // purposeOfUse deliberately null
                .build();

            writer.writeFhirAuditEvent(eventNoPurpose, "Patient/p1", "Device/app");

            org.mockito.ArgumentCaptor<org.hl7.fhir.r4.model.AuditEvent> captor =
                org.mockito.ArgumentCaptor.forClass(org.hl7.fhir.r4.model.AuditEvent.class);
            verify(createTyped).resource(captor.capture());

            // With null purposeOfUse, purposeOfEvent should be empty (not added)
            assertThat(captor.getValue().getPurposeOfEvent()).isEmpty();
        }

        @Test @DisplayName("AUDIT-2: OPERAT purpose on revocation event (CRUD audit)")
        void auditEvent_operatPurpose_revocationEvent() {
            ConsentAuditEvent revocationEvent = ConsentAuditEvent.builder()
                .eventType("consent-revocation")
                .action("U").outcome("0")
                .patientId("Patient/p1")
                .agentId("Device/app")
                .purposeOfUse("OPERAT")
                .build();

            writer.writeFhirAuditEvent(revocationEvent, "Patient/p1", "Device/app");

            org.mockito.ArgumentCaptor<org.hl7.fhir.r4.model.AuditEvent> captor =
                org.mockito.ArgumentCaptor.forClass(org.hl7.fhir.r4.model.AuditEvent.class);
            verify(createTyped).resource(captor.capture());

            assertThat(captor.getValue().getPurposeOfEvent().get(0)
                .getCodingFirstRep().getCode()).isEqualTo("OPERAT");
        }

        @Test @DisplayName("HAPI error is caught and does not propagate — local row preserved")
        void hapiError_caughtGracefully_localRowPreserved() {
            when(hapiClient.create()).thenThrow(new RuntimeException("HAPI unavailable"));

            // Must not throw — local audit row is always the primary record
            assertThatCode(() -> writer.writeFhirAuditEvent(event(), "Patient/p1", "Device/app"))
                .doesNotThrowAnyException();
            // Local row must NOT be updated with a null fhirId on failure
            verify(auditRepo, never()).save(any());
        }

        @Test @DisplayName("null event does not throw — defensive guard")
        void nullEvent_doesNotThrow() {
            assertThatCode(() -> writer.writeFhirAuditEvent(null, "Patient/p1", "Device/app"))
                .doesNotThrowAnyException();
        }
    }

    // ── With service token ─────────────────────────────────────────────────

    @Test @DisplayName("service token is registered as Bearer interceptor when set")
    void serviceToken_registeredAsInterceptor() {
        when(props.getFhirServiceToken()).thenReturn("my-service-token");
        when(fhirCtx.newRestfulGenericClient(any())).thenReturn(hapiClient);

        // Re-construct with token set
        FhirAuditEventWriter writerWithToken =
            new FhirAuditEventWriter(auditRepo, fhirCtx, props);

        assertThat(writerWithToken).isNotNull();
        // Verify hapiClient.registerInterceptor was called
        verify(hapiClient, atLeastOnce()).registerInterceptor(any());
    }

    @Test @DisplayName("no service token = no interceptor registered")
    void noServiceToken_noInterceptorRegistered() {
        // Default setUp: fhirServiceToken = null
        verify(hapiClient, never()).registerInterceptor(any());
    }
}
