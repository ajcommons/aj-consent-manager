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

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.util.List;

/**
 * Request body for updating an existing consent record.
 * All fields are optional — only non-null fields are applied.
 */
public record UpdateConsentRequest(
    @Pattern(regexp = "^(permit|deny)$", message = "provisionType must be 'permit' or 'deny'") String provisionType,
    @Size(max = 50, message = "resourceClasses must not exceed 50 entries") List<String> resourceClasses,
    @Size(max = 50, message = "scopeValues must not exceed 50 entries")    List<String> scopeValues,
    // DESIGN-2 FIX: @FutureOrPresent removed.
    // It used the JVM system timezone; ConsentRecord.isEffective() uses UTC.
    // On a server in UTC+5:30, a periodEnd of 'today 10:00 IST' is 'yesterday UTC'.
    // @FutureOrPresent would pass validation, but isEffective() would immediately
    // return false — silently creating a consent that can never match.
    // Past-date validation for updates is handled by ConsentPortalController.submitEdit()
    // (checks against LocalDate.now() in UTC, consistent with isEffective()).
    // REST API callers are expected to pass a valid future date; no server-side guard
    // is applied here to avoid the timezone mismatch.
    LocalDate    periodEnd,
    @Size(max = 1024, message = "note must not exceed 1024 characters")    String       note
) {}
