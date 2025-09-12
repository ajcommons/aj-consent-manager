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
package com.ajfhir.consent.service;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.client.interceptor.BearerTokenAuthInterceptor;
import com.ajfhir.consent.config.ConsentManagerProperties;
import com.ajfhir.consent.model.ConsentRecord;
import com.ajfhir.consent.repository.ConsentRecordRepository;
import org.hl7.fhir.r4.model.Consent;
import org.hl7.fhir.r4.model.IdType;
import org.hl7.fhir.r4.model.MethodOutcome;
// BUG-R3 FIX: use org.springframework.transaction.annotation.Transactional consistently.
import org.springframework.transaction.annotation.Transactional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

/**
 * T3 — FHIR sync service.
 *
 * <p>Keeps {@link ConsentRecord} JPA entities in sync with HAPI FHIR JPA.
 * All operations are {@code @Async} — they never block the request path.
 *
 * <p>Direction: ConsentRecord → FHIR Consent resource.
 * The FHIR server is the durable store; the JPA table is the fast-lookup cache.
 * When the FHIR resource changes externally, the inbound
 * {@link com.ajfhir.consent.interceptor.ConsentFhirWriteInterceptor}
 * updates the JPA record.
 */
@Service
public class ConsentFhirSyncService {

    private static final Logger log = LoggerFactory.getLogger(ConsentFhirSyncService.class);

    // DESIGN-1 FIX (DESIGN-3 was documented but not applied):
    // fhirCtx is NOT stored as a field — it is only needed to build
    // the singleton fhirClient in the constructor. After construction,
    // all HAPI calls go through fhirClient. Storing fhirCtx would hold
    // a reference to the large HAPI model registry indefinitely for no benefit.
    private final ConsentFhirMapper          mapper;
    private final ConsentRecordRepository    repo;
    private final ConsentManagerProperties   props;

    /**
     * ISSUE-3 FIX: Singleton HAPI client — created once in the constructor
     * and reused for every sync call.
     *
     * <p>Previously {@code buildClient()} called {@code newRestfulGenericClient()}
     * on every invocation. Each call creates a new Apache HttpClient with its own
     * connection pool. On a busy server with ~1,000 consent decisions/minute,
     * this produced 1,000 new connection pools per minute; leaked connections
     * accumulated until OS-level TCP socket exhaustion.
     *
     * <p>IGenericClient is thread-safe — shared use across async threads is safe.
     * The Bearer token interceptor is registered once in the constructor.
     */
    private final IGenericClient             fhirClient;

    public ConsentFhirSyncService(FhirContext fhirCtx,
                                  ConsentFhirMapper mapper,
                                  ConsentRecordRepository repo,
                                  ConsentManagerProperties props) {
        this.mapper  = mapper;
        this.repo    = repo;
        this.props   = props;
        this.fhirClient = buildSingletonClient(fhirCtx, props);
    }

    private static IGenericClient buildSingletonClient(FhirContext ctx,
                                                        ConsentManagerProperties props) {
        IGenericClient client = ctx.newRestfulGenericClient(props.getFhirBaseUrl());
        if (props.getFhirServiceToken() != null && !props.getFhirServiceToken().isBlank()) {
            client.registerInterceptor(
                new ca.uhn.fhir.rest.client.interceptor.BearerTokenAuthInterceptor(
                    props.getFhirServiceToken()));
        }
        return client;
    }

    /**
     * Writes or updates the FHIR Consent resource for the given record.
     * On success, sets {@link ConsentRecord#setFhirConsentId(String)} so
     * subsequent calls perform PUT (update) not POST (create).
     */
    /**
     * DES-1 FIX: Accept the record ID rather than the entity itself.
     *
     * <p>The previous version accepted a {@link ConsentRecord} entity directly.
     * Because this method is {@code @Async}, it runs on a different thread after
     * the calling {@code @Transactional} method has already committed and closed
     * its persistence context. The passed entity becomes detached — reading lazy
     * collections or calling {@code repo.save(entity)} on it can silently fail
     * or throw a {@code LazyInitializationException}.
     *
     * <p>Fix: re-load a fresh managed instance from the database using the ID.
     * The reload runs inside the new {@code @Transactional} context on the async
     * thread, so Hibernate manages the entity correctly.
     *
     * @param recordId the {@link ConsentRecord#getId()} of the record to sync
     */
    @Async("consentAsyncExecutor")
    @Transactional
    public void syncToFhir(Long recordId) {
        try {
            // Re-load a fresh, managed entity — avoids detached-entity problems
            ConsentRecord record = repo.findById(recordId).orElse(null);
            if (record == null) {
                log.warn("syncToFhir: ConsentRecord {} not found — skipping FHIR sync", recordId);
                return;
            }

            IGenericClient client = fhirClient;  // singleton — ISSUE-3 fix
            Consent fhirConsent = mapper.toFhir(record);

            MethodOutcome outcome;
            if (record.getFhirConsentId() != null) {
                outcome = client.update()
                    .resource(fhirConsent)
                    .withId(new IdType("Consent", record.getFhirConsentId()))
                    .execute();
                log.debug("FHIR Consent updated — fhirId={}", record.getFhirConsentId());
            } else {
                outcome = client.create()
                    .resource(fhirConsent)
                    .execute();
                String fhirId = outcome.getId().getIdPart();
                record.setFhirConsentId(fhirId);
                repo.save(record);
                log.info("FHIR Consent created — fhirId={}, patientId={}",
                    fhirId, record.getPatientId());
            }
        } catch (Exception ex) {
            log.error("FHIR Consent sync failed for recordId={}: {}",
                recordId, ex.getMessage(), ex);
        }
    }

    /**
     * Deletes the FHIR Consent resource. Called on hard-delete (admin only).
     * Revocations set status=inactive rather than deleting.
     */
    @Async("consentAsyncExecutor")
    public void deleteFromFhir(String fhirConsentId) {
        if (fhirConsentId == null) return;
        try {
            fhirClient.delete()  // singleton — ISSUE-3 fix
                .resourceById(new IdType("Consent", fhirConsentId))
                .execute();
            log.info("FHIR Consent deleted — fhirId={}", fhirConsentId);
        } catch (Exception ex) {
            log.error("FHIR Consent delete failed for fhirId={}: {}",
                fhirConsentId, ex.getMessage(), ex);
        }
    }

    // ── Private helpers — buildClient() removed (ISSUE-3 fix): use fhirClient field ─────
}
