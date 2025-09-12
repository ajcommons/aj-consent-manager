package com.ajfhir.consent.interceptor;

import ca.uhn.fhir.rest.api.server.RequestDetails;
import com.ajfhir.consent.audit.ConsentAuditService;
import com.ajfhir.consent.dto.ConsentDecisionResult;
import com.ajfhir.consent.model.ConsentRecord;
import com.ajfhir.consent.service.ConsentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.lang.reflect.Method;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/**
 * Tests for extractPatientIdFromRequest() URL pattern matching,
 * toFhirOperation() mapping, and sanitiseLog() injection prevention.
 * These are private methods tested via reflection.
 */
@ExtendWith(MockitoExtension.class)
class PatientIdExtractionTest {

    @Mock ConsentService          consentService;
    @Mock TokenClaimsExtractor    tokenExtractor;
    @Mock ConsentAuditService     auditService;

    ConsentEnforcementInterceptor interceptor;

    @BeforeEach
    void setUp() {
        interceptor = new ConsentEnforcementInterceptor(consentService, tokenExtractor, auditService);
    }

    private String extractPatientId(RequestDetails rd) throws Exception {
        Method m = ConsentEnforcementInterceptor.class
            .getDeclaredMethod("extractPatientIdFromRequest", RequestDetails.class);
        m.setAccessible(true);
        return (String) m.invoke(interceptor, rd);
    }

    private ConsentRecord.FhirOperation toFhirOp(ca.uhn.fhir.rest.api.RestOperationTypeEnum op)
            throws Exception {
        Method m = ConsentEnforcementInterceptor.class
            .getDeclaredMethod("toFhirOperation", ca.uhn.fhir.rest.api.RestOperationTypeEnum.class);
        m.setAccessible(true);
        return (ConsentRecord.FhirOperation) m.invoke(interceptor, op);
    }

    // ── extractPatientIdFromRequest ────────────────────────────────────────

    @Nested @DisplayName("extractPatientIdFromRequest()")
    class ExtractPatientIdTest {

        @Test @DisplayName("Block 1: Patient resource read → Patient/{id}")
        void patientResourceRead_extractsId() throws Exception {
            RequestDetails rd = mock(RequestDetails.class);
            when(rd.getResourceName()).thenReturn("Patient");
            ca.uhn.fhir.model.primitive.IdDt idDt = new ca.uhn.fhir.model.primitive.IdDt("patient-123");
            when(rd.getId()).thenReturn(idDt);

            String patientId = extractPatientId(rd);
            assertThat(patientId).isEqualTo("Patient/patient-123");
        }

        @Test @DisplayName("Block 1: Patient resource with null id → null")
        void patientResource_nullId_returnsNull() throws Exception {
            RequestDetails rd = mock(RequestDetails.class);
            when(rd.getResourceName()).thenReturn("Patient");
            when(rd.getId()).thenReturn(null);
            when(rd.getParameters()).thenReturn(Map.of());

            String patientId = extractPatientId(rd);
            assertThat(patientId).isNull();
        }

        @Test @DisplayName("Block 2: ?patient= param without prefix → Patient/ added")
        void patientParam_noPrefix_addsPrefix() throws Exception {
            RequestDetails rd = mock(RequestDetails.class);
            when(rd.getResourceName()).thenReturn("Observation");
            when(rd.getId()).thenReturn(null);
            when(rd.getParameters()).thenReturn(Map.of("patient", new String[]{"patient-456"}));

            String patientId = extractPatientId(rd);
            assertThat(patientId).isEqualTo("Patient/patient-456");
        }

        @Test @DisplayName("Block 2: ?patient=Patient/p1 already prefixed → returned as-is")
        void patientParam_withPrefix_returnedAsIs() throws Exception {
            RequestDetails rd = mock(RequestDetails.class);
            when(rd.getResourceName()).thenReturn("Observation");
            when(rd.getId()).thenReturn(null);
            when(rd.getParameters()).thenReturn(Map.of("patient", new String[]{"Patient/p1"}));

            String patientId = extractPatientId(rd);
            assertThat(patientId).isEqualTo("Patient/p1");
        }

        @Test @DisplayName("Block 2: empty ?patient= param → null")
        void emptyPatientParam_returnsNull() throws Exception {
            RequestDetails rd = mock(RequestDetails.class);
            when(rd.getResourceName()).thenReturn("Observation");
            when(rd.getId()).thenReturn(null);
            when(rd.getParameters()).thenReturn(Map.of("patient", new String[]{""}));

            String patientId = extractPatientId(rd);
            assertThat(patientId).isNull();
        }

        @Test @DisplayName("Non-Patient resource with no ?patient= → null")
        void observationNoParams_returnsNull() throws Exception {
            RequestDetails rd = mock(RequestDetails.class);
            when(rd.getResourceName()).thenReturn("Observation");
            when(rd.getId()).thenReturn(null);
            when(rd.getParameters()).thenReturn(Map.of());

            String patientId = extractPatientId(rd);
            assertThat(patientId).isNull();
        }

        @Test @DisplayName("Observation with resource ID but no ?patient= → null (LOW-3 fix)")
        void observationWithId_noPatientParam_returnsNull() throws Exception {
            // LOW-3 fix: the old third block would have returned "Patient/obs-123"
            // which is wrong. Verify the fix is in place.
            RequestDetails rd = mock(RequestDetails.class);
            when(rd.getResourceName()).thenReturn("Observation");
            ca.uhn.fhir.model.primitive.IdDt idDt = new ca.uhn.fhir.model.primitive.IdDt("obs-123");
            when(rd.getId()).thenReturn(idDt);
            when(rd.getParameters()).thenReturn(Map.of());

            String patientId = extractPatientId(rd);
            // Must return null, NOT "Patient/obs-123"
            assertThat(patientId).isNull();
        }
    }

    // ── toFhirOperation() ─────────────────────────────────────────────────

    @Nested @DisplayName("toFhirOperation()")
    class ToFhirOperationTest {

        @Test @DisplayName("READ → FhirOperation.READ")
        void read_mapsToRead() throws Exception {
            assertThat(toFhirOp(ca.uhn.fhir.rest.api.RestOperationTypeEnum.READ))
                .isEqualTo(ConsentRecord.FhirOperation.READ);
        }

        @Test @DisplayName("VREAD → FhirOperation.READ")
        void vread_mapsToRead() throws Exception {
            assertThat(toFhirOp(ca.uhn.fhir.rest.api.RestOperationTypeEnum.VREAD))
                .isEqualTo(ConsentRecord.FhirOperation.READ);
        }

        @Test @DisplayName("HISTORY_INSTANCE → FhirOperation.READ")
        void historyInstance_mapsToRead() throws Exception {
            assertThat(toFhirOp(ca.uhn.fhir.rest.api.RestOperationTypeEnum.HISTORY_INSTANCE))
                .isEqualTo(ConsentRecord.FhirOperation.READ);
        }

        @Test @DisplayName("SEARCH_TYPE → FhirOperation.SEARCH")
        void searchType_mapsToSearch() throws Exception {
            assertThat(toFhirOp(ca.uhn.fhir.rest.api.RestOperationTypeEnum.SEARCH_TYPE))
                .isEqualTo(ConsentRecord.FhirOperation.SEARCH);
        }

        @Test @DisplayName("SEARCH_SYSTEM → FhirOperation.SEARCH")
        void searchSystem_mapsToSearch() throws Exception {
            assertThat(toFhirOp(ca.uhn.fhir.rest.api.RestOperationTypeEnum.SEARCH_SYSTEM))
                .isEqualTo(ConsentRecord.FhirOperation.SEARCH);
        }

        @Test @DisplayName("CREATE → FhirOperation.CREATE")
        void create_mapsToCreate() throws Exception {
            assertThat(toFhirOp(ca.uhn.fhir.rest.api.RestOperationTypeEnum.CREATE))
                .isEqualTo(ConsentRecord.FhirOperation.CREATE);
        }

        @Test @DisplayName("UPDATE → FhirOperation.UPDATE")
        void update_mapsToUpdate() throws Exception {
            assertThat(toFhirOp(ca.uhn.fhir.rest.api.RestOperationTypeEnum.UPDATE))
                .isEqualTo(ConsentRecord.FhirOperation.UPDATE);
        }

        @Test @DisplayName("PATCH → FhirOperation.UPDATE")
        void patch_mapsToUpdate() throws Exception {
            assertThat(toFhirOp(ca.uhn.fhir.rest.api.RestOperationTypeEnum.PATCH))
                .isEqualTo(ConsentRecord.FhirOperation.UPDATE);
        }

        @Test @DisplayName("DELETE → FhirOperation.DELETE")
        void delete_mapsToDelete() throws Exception {
            assertThat(toFhirOp(ca.uhn.fhir.rest.api.RestOperationTypeEnum.DELETE))
                .isEqualTo(ConsentRecord.FhirOperation.DELETE);
        }

        @Test @DisplayName("null → FhirOperation.READ (safe default)")
        void null_defaultsToRead() throws Exception {
            assertThat(toFhirOp(null)).isEqualTo(ConsentRecord.FhirOperation.READ);
        }
    }

    // ── Log injection prevention ───────────────────────────────────────────

    @Nested @DisplayName("sanitiseLog() — log injection prevention")
    class SanitiseLogTest {

        private String sanitiseLog(String value) throws Exception {
            Method m = ConsentEnforcementInterceptor.class
                .getDeclaredMethod("sanitiseLog", String.class);
            m.setAccessible(true);
            return (String) m.invoke(null, value);
        }

        @Test @DisplayName("null → 'null' string")
        void null_returnsNullString() throws Exception {
            assertThat(sanitiseLog(null)).isEqualTo("null");
        }

        @Test @DisplayName("newline → \\n")
        void newline_escaped() throws Exception {
            assertThat(sanitiseLog("a\nb")).isEqualTo("a\\nb");
        }

        @Test @DisplayName("carriage return → \\r")
        void cr_escaped() throws Exception {
            assertThat(sanitiseLog("a\rb")).isEqualTo("a\\rb");
        }

        @Test @DisplayName("tab → \\t")
        void tab_escaped() throws Exception {
            assertThat(sanitiseLog("a\tb")).isEqualTo("a\\tb");
        }

        @Test @DisplayName("CRLF injection attempt → escaped")
        void crlf_injection_escaped() throws Exception {
            String malicious = "Device/app\r\n[FAKE LOG ENTRY] patient=victim";
            String sanitised = sanitiseLog(malicious);
            assertThat(sanitised).doesNotContain("\r");
            assertThat(sanitised).doesNotContain("\n");
            assertThat(sanitised).contains("\\r");
            assertThat(sanitised).contains("\\n");
        }

        @Test @DisplayName("clean value unchanged")
        void cleanValue_unchanged() throws Exception {
            assertThat(sanitiseLog("Device/my-smart-app")).isEqualTo("Device/my-smart-app");
        }
    }
}
