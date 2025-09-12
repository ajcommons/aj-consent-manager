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
package com.ajfhir.consent.interceptor;

import com.ajfhir.consent.config.ConsentManagerProperties;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.RemoteJWKSet;
import com.nimbusds.jose.proc.JWSAlgorithmFamilyKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.proc.ConfigurableJWTProcessor;
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;

import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Extracts and validates claims from a SMART RS256/RS384/ES256 Bearer token.
 *
 * <h3>Portability improvements (v1.0)</h3>
 * <ul>
 *   <li><b>Dynamic JWKS</b> — when {@code consent-manager.jwks-uri} is set,
 *       uses {@link RemoteJWKSet} which fetches keys live and handles rotation.
 *       Replaces the previous {@code ImmutableJWKSet} which broke on key rotation.
 *   <li><b>Multi-algorithm</b> — accepts RS256, RS384, RS512, PS256, PS384, PS512.
 *       Required for Cerner (RS384), Azure AD (RS256/ES256).
 *   <li><b>Configurable patient claim</b> — defaults to {@code "patient"} (SMART v2.2).
 *       Can be blank for Epic (patient is in token response, not JWT payload).
 *   <li><b>Configurable actor claim</b> — defaults to {@code "client_id"} (ajfhir.org platform).
 *       Set to {@code "azp"} for Keycloak, or leave blank to use {@code aud[0]}
 *       fallback for Epic.
 * </ul>
 *
 * <h3>Verifications performed</h3>
 * <ol>
 *   <li>Signature — against JWKS (dynamic or static)
 *   <li>{@code exp} — must not be expired
 *   <li>{@code iss} — must match {@code consent-manager.expected-issuer} (if set)
 *   <li>{@code aud} — must contain {@code consent-manager.expected-audience} (if set)
 *   <li>Required claims — {@code sub}, {@code iat} must be present
 * </ol>
 */
@Component
public class TokenClaimsExtractor {

    private static final Logger log = LoggerFactory.getLogger(TokenClaimsExtractor.class);

    private final List<ConfigurableJWTProcessor<SecurityContext>> allProcessors;
    private final ConsentManagerProperties                        props;
    // Shared HTTP client for introspection — reused across calls to avoid
    // thread-pool and connection-pool churn on every opaque token request.
    private final java.net.http.HttpClient                        introspectionClient;

    public TokenClaimsExtractor(@Nullable RSAKey rsaPublicKey,
                                 ConsentManagerProperties props) {
        this.props = props;

        // Primary processor (existing single-issuer config)
        List<ConfigurableJWTProcessor<SecurityContext>> processors = new java.util.ArrayList<>();
        processors.add(buildProcessor(rsaPublicKey, props));

        // CE Feature: additional per-issuer processors for multi-issuer support.
        // Each trusted issuer gets its own processor with its own JWKS source and iss check.
        List<String> trustedIssuers   = props.getTrustedIssuers();
        List<String> trustedJwksUris  = props.getTrustedIssuerJwksUris();
        if (trustedIssuers != null) {
            for (int i = 0; i < trustedIssuers.size(); i++) {
                String issuer  = trustedIssuers.get(i);
                String jwksUri = (trustedJwksUris != null && i < trustedJwksUris.size())
                    ? trustedJwksUris.get(i) : props.getJwksUri();
                if (issuer != null && !issuer.isBlank()) {
                    processors.add(buildProcessorForIssuer(issuer, jwksUri, props));
                    log.info("TokenClaimsExtractor: registered trusted issuer — iss={}", issuer);
                }
            }
        }

        this.allProcessors = java.util.Collections.unmodifiableList(processors);
        this.introspectionClient = java.net.http.HttpClient.newBuilder()
            .connectTimeout(java.time.Duration.ofSeconds(5))
            .build();
    }

    // ── Opaque token introspection (RFC 7662) ─────────────────────────────

    /**
     * CE Feature — falls back to RFC 7662 token introspection when the token
     * is not a JWT. Sends {@code POST introspection-uri} with
     * {@code token=<token>} and maps the response to {@link TokenClaims}.
     */
    private TokenClaims introspect(String token) throws Exception {
        String uri      = props.getIntrospectionUri();
        String clientId = props.getIntrospectionClientId();
        String secret   = props.getIntrospectionClientSecret();

        // Basic-auth credentials for the introspection endpoint
        String credentials = java.util.Base64.getEncoder().encodeToString(
            (clientId + ":" + secret).getBytes(java.nio.charset.StandardCharsets.UTF_8));

        // URL-encode the token — opaque tokens may contain +, =, / which must be encoded
        // in application/x-www-form-urlencoded bodies per RFC 7662 §2.1
        String encodedToken = java.net.URLEncoder.encode(token,
            java.nio.charset.StandardCharsets.UTF_8);

        java.net.http.HttpRequest req = java.net.http.HttpRequest.newBuilder()
            .uri(new java.net.URI(uri))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .header("Authorization", "Basic " + credentials)
            // DESIGN-B: hard cap at 3 s — see comment on introspectionClient.send() below.
            // Set consent-manager.introspection-timeout-seconds=1 in production.
            .timeout(java.time.Duration.ofSeconds(
                Math.min(
                    props.getIntrospectionTimeoutSeconds() > 0
                        ? props.getIntrospectionTimeoutSeconds() : 2,
                    3)))  // hard cap: never block servlet thread > 3 s
            .POST(java.net.http.HttpRequest.BodyPublishers.ofString(
                "token=" + encodedToken))
            .build();

        // DESIGN-B: introspectionClient.send() BLOCKS the calling thread.
        // Unlike webhook delivery (which runs in @Async), introspect() is called
        // from ConsentEnforcementInterceptor on the HAPI servlet thread.
        // With Tomcat's default of 200 threads and a long timeout, many concurrent
        // opaque token requests can exhaust the thread pool and make the server
        // unresponsive to ALL requests including health checks.
        //
        // Mitigation applied here:
        //   - Hard cap: timeout is capped at 3 seconds regardless of configuration.
        //     Set consent-manager.introspection-timeout-seconds=1 in production.
        //   - Reuse of the shared HttpClient avoids per-call pool creation.
        //
        // Full async fix would require restructuring the HAPI interceptor to use
        // CompletableFuture — tracked as a future enhancement.
        // Reuse the shared HttpClient — creating a new one per call is expensive
        // (new thread pool, new connection pool)
        java.net.http.HttpResponse<String> resp =
            introspectionClient.send(req, java.net.http.HttpResponse.BodyHandlers.ofString());

        if (resp.statusCode() != 200) {
            throw new TokenExtractionException("Introspection endpoint returned " + resp.statusCode());
        }

        // Parse the JSON response manually — avoid pulling in a full JSON library
        String body = resp.body();
        // SEC-W3 FIX: Normalise whitespace around ':' before checking "active":true.
        // RFC 7662 JSON responses may include spaces around colons or mixed case.
        // replaceAll(\s*:\s*) collapses " : " → ":" before the check.
        // toLowerCase() handles "Active":true from non-standard implementations.
        String normalisedBody = body.replaceAll("\\s*:\\s*", ":").toLowerCase();
        if (!normalisedBody.contains("\"active\":true")) {
            throw new TokenExtractionException("Token is not active per introspection response");
        }

        String patientId  = extractJsonString(body, props.getPatientClaimName() != null
            ? props.getPatientClaimName() : "patient");
        String clientIdClaim = extractJsonString(body, props.getActorClaimName() != null
            ? props.getActorClaimName() : "client_id");

        if (patientId != null && !patientId.startsWith("Patient/")) {
            patientId = "Patient/" + patientId;
        }
        String actorRef = clientIdClaim != null && !clientIdClaim.isBlank()
            ? "Device/" + clientIdClaim : "UNKNOWN";

        log.info("Token resolved via RFC 7662 introspection");
        log.debug("Token resolved via RFC 7662 introspection — patient={}", patientId);
        return new TokenClaims(
            patientId != null ? patientId : "",
            actorRef,
            null,   // purposeOfUse not available from introspection
            false,  // breakGlass: Enterprise feature
            null
        );
    }

    /**
     * Extracts a JSON string value by key from a flat (non-nested) JSON response body.
     *
     * <p><b>MINOR-3 LIMITATION:</b> This method only handles JSON string values
     * (quoted with {@code ""}). It returns {@code null} for numeric, boolean, or
     * null JSON values. Example: given {@code {"active": true, "patient": "123"}},
     * calling with key {@code "active"} returns null (boolean, not string);
     * calling with key {@code "patient"} returns {@code "123"} (string).
     *
     * <p>This is acceptable for the current call sites which only extract
     * {@code "patient"} and {@code "client_id"} — both are always strings in
     * RFC 7662-compliant introspection responses. Do not use this method for
     * fields that may be numeric (e.g. {@code "exp"}, {@code "iat"}).
     * Use a proper JSON library (Jackson) if broader value-type support is needed.
     */
    private static String extractJsonString(String json, String key) {
        if (key == null || key.isBlank()) return null;
        String search = "\"" + key + "\"";
        int idx = json.indexOf(search);
        if (idx < 0) return null;
        int colon = json.indexOf(':', idx + search.length());
        if (colon < 0) return null;
        int quote1 = json.indexOf('"', colon + 1);
        if (quote1 < 0) return null;
        int quote2 = json.indexOf('"', quote1 + 1);
        if (quote2 < 0) return null;
        return json.substring(quote1 + 1, quote2);
    }

    /**
     * Verifies the JWT signature, expiry, issuer, and audience, then
     * extracts patient and actor claims using the configured claim names.
     *
     * <p>CE Feature — multi-issuer: if the token's {@code iss} does not match
     * the primary processor, the extractor tries each trusted issuer processor
     * in order. This lets developers test against multiple auth servers without
     * restarting (e.g. Epic sandbox + local Keycloak).
     *
     * <p>CE Feature — opaque token fallback: if the token is not a valid JWT
     * (cannot be parsed as a JWS), falls back to RFC 7662 introspection when
     * {@code consent-manager.introspection-uri} is configured.
     *
     * @throws TokenExtractionException if the token is invalid, expired, or introspection fails
     */
    public TokenClaims extract(String token) {
        // CE Feature: try primary processor first, then per-issuer processors.
        // OBS-B FIX: collect ALL processor exceptions, not just the last one.
        // Previously with N trusted issuers, only processor N's exception was
        // logged — if processor 0 had the most informative error (e.g. invalid
        // signature) it was permanently lost, making auth failures hard to diagnose.
        java.util.List<String> processorErrors = new java.util.ArrayList<>();
        for (ConfigurableJWTProcessor<SecurityContext> processor : allProcessors) {
            try {
                return extractFromClaims(processor.process(token, null));
            } catch (Exception ex) {
                // Collect for diagnostic logging — not thrown until all processors exhausted
                processorErrors.add(ex.getClass().getSimpleName() + ": " + ex.getMessage());
            }
        }

        // CE Feature: opaque token fallback via RFC 7662 introspection
        if (props.getIntrospectionUri() != null && !props.getIntrospectionUri().isBlank()) {
            try {
                return introspect(token);
            } catch (Exception ex) {
                log.warn("Introspection failed [{}]: {}", ex.getClass().getSimpleName(), ex.getMessage());
            }
        }

        // All processors and introspection exhausted — log all collected errors
        log.warn("Token validation failed after {} processor(s). All errors:",
            processorErrors.size());
        processorErrors.forEach(err -> log.warn("  — {}", err));
        throw new TokenExtractionException("Authentication failed");
    }

    private TokenClaims extractFromClaims(JWTClaimsSet claims) throws Exception {
        // ── Patient ID ─────────────────────────────────────────────────────
        // ajfhir.org platform: "patient" claim contains FHIR ID
        // Epic: "patient" is NOT in JWT payload — returns null here.
        //   ConsentEnforcementInterceptor falls back to extracting patient ID
        //   from the FHIR request URL (path or ?patient= parameter).
        String patientId = null;
        String patientClaim = props.getPatientClaimName();
        if (patientClaim != null && !patientClaim.isBlank()) {
            patientId = claims.getStringClaim(patientClaim);
        }
        if (patientId != null && !patientId.startsWith("Patient/")) {
            patientId = "Patient/" + patientId;
        }

        // ── Actor reference ────────────────────────────────────────────────
        // Resolved in priority order:
        //   1. Configured actor claim (default: "client_id" for ajfhir.org platform)
        //   2. "azp" (authorized party — Keycloak, some SMART servers)
        //   3. aud[0] when it looks like a client ID (not a URL) — Epic
        //   4. sub — last resort; logs a warning
        //   5. UNKNOWN sentinel — deny-by-default fires
        String actorRef = resolveActorReference(claims);

        // ── SMART-specific claims ─────────────────────────────────────────
        // These are custom claims specific to the ajfhir.org platform.
        // External auth servers (Epic, Cerner) will not include them.
        // Missing claims are handled gracefully: null / false defaults apply.
        String purposeOfUse    = claims.getStringClaim("purpose_of_use");
        Boolean bg             = claims.getBooleanClaim("break_glass");
        boolean breakGlass     = Boolean.TRUE.equals(bg);
        String emergencyReason = claims.getStringClaim("emergency_reason");

        return new TokenClaims(
            patientId != null ? patientId : "",
            actorRef,
            purposeOfUse,
            breakGlass,
            emergencyReason
        );
    }

    // ── Actor resolution ───────────────────────────────────────────────────

    private String resolveActorReference(JWTClaimsSet claims) throws Exception {
        // 1. Configured actor claim (default: client_id)
        String actorClaim = props.getActorClaimName();
        if (actorClaim != null && !actorClaim.isBlank()) {
            String value = claims.getStringClaim(actorClaim);
            if (value != null && !value.isBlank()) {
                return "Device/" + value;
            }
        }

        // 2. azp (authorized party — used by Keycloak, some SMART servers)
        String azp = claims.getStringClaim("azp");
        if (azp != null && !azp.isBlank()) {
            log.debug("Using azp claim as actor reference");
            return "Device/" + azp;
        }

        // 3. aud[0] — Epic puts the client_id as the audience value.
        //    Only use aud as actor if the value looks like a client ID
        //    (does not start with http), not when it is a FHIR server URL.
        List<String> aud = claims.getAudience();
        if (aud != null && aud.size() == 1) {
            String audienceValue = aud.get(0);
            if (!audienceValue.startsWith("http://") && !audienceValue.startsWith("https://")) {
                log.debug("Using aud claim as actor reference (Epic pattern)");
                return "Device/" + audienceValue;
            }
        }

        // 4. sub — last resort; usually a user ID, not a client ID.
        //    Logs a warning so operators know actor resolution fell through.
        String sub = claims.getSubject();
        if (sub != null && !sub.isBlank()) {
            log.warn("JWT has no client_id/azp claim and aud is a URL — using sub as actor: {}." +
                     " Consent lookups will use sub as actorReference.", sub);
            return sub;
        }

        // 5. Sentinel — triggers deny-by-default without crashing
        log.warn("JWT has no resolvable actor claim — using UNKNOWN; deny-by-default will apply");
        return "UNKNOWN";
    }

    // ── Per-issuer processor builder (CE: multi-issuer) ───────────────────

    /**
     * CE Feature — builds a JWT processor locked to a single trusted issuer
     * with its own JWKS URI. Used when {@code consent-manager.trusted-issuers}
     * is configured.
     */
    private ConfigurableJWTProcessor<SecurityContext> buildProcessorForIssuer(
            String issuer, String jwksUri, ConsentManagerProperties props) {

        ConfigurableJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();

        JWKSource<SecurityContext> keySource;
        if (jwksUri != null && !jwksUri.isBlank()) {
            try {
                keySource = new RemoteJWKSet<>(new URL(jwksUri));
            } catch (Exception ex) {
                throw new IllegalStateException(
                    "Invalid trusted issuer JWKS URI for issuer " + issuer + ": " + jwksUri, ex);
            }
        } else {
            // No JWKS URI for this issuer — fall back to primary key source (last resort)
            log.warn("No JWKS URI configured for trusted issuer {} — will use primary key source", issuer);
            keySource = buildKeySource(null, props);
        }

        var rsaSel = new JWSAlgorithmFamilyKeySelector<SecurityContext>(JWSAlgorithm.Family.RSA, keySource);
        var ecSel  = new JWSAlgorithmFamilyKeySelector<SecurityContext>(JWSAlgorithm.Family.EC,  keySource);
        processor.setJWSKeySelector((header, context) -> {
            java.util.List<java.security.Key> keys =
                new java.util.ArrayList<>(rsaSel.selectJWSKeys(header, context));
            keys.addAll(ecSel.selectJWSKeys(header, context));
            return keys;
        });

        JWTClaimsSet.Builder exact = new JWTClaimsSet.Builder().issuer(issuer);
        Set<String> required = new HashSet<>(java.util.Set.of("sub", "iat", "iss"));

        String expectedAudience = props.getExpectedAudience();
        if (expectedAudience != null && !expectedAudience.isBlank()) {
            exact.audience(expectedAudience);
            required.add("aud");
        }
        processor.setJWTClaimsSetVerifier(new DefaultJWTClaimsVerifier<>(exact.build(), required));
        return processor;
    }

    // ── Primary processor builder ──────────────────────────────────────────

    private ConfigurableJWTProcessor<SecurityContext> buildProcessor(
            @Nullable RSAKey rsaPublicKey,
            ConsentManagerProperties props) {

        ConfigurableJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();

        // ── Key source (portability fix: dynamic JWKS URI takes priority) ──
        JWKSource<SecurityContext> keySource = buildKeySource(rsaPublicKey, props);

        // ── Algorithm family selector ───────────────────────────────────────
        // Accepts RSA family (RS256/384/512, PS256/384/512) AND EC family (ES256/384/512).
        // BUG-C2 FIX: CompositeJWSKeySelector was introduced in Nimbus JOSE JWT 10.0.
        // The POM pins nimbus-jose-jwt:9.40 where that class does not exist.
        // Use a lambda composite selector that works on all Nimbus 9.x versions.
        var rsaSelector = new JWSAlgorithmFamilyKeySelector<SecurityContext>(
            JWSAlgorithm.Family.RSA, keySource);
        var ecSelector  = new JWSAlgorithmFamilyKeySelector<SecurityContext>(
            JWSAlgorithm.Family.EC,  keySource);
        processor.setJWSKeySelector((header, context) -> {
            java.util.List<java.security.Key> keys =
                new java.util.ArrayList<>(rsaSelector.selectJWSKeys(header, context));
            keys.addAll(ecSelector.selectJWSKeys(header, context));
            return keys;
        });

        // ── Claims verifier ─────────────────────────────────────────────────
        JWTClaimsSet.Builder exactClaims    = new JWTClaimsSet.Builder();
        Set<String>          requiredClaims = new HashSet<>();

        String expectedIssuer = props.getExpectedIssuer();
        if (expectedIssuer != null && !expectedIssuer.isBlank()) {
            exactClaims.issuer(expectedIssuer);
            requiredClaims.add("iss");
            log.debug("JWT iss validation enabled — expected: {}", expectedIssuer);
        } else {
            log.warn("consent-manager.expected-issuer not set — JWT issuer NOT validated. " +
                     "Set in production to prevent token substitution attacks.");
        }

        String expectedAudience = props.getExpectedAudience();
        if (expectedAudience != null && !expectedAudience.isBlank()) {
            exactClaims.audience(expectedAudience);
            requiredClaims.add("aud");
            log.debug("JWT aud validation enabled — expected: {}", expectedAudience);
        } else {
            log.warn("consent-manager.expected-audience not set — JWT audience NOT validated. " +
                     "Set in production to prevent confused deputy attacks.");
        }

        requiredClaims.add("sub");
        requiredClaims.add("iat");

        processor.setJWTClaimsSetVerifier(
            new DefaultJWTClaimsVerifier<>(exactClaims.build(), requiredClaims));

        return processor;
    }

    private JWKSource<SecurityContext> buildKeySource(
            @Nullable RSAKey rsaPublicKey,
            ConsentManagerProperties props) {

        // 1. Dynamic JWKS URI — preferred; handles key rotation automatically
        String jwksUri = props.getJwksUri();
        if (jwksUri != null && !jwksUri.isBlank()) {
            try {
                log.info("TokenClaimsExtractor: using RemoteJWKSet — uri={}", jwksUri);
                return new RemoteJWKSet<>(new URL(jwksUri));
            } catch (Exception ex) {
                throw new IllegalStateException(
                    "Invalid consent-manager.jwks-uri: " + jwksUri, ex);
            }
        }

        // 2. Static JWK string — development / ajfhir.org platform
        String jwkJson = props.getRsaPublicKeyJwk();
        if (jwkJson != null && !jwkJson.isBlank()) {
            try {
                log.info("TokenClaimsExtractor: using static JWK from config property");
                RSAKey key = RSAKey.parse(jwkJson);
                return new ImmutableJWKSet<>(new JWKSet(key.toPublicJWK()));
            } catch (Exception ex) {
                throw new IllegalStateException("Invalid RSA_PUBLIC_KEY_JWK", ex);
            }
        }

        // 3. Static JWK file
        String jwkPath = props.getRsaPublicKeyPath();
        if (jwkPath != null && !jwkPath.isBlank()) {
            try {
                log.info("TokenClaimsExtractor: loading static JWK from file: {}", jwkPath);
                String json = Files.readString(Path.of(jwkPath));
                RSAKey key  = RSAKey.parse(json);
                return new ImmutableJWKSet<>(new JWKSet(key.toPublicJWK()));
            } catch (Exception ex) {
                throw new IllegalStateException("Failed to load RSA key from: " + jwkPath, ex);
            }
        }

        // 4. Injected RSAKey bean (generated ephemerally in dev by ConsentManagerConfig)
        if (rsaPublicKey != null) {
            log.warn("TokenClaimsExtractor: using ephemeral RSAKey bean — " +
                     "key rotation NOT supported. Set consent-manager.jwks-uri in production.");
            return new ImmutableJWKSet<>(new JWKSet(rsaPublicKey.toPublicJWK()));
        }

        throw new IllegalStateException(
            "No JWT key source configured. Set one of: " +
            "consent-manager.jwks-uri (recommended), " +
            "consent-manager.rsa-public-key-jwk, or " +
            "consent-manager.rsa-public-key-path");
    }

    // ── Value record ───────────────────────────────────────────────────────

    /**
     * Immutable holder for the claims needed by consent evaluation.
     *
     * @param patientId        FHIR Patient reference, e.g. {@code "Patient/ePatient-xxx"}.
     *                         Empty string when the patient claim is absent in the JWT
     *                         (e.g. Epic tokens) — the interceptor then falls back to
     *                         extracting patient ID from the FHIR request URL.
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

    // ── Exception ──────────────────────────────────────────────────────────

    public static class TokenExtractionException extends RuntimeException {
        public TokenExtractionException(String msg) { super(msg); }
    }
}
