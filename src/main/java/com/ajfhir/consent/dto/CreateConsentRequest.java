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
package com.ajfhir.consent.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.Constraint;
import jakarta.validation.Payload;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

import java.time.LocalDate;
import java.util.List;

/**
 * Request body for creating a new consent record.
 * Used by {@link com.ajfhir.consent.controller.ConsentApiController#create}
 */
/**
 * BUG-B FIX: cross-field constraint ensuring periodStart is before periodEnd.
 * Previously both dates were accepted independently with no check that the
 * period was valid. A consent with periodStart=2030, periodEnd=2025 would be
 * created and stored but isEffective() would always return false — the record
 * could never match any consent check, silently denying the patient.
 */
@CreateConsentRequest.ValidPeriod
public record CreateConsentRequest(

    /** FHIR Patient reference, e.g. {@code Patient/patient-123}. Required. */
    /**
     * FHIR Patient reference, e.g. {@code Patient/patient-123}.
     *
     * <p>May be null for {@code user/} and {@code system/} context consents
     * where the consent applies to all patients the actor can access
     * (not to a specific patient).
     *
     * <p>When non-null, must match FHIR logical ID format (R-2 fix).
     */
    @jakarta.validation.constraints.Pattern(
        regexp = "^(Patient/)?[A-Za-z0-9\\-\\.]{1,64}$",
        message = "patientId must be a valid FHIR logical ID (alphanumeric, hyphens, dots; max 64 chars)"
    )
    String patientId,

    /**
     * FHIR Device/Organisation reference for the actor.
     * e.g. {@code Device/my-smart-app}.
     * Null or blank = consent applies to all actors.
     */
    String actorReference,

    /**
     * Provision type: {@code permit} or {@code deny}.
     */
    @Pattern(
        regexp = "^(permit|deny)$",
        message = "provisionType must be 'permit' or 'deny'")
    @NotBlank
    String provisionType,

    /**
     * FHIR resource types this consent covers.
     * Empty list = all resource types (wildcard).
     * e.g. {@code ["Observation", "Patient"]}
     */
    @jakarta.validation.constraints.Size(max = 50) List<String> resourceClasses,

    /**
     * SMART scope strings this consent is tied to.
     * e.g. {@code ["patient/Observation.rs", "patient/Patient.rs"]}
     */
    @jakarta.validation.constraints.Size(max = 50) List<String> scopeValues,

    /** Consent valid-from date. Null = no start restriction. */
    LocalDate periodStart,

    /** Consent valid-to date. Null = no end restriction. */
    LocalDate periodEnd,

    /**
     * SMART scope context discriminator.
     * <ul>
     *   <li>{@code "patient"} — consent tied to a specific patient (default when patientId is set)
     *   <li>{@code "user"}   — clinician-level access to any patient (default when patientId is null)
     *   <li>{@code "system"} — backend service access without patient context
     * </ul>
     * If null or blank, derived automatically from patientId presence.
     */
    @jakarta.validation.constraints.Pattern(
        regexp = "^(patient|user|system)?$",
        message = "scopeContext must be 'patient', 'user', or 'system'")
    String scopeContext,

    /**
     * Regulatory framework: {@code GDPR Art.9}, {@code HTI-1}, {@code DISHA}, etc.
     */
    String regulatoryBasis,

    /** Organisation that captured this consent. */
    String organisationId,

    /** Clinical context note. */
    String note

) {

    /**
     * Cross-field constraint: periodStart must be before or equal to periodEnd.
     * Spring validates this via the record-level @ValidPeriod annotation above.
     */
    @java.lang.annotation.Target({java.lang.annotation.ElementType.TYPE})
    @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
    @Constraint(validatedBy = PeriodValidator.class)
    public @interface ValidPeriod {
        String message() default "periodStart must be before periodEnd";
        Class<?>[] groups() default {};
        Class<? extends Payload>[] payload() default {};
    }

    class PeriodValidator
            implements ConstraintValidator<ValidPeriod, CreateConsentRequest> {
        @Override
        public boolean isValid(CreateConsentRequest req,
                               ConstraintValidatorContext ctx) {
            if (req == null) return true;
            if (req.periodStart() == null || req.periodEnd() == null) return true;
            if (!req.periodStart().isBefore(req.periodEnd())) {
                ctx.disableDefaultConstraintViolation();
                ctx.buildConstraintViolationWithTemplate(
                    "periodStart (" + req.periodStart() + ") must be before " +
                    "periodEnd (" + req.periodEnd() + ")")
                    .addPropertyNode("periodEnd")
                    .addConstraintViolation();
                return false;
            }
            return true;
        }
    }
}
