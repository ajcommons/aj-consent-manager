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
