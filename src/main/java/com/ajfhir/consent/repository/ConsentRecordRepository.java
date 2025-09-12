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
package com.ajfhir.consent.repository;

import com.ajfhir.consent.model.ConsentRecord;
import com.ajfhir.consent.model.ConsentRecord.ConsentStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * T1 — Spring Data JPA repository for {@link ConsentRecord}.
 *
 * <p>The {@code findActiveForPatient*} queries are the hot path — called by
 * {@link com.ajfhir.consent.interceptor.ConsentEnforcementInterceptor} on every
 * incoming FHIR request. Both queries use the {@code idx_consent_patient} and
 * {@code idx_consent_status} indexes and return only {@code active} records.
 */
@Repository
public interface ConsentRecordRepository extends JpaRepository<ConsentRecord, Long> {

    // ── Hot path — used by interceptor ────────────────────────────────────

    /**
     * Returns all active consent records for a patient, ordered by creation date
     * (newest first). The interceptor evaluates the first matching record.
     */
    @Query("""
        SELECT c FROM ConsentRecord c
        WHERE c.patientId = :patientId
          AND c.status = com.ajfhir.consent.model.ConsentRecord.ConsentStatus.active
        ORDER BY c.createdAt DESC
    """)
    List<ConsentRecord> findActiveForPatient(@Param("patientId") String patientId);

    /**
     * Returns the most specific active consent for a patient and actor combination.
     * Actor-specific records take priority over wildcard (no actor) records.
     */
    @Query("""
        SELECT c FROM ConsentRecord c
        WHERE c.patientId     = :patientId
          AND c.actorReference = :actorReference
          AND c.status = com.ajfhir.consent.model.ConsentRecord.ConsentStatus.active
        ORDER BY c.createdAt DESC
    """)
    List<ConsentRecord> findActiveForPatientAndActor(
            @Param("patientId")       String patientId,
            @Param("actorReference")  String actorReference);

    /**
     * Returns all active {@code user/} context consent records for an actor.
     *
     * <p>Step 3 in {@link com.ajfhir.consent.service.ConsentService#evaluate} —
     * handles SMART v2.2 {@code user/} scope enforcement. These records have
     * {@code patientId=null} (clinician-level access to any patient) so they
     * cannot be found by the patient-scoped queries in steps 1 and 2.
     * Uses the {@code idx_consent_actor_context} composite index from V2.
     */
    @Query("""
        SELECT c FROM ConsentRecord c
        WHERE c.actorReference = :actorReference
          AND c.scopeContext   = 'user'
          AND c.status = com.ajfhir.consent.model.ConsentRecord.ConsentStatus.active
        ORDER BY c.createdAt DESC
    """)
    List<ConsentRecord> findActiveUserContextForActor(
            @Param("actorReference") String actorReference);

    /**
     * Returns all active {@code system/} context consent records for an actor.
     *
     * <p>Step 4 in {@link com.ajfhir.consent.service.ConsentService#evaluate} —
     * handles SMART v2.2 {@code system/} scope enforcement for backend services.
     * These records have {@code patientId=null} and {@code scopeContext='system'}.
     *
     * <p>BUG FIX: Previously this used {@link #findActiveUserContextForActor} which
     * hardcoded {@code scopeContext='user'} in its JPQL WHERE clause, meaning the
     * Java-side {@code .filter(r -> "system".equals(r.getScopeContext()))} never
     * matched anything. System/ scope enforcement was silently broken.
     */
    @Query("""
        SELECT c FROM ConsentRecord c
        WHERE c.actorReference = :actorReference
          AND c.scopeContext   = 'system'
          AND c.status = com.ajfhir.consent.model.ConsentRecord.ConsentStatus.active
        ORDER BY c.createdAt DESC
    """)
    List<ConsentRecord> findActiveSystemContextForActor(
            @Param("actorReference") String actorReference);

    // ── FHIR sync ─────────────────────────────────────────────────────────

    Optional<ConsentRecord> findByFhirConsentId(String fhirConsentId);

    // ── Patient portal ────────────────────────────────────────────────────

    /** Paginated consent history for a patient — all statuses, newest first. */
    org.springframework.data.domain.Page<ConsentRecord> findByPatientIdOrderByCreatedAtDesc(
            String patientId, org.springframework.data.domain.Pageable pageable);

    /** Paginated active consents for a patient. */
    org.springframework.data.domain.Page<ConsentRecord> findByPatientIdAndStatusOrderByCreatedAtDesc(
            String patientId, ConsentStatus status,
            org.springframework.data.domain.Pageable pageable);

    // ── Admin / policy engine ─────────────────────────────────────────────

    /** All consents for an organisation — for admin dashboard (unbounded, use sparingly). */
    List<ConsentRecord> findByOrganisationIdOrderByCreatedAtDesc(String organisationId);

    /** Paginated consents for an organisation — preferred for REST API use. */
    org.springframework.data.domain.Page<ConsentRecord> findByOrganisationIdOrderByCreatedAtDesc(
            String organisationId, org.springframework.data.domain.Pageable pageable);

    /** All active consents across all patients — for bulk policy evaluation. */
    /**
     * R-5 fix: paginated — the old signature returned all active consents
     * platform-wide with no limit, risking OOM on large datasets.
     * All callers must now supply a {@link org.springframework.data.domain.Pageable}.
     * For bulk policy evaluation, use page size of 100-500 and iterate.
     */
    org.springframework.data.domain.Page<ConsentRecord> findByStatus(
        ConsentStatus status,
        org.springframework.data.domain.Pageable pageable);

    long countByPatientIdAndStatus(String patientId, ConsentStatus status);

    long countByStatus(ConsentStatus status);
}
