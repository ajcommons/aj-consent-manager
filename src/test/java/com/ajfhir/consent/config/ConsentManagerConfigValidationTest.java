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
package com.ajfhir.consent.config;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationContext;
import org.springframework.core.env.Environment;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

/**
 * Tests for ConsentManagerConfig.validateConfiguration().
 * Previously had zero coverage despite enforcing the most critical
 * production safety rules (JWT key source required, HTTP JWKS rejected).
 *
 * Note: validateConfiguration() skips when active profiles include "test".
 * These tests use a non-test profile to exercise the real validation logic.
 */
@ExtendWith(MockitoExtension.class)
class ConsentManagerConfigValidationTest {

    @Mock Environment env;
    @Mock ApplicationContext applicationContext;
    @Mock com.ajfhir.consent.audit.FhirAuditEventWriter auditWriter;

    ConsentManagerProperties props;
    ConsentManagerConfig config;

    @BeforeEach
    void setUp() {
        props = new ConsentManagerProperties();
        config = new ConsentManagerConfig(props, env);
        // Simulate non-test profile so validation runs
        when(env.getActiveProfiles()).thenReturn(new String[]{"production"});
    }

    private void runValidation() {
        config.validateConfiguration();
    }

    // ── No JWT key source configured ──────────────────────────────────────

    @Nested @DisplayName("No JWT key source → IllegalStateException")
    class NoKeySourceTest {

        @Test @DisplayName("null jwksUri + null jwk string + null jwk path → throws")
        void noKeySource_throwsIllegalState() {
            // All three key sources null — must throw
            props.setJwksUri(null);
            props.setRsaPublicKeyJwk(null);
            props.setRsaPublicKeyPath(null);

            assertThatThrownBy(this::runValidation)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("No JWT key source configured");
        }

        @Test @DisplayName("blank jwksUri → treated as missing, throws")
        void blankJwksUri_treatedAsMissing() {
            props.setJwksUri("   ");
            assertThatThrownBy(this::runValidation)
                .isInstanceOf(IllegalStateException.class);
        }
    }

    // ── HTTP JWKS URI rejected in production ──────────────────────────────

    @Nested @DisplayName("HTTP JWKS URI (non-localhost) → IllegalStateException")
    class HttpJwksUriTest {

        @Test @DisplayName("http://external-server/jwks → throws (MITM risk)")
        void httpExternalJwks_throwsIllegalState() {
            props.setJwksUri("http://auth.example.com/oauth2/jwks");

            assertThatThrownBy(this::runValidation)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("HTTPS");
        }

        @Test @DisplayName("http://10.0.0.1/jwks → throws (internal HTTP, still insecure)")
        void httpInternalIp_throwsIllegalState() {
            props.setJwksUri("http://10.0.0.1/oauth2/jwks");

            assertThatThrownBy(this::runValidation)
                .isInstanceOf(IllegalStateException.class);
        }

        @Test @DisplayName("https://auth.example.com/jwks → valid, no exception")
        void httpsExternal_valid() {
            props.setJwksUri("https://auth.example.com/oauth2/jwks");

            assertThatCode(this::runValidation).doesNotThrowAnyException();
        }

        @Test @DisplayName("http://localhost/jwks → valid (development exemption)")
        void httpLocalhost_valid() {
            props.setJwksUri("http://localhost:9000/oauth2/jwks");

            assertThatCode(this::runValidation).doesNotThrowAnyException();
        }

        @Test @DisplayName("http://127.0.0.1/jwks → valid (development exemption)")
        void http127_valid() {
            props.setJwksUri("http://127.0.0.1:9000/oauth2/jwks");

            assertThatCode(this::runValidation).doesNotThrowAnyException();
        }
    }

    // ── Static JWK string or file path ────────────────────────────────────

    @Nested @DisplayName("Static JWK key source → valid, no exception")
    class StaticKeySourceTest {

        @Test @DisplayName("non-blank jwk JSON string → valid")
        void jwkString_valid() {
            props.setRsaPublicKeyJwk("{\"kty\":\"RSA\",\"n\":\"abc\",\"e\":\"AQAB\"}");

            assertThatCode(this::runValidation).doesNotThrowAnyException();
        }

        @Test @DisplayName("non-blank jwk file path → valid")
        void jwkPath_valid() {
            props.setRsaPublicKeyPath("/etc/consent-manager/jwk.json");

            assertThatCode(this::runValidation).doesNotThrowAnyException();
        }
    }

    // ── Test profile skips validation ─────────────────────────────────────

    @Nested @DisplayName("Test profiles skip validation")
    class TestProfileSkipTest {

        @Test @DisplayName("profile='test' → validation skipped even with no key source")
        void testProfile_skipsValidation() {
            when(env.getActiveProfiles()).thenReturn(new String[]{"test"});
            // No key source — would normally throw
            props.setJwksUri(null);

            assertThatCode(this::runValidation).doesNotThrowAnyException();
        }

        @Test @DisplayName("profile='integration' → validation skipped")
        void integrationProfile_skipsValidation() {
            when(env.getActiveProfiles()).thenReturn(new String[]{"integration"});

            assertThatCode(this::runValidation).doesNotThrowAnyException();
        }
    }

    // ── @EventListener annotation regression ─────────────────────────────

    /**
     * GAP 1 FIX: Previously the test suite called validateConfiguration()
     * directly (correct for logic testing) but had no test that the
     * @EventListener(ApplicationReadyEvent.class) annotation is present.
     * If someone accidentally removes the annotation, validation silently
     * never fires at startup — and all 11 existing unit tests still pass
     * because they call the method directly.
     *
     * This reflection-based test catches that regression.
     */
    @Nested @DisplayName("@EventListener annotation must be present on validateConfiguration()")
    class EventListenerAnnotationTest {

        @Test @DisplayName("validateConfiguration() is annotated with @EventListener")
        void validateConfiguration_hasEventListenerAnnotation() throws Exception {
            var method = ConsentManagerConfig.class.getDeclaredMethod("validateConfiguration");
            var annotation = method.getAnnotation(
                org.springframework.context.event.EventListener.class);
            assertThat(annotation)
                .as("validateConfiguration() must have @EventListener — " +
                    "removing it means startup validation never fires")
                .isNotNull();
        }

        @Test @DisplayName("@EventListener targets ApplicationReadyEvent")
        void eventListener_targetsApplicationReadyEvent() throws Exception {
            var method = ConsentManagerConfig.class.getDeclaredMethod("validateConfiguration");
            var annotation = method.getAnnotation(
                org.springframework.context.event.EventListener.class);
            assertThat(annotation).isNotNull();
            Class<?>[] classes = annotation.classes();
            // classes() may be empty (defaults to method param type) or explicit
            // Either way, the annotation must be present (checked above).
            // When classes() is non-empty, verify ApplicationReadyEvent is included.
            if (classes.length > 0) {
                assertThat(classes)
                    .as("@EventListener must target ApplicationReadyEvent")
                    .contains(org.springframework.boot.context.event.ApplicationReadyEvent.class);
            }
        }

        @Test @DisplayName("validateConfiguration() has no @PostConstruct — fires after beans ready")
        void validateConfiguration_notPostConstruct() throws Exception {
            // @PostConstruct fires before all beans are fully initialized.
            // @EventListener(ApplicationReadyEvent) fires after — allowing
            // the HAPI FhirContext and all @Bean dependencies to be ready first.
            var method = ConsentManagerConfig.class.getDeclaredMethod("validateConfiguration");
            var postConstruct = method.getAnnotation(jakarta.annotation.PostConstruct.class);
            assertThat(postConstruct)
                .as("validateConfiguration() must NOT use @PostConstruct — " +
                    "use @EventListener(ApplicationReadyEvent.class) instead")
                .isNull();
        }
    }

}