-- V4__performance_indexes.sql
-- Performance indexes for the consent enforcement hot path.
--
-- OBS-A FIX: The three most frequent queries in ConsentService.evaluate() each
-- benefit from a covering composite index. Individual single-column indexes
-- (idx_consent_patient, idx_consent_status, idx_consent_actor from V1) require
-- a bitmap AND merge across multiple indexes. A covering composite index eliminates
-- the merge and allows PostgreSQL to satisfy the query from the index alone.
--
-- V2 already added idx_consent_actor_context for Steps 3+4 (user/system context).
-- This migration adds the equivalent for Steps 1 and 2.

-- Step 1 hot path: findActiveForPatientAndActor()
--   WHERE patient_id = ? AND actor_reference = ? AND status = 'active'
--   ORDER BY created_at DESC
-- The previous plan merged idx_consent_patient + idx_consent_actor + idx_consent_status.
-- This covering index satisfies the full WHERE clause in one scan.
CREATE INDEX IF NOT EXISTS idx_consent_patient_actor_status
    ON consent_record (patient_id, actor_reference, status, created_at DESC)
    WHERE status = 'active';

COMMENT ON INDEX idx_consent_patient_actor_status IS
    'Covering index for ConsentService.evaluate() Step 1: findActiveForPatientAndActor(). '
    'Replaces bitmap AND merge of three separate indexes at ~1,000 evaluations/minute.';

-- Step 2 hot path: findActiveForPatient() (patient-level fallback, no actor restriction)
--   WHERE patient_id = ? AND status = 'active'
--   ORDER BY created_at DESC
-- The partial index (WHERE status = 'active') makes this very small.
CREATE INDEX IF NOT EXISTS idx_consent_patient_active
    ON consent_record (patient_id, created_at DESC)
    WHERE status = 'active';

COMMENT ON INDEX idx_consent_patient_active IS
    'Partial covering index for ConsentService.evaluate() Step 2: findActiveForPatient(). '
    'Partial (status = active only) keeps the index small — inactive records never queried here.';
