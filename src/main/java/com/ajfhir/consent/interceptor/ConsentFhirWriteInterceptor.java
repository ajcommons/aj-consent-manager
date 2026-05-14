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
