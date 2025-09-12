package com.ajfhir.consent.model;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Unit tests for ConsentRecord business methods.
 * isEffective(), coversResource(), coversOperation(),
 * derivePermittedOperationsFromScopes(), setScopeContext() validation.
 */
class ConsentRecordBusinessMethodTest {

    private ConsentRecord record;

    @BeforeEach
    void setUp() {
        record = new ConsentRecord();
        record.setStatus(ConsentRecord.ConsentStatus.active);
    }

    // ── isEffective() ─────────────────────────────────────────────────────

    @Nested @DisplayName("isEffective()")
    class IsEffectiveTest {

        @Test @DisplayName("active + no period = effective")
        void active_noPeriod_isEffective() {
            assertThat(record.isEffective()).isTrue();
        }

        @Test @DisplayName("inactive = not effective regardless of period")
        void inactive_notEffective() {
            record.setStatus(ConsentRecord.ConsentStatus.inactive);
            assertThat(record.isEffective()).isFalse();
        }

        @Test @DisplayName("draft = not effective")
        void draft_notEffective() {
            record.setStatus(ConsentRecord.ConsentStatus.draft);
            assertThat(record.isEffective()).isFalse();
        }

        @Test @DisplayName("entered_in_error = not effective")
        void entered_in_error_notEffective() {
            record.setStatus(ConsentRecord.ConsentStatus.entered_in_error);
            assertThat(record.isEffective()).isFalse();
        }

        @Test @DisplayName("periodEnd = today (inclusive upper bound) = effective")
        void periodEnd_today_isEffective() {
            record.setPeriodEnd(LocalDate.now());
            assertThat(record.isEffective()).isTrue();
        }

        @Test @DisplayName("periodStart = today (inclusive lower bound) = effective")
        void periodStart_today_isEffective() {
            record.setPeriodStart(LocalDate.now());
            assertThat(record.isEffective()).isTrue();
        }

        @Test @DisplayName("periodEnd = yesterday = not effective (expired)")
        void periodEnd_yesterday_notEffective() {
            record.setPeriodEnd(LocalDate.now().minusDays(1));
            assertThat(record.isEffective()).isFalse();
        }

        @Test @DisplayName("periodStart = tomorrow = not effective (future)")
        void periodStart_tomorrow_notEffective() {
            record.setPeriodStart(LocalDate.now().plusDays(1));
            assertThat(record.isEffective()).isFalse();
        }

        @Test @DisplayName("valid period: start=yesterday, end=tomorrow = effective")
        void validPeriod_isEffective() {
            record.setPeriodStart(LocalDate.now().minusDays(1));
            record.setPeriodEnd(LocalDate.now().plusDays(1));
            assertThat(record.isEffective()).isTrue();
        }

        @Test @DisplayName("far-future period: not effective yet")
        void futurePeriod_notEffective() {
            record.setPeriodStart(LocalDate.now().plusDays(1));
            record.setPeriodEnd(LocalDate.now().plusYears(1));
            assertThat(record.isEffective()).isFalse();
        }

        @Test @DisplayName("long-expired period: not effective")
        void longExpiredPeriod_notEffective() {
            record.setPeriodStart(LocalDate.of(2020, 1, 1));
            record.setPeriodEnd(LocalDate.of(2021, 1, 1));
            assertThat(record.isEffective()).isFalse();
        }
    }

    // ── coversResource() ──────────────────────────────────────────────────

    @Nested @DisplayName("coversResource()")
    class CoversResourceTest {

        @Test @DisplayName("empty resourceClasses = wildcard (covers any resource)")
        void emptyList_coversAll() {
            record.setResourceClasses(List.of());
            assertThat(record.coversResource("Observation")).isTrue();
            assertThat(record.coversResource("Patient")).isTrue();
            assertThat(record.coversResource("AnythingAtAll")).isTrue();
        }

        @Test @DisplayName("exact case match is covered")
        void exactMatch_covered() {
            record.setResourceClasses(List.of("Observation", "Condition"));
            assertThat(record.coversResource("Observation")).isTrue();
            assertThat(record.coversResource("Condition")).isTrue();
        }

        @Test @DisplayName("case-insensitive match is covered")
        void caseInsensitive_covered() {
            record.setResourceClasses(List.of("Observation"));
            assertThat(record.coversResource("observation")).isTrue();
            assertThat(record.coversResource("OBSERVATION")).isTrue();
        }

        @Test @DisplayName("non-matching resource type is NOT covered")
        void noMatch_notCovered() {
            record.setResourceClasses(List.of("Observation", "Condition"));
            assertThat(record.coversResource("Patient")).isFalse();
            assertThat(record.coversResource("MedicationRequest")).isFalse();
            assertThat(record.coversResource("")).isFalse();
        }

        @Test @DisplayName("single-element list — only that resource covered")
        void singleElement_onlyThatResource() {
            record.setResourceClasses(List.of("Patient"));
            assertThat(record.coversResource("Patient")).isTrue();
            assertThat(record.coversResource("Observation")).isFalse();
        }
    }

    // ── coversOperation() ─────────────────────────────────────────────────

    @Nested @DisplayName("coversOperation() — letter codes")
    class CoversOperationTest {

        @Test @DisplayName("blank permittedOperations = wildcard")
        void blank_wildcard() {
            record.setPermittedOperations("");
            for (ConsentRecord.FhirOperation op : ConsentRecord.FhirOperation.values()) {
                assertThat(record.coversOperation(op)).isTrue();
            }
        }

        @Test @DisplayName("null permittedOperations = wildcard")
        void null_wildcard() {
            record.setPermittedOperations(null);
            assertThat(record.coversOperation(ConsentRecord.FhirOperation.READ)).isTrue();
            assertThat(record.coversOperation(ConsentRecord.FhirOperation.DELETE)).isTrue();
        }

        @Test @DisplayName("'r' → READ yes, SEARCH no")
        void r_readYes_searchNo() {
            record.setPermittedOperations("r");
            assertThat(record.coversOperation(ConsentRecord.FhirOperation.READ)).isTrue();
            assertThat(record.coversOperation(ConsentRecord.FhirOperation.SEARCH)).isFalse();
        }

        @Test @DisplayName("'s' → SEARCH yes, READ no")
        void s_searchYes_readNo() {
            record.setPermittedOperations("s");
            assertThat(record.coversOperation(ConsentRecord.FhirOperation.SEARCH)).isTrue();
            assertThat(record.coversOperation(ConsentRecord.FhirOperation.READ)).isFalse();
        }

        @Test @DisplayName("'rs' → READ and SEARCH yes, CREATE no")
        void rs_readAndSearch_noCreate() {
            record.setPermittedOperations("rs");
            assertThat(record.coversOperation(ConsentRecord.FhirOperation.READ)).isTrue();
            assertThat(record.coversOperation(ConsentRecord.FhirOperation.SEARCH)).isTrue();
            assertThat(record.coversOperation(ConsentRecord.FhirOperation.CREATE)).isFalse();
            assertThat(record.coversOperation(ConsentRecord.FhirOperation.UPDATE)).isFalse();
            assertThat(record.coversOperation(ConsentRecord.FhirOperation.DELETE)).isFalse();
        }

        @Test @DisplayName("'c' → CREATE yes, READ no")
        void c_createYes_readNo() {
            record.setPermittedOperations("c");
            assertThat(record.coversOperation(ConsentRecord.FhirOperation.CREATE)).isTrue();
            assertThat(record.coversOperation(ConsentRecord.FhirOperation.READ)).isFalse();
        }

        @Test @DisplayName("'u' → UPDATE yes")
        void u_updateYes() {
            record.setPermittedOperations("u");
            assertThat(record.coversOperation(ConsentRecord.FhirOperation.UPDATE)).isTrue();
            assertThat(record.coversOperation(ConsentRecord.FhirOperation.READ)).isFalse();
        }

        @Test @DisplayName("'d' → DELETE yes")
        void d_deleteYes() {
            record.setPermittedOperations("d");
            assertThat(record.coversOperation(ConsentRecord.FhirOperation.DELETE)).isTrue();
            assertThat(record.coversOperation(ConsentRecord.FhirOperation.READ)).isFalse();
        }

        @Test @DisplayName("'cruds' → all five named operations yes")
        void cruds_allOps() {
            record.setPermittedOperations("cruds");
            assertThat(record.coversOperation(ConsentRecord.FhirOperation.CREATE)).isTrue();
            assertThat(record.coversOperation(ConsentRecord.FhirOperation.READ)).isTrue();
            assertThat(record.coversOperation(ConsentRecord.FhirOperation.UPDATE)).isTrue();
            assertThat(record.coversOperation(ConsentRecord.FhirOperation.DELETE)).isTrue();
            assertThat(record.coversOperation(ConsentRecord.FhirOperation.SEARCH)).isTrue();
        }

        @Test @DisplayName("OTHER is always permitted (no letter code = char 0 → wildcard)")
        void other_alwaysPermitted_evenWhenRestricted() {
            record.setPermittedOperations("r"); // restricted to READ only
            // OTHER has no defined letter → treated as wildcard (char 0)
            assertThat(record.coversOperation(ConsentRecord.FhirOperation.OTHER)).isTrue();
        }

        @Test @DisplayName("letter order in string is irrelevant — 'sr' same as 'rs'")
        void letterOrder_irrelevant() {
            record.setPermittedOperations("sr");
            assertThat(record.coversOperation(ConsentRecord.FhirOperation.READ)).isTrue();
            assertThat(record.coversOperation(ConsentRecord.FhirOperation.SEARCH)).isTrue();
        }
    }

    // ── derivePermittedOperationsFromScopes() ─────────────────────────────

    @Nested @DisplayName("derivePermittedOperationsFromScopes()")
    class DerivePermittedOperationsTest {

        @Test @DisplayName("empty scopeValues → wildcard ''")
        void empty_wildcard() {
            record.setScopeValues(List.of());
            assertThat(record.getPermittedOperations()).isEqualTo("");
        }

        @Test @DisplayName("null scopeValues → wildcard ''")
        void null_wildcard() {
            record.setScopeValues(null);
            assertThat(record.getPermittedOperations()).isEqualTo("");
        }

        @Test @DisplayName("patient/Observation.rs → contains 'r' and 's'")
        void rs_derivesRS() {
            record.setScopeValues(List.of("patient/Observation.rs"));
            assertThat(record.getPermittedOperations()).contains("r").contains("s");
            assertThat(record.getPermittedOperations()).doesNotContain("c");
            assertThat(record.getPermittedOperations()).doesNotContain("u");
            assertThat(record.getPermittedOperations()).doesNotContain("d");
        }

        @Test @DisplayName("SMART v1 .read → 'rs'")
        void smartV1_read_rs() {
            record.setScopeValues(List.of("patient/Observation.read"));
            assertThat(record.getPermittedOperations()).contains("r");
            assertThat(record.getPermittedOperations()).contains("s");
            assertThat(record.getPermittedOperations()).doesNotContain("c");
        }

        @Test @DisplayName("SMART v1 .write → 'cud'")
        void smartV1_write_cud() {
            record.setScopeValues(List.of("patient/Observation.write"));
            assertThat(record.getPermittedOperations()).contains("c");
            assertThat(record.getPermittedOperations()).contains("u");
            assertThat(record.getPermittedOperations()).contains("d");
            assertThat(record.getPermittedOperations()).doesNotContain("r");
            assertThat(record.getPermittedOperations()).doesNotContain("s");
        }

        @Test @DisplayName("patient/Observation.* → wildcard ''")
        void wildcard_suffix_derivesWildcard() {
            record.setScopeValues(List.of("patient/Observation.*"));
            assertThat(record.getPermittedOperations()).isEqualTo("");
        }

        @Test @DisplayName("non-FHIR scopes (openid, launch, fhirUser) → wildcard ''")
        void nonFhirScopes_wildcard() {
            record.setScopeValues(List.of("openid", "launch", "fhirUser", "launch/patient"));
            assertThat(record.getPermittedOperations()).isEqualTo("");
        }

        @Test @DisplayName("mixed FHIR + non-FHIR → only FHIR letters")
        void mixed_onlyFhirLetters() {
            record.setScopeValues(List.of("openid", "patient/Observation.rs"));
            assertThat(record.getPermittedOperations()).contains("r");
            assertThat(record.getPermittedOperations()).contains("s");
        }

        @Test @DisplayName("multiple scopes → union of letters, no duplicates")
        void multipleScopes_unionNoDuplicates() {
            record.setScopeValues(List.of("patient/Observation.rs", "patient/Condition.c"));
            String ops = record.getPermittedOperations();
            assertThat(ops).contains("r").contains("s").contains("c");
            assertThat(ops).doesNotContain("u").doesNotContain("d");
            // No duplicate letters
            assertThat(ops.chars().filter(ch -> ch == 'r').count()).isEqualTo(1);
            assertThat(ops.chars().filter(ch -> ch == 's').count()).isEqualTo(1);
        }

        @Test @DisplayName("patient/*.rs wildcard resource — letters still extracted")
        void wildcardResource_lettersExtracted() {
            record.setScopeValues(List.of("patient/*.rs"));
            assertThat(record.getPermittedOperations()).contains("r");
            assertThat(record.getPermittedOperations()).contains("s");
        }

        @Test @DisplayName("scope with unknown letters ignored — only rscud pass through")
        void unknownLetters_ignored() {
            // 'x' and 'z' are not valid operation letters
            record.setScopeValues(List.of("patient/Observation.rxz"));
            String ops = record.getPermittedOperations();
            assertThat(ops).contains("r");
            assertThat(ops).doesNotContain("x");
            assertThat(ops).doesNotContain("z");
        }
    }

    // ── setScopeContext() validation ──────────────────────────────────────

    @Nested @DisplayName("setScopeContext() validation")
    class ScopeContextValidationTest {

        @Test
        void patient_valid() {
            record.setScopeContext("patient");
            assertThat(record.getScopeContext()).isEqualTo("patient");
        }

        @Test
        void user_valid() {
            record.setScopeContext("user");
            assertThat(record.getScopeContext()).isEqualTo("user");
        }

        @Test
        void system_valid() {
            record.setScopeContext("system");
            assertThat(record.getScopeContext()).isEqualTo("system");
        }

        @Test
        void null_defaultsToPatient() {
            record.setScopeContext(null);
            assertThat(record.getScopeContext()).isEqualTo("patient");
        }

        @Test
        void invalid_throwsIllegalArgument() {
            assertThatThrownBy(() -> record.setScopeContext("admin"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("scopeContext");
        }

        @Test
        void emptyString_throwsIllegalArgument() {
            assertThatThrownBy(() -> record.setScopeContext(""))
                .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void PATIENT_uppercase_throwsIllegalArgument() {
            // Case-sensitive — "PATIENT" is not "patient"
            assertThatThrownBy(() -> record.setScopeContext("PATIENT"))
                .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
