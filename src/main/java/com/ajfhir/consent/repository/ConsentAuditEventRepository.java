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
package com.ajfhir.consent.repository;

import com.ajfhir.consent.model.ConsentAuditEvent;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;

/**
 * T1 — Spring Data JPA repository for {@link ConsentAuditEvent}.
 */
@Repository
public interface ConsentAuditEventRepository extends JpaRepository<ConsentAuditEvent, Long> {

    Page<ConsentAuditEvent> findByPatientIdOrderByRecordedAtDesc(
            String patientId, Pageable pageable);

    // OBS-2 FIX: findByPatientIdAndRecordedAtAfterOrderByRecordedAtDesc removed.
    // It returned an unbounded List<ConsentAuditEvent> — on a patient with years of
    // audit history and since=Instant.EPOCH it could return millions of rows causing OOM.
    // It was also confirmed unused (no caller anywhere in the codebase).
    // If needed in future, use the paginated findByPatientIdOrderByRecordedAtDesc
    // with a Pageable argument and filter by recordedAt in the application layer.

    Page<ConsentAuditEvent> findByEventTypeOrderByRecordedAtDesc(
            String eventType, Pageable pageable);

    // OBS-C FIX: paginated — previously returned unbounded List.
    // A consent record could accumulate thousands of audit events; returning all
    // of them in a single query risks OOM in the portal and admin views.
    // Both callers (ConsentPortalController and ConsentAuditService) updated
    // to pass PageRequest.of(0, 200) — sufficient for any realistic UI.
    Page<ConsentAuditEvent> findByConsentRecordIdOrderByRecordedAtDesc(
            Long consentRecordId, Pageable pageable);

    long countByPatientIdAndConsentDecision(String patientId, String decision);
}
