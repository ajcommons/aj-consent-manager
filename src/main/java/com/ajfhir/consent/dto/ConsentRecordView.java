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
package com.ajfhir.consent.dto;

import com.ajfhir.consent.model.ConsentRecord;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * Safe read-only projection of {@link ConsentRecord} for REST API responses.
 *
 * <p>The JPA entity ({@link ConsentRecord}) is used directly in the portal
 * (Thymeleaf — server-side, no JSON serialisation) but must NOT be returned
 * from REST endpoints. The entity carries internal fields that should never
 * leave the server:
 * <ul>
 *   <li>{@code version} — optimistic locking counter (JPA implementation detail)
 *   <li>{@code fhirConsentId} — internal FHIR sync ID (infrastructure only)
 *   <li>{@code organisationId} — internal tenant scoping field
 * </ul>
 *
 * <p>This DTO exposes only the fields a clinician or system caller legitimately
 * needs to act on a consent record.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ConsentRecordView(
    Long           id,
    String         patientId,
    String         actorReference,
    String         scopeContext,
    String         status,
    String         provisionType,
    String         permittedOperations,
    List<String>   resourceClasses,
    List<String>   scopeValues,
    LocalDate      periodStart,
    LocalDate      periodEnd,
    String         regulatoryBasis,
    String         note,
    Instant        createdAt,
    Instant        updatedAt
) {
    /** Factory — project a ConsentRecord entity to this safe view. */
    public static ConsentRecordView from(ConsentRecord r) {
        return new ConsentRecordView(
            r.getId(),
            r.getPatientId(),
            r.getActorReference(),
            r.getScopeContext(),
            r.getStatus()        != null ? r.getStatus().name()        : null,
            r.getProvisionType() != null ? r.getProvisionType().name() : null,
            r.getPermittedOperations(),
            r.getResourceClasses(),
            r.getScopeValues(),
            r.getPeriodStart(),
            r.getPeriodEnd(),
            r.getRegulatoryBasis(),
            r.getNote(),
            r.getCreatedAt(),
            r.getUpdatedAt()
        );
    }
}
