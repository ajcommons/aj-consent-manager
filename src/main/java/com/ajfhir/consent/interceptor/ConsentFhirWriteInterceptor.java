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
package com.ajfhir.consent.interceptor;

import ca.uhn.fhir.interceptor.api.Hook;
import ca.uhn.fhir.interceptor.api.Interceptor;
import ca.uhn.fhir.interceptor.api.Pointcut;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.api.server.storage.TransactionDetails;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.r4.model.Consent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Inbound HAPI FHIR interceptor — keeps the JPA consent cache in sync
 * when a Consent resource is written directly to HAPI FHIR.
 *
 * <p>Fires after HAPI has committed the resource transaction so the JPA
 * update is always consistent with what HAPI has stored.
 *
 * <p>BUG-2 FIX: The async JPA sync is now delegated to
 * {@link ConsentFhirWriteSyncService}, a separate {@code @Service} bean.
 * Previously the {@code @Async} annotation on the {@code syncFromFhir}
 * method was a no-op because it was called as a self-call ({@code this.syncFromFhir()})
 * which bypasses Spring\u2019s AOP proxy. Delegating to an injected service
 * crosses the proxy boundary and the async executor fires correctly.
 */
@Interceptor
@Component
public class ConsentFhirWriteInterceptor {

    private static final Logger log = LoggerFactory.getLogger(ConsentFhirWriteInterceptor.class);

    private final ConsentFhirWriteSyncService syncService;

    public ConsentFhirWriteInterceptor(ConsentFhirWriteSyncService syncService) {
        this.syncService = syncService;
    }

    // ── Create ─────────────────────────────────────────────────────────────

    /**
     * Fires after {@code POST /fhir/Consent} — asynchronously creates a new JPA record.
     */
    @Hook(Pointcut.STORAGE_POSTCOMMIT_RESOURCE_CREATED)
    public void onConsentCreated(IBaseResource resource,
                                  RequestDetails requestDetails,
                                  TransactionDetails transactionDetails) {
        if (!(resource instanceof Consent consent)) return;
        // Cross-bean call — @Async in ConsentFhirWriteSyncService is now honoured
        syncService.syncFromFhir(consent, false);
    }

    // ── Update ─────────────────────────────────────────────────────────────

    /**
     * Fires after {@code PUT /fhir/Consent/{id}} or PATCH — asynchronously updates JPA record.
     */
    @Hook(Pointcut.STORAGE_POSTCOMMIT_RESOURCE_UPDATED)
    public void onConsentUpdated(IBaseResource oldResource,
                                  IBaseResource newResource,
                                  RequestDetails requestDetails,
                                  TransactionDetails transactionDetails) {
        if (!(newResource instanceof Consent consent)) return;
        syncService.syncFromFhir(consent, true);
    }

    // ── Delete ─────────────────────────────────────────────────────────────

    /**
     * Fires after {@code DELETE /fhir/Consent/{id}} — marks JPA record inactive.
     * Hard deletes in FHIR are rare; we preserve the audit trail by setting
     * status to {@code entered_in_error} rather than deleting the JPA row.
     *
     * <p>Delegates to {@link ConsentFhirWriteSyncService#markDeletedFromFhir(String)}
     * so the find+save pair runs inside a single Spring-managed transaction.
     * Without this, the two calls would run in separate transactions with a race
     * window between them.
     */
    @Hook(Pointcut.STORAGE_POSTCOMMIT_RESOURCE_DELETED)
    public void onConsentDeleted(IBaseResource resource,
                                  RequestDetails requestDetails,
                                  TransactionDetails transactionDetails) {
        if (!(resource instanceof Consent consent)) return;
        String fhirId = consent.getIdPart();
        if (fhirId == null) return;
        syncService.markDeletedFromFhir(fhirId);
    }
}
