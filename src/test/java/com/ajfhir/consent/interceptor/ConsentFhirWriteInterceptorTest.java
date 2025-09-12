/*
 * AJ FHIR Consent Manager — Community Edition
 * Copyright 2026 AKHester Technologies (ajfhir.org)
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
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 *
 * For commercial licensing (proprietary modifications, Enterprise Edition,
 * HIPAA BAA): https://akhester.com or enterprise@ajfhir.org
 */
package com.ajfhir.consent.interceptor;

import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.api.server.storage.TransactionDetails;
import com.ajfhir.consent.model.ConsentRecord;
import com.ajfhir.consent.model.ConsentRecord.ConsentStatus;
import com.ajfhir.consent.repository.ConsentRecordRepository;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.r4.model.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;


import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link ConsentFhirWriteInterceptor}.
 *
 * <p>Coverage:
 * <ul>
 *   <li>onConsentCreated — delegates to syncService with isUpdate=false
 *   <li>onConsentUpdated — delegates to syncService with isUpdate=true
 *   <li>onConsentDeleted — marks JPA record entered_in_error; handles missing record
 *   <li>Non-Consent resources are ignored (no delegate call)
 *   <li>Delete with null fhirId is a no-op
 * </ul>
 */
@ExtendWith(MockitoExtension.class)
class ConsentFhirWriteInterceptorTest {

    @Mock ConsentFhirWriteSyncService syncService;
    @Mock RequestDetails              requestDetails;
    @Mock TransactionDetails          transactionDetails;

    private ConsentFhirWriteInterceptor interceptor;

    @BeforeEach
    void setUp() {
        interceptor = new ConsentFhirWriteInterceptor(syncService);
    }

    // ── onConsentCreated ──────────────────────────────────────────────────

    @Nested @DisplayName("onConsentCreated")
    class OnConsentCreated {

        @Test @DisplayName("delegates to syncService with isUpdate=false")
        void delegatesSyncWithIsUpdateFalse() {
            Consent consent = consentResource("consent-create-1");

            interceptor.onConsentCreated(consent, requestDetails, transactionDetails);

            ArgumentCaptor<Boolean> isUpdateCap = ArgumentCaptor.forClass(Boolean.class);
            verify(syncService).syncFromFhir(eq(consent), isUpdateCap.capture());
            assertThat(isUpdateCap.getValue()).isFalse();
        }

        @Test @DisplayName("non-Consent resource is silently ignored — syncService not called")
        void nonConsentResource_ignored() {
            IBaseResource patient = new Patient();

            interceptor.onConsentCreated(patient, requestDetails, transactionDetails);

            verifyNoInteractions(syncService);
        }

        @Test @DisplayName("Observation resource is silently ignored")
        void observationResource_ignored() {
            IBaseResource obs = new Observation();

            interceptor.onConsentCreated(obs, requestDetails, transactionDetails);

            verifyNoInteractions(syncService);
        }
    }

    // ── onConsentUpdated ──────────────────────────────────────────────────

    @Nested @DisplayName("onConsentUpdated")
    class OnConsentUpdated {

        @Test @DisplayName("delegates to syncService with isUpdate=true using newResource")
        void delegatesSyncWithIsUpdateTrue() {
            Consent oldConsent = consentResource("consent-upd-1");
            Consent newConsent = consentResource("consent-upd-1");

            interceptor.onConsentUpdated(oldConsent, newConsent, requestDetails, transactionDetails);

            ArgumentCaptor<Boolean> isUpdateCap = ArgumentCaptor.forClass(Boolean.class);
            verify(syncService).syncFromFhir(eq(newConsent), isUpdateCap.capture());
            assertThat(isUpdateCap.getValue()).isTrue();
        }

        @Test @DisplayName("uses newResource, not oldResource, for sync")
        void usesNewResource() {
            Consent oldConsent = consentResource("old-id");
            Consent newConsent = consentResource("new-id");

            interceptor.onConsentUpdated(oldConsent, newConsent, requestDetails, transactionDetails);

            verify(syncService).syncFromFhir(eq(newConsent), anyBoolean());
            verify(syncService, never()).syncFromFhir(eq(oldConsent), anyBoolean());
        }

        @Test @DisplayName("non-Consent newResource is ignored")
        void nonConsentNewResource_ignored() {
            interceptor.onConsentUpdated(
                new Consent(), new Patient(), requestDetails, transactionDetails);

            verifyNoInteractions(syncService);
        }
    }

    // ── onConsentDeleted ──────────────────────────────────────────────────

    @Nested @DisplayName("onConsentDeleted")
    class OnConsentDeleted {

        @Test @DisplayName("delegates to syncService.markDeletedFromFhir with the FHIR ID")
        void found_delegatesToSyncService() {
            Consent consent = consentResource("consent-del-1");

            interceptor.onConsentDeleted(consent, requestDetails, transactionDetails);

            verify(syncService).markDeletedFromFhir("consent-del-1");
        }

        @Test @DisplayName("no-op when Consent resource has no ID")
        void nullFhirId_delegationSkipped() {
            Consent consent = new Consent();
            // No ID set — should not delegate

            assertThatNoException()
                .isThrownBy(() -> interceptor.onConsentDeleted(
                    consent, requestDetails, transactionDetails));
            verify(syncService, org.mockito.Mockito.never()).markDeletedFromFhir(any());
        }

        @Test @DisplayName("Consent resource with null ID — no-op, no exception")
        void nullFhirId_noOp() {
            Consent consent = new Consent();
            // No ID set — getIdPart() returns null

            assertThatNoException()
                .isThrownBy(() -> interceptor.onConsentDeleted(
                    consent, requestDetails, transactionDetails));
            verifyNoInteractions(repo);
        }

        @Test @DisplayName("non-Consent resource is silently ignored")
        void nonConsentResource_ignored() {
            interceptor.onConsentDeleted(new Patient(), requestDetails, transactionDetails);

            verifyNoInteractions(repo);
        }

        @Test @DisplayName("does not hard-delete JPA record — audit trail preserved")
        void doesNotHardDelete() {
            Consent consent = consentResource("consent-preserve-1");
            ConsentRecord jpaRecord = new ConsentRecord();
            jpaRecord.setStatus(ConsentStatus.active);
            when(repo.findByFhirConsentId("consent-preserve-1"))
                .thenReturn(Optional.of(jpaRecord));

            interceptor.onConsentDeleted(consent, requestDetails, transactionDetails);

            // Verify delete() was never called — only save() with inactive status
            verify(repo, never()).delete(any());
            verify(repo, never()).deleteById(any());
            verify(repo).save(argThat(r -> r.getStatus() == ConsentStatus.entered_in_error));
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────────

    private static Consent consentResource(String fhirId) {
        Consent c = new Consent();
        c.setId(fhirId);
        c.setStatus(Consent.ConsentState.ACTIVE);
        return c;
    }
}
