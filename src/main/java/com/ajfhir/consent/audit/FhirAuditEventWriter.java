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
package com.ajfhir.consent.audit;

import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.client.interceptor.BearerTokenAuthInterceptor;
import com.ajfhir.consent.config.ConsentManagerProperties;
import com.ajfhir.consent.model.ConsentAuditEvent;
import com.ajfhir.consent.repository.ConsentAuditEventRepository;
import org.hl7.fhir.r4.model.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Date;

/**
 * BUG-R1 FIX — Extracted from {@link ConsentAuditService}.
 *
 * <p>{@code @Transactional} on a {@code private} method is a Spring AOP no-op:
 * the proxy only intercepts public method calls made through the bean boundary.
 * The previous implementation had {@code @Transactional private writeFhirAuditEvent}
 * inside {@link ConsentAuditService}, so the {@code auditRepo.save(event)} that
 * writes the {@code fhir_audit_event_id} back after the FHIR HTTP call had no
 * transaction — leaving audit rows with a null FHIR ID on any exception or
 * connection interruption.
 *
 * <p>Extracting to this {@code @Service} bean means the {@code @Transactional}
 * annotation is applied via Spring's proxy when {@link ConsentAuditService}
 * calls {@link #writeFhirAuditEvent(ConsentAuditEvent, String, String)}.
 */
@Service
public class FhirAuditEventWriter {

    private static final Logger log = LoggerFactory.getLogger(FhirAuditEventWriter.class);

    // IHE ATNA / DICOM audit code systems
    private static final String DICOM_SYSTEM        = "http://dicom.nema.org/resources/ontology/DCM";
    private static final String AUDIT_ENTITY_TYPE   = "http://terminology.hl7.org/CodeSystem/audit-entity-type";
    private static final String AUDIT_SOURCE_SYSTEM = "http://terminology.hl7.org/CodeSystem/security-source-type";
    private static final String OBJECT_ROLE_SYSTEM  = "http://terminology.hl7.org/CodeSystem/object-role";

    private final ConsentAuditEventRepository auditRepo;
    private final ConsentManagerProperties     props;

    /**
     * OBS-5 / ISSUE-3 FIX: Singleton HAPI client — see ConsentFhirSyncService for rationale.
     * IGenericClient is thread-safe; safe to share across @Async audit threads.
     */
    private final IGenericClient               fhirClient;

    public FhirAuditEventWriter(ConsentAuditEventRepository auditRepo,
                                 FhirContext fhirCtx,
                                 ConsentManagerProperties props) {
        this.auditRepo  = auditRepo;
        this.props      = props;
        this.fhirClient = buildSingletonClient(fhirCtx, props);
    }

    private static IGenericClient buildSingletonClient(FhirContext ctx,
                                                        ConsentManagerProperties props) {
        IGenericClient client = ctx.newRestfulGenericClient(props.getFhirBaseUrl());
        if (props.getFhirServiceToken() != null && !props.getFhirServiceToken().isBlank()) {
            client.registerInterceptor(
                new ca.uhn.fhir.rest.client.interceptor.BearerTokenAuthInterceptor(
                    props.getFhirServiceToken()));
        }
        return client;
    }

    /**
     * Writes a FHIR {@link AuditEvent} resource to HAPI FHIR and stores the
     * returned logical ID back on the local {@link ConsentAuditEvent} row.
     *
     * <p>Both the FHIR HTTP call and the subsequent {@code auditRepo.save()} run
     * inside the same Spring-managed transaction so the FK write is atomic.
     * Non-fatal: if the FHIR write fails, the local audit row is preserved;
     * only the {@code fhir_audit_event_id} column remains null.
     *
     * @param event          the already-persisted local audit row to update
     * @param patientId      FHIR Patient reference for the AuditEvent entity
     * @param agentReference actor reference for the AuditEvent agent
     */
    @Transactional
    public void writeFhirAuditEvent(ConsentAuditEvent event,
                                     String patientId,
                                     String agentReference) {
        // QUALITY-1 FIX: explicit null guard rather than relying on the catch block.
        // buildFhirAuditEvent() calls event.getAction() etc. — NPE on null event
        // was silently swallowed by the outer catch. Explicit guard is clearer.
        if (event == null) {
            log.warn("writeFhirAuditEvent called with null event — skipping FHIR write");
            return;
        }
        try {
            AuditEvent fhirEvent = buildFhirAuditEvent(event, patientId, agentReference);
            IGenericClient client = fhirClient;  // singleton — OBS-5 fix

            var outcome = client.create().resource(fhirEvent).execute();
            String fhirId = outcome.getId().getIdPart();
            event.setFhirAuditEventId(fhirId);
            auditRepo.save(event);

            log.debug("FHIR AuditEvent written — fhirId={}", fhirId);
        } catch (Exception ex) {
            log.warn("Failed to write FHIR AuditEvent: {}", ex.getMessage());
            // Non-fatal — local audit table is always written first
        }
    }

    // ── FHIR AuditEvent builder ────────────────────────────────────────────

    private AuditEvent buildFhirAuditEvent(ConsentAuditEvent event,
                                            String patientId,
                                            String agentReference) {
        AuditEvent ae = new AuditEvent();

        // type — DICOM 110110 (Patient Record)
        ae.setType(new Coding()
            .setSystem(DICOM_SYSTEM)
            .setCode("110110")
            .setDisplay("Patient Record"));

        // subtype — operation
        ae.addSubtype(new Coding()
            .setSystem(DICOM_SYSTEM)
            .setCode(mapActionToSubtype(event.getAction()))
            .setDisplay(event.getEventType()));

        // action
        ae.setAction(AuditEvent.AuditEventAction.fromCode(event.getAction()));

        // outcome
        ae.setOutcome(AuditEvent.AuditEventOutcome.fromCode(event.getOutcome()));
        if (event.getOutcomeDesc() != null) {
            ae.setOutcomeDesc(event.getOutcomeDesc());
        }

        // recorded
        ae.setRecorded(new Date());

        // agent — requesting system
        AuditEvent.AuditEventAgentComponent agent = new AuditEvent.AuditEventAgentComponent();
        if (agentReference != null) {
            agent.setWho(new Reference(agentReference));
        }
        agent.setRequestor(true);

        // SEC-W2 FIX: IHE ATNA BALP requires network access point (source IP)
        // in AuditEvent.agent.network for full compliance.
        // Without this, compliance review tools cannot correlate audit events
        // with network logs — defeating the purpose of the audit trail.
        if (event.getSourceIp() != null && !event.getSourceIp().isBlank()) {
            AuditEvent.AuditEventAgentNetworkComponent network =
                new AuditEvent.AuditEventAgentNetworkComponent();
            network.setAddress(event.getSourceIp());
            // type 2 = IP Address (AuditEventAgentNetworkType enum)
            network.setType(AuditEvent.AuditEventAgentNetworkType._2);
            agent.setNetwork(network);
        }

        ae.addAgent(agent);

        // purposeOfUse — IHE ATNA BALP requires purpose on every AuditEvent
        // AUDIT-2 FIX: previously purposeOfUse was stored in the local ConsentAuditEvent
        // table but never mapped to the outbound FHIR AuditEvent resource.
        // IHE BALP §3.20.4 mandates AuditEvent.purposeOfEvent (DICOM 110141).
        if (event.getPurposeOfUse() != null && !event.getPurposeOfUse().isBlank()) {
            ae.addPurposeOfEvent(new CodeableConcept()
                .addCoding(new Coding()
                    .setSystem("http://terminology.hl7.org/CodeSystem/v3-ActReason")
                    .setCode(event.getPurposeOfUse())
                    .setDisplay(event.getPurposeOfUse())));
        }

        // source — this service
        AuditEvent.AuditEventSourceComponent source =
            new AuditEvent.AuditEventSourceComponent();
        source.setObserver(new Reference().setDisplay("AJ FHIR Consent Manager"));
        source.addType(new Coding()
            .setSystem(AUDIT_SOURCE_SYSTEM)
            .setCode("4")
            .setDisplay("Application Server Process"));
        ae.setSource(source);

        // entity — patient (IHE ATNA BALP FIX: patient goes in entity, not as an agent)
        // FHIR-4 FIX: Per IHE ATNA Basic Audit Log Patterns, the patient must be
        // modelled as an AuditEvent.entity (type=Person, role=Patient), not as an
        // additional agent. Adding the patient as agent[1] fails BALP validation.
        if (patientId != null) {
            AuditEvent.AuditEventEntityComponent patientEntity =
                new AuditEvent.AuditEventEntityComponent();
            patientEntity.setWhat(new Reference(patientId));
            patientEntity.setType(new Coding()
                .setSystem(AUDIT_ENTITY_TYPE)
                .setCode("1")
                .setDisplay("Person"));
            patientEntity.setRole(new Coding()
                .setSystem(OBJECT_ROLE_SYSTEM)
                .setCode("1")
                .setDisplay("Patient"));
            ae.addEntity(patientEntity);
        }

        // entity — the consent resource itself
        if (event.getConsentRecordId() != null) {
            AuditEvent.AuditEventEntityComponent entity =
                new AuditEvent.AuditEventEntityComponent();
            entity.setWhat(new Reference()
                .setDisplay("ConsentRecord/" + event.getConsentRecordId()));
            entity.setType(new Coding()
                .setSystem(AUDIT_ENTITY_TYPE)
                .setCode("2")
                .setDisplay("System Object"));
            ae.addEntity(entity);
        }

        return ae;
    }

    private String mapActionToSubtype(String action) {
        return switch (action) {
            case "C" -> "110153"; // DICOM: Application Activity - Create
            case "R" -> "110112"; // Query
            case "U" -> "110154"; // Application Activity - Modify
            case "D" -> "110155"; // Application Activity - Delete
            case "E" -> "110113"; // Security Alert (for decisions)
            default  -> "110100";
        };
    }

    // buildClient() removed — OBS-5 fix: use fhirClient singleton field
}
