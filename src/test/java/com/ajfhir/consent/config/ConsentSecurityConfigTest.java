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

import com.ajfhir.consent.service.ConsentService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Runtime security chain tests for ConsentSecurityConfig.
 *
 * Previously: one static file-content check (string position comparison).
 * That verified the source text but did not run Spring Security at all.
 *
 * Now: @SpringBootTest + MockMvc actually boots the security filter chains
 * and verifies that HTTP requests are permitted/denied at runtime — not
 * just that certain strings appear in the source file in a certain order.
 *
 * SEC-A regression: CLINICIAN must be denied GET /api/consent/admin/stats.
 * Chain 1 / Chain 3: unauthenticated requests denied correctly.
 * Swagger UI: permit-all for developer convenience.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ConsentSecurityConfigTest {

    @Autowired MockMvc mockMvc;

    // Mock the service so Spring context can boot without a real DB connection
    @MockBean ConsentService consentService;

    // ── SEC-A: CLINICIAN blocked from /api/consent/admin/** ───────────────────

    @Nested @DisplayName("SEC-A: Admin endpoints require ADMIN, not CLINICIAN")
    class AdminEndpointAccessControl {

        @Test
        @DisplayName("Unauthenticated GET /api/consent/admin/stats → 401")
        void unauthenticated_adminStats_returns401() throws Exception {
            mockMvc.perform(get("/api/consent/admin/stats"))
                .andExpect(status().isUnauthorized());
        }

        @Test
        @WithMockUser(roles = "CLINICIAN")
        @DisplayName("CLINICIAN GET /api/consent/admin/stats → 403 (SEC-A: admin rule fires first)")
        void clinician_adminStats_returns403() throws Exception {
            // This is the SEC-A regression test.
            // Previously /api/consent/** (CLINICIAN|ADMIN) was matched first,
            // so CLINICIAN tokens could reach /api/consent/admin/* at filter level.
            // After SEC-A fix, /api/consent/admin/** is the first rule and
            // requires ADMIN — CLINICIAN is correctly denied.
            mockMvc.perform(get("/api/consent/admin/stats"))
                .andExpect(status().isForbidden());
        }

        @Test
        @WithMockUser(roles = "ADMIN")
        @DisplayName("ADMIN GET /api/consent/admin/stats → not 403 (reaches controller)")
        void admin_adminStats_isNotForbidden() throws Exception {
            // ADMIN is allowed through the security filter chain.
            // May get 404/500 if service mock returns null — that's fine,
            // we're testing security, not the controller logic.
            mockMvc.perform(get("/api/consent/admin/stats"))
                .andExpect(status().isNot(status().isForbidden().getMatcher()));
        }
    }

    // ── Chain 2: General REST API access ──────────────────────────────────────

    @Nested @DisplayName("Chain 2: REST API authentication")
    class RestApiAuth {

        @Test
        @DisplayName("Unauthenticated GET /api/consent/1 → 401")
        void unauthenticated_getById_returns401() throws Exception {
            mockMvc.perform(get("/api/consent/1"))
                .andExpect(status().isUnauthorized());
        }

        @Test
        @WithMockUser(roles = "CLINICIAN")
        @DisplayName("CLINICIAN GET /api/consent/patient/{id} → not 403")
        void clinician_getByPatient_isNotForbidden() throws Exception {
            mockMvc.perform(get("/api/consent/patient/Patient/test-123"))
                .andExpect(status().isNot(status().isForbidden().getMatcher()));
        }
    }

    // ── Swagger UI: permit-all ─────────────────────────────────────────────────

    @Nested @DisplayName("Swagger UI / OpenAPI spec — permit-all")
    class SwaggerUiAccess {

        @Test
        @DisplayName("GET /v3/api-docs → not 401 (permit-all for developer convenience)")
        void apiDocs_permitAll() throws Exception {
            mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isNot(status().isUnauthorized().getMatcher()));
        }
    }

    // ── Chain 1: FHIR metadata ─────────────────────────────────────────────────

    @Nested @DisplayName("Chain 1: FHIR /fhir/metadata permit-all")
    class FhirMetadata {

        @Test
        @DisplayName("GET /fhir/metadata → not 401 (capability statement is public)")
        void fhirMetadata_permitAll() throws Exception {
            mockMvc.perform(get("/fhir/metadata"))
                .andExpect(status().isNot(status().isUnauthorized().getMatcher()));
        }
    }

    // Static rule-order regression (kept for documentation value)
    @Test
    @DisplayName("Source: /api/consent/admin/** declared before /api/consent/** (SEC-A order)")
    void adminRuleComesBeforeWildcardInSource() throws Exception {
        // This static check is kept alongside the runtime tests above.
        // The runtime tests are the real guard; this documents the intent.
        var source = new java.io.File(
            "src/main/java/com/ajfhir/consent/config/ConsentSecurityConfig.java");
        if (!source.exists()) return; // different working dir — skip

        String content = java.nio.file.Files.readString(source.toPath());
        int adminPos    = content.indexOf("/api/consent/admin/**");
        int wildcardPos = content.indexOf("/api/consent/**");
        org.assertj.core.api.Assertions.assertThat(adminPos)
            .as("SEC-A: admin rule must appear before wildcard in source")
            .isLessThan(wildcardPos);
    }
}
