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
package com.ajfhir.consent.model;

import jakarta.persistence.*;
import org.hibernate.annotations.CreationTimestamp;

import java.time.Instant;

/**
 * T1 — IHE ATNA-aligned audit event entity.
 *
 * <p>Every consent decision (permit or deny), every consent creation/update/revocation,
 * and every OAuth2 consent screen interaction writes one row here.
 * The {@link com.ajfhir.consent.audit.ConsentAuditService} writes these asynchronously
 * so the request path is never blocked.
 *
 * <p>Maps to FHIR R4 AuditEvent resource — queryable via GET /fhir/AuditEvent.
 */
@Entity
@Table(
    name = "consent_audit_event",
    indexes = {
        @Index(name = "idx_audit_patient",  columnList = "patient_id"),
        @Index(name = "idx_audit_action",   columnList = "action"),
        @Index(name = "idx_audit_recorded", columnList = "recorded_at"),
        @Index(name = "idx_audit_outcome",  columnList = "outcome"),
    }
)
public class ConsentAuditEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** IHE ATNA / FHIR AuditEvent.type — e.g. "consent-decision", "consent-create". */
    @Column(name = "event_type", nullable = false, length = 64)
    private String eventType;

    /**
     * FHIR AuditEvent.action:
     * C=Create, R=Read, U=Update, D=Delete, E=Execute (for consent decisions).
     */
    @Column(name = "action", nullable = false, length = 1)
    private String action;

    /**
     * FHIR AuditEvent.outcome: 0=success, 4=minor failure, 8=serious failure, 12=major failure.
     * BUG-R2 FIX: length was 1 — "12" (major failure, two characters) was silently truncated
     * and would cause Hibernate ddl-auto:validate to reject the schema on startup.
     * DB schema declares VARCHAR(2); JPA annotation now matches.
     */
    @Column(name = "outcome", nullable = false, length = 2)
    private String outcome = "0";

    /** Human-readable outcome description. */
    @Column(name = "outcome_desc", length = 512)
    private String outcomeDesc;

    // ── Who ────────────────────────────────────────────────────────────────

    /** The patient whose data/consent was involved. */
    @Column(name = "patient_id", length = 128)
    private String patientId;

    /** The practitioner or system acting — maps to AuditEvent.agent. */
    @Column(name = "agent_id", length = 128)
    private String agentId;

    /** The SMART client application. */
    @Column(name = "client_id", length = 128)
    private String clientId;

    // ── What ───────────────────────────────────────────────────────────────

    /** FHIR resource type being accessed at time of consent decision. */
    @Column(name = "resource_type", length = 64)
    private String resourceType;

    /** HTTP method — GET, POST, PUT, PATCH, DELETE. */
    @Column(name = "http_method", length = 10)
    private String httpMethod;

    /** The consent decision: permit or deny. */
    @Column(name = "consent_decision", length = 10)
    private String consentDecision;

    /** Reference to the ConsentRecord that drove this decision. */
    @Column(name = "consent_record_id")
    private Long consentRecordId;

    /** FHIR logical ID of the AuditEvent once written to HAPI FHIR. */
    @Column(name = "fhir_audit_event_id", length = 128)
    private String fhirAuditEventId;

    // ── Regulatory tags ────────────────────────────────────────────────────

    /** IHE ATNA purpose-of-use code, e.g. "TREATMENT", "PAYMENT", "RESEARCH". */
    @Column(name = "purpose_of_use", length = 32)
    private String purposeOfUse;

    // ── Timestamp ──────────────────────────────────────────────────────────

    @CreationTimestamp
    @Column(name = "recorded_at", updatable = false)
    private Instant recordedAt;

    /** Source IP address of the request for ATNA network audit. */
    @Column(name = "source_ip", length = 45)
    private String sourceIp;

    // ── Builder ────────────────────────────────────────────────────────────

    public static Builder builder() { return new Builder(); }

    public static class Builder {
        private final ConsentAuditEvent e = new ConsentAuditEvent();

        public Builder eventType(String v)       { e.eventType = v;       return this; }
        public Builder action(String v)          { e.action = v;          return this; }
        public Builder outcome(String v)         { e.outcome = v;         return this; }
        public Builder outcomeDesc(String v)     { e.outcomeDesc = v;     return this; }
        public Builder patientId(String v)       { e.patientId = v;       return this; }
        public Builder agentId(String v)         { e.agentId = v;         return this; }
        public Builder clientId(String v)        { e.clientId = v;        return this; }
        public Builder resourceType(String v)    { e.resourceType = v;    return this; }
        public Builder httpMethod(String v)      { e.httpMethod = v;      return this; }
        public Builder consentDecision(String v) { e.consentDecision = v; return this; }
        public Builder consentRecordId(Long v)   { e.consentRecordId = v; return this; }
        public Builder purposeOfUse(String v)    { e.purposeOfUse = v;    return this; }
        public Builder sourceIp(String v)        { e.sourceIp = v;        return this; }
        public ConsentAuditEvent build()         { return e; }
    }

    // ── Getters ────────────────────────────────────────────────────────────

    public Long    getId()                { return id; }
    public String  getEventType()         { return eventType; }
    public String  getAction()            { return action; }
    public String  getOutcome()           { return outcome; }
    public String  getOutcomeDesc()       { return outcomeDesc; }
    public String  getPatientId()         { return patientId; }
    public String  getAgentId()           { return agentId; }
    public String  getClientId()          { return clientId; }
    public String  getResourceType()      { return resourceType; }
    public String  getHttpMethod()        { return httpMethod; }
    public String  getConsentDecision()   { return consentDecision; }
    public Long    getConsentRecordId()   { return consentRecordId; }
    public String  getFhirAuditEventId()  { return fhirAuditEventId; }
    public void    setFhirAuditEventId(String v) { fhirAuditEventId = v; }
    public String  getPurposeOfUse()      { return purposeOfUse; }
    public Instant getRecordedAt()        { return recordedAt; }
    public String  getSourceIp()          { return sourceIp; }
}
