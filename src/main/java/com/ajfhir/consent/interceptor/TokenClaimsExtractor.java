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
package com.ajfhir.consent.interceptor;

import com.ajfhir.consent.config.ConsentManagerProperties;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.proc.ConfigurableJWTProcessor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;

import com.nimbusds.jose.jwk.RSAKey;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Orchestrates JWT validation and opaque token introspection for incoming FHIR requests.
 *
 * <p>This class has one responsibility: given a raw Bearer token string, return a
 * {@link TokenClaims} record or throw {@link TokenExtractionException}.
 * All implementation detail is delegated to focused collaborators:
 *
 * <ul>
 *   <li>{@link JwksKeySourceBuilder} — builds Nimbus JWKS key sources and JWT processors
 *       from configuration (JWKS URI / static JWK string / JWK file / RSAKey bean).
 *   <li>{@link TokenIntrospector} — RFC 7662 opaque token introspection (CE fallback
 *       when the token is not a valid JWT).
 * </ul>
 *
 * <p><b>Token validation sequence:</b>
 * <ol>
 *   <li>Try the primary JWT processor (configured issuer/audience/key source).
 *   <li>CE Feature: try each per-trusted-issuer processor in order (multi-issuer support).
 *   <li>CE Feature: if all JWT processors fail and introspection is configured,
 *       delegate to {@link TokenIntrospector} (Epic opaque token path).
 *   <li>If everything fails: log all collected errors and throw {@link TokenExtractionException}.
 * </ol>
 *
 * <p><b>Claims extraction:</b> patient ID, actor reference (client_id / azp / aud / sub
 * in priority order), purpose_of_use, break_glass (Enterprise), emergency_reason (Enterprise).
 */
@Component
public class TokenClaimsExtractor {

    private static final Logger log = LoggerFactory.getLogger(TokenClaimsExtractor.class);

    private final List<ConfigurableJWTProcessor<SecurityContext>> allProcessors;
    private final TokenIntrospector                               introspector;
    private final ConsentManagerProperties                        props;

    public TokenClaimsExtractor(@Nullable RSAKey rsaPublicKey,
                                 ConsentManagerProperties props,
                                 JwksKeySourceBuilder keySourceBuilder,
                                 TokenIntrospector introspector) {
        this.props       = props;
        this.introspector = introspector;

        List<ConfigurableJWTProcessor<SecurityContext>> processors = new ArrayList<>();

        // Primary processor — configured issuer, audience, and key source
        processors.add(keySourceBuilder.buildPrimaryProcessor(rsaPublicKey, props));

        // CE Feature: per-issuer processors for multi-issuer support
        List<String> trustedIssuers  = props.getTrustedIssuers();
        List<String> trustedJwksUris = props.getTrustedIssuerJwksUris();
        if (trustedIssuers != null) {
            for (int i = 0; i < trustedIssuers.size(); i++) {
                String issuer  = trustedIssuers.get(i);
                String jwksUri = (trustedJwksUris != null && i < trustedJwksUris.size())
                    ? trustedJwksUris.get(i) : props.getJwksUri();
                if (issuer != null && !issuer.isBlank()) {
                    processors.add(keySourceBuilder.buildProcessorForIssuer(issuer, jwksUri, props));
                    log.info("TokenClaimsExtractor: registered trusted issuer — iss={}", issuer);
                }
            }
        }

        this.allProcessors = Collections.unmodifiableList(processors);
    }

    // ── Main entry point ──────────────────────────────────────────────────

    /**
     * Validates the Bearer token and returns extracted claims.
     *
     * @param token raw Bearer token string (JWT or opaque)
     * @throws TokenExtractionException if the token is invalid, expired, or introspection fails
     */
    public TokenClaims extract(String token) {
        // OBS-B FIX: collect ALL processor errors, not just the last one.
        // With N trusted issuers, only the last error was previously logged —
        // if processor 0 had the most informative error (e.g. BadJOSEException:
        // Invalid signature) it was permanently lost.
        List<String> processorErrors = new ArrayList<>();
        for (ConfigurableJWTProcessor<SecurityContext> processor : allProcessors) {
            try {
                return extractFromClaims(processor.process(token, null));
            } catch (Exception ex) {
                processorErrors.add(ex.getClass().getSimpleName() + ": " + ex.getMessage());
            }
        }

        // CE Feature: opaque token fallback via RFC 7662 introspection
        if (introspector.isConfigured()) {
            try {
                return introspector.introspect(token);
            } catch (Exception ex) {
                log.warn("Introspection failed [{}]: {}", ex.getClass().getSimpleName(), ex.getMessage());
            }
        }

        // All processors and introspection exhausted — log everything before throwing
        log.warn("Token validation failed after {} processor(s). All errors:",
            processorErrors.size());
        processorErrors.forEach(err -> log.warn("  — {}", err));
        throw new TokenExtractionException("Authentication failed");
    }

    // ── Claims extraction ─────────────────────────────────────────────────

    private TokenClaims extractFromClaims(JWTClaimsSet claims) throws Exception {
        // Patient ID
        // ajfhir.org: "patient" claim contains FHIR ID.
        // Epic: patient is NOT in JWT — ConsentEnforcementInterceptor falls
        // back to extracting patient ID from the FHIR request URL.
        String patientId  = null;
        String patientClaim = props.getPatientClaimName();
        if (patientClaim != null && !patientClaim.isBlank()) {
            patientId = claims.getStringClaim(patientClaim);
        }
        if (patientId != null && !patientId.startsWith("Patient/")) {
            patientId = "Patient/" + patientId;
        }

        // Actor reference — resolved in priority order
        String actorRef = resolveActorReference(claims);

        // SMART-specific claims (absent on external auth servers — null / false defaults apply)
        String  purposeOfUse    = claims.getStringClaim("purpose_of_use");
        Boolean bg              = claims.getBooleanClaim("break_glass");
        boolean breakGlass      = Boolean.TRUE.equals(bg);
        String  emergencyReason = claims.getStringClaim("emergency_reason");

        return new TokenClaims(
            patientId != null ? patientId : "",
            actorRef,
            purposeOfUse,
            breakGlass,
            emergencyReason
        );
    }

    /**
     * Resolves the actor reference from JWT claims in priority order:
     * <ol>
     *   <li>Configured actor claim (default: {@code client_id})
     *   <li>{@code azp} — Keycloak, some SMART servers
     *   <li>{@code aud[0]} — Epic pattern (only when audience is not a URL)
     *   <li>{@code sub} — last resort; logs a warning
     *   <li>{@code UNKNOWN} sentinel — triggers deny-by-default
     * </ol>
     */
    private String resolveActorReference(JWTClaimsSet claims) throws Exception {
        // 1. Configured actor claim
        String actorClaim = props.getActorClaimName();
        if (actorClaim != null && !actorClaim.isBlank()) {
            String value = claims.getStringClaim(actorClaim);
            if (value != null && !value.isBlank()) return "Device/" + value;
        }

        // 2. azp (authorized party)
        String azp = claims.getStringClaim("azp");
        if (azp != null && !azp.isBlank()) {
            log.debug("Using azp claim as actor reference");
            return "Device/" + azp;
        }

        // 3. aud[0] — Epic puts client_id as audience when it's not a URL
        List<String> aud = claims.getAudience();
        if (aud != null && aud.size() == 1) {
            String audValue = aud.get(0);
            if (!audValue.startsWith("http://") && !audValue.startsWith("https://")) {
                log.debug("Using aud claim as actor reference (Epic pattern)");
                return "Device/" + audValue;
            }
        }

        // 4. sub — last resort; usually a user ID, not a client ID
        String sub = claims.getSubject();
        if (sub != null && !sub.isBlank()) {
            log.warn("JWT has no client_id/azp claim and aud is a URL — using sub as actor: {}. " +
                     "Consent lookups will use sub as actorReference.", sub);
            return sub;
        }

        // 5. Sentinel — deny-by-default will apply, no crash
        log.warn("JWT has no resolvable actor claim — using UNKNOWN; deny-by-default will apply");
        return "UNKNOWN";
    }

    // ── Value types ───────────────────────────────────────────────────────

    /**
     * Immutable holder for the claims needed by consent evaluation.
     *
     * @param patientId        FHIR Patient reference, e.g. {@code "Patient/ePatient-xxx"}.
     *                         Empty string when absent (Epic tokens) — interceptor falls
     *                         back to FHIR request URL extraction.
     * @param actorReference   e.g. {@code "Device/my-smart-client"}
     * @param purposeOfUse     SMART v2.2 purpose_of_use claim; null for external servers
     * @param breakGlass       always false in Community Edition (Enterprise feature)
     * @param emergencyReason  always null in Community Edition (Enterprise feature)
     */
    public record TokenClaims(
        String  patientId,
        String  actorReference,
        String  purposeOfUse,
        boolean breakGlass,
        String  emergencyReason
    ) {}

    public static class TokenExtractionException extends RuntimeException {
        public TokenExtractionException(String msg) { super(msg); }
    }
}
