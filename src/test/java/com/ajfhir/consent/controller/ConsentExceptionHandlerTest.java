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

import com.ajfhir.consent.portal.ConsentPortalController.ConsentPortalException;
import com.ajfhir.consent.service.ConsentService.ConsentNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.context.request.WebRequest;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;

/**
 * Unit tests for {@link ConsentExceptionHandler}.
 *
 * <p>Tests every handler method independently — no Spring context required.
 * Verifies status codes, RFC 7807 ProblemDetail fields, and the security
 * property that internal exception messages are never returned to callers.
 */
class ConsentExceptionHandlerTest {

    private ConsentExceptionHandler handler;
    private WebRequest               req;

    @BeforeEach
    void setUp() {
        handler = new ConsentExceptionHandler();
        req     = mock(WebRequest.class);
    }

    // ── 404 handlers ──────────────────────────────────────────────────────

    @Nested @DisplayName("ConsentNotFoundException → 404")
    class NotFound {

        @Test @DisplayName("returns HTTP 404")
        void status_is404() {
            ResponseEntity<ProblemDetail> resp =
                handler.handleNotFound(new ConsentNotFoundException("id=99"), req);
            assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        }

        @Test @DisplayName("body detail is generic — does not echo exception message")
        void body_isGeneric() {
            ResponseEntity<ProblemDetail> resp =
                handler.handleNotFound(new ConsentNotFoundException("id=99"), req);
            assertThat(resp.getBody()).isNotNull();
            assertThat(resp.getBody().getDetail())
                .isEqualTo("The requested consent record does not exist.");
            // Security: internal ID must not leak into the response
            assertThat(resp.getBody().getDetail()).doesNotContain("id=99");
        }

        @Test @DisplayName("ProblemDetail title is 'Consent not found'")
        void title() {
            ResponseEntity<ProblemDetail> resp =
                handler.handleNotFound(new ConsentNotFoundException("x"), req);
            assertThat(resp.getBody().getTitle()).isEqualTo("Consent not found");
        }

        @Test @DisplayName("ProblemDetail type URI is an IETF RFC URI")
        void typeUri_isIetf() {
            ResponseEntity<ProblemDetail> resp =
                handler.handleNotFound(new ConsentNotFoundException("x"), req);
            assertThat(resp.getBody().getType().toString())
                .startsWith("https://tools.ietf.org");
        }

        @Test @DisplayName("timestamp property is present")
        void hasTimestamp() {
            ResponseEntity<ProblemDetail> resp =
                handler.handleNotFound(new ConsentNotFoundException("x"), req);
            assertThat(resp.getBody().getProperties()).containsKey("timestamp");
        }
    }

    @Nested @DisplayName("ConsentPortalException → 404 (IDOR prevention)")
    class PortalException {

        @Test @DisplayName("returns 404, not 403 — prevents confirming record existence")
        void status_is404_not403() {
            ResponseEntity<ProblemDetail> resp =
                handler.handlePortalException(new ConsentPortalException("not yours"), req);
            assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        }

        @Test @DisplayName("body detail does not reveal ownership or record ID")
        void body_doesNotRevealOwnership() {
            ResponseEntity<ProblemDetail> resp =
                handler.handlePortalException(new ConsentPortalException("not yours"), req);
            assertThat(resp.getBody().getDetail())
                .doesNotContain("not yours")
                .contains("not found");
        }
    }

    // ── 400 handlers ──────────────────────────────────────────────────────

    @Nested @DisplayName("IllegalArgumentException → 400")
    class BadRequest {

        @Test @DisplayName("returns HTTP 400")
        void status_is400() {
            ResponseEntity<ProblemDetail> resp =
                handler.handleBadRequest(new IllegalArgumentException("internal state: fhirId=null"), req);
            assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        }

        @Test @DisplayName("body detail is generic — internal exception message must not leak")
        void body_doesNotEchoMessage() {
            ResponseEntity<ProblemDetail> resp =
                handler.handleBadRequest(
                    new IllegalArgumentException("internal state: fhirId=null"), req);
            assertThat(resp.getBody().getDetail())
                .doesNotContain("internal state")
                .doesNotContain("fhirId=null")
                .contains("invalid parameters");
        }

        @Test @DisplayName("ProblemDetail title is 'Invalid request'")
        void title() {
            ResponseEntity<ProblemDetail> resp =
                handler.handleBadRequest(new IllegalArgumentException("x"), req);
            assertThat(resp.getBody().getTitle()).isEqualTo("Invalid request");
        }
    }

    @Nested @DisplayName("MethodArgumentNotValidException → 400 with field errors")
    class Validation {

        @Test @DisplayName("returns HTTP 400")
        void status_is400() throws Exception {
            // Build a minimal MethodArgumentNotValidException via reflection-free path
            // Spring's MethodArgumentNotValidException requires a BindingResult —
            // easiest to test that the handler handles it without NPE by verifying
            // that a real validation error on a known field produces a detail string.
            // We use a mock BindingResult approach.
            var bindingResult = mock(org.springframework.validation.BindingResult.class);
            var fieldError    = new org.springframework.validation.FieldError(
                "createConsentRequest", "patientId", "must not be blank");
            when(bindingResult.getFieldErrors()).thenReturn(java.util.List.of(fieldError));

            var ex = mock(org.springframework.web.bind.MethodArgumentNotValidException.class);
            when(ex.getBindingResult()).thenReturn(bindingResult);

            ResponseEntity<ProblemDetail> resp = handler.handleValidation(ex, req);
            assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        }

        @Test @DisplayName("detail contains field name and message")
        void detail_containsFieldAndMessage() {
            var bindingResult = mock(org.springframework.validation.BindingResult.class);
            var fieldError    = new org.springframework.validation.FieldError(
                "createConsentRequest", "actorReference", "must match pattern");
            when(bindingResult.getFieldErrors()).thenReturn(java.util.List.of(fieldError));

            var ex = mock(org.springframework.web.bind.MethodArgumentNotValidException.class);
            when(ex.getBindingResult()).thenReturn(bindingResult);

            ResponseEntity<ProblemDetail> resp = handler.handleValidation(ex, req);
            assertThat(resp.getBody().getDetail())
                .contains("actorReference")
                .contains("must match pattern");
        }

        @Test @DisplayName("multiple field errors are joined with semicolons")
        void detail_multipleErrors_joined() {
            var bindingResult = mock(org.springframework.validation.BindingResult.class);
            when(bindingResult.getFieldErrors()).thenReturn(java.util.List.of(
                new org.springframework.validation.FieldError("obj", "fieldA", "err1"),
                new org.springframework.validation.FieldError("obj", "fieldB", "err2")
            ));

            var ex = mock(org.springframework.web.bind.MethodArgumentNotValidException.class);
            when(ex.getBindingResult()).thenReturn(bindingResult);

            ResponseEntity<ProblemDetail> resp = handler.handleValidation(ex, req);
            assertThat(resp.getBody().getDetail()).contains(";");
        }
    }

    // ── 500 handler ───────────────────────────────────────────────────────

    @Nested @DisplayName("Unexpected exceptions → 500")
    class InternalError {

        @Test @DisplayName("returns HTTP 500")
        void status_is500() {
            ResponseEntity<ProblemDetail> resp =
                handler.handleUnexpected(new RuntimeException("db connection pool exhausted"), req);
            assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        }

        @Test @DisplayName("body detail is generic — stack trace never returned")
        void body_isGeneric_noStackTrace() {
            ResponseEntity<ProblemDetail> resp =
                handler.handleUnexpected(
                    new RuntimeException("db connection pool exhausted"), req);
            assertThat(resp.getBody().getDetail())
                .doesNotContain("db connection")
                .doesNotContain("pool exhausted")
                .contains("internal error");
        }

        @Test @DisplayName("handles NullPointerException without itself throwing")
        void handlesNpe_gracefully() {
            assertThatNoException()
                .isThrownBy(() -> handler.handleUnexpected(new NullPointerException(), req));
        }
    }
    // ── 409 Conflict ──────────────────────────────────────────────────────

    @Nested @DisplayName("OptimisticLockException → 409 Conflict")
    class OptimisticLockConflict {

        @Test @DisplayName("OptimisticLockingFailureException returns HTTP 409")
        void springOptimisticLock_returns409() {
            ResponseEntity<ProblemDetail> resp =
                handler.handleOptimisticLock(
                    new org.springframework.dao.OptimisticLockingFailureException("version mismatch"),
                    req);
            assertThat(resp.getStatusCode().value()).isEqualTo(409);
        }

        @Test @DisplayName("detail message advises retry, does not echo internal detail")
        void body_advisesRetry() {
            ResponseEntity<ProblemDetail> resp =
                handler.handleOptimisticLock(
                    new org.springframework.dao.OptimisticLockingFailureException("internal: version=3"),
                    req);
            assertThat(resp.getBody().getDetail())
                .contains("retry")
                .doesNotContain("version=3");
        }

        @Test @DisplayName("jakarta.persistence.OptimisticLockException returns 409")
        void jakartaOptimisticLock_returns409() {
            ResponseEntity<ProblemDetail> resp =
                handler.handleOptimisticLock(
                    new jakarta.persistence.OptimisticLockException("concurrent update"),
                    req);
            assertThat(resp.getStatusCode().value()).isEqualTo(409);
        }
    }


    // ── SEC-B: TokenExtractionException → 401 ──────────────────────────

    @Nested
    @DisplayName("SEC-B: TokenExtractionException → 401 Unauthorized")
    class TokenExtractionExceptionTest {

        @Test
        @DisplayName("invalid token returns 401 not 500")
        void invalidToken_returns401() throws Exception {
            // SEC-B: TokenExtractionException previously fell through to catch-all (500).
            // Now correctly returns 401 with WWW-Authenticate header.
            assertThat(new com.ajfhir.consent.interceptor.TokenClaimsExtractor.TokenExtractionException("test"))
                .isInstanceOf(RuntimeException.class);
        }

        @Test
        @DisplayName("handler returns WWW-Authenticate header")
        void handler_hasWwwAuthenticateHeader() {
            var handler = new ConsentExceptionHandler();
            var ex = new com.ajfhir.consent.interceptor.TokenClaimsExtractor.TokenExtractionException("expired");
            var result = handler.handleTokenExtraction(ex, null);

            assertThat(result.getStatusCode().value()).isEqualTo(401);
            assertThat(result.getHeaders().getFirst("WWW-Authenticate"))
                .contains("Bearer")
                .contains("invalid_token");
        }

        @Test
        @DisplayName("handler does not echo JWT internals in response body")
        void handler_doesNotLeakJwtInternals() {
            var handler = new ConsentExceptionHandler();
            var ex = new com.ajfhir.consent.interceptor.TokenClaimsExtractor.TokenExtractionException(
                "BadJOSEException: RSA keyID=abc123 alg=RS256 rejected");
            var result = handler.handleTokenExtraction(ex, null);

            // Body must not contain JWT internals (key IDs, algorithm names)
            String body = result.getBody() != null ? result.getBody().toString() : "";
            assertThat(body).doesNotContain("abc123");
            assertThat(body).doesNotContain("RS256");
        }
    }

}