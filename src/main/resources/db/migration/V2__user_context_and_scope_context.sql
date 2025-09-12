-- V2__user_context_and_scope_context.sql
-- AJ FHIR Consent Manager — Community Edition — v1.0.0 schema update
--
-- Changes:
--   1. consent_record.patient_id: DROP NOT NULL
--      SMART-2 fix: user/ context consent records have no patient binding.
--      A user/Observation.rs consent applies to ALL patients the actor can see,
--      not to a single patient — storing a patientId would incorrectly restrict scope.
--
--   2. consent_record.scope_context: new column
--      Tracks which SMART v2.2 scope context produced this record:
--        'patient' — patient/ scopes  (default; tied to patient_id)
--        'user'    — user/ scopes     (actor-level; patient_id is NULL)
--        'system'  — system/ scopes   (backend; patient_id is NULL; never from patient portal)
--
-- Applied by Flyway automatically on first startup after upgrade.
-- Safe to run on an empty database (IF NOT EXISTS guards on DDL).

-- 1. Allow NULL patient_id for user/ and system/ context records
ALTER TABLE consent_record ALTER COLUMN patient_id DROP NOT NULL;

-- 2. Add scope_context discriminator column
--    DEFAULT 'patient' so all existing rows are correctly classified
--    without any data migration.
ALTER TABLE consent_record
    ADD COLUMN IF NOT EXISTS scope_context VARCHAR(10) NOT NULL DEFAULT 'patient'
        CHECK (scope_context IN ('patient','user','system'));

-- 3. Composite index for the user-context hot path:
--    ConsentService.evaluate() falls back to actor-level records when patientId is null.
--    This index covers:  WHERE actor_reference = ? AND scope_context = 'user' AND status = 'active'
CREATE INDEX IF NOT EXISTS idx_consent_actor_context
    ON consent_record (actor_reference, scope_context, status)
    WHERE status = 'active';

-- 4. Comment the patient_id column for schema documentation
COMMENT ON COLUMN consent_record.patient_id IS
    'FHIR Patient reference. NULL for user/ and system/ context records '
    'where consent covers all patients the actor can access, not one specific patient.';

COMMENT ON COLUMN consent_record.scope_context IS
    'SMART v2.2 scope context: patient (patient-specific), user (clinician-level), '
    'system (backend service). Drives consent enforcement fallback logic.';
