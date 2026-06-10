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
import com.ajfhir.consent.interceptor.TokenClaimsExtractor.TokenClaims;
import com.ajfhir.consent.interceptor.TokenClaimsExtractor.TokenExtractionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;

/**
 * RFC 7662 opaque token introspection — CE fallback when the token is not a JWT.
 *
 * <p>Called by {@link TokenClaimsExtractor#extract(String)} when all JWT processors
 * have failed and {@code consent-manager.introspection-uri} is configured. Sends
 * a signed {@code POST} to the introspection endpoint, validates the {@code active}
 * flag, and extracts the patient and actor claims.
 *
 * <p><b>DESIGN-B: This class blocks the calling servlet thread.</b>
 * {@code introspect()} is called from {@link ConsentEnforcementInterceptor} on the
 * HAPI servlet thread (not in an {@code @Async} context). With Tomcat's default of
 * 200 threads and a long timeout, many concurrent opaque token requests can exhaust
 * the thread pool and make the server unresponsive to health checks.
 * Mitigation: timeout hard-capped at {@code min(configured, 3)} seconds.
 * Full async fix (HAPI async interceptor) is a future enhancement.
 *
 * <p>This class was split from the original {@code TokenClaimsExtractor} (580 lines,
 * five responsibilities) to make the introspection logic independently readable
 * and testable without the JWT processor machinery.
 *
 * @see JwksKeySourceBuilder  JWKS key source and JWT processor construction
 * @see TokenClaimsExtractor  orchestration — tries JWT processors, then this class
 */
@Component
public class TokenIntrospector {

    private static final Logger log = LoggerFactory.getLogger(TokenIntrospector.class);

    private final ConsentManagerProperties props;

    /**
     * Shared HTTP client — one per application lifecycle.
     * Creating a new {@code HttpClient} per call is expensive (new thread pool,
     * new connection pool). This singleton is safe for concurrent use.
     */
    private final HttpClient httpClient;

    public TokenIntrospector(ConsentManagerProperties props) {
        this.props = props;
        this.httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    }

    /**
     * Returns {@code true} when introspection is configured and should be attempted.
     * Called by {@link TokenClaimsExtractor} before delegating to {@link #introspect}.
     */
    public boolean isConfigured() {
        String uri = props.getIntrospectionUri();
        return uri != null && !uri.isBlank();
    }

    /**
     * Introspects an opaque token against the configured RFC 7662 endpoint.
     *
     * <p>Protocol:
     * <ol>
     *   <li>POST {@code token=<url-encoded-token>} to {@code introspection-uri}
     *       with HTTP Basic auth ({@code client_id:client_secret}).
     *   <li>Verify HTTP 200 response.
     *   <li>Parse flat JSON; verify {@code "active":true}.
     *   <li>Extract patient claim and actor (client_id) claim.
     * </ol>
     *
     * @throws TokenExtractionException if the token is inactive, the endpoint is
     *         unreachable, or the response cannot be parsed
     */
    public TokenClaims introspect(String token) throws Exception {
        String uri      = props.getIntrospectionUri();
        String clientId = props.getIntrospectionClientId();
        String secret   = props.getIntrospectionClientSecret();

        // HTTP Basic auth credentials for the introspection endpoint
        String credentials = Base64.getEncoder().encodeToString(
            (clientId + ":" + secret).getBytes(StandardCharsets.UTF_8));

        // URL-encode the token — opaque tokens may contain +, =, / which must be
        // encoded in application/x-www-form-urlencoded bodies per RFC 7662 §2.1
        String encodedToken = URLEncoder.encode(token, StandardCharsets.UTF_8);

        // DESIGN-B: hard cap at 3 s — see class Javadoc.
        // Set consent-manager.introspection-timeout-seconds=1 in production.
        int configuredTimeout = props.getIntrospectionTimeoutSeconds() > 0
            ? props.getIntrospectionTimeoutSeconds() : 2;
        Duration timeout = Duration.ofSeconds(Math.min(configuredTimeout, 3));

        HttpRequest req = HttpRequest.newBuilder()
            .uri(new URI(uri))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .header("Authorization", "Basic " + credentials)
            .timeout(timeout)
            .POST(HttpRequest.BodyPublishers.ofString("token=" + encodedToken))
            .build();

        // DESIGN-B: send() BLOCKS the calling thread — see class Javadoc for mitigation.
        HttpResponse<String> resp =
            httpClient.send(req, HttpResponse.BodyHandlers.ofString());

        if (resp.statusCode() != 200) {
            throw new TokenExtractionException(
                "Introspection endpoint returned " + resp.statusCode());
        }

        validateActiveFlag(resp.body());

        String patientId     = extractPatientId(resp.body());
        String actorRef      = extractActorRef(resp.body());

        log.info("Token resolved via RFC 7662 introspection");
        log.debug("Token resolved via RFC 7662 introspection — patient={}", patientId);

        return new TokenClaims(
            patientId != null ? patientId : "",
            actorRef,
            null,   // purposeOfUse not available from introspection
            false,  // breakGlass: Enterprise Edition feature only
            null    // emergencyReason: Enterprise Edition feature only
        );
    }

    // ── Private helpers ───────────────────────────────────────────────────

    /**
     * SEC-W3 FIX: validates the {@code active} flag with whitespace normalisation.
     * RFC 7662 JSON responses may include spaces around colons or mixed case;
     * {@code replaceAll("\\s*:\\s*", ":")} collapses {@code " : "} → {@code ":"}
     * before checking, and {@code toLowerCase()} handles {@code "Active":true}
     * from non-standard implementations.
     */
    private void validateActiveFlag(String body) {
        String normalised = body.replaceAll("\\s*:\\s*", ":").toLowerCase();
        if (!normalised.contains("\"active\":true")) {
            throw new TokenExtractionException(
                "Token is not active per introspection response");
        }
    }

    private String extractPatientId(String body) {
        String claimName = props.getPatientClaimName() != null
            ? props.getPatientClaimName() : "patient";
        String value = extractJsonString(body, claimName);
        if (value != null && !value.startsWith("Patient/")) {
            value = "Patient/" + value;
        }
        return value;
    }

    private String extractActorRef(String body) {
        String claimName = props.getActorClaimName() != null
            ? props.getActorClaimName() : "client_id";
        String value = extractJsonString(body, claimName);
        return (value != null && !value.isBlank()) ? "Device/" + value : "UNKNOWN";
    }

    /**
     * Extracts a JSON string value by key from a flat (non-nested) JSON body.
     *
     * <p><b>MINOR-3 LIMITATION:</b> handles only quoted string values — returns
     * {@code null} for numeric, boolean, or null JSON values. Only call this for
     * fields that are always strings in RFC 7662 responses ({@code patient},
     * {@code client_id}). For numeric fields ({@code exp}, {@code iat}),
     * use a proper JSON library instead.
     */
    static String extractJsonString(String json, String key) {
        if (key == null || key.isBlank()) return null;
        String search = "\"" + key + "\"";
        int idx = json.indexOf(search);
        if (idx < 0) return null;
        int colon  = json.indexOf(':', idx + search.length());
        if (colon < 0) return null;
        int quote1 = json.indexOf('"', colon + 1);
        if (quote1 < 0) return null;
        int quote2 = json.indexOf('"', quote1 + 1);
        if (quote2 < 0) return null;
        return json.substring(quote1 + 1, quote2);
    }
}
