package com.ajfhir.consent.dto;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * BUG-B: Cross-field period validation — periodStart must be before periodEnd.
 */
class CreateConsentRequestValidationTest {

    private Validator validator;

    @BeforeEach
    void setUp() {
        validator = Validation.buildDefaultValidatorFactory().getValidator();
    }

    private CreateConsentRequest req(LocalDate start, LocalDate end) {
        return new CreateConsentRequest(
            "Patient/p1", "Device/app", "permit",
            List.of(), List.of(), start, end,
            "patient", null, null, null
        );
    }

    @Test
    void validPeriod_startBeforeEnd_noViolations() {
        var violations = validator.validate(
            req(LocalDate.of(2026, 1, 1), LocalDate.of(2027, 1, 1)));
        assertThat(violations).isEmpty();
    }

    @Test
    void validPeriod_nullStart_noViolations() {
        var violations = validator.validate(req(null, LocalDate.of(2027, 1, 1)));
        assertThat(violations).isEmpty();
    }

    @Test
    void validPeriod_nullEnd_noViolations() {
        var violations = validator.validate(req(LocalDate.of(2026, 1, 1), null));
        assertThat(violations).isEmpty();
    }

    @Test
    void validPeriod_bothNull_noViolations() {
        var violations = validator.validate(req(null, null));
        assertThat(violations).isEmpty();
    }

    @Test
    void invalidPeriod_startAfterEnd_hasViolation() {
        // BUG-B: previously this was accepted with no error
        var violations = validator.validate(
            req(LocalDate.of(2030, 1, 1), LocalDate.of(2025, 1, 1)));
        assertThat(violations).isNotEmpty();
        assertThat(violations.iterator().next().getMessage())
            .contains("periodStart");
    }

    @Test
    void invalidPeriod_startEqualsEnd_hasViolation() {
        // Same day: start must be BEFORE end, not equal
        var violations = validator.validate(
            req(LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 1)));
        assertThat(violations).isNotEmpty();
    }

    @Nested
    class ProvisionTypeValidation {

        @Test
        void invalidProvisionType_hasViolation() {
            var req = new CreateConsentRequest(
                "Patient/p1", null, "invalid",
                null, null, null, null, null, null, null, null);
            var violations = validator.validate(req);
            assertThat(violations).isNotEmpty();
        }

        @Test
        void validProvisionType_permit_noViolations() {
            var req = new CreateConsentRequest(
                "Patient/p1", null, "permit",
                null, null, null, null, null, null, null, null);
            var violations = validator.validate(req);
            // Filter to only provisionType violations
            var ptViolations = violations.stream()
                .filter(v -> "provisionType".equals(v.getPropertyPath().toString()))
                .toList();
            assertThat(ptViolations).isEmpty();
        }
    }

    @Nested
    class WebhookPatientIdTest {

        @Test
        void webhookIncludePatientId_defaultsFalse() {
            // OBS-B: verify the property default is false (opt-in, not opt-out)
            var props = new com.ajfhir.consent.config.ConsentManagerProperties();
            assertThat(props.isWebhookIncludePatientId()).isFalse();
        }
    }

    @Nested
    class ConsentScreenEnabledTest {

        @Test
        void consentScreenEnabled_defaultsFalse() {
            // BUG-A: verify code default matches application.yml default
            var props = new com.ajfhir.consent.config.ConsentManagerProperties();
            assertThat(props.isConsentScreenEnabled()).isFalse();
        }
    }
}
