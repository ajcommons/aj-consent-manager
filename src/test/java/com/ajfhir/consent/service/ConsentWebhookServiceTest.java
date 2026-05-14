/*
 * AJ FHIR Consent Manager
 * Copyright 2026 AJCommons.org
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package com.ajfhir.consent.service;

import com.ajfhir.consent.config.ConsentManagerProperties;
import com.ajfhir.consent.model.ConsentRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests for ConsentWebhookService — SSRF prevention, PHI opt-in, payload content.
 * Previously had zero test coverage despite containing security-critical logic.
 */
@ExtendWith(MockitoExtension.class)
class ConsentWebhookServiceTest {

    @Mock ConsentManagerProperties props;

    // ── validateWebhookUrls() — SSRF prevention ───────────────────────────

    @Nested @DisplayName("validateWebhookUrls() — SSRF prevention")
    class ValidateWebhookUrlsTest {

        @Test @DisplayName("file:// scheme → IllegalStateException (SSRF)")
        void fileScheme_throwsIllegalState() {
            ConsentManagerProperties realProps = new ConsentManagerProperties();
            realProps.setWebhookUrls(List.of("file:///etc/passwd"));
            ConsentWebhookService svc = new ConsentWebhookService(realProps);
            assertThatThrownBy(svc::validateWebhookUrls)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("SSRF");
        }

        @Test @DisplayName("ftp:// scheme → IllegalStateException")
        void ftpScheme_throwsIllegalState() {
            ConsentManagerProperties realProps = new ConsentManagerProperties();
            realProps.setWebhookUrls(List.of("ftp://internal.server/data"));
            ConsentWebhookService svc = new ConsentWebhookService(realProps);
            assertThatThrownBy(svc::validateWebhookUrls)
                .isInstanceOf(IllegalStateException.class);
        }

        @Test @DisplayName("https:// non-loopback → valid, no exception")
        void httpsExternal_valid() {
            ConsentManagerProperties realProps = new ConsentManagerProperties();
            realProps.setWebhookUrls(List.of("https://hooks.example.com/consent"));
            ConsentWebhookService svc = new ConsentWebhookService(realProps);
            assertThatCode(svc::validateWebhookUrls).doesNotThrowAnyException();
        }

        @Test @DisplayName("http://localhost → valid (development)")
        void httpLocalhost_valid() {
            ConsentManagerProperties realProps = new ConsentManagerProperties();
            realProps.setWebhookUrls(List.of("http://localhost:8080/webhook"));
            ConsentWebhookService svc = new ConsentWebhookService(realProps);
            assertThatCode(svc::validateWebhookUrls).doesNotThrowAnyException();
        }

        @Test @DisplayName("http://127.0.0.1 → valid (development)")
        void http127_valid() {
            ConsentManagerProperties realProps = new ConsentManagerProperties();
            realProps.setWebhookUrls(List.of("http://127.0.0.1:9000/webhook"));
            ConsentWebhookService svc = new ConsentWebhookService(realProps);
            assertThatCode(svc::validateWebhookUrls).doesNotThrowAnyException();
        }

        @Test @DisplayName("empty URL list → no exception (no webhooks configured)")
        void emptyList_noException() {
            ConsentManagerProperties realProps = new ConsentManagerProperties();
            realProps.setWebhookUrls(List.of());
            ConsentWebhookService svc = new ConsentWebhookService(realProps);
            assertThatCode(svc::validateWebhookUrls).doesNotThrowAnyException();
        }

        @Test @DisplayName("null URL list → no exception")
        void nullList_noException() {
            ConsentManagerProperties realProps = new ConsentManagerProperties();
            realProps.setWebhookUrls(null);
            ConsentWebhookService svc = new ConsentWebhookService(realProps);
            assertThatCode(svc::validateWebhookUrls).doesNotThrowAnyException();
        }
    }

    // ── buildPayload() — PHI opt-in and JSON content ──────────────────────

    @Nested @DisplayName("buildPayload() — content and PHI opt-in")
    class BuildPayloadTest {

        private ConsentWebhookService svcWithPatientIdRedacted;
        private ConsentWebhookService svcWithPatientIdIncluded;

        @BeforeEach
        void setUp() throws Exception {
            ConsentManagerProperties noPatient = new ConsentManagerProperties();
            noPatient.setWebhookIncludePatientId(false);
            svcWithPatientIdRedacted = new ConsentWebhookService(noPatient);

            ConsentManagerProperties withPatient = new ConsentManagerProperties();
            withPatient.setWebhookIncludePatientId(true);
            svcWithPatientIdIncluded = new ConsentWebhookService(withPatient);
        }

        private String buildPayload(ConsentWebhookService svc, ConsentRecord record) throws Exception {
            var method = ConsentWebhookService.class
                .getDeclaredMethod("buildPayload", String.class, ConsentRecord.class);
            method.setAccessible(true);
            return (String) method.invoke(svc, "consent.created", record);
        }

        private ConsentRecord record(String patientId) {
            ConsentRecord r = new ConsentRecord();
            r.setPatientId(patientId);
            r.setStatus(ConsentRecord.ConsentStatus.active);
            r.setProvisionType(ConsentRecord.ProvisionType.permit);
            return r;
        }

        @Test @DisplayName("patientId redacted when webhookIncludePatientId=false (default)")
        void patientId_redactedByDefault() throws Exception {
            String payload = buildPayload(svcWithPatientIdRedacted, record("Patient/p1"));
            assertThat(payload).contains("[redacted]");
            assertThat(payload).doesNotContain("Patient/p1");
        }

        @Test @DisplayName("patientId included when webhookIncludePatientId=true (opt-in)")
        void patientId_includedWhenOptedIn() throws Exception {
            String payload = buildPayload(svcWithPatientIdIncluded, record("Patient/p1"));
            assertThat(payload).contains("Patient/p1");
            assertThat(payload).doesNotContain("[redacted]");
        }

        @Test @DisplayName("payload contains event type")
        void payload_containsEventType() throws Exception {
            String payload = buildPayload(svcWithPatientIdRedacted, record("Patient/p1"));
            assertThat(payload).contains("\"event\"");
            assertThat(payload).contains("consent.created");
        }

        @Test @DisplayName("payload is valid JSON structure (has braces)")
        void payload_hasJsonStructure() throws Exception {
            String payload = buildPayload(svcWithPatientIdRedacted, record("Patient/p1"));
            assertThat(payload.trim()).startsWith("{");
            assertThat(payload.trim()).endsWith("}");
        }

        @Test @DisplayName("null patientId — payload builds without NPE")
        void nullPatientId_buildsWithoutException() throws Exception {
            assertThatCode(() -> buildPayload(svcWithPatientIdRedacted, record(null)))
                .doesNotThrowAnyException();
        }
    }

    // ── fire() — no-op when URL list is empty ─────────────────────────────

    @Nested @DisplayName("fire() — no-op when no URLs configured")
    class FireMethodTest {

        @Test @DisplayName("fireCreated with empty URL list → no exception")
        void fireCreated_emptyUrls_noException() {
            ConsentManagerProperties realProps = new ConsentManagerProperties();
            realProps.setWebhookUrls(List.of());
            ConsentWebhookService svc = new ConsentWebhookService(realProps);

            ConsentRecord r = new ConsentRecord();
            r.setStatus(ConsentRecord.ConsentStatus.active);
            r.setProvisionType(ConsentRecord.ProvisionType.permit);

            assertThatCode(() -> svc.fireCreated(r)).doesNotThrowAnyException();
        }

        @Test @DisplayName("fireRevoked with null URL list → no exception")
        void fireRevoked_nullUrls_noException() {
            ConsentManagerProperties realProps = new ConsentManagerProperties();
            realProps.setWebhookUrls(null);
            ConsentWebhookService svc = new ConsentWebhookService(realProps);

            assertThatCode(() -> svc.fireRevoked(new ConsentRecord())).doesNotThrowAnyException();
        }
    }

    // ── webhookIncludePatientId defaults to false ──────────────────────────

    @Test @DisplayName("OBS-B: webhookIncludePatientId defaults to false (PHI opt-in)")
    void webhookIncludePatientId_defaultsFalse() {
        ConsentManagerProperties p = new ConsentManagerProperties();
        assertThat(p.isWebhookIncludePatientId()).isFalse();
    }

    // Make assertThat available
    private static <T> org.assertj.core.api.AbstractAssert<?, T> assertThat(T actual) {
        return org.assertj.core.api.Assertions.assertThat(actual);
    }
    private static org.assertj.core.api.AbstractStringAssert<?> assertThat(String actual) {
        return org.assertj.core.api.Assertions.assertThat(actual);
    }
    private static org.assertj.core.api.AbstractBooleanAssert<?> assertThat(boolean actual) {
        return org.assertj.core.api.Assertions.assertThat(actual);
    }
}
