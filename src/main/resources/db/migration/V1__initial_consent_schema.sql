-- V1__initial_consent_schema.sql
-- AJ FHIR Consent Manager — Community Edition — initial schema
-- Flyway migration, PostgreSQL 15+

-- ── consent_record ────────────────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS consent_record (
    id                 BIGSERIAL       PRIMARY KEY,
    fhir_consent_id    VARCHAR(128)    UNIQUE,
    patient_id         VARCHAR(128)    NOT NULL,   -- ISSUE-1: relaxed to NULL in V2 for user/ and system/ context records
    actor_reference    VARCHAR(128),
    status             VARCHAR(20)     NOT NULL DEFAULT 'draft'
                           CHECK (status IN ('draft','proposed','active',
                                             'rejected','inactive','entered_in_error')),
    provision_type     VARCHAR(10)     NOT NULL DEFAULT 'permit'
                           CHECK (provision_type IN ('permit','deny')),
    permitted_operations VARCHAR(10)     NOT NULL DEFAULT '',
    period_start       DATE,
    period_end         DATE,
    regulatory_basis   VARCHAR(128),
    organisation_id    VARCHAR(128),
    note               VARCHAR(1024),
    version            BIGINT          NOT NULL DEFAULT 0,
    created_at         TIMESTAMPTZ     NOT NULL DEFAULT NOW(),
    updated_at         TIMESTAMPTZ     NOT NULL DEFAULT NOW()
);

-- Indexes for hot-path interceptor queries
CREATE INDEX IF NOT EXISTS idx_consent_patient  ON consent_record (patient_id);
CREATE INDEX IF NOT EXISTS idx_consent_status   ON consent_record (status);
CREATE INDEX IF NOT EXISTS idx_consent_actor    ON consent_record (actor_reference);

-- ── consent_resource_class ───────────────────────────────────────────────
-- Element collection — FHIR resource types covered by each consent record
CREATE TABLE IF NOT EXISTS consent_resource_class (
    consent_record_id  BIGINT       NOT NULL REFERENCES consent_record(id) ON DELETE CASCADE,
    resource_class     VARCHAR(64)  NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_crc_record ON consent_resource_class (consent_record_id);

-- ── consent_scope ─────────────────────────────────────────────────────────
-- Element collection — SMART scope strings tied to each consent record
CREATE TABLE IF NOT EXISTS consent_scope (
    consent_record_id  BIGINT       NOT NULL REFERENCES consent_record(id) ON DELETE CASCADE,
    scope_value        VARCHAR(128) NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_cs_record ON consent_scope (consent_record_id);

-- ── consent_audit_event ──────────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS consent_audit_event (
    id                  BIGSERIAL       PRIMARY KEY,
    event_type          VARCHAR(64)     NOT NULL,
    action              CHAR(1)         NOT NULL
                            CHECK (action IN ('C','R','U','D','E')),
    outcome             VARCHAR(2)      NOT NULL DEFAULT '0'
                            CHECK (outcome IN ('0','4','8','12')),
    outcome_desc        VARCHAR(512),
    patient_id          VARCHAR(128),
    agent_id            VARCHAR(128),
    client_id           VARCHAR(128),
    resource_type       VARCHAR(64),
    http_method         VARCHAR(10),
    consent_decision    VARCHAR(10),
    consent_record_id   BIGINT          REFERENCES consent_record(id) ON DELETE SET NULL,
    fhir_audit_event_id VARCHAR(128),
    purpose_of_use      VARCHAR(32),
    source_ip           VARCHAR(45),
    recorded_at         TIMESTAMPTZ     NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_audit_patient  ON consent_audit_event (patient_id);
CREATE INDEX IF NOT EXISTS idx_audit_action   ON consent_audit_event (action);
CREATE INDEX IF NOT EXISTS idx_audit_recorded ON consent_audit_event (recorded_at DESC);
CREATE INDEX IF NOT EXISTS idx_audit_outcome  ON consent_audit_event (outcome);
CREATE INDEX IF NOT EXISTS idx_audit_record   ON consent_audit_event (consent_record_id);

-- ── updated_at trigger ────────────────────────────────────────────────────
CREATE OR REPLACE FUNCTION update_updated_at_column()
RETURNS TRIGGER AS $$
BEGIN
    NEW.updated_at = NOW();
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_consent_record_updated_at
    BEFORE UPDATE ON consent_record
    FOR EACH ROW EXECUTE FUNCTION update_updated_at_column();
