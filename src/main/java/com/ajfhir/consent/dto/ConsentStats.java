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
