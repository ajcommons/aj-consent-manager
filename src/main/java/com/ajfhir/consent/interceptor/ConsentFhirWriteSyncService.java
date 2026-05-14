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

import com.ajfhir.consent.model.ConsentRecord;
import com.ajfhir.consent.repository.ConsentRecordRepository;
import com.ajfhir.consent.service.ConsentFhirMapper;
import org.hl7.fhir.r4.model.Consent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

/**
 * BUG-2 FIX — Extracted from {@link ConsentFhirWriteInterceptor} to a
 * separate {@code @Service} so that the {@code @Async} annotation is
 * honoured via Spring's AOP proxy.
 *
 * <p>Spring {@code @Async} only works on <em>external</em> bean calls —
 * not on {@code this.method()} self-calls within the same bean.
 * {@code ConsentFhirWriteInterceptor.onConsentCreated()} previously called
 * {@code this.syncFromFhir()} directly, bypassing the proxy and running
 * synchronously on the HAPI write thread. Extracting to this service means
 * the call crosses a Spring proxy boundary and the async executor fires.
 */
@Service
public class ConsentFhirWriteSyncService {

    private static final Logger log = LoggerFactory.getLogger(ConsentFhirWriteSyncService.class);

    private final ConsentRecordRepository repo;
    private final ConsentFhirMapper       mapper;

    public ConsentFhirWriteSyncService(ConsentRecordRepository repo,
                                        ConsentFhirMapper mapper) {
        this.repo   = repo;
        this.mapper = mapper;
    }

    /**
     * Marks a consent record as {@code entered_in_error} after its FHIR Consent
     * resource was hard-deleted from HAPI. Runs find+save in a single transaction
     * to prevent a race between the two DB operations.
     *
     * <p>BUG FIX: Previously this logic lived directly in
     * {@link ConsentFhirWriteInterceptor#onConsentDeleted}, which called
     * {@code repo.findByFhirConsentId} and {@code repo.save} as two separate
     * calls with no enclosing transaction. Any failure or concurrent modification
     * between the two calls could leave the record in an inconsistent state.
     *
     * @param fhirId the FHIR logical ID of the deleted Consent resource
     */
    @Transactional
    public void markDeletedFromFhir(String fhirId) {
        repo.findByFhirConsentId(fhirId).ifPresent(record -> {
            record.setStatus(ConsentRecord.ConsentStatus.entered_in_error);
            repo.save(record);
            log.info("Consent JPA marked entered_in_error after FHIR delete — fhirId={}", fhirId);
        });
    }

    /**
     * Async sync of a FHIR {@link Consent} resource to the JPA cache.
     * Called by {@link ConsentFhirWriteInterceptor} after HAPI commits.
     *
     * @param consent  the committed FHIR Consent resource
     * @param isUpdate true for updates, false for creates
     */
    // OBS-3: @Async and @Transactional are both present.
    // This works because ConsentFhirWriteSyncService is a separate @Service bean —
    // Spring creates a CGLIB proxy that honours both annotations.
    // Annotation order: @Async is processed first (outermost proxy) — it submits
    // the method to consentAsyncExecutor. @Transactional then runs on the async
    // thread, opening a new transaction within that thread's context. This is
    // the correct order. Do not reverse them.
    @Async("consentAsyncExecutor")
    @Transactional
    public void syncFromFhir(Consent consent, boolean isUpdate) {
        try {
            String fhirId = consent.getIdPart();
            if (fhirId == null || fhirId.isBlank()) {
                log.warn("Consent resource has no logical ID — cannot sync to JPA");
                return;
            }

            if (isUpdate) {
                // Update: always map and merge into existing record (or create if missing)
                ConsentRecord mapped = mapper.fromFhir(consent);
                Optional<ConsentRecord> existing = repo.findByFhirConsentId(fhirId);
                if (existing.isPresent()) {
                    ConsentRecord record = existing.get();
                    record.setStatus(mapped.getStatus());
                    record.setProvisionType(mapped.getProvisionType());
                    record.setResourceClasses(mapped.getResourceClasses());
                    record.setPeriodStart(mapped.getPeriodStart());
                    record.setPeriodEnd(mapped.getPeriodEnd());
                    // setScopeValues() automatically re-derives permittedOperations
                    record.setScopeValues(mapped.getScopeValues());
                    // Preserve fields not present in FHIR resource (round-trip gaps)
                    if (mapped.getNote() != null)           record.setNote(mapped.getNote());
                    if (mapped.getRegulatoryBasis() != null) record.setRegulatoryBasis(mapped.getRegulatoryBasis());
                    repo.save(record);
                    log.debug("Consent JPA updated from FHIR write — fhirId={}", fhirId);
                } else {
                    repo.save(mapped);
                    log.info("Consent JPA created from FHIR update (was missing) — fhirId={}", fhirId);
                }
            } else {
                // DESIGN-C FIX: check for existing record BEFORE calling mapper.fromFhir().
                // Previously mapped was always computed upfront, then discarded if the
                // record already existed (idempotency check). On a busy system with
                // duplicate HAPI hook events, this wasted mapping work on every duplicate.
                // Now: existence check first — only map when we know we will save.
                if (repo.findByFhirConsentId(fhirId).isEmpty()) {
                    ConsentRecord mapped = mapper.fromFhir(consent);
                    repo.save(mapped);
                    log.info("Consent JPA created from FHIR write — fhirId={}", fhirId);
                    log.debug("Consent JPA created from FHIR write — fhirId={}, patient={}",
                        fhirId, mapped.getPatientId());
                }
            }
        } catch (Exception ex) {
            log.error("Failed to sync FHIR Consent to JPA — fhirId={}: {}",
                consent.getIdPart(), ex.getMessage(), ex);
        }
    }
}
