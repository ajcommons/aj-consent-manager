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
package com.ajfhir.consent.controller;

import com.ajfhir.consent.dto.ConsentDecisionResult;
import com.ajfhir.consent.dto.CreateConsentRequest;
import com.ajfhir.consent.model.ConsentRecord;
import com.ajfhir.consent.model.ConsentRecord.ConsentStatus;
import com.ajfhir.consent.model.ConsentRecord.ProvisionType;
import com.ajfhir.consent.service.ConsentService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * T12 — Spring MVC tests for {@link ConsentApiController}.
 */
@WebMvcTest(ConsentApiController.class)
class ConsentApiControllerTest {

    @Autowired MockMvc     mockMvc;
    @MockBean  ConsentService consentService;

    private ObjectMapper mapper;

    @BeforeEach
    void setUp() {
        mapper = new ObjectMapper();
        mapper.registerModule(new JavaTimeModule());
    }

    private ConsentRecord sampleRecord() {
        ConsentRecord r = new ConsentRecord();
        r.setPatientId("Patient/patient-123");
        r.setActorReference("Device/my-smart-app");
        r.setStatus(ConsentStatus.active);
        r.setProvisionType(ProvisionType.permit);
        r.setResourceClasses(List.of("Observation", "Patient"));
        r.setPeriodStart(LocalDate.now());
        r.setPeriodEnd(LocalDate.now().plusYears(1));
        return r;
    }

    @Test
    @DisplayName("GET /api/consent/patient/{id} returns 200 with consent list")
    @WithMockUser(roles = "CLINICIAN")
    void getByPatient_returns200() throws Exception {
        when(consentService.getActiveConsents("Patient/patient-123"))
            .thenReturn(List.of(sampleRecord()));

        mockMvc.perform(get("/api/consent/patient/Patient/patient-123")
                .param("activeOnly", "true"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].patientId").value("Patient/patient-123"))
            .andExpect(jsonPath("$[0].provisionType").value("permit"));
    }

    @Test
    @DisplayName("GET /api/consent/{id} returns 404 when not found")
    @WithMockUser(roles = "CLINICIAN")
    void getById_returns404_whenNotFound() throws Exception {
        when(consentService.findById(99L)).thenReturn(Optional.empty());

        mockMvc.perform(get("/api/consent/99"))
            .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("POST /api/consent creates consent and returns 201")
    @WithMockUser(roles = "CLINICIAN")
    void create_returns201() throws Exception {
        CreateConsentRequest req = new CreateConsentRequest(
            "Patient/patient-123",
            "Device/my-smart-app",
            "permit",
            List.of("Observation"),
            List.of("patient/Observation.rs"),
            LocalDate.now(),
            LocalDate.now().plusYears(1),
            null,
            "GDPR Art.9",
            null,
            "Test"
        );
        when(consentService.create(any())).thenReturn(sampleRecord());

        mockMvc.perform(post("/api/consent")
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(req)))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.patientId").value("Patient/patient-123"));
    }

    @Test
    @DisplayName("POST /api/consent/evaluate returns decision result")
    @WithMockUser(roles = "CLINICIAN")
    void evaluate_returnsDecision() throws Exception {
        when(consentService.evaluate(
                "Patient/patient-123",
                "Device/my-smart-app",
                "Observation",
                "GET"))
            .thenReturn(ConsentDecisionResult.builder()
                .permitted(true)
                .provisionType("permit")
                .reason("Consent active")
                .build());

        mockMvc.perform(post("/api/consent/evaluate")
                .with(csrf())
                .param("patientId",       "Patient/patient-123")
                .param("actorReference",  "Device/my-smart-app")
                .param("resourceType",    "Observation")
                .param("httpMethod",      "GET"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.permitted").value(true))
            .andExpect(jsonPath("$.provisionType").value("permit"));
    }

    @Test
    @DisplayName("POST /api/consent/{id}/revoke returns 200")
    @WithMockUser(roles = "ADMIN")
    void revoke_returns200() throws Exception {
        when(consentService.revoke(eq(1L), anyString()))
            .thenReturn(sampleRecord());

        mockMvc.perform(post("/api/consent/1/revoke")
                .with(csrf())
                .param("reason", "Patient requested"))
            .andExpect(status().isOk());
    }

    @Test
    @DisplayName("Unauthenticated requests return 401")
    void unauthenticated_returns401() throws Exception {
        mockMvc.perform(get("/api/consent/1"))
            .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("PUT /api/consent/{id} updates consent and returns 200")
    @WithMockUser(roles = "CLINICIAN")
    void update_returns200() throws Exception {
        com.ajfhir.consent.dto.UpdateConsentRequest req =
            new com.ajfhir.consent.dto.UpdateConsentRequest(
                "permit", List.of("Observation"), List.of("patient/Observation.rs"),
                LocalDate.now().plusYears(2), null);
        when(consentService.update(eq(1L), any())).thenReturn(sampleRecord());

        mockMvc.perform(put("/api/consent/1")
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(req)))
            .andExpect(status().isOk());
    }

    @Test
    @DisplayName("GET /api/consent/fhir/{fhirId} returns 404 when not found")
    @WithMockUser(roles = "CLINICIAN")
    void getByFhirId_returns404_whenNotFound() throws Exception {
        when(consentService.findByFhirId("unknown-fhir-id")).thenReturn(Optional.empty());
        mockMvc.perform(get("/api/consent/fhir/unknown-fhir-id"))
            .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("GET /api/consent/admin/stats returns 200 for ADMIN")
    @WithMockUser(roles = "ADMIN")
    void adminStats_returns200() throws Exception {
        when(consentService.getStats())
            .thenReturn(new com.ajfhir.consent.dto.ConsentStats(5L, 2L, 100L));
        mockMvc.perform(get("/api/consent/admin/stats"))
            .andExpect(status().isOk());
    }

    @Test
    @DisplayName("GET /api/consent/admin/stats returns 403 for CLINICIAN")
    @WithMockUser(roles = "CLINICIAN")
    void adminStats_403_forClinician() throws Exception {
        mockMvc.perform(get("/api/consent/admin/stats"))
            .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("POST /api/consent/evaluate returns 400 for unknown fhirOperation")
    @WithMockUser(roles = "SYSTEM")
    void evaluate_badFhirOperation_returns400() throws Exception {
        mockMvc.perform(post("/api/consent/evaluate")
                .with(csrf())
                .param("patientId",       "Patient/p1")
                .param("actorReference",  "Device/a1")
                .param("resourceType",    "Observation")
                .param("fhirOperation",   "INVALID_OP"))
            .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("POST /api/consent returns 403 for SYSTEM role (write requires CLINICIAN+)")
    @WithMockUser(roles = "SYSTEM")
    void create_403_forSystem() throws Exception {
        CreateConsentRequest req = new CreateConsentRequest(
            "Patient/patient-123", "Device/a1", "permit",
            List.of(), List.of(), LocalDate.now(), LocalDate.now().plusYears(1),
            null, "GDPR", null, null);
        mockMvc.perform(post("/api/consent")
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(req)))
            .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("POST /api/consent with uppercase provisionType returns 400")
    @WithMockUser(roles = "CLINICIAN")
    void create_uppercaseProvisionType_returns400() throws Exception {
        // "PERMIT" should be rejected — only "permit" is valid
        String body = """
            {"patientId":"Patient/p1","actorReference":"Device/a1",
             "provisionType":"PERMIT","resourceClasses":[],"scopeValues":[],
             "periodStart":"2025-01-01","periodEnd":"2026-01-01"}
            """;
        mockMvc.perform(post("/api/consent")
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("PUT /api/consent/{id} returns 404 when CLINICIAN does not own the record")
    @WithMockUser(roles = "CLINICIAN")
    void update_notOwned_returns404() throws Exception {
        // Record belongs to a different patient than the authenticated user
        ConsentRecord otherPatient = sampleRecord();
        otherPatient.setPatientId("Patient/someone-else");
        when(consentService.findById(1L)).thenReturn(java.util.Optional.of(otherPatient));

        mockMvc.perform(put("/api/consent/1")
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
            .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("POST /api/consent/1/revoke returns 404 when CLINICIAN does not own the record")
    @WithMockUser(roles = "CLINICIAN")
    void revoke_notOwned_returns404() throws Exception {
        ConsentRecord otherPatient = sampleRecord();
        otherPatient.setPatientId("Patient/someone-else");
        when(consentService.findById(1L)).thenReturn(java.util.Optional.of(otherPatient));

        mockMvc.perform(post("/api/consent/1/revoke")
                .with(csrf()))
            .andExpect(status().isNotFound());
    }

}