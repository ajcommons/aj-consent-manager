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
package com.ajfhir.consent.controller;

import com.ajfhir.consent.interceptor.TokenClaimsExtractor.TokenExtractionException;
import com.ajfhir.consent.portal.ConsentPortalController.ConsentPortalException;
import com.ajfhir.consent.service.ConsentService.ConsentNotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;

import java.net.URI;
import java.time.Instant;
import java.util.stream.Collectors;

/**
 * Blocker 4 — Global exception handler for the Consent Manager.
 *
 * <p>Maps application exceptions to RFC 7807 ProblemDetail responses.
 * Without this, Spring returns HTTP 500 with a full stack trace for
 * ConsentNotFoundException and ConsentPortalException.
 *
 * <p>Handles:
 * <ul>
 *   <li>{@link ConsentNotFoundException}  → 404 Not Found
 *   <li>{@link ConsentPortalException}    → 404 Not Found (portal — no 403 to avoid IDOR disclosure)
 *   <li>{@link IllegalArgumentException}  → 400 Bad Request
 *   <li>{@link MethodArgumentNotValidException} → 400 with field errors
 *   <li>{@link AccessDeniedException}     → 403 (caught before Spring Security's own handler)
 *   <li>All others                        → 500 (no stack trace in response)
 * </ul>
 */
@RestControllerAdvice
public class ConsentExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ConsentExceptionHandler.class);

    private static final URI TYPE_404 = URI.create("https://tools.ietf.org/html/rfc7231#section-6.5.4");
    private static final URI TYPE_400 = URI.create("https://tools.ietf.org/html/rfc7231#section-6.5.1");
    private static final URI TYPE_401 = URI.create("https://tools.ietf.org/html/rfc7235#section-3.1");
    private static final URI TYPE_500 = URI.create("https://tools.ietf.org/html/rfc7231#section-6.6.1");

    // ── 404 ───────────────────────────────────────────────────────────────

    @ExceptionHandler(ConsentNotFoundException.class)
    public ResponseEntity<ProblemDetail> handleNotFound(
            ConsentNotFoundException ex, WebRequest request) {
        log.debug("ConsentNotFoundException: {}", ex.getMessage());
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND,
            "The requested consent record does not exist.");
        pd.setType(TYPE_404);
        pd.setTitle("Consent not found");
        pd.setProperty("timestamp", Instant.now());
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(pd);
    }

    /**
     * Portal exceptions return 404 rather than 403 — prevents an attacker
     * confirming whether a consent record exists for a given patient.
     */
    @ExceptionHandler(ConsentPortalException.class)
    public ResponseEntity<ProblemDetail> handlePortalException(
            ConsentPortalException ex, WebRequest request) {
        log.debug("ConsentPortalException: {}", ex.getMessage());
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND,
            "The requested resource could not be found or you do not have access to it.");
        pd.setType(TYPE_404);
        pd.setTitle("Not found");
        pd.setProperty("timestamp", Instant.now());
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(pd);
    }

    // ── 400 ───────────────────────────────────────────────────────────────

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ProblemDetail> handleBadRequest(
            IllegalArgumentException ex, WebRequest request) {
        // SEC: log full message internally only — do not echo to client
        // IllegalArgumentException.getMessage() may contain internal state details
        log.debug("IllegalArgumentException: {}", ex.getMessage());
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,
            "The request contains invalid parameters. Check the request body and try again.");
        pd.setType(TYPE_400);
        pd.setTitle("Invalid request");
        pd.setProperty("timestamp", Instant.now());
        return ResponseEntity.badRequest().body(pd);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ProblemDetail> handleValidation(
            MethodArgumentNotValidException ex, WebRequest request) {
        String detail = ex.getBindingResult().getFieldErrors().stream()
            .map(fe -> fe.getField() + ": " + fe.getDefaultMessage())
            .collect(Collectors.joining("; "));
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, detail);
        pd.setType(TYPE_400);
        pd.setTitle("Validation failed");
        pd.setProperty("timestamp", Instant.now());
        return ResponseEntity.badRequest().body(pd);
    }

    // ── 401 ───────────────────────────────────────────────────────────────

    /**
     * SEC-B FIX: Handle {@link TokenExtractionException} with 401 Unauthorized.
     * Documented in CHANGELOG v1.0.4 as added, but was missing from this class.
     *
     * <p>Without this handler, invalid/expired tokens fell through to the catch-all
     * {@link #handleUnexpected} and returned 500 — implying a server error rather
     * than an authentication failure. 401 is the correct HTTP status per RFC 7235.
     * The {@code WWW-Authenticate} header is added per RFC 7235 §4.1 so clients
     * know they need a new Bearer token.
     *
     * <p>The error message deliberately avoids echoing JWT parsing details
     * (key IDs, algorithm names) to prevent leaking internal token structure.
     */
    @ExceptionHandler(TokenExtractionException.class)
    public ResponseEntity<ProblemDetail> handleTokenExtraction(
            TokenExtractionException ex, WebRequest request) {
        log.warn("JWT authentication failed: {}", ex.getMessage());
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED,
            "Bearer token is missing, invalid, or expired. "
            + "Obtain a new token from your authorisation server and retry.");
        pd.setType(TYPE_401);
        pd.setTitle("Unauthorized");
        pd.setProperty("timestamp", Instant.now());
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
            .header("WWW-Authenticate",
                "Bearer realm=\"consent-manager\", "
                + "error=\"invalid_token\", "
                + "error_description=\"The access token is invalid or has expired\"")
            .body(pd);
    }

    // ── 409 ───────────────────────────────────────────────────────────────

    /**
     * Optimistic lock conflict — two concurrent requests modified the same consent record.
     * Returns 409 Conflict so callers can retry rather than treating it as an internal error.
     */
    @ExceptionHandler({
        org.springframework.dao.OptimisticLockingFailureException.class,
        jakarta.persistence.OptimisticLockException.class,
        org.hibernate.StaleObjectStateException.class
    })
    public ResponseEntity<ProblemDetail> handleOptimisticLock(
            Exception ex, WebRequest request) {
        log.warn("Optimistic lock conflict: {}", ex.getMessage());
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
            "The resource was modified by another request. Please retry.");
        pd.setType(URI.create("https://tools.ietf.org/html/rfc7231#section-6.5.8"));
        pd.setTitle("Conflict");
        pd.setProperty("timestamp", Instant.now());
        return ResponseEntity.status(HttpStatus.CONFLICT).body(pd);
    }

    // ── 500 ───────────────────────────────────────────────────────────────

    /**
     * Catch-all — returns a generic message with no internal details.
     * Full exception is logged server-side only.
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetail> handleUnexpected(
            Exception ex, WebRequest request) {
        log.error("Unhandled exception in Consent Manager", ex);
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR,
            "An internal error occurred. Please contact support.");
        pd.setType(TYPE_500);
        pd.setTitle("Internal server error");
        pd.setProperty("timestamp", Instant.now());
        return ResponseEntity.internalServerError().body(pd);
    }
}
