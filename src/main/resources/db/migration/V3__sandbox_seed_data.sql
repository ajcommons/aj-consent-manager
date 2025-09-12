-- V3__sandbox_seed_data.sql
-- AJ FHIR Consent Manager — sandbox / development seed data
--
-- WARNING: DO NOT RUN IN PRODUCTION.
-- This migration is controlled by the application.yml property:
--   consent-manager.seed-sandbox-data: true   ← dev/sandbox only
--   consent-manager.seed-sandbox-data: false  ← production (default)
--
-- In production deployments, Flyway should be configured to skip this file:
--   flyway.locations=classpath:db/migration
-- and this migration should be excluded by setting:
--   flyway.excludedMigrations=V3__sandbox_seed_data
--
-- Alternatively, remove this file from the production JAR build.
-- OBS-C FIX: removed reference to non-existent SandboxDataInitializer bean.
-- No such bean exists in the codebase. Flyway excluded-migrations is the
-- only guard. Ensure excluded-migrations includes V3__sandbox_seed_data
-- in all production deployments.
--
-- Seeds a synthetic consent for a test patient (sandbox only).
-- Allows the SMART sandbox client to demonstrate consent enforcement immediately
-- after deployment without manual configuration.

INSERT INTO consent_record (
    fhir_consent_id, patient_id, actor_reference,
    status, provision_type, permitted_operations,
    scope_context,
    period_start, period_end,
    regulatory_basis, note
) VALUES (
    'consent-sandbox-P8675309',
    'Patient/test-patient-1',
    'Device/test-smart-app',
    'active',
    'permit',
    'rs',
    'patient',
    '2025-01-01',
    '2027-12-31',
    'GDPR Art.9 · DISHA §4.2',
    'Sandbox test consent — NOT for production.'
)
ON CONFLICT (fhir_consent_id) DO NOTHING;

INSERT INTO consent_resource_class (consent_record_id, resource_class)
SELECT id, 'Observation'
FROM consent_record WHERE fhir_consent_id = 'consent-sandbox-P8675309'
ON CONFLICT DO NOTHING;

INSERT INTO consent_resource_class (consent_record_id, resource_class)
SELECT id, 'Patient'
FROM consent_record WHERE fhir_consent_id = 'consent-sandbox-P8675309'
ON CONFLICT DO NOTHING;

INSERT INTO consent_scope (consent_record_id, scope_value)
SELECT id, 'patient/Observation.rs'
FROM consent_record WHERE fhir_consent_id = 'consent-sandbox-P8675309'
ON CONFLICT DO NOTHING;

INSERT INTO consent_scope (consent_record_id, scope_value)
SELECT id, 'patient/Patient.rs'
FROM consent_record WHERE fhir_consent_id = 'consent-sandbox-P8675309'
ON CONFLICT DO NOTHING;
