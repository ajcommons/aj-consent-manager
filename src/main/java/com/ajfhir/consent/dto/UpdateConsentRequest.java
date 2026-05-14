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
