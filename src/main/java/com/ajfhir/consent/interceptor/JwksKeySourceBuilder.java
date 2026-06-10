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
 * Builds Nimbus JOSE {@link JWKSource} and {@link ConfigurableJWTProcessor} instances
 * from the consent manager configuration.
 *
 * <p>Responsibilities (single class, clearly bounded):
 * <ol>
 *   <li>Select the correct JWKS key source from four supported options in priority order:
 *       remote JWKS URI, static JWK JSON string, static JWK file, ephemeral RSAKey bean.
 *   <li>Build the primary JWT processor (single issuer, configured iss/aud validation).
 *   <li>Build per-issuer JWT processors for CE multi-issuer support.
 * </ol>
 *
 * <p>This class was split from the original {@code TokenClaimsExtractor} (which had grown
 * to 580 lines and five distinct responsibilities) to make the key management logic
 * independently readable and testable.
 *
 * @see TokenIntrospector  RFC 7662 opaque token introspection
 * @see TokenClaimsExtractor  orchestrates all three classes
 */
@Component
public class JwksKeySourceBuilder {

    private static final Logger log = LoggerFactory.getLogger(JwksKeySourceBuilder.class);

    // ── Key source selection ───────────────────────────────────────────────

    /**
     * Selects the JWT key source from configuration in priority order.
     *
     * <ol>
     *   <li><b>JWKS URI</b> (recommended) — remote {@link RemoteJWKSet}; supports key rotation.
     *   <li><b>Static JWK JSON</b> — {@code consent-manager.rsa-public-key-jwk}; no rotation.
     *   <li><b>Static JWK file</b> — {@code consent-manager.rsa-public-key-path}; no rotation.
     *   <li><b>Injected RSAKey bean</b> — ephemeral key generated at startup (dev only).
     * </ol>
     *
     * @throws IllegalStateException if no key source is configured
     */
    public JWKSource<SecurityContext> buildKeySource(
            @Nullable RSAKey rsaPublicKey,
            ConsentManagerProperties props) {

        // 1. Dynamic JWKS URI — preferred; handles key rotation automatically
        String jwksUri = props.getJwksUri();
        if (jwksUri != null && !jwksUri.isBlank()) {
            try {
                log.info("JwksKeySourceBuilder: using RemoteJWKSet — uri={}", jwksUri);
                return new RemoteJWKSet<>(new URL(jwksUri));
            } catch (Exception ex) {
                throw new IllegalStateException(
                    "Invalid consent-manager.jwks-uri: " + jwksUri, ex);
            }
        }

        // 2. Static JWK JSON string — development / ajfhir.org platform
        String jwkJson = props.getRsaPublicKeyJwk();
        if (jwkJson != null && !jwkJson.isBlank()) {
            try {
                log.info("JwksKeySourceBuilder: using static JWK from config property");
                RSAKey key = RSAKey.parse(jwkJson);
                return new ImmutableJWKSet<>(new JWKSet(key.toPublicJWK()));
            } catch (Exception ex) {
                throw new IllegalStateException("Invalid RSA_PUBLIC_KEY_JWK", ex);
            }
        }

        // 3. Static JWK file path
        String jwkPath = props.getRsaPublicKeyPath();
        if (jwkPath != null && !jwkPath.isBlank()) {
            try {
                log.info("JwksKeySourceBuilder: loading static JWK from file: {}", jwkPath);
                String json = Files.readString(Path.of(jwkPath));
                RSAKey key  = RSAKey.parse(json);
                return new ImmutableJWKSet<>(new JWKSet(key.toPublicJWK()));
            } catch (Exception ex) {
                throw new IllegalStateException(
                    "Failed to load RSA key from: " + jwkPath, ex);
            }
        }

        // 4. Injected RSAKey bean — ephemeral, generated at startup (dev/test only)
        if (rsaPublicKey != null) {
            log.warn("JwksKeySourceBuilder: using ephemeral RSAKey bean — " +
                     "key rotation NOT supported. Set consent-manager.jwks-uri in production.");
            return new ImmutableJWKSet<>(new JWKSet(rsaPublicKey.toPublicJWK()));
        }

        throw new IllegalStateException(
            "No JWT key source configured. Set one of: " +
            "consent-manager.jwks-uri (recommended), " +
            "consent-manager.rsa-public-key-jwk, or " +
            "consent-manager.rsa-public-key-path");
    }

    // ── Processor builders ────────────────────────────────────────────────

    /**
     * Builds the primary {@link ConfigurableJWTProcessor} that validates JWT signature,
     * expiry, issuer, and audience using the configured key source.
     *
     * <p>Accepts both RSA family (RS256/384/512, PS256/384/512) and EC family
     * (ES256/384/512) via a composite key selector — works on Nimbus 9.x without
     * requiring the {@code CompositeJWSKeySelector} introduced in Nimbus 10.0.
     */
    public ConfigurableJWTProcessor<SecurityContext> buildPrimaryProcessor(
            @Nullable RSAKey rsaPublicKey,
            ConsentManagerProperties props) {

        ConfigurableJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();
        JWKSource<SecurityContext> keySource = buildKeySource(rsaPublicKey, props);

        attachCompositeKeySelector(processor, keySource);

        // Claims verifier — iss and aud validation only when configured.
        // Missing config logs a WARN so operators know validation is disabled.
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

    /**
     * CE Feature — builds a JWT processor locked to a single trusted issuer
     * with its own JWKS URI. Called for each entry in
     * {@code consent-manager.trusted-issuers} to support multi-issuer deployments
     * (e.g. Epic SMART + local Keycloak + national auth server simultaneously).
     */
    public ConfigurableJWTProcessor<SecurityContext> buildProcessorForIssuer(
            String issuer,
            String jwksUri,
            ConsentManagerProperties props) {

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
            log.warn("No JWKS URI for trusted issuer {} — using primary key source", issuer);
            keySource = buildKeySource(null, props);
        }

        attachCompositeKeySelector(processor, keySource);

        JWTClaimsSet.Builder exact    = new JWTClaimsSet.Builder().issuer(issuer);
        Set<String>          required = new HashSet<>(Set.of("sub", "iat", "iss"));

        String expectedAudience = props.getExpectedAudience();
        if (expectedAudience != null && !expectedAudience.isBlank()) {
            exact.audience(expectedAudience);
            required.add("aud");
        }

        processor.setJWTClaimsSetVerifier(
            new DefaultJWTClaimsVerifier<>(exact.build(), required));

        return processor;
    }

    // ── Internal helpers ──────────────────────────────────────────────────

    /**
     * Attaches a composite RSA + EC key selector to the processor.
     *
     * <p>Uses separate {@link JWSAlgorithmFamilyKeySelector} instances for RSA and EC
     * families, combined via a lambda. This works on Nimbus JOSE JWT 9.x where
     * {@code CompositeJWSKeySelector} does not yet exist (introduced in Nimbus 10.0).
     */
    private void attachCompositeKeySelector(
            ConfigurableJWTProcessor<SecurityContext> processor,
            JWKSource<SecurityContext> keySource) {

        var rsaSel = new JWSAlgorithmFamilyKeySelector<SecurityContext>(
            JWSAlgorithm.Family.RSA, keySource);
        var ecSel  = new JWSAlgorithmFamilyKeySelector<SecurityContext>(
            JWSAlgorithm.Family.EC,  keySource);

        processor.setJWSKeySelector((header, context) -> {
            List<java.security.Key> keys =
                new java.util.ArrayList<>(rsaSel.selectJWSKeys(header, context));
            keys.addAll(ecSel.selectJWSKeys(header, context));
            return keys;
        });
    }
}
