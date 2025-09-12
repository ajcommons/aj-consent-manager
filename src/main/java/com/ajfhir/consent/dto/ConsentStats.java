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

/**
 * Aggregate consent statistics returned by the admin stats endpoint.
 * Lives in the dto package so both {@link com.ajfhir.consent.service.ConsentService}
 * and {@link com.ajfhir.consent.controller.ConsentApiController} can reference it
 * without creating a service→controller import dependency.
 */
/**
 * BUG-1 FIX: renamed revokedCount → inactiveCount.
 * The second field holds consents with status=inactive — which includes
 * revocations but also any admin-set inactive records and those marked
 * entered_in_error after a FHIR hard-delete. Calling it 'revokedCount'
 * was misleading. Renamed to accurately reflect what countByStatus(inactive) returns.
 */
public record ConsentStats(long activeCount, long inactiveCount, long totalDecisions) {}
