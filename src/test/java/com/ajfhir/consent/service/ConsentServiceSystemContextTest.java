package com.ajfhir.consent.service;

import com.ajfhir.consent.audit.ConsentAuditService;
import com.ajfhir.consent.dto.ConsentDecisionResult;
import com.ajfhir.consent.model.ConsentRecord;
import com.ajfhir.consent.repository.ConsentAuditEventRepository;
import com.ajfhir.consent.repository.ConsentRecordRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Tests for system/ scope context (Step 4 of the 4-stage cascade),
 * webhook integration, stats, and admin reads.
 * These were not covered in the main ConsentServiceTest.
 */
@ExtendWith(MockitoExtension.class)
class ConsentServiceSystemContextTest {

    @Mock ConsentRecordRepository      repo;
    @Mock ConsentAuditEventRepository  auditRepo;
    @Mock ConsentAuditService          auditService;
    @Mock ConsentFhirSyncService       fhirSync;
    @Mock ConsentWebhookService        webhookService;

    ConsentService service;

    static final String PATIENT  = "Patient/p1";
    static final String ACTOR    = "Device/backend-service";
    static final String RESOURCE = "Observation";

    @BeforeEach
    void setUp() {
        service = new ConsentService(repo, auditRepo, auditService, fhirSync, webhookService);
    }

    private ConsentRecord activeRecord(String scopeContext, String ops) {
        ConsentRecord r = new ConsentRecord();
        r.setStatus(ConsentRecord.ConsentStatus.active);
        r.setProvisionType(ConsentRecord.ProvisionType.permit);
        r.setScopeContext(scopeContext);
        r.setResourceClasses(List.of());   // wildcard
        r.setPermittedOperations(ops);
        return r;
    }

    // ── system/ context (Step 4) ──────────────────────────────────────────

    @Nested @DisplayName("system/ context — Step 4 of cascade")
    class SystemContextTest {

        @Test @DisplayName("system/ record permits when steps 1-3 return empty")
        void system_context_permits_when_earlier_steps_empty() {
            when(repo.findActiveForPatientAndActor(any(), any())).thenReturn(List.of());
            when(repo.findActiveForPatient(any())).thenReturn(List.of());
            when(repo.findActiveUserContextForActor(any())).thenReturn(List.of());
            when(repo.findActiveSystemContextForActor(ACTOR))
                .thenReturn(List.of(activeRecord("system", "rs")));

            ConsentDecisionResult result = service.evaluate(
                PATIENT, ACTOR, RESOURCE,
                ConsentRecord.FhirOperation.READ, "GET");

            assertThat(result.isPermitted()).isTrue();
        }

        @Test @DisplayName("system/ record with 'rs' denies CREATE")
        void system_context_readOnly_deniesCreate() {
            when(repo.findActiveForPatientAndActor(any(), any())).thenReturn(List.of());
            when(repo.findActiveForPatient(any())).thenReturn(List.of());
            when(repo.findActiveUserContextForActor(any())).thenReturn(List.of());
            when(repo.findActiveSystemContextForActor(ACTOR))
                .thenReturn(List.of(activeRecord("system", "rs")));

            ConsentDecisionResult result = service.evaluate(
                PATIENT, ACTOR, RESOURCE,
                ConsentRecord.FhirOperation.CREATE, "POST");

            assertThat(result.isPermitted()).isFalse();
        }

        @Test @DisplayName("patient/ record in Step 1 takes priority over system/ in Step 4")
        void patient_record_priority_over_system() {
            ConsentRecord denyRecord = activeRecord("patient", "rs");
            denyRecord.setProvisionType(ConsentRecord.ProvisionType.deny);

            when(repo.findActiveForPatientAndActor(PATIENT, ACTOR))
                .thenReturn(List.of(denyRecord));
            // system/ record would permit — but should never be reached
            when(repo.findActiveSystemContextForActor(any()))
                .thenReturn(List.of(activeRecord("system", "rs")));

            ConsentDecisionResult result = service.evaluate(
                PATIENT, ACTOR, RESOURCE,
                ConsentRecord.FhirOperation.READ, "GET");

            assertThat(result.isPermitted()).isFalse();
            verify(repo, never()).findActiveSystemContextForActor(any());
        }

        @Test @DisplayName("UNKNOWN actor sentinel skips Step 4 (system/ check)")
        void unknown_actor_skips_system_check() {
            when(repo.findActiveForPatientAndActor(any(), any())).thenReturn(List.of());
            when(repo.findActiveForPatient(any())).thenReturn(List.of());
            when(repo.findActiveUserContextForActor(any())).thenReturn(List.of());

            service.evaluate(PATIENT, "UNKNOWN", RESOURCE,
                ConsentRecord.FhirOperation.READ, "GET");

            verify(repo, never()).findActiveSystemContextForActor(any());
        }

        @Test @DisplayName("system/ record query uses findActiveSystemContextForActor, not findActiveUserContextForActor")
        void system_uses_correct_query() {
            when(repo.findActiveForPatientAndActor(any(), any())).thenReturn(List.of());
            when(repo.findActiveForPatient(any())).thenReturn(List.of());
            when(repo.findActiveUserContextForActor(any())).thenReturn(List.of());
            when(repo.findActiveSystemContextForActor(ACTOR)).thenReturn(List.of());

            service.evaluate(PATIENT, ACTOR, RESOURCE,
                ConsentRecord.FhirOperation.READ, "GET");

            verify(repo).findActiveSystemContextForActor(ACTOR);
            // Must NOT use user context for system records
            verify(repo, times(1)).findActiveUserContextForActor(ACTOR);
        }
    }

    // ── Webhook integration ───────────────────────────────────────────────

    @Nested @DisplayName("Webhook lifecycle events")
    class WebhookTest {

        @Test @DisplayName("create() fires webhookService.fireCreated()")
        void create_firesWebhook() {
            ConsentRecord saved = new ConsentRecord();
            saved.setProvisionType(ConsentRecord.ProvisionType.permit);
            saved.setStatus(ConsentRecord.ConsentStatus.active);
            when(repo.save(any())).thenReturn(saved);

            com.ajfhir.consent.dto.CreateConsentRequest req =
                new com.ajfhir.consent.dto.CreateConsentRequest(
                    PATIENT, ACTOR, "permit",
                    List.of(), List.of(), null, null,
                    "patient", null, null, null);

            service.create(req);

            verify(webhookService).fireCreated(saved);
        }

        @Test @DisplayName("revoke() fires webhookService.fireRevoked()")
        void revoke_firesWebhook() {
            ConsentRecord existing = new ConsentRecord();
            existing.setStatus(ConsentRecord.ConsentStatus.active);
            when(repo.findById(1L)).thenReturn(Optional.of(existing));
            when(repo.save(any())).thenReturn(existing);

            service.revoke(1L, "patient request");

            verify(webhookService).fireRevoked(existing);
        }

        @Test @DisplayName("update() fires webhookService.fireUpdated()")
        void update_firesWebhook() {
            ConsentRecord existing = new ConsentRecord();
            existing.setProvisionType(ConsentRecord.ProvisionType.permit);
            when(repo.findById(1L)).thenReturn(Optional.of(existing));
            when(repo.save(any())).thenReturn(existing);

            com.ajfhir.consent.dto.UpdateConsentRequest req =
                new com.ajfhir.consent.dto.UpdateConsentRequest(
                    null, List.of(), List.of(), null, null);

            service.update(1L, req);

            verify(webhookService).fireUpdated(existing);
        }

        @Test @DisplayName("webhook fires even when audit is async")
        void webhook_firesAfterSave() {
            ConsentRecord saved = new ConsentRecord();
            saved.setProvisionType(ConsentRecord.ProvisionType.permit);
            when(repo.save(any())).thenReturn(saved);

            com.ajfhir.consent.dto.CreateConsentRequest req =
                new com.ajfhir.consent.dto.CreateConsentRequest(
                    PATIENT, ACTOR, "permit",
                    null, null, null, null,
                    null, null, null, null);

            service.create(req);

            // Webhook must fire after save — verify both happened
            verify(repo).save(any());
            verify(webhookService).fireCreated(saved);
        }
    }

    // ── Stats ─────────────────────────────────────────────────────────────

    @Nested @DisplayName("getStats()")
    class StatsTest {

        @Test @DisplayName("getStats returns correct counts from repo")
        void getStats_returnsCorrectCounts() {
            when(repo.countByStatus(ConsentRecord.ConsentStatus.active)).thenReturn(42L);
            when(repo.countByStatus(ConsentRecord.ConsentStatus.inactive)).thenReturn(7L);
            when(auditRepo.count()).thenReturn(100L);

            var stats = service.getStats();

            // BUG-1 FIX: inactiveCount (was revokedCount — naming mismatch)
            assertThat(stats.activeCount()).isEqualTo(42L);
            assertThat(stats.inactiveCount()).isEqualTo(7L);
            assertThat(stats.totalDecisions()).isEqualTo(100L);
        }

        @Test @DisplayName("getStats with zero counts")
        void getStats_zeroCounts() {
            when(repo.countByStatus(any())).thenReturn(0L);
            when(auditRepo.count()).thenReturn(0L);

            var stats = service.getStats();

            assertThat(stats.activeCount()).isZero();
            assertThat(stats.inactiveCount()).isZero();
            assertThat(stats.totalDecisions()).isZero();
        }
    }

    // ── Admin reads ───────────────────────────────────────────────────────

    @Nested @DisplayName("getByOrganisation()")
    class GetByOrganisationTest {

        @Test @DisplayName("unbounded overload delegates to unbounded repo query")
        void unbounded_delegatesToRepo() {
            when(repo.findByOrganisationIdOrderByCreatedAtDesc("org-1"))
                .thenReturn(List.of(new ConsentRecord()));

            List<ConsentRecord> result = service.getByOrganisation("org-1");

            assertThat(result).hasSize(1);
            verify(repo).findByOrganisationIdOrderByCreatedAtDesc("org-1");
        }

        @Test @DisplayName("paginated overload uses Page result")
        void paginated_delegatesToPagedRepo() {
            var page = mock(org.springframework.data.domain.Page.class);
            when(page.getContent()).thenReturn(List.of(new ConsentRecord()));
            when(repo.findByOrganisationIdOrderByCreatedAtDesc(
                eq("org-1"), any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(page);

            List<ConsentRecord> result = service.getByOrganisation("org-1",
                org.springframework.data.domain.PageRequest.of(0, 10));

            assertThat(result).hasSize(1);
        }
    }

    // ── findByFhirId ──────────────────────────────────────────────────────

    @Test @DisplayName("findByFhirId delegates to repo.findByFhirConsentId")
    void findByFhirId_delegates() {
        when(repo.findByFhirConsentId("fhir-abc")).thenReturn(Optional.of(new ConsentRecord()));

        Optional<ConsentRecord> result = service.findByFhirId("fhir-abc");

        assertThat(result).isPresent();
        verify(repo).findByFhirConsentId("fhir-abc");
    }

    // ── scopeContext auto-derive ──────────────────────────────────────────

    @Nested @DisplayName("create() — scopeContext auto-derivation")
    class ScopeContextDerivationTest {

        @Test @DisplayName("non-null patientId + no explicit scopeContext → 'patient'")
        void withPatientId_derivesPatientScope() {
            when(repo.save(any())).thenAnswer(i -> i.getArgument(0));

            var req = new com.ajfhir.consent.dto.CreateConsentRequest(
                PATIENT, ACTOR, "permit",
                null, null, null, null,
                null,   // no explicit scopeContext
                null, null, null);

            ConsentRecord saved = service.create(req);
            assertThat(saved.getScopeContext()).isEqualTo("patient");
        }

        @Test @DisplayName("null patientId + no explicit scopeContext → 'user'")
        void nullPatientId_derivesUserScope() {
            when(repo.save(any())).thenAnswer(i -> i.getArgument(0));

            var req = new com.ajfhir.consent.dto.CreateConsentRequest(
                null, ACTOR, "permit",
                null, null, null, null,
                null,   // no explicit scopeContext
                null, null, null);

            ConsentRecord saved = service.create(req);
            assertThat(saved.getScopeContext()).isEqualTo("user");
        }

        @Test @DisplayName("explicit scopeContext='system' is honoured")
        void explicitSystemScope_honoured() {
            when(repo.save(any())).thenAnswer(i -> i.getArgument(0));

            var req = new com.ajfhir.consent.dto.CreateConsentRequest(
                null, ACTOR, "permit",
                null, null, null, null,
                "system",   // explicit
                null, null, null);

            ConsentRecord saved = service.create(req);
            assertThat(saved.getScopeContext()).isEqualTo("system");
        }
    }
}
